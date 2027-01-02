package com.payonel.modularcomputers.machine;

import com.payonel.modularcomputers.bus.Label;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * An EEPROM's NVRAM: its boot variables, as UEFI's (user design, 2026-10-25), a closed set of typed
 * values checked at every write, never a free store (UEFI's free store let bad writes brick laptops):
 * boot entries ({@code Boot0000}...), each a disk by its id, a file on it, a label, and what
 * the file is given as it's booted (its options: a kernel's command line, UEFI's optional data); the order
 * they're tried in ({@code BootOrder}); the one to try once, next ({@code BootNext}); and the
 * screens the console uses ({@code ConOut}). An entry, or a screen, is checked for its form, not for
 * being there (as UEFI keeps a USB stick's entry while it's out): a disk not on the bus is skipped at boot. Immutable: each change makes a new one.
 *
 * @param entries the entries by number
 * @param order entry numbers, each an entry's, once each
 * @param next an entry's number, or {@link #NONE}
 * @param restoreOnPowerLoss whether the computer powers itself back on when power comes back after
 *        it was lost (a BIOS setup's "restore on AC power loss", the user's: off by default)
 * @param console the terminals the console uses, by id, once each (UEFI's {@code ConOut}; the user's,
 *        2027-01-01); none: every one. Read at power-on ({@link com.payonel.modularcomputers.console.ConsoleSplitter#start})
 */
public record BootVariables(Map<Integer, Entry> entries, List<Integer> order, int next, boolean restoreOnPowerLoss, List<String> console) {
	/** How many entries there can be, numbered from 0. */
	public static final int ENTRIES = 8;
	/** No BootNext. */
	public static final int NONE = -1;
	/** The longest file path an entry names, in characters (code points). */
	public static final int MAX_PATH = 128;
	/** The longest options an entry gives, in characters (code points): the longest command line an x86 Linux kernel takes. */
	public static final int MAX_OPTIONS = 2048;
	/** The file an entry boots when it names none: what the factory bootloader looks for. */
	public static final String DEFAULT_PATH = "/init.lua";
	/** A device's name in its NVRAM: its id, as the bus names it. */
	private static final String ID_PREFIX = "id:";
	public static final BootVariables EMPTY = new BootVariables(Map.of(), List.of(), NONE, false, List.of());

	public BootVariables(Map<Integer, Entry> entries, List<Integer> order, int next) {
		this(entries, order, next, false, List.of());
	}

	/** With restore on AC power loss set. */
	public BootVariables withRestoreOnPowerLoss(boolean on) {
		return new BootVariables(entries, order, next, on, console);
	}

	/** With these terminals for the console, by id, none twice (none at all: every one). */
	public BootVariables withConsole(List<String> terminals) throws Invalid {
		java.util.Set<String> given = new java.util.HashSet<>(); // (any number of them: looked up, never searched for)
		for (int i = 0; i < terminals.size(); i++) {
			com.payonel.modularcomputers.runtime.Failure why = idInvalid(terminals.get(i), i + 1, "terminal_id");
			if (why == null && !given.add(terminals.get(i))) {
				why = com.payonel.modularcomputers.runtime.Failure.badArgument(i + 1, terminals.get(i), "distinct_terminals");
			}
			if (why != null) {
				throw new Invalid(why);
			}
		}
		return new BootVariables(entries, order, next, restoreOnPowerLoss, terminals);
	}

	/** A boot entry: a disk ({@code id:<uuid>}), a file on it, a label and options ("" for none); its path, label and options text (a program's are its UTF-8: {@link com.payonel.modularcomputers.runtime.ProgramText}). */
	public record Entry(String disk, String path, String label, String options) {
		/** One with no options. */
		public Entry(String disk, String path, String label) {
			this(disk, path, label, "");
		}
	}

	/** A change refused, and why (a device's failure: the program's to handle). */
	/** A change refused, why in its why's shape (the argument of the EEPROM method that gave it). */
	public static final class Invalid extends Exception {
		private final com.payonel.modularcomputers.runtime.Failure failure;

		public Invalid(com.payonel.modularcomputers.runtime.Failure failure) {
			super(failure.why(), null, false, false);
			this.failure = failure;
		}

		public com.payonel.modularcomputers.runtime.Failure failure() {
			return failure;
		}
	}

	public BootVariables {
		entries = java.util.Collections.unmodifiableMap(new TreeMap<>(entries));
		order = List.copyOf(order);
		console = List.copyOf(console);
	}

	/** Its entries in order of number. */
	public Map<Integer, Entry> entries() {
		return entries;
	}

	/** An entry with no options. */
	public BootVariables withEntry(long number, String disk, String path, String label) throws Invalid {
		return withEntry(number, disk, path, label, null);
	}

	/** Adds entry {@code number} (or replaces it): {@code path} null for {@link #DEFAULT_PATH}, {@code label} and {@code options} null for none. */
	public BootVariables withEntry(long number, String disk, String path, String label, String options) throws Invalid {
		int at = number(number);
		com.payonel.modularcomputers.runtime.Failure why = diskInvalid(disk);
		String file = path == null ? DEFAULT_PATH : com.payonel.modularcomputers.runtime.ProgramText.text(path); // (kept as text)
		if (why == null) {
			why = pathInvalid(file, path);
		}
		String text = label == null ? null : com.payonel.modularcomputers.runtime.ProgramText.text(label); // (kept as text)
		if (why == null && label != null) {
			why = Label.invalid(text, label, 4); // (setBootEntry's fourth)
		}
		String given = options == null ? "" : com.payonel.modularcomputers.runtime.ProgramText.text(options); // (kept as text)
		if (why == null) {
			why = optionsInvalid(given, options);
		}
		if (why != null) {
			throw new Invalid(why);
		}
		Map<Integer, Entry> now = new TreeMap<>(entries);
		now.put(at, new Entry(disk, file, text == null ? "" : text, given));
		return new BootVariables(now, order, next, restoreOnPowerLoss, console);
	}

	/** Removes entry {@code number}, from the order and as BootNext too (as {@code efibootmgr -B} does). */
	public BootVariables withoutEntry(long number) throws Invalid {
		int at = existing(number);
		Map<Integer, Entry> now = new TreeMap<>(entries);
		now.remove(at);
		List<Integer> left = new ArrayList<>(order);
		left.remove(Integer.valueOf(at));
		return new BootVariables(now, left, next == at ? NONE : next, restoreOnPowerLoss, console);
	}

	/** Sets the order: each number an entry's, none twice. */
	public BootVariables withOrder(List<Long> numbers) throws Invalid {
		List<Integer> now = new ArrayList<>();
		for (long number : numbers) {
			int at = existing(number);
			if (now.contains(at)) {
				throw new Invalid(com.payonel.modularcomputers.runtime.Failure.badArgument(1, number, "distinct_entries")); // (in the order twice)
			}
			now.add(at);
		}
		return new BootVariables(entries, now, next, restoreOnPowerLoss, console);
	}

	/** Sets BootNext (an entry's number), or clears it ({@link #NONE}). */
	public BootVariables withNext(long number) throws Invalid {
		return new BootVariables(entries, order, number == NONE ? NONE : existing(number), restoreOnPowerLoss, console);
	}

	/** The entries to try, in turn: BootNext's first, then the order's (each once). */
	public List<Entry> toTry() {
		List<Entry> tried = new ArrayList<>();
		if (next != NONE && entries.containsKey(next)) {
			tried.add(entries.get(next));
		}
		for (int number : order) {
			Entry entry = entries.get(number);
			if (entry != null && !tried.contains(entry)) {
				tried.add(entry);
			}
		}
		return tried;
	}

	/** An entry's number as UEFI writes it: four hex digits ({@code 0001}). */
	public static String name(int number) {
		return String.format("%04X", number);
	}

	private static int number(long number) throws Invalid {
		if (number < 0 || number >= ENTRIES) {
			throw new Invalid(com.payonel.modularcomputers.runtime.Failure.badArgument(1, number, "entry")); // (0 to ENTRIES - 1: an entry's number is each method's first)
		}
		return (int) number;
	}

	private int existing(long number) throws Invalid {
		int at = number(number);
		if (!entries.containsKey(at)) {
			throw new Invalid(com.payonel.modularcomputers.runtime.Failure.notFound("boot_entry", name(at)));
		}
		return at;
	}

	/** Why {@code disk} can't name a disk (an id, {@code id:<uuid>}, as the bus writes it: setBootEntry's second), or null. */
	public static com.payonel.modularcomputers.runtime.Failure diskInvalid(String disk) {
		return idInvalid(disk, 2, "disk_id");
	}

	/** Why {@code id}, a method's argument, isn't a device's id as the bus writes it ({@code id:<uuid>}), or null. */
	private static com.payonel.modularcomputers.runtime.Failure idInvalid(String id, int argument, String expected) {
		com.payonel.modularcomputers.runtime.Failure bad = com.payonel.modularcomputers.runtime.Failure.badArgument(argument, id, expected);
		if (!id.startsWith(ID_PREFIX)) {
			return bad;
		}
		try {
			String uuid = id.substring(ID_PREFIX.length());
			if (!UUID.fromString(uuid).toString().equals(uuid)) {
				return bad; // (not as the bus writes one)
			}
		} catch (IllegalArgumentException e) {
			return bad;
		}
		return null;
	}

	/**
	 * Why {@code path}, text (decoded from the program's UTF-8; null when it wasn't), can't be an
	 * entry's file (setBootEntry's third, {@code given} the program's bytes), or null: it must be
	 * UTF-8, absolute, printable (no control, C0 or C1; spaces as any other: UEFI's file
	 * paths take them), and at most {@link #MAX_PATH} characters.
	 */
	public static com.payonel.modularcomputers.runtime.Failure pathInvalid(String path, String given) {
		if (!printable(path)) {
			return com.payonel.modularcomputers.runtime.Failure.badArgument(3, given, "printable");
		} else if (!path.startsWith("/")) {
			return com.payonel.modularcomputers.runtime.Failure.badArgument(3, given, "absolute_path");
		} else if (path.codePointCount(0, path.length()) > MAX_PATH) {
			return com.payonel.modularcomputers.runtime.Failure.limit("path", MAX_PATH);
		}
		return null;
	}

	/** Why {@code options}, text (null when the program's bytes weren't UTF-8), can't be an entry's (setBootEntry's fifth, {@code given} those bytes), or null. */
	private static com.payonel.modularcomputers.runtime.Failure optionsInvalid(String options, String given) {
		if (!printable(options)) {
			return com.payonel.modularcomputers.runtime.Failure.badArgument(5, given, "printable");
		} else if (options.codePointCount(0, options.length()) > MAX_OPTIONS) {
			return com.payonel.modularcomputers.runtime.Failure.limit("options", MAX_OPTIONS);
		}
		return null;
	}

	/** Whether it's text with no control characters, C0 or C1. */
	private static boolean printable(String text) {
		return text != null && text.codePoints().allMatch(c -> c >= ' ' && (c < 0x7F || c > 0x9F));
	}
}
