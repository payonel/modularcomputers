package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.display.TextBuffer;
import com.payonel.modularcomputers.display.VtDecoder;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/**
 * A terminal on the bus: a text screen and a keyboard in one device, like a VT100 on a serial
 * line. Programs only write text to it: escape sequences in the text move the cursor, set
 * colors, erase and scroll, decoded by the terminal itself ({@link VtDecoder}). Writes are raw:
 * LF only moves down, unless the program sets new line mode ({@code ESC[20h}); the console's
 * tty settings don't apply to direct writes.
 * <p>
 * What it sends back waits in its queue until read (all of it at once, as bytes down a serial line): keys typed at it, and its answers to
 * reports (the cursor position for {@code ESC[6n}). While anything waits, its interrupt is on
 * (in the console's group, the console's is too, and both reads take from this one queue: whichever
 * reads first gets the key, as under UEFI's splitter). Typing comes from the screen
 * view: only the terminal a player has open gets the keys.
 * <p>
 * It's bus-powered ({@code power.draw.terminal}, plus a write's cost, {@code power.cost.terminal.write}): with no running computer
 * supplying it, it's dark.
 * <p>
 * <b>Scrollback</b> (user, 2026-10-15): lines that scroll off the top of its main screen are kept
 * ({@link #SCROLLBACK_LINES}), and Shift+PageUp/PageDown (or the mouse wheel) in the screen view
 * scroll its glass back over them ({@link #scrollView}), as a terminal emulator does: the history
 * is the terminal's, never the tty's or the program's (Linux's tty layer keeps no output; xterm,
 * or the kernel's own VT for its console, keep it where the screen is drawn), and those keys never
 * go down the line. A key typed or anything written brings the view back to the bottom (xterm's
 * scrollKey and scrollTtyOutput). The alternate screen saves no lines; {@code ESC[3J} clears them.
 * They're not saved with the block (lost when it unloads, as a terminal's memory at power-off).
 * <p>
 * <b>Its size</b> (user, 2026-10-21): it powers on at its largest (its tier's), and a program may
 * make it smaller, or larger again up to that, with xterm's resize sequence ({@code ESC[8;rows;cols
 * t}). In the console's group its largest is the group's (the console caps it, {@link #cap}), as
 * UEFI's splitter sets every console device to a mode they all have. Lines in the scrollback keep
 * the width they had.
 */
public final class Terminal implements Device {

	private final BusPower power = new BusPower(() -> com.payonel.modularcomputers.config.ModConfig.draws().terminal());
	private final InterruptLine interruptLine = new InterruptLine();
	/** Sends what it shows to players; set by the block it's in. */
	private Runnable flusher = () -> {
	};
	private final TextBuffer buffer;
	private final Deque<String> input = new ArrayDeque<>();
	/**
	 * How many bytes of keys (and report answers) wait, at most (user, 2026-10-13: devices keep their own
	 * rings): a key is one, or a few. Past it a key is dropped and the bell rings, as a PC's keyboard buffer beeps for what it
	 * has no room for (and Linux's tty, with IMAXBEL); what waits isn't overwritten.
	 */
	public static final int INPUT_CAPACITY = 1024;
	private final VtDecoder decoder;

	/**
	 * The cursor as players see it: where it is, whether it shows (the program hasn't hidden it,
	 * the terminal has power, its glass isn't scrolled back), and its shape (DECSCUSR's: even
	 * styles are steady, odd ones blink; 0-2 a block, 3-4 an underline, 5-6 a bar).
	 */
	public record Cursor(int column, int row, boolean shown, int style) {
		public static final Cursor HIDDEN = new Cursor(0, 0, false, 0);

		public boolean blinks() {
			return style == 0 || style % 2 == 1;
		}

		public boolean block() {
			return style <= 2;
		}

		public boolean underline() {
			return style == 3 || style == 4;
		}
	}

	/** What players were last shown of the cursor: on the server, what was last sent; on a client, what came. */
	private Cursor shownCursor = Cursor.HIDDEN;

	/** The cursor as it is now (on the server, where the terminal decodes). */
	public Cursor cursor() {
		int column = Math.min(decoder.column(), buffer.resolution().columns() - 1);
		return new Cursor(column, decoder.row(), decoder.cursorVisible() && power.powered() && viewOffset == 0, decoder.cursorStyle());
	}

