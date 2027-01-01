package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntUnaryOperator;

/**
 * A redstone card (user design, 2026-10-13; its table API 2026-10-21): it puts out a redstone
 * signal on any face of the block it's in (a computer, a hub), 0 to 15, and reads what's on each
 * face. A block may hold several: it puts out the strongest of theirs on each face. Any change to a
 * face's state, from wherever it came (a signal coming in, its own set, another card in the block),
 * is an event (its interrupt): {event = "change", face, level, powered}, the face as it is now
 * (user, 2026-10-21: a device reports every change to its state).
 * <p>
 * Programs see the faces as a table, by name: {@code {north = {level = 7, powered = 7}, ...}}.
 * {@code powered} is the signal this card puts out there; {@code level} the strongest there,
 * coming in or put out by any card in the block (so a second card reads {@code level = 15,
 * powered = 0} beside a first that puts out 15). {@code get} and {@code set} answer the whole table;
 * {@code set} takes the same table and changes only what it names: {@code powered} (a level is what's
 * detected, so it's ignored). A change costs power; without power, it puts out nothing.
 * <p>
 * It's buffered ({@link Buffered}): {@code set} and {@code get} are commands. A {@code set} is
 * applied at its next tick ({@link #tick}: a change in the world takes a tick, so at most one a
 * tick, the user's), and ends then in its event, every face as {@code get} gives it ({@code result});
 * its own changes raise no face's event (that one says them), the world's still do.
 */
