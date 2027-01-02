package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Result;
import com.payonel.modularcomputers.machine.Reads;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The robotics device: its actions reach its body, and how they went comes back as events. */
class RoboticsDeviceTest {
	private final RoboticsDevice device = new RoboticsDevice();
	/** What the body was asked, in order. */
	private final List<String> asked = new ArrayList<>();
	/** Why the body refuses to walk (null: it walks). */
	private String refuse;
	/** Where its last command left it, from its origin (null: no position, its origin then). */
	private Map<String, Object> left;

	@BeforeEach
	void body() {
		device.moveWith(new RoboticsDevice.Body() {
			@Override
			public String walk(double forward, double right, double up) {
				asked.add("walk " + forward + " " + right + " " + up);
				return refuse;
			}

			@Override
			public String turn(double degrees) {
				asked.add("turn " + degrees);
				return null;
			}

			@Override
			public void stop() {
				asked.add("stop");
			}

			@Override
			public String fly(double forward, double right, double up) {
				asked.add("fly " + forward + " " + right + " " + up);
				return null;
			}

			@Override
			public String walkTo(double x, double y, double z) {
				asked.add("walkTo " + x + " " + y + " " + z);
				return null;
			}

			@Override
			public Result planned() {
				return left == null ? Buffered.missing("position") : Result.ok(left);
			}

			@Override
			public double toward(int heading) {
				return net.minecraft.util.Mth.wrapDegrees(heading - 180f); // (facing 180)
			}
		});
		device.accepting(true);
		asked.clear();
	}

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	private Object state() {
		return ((Map<?, ?>) device.get(args()).first()).get("state");
	}

	/** A robot has a label (the user's, 2027-01-02), read and set by itself and as any device's, a walk under way or not. */
	@Test
	void itsLabelIsReadAndSetWhileItWalks() {
		String[] home = {null};
		device.labelIn(new com.payonel.modularcomputers.bus.Label(() -> home[0], text -> home[0] = text));
		assertThat(device.getLabel(args()).first()).as("none").isEqualTo("");
		assertThat(device.walk(args(3L)).failed()).isFalse();
		assertThat(device.free()).contains("getLabel", "setLabel");
		assertThat(device.setLabel(args(com.payonel.modularcomputers.runtime.ProgramText.bytes("grävling"))).failed()).isFalse();
		assertThat(home[0]).as("kept as text").isEqualTo("grävling");
		assertThat(device.label()).as("the bus's label is the same one").isEqualTo("grävling");
		assertThat(device.getLabel(args()).first()).as("given as its bytes").isEqualTo(com.payonel.modularcomputers.runtime.ProgramText.bytes("grävling"));
		assertThat(device.setLabel(args("x".repeat(com.payonel.modularcomputers.bus.Label.MAX + 1))).failure().table()).containsEntry("why", "limit").containsEntry("of", "label");
		assertThat(device.setLabel(args("a\nb")).failure().table()).containsEntry("why", "bad_argument").containsEntry("argument", 1L);
		assertThat(home[0]).isEqualTo("grävling");
		device.setLabel(args());
		assertThat(home[0]).as("none again").isNull();
		assertThat(asked).containsExactly("walk 3.0 0.0 0.0");
	}

	@Test
	void aWalkGoesToItsBodyAndEndsInAnEvent() {
		assertThat(device.walk(args(3L, -1L)).first()).isInstanceOf(Long.class);
		assertThat(asked).containsExactly("walk 3.0 -1.0 0.0");
		assertThat(state()).isEqualTo("walking");
		assertThat(Reads.waiting(device)).isFalse();
		device.arrived();
		assertThat(Reads.waiting(device)).isTrue();
		assertThat(Reads.action(device)).as("its end: an event named after its method").isEqualTo(Map.of("event", "walk", "ok", true));
		assertThat(state()).isEqualTo("idle");
	}