	public Cursor shownCursor() {
		return shownCursor;
	}

	public void showCursor(Cursor cursor) {
		shownCursor = cursor;
	}

	/** Lines kept as they scroll off the top: four screens or so. */
	public static final int SCROLLBACK_LINES = 200;
	/** A line of the scrollback: its characters and colors. */
	private record Line(String text, int[] foregrounds, int[] backgrounds) {
	}

	private final Deque<Line> history = new ArrayDeque<>();
	/** How many lines back the glass shows (0: the screen as it is). */
	private int viewOffset;
	/** The screen as it is while the glass shows the scrollback; null at the bottom. */
	private VtDecoder.Screen live;
	/** The screen's pictures (its cells' tiles) while it's scrolled back, row by row; null with {@link #live}. */
	private int[][][] liveTiles;

	private final TerminalTier tier;
	/** The size it powers on at, and the largest it can be. */
	private final Resolution maximum;
	/** The largest the console's group lets it be while it's in it, or null. */
	private Resolution cap;
	/** Where its label is (its item's), read and written there: no copy of it here. */
	private com.payonel.modularcomputers.bus.Label label = com.payonel.modularcomputers.bus.Label.NONE;

	/** A tier 3 terminal (every color) of this size at most. */
	public Terminal(Resolution resolution) {
		this(resolution, TerminalTier.TIER_3);
	}

	/** A terminal of its tier's largest size. */
	public Terminal(TerminalTier tier) {
		this(tier.maximum(), tier);
	}

	/** A terminal of a tier, of this size at most (it powers on at it). */
	public Terminal(Resolution resolution, TerminalTier tier) {
		this.tier = tier;
		this.maximum = resolution;
		this.buffer = new TextBuffer(resolution);
		this.decoder = new VtDecoder(buffer, this::queue, tier.depth(), tier.attributes());
		decoder.sizing(this::largest, () -> changed.run());
		decoder.setHistory(new VtDecoder.History() {
			@Override
			public void scrolledOff(String text, int[] foregrounds, int[] backgrounds) {
				history.addLast(new Line(text, foregrounds, backgrounds));
				while (history.size() > SCROLLBACK_LINES) {
					history.removeFirst();
				}
			}

			@Override
			public void clear() {
				history.clear();
			}
		});
	}

	public TerminalTier tier() {
		return tier;
	}

	/** The largest it can be: its own, or less in the console's group. */
	public Resolution largest() {
		return cap == null ? maximum
			: new Resolution(Math.min(maximum.columns(), cap.columns()), Math.min(maximum.rows(), cap.rows()));
	}

	/** Its own largest size, whatever group it's in. */
	public Resolution maximum() {
		return maximum;
	}

	/** The console's group's largest, while it's in the group (null: none): it's made no larger. */
	public void cap(Resolution cap) {
		this.cap = cap;
		Resolution most = largest();
		Resolution now = buffer.resolution();
		if (now.columns() > most.columns() || now.rows() > most.rows()) {
			resize(new Resolution(Math.min(now.columns(), most.columns()), Math.min(now.rows(), most.rows())));
		}
	}

	/** Makes it another size (no larger than {@link #largest}), as its resize sequence does. */
	public void resize(Resolution size) {
		Resolution most = largest();
		scrollToBottom();
		decoder.resize(new Resolution(Math.clamp(size.columns(), 1, most.columns()), Math.clamp(size.rows(), 1, most.rows())));
	}

	/** What its glass shows: the screen, or the scrollback while it's scrolled back. */
	public TextBuffer buffer() {
		return buffer;
	}

	/** The screen as it is, scrolled back or not (what a save keeps). */
	public VtDecoder.Screen screen() {
		return live != null ? live : new VtDecoder.Screen(buffer.rows(), buffer.foregrounds(), buffer.backgrounds());
	}

	/** The screen's pictures as it is, scrolled back or not (what a save keeps), as {@link com.payonel.modularcomputers.display.Tiles#screen} encodes them. */
	public int[] tiles() {
		if (liveTiles == null) {
			return com.payonel.modularcomputers.display.Tiles.screen(buffer);
		}
		TextBuffer copy = new TextBuffer(buffer.resolution());
		for (int row = 0; row < liveTiles.length; row++) {
			copy.setRowTiles(row, liveTiles[row]);
		}
		return com.payonel.modularcomputers.display.Tiles.screen(copy);
	}

