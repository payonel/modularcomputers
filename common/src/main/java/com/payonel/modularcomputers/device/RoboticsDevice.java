package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A robot's robotics device (user design, 2026-10-24): its body's motors, soldered onto its board,
 * the only way it moves (a robot never acts on its own). It walks to a point given relative to
 * itself, in its own frame (forward, right, up), or to a place (x, y, z, by the position it believes:
 * {@code setPosition} makes that the world's), turns in place, and stops. It senses the six spaces round it, named in its own
 * frame ({@link Face}), and works with what's in its hand: uses it on a space
 * (places a block, opens a door, presses a button), breaks a block with it (in a player's time), and
 * moves it in and out of a container. It flies on its thrusters (the user's design, 2026-10-25):
 * {@code fly} leaves its legs standing where it is and fires beams from their sockets (it walks
 * nowhere, works as a player off the ground does, and can be shoved, while it does), {@code land} brings it down onto its legs. A body ({@link Body}:
 * a golem) does the work, and tells it how it went. Every block walked, every action and every tick
 * its thrusters fire costs power.
 * <p>
 * It's buffered ({@link Buffered}): one command at a time. A command that runs over time (a walk,
 * a turn, a flight, a landing, a block's breaking) ends in its event, named after its method:
 * {@code {event = "walk", ok = false, why = "blocked", name = "minecraft:oak_log", face = "front"}}. Its commands run
 * from where its last command left it (only a command's end or a stop moves that point). Shoved off
 * it (in the air, or by a piston on its legs) it stays where it was put, saying so once the shove's
 * over ({@code notice}, {@code why = "shove"}, its {@code drift}): no way back of its own, the program
 * corrects it ({@code walk()}, {@code fly()}) or takes where it is ({@code stop()}). A positional
 * command given off that spot fails {@code drifted} (one answering at once) or ends so (one over
 * time). Falling on its legs (a block gone from under it) it's busy till it lands, a {@code fall}
 * notice as it begins and as it lands. Held in a field (any field) its robotics freezes ({@code
 * held} notices as it's taken and let go): what it was doing pauses, a command over time given then
 * waits till it's let go, one answering at once is refused {@code held}, and the field's carry moves
 * its origin with it. {@code get}, {@code stop} and {@code sync} are free.
 */
public final class RoboticsDevice implements Device, Buffered {
	public static final String IDLE = "idle";
	public static final String WALKING = "walking";
	public static final String TURNING = "turning";
	public static final String BREAKING = "breaking";
	public static final String FLYING = "flying";
	public static final String HOVERING = "hovering";
	public static final String LANDING = "landing";
	/** What it's doing while it falls on its legs (nothing it was asked: a block gone under it). */
	public static final String FALLING = "falling";
	/**
	 * The event of whatever happened to it that no program asked for (the user's, 2026-10-29: one
	 * type, so a program tells at once what it asked for from what came to it), {@code why} saying it.
	 */
	public static final String NOTICE = "notice";
	/** Its commands taken while it falls (the user's): a tier 2 catches itself on its thrusters, its legs dropped. */
	private static final java.util.Set<String> CATCHES = java.util.Set.of("fly", "flyTo");
	/**
	 * The commands that act where its last command left it and answer at once (the user's: positional,
	 * always): given off its spot ({@link Body#offSpot}), each fails, {@link Buffered#DRIFTED}, doing
	 * nothing; never a way back (the last two a crafting card's in it: they act where it is too).
	 */
	private static final java.util.Set<String> POSITIONAL = java.util.Set.of("use", "scan", "contents", "store", "take", "drop", "pickup");
	/** The commands over time, taken while held (they wait in stasis till it's let go); every other is refused held then. */
	private static final java.util.Set<String> OVER_TIME = java.util.Set.of("walk", "walkTo", "fly", "flyTo", "turn", "turnTo", "land");
	/** The commands that act there over time without moving it: given off its spot, each starts and ends at once, drifted. */
	private static final java.util.Set<String> POSITIONAL_OVER_TIME = java.util.Set.of("turn", "turnTo", "swing");
	/** Where a container is when no face is given: in front of it. */
	public static final String CONTAINER_FACE = "front";

	/** What does the moving: a robot's body in the world. */
	public interface Body {
		/**
		 * Starts walking to the point {@code forward}, {@code right} and {@code up} blocks from it, in
		 * its own frame; null when it started, else why not.
		 */
		String walk(double forward, double right, double up);

		/** Starts turning {@code degrees} (to its right; negative: its left); null, or why not. */
		String turn(double degrees);

		/**
		 * The degrees to turn (to its right; negative: its left) from the heading its last command left
		 * it to face {@code heading}, by its own heading, the shorter way.
		 */
		default double toward(int heading) {
			return 0;
		}

		/** Stops at once, where it is, no centering (a block it was breaking left as it is). */
		void stop();

		/** What's in the space at {@code face} (one of {@link Face#NAMES}), or in all six by face (null). */
		default Result scan(String face) {
			return Buffered.missing("body");
		}

		/** What its hand holds (an item's table; {@code off}: its off hand), or nil. */
		default Result held(boolean off) {
			return Buffered.missing("body");
		}

		/**
		 * Starts flying on its thrusters to the point {@code forward}, {@code right} and {@code up}
		 * blocks from it, in its own frame, its legs left standing where it was if it stood on them:
		 * null when it started, else why not.
		 */
		default String fly(double forward, double right, double up) {
			return NO_THRUSTERS;
		}

		/** Starts walking to the point {@code x}, {@code y}, {@code z} from its origin, in the origin's frame: null, or why not. */
		default String walkTo(double x, double y, double z) {
			return NO_POSITION;
		}

		/** Starts flying to the point {@code x}, {@code y}, {@code z} from its origin, in the origin's frame: null, or why not. */
		default String flyTo(double x, double y, double z) {
			return NO_POSITION;
		}

		/** Where it really is from its origin, in the origin's frame: {x, y, z, heading}. */
		default Result position() {
			return Buffered.missing("position");
		}

		/** Its plan: where its last command left it, from its origin: {x, y, z, heading}. */
		default Result planned() {
			return position();
		}

		/** How far its body is off its plan, {x, y, z, heading} (the origin's frame), or null when it's on it. */
		default Map<String, Object> drift() {
			return null;
		}

		/** Its plan becomes where it is now (a command ended there). */
		default void replan() {
		}

		/**
		 * Its plan becomes where it is, a command cut short (a stop, a load): the point it's at, on its legs
		 * as in the air (the user's: a stop squares nothing), its heading the nearest right angle; in a
		 * field, its plan as it was (the field's carry moves it).
		 */
		default void replanHere() {
			replan();
		}

		/** Whether it's falling on its legs, nothing it was asked (a block gone from under it). */
		default boolean falling() {
			return false;
		}

		/**
		 * Whether it's off where its last command left it, so a positional command there could act
		 * otherwise (the user's): out of that block (its middle's, so half a block either way, up and
		 * down too, is still on it), or facing another right angle.
		 */
		default boolean offSpot() {
			return false;
		}

		/** How far a block it's breaking has got, 0 to 1 (0: none). */
		default double breaking() {
			return 0;
		}

		/** A break given again after a load goes on from as far as it had got (0 to 1). */
		default void resumeBreaking(double progress) {
		}

		/** Whether a field holds it: its robotics frozen. */
		default boolean frozen() {
			return false;
		}

		/** Whether a field holds it now, the moment it takes hold (its body notices at its tick: {@link #frozen}). */
		default boolean held() {
			return frozen();
		}

		/**
		 * Says where it is now (on its block's middle, facing the nearest right angle): {@code x},
		 * {@code y}, {@code z} from its origin, facing {@code heading} (as the game's: 0 south, 90 west; a
		 * right angle), its origin moved to make it so: null, or why not.
		 */
		default String setPosition(long x, long y, long z, int heading) {
			return NO_POSITION;
		}

		/** Whether it finds its way round things (the game's pathfinder) or goes straight. */
		default boolean pathfinding() {
			return false;
		}

		default void pathfinding(boolean on) {
		}

		/**
		 * Starts coming down onto its legs, below it (its event: landed, or blocked): null, or why not;
		 * {@code force}, with none there, straight down onto the ground, legless, still running.
		 */
		default String land(boolean force) {
			return NO_THRUSTERS;
		}

		/** Its thrusters stop: what they held up falls (the program that flew it ended). */
		default void release() {
		}

		/** Whether its thrusters hold it up, still (flying stopped: hovering). */
		default boolean hovering() {
			return false;
		}

		/** Whether it's on its thrusters. */
		default boolean flying() {
			return false;
		}

		/** Whether it stands on its legs. */
		default boolean legs() {
			return true;
		}

		/** Swaps what its hands hold. */
		default Result swap() {
			return Buffered.missing("body");
		}

		/** Uses what it holds on the space at {@code face}, as a player's right click: what it did, or false and why. */
		default Result use(String face) {
			return Buffered.missing("body");
		}

		/** Swings what it holds at {@code face}: what it met, done ({@link #swung}: a creature hit, air there), or "breaking" (the block there: its event, broke or failed), or false and why. */
		default Result swing(String face) {
			return Buffered.missing("body");
		}

		/** What the container at {@code face} holds: its slots with items in, each an item's table and its slot. */
		default Result contents(String face) {
			return Buffered.missing("body");
		}

		/**
		 * Puts up to {@code count} of what it holds into the container at {@code face} (its slot
		 * {@code to}, from 1; 0: where it fits): true and 0 when none is left, else false and how many are.
		 */
		default Result store(String face, int count, int to) {
			return Buffered.missing("body");
		}

		/** Takes up to {@code count} from the container at {@code face} (its slot {@code slot}, from 1; 0: the first it can) into its hand: how many came. */
		default Result take(String face, int slot, int count) {
			return Buffered.missing("body");
		}
	}

	private final InterruptLine line = new InterruptLine();
	private final BusPower power = new BusPower(0);
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.ROBOTICS, line, this::changed, () -> this.accepting)
		.withActions("how each walk, walkTo, fly, flyTo, turn, land and swing went: {seq, event = its method, action = the number its call answered, ok, result, or why and its fields, and its call}")
		.withEvents("what happened to it that no program asked for: {seq, event = \"notice\", why = \"shove\", drift} once a shove's over, {why = \"fall\", drift, below} as a fall begins and as it lands, {why = \"held\", id} as a field takes hold (id: the field's own) and as it lets go (id \"\"), or {why = \"blocked\", name, face, position} as a pathfinding walk's way meets what it didn't expect");
	private Body body = new Body() {
		@Override
		public String walk(double forward, double right, double up) {
			return NO_BODY;
		}

		@Override
		public String turn(double degrees) {
			return NO_BODY;
		}

		@Override
		public void stop() {
		}
	};
	/** The command running (its method's name; null: none). */
	private String active;
	/** The last command the board gave it and its arguments, as given (the board's {@link #called}). */
	private String calledMethod;
	private java.util.List<Object> calledArgs = java.util.List.of();
	/** The command running's arguments, and where its last command left it as it started (its progress is from there). */
	private java.util.List<Object> activeArgs = java.util.List.of();
	private Map<?, ?> startedAt;
	/** A stop's call, taken before its body stopped. */
	private Map<String, Object> stopCall;
	private boolean accepting;
	/** The command under way at the save it was loaded from, to go on with once its program takes data (null: none), its arguments, and how far a break had got. */
	private String resume;
	private java.util.List<Object> resumeArgs = java.util.List.of();
	private double resumeBreaking;
	private Runnable onChange = () -> {
	};

	@Override
	public DeviceType type() {
		return DeviceType.ROBOTICS;
	}

	/** Where its robot's label lives (the robot's name, its item's when it's picked up). */
	private com.payonel.modularcomputers.bus.Label label = com.payonel.modularcomputers.bus.Label.NONE;

	/** Where its robot's label lives. */
	public void labelIn(com.payonel.modularcomputers.bus.Label label) {
		this.label = label;
	}

	@Override
	public com.payonel.modularcomputers.bus.Label labelHome() {
		return label;
	}

	@Method(doc = "getLabel(): the robot's label, \"\" with none: the robot's name, as a name tag or an anvil gives it, its item's when it's picked up")
	public Result getLabel(Arguments args) {
		String label = label();
		return Result.ok(label == null ? "" : com.payonel.modularcomputers.runtime.ProgramText.bytes(label));
	}

	@Method(doc = "setLabel([label]): gives the robot a label, its name in the world, up to 50 characters, or none (\"\" or nothing given)")
	public Result setLabel(Arguments args) {
		return com.payonel.modularcomputers.bus.Label.give(this, type().name().toLowerCase(java.util.Locale.ROOT), args.get(0) == null ? null : args.checkString(0), 1);
	}

	/** Whether its robot is on its thrusters. */
	boolean flying() {
		return body.flying();
	}

	/** Its body: what moves (a golem). */
	public void moveWith(Body body) {
		this.body = body;
	}

	@Method(doc = "walk(forward[, right[, up]]): walks that far from where its last command left it, in its own frame (forward the way it faces, right to its right, up its elevation's change, whole blocks), facing as it was. It must end on a block's middle, whole blocks from its origin (within a 4096th), else it's refused, a bad argument ({why = \"bad_argument\", argument, value, expected = \"squared\"}: the one that wouldn't end squared): from a block's middle whole numbers do, and after a stop the rest of the way. It goes direct, in a straight line there (walk(3, 4) on the diagonal), without turning (it walks backwards, or sideways), its body as wide as it is going into every block on that line. What the game lets be pushed in its way (a creature, a player, a boat, a minecart) it shoves aside (ahead, with no room aside), by the game's collisions, never into a block, and walks on; what can't be pushed (a standing golem, an armor stand, its legs), or has no room to go, stops it as a block does (blocked, name its type's id). Without pathfinding (the default) it keeps to the line, stepping freely within its elevation (onto a slab, over carpet), up a block at a time (a jump) only while up is above, down at most 3 at a time only while up is below, never into fire or a fluid other than water (water it walks through: it sinks, and walks the bottom); with pathfinding it walks the same line, its elevation free on the way, and where something stops it, finds its way back onto the line past it, as far as the server's pathfinding range of walking, in the loaded world (none: blocked, name \"\"); meeting something on that way it didn't expect, it says so (a notice: blocked, name, face, position) and looks again (it looks past no things: one it can't push, still there, stops it again, a notice each time). With none, it goes back to where its last command left it. An action: its number at once (its result: walk, ok, or not and why, on the last block's middle it reached: blocked, with name, what stopped it, a block, air too, a drop it can't take or an elevation it couldn't reach, or a thing it couldn't push, its type's, and face, its own that met it), or false and why it can't start")
	public Result walk(Arguments args) {
		double[] by = numbers(args);
		Move move = args.count() == 0 ? new Move(by, null) : squared(args, by, false); // (none: back to where its last command left it)
		if (move.why() != null) {
			return Result.fail(move.why());
		}
		Result waits = waitsHeld("walk", args);
		return waits != null ? waits : start("walk", body.walk(move.by()[0], move.by()[1], move.by()[2]));
	}

	/**
	 * How near a whole block a move's end counts as squared, in blocks (the user's): the game's own grain
	 * for where an entity is, as its moves reach players (VecDeltaCodec's steps: a 4096th of a block).
	 */
	public static final double SQUARED = 1.0 / 4096;
	/**
	 * What an argument takes when a point given isn't whole ({@code integer}: walkTo, flyTo,
	 * setPosition), or a move wouldn't end squared ({@code squared}: walk, fly, on a block's middle,
	 * whole blocks from its origin): a bad argument's {@code expected}.
	 */
	public static final String INTEGER = "integer";
	public static final String SQUARED_END = "squared";

	/** A move's numbers (forward, right, up) in its own frame, ready for its body, or why it can't be made. */
	private record Move(double[] by, com.payonel.modularcomputers.runtime.Failure why) {
	}

	/** Arguments 0 to 2 (forward, right, up, or a place's x, y, z; 0 when not given). */
	private static double[] numbers(Arguments args) {
		double[] at = new double[3];
		for (int i = 0; i < at.length; i++) {
			at[i] = args.count() > i && args.get(i) != null ? args.checkNumber(i) : 0;
		}
		return at;
	}

	/** Arguments 0 to 2 as whole numbers, each within {@link #SQUARED} of one (made it), or why one isn't. */
	private static Move integers(Arguments args) {
		double[] at = numbers(args);
		for (int i = 0; i < at.length; i++) {
			double whole = Math.rint(at[i]);
			if (Math.abs(at[i] - whole) >= SQUARED) {
				return new Move(null, com.payonel.modularcomputers.runtime.Failure.badArgument(i + 1, args.get(i), INTEGER));
			}
			at[i] = whole;
		}
		return new Move(at, null);
	}

	/**
	 * A move {@code by} (forward, right, up) in its own frame, from where its last command left it,
	 * which must end squared (the user's): on a block's middle, a walk's up a whole change of elevation
	 * (the block its feet are in), a flight's up its feet's height whole from its origin, each within
	 * {@link #SQUARED} of whole. Its numbers made to end exactly there, or why not (where it would end).
	 */
	private Move squared(Arguments args, double[] by, boolean flight) {
		Result from = body.planned();
		Map<?, ?> at = from.failed() || !(from.first() instanceof Map<?, ?> map) ? Map.of() : map;
		double x = coordinate(at, "x");
		double y = coordinate(at, "y");
		double z = coordinate(at, "z");
		int quarter = (int) Math.floorMod(Math.round(coordinate(at, "heading") / 90), 4);
		// Its frame into the origin's: facing 0 its forward is +z and its right -x, turning with its heading.
		int cos = QUARTER_COS[quarter];
		int sin = QUARTER_COS[(quarter + 3) % 4];
		double[] end = {z + by[0] * cos - by[1] * sin, x - by[0] * sin - by[1] * cos, flight ? y + by[2] : by[2]};
		double[] whole = new double[end.length];
		for (int i = 0; i < end.length; i++) {
			whole[i] = Math.rint(end[i]);
			if (Math.abs(end[i] - whole[i]) >= SQUARED) {
				// (the argument that moves it along that axis of its origin's, z then x: a quarter turn swaps forward and right)
				int argument = i == 2 ? 3 : (cos != 0) == (i == 0) ? 1 : 2;
				return new Move(null, com.payonel.modularcomputers.runtime.Failure.badArgument(argument, args.get(argument - 1), SQUARED_END)); // (as given)
			}
		}
		double south = whole[0] - z;
		double east = whole[1] - x;
		return new Move(new double[] {south * cos - east * sin, 0 - east * cos - south * sin, flight ? whole[2] - y : whole[2]}, null);
	}

	/** A quarter turn's cosine, for each of the four (0, 90, 180, 270 degrees). */
	private static final int[] QUARTER_COS = {1, 0, -1, 0};

	private static double coordinate(Map<?, ?> at, String name) {
		return at.get(name) instanceof Number number ? number.doubleValue() : 0;
	}

	/**
	 * What its body says it can't start without, as its body says it ({@link #NO_LEGS},
	 * {@link #NO_THRUSTERS}): never a program's word; it answers {@code false, {why = "fault", condition =
	 * "missing", part, message}} (the user's), the shape of the end it becomes when it's given again once let go.
	 */
	public static final String NO_LEGS = "no legs";
	public static final String NO_THRUSTERS = "no thrusters";
	/** Its body's words for no body at all (no golem: a test's) and no position to move from. */
	public static final String NO_BODY = "no body";
	public static final String NO_POSITION = "no position";
	/** What a use came to when the game did nothing with it (a click on stone): no failure, the click given (the user's). */
	public static final String NOTHING = "nothing";
	/** Its body's word for a landing on its legs already: done (no failure, the user's). */
	public static final String ON_LEGS = "on legs";

	/** Its body's refusal as a program's answer: what's missing in its shape, else as said. */
	private static Result answer(String why) {
		return switch (why) {
			case NO_LEGS -> Buffered.missing(MISSING_LEGS);
			case NO_THRUSTERS -> Buffered.missing(MISSING_THRUSTERS);
			case NO_BODY -> Buffered.missing("body");
			case NO_POSITION -> Buffered.missing("position");
			// (a wait, held or busy, is the board's to say, with whose news ends it: from its body, the host's bug)
			default -> Result.fail(com.payonel.modularcomputers.runtime.Failure.internalError(DeviceType.ROBOTICS.name().toLowerCase(java.util.Locale.ROOT),
				new IllegalStateException("its body refused " + why)));
		};
	}

	/** A command that runs over time started (null: it did; else why not, refused): true, and it's busy till it ends. */
	private Result start(String method, String why) {
		if (ON_LEGS.equals(why)) { // (a landing on its legs already: done as it starts, the user's, an arm out extended)
			long number = begin(method);
			end(true, null, null);
			return Result.ok(number);
		}
		if (why != null) {
			return answer(why);
		}
		return Result.ok(begin(method));
	}

	/** An action begins: its arguments (as the board gave them) and where it starts from are kept, for its call. Its number (its own still, given again). */
	private long begin(String method) {
		active = method;
		activeArgs = method.equals(calledMethod) ? calledArgs : java.util.List.of();
		Result planned = body.planned();
		startedAt = planned.failed() ? null : (Map<?, ?>) planned.first();
		long number = queues.begin();
		changed();
		return number;
	}

	/**
	 * A command over time given while a field holds it (the user's): it's taken, and waits in stasis,
	 * its call kept, nothing said till it's let go, then it goes (a stop meanwhile ends it); null, it
	 * isn't held.
	 */
	private Result waitsHeld(String method, Arguments args) {
		if (!body.held()) {
			return null;
		}
		long number = begin(method);
		resume = method;
		resumeArgs = DeviceQueues.given(args.values());
		waitingHeld = true;
		return Result.ok(number);
	}

	/** A command taken while held, waiting to go when it's let go. */
	private boolean waitingHeld;

	/** The field let it go, and it's down: it says so (held, id ""), and a command taken while held goes now. */
	public void thawed() {
		queues.heldNotice(""); // (nothing holds it now: the same notice, its id "", the user's)
		if (waitingHeld) {
			waitingHeld = false;
			active = null;
			resume(false);
		}
	}

	@Override
	public void called(String method, java.util.List<Object> args) {
		calledMethod = method;
		calledArgs = DeviceQueues.given(args);
	}

	/**
	 * The command running's call: {args, progress}, its arguments as given and how far it got, in
	 * their terms (the user's): a walk's or a flight's {forward, right, up} done, in its own frame
	 * as it began; a walkTo's or flyTo's where it is, {x, y, z} from its origin; a turn's degrees turned; a turnTo's heading now; a
	 * landing's blocks come down; a swing's break so far, 0 to 1.
	 */
	private Map<String, Object> call() {
		Object progress = 0L;
		Result now = body.position();
		if (startedAt != null && !now.failed() && now.first() instanceof Map<?, ?> at) {
			double dx = number(at.get("x")) - number(startedAt.get("x"));
			double dy = number(at.get("y")) - number(startedAt.get("y"));
			double dz = number(at.get("z")) - number(startedAt.get("z"));
			double heading = Math.toRadians(number(startedAt.get("heading")));
			progress = switch (String.valueOf(active)) {
				case "walk", "fly" -> java.util.List.of(tidy(dz * Math.cos(heading) - dx * Math.sin(heading)),
					tidy(-dx * Math.cos(heading) - dz * Math.sin(heading)), tidy(dy));
				case "walkTo", "flyTo" -> java.util.List.of(tidy(number(at.get("x"))), tidy(number(at.get("y"))), tidy(number(at.get("z"))));
				case "turn" -> tidy(net.minecraft.util.Mth.wrapDegrees(number(at.get("heading")) - number(startedAt.get("heading"))));
				case "turnTo" -> tidy(number(at.get("heading")));
				case "land" -> tidy(-dy);
				case "swing" -> tidy(body.breaking());
				default -> 0L;
			};
		}
		return DeviceQueues.call(activeArgs, progress);
	}

	private static double number(Object value) {
		return value instanceof Number n ? n.doubleValue() : 0;
	}

	/** A measure as said: a whole number as one, else to a thousandth. */
	private static Object tidy(double value) {
		double kept = Math.rint(value * FALL_GRAIN) / FALL_GRAIN;
		return kept == Math.rint(kept) ? (Object) (long) kept : kept;
	}

	/**
	 * The command running ended: its plan is where it is now (one cut short, by a stop or a load:
	 * where it is, its heading squared), and its event says how it went.
	 */
	private void end(boolean ok, String why, Object result) {
		end(ok, why, null, null, result);
	}

	/** A command's end, its way back's too ({@code block}, {@code face}: a {@link #BLOCKED}'s). */
	private void end(boolean ok, String why, String block, String face, Object result) {
		String method = active;
		if (method == null) {
			return;
		}
		if (waitingHeld) { // (taken while held, ended before it went: a stop)
			waitingHeld = false;
			resume = null;
		}
		Map<String, Object> call = STOPPED.equals(why) && stopCall != null ? stopCall
			: STOPPED.equals(why) || BLOCKED.equals(why) || INTERRUPTED.equals(why) || LOST.equals(why) || UNBREAKABLE.equals(why) ? call() : null; // (before its plan moves)
		stopCall = null;
		active = null;
		if (STOPPED.equals(why) || INTERRUPTED.equals(why)) {
			body.replanHere();
		} else {
			body.replan();
		}
		changed();
		if (STOPPED.equals(why)) {
			queues.stopped(method, call);
		} else if (INTERRUPTED.equals(why)) {
			queues.interrupted(method, call);
		} else if (LOST.equals(why)) {
			queues.lost(method, lostName, lostId, lostAt, call);
		} else if (UNBREAKABLE.equals(why)) {
			queues.unbreakable(method, lostName, lostId, lostAt, call);
		} else if (BLOCKED.equals(why)) {
			queues.blocked(method, block, face, call);
		} else if (ok && why == null) {
			queues.ended(method, result);
		} else {
			throw new IllegalArgumentException(method + "'s end has no shape for " + why); // (each why its own method, the user's)
		}
	}

	@Method(doc = "walkTo([x[, y[, z]]]): walks to the block at x, y, z, whole numbers (bad_argument, expected integer: when one isn't), 0 when not given, from its origin (as position gives them), as walk does. An action: its number at once (its result: walkTo, ok, or not and why), or false and why")
	public Result walkTo(Arguments args) {
		Move to = integers(args);
		if (to.why() != null) {
			return Result.fail(to.why());
		}
		Result waits = waitsHeld("walkTo", args);
		return waits != null ? waits : start("walkTo", body.walkTo(to.by()[0], to.by()[1], to.by()[2]));
	}

	@Method(doc = "flyTo([x[, y[, z]]]): (a tier 2 golem's) flies to the block at x, y, z, whole numbers (bad_argument, expected integer: when one isn't), 0 when not given, from its origin (as position gives them), as fly does. An action: its number at once (its result: flyTo, ok, or not and why), or false and why")
	public Result flyTo(Arguments args) {
		Move to = integers(args);
		if (to.why() != null) {
			return Result.fail(to.why());
		}
		Result waits = waitsHeld("flyTo", args);
		return waits != null ? waits : start("flyTo", body.flyTo(to.by()[0], to.by()[1], to.by()[2]));
	}

	@Method(doc = "position(): where its last command left it (what its next command goes from), from its origin: {x, y, z, heading}, in blocks and degrees, as the game's own: x east, y up, z south; heading 0 south, 90 west, 180 north, -90 east. They're what it believes: set down, it's at 0, 0, 0 with heading 0, whichever way it faces, and setPosition tells it better. A command: it waits behind the one running. (Where it is now, a shove away from there included: get.) Its origin is set where it stands as it's set down, in each dimension it first comes to, and by setPosition; kept through reboots and shoves, each dimension's its own, carried with it by a field; lost only when it's picked up")
	public Result position(Arguments args) {
		return body.planned();
	}

	@Method(doc = "setPosition([x[, y[, z[, heading]]]]): says where it is now, in whole blocks, and the way it faces, heading (a right angle: 0 south, 90 west, 180 north, -90 east), each 0 when not given, its origin (in this dimension) moved to make it so: position then gives exactly these. It moves onto its block's middle and turns to the nearest right angle first. Given the world's own numbers (a GPS card's, or the debug screen's), its places and its turns are the world's")
	public Result setPosition(Arguments args) {
		Move given = integers(args);
		if (given.why() != null) {
			return Result.fail(given.why());
		}
		long[] at = {(long) given.by()[0], (long) given.by()[1], (long) given.by()[2]};
		int heading = args.count() > 3 && args.get(3) != null ? rightAngle(args, 3) : 0;
		if (heading < 0) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(4, args.get(3), "right_angle"));
		}
		String why = body.setPosition(at[0], at[1], at[2], heading);
		return why == null ? Result.ok() : answer(why);
	}

	@Method(doc = "setPathfinding(on): whether walk, fly, walkTo and flyTo find their way round things (a walk keeps to its line and comes back onto it past what's in its way, never turning, however far; a flight's way the game's pathfinder's, only so far) or go straight (the default). Kept through reboots; off again when it's picked up")
	public Result setPathfinding(Arguments args) {
		body.pathfinding(args.checkBoolean(0));
		return Result.ok();
	}

	@Method(doc = "turn(way): turns a right angle in place, \"left\" or \"right\", or two, \"around\". An action: its number at once (its result: turn), or false and why")
	public Result turn(Arguments args) {
		Object way = args.get(0);
		double degrees = switch (way instanceof String name ? name : "") {
			case "left" -> -90;
			case "right" -> 90;
			case "around" -> 180;
			default -> Double.NaN;
		};
		if (Double.isNaN(degrees)) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, com.payonel.modularcomputers.runtime.Arguments.given(way), "way"));
		}
		return turned("turn", args, () -> degrees);
	}

	@Method(doc = "turnTo(heading): turns in place, the shorter way, to face a heading, a right angle, by its own heading, as position says it (0 south, 90 west, 180 north, -90 east, once it's told the world's); facing it already, no turn, its result all the same. An action: its number at once (its result: turnTo), or false and why")
	public Result turnTo(Arguments args) {
		int heading = rightAngle(args, 0);
		if (heading < 0) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, args.get(0), "right_angle"));
		}
		return turned("turnTo", args, () -> body.toward(heading));
	}

	/** A heading given as argument {@code n}, as one from 0 to 270; -1 when it's no right angle. */
	private static int rightAngle(Arguments args, int n) {
		double heading = args.checkNumber(n);
		return heading != Math.rint(heading) || Math.floorMod((long) heading, 90) != 0 ? -1 : (int) Math.floorMod((long) heading, 360);
	}

	/** Starts a turn ({@code degrees}, to its right, asked as it starts: from where its last command left it). */
	private Result turned(String method, Arguments args, java.util.function.DoubleSupplier degrees) {
		Result waits = waitsHeld(method, args);
		if (waits != null) {
			return waits;
		}
		if (body.offSpot()) {
			return drifted(method);
		}
		Result started = start(method, body.turn(degrees.getAsDouble()));
		if (!started.failed()) {
			power.charge(com.payonel.modularcomputers.config.ModConfig.costs().turn());
		}
		return started;
	}

	@Method(doc = "stop(): stops what it's doing at once, where it is, no centering (flying, it hovers there; a block it was breaking is left as it is; falling, its fall goes on): the command running ends, stopped. Where its last command left it becomes where it is now, a command running or not (the only thing that moves it there: a shove or a fall doesn't): its next command goes on from exactly there, on its legs as in the air (its heading the nearest right angle), no squaring first. Falling, a fly() then catches it there. Never waits; answers where it stopped, {x, y, z, heading}, as position gives it")
	public Result stop(Arguments args) {
		stopCall = active == null ? null : call(); // (how far it got, before its body stops: a break's progress goes with it)
		if (!body.falling()) {
			body.stop(); // (falling, nothing of its own moves: gravity's fall goes on, its speed kept)
		}
		end(false, STOPPED, null);
		body.replanHere(); // (where it is: its next command goes on from here, a command cut short or none)
		Result at = body.position();
		return at.failed() ? Result.ok(true) : Result.ok(at.first());
	}

	@Method(doc = "scan([face]): every thing in the space at a face (front, back, left, right, up or down: its own), a list, or with none, the six spaces by face, a list each: its creatures and items first, each {kind = \"entity\", name, id, at}, then the space's own block, always one (air too), {kind = \"block\", name, id = \"\", at, state, hardness, solid, container}, {kind = \"fluid\", name, id = \"\", at, amount, source} or {kind = \"air\", name, id = \"\", at}: name what it is (its registry id), id its own (a block has none), at where it is, {forward, right, up} in its frame; as the field card's scan gives things")
	public Result scan(Arguments args) {
		String face = args.count() > 0 && args.get(0) != null ? face(args, 0) : null;
		return body.scan(face);
	}

	@Method(doc = "held([hand]): what its hand holds (\"off\": its off hand, where it catches what it breaks with nowhere else to put it), {name, count, maxCount, damage, maxDamage, label} (maxCount the most a stack of it holds), or nil")
	public Result held(Arguments args) {
		Object hand = args.count() > 0 ? args.get(0) : null;
		if (hand != null && !"off".equals(hand) && !"main".equals(hand)) {
			throw new Arguments.ArgumentError(1, hand, "hand"); // (main or off)
		}
		return body.held("off".equals(hand));
	}

	@Method(doc = "swap(): swaps what its hands hold (its main hand works; its off hand catches), as a player's swap key")
	public Result swap(Arguments args) {
		return body.swap();
	}

	@Method(doc = "use(face): uses what it holds on the space at a face, as a player's right click: places a block, opens a door, presses a button, uses a tool or a bucket; what it did (\"placed\", \"used\", \"nothing\": the game did nothing with it), or false and why")
	public Result use(Arguments args) {
		String face = face(args, 0);
		return power.paid(body.use(face), com.payonel.modularcomputers.config.ModConfig.costs().hand());
	}

	@Method(doc = "swing(face): swings what it holds at a face, as a player's left click: an action, its number at once, every swing ending in its result (swing, ok and result {kind, name, id, kept, dropped}: what it met, a scan's thing, and how many of what it broke dropped it caught, its storage first, else its off hand, and how many stayed in the world): a creature there is hit, as hard as a player's swing (full strength once the weapon has recovered), its end at once; air (or a fluid) there, nothing to hit, its end at once; else the block there breaks, as a player breaks it (its tool matters: a pickaxe for stone, an axe for wood), a break of the place as a player's is (another block pushed in, it goes on into it; another item in its hand, it starts again; held in a field, it pauses), its end once it's broken; or not and why: lost, air there now, or unbreakable, the game won't let it be broken (bedrock, a protected place), each with its name, id \"\" and where it is, and its call; or false and why")
	public Result swing(Arguments args) {
		String face = face(args, 0);
		if (body.offSpot()) {
			return drifted("swing");
		}
		Result result = body.swing(face);
		if (result.failed()) {
			return result;
		}
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().hand());
		long number = begin("swing");
		if (!BREAKING.equals(result.first())) {
			end(true, null, result.first()); // (done as it was given: a creature hit, or air there; its end at once, as every swing has one, the user's)
		}
		return Result.ok(number);
	}

	/** What a swing met, its end's result: the thing, {@code kind}, {@code name}, {@code id}, and how many of its drops it kept and how many stayed in the world. */
	public static Map<String, Object> swung(String kind, String name, String id, long kept, long dropped) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("kind", kind);
		result.put("name", name);
		result.put("id", id);
		result.put("kept", kept);
		result.put("dropped", dropped);
		return result;
	}

	@Method(doc = "contents([face]): what the container at a face (in front when none is given) holds: a list of its slots with something in, each {slot, name, count, ...}")
	public Result contents(Arguments args) {
		return body.contents(args.count() > 0 && args.get(0) != null ? face(args, 0) : CONTAINER_FACE);
	}

	@Method(doc = "store([face][, count[, to]]): puts what it holds (or count of it) into the container at a face (in front when none is given), into its slot to or where it fits: true, 0 when none of it is left in its hand; false and how many are, when the container's full; or false and why (not_found: a container, its face; or a slot, to)")
	public Result store(Arguments args) {
		int at = args.count() > 0 && args.get(0) instanceof String ? 1 : 0;
		String face = at == 1 ? face(args, 0) : CONTAINER_FACE;
		int count = args.count() > at && args.get(at) != null ? count(args, at) : Integer.MAX_VALUE;
		int to = args.count() > at + 1 && args.get(at + 1) != null ? count(args, at + 1) : 0;
		return power.paid(body.store(face, count, to), com.payonel.modularcomputers.config.ModConfig.costs().hand());
	}

	@Method(doc = "take([face][, slot[, count]]): takes items from the container at a face (in front when none is given) into its hand (from a slot, or the first it can; all it can hold, or count): how many came (0: none it could), or false and why")
	public Result take(Arguments args) {
		int at = args.count() > 0 && args.get(0) instanceof String ? 1 : 0;
		String face = at == 1 ? face(args, 0) : CONTAINER_FACE;
		int slot = args.count() > at && args.get(at) != null ? count(args, at) : 0;
		int count = args.count() > at + 1 && args.get(at + 1) != null ? count(args, at + 1) : Integer.MAX_VALUE;
		return power.paid(body.take(face, slot, count), com.payonel.modularcomputers.config.ModConfig.costs().hand());
	}

	/** The face named by argument {@code n}: one of {@link Face#NAMES}. */
	private static String face(Arguments args, int n) {
		Object name = args.get(n);
		if (!(name instanceof String face) || !Face.NAMES.contains(face)) {
			throw new Arguments.ArgumentError(n + 1, name, "face");
		}
		return face;
	}

	/** A positive whole number, argument {@code n}. */
	private static int count(Arguments args, int n) {
		double value = args.checkNumber(n);
		if (value < 1 || value != Math.floor(value)) {
			throw new Arguments.ArgumentError(n + 1, args.get(n), "count"); // (1 or more)
		}
		return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
	}

	@Method(doc = "fly(forward[, right[, up]]): (a tier 2 golem's) flies on its thrusters that far from where its last command left it, in its own frame, without turning, straight there (never through blocks, fire, or a fluid other than water: blocked by it; with pathfinding, round them), shoving nothing (a flying bot can't: only a walk does), blocked by any thing in its way, a creature too (name its type's id); its legs, if it stands on them, are left standing where it was, and its thrusters fire beams from their sockets. In the air it walks nowhere, uses what it holds as a player off the ground does, and can be shoved (it stays where it was put, saying so in a notice: a program brings it back, fly() with no arguments, or takes where it is, stop()). It must end on a squared point, whole blocks from its origin, its feet's height too (within a 4096th), else it's refused (bad_argument, expected squared). With no arguments, it takes off where it stands and holds there, or goes back to where its last command left it. An action: its number at once (its result: fly, ok, or not and why), or false and why")
	public Result fly(Arguments args) {
		double[] by = numbers(args);
		Move move = args.count() == 0 ? new Move(by, null) : squared(args, by, true); // (none: off where it stands, or back to where its last command left it)
		if (move.why() != null) {
			return Result.fail(move.why());
		}
		Result waits = waitsHeld("fly", args);
		return waits != null ? waits : start("fly", body.fly(move.by()[0], move.by()[1], move.by()[2]));
	}

	@Method(doc = "land([force]): (a tier 2 golem's) a move, from where its last command left it: comes down onto its legs, standing below there however far down (within three blocks to the side), and onto them; a thing in its way, a creature too, it can't shove (only a walk does): blocked by it (name its type's id); force, with none there, comes straight down onto the ground beneath it without them, still running (its thrusters off; it walks nowhere, and flies again to fetch them), as safely as a crash would, but on. An action: its number at once (its result: land, ok, or not and why: blocked, down, at once, without force finding no legs below by what it found there instead; coming down into fire or a fluid other than water, by it; onto a thing, by it; with force finding nothing under it down to the world's bottom by air; it goes on hovering), on its legs already, done: its number, its result ok; or false and why")
	public Result land(Arguments args) {
		boolean force = args.count() > 0 && args.get(0) != null && args.checkBoolean(0);
		Result waits = waitsHeld("land", args);
		return waits != null ? waits : start("land", body.land(force));
	}

	/** The body got down onto its legs. */
	public void landed() {
		end(true, null, null);
	}

	/** Its thrusters fired a tick (flying or hovering): their cost. */
	public void thrusted() {
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().thrusters());
	}

	/** The body hovers again (a flight given up, a landing blocked). */
	public void hovering() {
		changed();
	}

	@Method(doc = "get(): live, never waiting: {state, legs, pathfinding, position, planned, drift}: what it's doing now (idle, walking, turning, breaking, flying, hovering, landing, falling or held), whether it stands on its legs, whether it finds its way round things, where it really is and where its last command left it (planned; each as position gives it), and how far it's away from there ({x, y, z, heading}, heading the degrees it's turned to the right, negative to the left; all 0 when it's there)")
	public Result get(Arguments args) {
		Map<String, Object> now = new LinkedHashMap<>();
		now.put("state", state());
		now.put("legs", body.legs());
		now.put("pathfinding", body.pathfinding());
		Result position = body.position();
		if (!position.failed()) {
			now.put("position", position.first());
		}
		Result planned = body.planned();
		if (!planned.failed()) {
			now.put("planned", planned.first());
		}
		Map<String, Object> drift = body.drift();
		now.put("drift", drift != null ? drift : NO_DRIFT); // (always there: none, on its spot)
		return Result.ok(now);
	}

	/** The body walked {@code blocks} more (its cost). */
	public void walked(double blocks) {
		power.charge((int) Math.ceil(blocks * com.payonel.modularcomputers.config.ModConfig.costs().walk()));
	}

	/** The body got where it was going (a walk, a flight, its way back to its plan). */
	public void arrived() {
		end(true, null, null);
	}

	/**
	 * A block stopped the body ({@code block}: its id, null when none can be named; {@code face}: its
	 * face that met it, its own: front, back, left, right, up or down).
	 */
	public void blocked(String block, String face) {
		end(false, BLOCKED, block, face, null);
	}

	/**
	 * Its pathfinding walk, going the way it found, met what that way didn't expect ({@code block}: its
	 * id, "" when none can be named; {@code face}: its own that met it; {@code position}: where it
	 * stood, from its origin): it says so, a notice, and searches again (its walk goes on, or ends
	 * blocked, its own end).
	 */
	public void blockedOnItsWay(String block, String face, Map<String, Object> position) {
		queues.blockedOnItsWay(block, face, position);
	}

	/** The body finished turning. */
	public void turned() {
		end(true, null, null);
	}

	/**
	 * The body broke the block it was breaking ({@code block}: its name): {@code kept}, how many of
	 * what it dropped it caught (its storage, else its off hand), {@code dropped}, how many stayed in
	 * the world.
	 */
	public void broke(String block, int kept, int dropped) {
		end(true, null, swung("block", block, "", kept, dropped));
	}

	/**
	 * What a command was acting on is gone (the user's: lost): {@code name} what it was (its registry
	 * id), {@code id} its own id ("" for a block: blocks have none), {@code at} where it last was,
	 * {forward, right, up} in its own frame from where its last command left it.
	 */
	public void lost(String name, String id, Map<String, Object> at) {
		thing(LOST, name, id, at);
	}

	/**
	 * The game won't let what a command acted on be broken (the user's: unbreakable): what it is,
	 * its own id ("" for a block) and where, as {@link #lost}'s. Said by its end, never at its call:
	 * a call fails only when it can't be given (the user's).
	 */
	public void unbreakable(String name, String id, Map<String, Object> at) {
		thing(UNBREAKABLE, name, id, at);
	}

	private void thing(String why, String name, String id, Map<String, Object> at) {
		lostName = name;
		lostId = id;
		lostAt = at;
		end(false, why, null);
	}

	/** A lost or unbreakable end's what, its id and where (for its event). */
	private String lostName;
	private String lostId;
	private Map<String, Object> lostAt;

	/** A face as where its block is, {forward, right, up} in its own frame (a block from its spot). */
	public static Map<String, Object> toward(String face) {
		long forward = "front".equals(face) ? 1 : "back".equals(face) ? -1 : 0;
		long right = "right".equals(face) ? 1 : "left".equals(face) ? -1 : 0;
		long up = "up".equals(face) ? 1 : "down".equals(face) ? -1 : 0;
		return Map.of("forward", forward, "right", right, "up", up);
	}

	/**
	 * A field took hold of it ({@code field}: that field's own id): it says so, {@code {event =
	 * "notice", why = "held", id}}, and what it was doing pauses (a break too: no tools in a field,
	 * its break going on once it's let go). Let go, the same notice says {@code id = ""}: nothing holds it.
	 */
	public void frozen(String field) {
		queues.heldNotice(field); // (a command under way pauses, a swing too: the user's)
	}

	/**
	 * Shoved off where its last command left it (its body found it so, once it's over: hovering, or
	 * standing idle on its legs): it says so, and nothing more (the user's: no way back of its own; a
	 * program corrects it, walk() or fly(), or takes where it is, stop()).
	 */
	public void drifted(Map<String, Object> drift) {
		if (active != null) {
			return;
		}
		queues.shove(drift);
	}

	/** A positional command over time given off its spot: it starts and ends at once, drifted, its drift and its call. */
	private Result drifted(String method) {
		Map<?, ?> drift = body.drift(); // (before it begins: running, it has none)
		long number = begin(method);
		Map<String, Object> call = call();
		active = null;
		changed();
		queues.drifted(method, drift == null ? NO_DRIFT : drift, call);
		return Result.ok(number);
	}

	/**
	 * A fall nothing asked for (a block gone from under it), as it begins and as it lands: it says so
	 * each time, its drift then (in its origin's frame) and the block under it (its landing's news
	 * ends a wait for it). A fall it caught itself (a flight) has no landing to say: that flight's
	 * own end says it.
	 */
	public void fallBegins(Map<String, Object> drift, String below) {
		if (!fallSaid && accepting) { // (no program to take it, a golem set down settling: one starting meanwhile hears it then, as it's refused busy till its landing)
			fallSaid = true;
			sayFall(drift, below);
			changed();
		}
	}

	/** Whether the fall it's in was said: its landing will be. */
	public boolean fallSaid() {
		return fallSaid;
	}

	/** The fall's landing: said only for a fall whose start was said (in pairs). */
	public void fallEnds(Map<String, Object> drift, String below) {
		if (fallSaid) {
			fallSaid = false;
			sayFall(drift, below);
		}
	}

	private void sayFall(Map<String, Object> drift, String below) {
		queues.fall(drift, below);
	}

	/** A fall's start was said, its landing to come (a caught fall's never does: {@link #caught}). Saved: a load mid-fall says its landing alone. */
	private boolean fallSaid;

	/** A fall it caught itself (a flight taken mid-fall): no landing to say, its flight's end says it. */
	public void caught() {
		fallSaid = false;
	}

	/** How finely a measure is said: to a thousandth of a block (or a degree). */
	private static final double FALL_GRAIN = 1000;

	/** What it's doing now. */
	public String state() {
		if (body.frozen()) {
			return HELD;
		}
		if (active == null) {
			return body.falling() ? FALLING : body.hovering() ? HOVERING : IDLE;
		}
		return switch (active) {
			case "walk", "walkTo" -> WALKING;
			case "fly", "flyTo" -> FLYING;
			case "turn", "turnTo" -> TURNING;
			case "land" -> LANDING;
			case "swing" -> BREAKING;
			default -> active; // (no other runs over time)
		};
	}

	@Override
	public java.util.Set<String> free() {
		return java.util.Set.of("get", "stop", "getLabel", "setLabel"); // (a label is no move's: it waits for none)
	}

	/**
	 * Why it can't take {@code method} now: held (a field holds it), busy (a command runs, or it's
	 * falling), or drifted (a positional command answering at once, given off its spot).
	 */
	@Override
	public Map<String, Object> drift() {
		Map<?, ?> drift = body.drift();
		Map<String, Object> said = new LinkedHashMap<>();
		if (drift != null) {
			drift.forEach((axis, by) -> said.put(String.valueOf(axis), by));
		}
		return said.isEmpty() ? Buffered.super.drift() : said;
	}

	@Override
	public java.util.Set<String> actions() {
		return java.util.Set.of("walk", "walkTo", "fly", "flyTo", "turn", "turnTo", "land", "swing");
	}

	@Override
	public String refusal(String method) {
		if (active != null) {
			return BUSY; // (one at a time: one running, paused in a field or not)
		}
		if (body.held()) {
			return OVER_TIME.contains(method) ? null : HELD; // (over time it's taken and waits in stasis; at once it can't act: held, the user's)
		}
		if (body.falling() && !CATCHES.contains(method)) {
			return BUSY; // (its landing's news ends the wait)
		}
		if (POSITIONAL.contains(method) && body.offSpot()) {
			return DRIFTED; // (positional, always: off its spot it can't act where it should, and never goes back by itself)
		}
		return null;
	}

	/** Its results end a wait for the action running; its notices one for a field's hold, or a fall (it lands: no program's action). */
	@Override
	public String waitsFor() {
		return active != null ? com.payonel.modularcomputers.bus.DeviceQueue.ACTIONS : com.payonel.modularcomputers.bus.DeviceQueue.EVENTS;
	}

	/** Whether its body is off where its last command left it, so a positional command of another device's ends drifted too (a piston card's). */
	public boolean offSpot() {
		return body.offSpot();
	}

	/** Whether a command of its own is moving or turning it. */
	public boolean moving() {
		return active != null && OVER_TIME.contains(active);
	}

	/** Whether it's running a command now (its body's ticks ask: a stop, a freeze). */
	@Override
	public boolean busy() {
		return active != null;
	}

	private void changed() {
		onChange.run();
	}

	@Override
	public void onChange(Runnable changed) {
		this.onChange = changed;
	}

	@Override
	public BusPower power() {
		return power;
	}

	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues.list();
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	/** It takes data only while a program runs on its board: else its events go, and it stops. */
	@Override
	public void accepting(boolean accepting) {
		this.accepting = accepting;
		if (accepting && resume != null && !waitingHeld) {
			resume(true); // (the command under way at the save goes on, the user's)
		}
		if (!accepting) {
			queues.clear();
			resume = null; // (a fresh start: an old program's command isn't the next one's)
			waitingHeld = false;
			fallSaid = false; // (nor its fall: the next program hears it begin)
			body.stop();
			body.release(); // (its thrusters stop with its program: what they held up falls)
			active = null;
			changed();
		}
	}

	/** Its robot unloads, its program saved: nothing stops, a command under way goes on after the load ({@link #saved}). */
	@Override
	public void suspend() {
		accepting = false;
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
	public void powerOff() {
		accepting(false);
	}

	/**
	 * Its events waiting, and the command it was running, with its arguments (and a break's
	 * progress): it goes on after the load (the user's), given again as it was, from where its last
	 * command left it, so it ends where it would have; one that can't ends interrupted.
	 */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		saved.put("falling", fallSaid);
		if (active != null) {
			saved.put("active", active);
			saved.put("args", new java.util.ArrayList<>(activeArgs));
			if ("swing".equals(active)) {
				saved.put("breaking", body.breaking());
			}
		} else if (resume != null) { // (loaded, its program not on yet: still under way)
			saved.put("active", resume);
			saved.put("args", new java.util.ArrayList<>(resumeArgs));
			saved.put("breaking", resumeBreaking);
		}
		return saved;
	}

	/** The command under way at the save, given again (its call as it was): else, it can't go on, interrupted. */
	private void resume(boolean afterLoad) {
		String method = resume;
		java.util.List<Object> args = resumeArgs;
		resume = null;
		calledMethod = method;
		calledArgs = args;
		Result again;
		try {
			again = com.payonel.modularcomputers.runtime.DeviceMethods.invoke(this, method, new Arguments(new java.util.ArrayList<>(args)));
		} catch (RuntimeException e) {
			again = Result.fail(com.payonel.modularcomputers.runtime.Failure.internalError(type().name().toLowerCase(java.util.Locale.ROOT), e));
		}
		if (!again.failed()) { // (going, or ended as it started: drifted, a landing on its legs)
			if ("swing".equals(method) && method.equals(active)) {
				body.resumeBreaking(resumeBreaking); // (its break as far as it had got)
			}
			return;
		}
		begin(method);
		Map<String, Object> call = call();
		active = null;
		changed();
		if (afterLoad) {
			queues.interrupted(method, call); // (the fallback: it couldn't go on after the load)
		} else {
			queues.refused(method, again, call); // (let go, it couldn't start: its call's answer, in its end's shape)
		}
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
		fallSaid = Boolean.TRUE.equals(saved.get("falling"));
		// (it goes on as the program goes on: it takes data then)
		resume = saved.get("active") instanceof String was ? was : null;
		resumeArgs = saved.get("args") instanceof java.util.List<?> args ? java.util.List.copyOf(new java.util.ArrayList<Object>(args)) : java.util.List.of();
		resumeBreaking = saved.get("breaking") instanceof Number n ? n.doubleValue() : 0;
	}
}
