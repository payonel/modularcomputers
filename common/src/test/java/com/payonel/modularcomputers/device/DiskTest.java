package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.machine.Cpu;
import com.payonel.modularcomputers.machine.CpuTier;
import com.payonel.modularcomputers.machine.Eeprom;
import com.payonel.modularcomputers.machine.Hardware;
import com.payonel.modularcomputers.machine.Machine;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.Program;
import com.payonel.modularcomputers.runtime.Handle;
import com.payonel.modularcomputers.runtime.Result;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A disk serves its files (hfs, how it comes): programs open a file and get a handle to read and
 * write through, and the files are real files on the host, written at once. Formatted raw, it's
 * sectors in one image file.
 */
class DiskTest {
	@TempDir
	Path world;

	private final Machine machine = new Machine(new Motherboard(Hardware.computer(), new Bus()));
	private final List<Object> seen = new ArrayList<>();
	private Disk disk;

	@AfterEach
	void powerDown() {
		if (machine.isPowered()) {
			machine.pressPower();
		}
	}

	private Path storage() {
		return world.resolve("disks").resolve("d1");
	}

	private void run(DiskTier tier, Program program) {
		disk = new Disk(tier, storage());
		machine.board().setCpu(new Cpu(CpuTier.TIER_3));
		new com.payonel.modularcomputers.machine.TestBus(machine).disk(disk);
		machine.board().setEeprom(new Eeprom(program));
		machine.pressPower();
		for (int i = 0; i < 20 && machine.runner().isPresent(); i++) {
			machine.tick();
		}
	}

	/**
	 * A file the host found missing (gone under a call, between its checks) is named by its path on
	 * the disk, never the host's: that path is the world save's place on the server.
	 */
	@Test
	void aFileTheHostFindsMissingIsNamedByItsPathOnTheDisk() {
		disk = new Disk(DiskTier.TIER_1, storage());
		Path host = storage().resolve("a").resolve("b");
		Result missing = disk.run(() -> {
			throw new java.io.UncheckedIOException(new java.nio.file.NoSuchFileException(host.toString()));
		});
		assertThat(missing.failure().table()).isEqualTo(java.util.Map.of("why", "not_found", "kind", "file", "value", "/a/b"));
		disk.retire();
	}

	/** The disk on board {@code id}'s bus (off: taking it is enough). */
	private Machine cabled(java.util.UUID id) {
		Machine board = new Machine(new Motherboard(Hardware.computer(), new Bus()));
		board.board().idFrom(() -> id);
		board.board().setCpu(new Cpu(CpuTier.TIER_3));
		new com.payonel.modularcomputers.machine.TestBus(board).cable("id:disk", disk);
		return board;
	}

	/**
	 * A file a saved program has open goes on as its computer's back; but not once another computer had
	 * the disk (the user's: it started over), or its writes would go over what that one wrote.
	 */
	@Test
	void aSavedProgramsOpenFileIsClosedOnceAnotherComputerHadItsDisk() throws Exception {
		java.util.UUID first = java.util.UUID.randomUUID();
		disk = new Disk(DiskTier.TIER_1, storage());
		Machine owner = cabled(first);
		var args = new com.payonel.modularcomputers.runtime.Arguments(List.of("/log", "w"));
		for (boolean switched : new boolean[] {false, true}) {
			Disk.FileHandle file = (Disk.FileHandle) disk.open(args).first();
			file.write(new com.payonel.modularcomputers.runtime.Arguments(List.of("the first's")));
			byte[] saved = file.persisted();
			disk.suspend();
			owner.unload();
			if (switched) {
				Files.writeString(storage().resolve("log"), "the second's");
				cabled(java.util.UUID.randomUUID()).unload();
			}
			owner = cabled(first);
			Result closed = Disk.FileHandle.restore(saved).close(new com.payonel.modularcomputers.runtime.Arguments(List.of()));
			assertThat(closed.failed()).isEqualTo(switched);
			assertThat(Files.readString(storage().resolve("log"))).isEqualTo(switched ? "the second's" : "the first's");
		}
		owner.unload();
		disk.retire();
	}