	/** Lines kept in its scrollback. */
	public int scrollbackLines() {
		return history.size();
	}

	/** How many lines back its glass shows (0: the screen as it is). */
	public int viewOffset() {
		return viewOffset;
	}

	/**
	 * Scrolls its glass back over the scrollback ({@code lines} positive: back, older; negative: on
	 * toward the screen), as far as there are lines; at 0 it shows the screen as it is again.
	 */
	public void scrollView(int lines) {
		int target = Math.max(0, Math.min(history.size(), viewOffset + lines));
		if (target == viewOffset) {
			return;
		}
		if (viewOffset == 0) {
			live = screen();
			liveTiles = new int[buffer.resolution().rows()][][];
			for (int row = 0; row < liveTiles.length; row++) {
				liveTiles[row] = buffer.rowTiles(row);
			}
		}
		viewOffset = target;
		if (viewOffset == 0) {
			showLive();
			return;
		}
		int columns = buffer.resolution().columns();
		int rows = buffer.resolution().rows();
		Line[] saved = history.toArray(new Line[0]);
		for (int row = 0; row < rows; row++) {
			int index = saved.length - viewOffset + row;
			if (index < saved.length) {
				Line line = saved[index]; // (as wide as the screen was when it scrolled off)
				buffer.setRow(row, fitted(line.text(), columns), fitted(line.foregrounds(), columns, TextBuffer.DEFAULT_FOREGROUND),
					fitted(line.backgrounds(), columns, TextBuffer.DEFAULT_BACKGROUND));
			} else {
				int screenRow = index - saved.length;
				int[] foregrounds = java.util.Arrays.copyOfRange(live.foregrounds(), screenRow * columns, (screenRow + 1) * columns);
				int[] backgrounds = java.util.Arrays.copyOfRange(live.backgrounds(), screenRow * columns, (screenRow + 1) * columns);
				buffer.setRow(row, live.rows().get(screenRow), foregrounds, backgrounds);
				buffer.setRowTiles(row, liveTiles[screenRow]); // (the scrollback keeps text: pictures only on the screen)
			}
		}
	}

	private static String fitted(String text, int columns) {
		return TextBuffer.fit(text, columns); // (by cells: a wide character or a mark isn't a char)
	}

	private static int[] fitted(int[] colors, int columns, int blank) {
		int[] fitted = java.util.Arrays.copyOf(colors, columns);
		java.util.Arrays.fill(fitted, Math.min(colors.length, columns), columns, blank);
		return fitted;
	}

	/** Back to the bottom: the glass shows the screen as it is. */
	public void scrollToBottom() {
		if (viewOffset != 0) {
			viewOffset = 0;
			showLive();
		}
	}

	private void showLive() {
		buffer.setRows(live.rows());
		buffer.setColors(live.foregrounds(), live.backgrounds());
		for (int row = 0; row < liveTiles.length; row++) {
			buffer.setRowTiles(row, liveTiles[row]);
		}
		live = null;
		liveTiles = null;
	}

	/** Its bell (its block's). */
	private Runnable bell = () -> {
	};

	/** What rings at a BEL (\a), and at input dropped for want of room: its block's bell. */
	public void onBell(Runnable bell) {
		this.bell = bell;
		decoder.onBell(bell);
	}

	public VtDecoder decoder() {
		return decoder;
	}

