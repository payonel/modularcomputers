package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.machine.Reads;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What a device holds for the program, and settings a program made, outlast a save (user, 2026-10-13: a save isn't a power cut). */
class SavedStateTest {
	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	@Test
	void keysWaitingInATerminalAreKept() {
		Terminal terminal = new Terminal(Resolution.DEFAULT);
		terminal.accepting(true); // on a running board\'s bus
		terminal.press("a");
		terminal.press("\u001b[A");
		Terminal loaded = new Terminal(Resolution.DEFAULT);
		loaded.restore(terminal.saved());
		assertThat(Reads.waiting(loaded)).isTrue();
		assertThat(Reads.raw(loaded, "data")).as("a read takes every byte waiting").isEqualTo("a\u001b[A");
		assertThat(Reads.waiting(loaded)).isFalse();
	}

	@Test
	void aDeviceTakesNoDataWhileNotAcceptingAndDropsWhatItHadWhenItStops() {
		Terminal terminal = new Terminal(Resolution.DEFAULT);
		terminal.press("before"); // no running board: dropped
		assertThat(Reads.waiting(terminal)).isFalse();
		terminal.accepting(true);
		terminal.press("a");
		terminal.accepting(false); // its board halted, was turned off, or let it go
		assertThat(Reads.waiting(terminal)).isFalse();
		RedstoneCard card = new RedstoneCard();
		card.sense(0, 3);
		assertThat(Reads.waiting(card)).as("an event while not accepting: dropped").isFalse();
		card.accepting(true);
		card.sense(0, 5);
		assertThat(Reads.waiting(card)).isTrue();
		card.accepting(false);
		assertThat(Reads.waiting(card)).isFalse();
	}

	/** ...and its bell says so, a PC's beep; but not for keys at a computer that's off. */
	@Test
	void aTerminalsKeyQueueHasItsOwnLimitAndRingsForWhatHasNoRoom() {
		Terminal terminal = new Terminal(Resolution.DEFAULT);
		int[] rang = {0};
		terminal.onBell(() -> rang[0]++);
		terminal.press("typed while it's off");
		terminal.accepting(true); // on a running board\'s bus
		String key = "\u001b[A"; // (a key is one byte, or a few: an arrow's three)
		int room = Terminal.INPUT_CAPACITY / key.length();
		for (int i = 0; i < room + 10; i++) {
			terminal.press(key);
		}
		assertThat(rang[0]).as("a beep a key dropped").isEqualTo(10);
		assertThat(terminal.queues().getFirst().used()).isEqualTo((long) room * key.length());
		assertThat(Reads.raw(terminal, "data")).as("what waited stays; the newest are dropped").isEqualTo(key.repeat(room));
		assertThat(Reads.any(terminal)).isNull();
	}

	/** A read gives no more than it's asked for, a key longer than that cut, its rest the next read's: as read(2). */
	@Test
	void aTerminalsReadGivesNoMoreThanItAsksFor() {
		Terminal terminal = new Terminal(Resolution.DEFAULT);
		terminal.accepting(true);
		terminal.press("a");
		terminal.press("\u001b[A");
		assertThat(terminal.queues().getFirst().read(2).first()).as("whole keys, as many as fit").isEqualTo("a");
		assertThat(terminal.queues().getFirst().read(2).first()).isEqualTo("\u001b[");
		assertThat(terminal.queues().getFirst().read(2).first()).isEqualTo("A");
		assertThat(terminal.queues().getFirst().read(2).first()).isNull();
	}

	@Test
	void aRedstoneCardKeepsItsEventsItsOutputsAndWhatItSaw() {
		RedstoneCard card = new RedstoneCard();
		card.accepting(true); // on a running board\'s bus
		card.set(args(Map.of("front", Map.of("powered", 7L))));
		card.sense(5, 9);
		RedstoneCard loaded = new RedstoneCard();
		loaded.restore(card.saved());
		loaded.accepting(true);
		assertThat(Reads.event(loaded)).as("the world's change, kept").isEqualTo(Map.of("event", "change", "face", "down", "level", 9L, "powered", 0L));
		assertThat(loaded.refusal("set")).as("its set, saved before its tick: still waiting").isEqualTo("busy");
		loaded.tick();
		assertThat(loaded.output(0)).as("and applied after the load").isEqualTo(7);
		assertThat(((Map<?, ?>) Reads.action(loaded)).get("event")).as("and it still ends").isEqualTo("set");
		loaded.sense(5, 9);
		assertThat(Reads.any(loaded)).as("the same signal after a load is no change").isNull();
	}

	/**
	 * A load's real order: its card ticks before its program goes on (a case's tick comes first), so a
	 * set waiting waits for its program to take data, or its end would be dropped.
	 */
	@Test
	void aRedstoneSetRestoredWaitsForItsProgramToEndWhereItHears() {
		RedstoneCard card = new RedstoneCard();
		card.accepting(true);
		card.set(args(Map.of("front", Map.of("powered", 7L))));
		RedstoneCard loaded = new RedstoneCard();
		loaded.restore(card.saved());
		loaded.tick(); // (ticked before its program resumes: it takes no data yet)
		assertThat(loaded.output(0)).as("not yet: no program to hear its end").isZero();
		loaded.accepting(true); // (its program goes on)
		loaded.tick();
		assertThat(loaded.output(0)).isEqualTo(7);
		assertThat(((Map<?, ?>) Reads.action(loaded)).get("event")).as("its end, heard").isEqualTo("set");
	}

	/**
	 * What a load brought is its saved program's (kept: joining that computer's bus doesn't clear it),
	 * a set waiting too; another program's start clears it.
	 */
	@Test
	void whatALoadBroughtIsItsProgramsTillAnotherStarts() {
		RedstoneCard card = new RedstoneCard();
		card.accepting(true);
		card.sense(5, 9);
		card.set(args(Map.of("front", Map.of("powered", 7L))));
		RedstoneCard loaded = new RedstoneCard();
		loaded.restore(card.saved());
		assertThat(loaded.kept()).isTrue();
		loaded.accepting(true);
		assertThat(Reads.event(loaded)).as("its event, kept").isEqualTo(Map.of("event", "change", "face", "down", "level", 9L, "powered", 0L));
		loaded.tick();
		assertThat(loaded.output(0)).as("its set, kept and applied").isEqualTo(7);
		RedstoneCard another = new RedstoneCard();
		another.restore(card.saved());
		another.accepting(false); // (its computer came back aborted, and was switched on)
		another.accepting(true);
		assertThat(Reads.any(another)).as("nothing of the old program's").isNull();
		another.tick();
		assertThat(another.output(0)).as("nor its set").isZero();
	}

	/** What changed while its computer wasn't loaded is told as it's back, once: the state, not each step. */
	@Test
	void aChangeWhileItsComputerIsUnloadedIsToldAsItsBack() {
		RedstoneCard card = new RedstoneCard();
		card.accepting(true);
		card.suspend();
		card.sense(5, 9);
		card.sense(5, 3);
		assertThat(Reads.waiting(card)).isFalse();
		card.accepting(true);
		assertThat(Reads.event(card)).isEqualTo(Map.of("event", "change", "face", "down", "level", 3L, "powered", 0L));
		assertThat(Reads.any(card)).isNull();
		card.suspend();
		card.sense(5, 12);
		card.accepting(false); // (it came back aborted: another program starts from what's there)
		card.accepting(true);
		assertThat(Reads.any(card)).isNull();

		WeatherCard weather = new WeatherCard();
		weather.accepting(true);
		weather.sense("clear");
		weather.suspend();
		weather.sense("rain");
		assertThat(Reads.waiting(weather)).isFalse();
		assertThat(weather.getWeather(args()).first()).isEqualTo("rain");
		weather.accepting(true);
		weather.sense("rain");
		assertThat(Reads.event(weather)).isEqualTo(Map.of("event", "change", "old", "clear", "new", "rain"));
		weather.suspend();
		weather.sense("clear");
		weather.accepting(false);
		weather.accepting(true);
		weather.sense("clear");
		assertThat(Reads.any(weather)).as("another program starts from what it is now").isNull();
	}

	/** A piston's move that ends while its computer isn't loaded ends in its result all the same: the program asked for it. */
	@Test
	void aPistonsMoveEndedWhileItsComputerIsUnloadedIsHeardAsItsBack() {
		RoboticPiston piston = new RoboticPiston();
		int[] marked = {0};
		piston.onChange(() -> marked[0]++);
		piston.moveWith((side, motion) -> RoboticPiston.Moved.DONE);
		piston.accepting(true);
		Object number = piston.extend(args("front")).first();
		assertThat(marked[0]).as("its block saves the move under way").isPositive();
		piston.suspend();
		for (int tick = 0; tick < RoboticPiston.MOVE_TICKS; tick++) {
			piston.tick();
		}
		int before = marked[0];
		assertThat(piston.kept()).isTrue();
		piston.accepting(true);
		assertThat((Map<?, ?>) Reads.raw(piston, "actions")).as("its result").extracting("event", "action").containsExactly("extend", number);
		assertThat(marked[0]).as("its block saves that it's read").isGreaterThan(before);
	}

	/** Keys typed at a screen before its computer unloaded are there as it's back, however the screen comes back on its bus. */
	@Test
	void keysWaitingAsItsComputerUnloadsAreKept() {
		Terminal terminal = new Terminal(Resolution.DEFAULT);
		terminal.accepting(true);
		terminal.press("a");
		terminal.suspend();
		terminal.press("typed with nobody there");
		assertThat(terminal.kept()).isTrue();
		Terminal loaded = new Terminal(Resolution.DEFAULT);
		loaded.restore(terminal.saved());
		assertThat(loaded.kept()).isTrue();
		terminal.accepting(true);
		assertThat(terminal.kept()).isFalse();
		assertThat(Reads.raw(terminal, "data")).isEqualTo("a");
	}

	/** A craft under way at a save goes on after the load (the user's): how many are left, done and of what, kept. */
	@Test
	void aCraftUnderWayAtASaveGoesOnAfterTheLoad() {
		CraftingCard loaded = new CraftingCard();
		loaded.restore(Map.of("kept", true, "toCraft", 3L, "crafts", 2L, "crafted", 8L, "name", "minecraft:stick", "args", List.of(5L)));
		loaded.accepting(true);
		assertThat(loaded.busy()).as("still crafting").isTrue();
		assertThat(Reads.any(loaded)).as("no end yet").isNull();
		loaded.stop(args());
		assertThat(Reads.action(loaded)).as("its crafts done kept, its call's").isEqualTo(
			Map.of("event", "craft", "ok", false, "why", "stopped", "call", Map.of("args", List.of(5L), "progress", 2L)));
	}

	/** A field holding at a save holds on after the load (the user's): its hold is the world's record, and its card goes on with it, a move under way too. */
	@Test
	void aFieldHoldingAtASaveHoldsOnAfterTheLoad() {
		FieldCard loaded = new FieldCard();
		java.util.UUID hold = java.util.UUID.randomUUID();
		loaded.restore(Map.of("kept", true, "state", FieldCard.MOVING, "hold", hold.toString(), "args", List.of(0L, 0L, 3L)));
		loaded.accepting(true);
		assertThat(loaded.state()).as("still moving").isEqualTo(FieldCard.MOVING);
		assertThat(loaded.hold()).isEqualTo(hold);
		assertThat(Reads.any(loaded)).as("no end: it goes on").isNull();
	}

	/** A piston's move under way at a save ends after the load, its program hearing (a save isn't a power cut). */
	@Test
	void aPistonsMoveUnderWayAtASaveEndsAfterTheLoad() {
		RoboticPiston piston = new RoboticPiston();
		piston.moveWith((side, motion) -> RoboticPiston.Moved.DONE);
		piston.accepting(true);
		assertThat(piston.extend(args("front")).first()).isInstanceOf(Long.class);
		RoboticPiston loaded = new RoboticPiston();
		loaded.restore(piston.saved());
		loaded.accepting(true);
		assertThat(loaded.refusal("push")).as("its move still under way").isEqualTo(Buffered.BUSY);
		for (int tick = 0; tick < RoboticPiston.MOVE_TICKS; tick++) {
			loaded.tick();
		}
		assertThat(Reads.action(loaded)).isEqualTo(Map.of("event", "extend", "ok", true));
	}

	@Test
	void aMotionSensorKeepsItsEvents() {
		MotionSensorCard card = new MotionSensorCard();
		card.accepting(true); // on a running board\'s bus
		card.sense(Map.of("event", "motion", "name", "minecraft:pig", "at", Map.of("forward", 1.0, "right", -2.0, "up", 0.0)));
		MotionSensorCard loaded = new MotionSensorCard();
		loaded.restore(card.saved());
		assertThat(Reads.waiting(loaded)).isTrue();
		assertThat(Reads.event(loaded)).isEqualTo(Map.of("event", "motion", "name", "minecraft:pig", "at", Map.of("forward", 1.0, "right", -2.0, "up", 0.0)));
	}

	@Test
	void aWeatherCardKeepsWhatItSawSoALoadIsntAChange() {
		WeatherCard card = new WeatherCard();
		card.accepting(true); // on a running board\'s bus
		card.sense("rain");
		WeatherCard loaded = new WeatherCard();
		loaded.restore(card.saved());
		loaded.sense("rain");
		assertThat(Reads.waiting(loaded)).isFalse();
		assertThat(loaded.getWeather(args()).first()).isEqualTo("rain");
	}

	/** A GPS card's first look is no news, nor a load; a move is, the last alone waiting; and the next program starts from where it is then. */
	@Test
	void aGpsCardSaysItMovedOnceItsProgramKnowsWhereItWas() {
		GpsCard.Place[] at = {new GpsCard.Place(1, 64, -3, 90)};
		GpsCard card = new GpsCard();
		card.placeFrom(() -> at[0]);
		card.accepting(true);
		card.tick();
		assertThat(Reads.waiting(card)).as("its first look").isFalse();

		GpsCard loaded = new GpsCard();
		loaded.placeFrom(() -> at[0]);
		loaded.restore(card.saved());
		loaded.accepting(true);
		loaded.tick();
		assertThat(Reads.waiting(loaded)).as("a load where it was").isFalse();

		at[0] = new GpsCard.Place(1, 64, -2, 90);
		loaded.tick();
		at[0] = new GpsCard.Place(1, 64, -2, 112.5);
		loaded.tick();
		loaded.tick(); // (still: nothing new)
		GpsCard again = new GpsCard();
		again.restore(loaded.saved());
		assertThat(Reads.event(again)).isEqualTo(Map.of("event", "change", "x", 1L, "y", 64L, "z", -2L, "heading", 112.5, "lost", 1L));
		assertThat(Reads.any(again)).isNull();

		loaded.accepting(false);
		loaded.accepting(true);
		at[0] = new GpsCard.Place(9, 64, -2, 0);
		loaded.tick();
		assertThat(Reads.any(loaded)).as("another program starts from where it is").isNull();
	}
}