	/**
	 * A wait (held, busy) is the board's to say, with the id whose news ends it: one its body says
	 * reaching a program would have no id to wait on (mcos would wait for ever), so it's the host's
	 * bug, an internal error, never a held with no id.
	 */
	@Test
	void aWaitItsBodySaysIsAnInternalErrorNeverAWaitWithNoId() {
		refuse = RoboticsDevice.HELD;
		var result = device.walk(args(5L));
		assertThat(result.failure().table()).isEqualTo(Map.of("why", "fault", "condition", "internal_error", "part", "robotics", "message", "internal error"));
		assertThat(state()).isEqualTo("idle");
	}

	@Test
	void turnsRightAnglesOnly() {
		device.turn(args("left"));
		device.turn(args("around"));
		assertThat(device.turn(args(45L)).failure().table()).as("no degrees: right angles only (the user's)").isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", 45L, "expected", "way"));
		assertThat(asked).containsExactly("turn -90.0", "turn 180.0");
		assertThat(device.turn(args("up")).failure().table()).isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", "up", "expected", "way"));
	}

	/** turnTo faces a heading (the user's): the body says how far, the shorter way; any way of writing a right angle. */
	@Test
	void turnToFacesAHeading() {
		device.turnTo(args(-90L));
		device.turnTo(args(180L));
		device.turnTo(args(90.0));
		device.turnTo(args(270L));
		assertThat(asked).as("facing 180: a right, none, a left, a right").containsExactly("turn 90.0", "turn 0.0", "turn -90.0", "turn 90.0");
		assertThat(device.turnTo(args(45L)).failure().table()).isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", 45L, "expected", "right_angle"));
		assertThat(device.turn(args("north")).failure().table()).as("no direction of the world's").isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", "north", "expected", "way"));
		assertThat(asked).hasSize(4);
	}