	/** Text down the line to the terminal, decoded as it arrives. Each write costs power. */
	public void write(String text) {
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().terminalWrite());
		scrollToBottom();
		decoder.write(text);
		changed.run();
	}

	/** Its block, told when what it shows or holds changes ({@link Device#onChange}). */
	private Runnable changed = () -> {
	};

	@Override
	public void onChange(Runnable changed) {
		this.changed = changed;
	}

	@Override
	public BusPower power() {
		return power;
	}

	/**
	 * A key event at the terminal's keyboard ({@link TerminalKeyboard}'s numbering, modifiers and
	 * events): what it sends down the line, by the mode programs set (legacy, or the kitty protocol's
	 * flags), if anything.
	 */
	public void key(int key, int modifiers, int event) {
		key(key, modifiers, event, "");
	}

	/** A key event and the text it typed (kitty's associated text, sent when a program asks for it). */
	public void key(int key, int modifiers, int event, String text) {
		String sent = TerminalKeyboard.encode(key, modifiers, event, decoder.keyboardFlags(), decoder.cursorKeysApplication(), text);
		if (sent != null) {
			press(sent);
		}
	}

	/** Text typed at it (as the keyboard's layout makes it): sent as UTF-8, unless every key is reported as an escape code. */
	public void type(String text) {
		if (TerminalKeyboard.sendsText(decoder.keyboardFlags())) {
			press(utf8(text));
		}
	}

	/** Text as the bytes a program reads (UTF-8, a char a byte: what the line carries). */
	public static String utf8(String text) {
		return com.payonel.modularcomputers.runtime.ProgramText.bytes(text);
	}

	/** The most a paste takes, in characters (the rest is dropped, as a terminal's paste buffer has a size). */
	public static final int MAX_PASTE = 4096;
	/** A paste goes into the keyboard's queue in pieces of this many characters. */
	private static final int PASTE_PIECE = 64;

	/**
	 * Text pasted (the player's clipboard): what goes down the line is the text, as if typed, its
	 * new lines as Enter (\r, as xterm's), but nothing that isn't text (control characters and ESC go,
	 * tabs stay, so a paste can't fake its own end or send escape sequences). With bracketed paste on
	 * (a program asked: mode 2004), it comes wrapped in ESC[200~ and ESC[201~, so the program takes it
	 * as pasted, not typed (a shell puts it in the line and runs nothing until Enter).
	 */
	public void paste(String text) {
		StringBuilder clean = new StringBuilder();
		String lines = text.replace("\r\n", "\r").replace('\n', '\r');
		for (int i = 0; i < lines.length() && clean.length() < MAX_PASTE; i++) {
			char c = lines.charAt(i);
			if (c >= ' ' && c != 0x7F && !(c >= 0x80 && c < 0xA0) || c == '\t' || c == '\r') { // (no C0 or C1 controls)
				clean.append(c);
			}
		}
		if (clean.isEmpty()) {
			return;
		}
		boolean bracketed = decoder.bracketedPaste();
		if (bracketed) {
			press("\u001B[200~");
		}
		String bytes = utf8(clean.toString());
		for (int i = 0; i < bytes.length(); i += PASTE_PIECE) {
			press(bytes.substring(i, Math.min(bytes.length(), i + PASTE_PIECE)));
		}
		if (bracketed) {
			press("\u001B[201~");
		}
	}

	/** What a mouse did over the terminal's glass. */
	public enum MouseAction {
		PRESS, RELEASE, MOVE, WHEEL
	}

	/** Mouse buttons, as xterm numbers them in its reports: left, middle, right; the wheel up and down. */
	public static final int MOUSE_LEFT = 0;
	public static final int MOUSE_MIDDLE = 1;
	public static final int MOUSE_RIGHT = 2;
	public static final int WHEEL_UP = 0;
	public static final int WHEEL_DOWN = 1;
	/** Modifiers held, as xterm adds them to a report's button: Shift, Meta (Alt), Control. */
	public static final int MOUSE_SHIFT = 4;
	public static final int MOUSE_META = 8;
	public static final int MOUSE_CONTROL = 16;
	/** What a report's button gains for motion, for the wheel, and its code for a release (X10's encoding: which button isn't said). */
	private static final int MOTION = 32;
	private static final int WHEEL = 64;
	private static final int RELEASED = 3;
	/** X10's encoding: each number a byte, 32 past it; a position past 223 can't be said. */
	private static final int X10_OFFSET = 32;
	private static final int X10_LARGEST = 255 - X10_OFFSET;
	/** Lines a notch of the wheel scrolls the glass back, when no program tracks the mouse. */
	public static final int WHEEL_LINES = 3;
	/** The button held down (for drags' reports), or -1. */
	private int mouseHeld = -1;

	/**
	 * The mouse over its glass, at a cell ({@code column}, {@code row}, from 0), with {@code
	 * modifiers} (MOUSE_SHIFT...): reported to the program as xterm does when it asked (DECSET 9:
	 * presses; 1000: presses and releases, the wheel; 1002: and drags; 1003: and every motion; 1006:
	 * SGR's encoding, {@code ESC[<b;x;yM}, or {@code m} for a release; else X10's, {@code ESC[M} and a
	 * byte each). With no program tracking it, the wheel scrolls the glass back (as xterm's).
	 */
	public void mouse(MouseAction action, int button, int column, int row, int modifiers) {
		int tracking = decoder.mouseTracking();
		if (action == MouseAction.PRESS) {
			mouseHeld = button;
		} else if (action == MouseAction.RELEASE) {
			mouseHeld = -1;
		}
		if (tracking == VtDecoder.MOUSE_OFF) {
			if (action == MouseAction.WHEEL) {
				scrollView(button == WHEEL_UP ? WHEEL_LINES : -WHEEL_LINES);
			}
			return;
		}
		boolean reported = switch (action) {
			case PRESS, WHEEL -> true;
			case RELEASE -> tracking != VtDecoder.MOUSE_X10;
			case MOVE -> tracking == VtDecoder.MOUSE_ANY_EVENT || tracking == VtDecoder.MOUSE_BUTTON_EVENT && mouseHeld >= 0;
		};
		if (!reported) {
			return;
		}
		int code = switch (action) {
			case PRESS, RELEASE -> button;
			case WHEEL -> WHEEL + button;
			case MOVE -> MOTION + (mouseHeld >= 0 ? mouseHeld : RELEASED);
		};
		if (tracking != VtDecoder.MOUSE_X10) {
			code |= modifiers & (MOUSE_SHIFT | MOUSE_META | MOUSE_CONTROL); // (X10's reports carry none)
		}
		if (decoder.mouseSgr()) {
			press("\u001B[<" + code + ";" + (column + 1) + ";" + (row + 1) + (action == MouseAction.RELEASE ? "m" : "M"));
			return;
		}
		if (action == MouseAction.RELEASE) {
			code = RELEASED | code & ~3;
		}
		if (column + 1 > X10_LARGEST || row + 1 > X10_LARGEST) {
			return; // (too far for its bytes: xterm sends nothing either)
		}
		press("\u001B[M" + (char) (X10_OFFSET + code) + (char) (X10_OFFSET + column + 1) + (char) (X10_OFFSET + row + 1));
	}

	/** Bytes from its keyboard: they wait in the queue, and the interrupt line wakes its computers. */
	public void press(String key) {
		scrollToBottom();
		if (queue(key)) {
			interruptLine.raise();
		}
	}

	/** Whether it takes keys now (see {@link Device#accepting}): typed at a computer that's off, they go nowhere. */
	private boolean accepting;

	@Override
	public void accepting(boolean accepting) {
		this.accepting = accepting;
		if (!accepting && !input.isEmpty()) {
			input.clear();
			changed.run();
		}
	}

	/** Keys typed stay, its program's ({@link Device#suspend}). */
	@Override
	public void suspend() {
		accepting = false;
	}

	/** Keys it holds while it takes none are a saved program's: any other's are dropped as it stops. */
	@Override
	public boolean kept() {
		return !accepting && !input.isEmpty();
	}

	/** Whose bus it was on last: keys typed wait for that board's program. */
	private final com.payonel.modularcomputers.bus.LastBus lastBus = new com.payonel.modularcomputers.bus.LastBus(() -> this.changed.run());

	@Override
	public com.payonel.modularcomputers.bus.LastBus lastBus() {
		return lastBus;
	}

	/** Puts a key (or a report's answer) in the queue, if it takes keys and there's room (none: its bell rings): whether it went in. */
	private boolean queue(String key) {
		if (!accepting) {
			return false; // its computer's off: a key goes nowhere, and nothing's there to beep
		}
		if (inputWaiting() + key.length() > INPUT_CAPACITY) {
			bell.run();
			return false;
		}
		input.addLast(key);
		changed.run();
		return true;
	}

	@Override
	public InterruptLine interruptLine() {
		return interruptLine;
	}

	/** How the block it's in sends what it shows to players. */
	public void setFlusher(Runnable flusher) {
		this.flusher = flusher;
	}

	@Override
	public void flush() {
		flusher.run();
	}

	/** Takes the oldest key typed (or report), if any. */
	public Optional<String> nextKey() {
		String key = input.pollFirst();
		if (key != null) {
			changed.run();
		}
		return Optional.ofNullable(key);
	}

	/**
	 * Takes what's waiting, as one string of bytes, as a read of a serial line's FIFO does: keys
	 * aren't kept apart (an arrow is just its escape sequence's bytes among the others). At most
	 * {@code max} bytes, in whole keys; with {@code atLeastOne}, the start of one that's longer
	 * than that (the rest stays first: a read never gives more than it was asked for, and makes progress).
	 */
	public Optional<String> takeInput(long max, boolean atLeastOne) {
		StringBuilder bytes = new StringBuilder();
		while (!input.isEmpty() && bytes.length() + input.peekFirst().length() <= max) {
			bytes.append(input.pollFirst());
		}
		if (bytes.isEmpty()) {
			if (input.isEmpty() || !atLeastOne || max < 1) {
				return Optional.empty();
			}
			String key = input.pollFirst(); // (longer than was asked: its start, the rest still first, as read(2) reads)
			input.addFirst(key.substring((int) max));
			bytes.append(key, 0, (int) max);
		}
		changed.run();
		return Optional.of(bytes.toString());
	}

	public boolean hasKeys() {
		return !input.isEmpty();
	}

	// ---- device methods ---------------------------------------------------------------------

	@Method(doc = "write(text): sends text to the terminal; escape sequences (VT100/xterm) move the cursor, set colors, erase")
	public Result write(Arguments args) {
		write(args.checkString(0));
		return Result.ok();
	}

	@Method(doc = "getSize(): columns, rows; then the largest it can be made, columns and rows (xterm's resize sequence makes it another size)")
	public Result getSize(Arguments args) {
		Resolution most = largest();
		return Result.ok(buffer.resolution().columns(), buffer.resolution().rows(), most.columns(), most.rows());
	}

	@Override
	public DeviceType type() {
		return DeviceType.TERMINAL;
	}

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

	@Override
	public java.util.Map<String, Object> info() {
		return java.util.Map.of("tier", (long) tier.number(), "width", (long) buffer.resolution().columns(),
			"height", (long) buffer.resolution().rows(), "colors", tier.depth().colors());
	}

	/** Its keys' queue: lossy, as a key with no room is dropped (with a beep); a terminal's, and the console's ({@code ConIn}). */
	public record Keys(java.util.function.LongSupplier waiting, java.util.function.LongSupplier room, java.util.function.LongFunction<Optional<String>> take)
		implements com.payonel.modularcomputers.bus.DeviceQueue {
		@Override
		public String name() {
			return DATA;
		}

		@Override
		public boolean lossless() {
			return false;
		}

		@Override
		public long capacity() {
			return room.getAsLong();
		}

		@Override
		public long used() {
			return waiting.getAsLong();
		}

		@Override
		public String doc() {
			return "the bytes typed, as a serial line sends them, and the reports the terminal answered; a key with no room is dropped, with a beep";
		}

		@Override
		public Result read(long max) {
			return Result.ok(take.apply(max).orElse(null));
		}
	}

	private final java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues = java.util.List.of(
		new Keys(this::inputWaiting, () -> INPUT_CAPACITY, max -> takeInput(max, true)));

	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues;
	}

	/** How many bytes of input wait: a key is one, or a few. */
	public long inputWaiting() {
		return input.stream().mapToLong(String::length).sum();
	}

	/** Keys (and answers to reports) waiting to be read outlast a save. */
	@Override
	public java.util.Map<String, Object> saved() {
		java.util.Map<String, Object> saved = new java.util.LinkedHashMap<>();
		if (!input.isEmpty()) {
			saved.put("input", java.util.List.copyOf(input));
		}
		lastBus.save(saved);
		return saved;
	}

	@Override
	public void restore(java.util.Map<String, Object> saved) {
		lastBus.restore(saved);
		input.clear();
		if (saved.get("input") instanceof java.util.List<?> keys) {
			keys.forEach(key -> input.addLast(String.valueOf(key)));
			changed.run();
		}
	}

	/** Power's gone: a blank screen at its power-on size, the cursor home, default modes, nothing waiting. */
	@Override
	public void powerOff() {
		scrollToBottom();
		history.clear();
		decoder.reset();
		decoder.resize(largest());
		input.clear();
		changed.run();
	}
}
