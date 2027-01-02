package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Result;
import com.payonel.modularcomputers.machine.Reads;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The energy field card's stop and release (the user's: one door, a stop is a stop), and its ends past its reach and without power. */
class FieldCardTest {
	private final FieldCard card = new FieldCard();
	private boolean holding;
	private boolean moving;
	/** What its projector says: a move's end past its reach (its face), what it holds past it now (its face), and why it lost it. */
	private String beyond;
	private String outOfReach;
	private String lost;
	/** How far up what it holds is. */
	private double up;

	FieldCardTest() {
		card.projectorIn(new FieldCard.Projector() {
			@Override
			public Result scan(double range) {
				return Result.ok(List.of());
			}

			@Override
			public Result capture(String id, double[] at) {
				capturedAt = at;
				holding = true;
				return Result.ok("minecraft:pig");
			}

			@Override
			public Result move(double forward, double right, double up) {
				moving = true; // (it never arrives, here)
				moved = List.of(forward, right, up);
				return Result.ok(true);
			}

			@Override
			public void stop() {
				moving = false;
			}

			@Override
			public void release() {
				holding = false;
			}

			@Override
			public Map<String, Object> where() {
				return holding ? Map.of("name", "minecraft:pig", "id", "p", "at", Map.of("forward", 2.0, "right", 0.0, "up", up)) : null;
			}

			@Override
			public Map<String, Object> lastKnown() {
				return Map.of("name", "minecraft:pig", "id", "p", "at", Map.of("forward", 2.0, "right", 0.0, "up", up));
			}

			@Override
			public double[] away(double forward, double right, double to) {
				return holding ? new double[] {forward - 2.0, right, to - up} : null;
			}

			@Override
			public String beyondReach(double forward, double right, double up) {
				return beyond;
			}

			@Override
			public String outOfReach() {
				return outOfReach;
			}

			@Override
			public String check() {
				return lost;
			}
		});
		card.accepting(true);
	}

	/** How far the projector was last asked to move. */
	private List<Double> moved;
	/** Where the projector was last asked to capture, a point (null: by an id). */
	private double[] capturedAt;

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	/** What it held gone between its ticks, its get still gives every field, as it last was. */
	@Test
	void itsGetHasEveryFieldTillItsTickSaysWhatItHeldIsGone() {
		card.capture(args("p"));
		Object before = card.get(args()).first();
		assertThat(before).isEqualTo(Map.of("state", "holding", "name", "minecraft:pig", "id", "p", "at", Map.of("forward", 2.0, "right", 0.0, "up", 0.0)));
		holding = false; // (its hold's record gone)
		assertThat(card.get(args()).first()).isEqualTo(before);
	}

	/** A stopped move's call says how far what it holds went, from where its get said it was. */
	@Test
	void aStoppedMovesProgressIsHowFarItWent() {
		assertThat(card.get(args()).first()).isEqualTo(Map.of("state", "idle"));
		card.capture(args("p"));
		card.called("move", List.of(0L, 0L, 5L));
		card.move(args(0.0, 0.0, 5.0));
		up = 1.5;
		card.stop(args());
		assertThat(Reads.action(card)).isEqualTo(Map.of("event", "move", "ok", false, "why", "stopped",
			"call", Map.of("args", List.of(0L, 0L, 5L), "progress", List.of(0L, 0L, 1.5))));
	}

	/** A moveTo goes from wherever what it holds is to the place given, one left out 0; its result is its own, its progress where it got to. */
	@Test
	void aMoveToGoesToAPlaceAndSaysHowItWentByItsOwnName() {
		assertThat(card.moveTo(args(4.0)).error()).as("nothing held").isEqualTo(FieldCard.NOT_HOLDING.error());
		card.capture(args("p"));
		up = 0.5;
		card.called("moveTo", List.of(4L, 1L));
		card.moveTo(args(4.0, 1.0));
		assertThat(moved).isEqualTo(List.of(2.0, 1.0, -0.5));
		assertThat(card.refusal("move")).as("a move under way, as any").isEqualTo(Buffered.BUSY);
		up = 0.2;
		FieldCard loaded = new FieldCard();
		card.hold(new java.util.UUID(1, 1));
		loaded.restore(card.saved());
		card.stop(args());
		assertThat(Reads.action(card)).isEqualTo(Map.of("event", "moveTo", "ok", false, "why", "stopped",
			"call", Map.of("args", List.of(4L, 1L), "progress", List.of(2L, 0L, 0.2))));
		loaded.accepting(true);
		loaded.arrived();
		assertThat(Reads.action(loaded)).as("under way over a save, it ends by its name").isEqualTo(Map.of("event", "moveTo", "ok", true));
		card.move(args(1.0));
		card.arrived();
		assertThat(Reads.action(card)).as("and the next move by its own").isEqualTo(Map.of("event", "move", "ok", true));
	}