	/** What a call acts on in the wrong state is one shape, bad_state {of, value, expected}: the call is fine, what's there isn't. */
	@Test
	void whatsThereInTheWrongStateIsABadState() {
		run(DiskTier.TIER_1, board -> {
			board.invoke("sata:0", "mkdir", "/d");
			board.invoke("sata:0", "mkdir", "/d/e");
			seen.add(board.invoke("sata:0", "mkdir", "/d").failure().table());
			seen.add(board.invoke("sata:0", "remove", "/d").failure().table());
			seen.add(board.invoke("sata:0", "open", "/d", "w").failure().table());
			seen.add(board.invoke("sata:0", "remove", "/").failure().table());
			seen.add(board.invoke("sata:0", "rename", "/d", "/d/e/f").failure().table());
			Handle out = (Handle) board.invoke("sata:0", "open", "/f", "w").first();
			seen.add(board.invoke(out, "read", 1).failure().table());
			board.invoke(out, "close");
			Handle in = (Handle) board.invoke("sata:0", "open", "/f").first();
			seen.add(board.invoke(in, "write", "x").failure().table());
			seen.add(board.invoke(in, "seek", "set", -1).failure().table());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).containsExactly(
			Map.of("why", "bad_state", "of", "path", "value", "/d", "expected", "absent"),
			Map.of("why", "bad_state", "of", "path", "value", "/d", "expected", "empty"),
			Map.of("why", "bad_state", "of", "path", "value", "/d", "expected", "file"),
			Map.of("why", "bad_state", "of", "path", "value", "/", "expected", "not_root"),
			Map.of("why", "bad_state", "of", "path", "value", "/d/e/f", "expected", "outside_source"),
			Map.of("why", "bad_state", "of", "handle", "value", "", "expected", "readable"),
			Map.of("why", "bad_state", "of", "handle", "value", "", "expected", "writable"),
			Map.of("why", "bad_argument", "argument", 2L, "value", -1L, "expected", "offset"));
	}

	@Test
	void aSymbolicLinkIsAFileOnTheDiskInCifssFormatAndCallsThatMeetOneReparse() throws Exception {
		run(DiskTier.TIER_1, board -> {
			board.invoke("sata:0", "mkdir", "/real");
			seen.add(board.invoke("sata:0", "symlink", "/real", "/to").failed());
			seen.add(board.invoke("sata:0", "readlink", "/to").first());
			seen.add(board.invoke("sata:0", "stat", "/to", true).first());
			seen.add(board.invoke("sata:0", "list", "/", true).first());
			seen.add(board.invoke("sata:0", "open", "/to/f", "w").failure().table()); // on the way: the OS follows it
			seen.add(board.invoke("sata:0", "stat", "/to").failure().table()); // at the end, following
			seen.add(board.invoke("sata:0", "symlink", "x", "/to").failure().table());
			seen.add(board.invoke("sata:0", "readlink", "/real").failure().table());
			seen.add(board.invoke("sata:0", "rename", "/to", "/moved").failed());
			seen.add(board.invoke("sata:0", "remove", "/moved").failed()); // the link, not what it points to
			seen.add(board.invoke("sata:0", "stat", "/real").first() != null);
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen.get(0)).isEqualTo(false);
		assertThat(seen.get(1)).isEqualTo("/real");
		assertThat(seen.get(2)).isEqualTo(Map.of("type", "link", "size", 5L, "target", "/real",
			"modified", ((Map<?, ?>) seen.get(2)).get("modified")));
		assertThat(seen.get(3)).isEqualTo(List.of(Map.of("name", "real", "type", "directory"), Map.of("name", "to", "type", "link")));
		assertThat(seen.get(4)).isEqualTo(Map.of("why", "symbolic_link", "at", "/to", "target", "/real"));
		assertThat(seen.get(5)).isEqualTo(Map.of("why", "symbolic_link", "at", "/to", "target", "/real"));
		assertThat(seen.get(6)).isEqualTo(Map.of("why", "bad_state", "of", "path", "value", "/to", "expected", "absent"));
		assertThat(seen.get(7)).isEqualTo(Map.of("why", "bad_state", "of", "path", "value", "/real", "expected", "link"));
		assertThat(seen.subList(8, 11)).containsExactly(false, false, true);
		assertThat(Files.exists(storage().resolve("moved"))).isFalse();
	}

	/**
	 * A path is the program's bytes, UTF-8 (the user's: text in any language): its host files are
	 * named in the text it spells, so players see the names the program wrote, and the names it gives
	 * back (list, its changes, a link met) are the same bytes. A name that isn't UTF-8 names nothing.
	 */
	@Test
	void aPathIsUtf8AndItsHostFilesAreNamedInItsText() throws Exception {
		String dir = com.payonel.modularcomputers.runtime.ProgramText.bytes("/café");
		String file = com.payonel.modularcomputers.runtime.ProgramText.bytes("/café/日本.txt");
		String link = com.payonel.modularcomputers.runtime.ProgramText.bytes("/リンク");
		run(DiskTier.TIER_1, board -> {
			seen.add(board.invoke("sata:0", "mkdir", dir).failed());
			Handle handle = (Handle) board.invoke("sata:0", "open", file, "w").first();
			board.invoke(handle, "write", "hi");
			board.invoke(handle, "close");
			seen.add(board.invoke("sata:0", "list", dir).first());
			seen.add(board.invoke("sata:0", "list", "/", true).first());
			seen.add(board.invoke("sata:0", "symlink", dir, link).failed());
			seen.add(board.invoke("sata:0", "stat", link + com.payonel.modularcomputers.runtime.ProgramText.bytes("/日本.txt")).failure().table());
			seen.add(board.invoke("sata:0", "mkdir", "/\u00ff").failure().table()); // (a byte 0xFF: no UTF-8)
			seen.add(com.payonel.modularcomputers.machine.Reads.next(board, "sata:0", "events")); // (its first change: the directory made)
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen.get(0)).isEqualTo(false);
		assertThat(seen.get(1)).isEqualTo(List.of(com.payonel.modularcomputers.runtime.ProgramText.bytes("日本.txt")));
		assertThat(seen.get(2)).isEqualTo(List.of(Map.of("name", com.payonel.modularcomputers.runtime.ProgramText.bytes("café"), "type", "directory")));
		assertThat(seen.get(3)).isEqualTo(false);
		assertThat(seen.get(4)).isEqualTo(Map.of("why", "symbolic_link", "at", link, "target", dir));
		assertThat(seen.get(5)).isEqualTo(Map.of("why", "bad_argument", "argument", 1L, "value", "/\u00ff", "expected", "name"));
		assertThat(seen.get(6)).isEqualTo(Map.of("event", "create", "path", dir));
		assertThat(Files.readString(storage().resolve("café").resolve("日本.txt"))).as("named on the host in its text").isEqualTo("hi");
	}

	@Test
	void statSaysWhatAPathIsByItsKindEachKindsFieldsAllThere() throws Exception {
		run(DiskTier.TIER_1, board -> {
			board.invoke("sata:0", "mkdir", "/dir");
			Handle out = (Handle) board.invoke("sata:0", "open", "/file", "w").first();
			board.invoke(out, "write", "hello");
			board.invoke(out, "close");
			board.invoke("sata:0", "symlink", "/dir", "/to");
			seen.add(board.invoke("sata:0", "stat", "/file").first());
			seen.add(board.invoke("sata:0", "stat", "/dir").first());
			seen.add(board.invoke("sata:0", "stat", "/").first());
			seen.add(board.invoke("sata:0", "stat", "/to", true).first());
			seen.add(board.invoke("sata:0", "stat", "/file", true).first()); // nofollow on what isn't a link: as without
			seen.add(board.invoke("sata:0", "stat", "/to").failure().table()); // followed: the OS's, from the link's target
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(stat(0)).containsOnlyKeys("type", "size", "modified")
			.containsEntry("type", "file").containsEntry("size", 5L);
		assertThat(stat(1)).containsOnlyKeys("type", "size", "modified")
			.containsEntry("type", "directory").containsEntry("size", 0L);
		assertThat(seen.get(2)).isEqualTo(Map.of("type", "directory", "size", 0L, "modified", 0L));
		assertThat(stat(3)).containsOnlyKeys("type", "size", "target", "modified")
			.containsEntry("type", "link").containsEntry("size", 4L).containsEntry("target", "/dir");
		assertThat(stat(4)).containsOnlyKeys("type", "size", "modified").containsEntry("type", "file");
		assertThat(seen.get(5)).isEqualTo(Map.of("why", "symbolic_link", "at", "/to", "target", "/dir"));
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> stat(int seen) {
		return (Map<String, Object>) this.seen.get(seen);
	}

	@Test
	void aLinksFileIsCifssMinshallFrenchSymlink() throws Exception {
		run(DiskTier.TIER_1, board -> {
			board.invoke("sata:0", "symlink", "a/b", "/l");
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		byte[] bytes = Files.readAllBytes(storage().resolve("l"));
		String text = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
		assertThat(bytes).hasSize(Disk.LINK_SIZE);
		// XSym, the length, the target's MD5, the target, padding (md5("a/b"))
		assertThat(text).startsWith("XSym\n0003\n" + java.util.HexFormat.of().formatHex(
			java.security.MessageDigest.getInstance("MD5").digest("a/b".getBytes())) + "\na/b\n ");
		assertThat(Files.isSymbolicLink(storage().resolve("l"))).as("never a host link").isFalse();
	}

	@Test
	void aFileWrittenThroughItsHandleIsARealFileOnTheHost() throws Exception {
		run(DiskTier.TIER_1, board -> {
			seen.add(board.invoke("sata:0", "getMode").first());
			seen.add(board.invoke("sata:0", "mkdir", "/notes").failed());
			Handle file = (Handle) board.invoke("sata:0", "open", "/notes/hello.txt", "w").first();
			seen.add(board.invoke(file, "write", "hello ").failed());
			seen.add(file.isOpen());
			// Made at open, empty; the writes take effect at close, all at once (user design, 2026-10-13).
			seen.add(read(storage().resolve("notes/hello.txt")));
			board.invoke(file, "write", "disk\n");
			board.invoke(file, "close");
			seen.add(board.invoke(file, "write", "more").failure().table());
			Handle again = (Handle) board.invoke("sata:0", "open", "/notes/hello.txt").first();
			seen.add(board.invoke(again, "read", 5).first());
			seen.add(board.invoke(again, "seek", "set", 6).first());
			seen.add(board.invoke(again, "read", 100).first());
			seen.add(board.invoke(again, "read", 100).first());
			seen.add(board.invoke("sata:0", "list", "/").first());
			seen.add(board.invoke("sata:0", "list", "/notes").first());
			seen.add(board.invoke("sata:0", "stat", "/notes/hello.txt").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).containsExactly("hfs", false, false, true, "", Map.of("why", "bad_state", "of", "handle", "value", "", "expected", "open"), "hello", 6L, "disk\n", null,
			List.of("notes/"), List.of("hello.txt"), seen.get(12));
		@SuppressWarnings("unchecked")
		Map<String, Object> stat = (Map<String, Object>) seen.get(12);
		assertThat(stat).containsEntry("size", 11L).containsEntry("type", "file");
		assertThat(Files.readString(storage().resolve("notes/hello.txt"))).isEqualTo("hello disk\n");
	}

	/** A program's memory with room for {@code cap} bytes, counting what's charged to it. */
	private static final class Account implements com.payonel.modularcomputers.runtime.MemoryAccount {
		final long cap;
		long held;

		Account(long cap) {
			this.cap = cap;
		}

		@Override
		public boolean charge(long bytes) {
			if (held + bytes > cap) {
				return false;
			}
			held += bytes;
			return true;
		}

		@Override
		public void force(long bytes) {
			held += bytes;
		}

		@Override
		public void release(long bytes) {
			held -= bytes;
		}
	}

	@Test
	void aHandlesBufferedWritesAreChargedToTheProgramsMemory() {
		disk = new Disk(DiskTier.TIER_1, storage());
		Account account = new Account(10_000);
		String chunk = "x".repeat(4000);
		Disk.FileHandle file = (Disk.FileHandle) disk.open(new com.payonel.modularcomputers.runtime.Arguments(List.of("/f", "w"))).first();
		java.util.function.Function<Object[], com.payonel.modularcomputers.runtime.Result> write = values ->
			file.write(new com.payonel.modularcomputers.runtime.Arguments(List.of(values), account));
		assertThat(write.apply(new Object[] {chunk}).failed()).isFalse();
		assertThat(account.held).isEqualTo(4000);
		file.seek(new com.payonel.modularcomputers.runtime.Arguments(List.of("set", 0L)));
		write.apply(new Object[] {chunk});
		assertThat(account.held).as("overwriting what's buffered costs nothing more").isEqualTo(4000);
		write.apply(new Object[] {chunk});
		assertThat(account.held).isEqualTo(8000);
		var refused = write.apply(new Object[] {chunk});
		assertThat(List.of(refused.error(), refused.failure().get("of"))).as("no room: a limit of its memory (ENOMEM), nothing written").isEqualTo(List.of("limit", "memory"));
		assertThat(account.held).isEqualTo(8000);
		assertThat(file.close(new com.payonel.modularcomputers.runtime.Arguments(List.of())).failed()).isFalse();
		assertThat(account.held).as("committed: given back").isZero();
	}

	@Test
	void aHandleTheProgramLetGoOfGivesBackItsMemoryAndSpace() {
		disk = new Disk(DiskTier.TIER_1, storage());
		Account account = new Account(100_000);
		long used = (long) disk.getUsed(new com.payonel.modularcomputers.runtime.Arguments(List.of())).first();
		Disk.FileHandle file = (Disk.FileHandle) disk.open(new com.payonel.modularcomputers.runtime.Arguments(List.of("/g", "w"))).first();
		file.write(new com.payonel.modularcomputers.runtime.Arguments(List.of("y".repeat(5000)), account));
		file.abandon();
		assertThat(account.held).isZero();
		assertThat(file.isOpen()).isFalse();
		assertThat(disk.getUsed(new com.payonel.modularcomputers.runtime.Arguments(List.of())).first()).as("its reservation too").isEqualTo(used + 512);
	}

	/**
	 * A file's close and a setMode are actions: a number at once, how it went in {@code actions} (the
	 * handle's own, the disk's); the handle's gone once its close's is read, kept through a save till then.
	 */
	@Test
	void aCloseAndASetModeAreActionsWithResults() throws Exception {
		disk = new Disk(DiskTier.TIER_1, storage());
		disk.accepting(true);
		var none = new com.payonel.modularcomputers.runtime.Arguments(List.of());
		Disk.FileHandle file = (Disk.FileHandle) disk.open(new com.payonel.modularcomputers.runtime.Arguments(List.of("/a", "w"))).first();
		file.write(new com.payonel.modularcomputers.runtime.Arguments(List.of("kept")));
		file.close(none);
		Object before = disk.getUsed(none).first();
		file = (Disk.FileHandle) disk.open(new com.payonel.modularcomputers.runtime.Arguments(List.of("/a", "w"))).first();
		file.write(new com.payonel.modularcomputers.runtime.Arguments(List.of("much more than it held")));
		Path scratch = storage().resolveSibling("d1.tmp");
		Files.deleteIfExists(scratch);
		Files.writeString(scratch, "in the way"); // (the host can't build the new file)
		Object failing = file.close(none).first();
		assertThat(file.close(none).failure()).as("closed, whatever came of it").isEqualTo(Disk.CLOSED);
		assertThat(Files.readString(storage().resolve("a"))).as("the file as it was").isEqualTo("kept");
		assertThat(disk.getUsed(none).first()).as("its space given back").isEqualTo(before);
		@SuppressWarnings("unchecked")
		Map<String, Object> failed = (Map<String, Object>) Disk.FileHandle.restore(file.persisted()).queues().getFirst().read(1).first();
		assertThat(failed).as("the same after a load").isEqualTo(file.queues().getFirst().read(1).first());
		assertThat(failed).containsEntry("event", "close").containsEntry("action", failing).containsEntry("ok", false).containsEntry("why", "fault")
			.containsEntry("condition", "io_error").containsEntry("call", Map.of("args", List.of(), "progress", 0L));
		assertThat(file.isOpen()).as("gone, its result read").isFalse();
		Files.delete(scratch);
		file = (Disk.FileHandle) disk.open(new com.payonel.modularcomputers.runtime.Arguments(List.of("/a", "w"))).first();
		file.write(new com.payonel.modularcomputers.runtime.Arguments(List.of("new")));
		Object number = file.close(none).first();
		assertThat(Files.readString(storage().resolve("a"))).isEqualTo("new");
		assertThat(file.close(none).failure()).as("closed already").isEqualTo(Disk.CLOSED);
		Disk.FileHandle loaded = Disk.FileHandle.restore(file.persisted());
		for (Disk.FileHandle one : List.of(file, loaded)) {
			assertThat(one.isOpen()).as("its result waits").isTrue();
			@SuppressWarnings("unchecked")
			Map<String, Object> closed = (Map<String, Object>) one.queues().getFirst().read(1).first();
			assertThat(closed).containsEntry("event", "close").containsEntry("action", number).containsEntry("ok", true).hasSize(4);
			assertThat(one.isOpen()).isFalse();
		}
		assertThat(disk.setMode(new com.payonel.modularcomputers.runtime.Arguments(List.of("fat"))).error()).as("refused: no action").isEqualTo("bad_argument");
		Object format = disk.setMode(new com.payonel.modularcomputers.runtime.Arguments(List.of("raw"))).first();
		assertThat(com.payonel.modularcomputers.machine.Reads.raw(disk, "actions")).isEqualTo(Map.of("seq", (Long) format + 2, "event", "setMode", "action", format, "ok", true)); // (its format's event between)
		assertThat(com.payonel.modularcomputers.machine.Reads.raw(disk, "actions")).isNull();
		disk.retire();
	}

	private static String read(Path path) {
		try {
			return Files.readString(path);
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	@Test
	void pathsCantClimbOutOfTheDisk() throws Exception {
		run(DiskTier.TIER_1, board -> {
			Handle file = (Handle) board.invoke("sata:0", "open", "/../../escape.txt", "w").first();
			board.invoke(file, "write", "x");
			board.invoke(file, "close");
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(world.resolve("escape.txt")).doesNotExist();
		assertThat(storage().resolve("escape.txt")).hasContent("x");
	}

	@Test
	void itRefusesWhatDoesntFitAndCountsEachFile() {
		run(DiskTier.TIER_1, board -> {
			Handle file = (Handle) board.invoke("sata:0", "open", "/big", "w").first();
			seen.add(board.invoke("sata:0", "getUsed").first());
			seen.add(board.invoke(file, "write", "x".repeat(4096)).failed());
			seen.add(board.invoke("sata:0", "getUsed").first());
			long room = DiskTier.TIER_1.bytes() - (Long) board.invoke("sata:0", "getUsed").first();
			// Writes go 4096 at a time; fill it up, then one byte more fails.
			while (room > 0) {
				int chunk = (int) Math.min(room, 3000);
				board.invoke(file, "write", "y".repeat(chunk));
				room -= chunk;
			}
			seen.add(board.invoke(file, "write", "z").error());
			board.invoke(file, "close");
			board.invoke("sata:0", "remove", "/big");
			seen.add(board.invoke("sata:0", "getUsed").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).containsExactly((long) Disk.ENTRY, false, (long) Disk.ENTRY + 4096, "limit", 0L);
	}

	@Test
	void openFilesCloseWhenTheDiskLosesPower() {
		Handle[] kept = new Handle[1];
		run(DiskTier.TIER_1, board -> {
			kept[0] = (Handle) board.invoke("sata:0", "open", "/a", "w").first();
			board.waitForInterrupt(1000);
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(kept[0].isOpen()).isTrue();
		machine.pressPower(); // off
		assertThat(kept[0].isOpen()).isFalse();
	}

	@Test
	void aProgramThatPowersOffLeavesNoFilesOpen() {
		Handle[] kept = new Handle[1];
		run(DiskTier.TIER_1, board -> {
			kept[0] = (Handle) board.invoke("sata:0", "open", "/a", "w").first();
			board.poweroff();
		});
		assertThat(kept[0].isOpen()).as("its program's gone: what it held goes too").isFalse();
	}

	@Test
	void formattingRawGivesBytesByOffsetInOneImageFileAndBackErasesIt() {
		long size = DiskTier.TIER_1.bytes();
		run(DiskTier.TIER_1, board -> {
			seen.add(board.invoke("sata:0", "write", 0, "x").failure().table()); // an hfs disk: its filesystem owns it
			Handle file = (Handle) board.invoke("sata:0", "open", "/a", "w").first();
			seen.add(board.invoke("sata:0", "setMode", "raw").failed());
			seen.add(file.isOpen());
			seen.add(board.invoke("sata:0", "open", "/a", "w").failure().table());
			seen.add(board.invoke("sata:0", "write", 1000, "boot").first());
			seen.add(board.invoke("sata:0", "read", 998, 8).first()); // (never written: zeros)
			seen.add(board.invoke("sata:0", "write", size - 2, "tail").first()); // as many as fit
			seen.add(board.invoke("sata:0", "read", size - 2, 10).first());
			seen.add(board.invoke("sata:0", "read", size, 1).first()); // the end
			seen.add(board.invoke("sata:0", "read", size + 1, 1).failure().table());
			seen.add(board.invoke("sata:0", "setMode", "hfs").failed());
			seen.add(board.invoke("sata:0", "list", "/").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).containsExactly(Map.of("why", "denied", "reason", "hfs_disk", "value", ""), false, false, Map.of("why", "denied", "reason", "raw_disk", "value", ""),
			4L, "\0\0boot\0\0", 2L, "ta", null, Map.of("why", "not_found", "kind", "offset", "value", size + 1), false, List.of());
		assertThat(storage().resolveSibling("d1.img")).doesNotExist();
	}

	@Test
	void nothingAProgramNamesReachesOutsideTheDisksFolder() throws Exception {
		Files.createDirectories(world.resolve("disks"));
		Files.writeString(world.resolve("secret.txt"), "the host's");
		run(DiskTier.TIER_1, board -> {
			for (String path : List.of("../../secret.txt", "/../../../secret.txt", "a/../../..//secret.txt", "../d1/../../secret.txt")) {
				// Relative or absolute, a path starts at the disk's root, and .. at the root stays there.
				seen.add(board.invoke("sata:0", "open", path).error());
			}
			for (String name : List.of("C:x", "a\\b", "nul", "con.txt", "trailing.", "trailing ")) {
				seen.add(board.invoke("sata:0", "open", name, "w").error());
			}
			Handle file = (Handle) board.invoke("sata:0", "open", "../../escape.txt", "w").first();
			board.invoke(file, "write", "stays in");
			board.invoke(file, "close");
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen.subList(0, 4)).allMatch(error -> "not_found".equals(error)); // (a file, as the disk's own path finds it)
		assertThat(seen.subList(4, 10)).allMatch(error -> "bad_argument".equals(error)); // (a name a host could read as more)
		assertThat(Files.readString(storage().resolve("escape.txt"))).as("written inside the disk").isEqualTo("stays in");
		assertThat(Files.exists(world.resolve("escape.txt"))).isFalse();
	}

	@Test
	void aLinkOnTheHostCantTakeItOutside() throws Exception {
		Files.createDirectories(storage());
		Files.writeString(world.resolve("secret.txt"), "the host's");
		Files.createSymbolicLink(storage().resolve("link"), world);
		run(DiskTier.TIER_1, board -> {
			seen.add(board.invoke("sata:0", "open", "/link/secret.txt").error());
			seen.add(board.invoke("sata:0", "open", "/link/new.txt", "w").error());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).allMatch(error -> "bad_argument".equals(error)); // (a path outside the disk)
		assertThat(Files.exists(world.resolve("new.txt"))).isFalse();
	}

	@Test
	void aBigFileIsReadThroughASmallWindow() throws Exception {
		Files.createDirectories(storage());
		StringBuilder text = new StringBuilder();
		for (int i = 0; text.length() < 20_000; i++) {
			text.append(i).append(',');
		}
		Files.writeString(storage().resolve("big.txt"), text);
		run(DiskTier.TIER_1, board -> {
			Handle file = (Handle) board.invoke("sata:0", "open", "/big.txt").first();
			StringBuilder got = new StringBuilder();
			Object chunk;
			while ((chunk = board.invoke(file, "read", 4096).first()) != null) {
				got.append(chunk);
			}
			seen.add(got.toString());
			board.invoke(file, "close");
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).containsExactly(text.toString());
	}

	@Test
	void writesTakeEffectAtCloseAllAtOnceAndAreReadBackBeforeThat() throws Exception {
		Files.createDirectories(storage());
		Files.writeString(storage().resolve("a.txt"), "hello world");
		run(DiskTier.TIER_1, board -> {
			Handle file = (Handle) board.invoke("sata:0", "open", "/a.txt", "r+").first();
			board.invoke(file, "seek", "set", 6);
			board.invoke(file, "write", "WORLD!");
			board.invoke(file, "seek", "set", 0);
			seen.add(board.invoke(file, "read", 100).first()); // its own writes, over the file
			seen.add(read(storage().resolve("a.txt"))); // the host file: as it was
			seen.add(board.invoke(file, "close").failed());
			seen.add(read(storage().resolve("a.txt")));
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).containsExactly("hello WORLD!", "hello world", false, "hello WORLD!");
	}

	@Test
	void writesNotClosedAreLostWithThePowerAndTheirSpaceIsFree() throws Exception {
		Files.createDirectories(storage());
		Files.writeString(storage().resolve("a.txt"), "old");
		run(DiskTier.TIER_1, board -> {
			Handle file = (Handle) board.invoke("sata:0", "open", "/a.txt", "w").first();
			board.invoke(file, "write", "x".repeat(10_000));
			seen.add(board.invoke("sata:0", "getUsed").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		machine.pressPower(); // a power cut
		assertThat(Files.readString(storage().resolve("a.txt"))).isEqualTo("old");
		run(DiskTier.TIER_1, board -> {
			seen.add(board.invoke("sata:0", "getUsed").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).containsExactly((long) Disk.ENTRY + 10_000, (long) Disk.ENTRY + 3);
	}
}
