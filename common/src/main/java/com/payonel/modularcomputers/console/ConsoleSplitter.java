package com.payonel.modularcomputers.console;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.display.TextBuffer;
import com.payonel.modularcomputers.display.VtDecoder;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The console on the virtual bus: always there, so firmware can just write. It's the board's
 * firmware console, UEFI's ConSplitter: it merges the terminals in its group, sending the same text
 * to every one ({@code ConOut}) and reading the keys typed at any of them ({@code ConIn}). Its
 * writes are literal, as {@code OutputString}'s are: a new line is {@code \r\n} written out
 * (termios's {@code onlcr} and the rest of the line discipline are the OS's, on its own tty). With
 * no terminals it drops output.
 * <p>
 * <b>Its copy:</b> it decodes its own output onto its own screen too ({@link #screen()}), like a
 * Linux virtual console's buffer, and redraws that onto a terminal that joins the group, as tmux
 * or screen redraws a terminal that attaches.
 * <p>
 * <b>Its group:</b> every terminal on the bus is in it (bound), or, when the EEPROM's NVRAM lists
 * some (UEFI's {@code ConOut}; the user's, 2027-01-01), those it lists, as read at power-on
 * ({@link #start}); while none of them is on the bus, every terminal all the same, so a computer
 * is never left with nowhere to type. A member stays a device
 * of its own, as each ConIn device keeps its own protocol under UEFI's splitter: its keys raise its
 * own interrupt as well as the console's, and a program may read it directly, racing the console
 * for its keys (each key goes to whichever reads first; user, 2026-10-13). A program can
 * {@link #unbind} one to use it on its own: the console stops writing to it and reading from it
 * (what's on it stays), and takes it back with {@link #bind}, redrawing itself onto it (names from
 * Linux's vtconsole). Both last until the power goes, and while the terminal's on the bus; one that
 * leaves and comes back is a new arrival, in the group or not as the NVRAM's list says.
 * <p>
 * <b>Its size</b> (user, 2026-10-21): one for the whole group, the largest every member can show,
 * as UEFI's splitter sets every console device to a mode they all have. Each member is capped at
 * the group's largest while it's in the group, and set to the console's size when it joins. Its
 * size is the group's largest when it's first chosen (at power-on, once it has members), and kept
 * from then on, a save included: a smaller member makes it smaller only while it's in the group,
 * and with no members it stays as it was. A
 * program makes it smaller, or larger again up to the group's largest, with xterm's resize sequence,
 * which every member follows within the same cap. Taken out of the group, a terminal may be its own largest.
 * <p>
 * <b>Over a load</b> its computer finds its cabled terminals again only as it first ticks: till its
 * program goes on ({@link #resumed}) the console keeps what it had and its group isn't worked out.
 */
public final class ConsoleSplitter {
	/** The size reported when no terminal is attached; never 0x0, so callers need no special case. */
	public static final Resolution HEADLESS = Resolution.DEFAULT;

	private final Bus bus;
	/** What the console shows, decoded from what it wrote. */
	private final TextBuffer screen = new TextBuffer(HEADLESS);
	private final VtDecoder decoder = new VtDecoder(screen, reply -> {
		// the console's own copy answers nobody: the terminals answer for themselves
	});
	/** The NVRAM's list as the computer powered on: terminals by id (none: every one). */
	private List<String> chosen = List.of();
	/** The bus addresses of the {@link #chosen} terminals that are on the bus (none: every terminal is in the group). */
	private Set<String> listed = Set.of();
	/** The bus addresses of terminals a program put in the group, listed or not. */
	private final Set<String> bound = new HashSet<>();
	/** The bus addresses of terminals a program took out of the group. */
	private final Set<String> unbound = new HashSet<>();
	/** The group as it was last settled ({@link #settle}). */
	private List<Terminal> group = List.of();
	/** The largest every member can show (or {@link #HEADLESS} with none): its members' cap, and its own. */
	private Resolution common = HEADLESS;
	/** The size chosen for it (at power-on, by a program, or restored from a save), within the group's largest; null till it has members. */
	private Resolution wanted;
	/** {@link #settle} is making it a size: none a program chose. */
	private boolean settling;
	/** Loaded on, its program not going on yet: its bus isn't all there. */
	private boolean loading;

	public ConsoleSplitter(Bus bus) {
		this.bus = bus;
		decoder.sizing(() -> common, () -> {
			if (!settling) {
				wanted = screen.resolution();
			}
		});
		settle(); // (a bus may come with terminals)
	}

	/** Its size: what it and every terminal in its group show (its copy's); {@link #HEADLESS} till it has had any. */
	public Resolution size() {
		return screen.resolution();
	}

	/**
	 * After its group may have changed: the group's largest is worked out again and caps every
	 * member (one that left the group is let go); a member that joined is set to the console's size,
	 * which is the group's largest when it's had no members before. Returns those that joined: the
	 * console is to be drawn on them ({@link #redraw}), once they have power.
	 */
	private List<Terminal> settle() {
		Set<String> here = new HashSet<>();
		bus.forEach((address, device) -> {
			if (device instanceof Terminal && chosen.contains(bus.id(address))) {
				here.add(address);
			}
		});
		listed = here;
		List<Terminal> now = terminals();
		List<Terminal> joined = now.stream().filter(terminal -> !group.contains(terminal)).toList();
		for (Terminal left : group) {
			if (!now.contains(left)) {
				left.cap(null); // its own largest again
			}
		}
		int columns = Integer.MAX_VALUE;
		int rows = Integer.MAX_VALUE;
		for (Terminal terminal : now) {
			columns = Math.min(columns, terminal.maximum().columns());
			rows = Math.min(rows, terminal.maximum().rows());
		}
		if (now.isEmpty()) {
			common = wanted == null ? HEADLESS : screen.resolution();
		} else {
			common = new Resolution(columns, rows);
			wanted = wanted == null ? common : wanted;
		}
		Resolution size = now.isEmpty() ? common
			: new Resolution(Math.min(wanted.columns(), common.columns()), Math.min(wanted.rows(), common.rows()));
		settling = true;
		decoder.resize(size);
		settling = false;
		for (Terminal terminal : now) {
			terminal.cap(common);
			if (!group.contains(terminal) || !terminal.buffer().resolution().equals(size)) {
				terminal.resize(size);
			}
		}
		group = now;
		return joined;
	}

	/** The console's own copy of what it shows; save it with {@link #decoder()}'s state. */
	public TextBuffer screen() {
		return screen;
	}

	public VtDecoder decoder() {
		return decoder;
	}

	/** Paints the console onto a terminal that just joined, e.g. a screen plugged into a running machine. */
	public void redraw(Terminal terminal) {
		terminal.write(decoder.redraw());
	}

	/** Writes text to the console, as it is: its copy and every terminal in its group. */
	public void write(String text) {
		decoder.write(text);
		for (Terminal terminal : terminals()) {
			terminal.write(text);
		}
	}

	/** Takes the bytes waiting at the group's terminals (at most {@code max}, in whole keys), merged in bus order (ConIn's), or nothing. */
	public Optional<String> takeInput(long max) {
		StringBuilder bytes = new StringBuilder();
		for (Terminal terminal : terminals()) {
			long room = max - bytes.length();
			if (room <= 0) {
				break;
			}
			terminal.takeInput(room, bytes.isEmpty()).ifPresent(bytes::append);
		}
		return bytes.isEmpty() ? Optional.empty() : Optional.of(bytes.toString());
	}

	/** What's typed at any terminal in the group: the console's one queue, its keys and its room its group's together. */
	private final List<com.payonel.modularcomputers.bus.DeviceQueue> queues = List.of(new Terminal.Keys(
		() -> terminals().stream().mapToLong(Terminal::inputWaiting).sum(),
		() -> (long) terminals().size() * Terminal.INPUT_CAPACITY, this::takeInput));

	public List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues;
	}

	/** Whether the terminal at {@code address} is in the group: unless a program took it out, when it's listed, or put there by a program, or none listed is on the bus. */
	public boolean isBound(String address) {
		return !unbound.contains(address) && (listed.isEmpty() || listed.contains(address) || bound.contains(address));
	}

	/**
	 * The bus changed: devices that left are forgotten, so if they come back they're new
	 * arrivals. Returns the terminals that joined the group, for the console to be drawn on
	 * ({@link #redraw}): new ones, and, as the last one listed leaves, those there already.
	 */
	public List<Terminal> busChanged() {
		if (loading) {
			// One that leaves meanwhile (a part waiting for its slot's hold) lost what it showed: it joins afresh.
			List<Device> devices = bus.devices();
			group = group.stream().filter(devices::contains).toList();
			return List.of();
		}
		List<String> here = bus.addresses();
		bound.retainAll(here);
		unbound.retainAll(here);
		return settle();
	}

	/**
	 * Power's on: its group is the terminals {@code listed} by the NVRAM, by id (none: every one),
	 * worked out afresh, its size too. A terminal left out is on its own, at its own largest size.
	 */
	public void start(List<String> listed) {
		forget();
		chosen = List.copyOf(listed);
		settle();
		bus.forEach((address, device) -> {
			if (device instanceof Terminal terminal && !isBound(address)) {
				terminal.cap(null);
				terminal.resize(terminal.maximum());
			}
		});
	}

	/** Power's gone: a blank copy, the cursor home, every terminal back in the group, which settles afresh. */
	public void reset() {
		forget();
		decoder.reset();
		settle();
	}

	private void forget() {
		chosen = List.of();
		bound.clear();
		unbound.clear();
		group = List.of();
		wanted = null;
		loading = false;
	}

	private static final String CHOSEN = "chosen";
	private static final String BOUND = "bound";
	private static final String UNBOUND = "unbound";
	private static final String COLUMNS = "columns";
	private static final String ROWS = "rows";

	/** What a running computer's save keeps of it besides its copy: its group, as the list and programs made it, and its size. */
	public Map<String, Object> saved() {
		Resolution size = wanted == null ? screen.resolution() : wanted;
		return Map.of(CHOSEN, chosen, BOUND, List.copyOf(bound), UNBOUND, List.copyOf(unbound),
			COLUMNS, (long) size.columns(), ROWS, (long) size.rows());
	}

	/** A running computer's console came back from a save, its copy already: as it was, its group worked out once its program goes on ({@link #resumed}). */
	public void restored(Map<String, Object> saved) {
		chosen = names(saved.get(CHOSEN));
		bound.clear();
		bound.addAll(names(saved.get(BOUND)));
		unbound.clear();
		unbound.addAll(names(saved.get(UNBOUND)));
		wanted = saved.get(COLUMNS) instanceof Number columns && saved.get(ROWS) instanceof Number rows
			? new Resolution(columns.intValue(), rows.intValue()) : screen.resolution();
		loading = true;
	}

	/** The names in a saved list (kept as a program's table is: its items by number). */
	private static List<String> names(Object saved) {
		java.util.Collection<?> items = saved instanceof Map<?, ?> table ? table.values() : saved instanceof java.util.Collection<?> list ? list : List.of();
		return items.stream().map(String::valueOf).toList();
	}

	/** After a load its computer's bus is found and its program goes on: its group is worked out. Returns the terminals that joined it, as {@link #busChanged}. */
	public List<Terminal> resumed() {
		loading = false;
		return busChanged();
	}

	// ---- device methods: the console as programs use it, by name on the virtual bus ----------

	@Method(doc = "write(text): writes text to every terminal in the console's group; escape sequences (VT100/xterm) move the cursor, set colors, erase")
	public Result write(Arguments args) {
		write(args.checkString(0));
		return Result.ok();
	}

	@Method(doc = "getSize(): columns, rows (what every terminal in the console's group shows); then the largest it can be made, columns and rows")
	public Result getSize(Arguments args) {
		Resolution size = size();
		return Result.ok(size.columns(), size.rows(), common.columns(), common.rows());
	}

	@Method(doc = "terminals(): the terminals in the console's group, by address, in bus order")
	public Result terminals(Arguments args) {
		return Result.ok(members());
	}

	@Method(doc = "unbind(address): takes a terminal out of the console's group; the console stops writing to it and reading from it, and what's on it stays")
	public Result unbind(Arguments args) {
		return member(args.checkString(0)).map(address -> {
			bound.remove(address);
			unbound.add(address);
			settle();
			return Result.ok(true);
		}).orElseGet(() -> Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, args.checkString(0), "terminal")));
	}

	@Method(doc = "bind(address): puts a terminal back in the console's group, and draws the console on it")
	public Result bind(Arguments args) {
		return member(args.checkString(0)).map(address -> {
			unbound.remove(address);
			bound.add(address);
			settle().forEach(this::redraw); // (set to the console's size, and drawn on, when it wasn't in it)
			return Result.ok(true);
		}).orElseGet(() -> Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, args.checkString(0), "terminal")));
	}

	/** The terminals in the group, in bus order (a plain pass: every key read and written looks). */
	private List<Terminal> terminals() {
		List<Terminal> terminals = new ArrayList<>();
		bus.forEach((address, device) -> {
			if (device instanceof Terminal terminal && isBound(address)) {
				terminals.add(terminal);
			}
		});
		return terminals;
	}

	/** The addresses of the group's terminals, in bus order. */
	private List<String> members() {
		List<String> members = new ArrayList<>();
		bus.forEach((address, device) -> {
			if (device instanceof Terminal && isBound(address)) {
				members.add(address);
			}
		});
		return members;
	}

	/** The address of a terminal on the bus, by any of its names. */
	private Optional<String> member(String name) {
		return bus.address(name).filter(address -> bus.device(address).orElse(null) instanceof Terminal);
	}
}
