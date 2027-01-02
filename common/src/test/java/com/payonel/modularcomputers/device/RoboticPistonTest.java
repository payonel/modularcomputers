package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.machine.Reads;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Every move costs a push's power for each block it moves or tries to; extending an arm that's out already is free (user, 2026-10-13). */
class RoboticPistonTest {
	private final RoboticPiston piston = new RoboticPiston();

	RoboticPistonTest() {
		piston.power().supply(this);
		piston.power().collect(0);
	}

	private long owed() {
		return piston.power().collect(0);
	}

	@Test
	void extendingAnArmThatsOutIsFree() {
		piston.moveWith((side, motion) -> RoboticPiston.Moved.ALREADY);
		assertThat(piston.extend(new Arguments(List.of("up"))).first()).isInstanceOf(Long.class);
		assertThat(owed()).isZero();
	}

	/** An arm already where it's asked to be is no failure (the user's: a lit lamp lit again): true, and its end ok. */
	@Test
	void retractingAnArmThatsInIsDoneAtOnceNotAFailure() {
		piston.accepting(true);
		piston.moveWith((side, motion) -> RoboticPiston.Moved.ALREADY);
		assertThat(piston.retract(new Arguments(List.of("up"))).first()).isInstanceOf(Long.class);
		assertThat(Reads.action(piston)).isEqualTo(Map.of("event", "retract", "ok", true));
	}

	/** A program gone as its push is under way: the arm finishes in the world, but its end is no result of the next program's. */
	@Test
	void aMoveUnderWayAsItsProgramEndsIsNoResultOfTheNexts() {
		piston.accepting(true);
		piston.moveWith((side, motion) -> RoboticPiston.Moved.DONE);
		piston.push(new Arguments(List.of("up")));
		piston.accepting(false);
		piston.accepting(true); // (another program)
		assertThat(piston.busy()).isFalse();
		for (int tick = 0; tick <= RoboticPiston.PUSH_TICKS; tick++) {
			piston.tick();
		}
		assertThat(Reads.waiting(piston)).isFalse();
	}

	/** Each block is paid for, in full when the push fails too: it was made all the same (the user's, 2027-01-02). */
	@Test
	void aMoveCostsByTheBlocksItMovesOrTriesTo() {
		int push = com.payonel.modularcomputers.config.ModConfig.costs().pistonPush();
		piston.moveWith((side, motion) -> RoboticPiston.Moved.done(3));
		piston.push(new Arguments(List.of("up")));
		assertThat(owed()).isEqualTo(3L * push);
		piston.moveWith((side, motion) -> RoboticPiston.Moved.cannotPush(12));
		piston.push(new Arguments(List.of("up")));
		assertThat(owed()).isEqualTo(12L * push);
		piston.moveWith((side, motion) -> RoboticPiston.Moved.done(1));
		piston.retract(new Arguments(List.of("up")));
		assertThat(owed()).as("one pulled").isEqualTo(push);
	}

	@Test
	void aMoveAndAFailedPushCost() {
		piston.moveWith((side, motion) -> RoboticPiston.Moved.DONE);
		piston.extend(new Arguments(List.of("up")));
		assertThat(owed()).isEqualTo(com.payonel.modularcomputers.config.ModConfig.costs().pistonPush());
		piston.moveWith((side, motion) -> RoboticPiston.Moved.CANNOT_PUSH);
		assertThat(piston.push(new Arguments(List.of("up"))).first()).as("a command: true, its end says how").isInstanceOf(Long.class);
		assertThat(owed()).isEqualTo(com.payonel.modularcomputers.config.ModConfig.costs().pistonPush());
	}

	/** Its cable port's side is blocked too (the user's): by what's on it, its cable; its end at once, the call true. */
	@Test
	void itsCableSideIsBlockedByItsCable() {
		piston.accepting(true);
		piston.moveWith((side, motion) -> RoboticPiston.Moved.CABLE);
		piston.blockedBy(side -> null, side -> "modularcomputers:cable");
		assertThat(piston.push(new Arguments(List.of("down"))).first()).isInstanceOf(Long.class);
		assertThat(Reads.action(piston))
			.isEqualTo(Map.of("event", "push", "ok", false, "why", "blocked", "name", "modularcomputers:cable", "face", "down",
				"call", Map.of("args", List.of(), "progress", 0L)));
	}

	/** A push that can't move is its end, blocked (the user's: one shape): the block that won't move, and its face, the world's way. */
	@Test
	void aBlockedPushEndsBlockedWithTheBlockAndItsFace() {
		piston.accepting(true);
		piston.moveWith((side, motion) -> RoboticPiston.Moved.CANNOT_PUSH);
		piston.blockedBy(side -> "minecraft:obsidian", side -> "modularcomputers:cable");
		piston.extend(new Arguments(List.of("up")));
		assertThat(Reads.action(piston))
			.isEqualTo(Map.of("event", "extend", "ok", false, "why", "blocked", "name", "minecraft:obsidian", "face", "up",
				"call", Map.of("args", List.of(), "progress", 0L)));
		piston.blockedBy(side -> null, side -> "modularcomputers:cable"); // (more than it moves: no one block)
		piston.push(new Arguments(List.of("front")));
		assertThat(Reads.action(piston)).isEqualTo(Map.of("event", "push", "ok", false, "why", "blocked", "name", "", "face", "front",
			"call", Map.of("args", List.of(), "progress", 0L)));
	}
}