	/**
	 * A point is given as move takes one, three numbers (the user's, 2026-11-18: the method's call is
	 * its file's line, capture 3 0 1); a point wrapped in a table is no argument it takes.
	 */
	@Test
	void aCaptureTakesItsPointAsMoveDoesThreeNumbers() {
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> card.capture(args(List.of(3.0, 0.0, 1.0)))).as("a table: a bad argument")
			.isInstanceOf(Arguments.ArgumentError.class).hasMessageContaining("expected=number");
		assertThat(card.capture(args(3.0, 0.0, 1.0)).failed()).isFalse();
		assertThat(capturedAt).containsExactly(3.0, 0.0, 1.0);
	}

	@Test
	void aReleaseWaitsForAMoveAndAStopEndsItHoldingOn() {
		card.capture(args("pig"));
		card.move(args(0.0, 0.0, 3.0));
		assertThat(card.isFree("release")).as("a release is a command").isFalse();
		assertThat(card.refusal("release")).as("it waits for the move under way").isEqualTo(Buffered.BUSY);
		assertThat(card.isFree("stop")).as("a stop never waits").isTrue();
		assertThat(card.stop(args()).failed()).isFalse();
		assertThat(moving).as("its move stopped where it is").isFalse();
		assertThat(holding).as("holding on").isTrue();
		assertThat(Reads.action(card)).isEqualTo(Map.of("event", "move", "ok", false, "why", "stopped",
			"call", Map.of("args", List.of(), "progress", List.of(0L, 0L, 0L))));
		assertThat(card.refusal("release")).as("then free to let go").isNull();
		card.release(args());
		assertThat(holding).isFalse();
	}

	/** A move past its reach is blocked (the user's: too far is just blocked): its end at once, nothing moved, no block to name, the side of what it holds that meets the edge. */
	@Test
	void aMovePastItsReachEndsBlockedAtOnceAndMovesNothing() {
		card.capture(args("pig"));
		beyond = "up";
		card.called("move", List.of(0L, 0L, 17L));
		assertThat(card.move(args(0L, 0L, 17L)).first()).as("a command: true, its end says how it went").isInstanceOf(Long.class);
		assertThat(moving).as("nothing moved").isFalse();
		assertThat(Reads.action(card)).isEqualTo(Map.of("event", "move", "ok", false, "why", "blocked", "name", "", "face", "up",
			"call", Map.of("args", List.of(0L, 0L, 17L), "progress", List.of(0L, 0L, 0L))));
		assertThat(holding).as("holding on").isTrue();
	}

	/** What it holds past its reach, it lets go: blocked, a move under way's end and a notice (the user's), the side past the edge. */
	@Test
	void outOfItsReachItLetsGoBlockedItsMoveAndANotice() {
		card.capture(args("pig"));
		card.called("move", List.of(3L));
		card.move(args(3L));
		outOfReach = "front";
		lost = Buffered.BLOCKED;
		card.tick(true);
		assertThat(Reads.action(card)).isEqualTo(Map.of("event", "move", "ok", false, "why", "blocked", "name", "", "face", "front",
			"call", Map.of("args", List.of(3L), "progress", List.of(0L, 0L, 0L))));
		assertThat(Reads.event(card)).isEqualTo(Map.of("event", "notice", "why", "blocked", "name", "", "face", "front"));
		assertThat(holding).as("let go").isFalse();
	}

	/** Its power gone, it lets go: a system failure, power missing (the user's), a move under way's end with its call, and a notice. */
	@Test
	void withoutPowerItLetsGoASystemFailurePowerMissing() {
		card.capture(args("pig"));
		card.called("move", List.of(3L));
		card.move(args(3L));
		card.tick(false);
		assertThat(Reads.action(card)).isEqualTo(Map.of("event", "move", "ok", false, "why", "fault", "condition", "missing", "part", "power", "message", "power required",
			"call", Map.of("args", List.of(3L), "progress", List.of(0L, 0L, 0L))));
		assertThat(Reads.event(card)).isEqualTo(Map.of("event", "notice", "why", "fault", "condition", "missing", "part", "power", "message", "power required"));
		assertThat(holding).as("let go").isFalse();
	}
}