	/** Every move must end squared (the user's): whole blocks from its origin, within a 4096th, made exact; else it's refused, a bad argument: the one that wouldn't end squared, as given. */
	@Test
	void aMoveMustEndSquared() {
		assertThat(device.walk(args(4.4)).failure().table()).as("from a block's middle").isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", 4.4, "expected", "squared"));
		assertThat(device.walk(args(2.0, 0L, 0.5)).failure().table()).as("an elevation's change is whole").isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 3L, "value", 0.5, "expected", "squared"));
		assertThat(device.walk(args(2.0, -1L)).failed()).isFalse();
		device.stop(args());
		left = Map.of("x", 0L, "y", 0L, "z", 0.6, "heading", 0L); // (stopped between blocks)
		assertThat(device.walk(args(4.3)).failure().table()).as("it would end at 4.9").isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", 4.3, "expected", "squared"));
		assertThat(device.walk(args(4.4)).failed()).as("the rest of the way: squared").isFalse();
		device.stop(args());
		left = Map.of("x", -0.6, "y", 0L, "z", 0L, "heading", 90L); // (facing its west)
		assertThat(device.walk(args(4.4)).failed()).as("its frame turned: forward lowers x").isFalse();
		device.stop(args());
		left = Map.of("x", 0L, "y", 0.5, "z", 0L, "heading", 0L); // (on a slab)
		assertThat(device.fly(args(0L, 0L, 1L)).failure().table()).as("a flight's height is its feet's: it would end at 1.5").isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 3L, "value", 1L, "expected", "squared"));
		assertThat(device.fly(args(0L, 0L, 1.5 + 1.0 / 8192)).failed()).as("within a 4096th").isFalse();
		device.stop(args());
		assertThat(device.walkTo(args(2.5)).failure().table()).isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", 2.5, "expected", "integer"));
		assertThat(device.walkTo(args(2L, 1L)).failed()).isFalse();
		assertThat(asked).containsExactly("walk 2.0 -1.0 0.0", "stop", "walk 4.4 0.0 0.0", "stop", "walk 4.4 0.0 0.0", "stop",
			"fly 0.0 0.0 1.5", "stop", "walkTo 2.0 1.0 0.0");
	}

	@Test
	void stoppingAWalkEndsItStoppedAndStoppingNothingDoesNothing() {
		device.stop(args());
		assertThat(Reads.waiting(device)).as("nothing was under way").isFalse();
		device.walk(args(2L));
		device.stop(args());
		assertThat(withoutCall(Reads.action(device))).isEqualTo(Map.of("event", "walk", "ok", false, "why", RoboticsDevice.STOPPED));
		assertThat(device.refusal("walk")).as("free again at once").isNull();
	}

	@Test
	void aCommandWhileOneRunsIsRefusedBusyButGetAndStopAreFree() {
		device.walk(args(2L));
		assertThat(device.refusal("turn")).isEqualTo(Buffered.BUSY);
		assertThat(device.refusal("position")).as("a read waits its turn too").isEqualTo(Buffered.BUSY);
		assertThat(device.free()).containsExactlyInAnyOrder("get", "stop", "getLabel", "setLabel");
		assertThat(device.stop(args()).failed()).as("a stop goes through").isFalse();
		assertThat(device.refusal("turn")).isNull();
	}

	/** Blocked is one word, its block and face named fields beside it (the user's: one shape), the block "" when none is named. */
	@Test
	void blockedIsTheWordWithTheBlockAndItsFace() {
		device.walk(args(2L));
		device.blocked("minecraft:stone", "front");
		assertThat(withoutCall(Reads.action(device))).isEqualTo(Map.of("event", "walk", "ok", false, "why", "blocked", "name", "minecraft:stone", "face", "front"));
		device.walk(args(2L));
		device.blocked(null, "up");
		assertThat(withoutCall(Reads.action(device))).as("no block named: \"\", never nil").isEqualTo(Map.of("event", "walk", "ok", false, "why", "blocked", "name", "", "face", "up"));
	}

	@Test
	void withNoProgramTakingDataItStopsAndItsEventsGo() {
		device.walk(args(2L));
		device.arrived();
		device.accepting(false);
		assertThat(asked).endsWith("stop");
		assertThat(Reads.waiting(device)).isFalse();
		assertThat(state()).isEqualTo("idle");
	}

	/** A walk under way at a save goes on after the load (the user's): given again as it was, from where its last command left it. */
	@Test
	void aWalkUnderWayAtASaveGoesOnAfterTheLoad() {
		device.called("walk", List.of(2L));
		device.walk(args(2L));
		var saved = device.saved();
		Drifting body = new Drifting();
		RoboticsDevice loaded = new RoboticsDevice();
		loaded.moveWith(body);
		loaded.restore(saved);
		loaded.accepting(true);
		assertThat(body.asked).as("it walks on").containsExactly("walk");
		assertThat(loaded.busy()).isTrue();
		assertThat(Reads.any(loaded)).as("no end: it goes on").isNull();
	}

	/** One that can't go on (its body won't walk now) ends interrupted, the fallback, its call as given. */
	@Test
	void aCommandThatCantGoOnAfterALoadEndsInterruptedWithItsCall() {
		RoboticsDevice loaded = new RoboticsDevice();
		loaded.moveWith(new Drifting() {
			@Override
			public String walk(double forward, double right, double up) {
				return "no legs";
			}
		});
		loaded.restore(Map.of("active", "walk", "args", List.of(2L)));
		loaded.accepting(true);
		assertThat(Reads.action(loaded)).isEqualTo(Map.of("event", "walk", "ok", false, "why", "interrupted",
			"call", Map.of("args", List.of(2L), "progress", 0L)));
		assertThat(loaded.busy()).isFalse();
	}

	@Test
	void walkingCostsPowerByTheBlock() {
		device.power().supply(this); // (a running board pays)
		device.walked(2.5);
		assertThat(device.power().collect(0)).isEqualTo(250L); // (by the distance, a part of a block too: a running CPU's tick a block, by default)
	}

	/** Its hand's work is paid for once it's done: refused (no container there), it costs nothing (the user's). */
	@Test
	void whatItsHandIsRefusedCostsNothing() {
		boolean[] chest = new boolean[1];
		device.moveWith(new Drifting() {
			@Override
			public Result use(String face) {
				return chest[0] ? Result.ok("used") : Buffered.missing("body");
			}

			@Override
			public Result store(String face, int count, int to) {
				return chest[0] ? Result.ok(false, 3) : Result.fail(com.payonel.modularcomputers.runtime.Failure.notFound("container", face));
			}

			@Override
			public Result take(String face, int slot, int count) {
				return chest[0] ? Result.ok(0) : Result.fail(com.payonel.modularcomputers.runtime.Failure.notFound("container", face));
			}
		});
		device.power().supply(this);
		device.power().collect(0);
		device.use(args("front"));
		device.store(args());
		device.take(args());
		assertThat(device.power().collect(0)).isZero();
		chest[0] = true;
		device.use(args("front"));
		device.store(args()); // (a full chest: an answer, not a refusal)
		device.take(args());
		assertThat(device.power().collect(0)).isEqualTo(3L * com.payonel.modularcomputers.config.ModConfig.costs().hand());
	}

	/** A body that can drift, be off its spot, fall, and says what it was asked to plan. */
	static class Drifting implements RoboticsDevice.Body {
		final List<String> asked = new ArrayList<>();
		Map<String, Object> drift;
		boolean off;
		boolean falling;
		boolean frozen;
		/** Why its walk is refused (null: it walks), and its landing's (null: it lands). */
		String walkRefused;
		String landRefused;

		@Override
		public String walk(double forward, double right, double up) {
			asked.add("walk");
			return walkRefused;
		}

		@Override
		public String land(boolean force) {
			asked.add("land");
			return landRefused;
		}

		@Override
		public String turn(double degrees) {
			asked.add("turn");
			return null;
		}

		@Override
		public void stop() {
			asked.add("stop");
		}

		@Override
		public Map<String, Object> drift() {
			return drift;
		}

		@Override
		public boolean offSpot() {
			return off;
		}

		@Override
		public void replan() {
			asked.add("replan");
		}

		@Override
		public void replanHere() {
			asked.add("replan here");
		}

		@Override
		public boolean falling() {
			return falling;
		}

		@Override
		public boolean frozen() {
			return frozen;
		}
	}

	/** An event without its call (a test about something else). */
	static Object withoutCall(Object event) {
		if (!(event instanceof Map<?, ?> map)) {
			return event;
		}
		Map<Object, Object> rest = new java.util.LinkedHashMap<>(map);
		rest.remove("call");
		return rest;
	}

	/** Lost is one shape (the user's): what was lost (its name), its own id ("" for a block), where it last was, and the call. */
	@Test
	void lostIsTheWordWithItsNameIdAndWhere() {
		device.called("walk", List.of(2L));
		device.walk(args(2L));
		device.lost("minecraft:oak_log", "", RoboticsDevice.toward("up"));
		assertThat(Reads.action(device)).isEqualTo(Map.of("event", "walk", "ok", false, "why", "lost", "name", "minecraft:oak_log", "id", "",
			"at", Map.of("forward", 0L, "right", 0L, "up", 1L), "call", Map.of("args", List.of(2L), "progress", 0L)));
	}

	/** Unbreakable is one shape (the user's), lost's fields: what it is (its name), its own id ("" for a block), where, and the call; only its own method builds it. */
	@Test
	void unbreakableIsTheWordWithItsNameIdWhereAndCall() {
		device.called("walk", List.of(2L));
		device.walk(args(2L));
		device.unbreakable("minecraft:bedrock", "", RoboticsDevice.toward("front"));
		assertThat(Reads.action(device)).isEqualTo(Map.of("event", "walk", "ok", false, "why", "unbreakable", "name", "minecraft:bedrock", "id", "",
			"at", Map.of("forward", 1L, "right", 0L, "up", 0L), "call", Map.of("args", List.of(2L), "progress", 0L)));
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> new DeviceQueues(null, null, () -> {}, () -> true).add(Map.of("event", "swing", "why", "unbreakable")))
			.as("no why built but by its own method").isInstanceOf(IllegalArgumentException.class);
	}

	/**
	 * What it needs missing is one shape (the user's): a call refused answers false, a fault,
	 * condition missing and the part; a command taken while held and refused once let go ends in that shape, with
	 * its call, so the answer and the event it becomes agree.
	 */
	@Test
	void whatItNeedsMissingIsAFaultAtItsCallAndInTheEndItBecomes() {
		refuse = RoboticsDevice.NO_LEGS;
		Result refused = device.walk(args(2L));
		assertThat(refused.error()).isEqualTo(Buffered.FAULT);
		assertThat(refused.failure().table()).as("what's missing").isEqualTo(Map.of("why", "fault", "condition", "missing", "part", "legs", "message", "legs required"));

		Drifting body = new Drifting();
		body.frozen = true;
		RoboticsDevice robot = with(body);
		robot.called("walk", List.of(2L));
		assertThat(robot.walk(args(2L)).first()).as("held: taken, it waits").isInstanceOf(Long.class);
		body.walkRefused = RoboticsDevice.NO_LEGS; // (let go legless)
		body.frozen = false;
		robot.thawed();
		assertThat(Reads.event(robot)).isEqualTo(Map.of("event", "notice", "why", "held", "id", ""));
		assertThat(Reads.action(robot)).isEqualTo(Map.of("event", "walk", "ok", false, "why", "fault", "condition", "missing", "part", "legs", "message", "legs required",
			"call", Map.of("args", List.of(2L), "progress", 0L)));
		assertThat(robot.busy()).isFalse();
	}

	/** A turn taken while held, let go off its spot, ends drifted, once (it ended as it was given again: no second end). */
	@Test
	void aTurnTakenWhileHeldAndLetGoOffItsSpotEndsDriftedOnce() {
		Drifting body = new Drifting();
		body.frozen = true;
		RoboticsDevice robot = with(body);
		robot.turn(args("right"));
		body.off = true;
		body.drift = Map.of("x", 0L, "y", 0L, "z", 2L, "heading", 0L);
		body.frozen = false;
		robot.thawed();
		assertThat(Reads.event(robot)).isEqualTo(Map.of("event", "notice", "why", "held", "id", ""));
		assertThat(withoutCall(Reads.action(robot))).isEqualTo(Map.of("event", "turn", "ok", false, "why", "drifted", "drift", body.drift));
		assertThat(Reads.any(robot)).as("its only end").isNull();
	}

	/** A landing on its legs already has landed (the user's: a move already done is no failure): true, its end ok at once. */
	@Test
	void aLandingOnItsLegsAlreadyIsDone() {
		Drifting body = new Drifting();
		body.landRefused = RoboticsDevice.ON_LEGS;
		RoboticsDevice robot = with(body);
		assertThat(robot.land(args()).first()).isInstanceOf(Long.class);
		assertThat(Reads.action(robot)).isEqualTo(Map.of("event", "land", "ok", true));
		assertThat(robot.busy()).isFalse();
	}

	/**
	 * Held in a field (the user's): a command over time is taken and waits in stasis, nothing said,
	 * and goes once let go; one at once fails held; a stop meanwhile ends the waiting one.
	 */
	@Test
	void heldACommandOverTimeWaitsAndOneAtOnceIsRefused() {
		Drifting body = new Drifting();
		body.frozen = true;
		RoboticsDevice robot = with(body);
		assertThat(robot.refusal("scan")).isEqualTo(RoboticsDevice.HELD);
		assertThat(robot.refusal("walk")).isNull();
		assertThat(robot.walk(args(2L)).first()).isInstanceOf(Long.class);
		assertThat(body.asked).as("it waits: nothing moves").isEmpty();
		assertThat(robot.refusal("turn")).as("one at a time").isEqualTo(Buffered.BUSY);
		assertThat(Reads.any(robot)).as("nothing said").isNull();
		body.frozen = false;
		robot.thawed();
		assertThat(Reads.event(robot)).isEqualTo(Map.of("event", "notice", "why", "held", "id", ""));
		assertThat(body.asked).as("let go, it walks").containsExactly("walk");
		robot.arrived();
		assertThat(Reads.action(robot)).isEqualTo(Map.of("event", "walk", "ok", true));
		body.frozen = true;
		robot.walk(args(1L));
		robot.stop(args());
		assertThat(withoutCall(Reads.action(robot))).as("a stop ends one waiting").isEqualTo(Map.of("event", "walk", "ok", false, "why", "stopped"));
		body.frozen = false;
		body.asked.clear();
		robot.thawed();
		assertThat(body.asked).as("and it doesn't go").doesNotContain("walk");
	}

	/** A shove is said, and nothing more (the user's: no way back of its own; the program corrects it). */
	@Test
	void aShoveIsSaidAndNothingMore() {
		Drifting body = new Drifting();
		RoboticsDevice robot = with(body);
		robot.drifted(Map.of("x", 0L, "y", 0L, "z", 1.5, "heading", 0L));
		assertThat(Reads.event(robot)).isEqualTo(Map.of("event", "notice", "why", "shove", "drift", Map.of("x", 0L, "y", 0L, "z", 1.5, "heading", 0L)));
		assertThat(Reads.any(robot)).as("nothing more").isNull();
		assertThat(body.asked).as("no way back").isEmpty();
		assertThat(robot.busy()).isFalse();
	}

	/**
	 * Positional, always (the user's): off its spot, a command answering at once fails drifted, doing
	 * nothing; one over time without moving it (turn, swing) starts and ends at once, drifted, its
	 * drift and its call; a move goes on from its spot as ever.
	 */
	@Test
	void aPositionalCommandOffItsSpotFailsDrifted() {
		Drifting body = new Drifting();
		body.off = true;
		body.drift = Map.of("x", 0L, "y", 0L, "z", 0.6, "heading", 0L);
		RoboticsDevice robot = with(body);
		assertThat(robot.refusal("scan")).isEqualTo(Buffered.DRIFTED);
		assertThat(robot.refusal("take")).isEqualTo(Buffered.DRIFTED);
		assertThat(robot.refusal("walk")).as("a move: from its spot, as ever").isNull();
		assertThat(robot.refusal("land")).as("a landing is a move").isNull();
		robot.called("turn", List.of("left"));
		assertThat(robot.turn(args("left")).first()).isInstanceOf(Long.class);
		assertThat(Reads.action(robot)).isEqualTo(Map.of("event", "turn", "ok", false, "why", "drifted",
			"drift", Map.of("x", 0L, "y", 0L, "z", 0.6, "heading", 0L), "call", Map.of("args", List.of("left"), "progress", 0L)));
		assertThat(body.asked).as("it didn't turn").isEmpty();
		assertThat(robot.busy()).isFalse();
		CraftingCard card = cardIn(robot);
		assertThat(card.refusal("take")).as("its crafting card's too").isEqualTo(Buffered.DRIFTED);
		assertThat(card.refusal("craft")).as("a craft isn't where the robot is").isNull();
	}

	/** stop() always makes where it is where its last command left it, a command running or not, falling too (the user's). */
	@Test
	void aStopAlwaysTakesWhereItIs() {
		Drifting body = new Drifting();
		RoboticsDevice robot = with(body);
		robot.stop(args());
		assertThat(body.asked).as("nothing running: still where it is").containsExactly("stop", "replan here");
		assertThat(Reads.any(robot)).as("and no event").isNull();
		body.asked.clear();
		body.falling = true;
		robot.stop(args());
		assertThat(body.asked).as("falling: its fall goes on, and where it is is taken").containsExactly("replan here");
	}

	/** A stopped command's end says its call (the user's): its arguments as the board gave them, and how far it got. */
	@Test
	void aStoppedCommandSaysItsCall() {
		Drifting body = new Drifting();
		RoboticsDevice robot = with(body);
		robot.called("walk", java.util.Arrays.asList(20L, null));
		robot.walk(args(20L));
		robot.stop(args());
		assertThat(Reads.action(robot)).isEqualTo(Map.of("event", "walk", "ok", false, "why", "stopped",
			"call", Map.of("args", List.of(20L), "progress", 0L)));
	}

	private static RoboticsDevice with(Drifting body) {
		RoboticsDevice robot = new RoboticsDevice();
		robot.moveWith(body);
		robot.accepting(true);
		return robot;
	}

	/** A fresh boot (its devices reset first) doesn't go on with an old program's command; a program going on after a load does. */
	@Test
	void anInterruptedEndGoesToTheProgramGoingOnNotToAFreshBoot() {
		RoboticsDevice loaded = new RoboticsDevice();
		loaded.moveWith(new Drifting());
		loaded.restore(Map.of("active", "walk"));
		loaded.accepting(false); // (a fresh boot's reset)
		loaded.accepting(true);
		assertThat(Reads.any(loaded)).as("no old end at a fresh boot").isNull();
		RoboticsDevice resumed = new RoboticsDevice();
		resumed.moveWith(new Drifting());
		resumed.restore(Map.of("active", "walk"));
		resumed.accepting(true); // (its program goes on)
		assertThat(resumed.busy()).as("its walk goes on").isTrue();
	}

	/** A stop's plan is where it stopped (the body plans it: on its legs the block it's nearest), not where the stopped command began. */
	@Test
	void aStopPlansWhereItStopped() {
		Drifting body = new Drifting();
		RoboticsDevice robot = with(body);
		robot.walk(args(5L));
		robot.stop(args());
		assertThat(body.asked).containsExactly("walk", "stop", "replan here", "replan here"); // (its end's, and the stop's own: always)
		assertThat(withoutCall(Reads.action(robot))).isEqualTo(Map.of("event", "walk", "ok", false, "why", "stopped"));
	}

	/**
	 * A fall is one notice, said as it begins and as it lands (the user's): why fall, its drift and
	 * the block below; falling, it's busy but for its flights.
	 */
	@Test
	void aFallIsSaidAsItBeginsAndAsItLandsAndWhileItFallsItsBusy() {
		Drifting body = new Drifting();
		RoboticsDevice robot = with(body);
		robot.fallEnds(Map.of("x", 0L, "y", -1L, "z", 0L), "minecraft:stone");
		assertThat(Reads.any(robot)).as("no landing for a fall whose start wasn't said").isNull();
		robot.fallBegins(Map.of("x", 0L, "y", 0L, "z", 0L, "heading", 0L), "minecraft:air");
		assertThat(Reads.event(robot)).isEqualTo(Map.of("event", "notice", "why", "fall",
			"drift", Map.of("x", 0L, "y", 0L, "z", 0L, "heading", 0L), "below", "minecraft:air"));
		body.falling = true;
		assertThat(robot.refusal("walk")).isEqualTo(Buffered.BUSY);
		assertThat(robot.refusal("fly")).as("a tier 2 catches itself on its thrusters (the user's)").isNull();
		assertThat(robot.refusal("flyTo")).isNull();
		assertThat(robot.state()).isEqualTo(RoboticsDevice.FALLING);
		body.falling = false;
		robot.fallEnds(Map.of("x", 0L, "y", -5L, "z", 0L), "minecraft:stone");
		assertThat(Reads.event(robot)).as("landed: its drift the drop").isEqualTo(Map.of("event", "notice", "why", "fall",
			"drift", Map.of("x", 0L, "y", -5L, "z", 0L), "below", "minecraft:stone"));
	}

	/**
	 * A program that starts while its robot falls hears the fall then, and its landing: a command is
	 * refused busy till it lands, and that news is what ends the wait. A load mid-fall says no start again.
	 */
	@Test
	void aProgramStartingMidFallHearsItAndItsLanding() {
		Drifting body = new Drifting();
		RoboticsDevice robot = new RoboticsDevice();
		robot.moveWith(body);
		body.falling = true;
		Map<String, Object> drift = Map.of("x", 0L, "y", 0L, "z", 0L, "heading", 0L);
		robot.fallBegins(drift, "minecraft:air"); // (no program yet)
		assertThat(robot.fallSaid()).isFalse();
		robot.accepting(false);
		robot.accepting(true);
		robot.fallBegins(drift, "minecraft:air"); // (its body's next tick)
		assertThat(robot.fallSaid()).isTrue();
		assertThat((Map<?, ?>) Reads.event(robot)).extracting("why").isEqualTo("fall");
		robot.fallBegins(drift, "minecraft:air");
		assertThat(Reads.event(robot)).as("said once").isNull();
		RoboticsDevice loaded = new RoboticsDevice();
		loaded.moveWith(new Drifting());
		loaded.restore(robot.saved());
		loaded.accepting(true);
		assertThat(loaded.fallSaid()).isTrue();
		loaded.fallEnds(drift, "minecraft:stone");
		assertThat((Map<?, ?>) Reads.event(loaded)).extracting("below").isEqualTo("minecraft:stone");
	}

	/** Its robot unloading stops nothing: what's saved is a command under way, before and after its program goes on. */
	@Test
	void anUnloadKeepsTheCommandUnderWay() {
		Drifting body = new Drifting();
		RoboticsDevice robot = with(body);
		robot.walk(args(5L));
		robot.suspend();
		assertThat(body.asked).as("nothing stopped it").containsExactly("walk");
		assertThat(robot.saved()).containsEntry("active", "walk");
		RoboticsDevice loaded = new RoboticsDevice();
		loaded.moveWith(new Drifting());
		loaded.restore(robot.saved());
		assertThat(loaded.saved()).as("saved again before its program goes on").containsEntry("active", "walk");
	}

	/**
	 * A field holds a robot's robotics only (the user's): a craft under way, the card's own work, goes
	 * on while its robot is held, but every command the card is given waits, held: the robot is what
	 * works the card (the actor), a craft's start and a move between its own slots too.
	 */
	/** A crafting card in {@code robot}, taking data: its bench makes 4 sticks a craft and does nothing else. */
	private static CraftingCard cardIn(RoboticsDevice robot) {
		CraftingCard card = new CraftingCard();
		card.benchIn(new CraftingCard.Bench() {
			@Override
			public boolean robotics() {
				return true;
			}

			@Override
			public RoboticsDevice robot() {
				return robot;
			}

			@Override
			public com.payonel.modularcomputers.runtime.Result list() {
				return com.payonel.modularcomputers.runtime.Result.ok(List.of());
			}

			@Override
			public com.payonel.modularcomputers.runtime.Result craft() {
				return com.payonel.modularcomputers.runtime.Result.ok(Map.of("name", "minecraft:stick", "count", 4L));
			}

			@Override
			public com.payonel.modularcomputers.runtime.Result move(int from, int to, int count) {
				return null;
			}

			@Override
			public com.payonel.modularcomputers.runtime.Result equip(int slot) {
				return null;
			}

			@Override
			public com.payonel.modularcomputers.runtime.Result pickup() {
				return null;
			}

			@Override
			public com.payonel.modularcomputers.runtime.Result drop(String face, int slot, int count) {
				return null;
			}

			@Override
			public com.payonel.modularcomputers.runtime.Result store(String face, int slot, int count, int to) {
				return null;
			}

			@Override
			public com.payonel.modularcomputers.runtime.Result take(String face, int slot, int count, int to) {
				return null;
			}
		});
		card.accepting(true);
		return card;
	}

	@Test
	void aCraftUnderWayGoesOnWhileAFieldHoldsItsRobotAndTheCardsCommandsWait() {
		Drifting body = new Drifting();
		RoboticsDevice robot = with(body);
		CraftingCard card = cardIn(robot);
		assertThat(card.craft(args(1L)).first()).isInstanceOf(Long.class);
		body.frozen = true;
		for (int tick = 0; tick < CraftingCard.CRAFT_TICKS; tick++) {
			card.tick();
		}
		assertThat(card.state()).as("held, its craft done").isEqualTo(CraftingCard.IDLE);
		assertThat(card.refusal("craft")).as("a new craft waits: the robot starts it").isEqualTo(RoboticsDevice.HELD);
		assertThat(card.refusal("move")).as("a move between its own slots too: the robot moves them").isEqualTo(RoboticsDevice.HELD);
		assertThat(card.refusal("take")).as("and its face actions").isEqualTo(RoboticsDevice.HELD);
	}
}