public final class RedstoneCard extends Card implements Buffered {
	/** The faces, in its order (as {@code CardWorld.REDSTONE_FACES}); programs name them as {@link Face} does. */
	public static final List<Face> SIDES = List.of(Face.NORTH, Face.SOUTH, Face.EAST, Face.WEST, Face.UP, Face.DOWN);
	/** A redstone signal's strength, at most (Minecraft's 0 to 15). */
	public static final int MAX_SIGNAL = 15;
	private final InterruptLine line = new InterruptLine();
	/** It works while a running computer has it on its bus (it draws nothing to speak of at rest). */
	private final BusPower power = new BusPower(0);
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.REDSTONE, line, this::changed, this::isAccepting)
		.withActions("how each set went: {seq, event = \"set\", action = the number its call answered, ok, result = every face, as get gives it}")
		.withEvents("each face the world changed: {seq, event = \"change\", face, level, powered}, the face as it is then");
	private final int[] output = new int[SIDES.size()];
	/** What it last saw coming in on each face (from outside the block). */
	private final int[] input = new int[SIDES.size()];
	/** Each face's state as it last reported it, {level, powered}: a change from it is an event. */
	private final int[][] reported = new int[SIDES.size()][2];
	/** What the block's cards put out on a face, the strongest: this card alone, until the block says. */
	private IntUnaryOperator block = side -> output[side];
	/** The faces a {@code set} named, waiting for its tick: face index to signal (null: none waiting). */
	private Map<Integer, Integer> pending;
	/** Tells the world its outputs changed (the block it's in updates its neighbours). */
	private Runnable onOutput = () -> {
	};

	public RedstoneCard() {
		super(CardKind.REDSTONE);
	}

	public void onOutput(Runnable onOutput) {
		this.onOutput = onOutput;
	}

	/** How the block finds what its cards put out on a face (the strongest). */
	public void block(IntUnaryOperator block) {
		this.block = block;
	}

	/** What it puts out on a face (index as {@link #SIDES}). */
	public int output(int side) {
		return output[side];
	}

	/** What came in on a face, seen in the world. */
	public void sense(int side, int value) {
		if (input[side] != value) {
			input[side] = value;
			changed();
			if (!applying) {
				report();
			}
		}
	}

	/** A set is being applied: what the world answers it with (dust beside it) is the set's, not news. */
	private boolean applying;

	/** The signal there: the strongest coming in or put out by the block's cards. */
	private int level(int side) {
		return Math.max(input[side], Math.max(output[side], block.applyAsInt(side)));
	}

	/**
	 * Reports each face whose state changed since it last did (the block calls this when another of
	 * its cards changed what it puts out).
	 */
	public void report() {
		if (queues.kept()) {
			return; // (its computer isn't loaded: what changed meanwhile is told as it's back)
		}
		for (int side = 0; side < SIDES.size(); side++) {
			int level = level(side);
			if (reported[side][0] != level || reported[side][1] != output[side]) {
				reported[side][0] = level;
				reported[side][1] = output[side];
				Map<String, Object> event = new LinkedHashMap<>();
				event.put("event", WeatherCard.CHANGE); // (its state changed: no method caused it)
				event.put("face", SIDES.get(side).id());
				event.put("level", (long) level);
				event.put("powered", (long) output[side]);
				changed();
				queues.add(event);
			}
		}
	}

	@Method(doc = "get([sides]): every face as {level (the signal there, coming in or put out by the block's cards), powered (this card's)} by name (north, south, east, west, up, down; front, back, left and right are taken too, as the block faces); with a table, only the faces it names (as keys or as a list). A command: it waits behind a set")
	public Result get(Arguments args) {
		Map<?, ?> asked = args.optTable(0);
		return Result.ok(sides(asked == null ? allSides() : named(asked)));
	}

	@Method(doc = "set(sides): sets each face named: powered, the signal it puts out (0 to 15); level is what's detected, so it's ignored. An action: its number at once; once the world has it, its result: set, every face as get() (result)")
	public Result set(Arguments args) {
		Map<Integer, Integer> settings = new LinkedHashMap<>();
		for (Map.Entry<?, ?> entry : args.checkTable(0).entrySet()) {
			int side = side(entry.getKey());
			if (!(entry.getValue() instanceof Map<?, ?> fields)) {
				throw new Arguments.ArgumentError(1, Arguments.given(entry.getValue()), "table"); // (a face's settings)
			}
			Object value = fields.get("powered");
			if (value != null) {
				if (!(value instanceof Long || value instanceof Double d && d == Math.rint(d))) {
					throw new Arguments.ArgumentError(1, Arguments.given(value), "integer"); // (a face's powered)
				}
				settings.put(side, (int) Math.clamp(((Number) value).longValue(), 0, MAX_SIGNAL));
			}
		}
		pending = settings; // (all checked: it changes at its next tick)
		long number = queues.begin();
		changed();
		return Result.ok(number);
	}

	@Override
	public Set<String> free() {
		return Set.of();
	}

	@Override
	public java.util.Set<String> actions() {
		return java.util.Set.of("set");
	}

	@Override
	public String refusal(String method) {
		return busy() ? BUSY : null;
	}

	/** A set waiting to be applied. */
	@Override
	public boolean busy() {
		return pending != null;
	}

	/** Its tick, with nothing to look at in the world (a test's). */
	public void tick() {
		tick(() -> {
		});
	}

	/**
	 * Its tick (its block's): a {@code set} waiting is applied, once its program takes data (a set
	 * restored with a load waits for it), and ends. {@code sense} looks at the world again after (what
	 * came back, dust beside it, is the set's: its event says each face as it is then).
	 */
	public void tick(Runnable sense) {
		if (pending == null || !isAccepting()) {
			return;
		}
		Map<Integer, Integer> settings = pending;
		pending = null;
		boolean changedOutput = false;
		for (Map.Entry<Integer, Integer> setting : settings.entrySet()) {
			int side = setting.getKey();
			if (output[side] != setting.getValue()) {
				power.charge(com.payonel.modularcomputers.config.ModConfig.costs().redstoneChange());
				output[side] = setting.getValue();
				changedOutput = true;
			}
		}
		if (changedOutput) {
			changed();
			onOutput.run(); // (the block's other cards report: their levels may change)
			applying = true;
			sense.run(); // (what the world answers its change with)
			applying = false;
			for (int side : settings.keySet()) {
				reported[side][0] = level(side); // (its own change: the set's event says it, no face's)
				reported[side][1] = output[side];
			}
			report();
		}
		queues.ended("set", sides(allSides()));
	}

	private int side(Object name) {
		return SIDES.indexOf(face(name));
	}

	private static Set<Integer> allSides() {
		Set<Integer> all = new LinkedHashSet<>();
		for (int side = 0; side < SIDES.size(); side++) {
			all.add(side);
		}
		return all;
	}

	/** The faces a table names: its string keys, and the names in its list (other values ignored: not filters). */
	private Set<Integer> named(Map<?, ?> table) {
		Set<Integer> sides = new LinkedHashSet<>();
		for (Map.Entry<?, ?> entry : table.entrySet()) {
			sides.add(side(entry.getKey() instanceof String ? entry.getKey() : entry.getValue()));
		}
		return sides;
	}

	private Map<String, Object> sides(Set<Integer> which) {
		Map<String, Object> sides = new LinkedHashMap<>();
		for (int side : which) {
			Map<String, Object> fields = new LinkedHashMap<>();
			fields.put("level", (long) level(side));
			fields.put("powered", (long) output[side]);
			sides.put(SIDES.get(side).id(), fields);
		}
		return sides;
	}

	@Override
	public BusPower power() {
		return power;
	}

	/** Its events waiting, what it puts out, what it saw coming in and last reported (so a load isn't a change). */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		saved.put("input", Arrays.stream(input).mapToObj(v -> (Object) (long) v).toList());
		saved.put("output", Arrays.stream(output).mapToObj(v -> (Object) (long) v).toList());
		saved.put("reported", Arrays.stream(reported).flatMapToInt(Arrays::stream).mapToObj(v -> (Object) (long) v).toList());
		if (pending != null) {
			Map<String, Object> waiting = new LinkedHashMap<>(); // (a set accepted before the save is still applied, and still ends)
			pending.forEach((side, signal) -> waiting.put(SIDES.get(side).id(), (long) signal));
			saved.put("pending", waiting);
		}
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
		restoreSides(saved.get("input"), input);
		restoreSides(saved.get("output"), output);
		pending = null;
		if (saved.get("pending") instanceof Map<?, ?> waiting) {
			pending = new LinkedHashMap<>();
			for (Map.Entry<?, ?> entry : waiting.entrySet()) {
				int side = -1;
				for (int i = 0; i < SIDES.size(); i++) {
					if (SIDES.get(i).id().equals(entry.getKey())) {
						side = i;
					}
				}
				if (side >= 0 && entry.getValue() instanceof Long signal) {
					pending.put(side, (int) Math.clamp(signal, 0, MAX_SIGNAL));
				}
			}
		}
		if (saved.get("reported") instanceof List<?> values) {
			for (int i = 0; i < values.size() && i < reported.length * 2; i++) {
				reported[i / 2][i % 2] = values.get(i) instanceof Long v ? (int) Math.clamp(v, 0, MAX_SIGNAL) : 0;
			}
		}
	}

	private static void restoreSides(Object kept, int[] sides) {
		if (kept instanceof List<?> values) {
			for (int i = 0; i < sides.length && i < values.size(); i++) {
				sides[i] = values.get(i) instanceof Long v ? (int) Math.clamp(v, 0, MAX_SIGNAL) : 0;
			}
		}
	}

	/** It stopped taking data: its events go, and a set waiting (its program's gone). */
	@Override
	protected void dropData() {
		queues.clear();
		pending = null;
		report(); // (told to nobody: the next program starts from what's there now)
	}

	@Override
	public void accepting(boolean accepting) {
		super.accepting(accepting);
		if (accepting) {
			report();
		}
	}

	@Override
	public void suspend() {
		super.suspend();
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

	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues.list();
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	/** Power's gone: it puts out nothing. */
	@Override
	public void powerOff() {
		pending = null;
		boolean any = false;
		for (int i = 0; i < output.length; i++) {
			any |= output[i] != 0;
			output[i] = 0;
		}
		queues.clear();
		if (any) {
			changed();
			onOutput.run();
			report(); // (dropped while it doesn't take data: its board has let it go)
		}
	}
}
