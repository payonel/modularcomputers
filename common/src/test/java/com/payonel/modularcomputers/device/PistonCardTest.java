package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.machine.Reads;
import com.payonel.modularcomputers.runtime.Arguments;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** A piston card is a robotic piston's API in a robot (the user's, 2027-01-02), and needs its robotics, as a crafting card does. */
class PistonCardTest {
	private final PistonCard card = new PistonCard(CardKind.PISTON);
	private final List<String> moved = new ArrayList<>();
	private RoboticsDeviceTest.Drifting body;

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	private static Set<String> methods(Object device) {
		return new TreeSet<>(com.payonel.modularcomputers.runtime.DeviceMethods.of(device).keySet());
	}

	/** The card in a robot, whose arms do as they're told. */
	private RoboticsDevice inARobot() {
		RoboticsDevice robot = new RoboticsDevice();
		body = new RoboticsDeviceTest.Drifting();
		robot.moveWith(body);
		robot.accepting(true);
		card.accepting(true);
		card.robotIn(() -> robot, (face, motion) -> {
			moved.add(motion + " " + face.id());
			return RoboticPiston.Moved.DONE;
		}, face -> null);
		return robot;
	}

	@Test
	void itsMethodsAreARoboticPistons() {
		assertThat(methods(card)).isEqualTo(methods(new RoboticPiston()));
	}

	@Test
	void inACaseEveryMoveIsAFaultRoboticsMissing() {
		for (var answer : List.of(card.push(args("front")), card.extend(args("front")), card.retract(args("front")))) {
			assertThat(answer.failure().table()).containsEntry("why", "fault").containsEntry("condition", "missing").containsEntry("part", "robotics");
		}
		assertThat(card.refusal("push")).as("nothing to wait for").isNull();
	}

	@Test
	void aMoveIsItsArmsAndEndsInItsResult() {
		inARobot();
		card.extend(args("up"));
		assertThat(card.refusal("push")).isEqualTo(Buffered.BUSY);
		assertThat(card.blocker("push")).as("its own news ends the wait").isNull();
		for (int tick = 0; tick <= RoboticPiston.MOVE_TICKS; tick++) {
			card.tick();
		}
		assertThat(moved).containsExactly("EXTEND up");
		assertThat(Reads.action(card)).isEqualTo(Map.of("event", "extend", "ok", true));
	}

	/** On its robot's thrusters a move costs twice as much (the user's, 2027-01-02), one that fails too. */
	@Test
	void inTheAirItsMovesCostTwice() {
		boolean[] flying = {false};
		RoboticsDevice robot = new RoboticsDevice();
		robot.moveWith(new RoboticsDeviceTest.Drifting() {
			@Override
			public boolean flying() {
				return flying[0];
			}
		});
		robot.accepting(true);
		card.accepting(true);
		card.power().supply(this);
		card.power().collect(0);
		card.robotIn(() -> robot, (face, motion) -> RoboticPiston.Moved.cannotPush(2), face -> null);
		int push = com.payonel.modularcomputers.config.ModConfig.costs().pistonPush();
		card.push(args("front"));
		assertThat(card.power().collect(0)).isEqualTo(2L * push);
		flying[0] = true;
		card.push(args("front"));
		assertThat(card.power().collect(0)).isEqualTo(4L * push);
	}

	@Test
	void itWaitsForItsRobotAndForAFieldToLetItGo() {
		RoboticsDevice robot = inARobot();
		robot.walk(args(2L));
		assertThat(card.refusal("push")).isEqualTo(Buffered.BUSY);
		assertThat(card.blocker("push")).as("its robot's news ends the wait").isSameAs(robot);
		robot.stop(args());
		assertThat(card.refusal("push")).isNull();
		body.frozen = true;
		assertThat(card.refusal("push")).isEqualTo(Buffered.HELD);
	}

	@Test
	void offWhereItsRobotsLastCommandLeftItAMoveEndsDrifted() {
		inARobot();
		body.off = true;
		body.drift = Map.of("forward", 1.0, "right", 0.0, "up", 0.0, "heading", 0.0);
		card.push(args("front"));
		assertThat(moved).as("nothing moved").isEmpty();
		assertThat(Reads.action(card)).isEqualTo(Map.of("event", "push", "ok", false, "why", "drifted", "drift", body.drift,
			"call", Map.of("args", List.of(), "progress", 0L)));
	}
}
