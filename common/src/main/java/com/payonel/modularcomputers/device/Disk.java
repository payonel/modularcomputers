package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Handle;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * A storage device of a tier: its size and its power draw. Bus-powered. Its data lives on the
 * host, in the world save by the disk's id ({@code storage}), in one of two modes, set like
 * formatting (user design, 2026-10-12):
 * <ul>
 * <li><b>hfs</b> (host filesystem), how a disk comes: the disk serves files, and they're real
 * files in a folder on the host, easy to look at. Programs {@code open} a file and get a
 * {@link FileHandle}, then read and write through it, like Plan 9's 9P, where a device serves
 * files itself. A handle never keeps a host file open (user design, 2026-10-13): it reads through
 * a window of the file, buffers its writes, and commits them atomically at {@code close}.</li>
 * <li><b>raw</b>, an opaque block device, read and written at any byte offset (the user's call
 * over real disks' sectors: sectors don't make programs better), kept on the host as one image
 * file. An hfs disk refuses those reads and writes: its filesystem owns it.</li>
 * </ul>
 * Paths are the disk's own, from its root ({@code /notes/a.txt}): {@code /} is the disk's folder in
 * the world save ({@code modularcomputers/disks/<id>}), and nothing a program names can reach
 * outside it ({@link #resolve}). Data
 * is bytes: strings carry one character per byte (ISO-8859-1), as Lua's do. Space counts each
 * file's bytes plus {@link #ENTRY} for each file and directory, so empty files aren't free.
 * <p>
 * <b>Symbolic links</b> (user, 2026-10-19: the filesystem on the device keeps them, as a real one
 * does) are kept as CIFS's Minshall+French symlinks are on a server that has none: an ordinary
 * file of exactly {@link #LINK_SIZE} bytes, {@code XSym}, the target's length and MD5, then the
 * target ({@link #symlink}). The host never gets a real link (one could point out of the folder). The
 * disk never follows a link itself: a path that meets one (on its way, or at its end, for a call
 * that follows it) fails {@code symbolic_link}, with the link's path and its target, and the OS's VFS
 * goes on from there (as an SMB2 server answers STATUS_STOPPED_ON_SYMLINK): a target can be anywhere in
 * the OS's tree, on another disk too.
 * <p>
 * <b>What writes much is an action</b> (the user's: no device's call waits): a file's {@code close}, which
 * commits it, and {@code setMode}. The call answers a number, and how it went is a result: a close's in
 * the handle's own {@code actions}, a setMode's in the disk's. The host does the work as it's given, on
 * the server thread (milliseconds), so it's never busy. Everything else has its answer at once.
 */
public final class Disk implements Device, Buffered {
	public static final String HFS = "hfs";
	public static final String RAW = "raw";
	/** What each file or directory costs on top of its bytes, like an inode. */
	public static final int ENTRY = 512;
	/** Open files at once, all programs together. */
	public static final int MAX_HANDLES = 16;
	/** The most a read gives at once. */
	public static final int MAX_READ = 4096;
	/** How much of a file a handle holds to read from: what it costs the program's memory, whatever the file's size. */
	public static final int WINDOW = 4096;
	/** A symbolic link's file: its size, exactly (as CIFS's mfsymlinks). */
	public static final int LINK_SIZE = 1067;
	/** A link's file starts with this. */
	private static final String LINK_MAGIC = "XSym\n";
	/** What a link's header takes before its target: the magic, the length (4 digits and a new line), the MD5 (32 hex digits and a new line). */
	private static final int LINK_HEADER = LINK_MAGIC.length() + 5 + 33;
	/** The longest target a link holds (the rest of its file, less the new line after it). */
	public static final int LINK_MAX = LINK_SIZE - LINK_HEADER - 1;
	/** Live disks by id (their folder's name): a handle finds its disk by it, also after a restore. */
	private static final Map<String, Disk> LIVE = new java.util.concurrent.ConcurrentHashMap<>();

	private final DiskTier tier;
	private final BusPower power;
	/** Where its data lives: a folder (hfs), or this plus ".img" (raw). Null on a client's copy: no data there. */
	private final Path storage;
	private final List<FileHandle> handles = new ArrayList<>();
	/** Space open handles' buffered writes will take when they close (reserved at write, as delayed allocation does). */
	private long reserved;
	/** Where its label is (its item's), read and written there: no copy of it here. */
	private com.payonel.modularcomputers.bus.Label label = com.payonel.modularcomputers.bus.Label.NONE;
	/** Bytes in use, worked out on first need, then kept up to date. */
	private long used = -1;
	/**
	 * Its reports of what changed on it, waiting for a kernel (user design, 2026-10-21: a device
	 * reports every change to its state, so no kernel has to hook its own writes): in its own terms,
	 * {event, path} (hfs: modify, create, remove, rename with from; format) or {event, offset,
	 * length} (raw: a write). Bounded, as a sensor's events.
	 */
	private final InterruptLine line = new InterruptLine();
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.STORAGE, line, this::changed, () -> this.accepting)
		.withActions("how each setMode went: {seq, event = \"setMode\", action (the number its call gave), ok = true}; or ok = false, a fault (why, condition, part, message), and its call")
		.withEvents("each change to it: {seq, event, path} (hfs: event modify, create, remove, rename (with from) or format), or {seq, event = \"write\", offset, length} (raw)");
	private boolean accepting;
	private Runnable changed = () -> {
	};

	public Disk(DiskTier tier) {
		this(tier, null);
	}

	public Disk(DiskTier tier, Path storage) {
		this.tier = tier;
		this.power = new BusPower(tier::draw);
		this.storage = storage == null ? null : storage.toAbsolutePath().normalize(); // (the inside-the-folder checks compare normalized paths)
		if (storage != null) {
			LIVE.put(id(), this);
		}
	}

	/** It's out of its computer (taken out, or the computer unloaded): handles can't find it now, and it may be wiped. */
	public void retire() {
		if (storage != null) {
			LIVE.remove(id(), this);
		}
	}

	/** Its id: its folder's name in the world save. */
	public String id() {
		return storage.getFileName().toString();
	}

	public DiskTier tier() {
		return tier;
	}

	private java.util.function.Supplier<String> formatRead = () -> Files.isRegularFile(image()) ? RAW : HFS;
	private java.util.function.Consumer<String> formatWrite = format -> {
	};

	/** Where its label lives (its item's). */
	public void labelIn(com.payonel.modularcomputers.bus.Label label) {
		this.label = label;
	}

	@Override
	public String label() {
		return label.get();
	}

	@Override
	public boolean relabel(String text) {
		return label.set(text);
	}

	private Path image() {
		return storage.resolveSibling(storage.getFileName() + ".img");
	}

	/**
	 * Where its format lives: its item's ({@code ModComponents.DISK_FORMAT}), read and written there.
	 * A disk with no item (a test's) keeps it in its folder: raw when it has an image.
	 */
	public void formatIn(java.util.function.Supplier<String> read, java.util.function.Consumer<String> write) {
		this.formatRead = read;
		this.formatWrite = write;
	}

	/** hfs, unless it was formatted raw. */
	public String mode() {
		return storage == null ? HFS : formatRead.get();
	}

	@Override
	public Map<String, Object> info() {
		return Map.of("tier", (long) tier.number(), "capacity", (long) tier.bytes(), "mode", mode());
	}

	@Override
	public BusPower power() {
		return power;
	}

	@Override
	public DeviceType type() {
		return DeviceType.STORAGE;
	}

	/** Power's gone, or it left the bus: open files close, and what they hadn't committed is lost (as at a power cut). */
	@Override
	public void powerOff() {
		for (FileHandle handle : List.copyOf(handles)) {
			handle.drop();
		}
	}

	/** Its board stopped taking data (no program runs): the program's open files close, uncommitted, and its reports go. */
	@Override
	public void accepting(boolean accepting) {
		this.accepting = accepting;
		if (!accepting) {
			powerOff();
			queues.clear();
		}
	}

	/** Its reports stay, its program's; its open files are saved with the program, which opens them again as it's back. */
	@Override
	public void suspend() {
		accepting = false;
		powerOff();
		queues.suspend();
	}

	@Override
	public boolean kept() {
		return queues.kept();
	}

	@Override
	public com.payonel.modularcomputers.bus.LastBus lastBus() {
		return queues.lastBus();
	}

	/** A path on it as its reports name it: from its root, with "/" (whatever the caller wrote: "a//b", "./a"), as the program's bytes (UTF-8). */
	private String named(Path at) {
		return com.payonel.modularcomputers.runtime.ProgramText.bytes("/" + storage.relativize(at).toString().replace('\\', '/'));
	}

	/** What a game tick is in a file's time (milliseconds). */
	private static final long MILLIS_PER_TICK = 50;
	/** The world's time, in ticks, as its block reads it (0 with no block: a test's disk). */
	private java.util.function.LongSupplier clock = () -> 0;

	/** Where its files' times come from: the world's (game time), never the host's. */
	public void clockFrom(java.util.function.LongSupplier ticks) {
		this.clock = ticks;
	}

	/**
	 * A change on it gets the world's time: the file's (made or written) and, when an entry was
	 * made, removed or moved, its directory's, as Linux updates a directory's when its entries change (the host's time would be the server's
	 * clock, which nothing in the world knows). A file's time lives in the host file's own
	 * modification time, its one home.
	 */
	private void stamp(String event, String path, Object... more) {
		if (storage == null || path == null) {
			return;
		}
		java.nio.file.attribute.FileTime now = java.nio.file.attribute.FileTime.fromMillis(clock.getAsLong() * MILLIS_PER_TICK);
		List<Path> stamped = new ArrayList<>();
		Path at = storage.resolve(path.startsWith("/") ? path.substring(1) : path);
		if (event.equals("create") || event.equals("modify")) {
			stamped.add(at);
		}
		if (!event.equals("modify")) {
			stamped.add(at.getParent()); // (an entry made, gone or moved: a write isn't one)
		}
		if (event.equals("rename") && more.length > 1 && more[1] instanceof String from) {
			stamped.add(storage.resolve(from.startsWith("/") ? from.substring(1) : from).getParent());
		}
		for (Path one : stamped) {
			try {
				if (one != null && one.startsWith(storage) && Files.exists(one, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
					Files.setLastModifiedTime(one, now);
				}
			} catch (IOException e) {
				// (a time is no reason to fail a change that happened)
			}
		}
	}

	/** Files put on a disk's folder from outside (an image copied in) get the world's time, as if made then. */
	public static void stampAll(Path folder, long ticks) {
		java.nio.file.attribute.FileTime now = java.nio.file.attribute.FileTime.fromMillis(ticks * MILLIS_PER_TICK);
		try (Stream<Path> paths = Files.walk(folder)) {
			for (Path path : paths.toList()) {
				Files.setLastModifiedTime(path, now);
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Something changed on it: stamped with the world's time, and reported (a kernel reads it). */
	private void report(String event, String path, Object... more) {
		stamp(event, path, more);
		Map<String, Object> change = new LinkedHashMap<>();
		change.put("event", event);
		if (path != null) {
			change.put("path", path.startsWith("/") ? path : "/" + path);
		}
		for (int i = 0; i + 1 < more.length; i += 2) {
			change.put((String) more[i], more[i + 1]);
		}
		queues.add(change);
	}

	/** Its changes, for the kernel's filesystem driver. */
	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues.list();
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	@Override
	public void onChange(Runnable changed) {
		this.changed = changed;
	}

	private void changed() {
		changed.run();
	}

	/** Its reports waiting: a save isn't a power cut. */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
	}

	// ---- the host side -----------------------------------------------------------------------

	/** A call refused, why in its why's shape ({@link com.payonel.modularcomputers.runtime.Failure}). */
	private static final class Refused extends RuntimeException {
		final com.payonel.modularcomputers.runtime.Failure failure;

		Refused(com.payonel.modularcomputers.runtime.Failure failure) {
			super(failure.why(), null, false, false);
			this.failure = failure;
		}

	}

	/** What a write to a read-only disk answers. */
	public static final String READ_ONLY = "read_only";
	/** A disk only read (a Disk Station's source, as behind a write blocker): every write is refused. */
	private volatile boolean readOnly;

	public void readOnly(boolean readOnly) {
		this.readOnly = readOnly;
	}

	public boolean isReadOnly() {
		return readOnly;
	}

	private void writable() {
		if (readOnly) {
			throw new Refused(com.payonel.modularcomputers.runtime.Failure.denied(READ_ONLY, ""));
		}
	}

	private Path root() {
		if (storage == null) {
			throw noStorage();
		}
		if (!mode().equals(HFS)) {
			throw new Refused(com.payonel.modularcomputers.runtime.Failure.denied("raw_disk", "")); // (no filesystem: it's bytes, by offset)
		}
		try {
			Files.createDirectories(storage); // a new disk's root, on first use
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return storage;
	}

	/** Names a host could take as something else: Windows' devices. */
	private static final java.util.Set<String> RESERVED = java.util.Set.of("con", "prn", "aux", "nul",
		"com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
		"lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

	/**
	 * A path on the disk, as a host path inside its folder. Every path is the disk's own: relative
	 * or absolute, it starts at the disk's root, {@code ..} at the root stays there, and a name a
	 * host could read as more than a name (a separator, a drive, a device, a NUL) is refused, as is
	 * one that isn't UTF-8: a path comes as the program's bytes, and its host files are named in the
	 * text they spell (so players see the names the program wrote). The result is checked to be
	 * inside the folder, through any link on the host too.
	 */
	Path resolve(String path) {
		return resolve(path, true);
	}

	Path resolve(String path, boolean follow) {
		return resolve(path, follow, 1);
	}

	/**
	 * As {@link #resolve(String)}; a link met on the way, or at the end when {@code follow}, fails the
	 * call {@code symbolic_link} (the OS follows it).
	 */
	Path resolve(String given, boolean follow, int argument) {
		String path = com.payonel.modularcomputers.runtime.ProgramText.text(given);
		if (path == null) {
			throw new Refused(com.payonel.modularcomputers.runtime.Failure.badArgument(argument, given, "name")); // (not UTF-8: no name a host can hold)
		}
		Path root = root();
		Path at = root;
		String[] names = path.split("/");
		int last = names.length - 1;
		while (last >= 0 && (names[last].isEmpty() || names[last].equals("."))) {
			last--;
		}
		StringBuilder walked = new StringBuilder();
		for (int i = 0; i < names.length; i++) {
			String name = names[i];
			if (name.isEmpty() || name.equals(".")) {
				continue;
			}
			if (name.equals("..")) {
				at = at.equals(root) ? root : at.getParent();
				continue;
			}
			String bare = name.toLowerCase(Locale.ROOT);
			int dot = bare.indexOf('.');
			if (name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0 || name.indexOf(':') >= 0 || name.endsWith(" ") || name.endsWith(".")
				|| RESERVED.contains(dot < 0 ? bare : bare.substring(0, dot))) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badArgument(argument, com.payonel.modularcomputers.runtime.ProgramText.bytes(name), "name"));
			}
			at = at.resolve(name);
			walked.append('/').append(name);
			if (i < last || follow) {
				String target = linkTarget(at);
				if (target != null) {
					throw new Reparse(com.payonel.modularcomputers.runtime.ProgramText.bytes(walked.toString()), target); // (where, as the program's bytes; its target is its bytes as kept)
				}
			}
		}
		if (!at.normalize().startsWith(root)) {
			throw new Refused(com.payonel.modularcomputers.runtime.Failure.badArgument(argument, given, "path")); // (outside the disk)
		}
		try {
			// Through links: the nearest part that exists must really be inside the folder.
			Path real = root.toRealPath();
			Path nearest = at;
			while (!Files.exists(nearest, java.nio.file.LinkOption.NOFOLLOW_LINKS) && !nearest.equals(root)) {
				nearest = nearest.getParent();
			}
			if (!nearest.toRealPath().startsWith(real)) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badArgument(argument, given, "path")); // (outside the disk, through a link)
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return at;
	}

	/** A link's target, if {@code at} is a link's file (see the class's doc); null for anything else. */
	static String linkTarget(Path at) {
		try {
			if (!Files.isRegularFile(at, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.size(at) != LINK_SIZE) {
				return null;
			}
			String text = new String(Files.readAllBytes(at), StandardCharsets.ISO_8859_1);
			if (!text.startsWith(LINK_MAGIC) || text.charAt(LINK_MAGIC.length() + 4) != '\n') {
				return null;
			}
			int length = Integer.parseInt(text.substring(LINK_MAGIC.length(), LINK_MAGIC.length() + 4));
			if (length < 1 || length > LINK_MAX) {
				return null;
			}
			String target = text.substring(LINK_HEADER, LINK_HEADER + length);
			return text.substring(LINK_MAGIC.length() + 5, LINK_HEADER - 1).equals(md5(target)) ? target : null;
		} catch (IOException | NumberFormatException e) {
			return null;
		}
	}

	/** A link's file for a target (see the class's doc). */
	static byte[] linkFile(String target) {
		StringBuilder text = new StringBuilder(LINK_SIZE);
		text.append(LINK_MAGIC).append(String.format(Locale.ROOT, "%04d\n", target.length())).append(md5(target)).append('\n');
		text.append(target).append('\n');
		while (text.length() < LINK_SIZE) {
			text.append(' ');
		}
		return text.toString().getBytes(StandardCharsets.ISO_8859_1);
	}

	private static String md5(String text) {
		try {
			byte[] digest = java.security.MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.ISO_8859_1));
			return java.util.HexFormat.of().formatHex(digest);
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** A call met a link: the OS goes on from it. */
	private static final class Reparse extends RuntimeException {
		final String at;
		final String target;

		Reparse(String at, String target) {
			super(at, null, false, false);
			this.at = at;
			this.target = target;
		}
	}

	/** Where a handle builds what it commits: beside the disk's folder, never in it (not visible, not counted). */
	private Path scratch() throws IOException {
		Path folder = storage.resolveSibling(storage.getFileName() + ".tmp");
		Files.createDirectories(folder);
		return folder;
	}

	private long used() {
		if (used < 0) {
			used = 0;
			if (storage != null && Files.isDirectory(storage)) {
				try (Stream<Path> paths = Files.walk(storage)) {
					paths.filter(path -> !path.equals(storage)).forEach(path -> used += ENTRY + size(path));
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			}
		}
		return used;
	}

	private static long size(Path path) {
		try {
			return Files.isRegularFile(path) ? Files.size(path) : 0;
		} catch (IOException e) {
			return 0;
		}
	}

	/** Takes {@code bytes} more space (fewer, if negative), or refuses if there isn't room. */
	void grow(long bytes) {
		if (bytes > 0 && used() + reserved + bytes > tier.bytes()) {
			throw new Refused(com.payonel.modularcomputers.runtime.Failure.limit("disk", tier.bytes()));
		}
		used = used() + bytes;
	}

	/** Reserves {@code bytes} more for a handle's buffered writes (fewer, if negative), or refuses if there isn't room. */
	void reserve(long bytes) {
		if (bytes > 0 && used() + reserved + bytes > tier.bytes()) {
			throw new Refused(com.payonel.modularcomputers.runtime.Failure.limit("disk", tier.bytes()));
		}
		reserved += bytes;
	}

	/** A disk with no folder behind it (a client's copy, a test's): the host's bug, never a program's, so an internal error. */
	private static Refused noStorage() {
		return new Refused(com.payonel.modularcomputers.runtime.Failure.internalError(PART, new IllegalStateException("a disk with no storage")));
	}

	/** What a path is: {@link #stat}'s kinds, and {@link #list}'s types. */
	private static final String FILE = "file";
	private static final String DIRECTORY = "directory";
	private static final String LINK = "link";

	/** What a disk's bad_state is of: a path, a handle; and what a path needs to be made there. */
	private static final String PATH = "path";
	private static final String HANDLE = "handle";
	private static final String ABSENT = "absent";
	/** A handle closed (or its disk gone): the disk's and the board's answer. */
	public static final com.payonel.modularcomputers.runtime.Failure CLOSED = com.payonel.modularcomputers.runtime.Failure.badState(HANDLE, "", "open");

	/** A disk's part, as its faults name it: its type's name ({@link com.payonel.modularcomputers.bus.DeviceType#STORAGE}). */
	private static final String PART = "storage";

	/** A host file's path as the program knows it, from the disk's root ("": not on this disk). */
	private String onDisk(String hostPath) {
		if (storage == null || hostPath == null) {
			return "";
		}
		Path at = Path.of(hostPath).toAbsolutePath().normalize();
		return at.startsWith(storage) ? com.payonel.modularcomputers.runtime.ProgramText.bytes("/" + storage.relativize(at).toString().replace(java.io.File.separatorChar, '/')) : "";
	}

	Result run(java.util.function.Supplier<Result> action) { // (the tests' too: a host error no call makes on purpose)
		try {
			return action.get();
		} catch (Refused e) {
			return Result.fail(e.failure);
		} catch (Reparse e) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.symbolicLink(e.at, e.target)); // (the OS goes on from it)
		} catch (NoSuchFileRuntime e) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.notFound("file", e.getMessage()));
		} catch (UncheckedIOException e) {
			return e.getCause() instanceof NoSuchFileException missing ? Result.fail(com.payonel.modularcomputers.runtime.Failure.notFound("file", onDisk(missing.getFile()))) // (its path on the disk: never the host's)
				: Result.fail(com.payonel.modularcomputers.runtime.Failure.ioError(PART, e.getCause()));
		}
	}

	private static final class NoSuchFileRuntime extends RuntimeException {
		NoSuchFileRuntime(String path) {
			super(path, null, false, false);
		}
	}

	// ---- device methods: both modes ----------------------------------------------------------

	@Method(doc = "getCapacity(): how many bytes it holds")
	public Result getCapacity(Arguments args) {
		return Result.ok(tier.bytes());
	}

	@Method(doc = "getUsed(): how many bytes are in use (hfs: files and their entries, and what open files have written; raw: all of it)")
	public Result getUsed(Arguments args) {
		return run(() -> Result.ok(mode().equals(RAW) ? tier.bytes() : used() + reserved)); // what open files will take counts, as df counts delayed allocation
	}

	@Method(doc = "getMode(): \"hfs\" (it serves files) or \"raw\" (bytes, by offset)")
	public Result getMode(Arguments args) {
		return Result.ok(mode());
	}

	private static final String SET_MODE = "setMode";

	@Method(doc = "setMode(mode): formats it as \"hfs\" or \"raw\"; everything on it is lost and open files close. Returns its number, its result in actions")
	public Result setMode(Arguments args) {
		String mode = args.checkString(0);
		Result can = formats(mode) ? canFormat() : Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, mode, "mode"));
		return can.failed() ? can : queues.atOnce(SET_MODE, List.of(mode), () -> format(mode));
	}

	private static boolean formats(String mode) {
		return mode.equals(HFS) || mode.equals(RAW);
	}

	@Override
	public java.util.Set<String> actions() {
		return java.util.Set.of(SET_MODE);
	}

	/** Every other method of its: each has its answer at once. */
	@Override
	public boolean isFree(String method) {
		return !SET_MODE.equals(method);
	}

	@Override
	public java.util.Set<String> free() {
		return java.util.Set.of(); // ({@link #isFree} says it)
	}

	/** Never: what's given is done as it's given. */
	@Override
	public boolean busy() {
		return false;
	}

	@Override
	public String refusal(String method) {
		return null;
	}

	/**
	 * Formats it (setMode's work, and a Disk Station's): "hfs", an empty filesystem, or "raw", no
	 * filesystem; everything on it is gone from the host, and its open files close.
	 */
	public Result format(String mode) {
		if (!formats(mode)) {
			throw new IllegalArgumentException("no such format: " + mode);
		}
		return run(() -> {
			formatted(mode);
			return Result.ok();
		});
	}

	/** Whether a {@link #format} would be taken: ok, or why not, nothing changed. */
	public Result canFormat() {
		return run(() -> {
			formattable();
			return Result.ok();
		});
	}

	private void formattable() {
		if (storage == null) {
			throw noStorage();
		}
		writable();
	}

	private void formatted(String mode) {
		formattable();
		powerOff();
		try {
			wipe(storage);
			Files.deleteIfExists(image());
			if (mode.equals(RAW)) {
				Files.createDirectories(storage.getParent());
				Files.createFile(image()); // all zeros: an image ends where its data does, and past its end are zeros
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		formatWrite.accept(mode);
		used = -1;
		report("format", "/", "mode", mode);
	}

	/**
	 * Files put on it from outside its programs (a Disk Station installing or updating mcos):
	 * {@code copier} writes into its folder and says what it wrote, which gets the world's time and
	 * is reported as changed. An hfs disk only.
	 */
	public Result copyIn(java.util.function.Function<Path, List<Path>> copier) {
		return run(() -> {
			Path folder = writableRoot();
			for (Path written : copier.apply(folder)) {
				report(Files.isDirectory(written) ? "create" : "modify", named(written));
			}
			used = -1;
			return Result.ok();
		});
	}

	/** Whether a {@link #copyIn} would be taken: ok, or why not (a raw disk has no files), nothing changed. */
	public Result canCopyIn() {
		return run(() -> {
			writableRoot();
			return Result.ok();
		});
	}

	private Path writableRoot() {
		Path folder = root();
		writable();
		return folder;
	}

	/** Whether a {@link #cloneFrom} {@code source} would be taken: ok, or why not (it doesn't fit), nothing changed. */
	public Result canCloneFrom(Disk source) {
		return run(() -> {
			cloneable(source);
			return Result.ok();
		});
	}

	private void cloneable(Disk source) {
		if (storage == null || source.storage == null) {
			throw noStorage();
		}
		writable();
		long needed = source.mode().equals(RAW) ? source.tier.bytes() : source.used();
		if (needed > tier.bytes()) {
			throw new Refused(com.payonel.modularcomputers.runtime.Failure.limit("disk", tier.bytes())); // (it needs more than its tier holds)
		}
	}

	/**
	 * It becomes a copy of {@code source} (a Disk Station's clone): the same mode and the same
	 * contents, files' times kept. Refused, with nothing changed, when what's on the source
	 * doesn't fit.
	 */
	public Result cloneFrom(Disk source) {
		return run(() -> {
			cloneable(source);
			String mode = source.mode();
			formatted(mode);
			try {
				if (mode.equals(RAW)) {
					// Its bytes up to the source's last; past them, zeros (the image just ends there).
					if (Files.isRegularFile(source.image())) {
						Files.copy(source.image(), image(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
					}
					report("format", "/", "mode", mode); // (replaced whole, its bytes the source's: a format, never a write, which is the write method's: the user's)
				} else if (Files.exists(source.storage)) {
					Files.createDirectories(storage);
					try (Stream<Path> paths = Files.walk(source.storage)) {
						for (Path from : paths.toList()) {
							Path to = storage.resolve(source.storage.relativize(from).toString());
							if (!Files.exists(to)) {
								Files.copy(from, to, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES, java.nio.file.LinkOption.NOFOLLOW_LINKS);
							}
						}
					}
					try (Stream<Path> paths = Files.walk(source.storage)) { // (filled, a directory's time moved: back to the source's)
						for (Path from : paths.filter(Files::isDirectory).toList()) {
							Files.setLastModifiedTime(storage.resolve(source.storage.relativize(from).toString()), Files.getLastModifiedTime(from));
						}
					}
				}
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			used = -1;
			return Result.ok();
		});
	}

	/** A disk's data, gone from the host (its folder, its image, its scratch): it was wiped. Not while it's in a computer. */
	public static void erase(Path storage) {
		Path folder = storage.toAbsolutePath().normalize();
		if (LIVE.containsKey(folder.getFileName().toString())) {
			return; // in use: a copy of this disk is in a computer (a creative copy, say)
		}
		try {
			wipe(folder);
			wipe(folder.resolveSibling(folder.getFileName() + ".tmp"));
			Files.deleteIfExists(folder.resolveSibling(folder.getFileName() + ".img"));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void wipe(Path folder) throws IOException {
		if (!Files.exists(folder)) {
			return;
		}
		try (Stream<Path> paths = Files.walk(folder)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
				Files.delete(path);
			}
		}
	}

	// ---- device methods: hfs -----------------------------------------------------------------

	@Method(doc = "open(path[, mode]): opens a file and returns its handle; mode is r (the default), r+, w, w+, a or a+, as C's fopen; writes take effect at close")
	public Result open(Arguments args) {
		String path = args.checkString(0);
		String mode = args.optString(1, "r").replace("b", "");
		return run(() -> {
			if (!List.of("r", "r+", "w", "w+", "a", "a+").contains(mode)) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badArgument(2, mode, "mode"));
			}
			if (!mode.equals("r")) {
				writable();
			}
			Path file = resolve(path);
			if (Files.isDirectory(file)) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badState(PATH, path, "file"));
			}
			if (handles.size() >= MAX_HANDLES) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.limit("open_files", MAX_HANDLES));
			}
			boolean exists = Files.isRegularFile(file);
			if (!exists && (mode.startsWith("r") || !Files.isDirectory(file.getParent()))) {
				throw new NoSuchFileRuntime(path);
			}
			try {
				if (!exists) {
					grow(ENTRY); // a new file is there at once, empty, as fopen makes it
					Files.createFile(file);
					report("create", named(file));
				}
				String relative = com.payonel.modularcomputers.runtime.ProgramText.bytes(storage.relativize(file).toString().replace('\\', '/')); // (the program's bytes, as its path came)
				FileHandle handle = new FileHandle(id(), queues.lastBus().switches(), relative, mode, Files.size(file));
				handles.add(handle);
				return Result.ok(handle);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	@Method(doc = "list(path[, typed]): the names in a directory, sorted; directories end in /; typed: {name, type} each, type file, directory or link")
	public Result list(Arguments args) {
		String path = args.optString(0, "/");
		boolean typed = args.optBoolean(1, false);
		return run(() -> {
			Path dir = resolve(path);
			if (!Files.isDirectory(dir)) {
				throw new NoSuchFileRuntime(path);
			}
			try (Stream<Path> paths = Files.list(dir)) {
				if (typed) {
					return Result.ok(paths.sorted().map(entry -> (Object) Map.of("name", com.payonel.modularcomputers.runtime.ProgramText.bytes(entry.getFileName().toString()),
						"type", Files.isDirectory(entry) ? DIRECTORY : linkTarget(entry) != null ? LINK : FILE)).toList());
				}
				return Result.ok(paths.map(entry -> com.payonel.modularcomputers.runtime.ProgramText.bytes(entry.getFileName() + (Files.isDirectory(entry) ? "/" : ""))).sorted().toList());
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	@Method(doc = "stat(path[, nofollow]): {type, size, modified}, type file or directory (modified: the world's time when it last changed, in milliseconds: a tick is 50), or nil if there's nothing there; nofollow: a link itself, {type = link, size, target, modified}, target what it points to (and size its length)")
	public Result stat(Arguments args) {
		String path = args.checkString(0);
		boolean nofollow = args.optBoolean(1, false);
		return run(() -> {
			Path at = resolve(path, !nofollow);
			if (at.equals(storage)) {
				return Result.ok(Map.of("type", DIRECTORY, "size", 0L, "modified", 0L));
			}
			if (!Files.exists(at)) {
				return Result.ok((Object) null); // (none: nil, not done)
			}
			try {
				Map<String, Object> stat = new LinkedHashMap<>();
				String target = nofollow ? linkTarget(at) : null;
				if (target != null) {
					stat.put("type", LINK);
					stat.put("size", (long) target.length());
					stat.put("target", target);
					stat.put("modified", Files.getLastModifiedTime(at).toMillis());
					return Result.ok(stat);
				}
				stat.put("type", Files.isDirectory(at) ? DIRECTORY : FILE);
				stat.put("size", size(at));
				stat.put("modified", Files.getLastModifiedTime(at).toMillis());
				return Result.ok(stat);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	@Method(doc = "mkdir(path): makes a directory; its parent must exist")
	public Result mkdir(Arguments args) {
		String path = args.checkString(0);
		return run(() -> {
			writable();
			Path dir = resolve(path, false);
			if (Files.exists(dir)) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badState(PATH, path, ABSENT));
			}
			try {
				if (!Files.isDirectory(dir.getParent())) {
					throw new NoSuchFileRuntime(path);
				}
				grow(ENTRY);
				Files.createDirectory(dir);
				report("create", named(dir));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			return Result.ok();
		});
	}

	@Method(doc = "remove(path): removes a file, a link (not what it points to), or an empty directory")
	public Result remove(Arguments args) {
		String path = args.checkString(0);
		return run(() -> {
			writable();
			Path at = resolve(path, false);
			if (at.equals(storage)) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badState(PATH, path, "not_root"));
			}
			if (!Files.exists(at)) {
				throw new NoSuchFileRuntime(path);
			}
			try {
				long freed = ENTRY + size(at);
				Files.delete(at);
				grow(-freed);
				report("remove", named(at));
			} catch (DirectoryNotEmptyException e) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badState(PATH, path, "empty"));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			return Result.ok();
		});
	}

	@Method(doc = "rename(from, to): moves a file or directory; to must not exist")
	public Result rename(Arguments args) {
		String from = args.checkString(0);
		String to = args.checkString(1);
		return run(() -> {
			writable();
			Path source = resolve(from, false);
			Path target = resolve(to, false, 2);
			if (!Files.exists(source) || source.equals(storage)) {
				throw new NoSuchFileRuntime(from);
			}
			if (Files.exists(target)) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badState(PATH, to, ABSENT));
			}
			if (target.startsWith(source)) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badState(PATH, to, "outside_source"));
			}
			try {
				Files.move(source, target);
				report("rename", named(target), "from", named(source));
			} catch (NoSuchFileException e) {
				throw new NoSuchFileRuntime(to);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			return Result.ok();
		});
	}

	@Method(doc = "symlink(target, path): makes a symbolic link at path to target (any text: the OS follows it); path must not exist")
	public Result symlink(Arguments args) {
		String target = args.checkString(0);
		String path = args.checkString(1);
		return run(() -> {
			writable();
			if (target.isEmpty() || target.indexOf('\0') >= 0) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badArgument(1, target, "target"));
			}
			if (target.length() > LINK_MAX) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.limit("link", LINK_MAX));
			}
			Path at = resolve(path, false, 2);
			if (Files.exists(at)) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badState(PATH, path, ABSENT));
			}
			if (!Files.isDirectory(at.getParent())) {
				throw new NoSuchFileRuntime(path);
			}
			try {
				grow(ENTRY + LINK_SIZE);
				Files.write(at, linkFile(target));
				report("create", named(at));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
			return Result.ok();
		});
	}

	@Method(doc = "readlink(path): a symbolic link's target")
	public Result readlink(Arguments args) {
		String path = args.checkString(0);
		return run(() -> {
			Path at = resolve(path, false);
			if (!Files.exists(at)) {
				throw new NoSuchFileRuntime(path);
			}
			String target = linkTarget(at);
			if (target == null) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badState(PATH, path, "link"));
			}
			return Result.ok(target);
		});
	}

	// ---- device methods: raw -----------------------------------------------------------------

	/** Its image's path, on a raw disk; refused on an hfs one. */
	private Path rawImage() {
		if (storage == null) {
			throw noStorage();
		}
		if (!mode().equals(RAW)) {
			throw new Refused(com.payonel.modularcomputers.runtime.Failure.denied("hfs_disk", "")); // (its filesystem owns it: format it raw to read and write it by offset)
		}
		return image();
	}

	private RandomAccessFile rawImage(String access) throws IOException {
		rawImage();
		if (access.equals("rw") && !Files.isRegularFile(image())) {
			Files.createDirectories(image().getParent());
			Files.createFile(image()); // (all zeros)
		}
		return new RandomAccessFile(image().toFile(), access);
	}

	/** A byte offset on it, from 0; at most its size (the end). */
	private long offset(Arguments args) {
		long offset = args.checkInteger(0);
		if (offset < 0 || offset > tier.bytes()) {
			throw new Refused(com.payonel.modularcomputers.runtime.Failure.notFound("offset", offset)); // (0 to its capacity)
		}
		return offset;
	}

	@Method(doc = "read(offset, n): up to n bytes (at most " + MAX_READ + ") from that byte offset (from 0), fewer at the end; nil at the end (raw)")
	public Result read(Arguments args) {
		return run(() -> {
			long offset = offset(args);
			long n = args.checkInteger(1);
			if (n < 0) {
				throw new Refused(com.payonel.modularcomputers.runtime.Failure.badArgument(2, n, "count"));
			}
			int count = (int) Math.min(Math.min(n, MAX_READ), tier.bytes() - offset);
			if (count == 0 && n > 0) {
				return Result.ok((Object) null); // the end (nil: nothing more)
			}
			byte[] bytes = new byte[count]; // (zeros past the image's end)
			if (!Files.isRegularFile(rawImage())) {
				return Result.ok(new String(bytes, StandardCharsets.ISO_8859_1)); // never written: all zeros
			}
			try (RandomAccessFile image = rawImage("r")) {
				image.seek(offset);
				int got = 0;
				int read;
				while (got < count && (read = image.read(bytes, got, count - got)) > 0) {
					got += read;
				}
				return Result.ok(new String(bytes, StandardCharsets.ISO_8859_1));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	@Method(doc = "write(offset, data): writes the bytes at that byte offset (from 0), as many as fit before the end; returns how many it wrote (raw)")
	public Result write(Arguments args) {
		return run(() -> {
			writable();
			long offset = offset(args);
			byte[] data = args.checkString(1).getBytes(StandardCharsets.ISO_8859_1);
			int count = (int) Math.min(data.length, tier.bytes() - offset);
			try (RandomAccessFile image = rawImage("rw")) {
				if (count > 0) {
					image.seek(offset);
					image.write(data, 0, count);
					report("write", null, "offset", offset, "length", (long) count);
				}
				return Result.ok((long) count);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	// ---- open files --------------------------------------------------------------------------

	/**
	 * An open file on an hfs disk (user design, 2026-10-13). It never keeps a host file open while
	 * the program runs: it holds the file's path on the disk, where it's at, a window of the file to
	 * read from ({@link #WINDOW} bytes, refilled as reads move on, so a file's size never costs the
	 * program's memory), and the writes it hasn't committed, as extents over the file. Its own reads
	 * see its writes. Writes reserve the space they'll take, or fail as a full disk does
	 * (a limit of the disk). {@code close} commits them atomically: the new file is built beside the
	 * disk's folder and renamed over the old one, so the file is all old or all new; only when that
	 * worked does the handle drop its buffer (a failure leaves it, to retry). Power lost before
	 * {@code close} loses them, as in real life. How a close went is a result, in its {@code actions}, and
	 * it's gone once that's read (or it stays open, the close having failed). It's a Lua userdata that Styx keeps when the computer
	 * is saved ({@link #persisted}, {@link #restore}).
	 */
	public static final class FileHandle implements Handle {
		/** Styx's name for the kind. */
		public static final String KIND = "modularcomputers.file";
		private final String diskId;
		/** How often its disk had gone to another computer's bus as it was opened ({@link com.payonel.modularcomputers.bus.LastBus#switches}): gone to one since, it's closed. */
		private final long switches;
		private final String path;
		private final String mode;
		/** The file's size when it was opened (the base the writes go over); a reader's grows as the file does. */
		private long base;
		/** The size it will have: the base, truncated by "w", grown by writes. */
		private long length;
		private long position;
		/** Buffered writes, by where they start; never overlapping. */
		private final java.util.TreeMap<Long, byte[]> writes = new java.util.TreeMap<>();
		private long windowStart = -1;
		private byte[] window = new byte[0];
		private boolean open = true;
		/** How its last close went, till its program reads it (null: none waits). */
		private Map<String, Object> result;
		/** The program's memory its buffered writes are charged to, and how much (their bytes). */
		private com.payonel.modularcomputers.runtime.MemoryAccount account = com.payonel.modularcomputers.runtime.MemoryAccount.UNLIMITED;
		private long charged;

		FileHandle(String diskId, long switches, String path, String mode, long base) {
			this.diskId = diskId;
			this.switches = switches;
			this.path = path;
			this.mode = mode;
			this.base = base;
			this.length = mode.startsWith("w") ? 0 : base;
			this.position = mode.startsWith("a") ? length : 0;
		}

		private boolean readable() {
			return mode.startsWith("r") || mode.endsWith("+");
		}

		private boolean writable() {
			return !mode.equals("r");
		}

		/** Its disk, if it's still there (a disk taken out leaves its handles closed). */
		private Disk disk() {
			Disk disk = LIVE.get(diskId);
			if (disk == null || !disk.handles.contains(this) && !adopt(disk)) {
				throw new Refused(CLOSED);
			}
			return disk;
		}

		/** After a restore: the handle joins its disk again, unless another computer had it meanwhile (its buffered writes would go over what that one wrote). */
		private boolean adopt(Disk disk) {
			if (!open || switches != disk.queues.lastBus().switches() || disk.handles.size() >= MAX_HANDLES) {
				return false;
			}
			disk.handles.add(this);
			disk.reserved += reservation();
			return true;
		}

		/** What its buffered writes will add to the disk. */
		private long reservation() {
			return writes.isEmpty() && length == base ? 0 : Math.max(0, length - base);
		}

		/** Open, or closed with its close's result still to be read. */
		@Override
		public boolean isOpen() {
			return open || result != null;
		}

		@Override
		public List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
			return List.of(actions);
		}

		/** How its close went, till it's read: there's one at a time. */
		private final com.payonel.modularcomputers.bus.DeviceQueue actions = new com.payonel.modularcomputers.bus.DeviceQueue() {
			@Override
			public String name() {
				return ACTIONS;
			}

			@Override
			public boolean lossless() {
				return true;
			}

			@Override
			public long capacity() {
				return 1;
			}

			@Override
			public long used() {
				return result == null ? 0 : 1;
			}

			@Override
			public String doc() {
				return "how its close went: {seq, event = \"close\", action (the number its call gave), ok = true}; or ok = false, why (limit: the disk is full; a fault), its why's fields, and call = {args, progress}: nothing written, and it's open still";
			}

			@Override
			public Result read(long max) {
				Map<String, Object> said = result;
				result = null;
				return Result.ok((Object) said);
			}
		};

		/** The program let go of it without closing it (Lua collected it): as a power cut, its writes are gone. */
		@Override
		public void abandon() {
			drop();
		}

		/** Closed without committing (power lost, the disk left): its writes are gone. */
		void drop() {
			Disk disk = LIVE.get(diskId);
			if (open && disk != null && disk.handles.remove(this)) {
				disk.reserved -= reservation();
			}
			open = false;
			clearWrites();
		}

		/** Its buffered writes are gone: their memory goes back to the program. */
		private void clearWrites() {
			writes.clear();
			account.release(charged);
			charged = 0;
		}

		/** After a restore: its buffered writes are charged to the restored program's memory, as they were before. */
		public void chargeTo(com.payonel.modularcomputers.runtime.MemoryAccount restored) {
			account = restored;
			charged = writes.values().stream().mapToLong(write -> write.length).sum();
			restored.force(charged);
		}

		/** The bytes at {@code at}, from the file (through the window) and over them its writes. */
		private byte[] bytesAt(Disk disk, long at, int count) throws IOException {
			count = (int) Math.max(0, Math.min(count, length - at));
			byte[] out = new byte[count];
			int done = 0;
			while (done < count) {
				long here = at + done;
				if (here >= (mode.startsWith("w") ? 0 : base)) {
					break; // past the old file: only writes (or zeros)
				}
				if (here < windowStart || here >= windowStart + window.length) {
					fill(disk, here);
				}
				int take = (int) Math.min(count - done, windowStart + window.length - here);
				if (take <= 0) {
					break;
				}
				System.arraycopy(window, (int) (here - windowStart), out, done, take);
				done += take;
			}
			for (var write : writes.subMap(writes.floorKey(at) != null ? writes.floorKey(at) : at, at + count).entrySet()) {
				long from = Math.max(at, write.getKey());
				long to = Math.min(at + count, write.getKey() + write.getValue().length);
				if (from < to) {
					System.arraycopy(write.getValue(), (int) (from - write.getKey()), out, (int) (from - at), (int) (to - from));
				}
			}
			return out;
		}

		/**
		 * At its end, a reader looks again: what another handle added since is there to read (as a
		 * file read on Linux sees it grow; tail -f).
		 */
		private void grown(Disk disk) throws IOException {
			Path file = disk.resolve(path, false);
			long size = Files.isRegularFile(file) ? Files.size(file) : length;
			if (size > length) {
				base = length = size;
			}
		}

		/** Reads a window of the file around {@code at}: the host file is open only for this. */
		private void fill(Disk disk, long at) throws IOException {
			windowStart = at - at % WINDOW;
			try (RandomAccessFile file = new RandomAccessFile(disk.resolve(path, false).toFile(), "r")) {
				file.seek(windowStart);
				byte[] bytes = new byte[(int) Math.max(0, Math.min(WINDOW, file.length() - windowStart))];
				file.readFully(bytes);
				window = bytes;
			}
		}

		@Method(doc = "read(n): up to n bytes (at most " + MAX_READ + "), or nil at the end")
		public Result read(Arguments args) {
			if (!readable()) {
				return Result.fail(com.payonel.modularcomputers.runtime.Failure.badState(HANDLE, "", "readable"));
			}
			int count = (int) Math.clamp(args.checkInteger(0), 0, MAX_READ);
			try {
				Disk disk = disk();
				if (position >= length && mode.equals("r")) {
					grown(disk);
				}
				if (position >= length) {
					return Result.ok((Object) null); // (the end: nil)
				}
				byte[] bytes = bytesAt(disk, position, count);
				position += bytes.length;
				return Result.ok(new String(bytes, StandardCharsets.ISO_8859_1));
			} catch (Refused e) {
				return Result.fail(e.failure);
			} catch (IOException e) {
				return Result.fail(com.payonel.modularcomputers.runtime.Failure.ioError(PART, e));
			}
		}

		@Method(doc = "write(data): writes bytes where the file is at (at the end, opened to append); they take effect at close")
		public Result write(Arguments args) {
			if (!writable()) {
				return Result.fail(com.payonel.modularcomputers.runtime.Failure.badState(HANDLE, "", "writable"));
			}
			byte[] data = args.checkString(0).getBytes(StandardCharsets.ISO_8859_1);
			try {
				Disk disk = disk();
				long at = mode.startsWith("a") ? length : position;
				long newLength = Math.max(length, at + data.length);
				long before = reservation();
				long grows = Math.max(0, newLength - base) - before;
				// The buffer is the program's memory, held outside its VM: charged up front, the
				// excess back once it's merged (an overwrite of what's buffered costs nothing more).
				var payer = args.account();
				if (charged > 0 && payer != account) {
					account.release(charged); // another program's now: what it holds moves with it
					payer.force(charged);
				}
				account = payer;
				if (!payer.charge(data.length)) {
					return Result.fail(com.payonel.modularcomputers.runtime.Failure.limit("memory", payer.limit())); // nothing written, the program's buffer as it was
				}
				try {
					disk.reserve(grows); // refuses, a limit of the disk: nothing written, the program's buffer as it was
				} catch (Refused e) {
					payer.release(data.length);
					throw e;
				}
				long added = put(at, data);
				payer.release(data.length - added);
				charged += added;
				length = newLength;
				position = at + data.length;
				return Result.ok();
			} catch (Refused e) {
				return Result.fail(e.failure);
			}
		}

		/** Lays {@code data} over the buffered writes at {@code at}, merging what it touches; returns how much the buffer grew. */
		private long put(long at, byte[] data) {
			long start = at;
			long end = at + data.length;
			Long from = writes.floorKey(at);
			if (from != null && from + writes.get(from).length >= at) {
				start = from;
			}
			for (var write : writes.subMap(start, true, end, true).entrySet()) {
				end = Math.max(end, write.getKey() + write.getValue().length);
			}
			byte[] merged = new byte[(int) (end - start)];
			long had = 0;
			for (var write : List.copyOf(writes.subMap(start, true, end, true).entrySet())) {
				System.arraycopy(write.getValue(), 0, merged, (int) (write.getKey() - start), write.getValue().length);
				writes.remove(write.getKey());
				had += write.getValue().length;
			}
			System.arraycopy(data, 0, merged, (int) (at - start), data.length);
			writes.put(start, merged);
			return merged.length - had;
		}

		@Method(doc = "seek([whence[, offset]]): moves to offset from \"set\" (the start), \"cur\" (the default) or \"end\"; returns where it is")
		public Result seek(Arguments args) {
			String whence = args.optString(0, "cur").toLowerCase(Locale.ROOT);
			long offset = args.optInteger(1, 0);
			long from = switch (whence) {
				case "set" -> 0;
				case "cur" -> position;
				case "end" -> length;
				default -> -1;
			};
			if (from < 0) {
				return Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, whence, "whence"));
			}
			if (from + offset < 0) {
				return Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(2, offset, "offset")); // (before the start)
			}
			try {
				disk();
			} catch (Refused e) {
				return Result.fail(e.failure);
			}
			position = from + offset;
			return Result.ok(position);
		}

		private static final String CLOSE = "close";

		@Method(doc = "close(): commits what was written, all at once (the file is all old or all new), and closes. Returns its number, its result in actions: {event = \"close\", action, ok = true}, or why not, and it stays open, its writes kept")
		public Result close(Arguments args) {
			if (open && result != null) {
				return Result.fail(com.payonel.modularcomputers.runtime.Failure.limit(com.payonel.modularcomputers.bus.DeviceQueue.ACTIONS, actions.capacity())); // (one that failed: how it did is read first)
			}
			Disk disk;
			try {
				disk = disk();
			} catch (Refused e) {
				return Result.fail(e.failure); // (closed already, or its disk gone)
			}
			long number = disk.queues.next();
			com.payonel.modularcomputers.runtime.Failure why = committed(disk);
			result = new LinkedHashMap<>();
			result.put("seq", disk.queues.next());
			result.putAll(DeviceQueues.ofAction(why == null ? DeviceQueues.done(CLOSE, null) : DeviceQueues.failed(CLOSE, why, NOTHING_WRITTEN), number, Map.of()));
			return Result.ok(number);
		}

		/** A failed close's call: its arguments (none), and how much was written (none: a commit is all or nothing). */
		private static final Map<String, Object> NOTHING_WRITTEN = java.util.Collections.unmodifiableMap(DeviceQueues.call(List.of(), 0L));

		/** Commits it and closes it: null, or why it couldn't, and it's as it was. */
		private com.payonel.modularcomputers.runtime.Failure committed(Disk disk) {
			try {
				if (writable() && (!writes.isEmpty() || length != base)) {
					commit(disk); // (its reservation becomes the file's space)
				} else {
					disk.reserved -= reservation();
				}
			} catch (Refused e) {
				return e.failure;
			} catch (IOException e) {
				return com.payonel.modularcomputers.runtime.Failure.ioError(PART, e);
			}
			disk.handles.remove(this);
			open = false;
			clearWrites();
			return null;
		}

		/** Builds the new file beside the disk's folder and renames it over the old one, in one step. */
		private void commit(Disk disk) throws IOException {
			Path target = disk.resolve(path, false);
			long current = Files.isRegularFile(target) ? Files.size(target) : 0;
			// The space it takes now (the file may have changed meanwhile); its own reservation is given back as it goes.
			long reservation = reservation();
			disk.reserved -= reservation;
			try {
				disk.grow(length - current);
			} catch (Refused e) {
				disk.reserved += reservation; // nothing changed: the program can retry
				throw e;
			}
			Path scratch = Files.createTempFile(disk.scratch(), "commit", ".tmp");
			try {
				try (RandomAccessFile out = new RandomAccessFile(scratch.toFile(), "rw")) {
					if (!mode.startsWith("w") && Files.isRegularFile(target)) {
						try (var in = Files.newInputStream(target)) {
							byte[] chunk = new byte[64 * 1024];
							long left = Math.min(base, length);
							int got;
							while (left > 0 && (got = in.read(chunk, 0, (int) Math.min(chunk.length, left))) > 0) {
								out.write(chunk, 0, got);
								left -= got;
							}
						}
					}
					out.setLength(length);
					for (var write : writes.entrySet()) {
						out.seek(write.getKey());
						out.write(write.getValue());
					}
				}
				// (the move into its directory changes the directory's time on the host: a write isn't an
				// entry made, so its time stays as it was)
				java.nio.file.attribute.FileTime directory = Files.getLastModifiedTime(target.getParent());
				Files.move(scratch, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
				Files.setLastModifiedTime(target.getParent(), directory);
				disk.report("modify", path);
			} catch (IOException e) {
				Files.deleteIfExists(scratch);
				disk.grow(current - length); // undo: nothing was committed
				disk.reserved += reservation;
				throw e;
			}
			windowStart = -1;
		}

		/** What Styx keeps of it: everything above, but the window (read again as needed). */
		@Override
		public String persistKind() {
			return KIND;
		}

		@Override
		public byte[] persisted() {
			try (var bytes = new java.io.ByteArrayOutputStream(); var out = new java.io.DataOutputStream(bytes)) {
				out.writeInt(1);
				out.writeUTF(diskId);
				out.writeLong(switches);
				out.writeUTF(path);
				out.writeUTF(mode);
				out.writeLong(base);
				out.writeLong(length);
				out.writeLong(position);
				out.writeBoolean(open);
				out.writeInt(writes.size());
				for (var write : writes.entrySet()) {
					out.writeLong(write.getKey());
					out.writeInt(write.getValue().length);
					out.write(write.getValue());
				}
				keep(out);
				out.flush();
				return bytes.toByteArray();
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}

		/** Its close's result, if it waits: its fields (words, numbers), but its call, always {@link #NOTHING_WRITTEN}. */
		private void keep(java.io.DataOutputStream out) throws IOException {
			out.writeBoolean(result != null);
			if (result == null) {
				return;
			}
			Map<String, Object> fields = new LinkedHashMap<>(result);
			fields.remove("call");
			out.writeInt(fields.size());
			for (var field : fields.entrySet()) {
				out.writeUTF(field.getKey());
				boolean number = field.getValue() instanceof Long;
				out.writeBoolean(number);
				if (number) {
					out.writeLong((Long) field.getValue());
				} else {
					out.writeUTF(String.valueOf(field.getValue()));
				}
			}
		}

		private static Map<String, Object> kept(java.io.DataInputStream in) throws IOException {
			if (!in.readBoolean()) {
				return null;
			}
			Map<String, Object> fields = new LinkedHashMap<>();
			for (int left = in.readInt(); left > 0; left--) {
				String field = in.readUTF();
				fields.put(field, in.readBoolean() ? (Object) in.readLong() : in.readUTF());
			}
			boolean ok = Boolean.parseBoolean(String.valueOf(fields.get("ok")));
			fields.put("ok", ok);
			if (!ok) {
				fields.put("call", NOTHING_WRITTEN);
			}
			return fields;
		}

		/** A handle again, from {@link #persisted}: it joins its disk at its next use. */
		public static FileHandle restore(byte[] saved) {
			try (var in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(saved))) {
				in.readInt();
				String diskId = in.readUTF();
				long switches = in.readLong();
				String path = in.readUTF();
				String mode = in.readUTF();
				FileHandle handle = new FileHandle(diskId, switches, path, mode, in.readLong());
				handle.length = in.readLong();
				handle.position = in.readLong();
				handle.open = in.readBoolean();
				int count = in.readInt();
				for (int i = 0; i < count; i++) {
					long at = in.readLong();
					byte[] data = new byte[in.readInt()];
					in.readFully(data);
					handle.writes.put(at, data);
				}
				handle.result = kept(in);
				return handle;
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
	}
}
