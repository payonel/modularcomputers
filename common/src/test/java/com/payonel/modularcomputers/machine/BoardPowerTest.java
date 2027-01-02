package com.payonel.modularcomputers.machine;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Board;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** A computer's power says each battery's charge as it reaches each whole percent, or each mark of the sensitivity a program sets, counted from 0 (the user's, 2027-01-02). */
class BoardPowerTest {
	private static final long CAPACITY = 1000;
	/** What each bay's battery holds: ten units a percent. */
	private final TreeMap<Integer, Long> bays = new TreeMap<>(Map.of(0, 500L));
	private boolean infinite;
	private final BoardPower power = new BoardPower(this::batteries);

	BoardPowerTest() {
		power.start();
	}

	private List<Board.BatteryInfo> batteries() {
		return bays.entrySet().stream().map(bay -> new Board.BatteryInfo(bay.getKey(), 1,
			infinite ? new Board.Store(0, 0, true) : new Board.Store(bay.getValue(), CAPACITY, false))).toList();
	}

	private static Map<?, ?> next(BoardPower power) {
		DeviceQueue events = power.queues().getFirst();
		return (Map<?, ?>) events.read(1).first();
	}

	/** The marks the first bay's reaches as it comes to hold each of {@code stored} in turn. */
	private List<Object> marks(long... stored) {
		List<Object> marks = new ArrayList<>();
		for (long units : stored) {
			bays.put(0, units);
			power.look();
			Map<?, ?> event;
			while ((event = next(power)) != null) {
				assertThat(event.get("event")).isEqualTo("battery");
				assertThat(event.get("bay")).isEqualTo(0L);
				assertThat(event.get("stored")).isEqualTo(units);
				assertThat(event.get("capacity")).isEqualTo(CAPACITY);
				marks.add(event.get("percent"));
			}
		}
		return marks;
	}

	private static Arguments args(Object... values) {
		return new Arguments(Arrays.asList(values));
	}

	@Test
	void itSaysEachWholePercentItReachesFallingOrRising() {
		assertThat(marks(495, 491, 490, 489, 480, 485, 490, 500)).containsExactly(49L, 48L, 49L, 50L);
	}

	@Test
	void hoveringAtAMarkIsOneEvent() {
		assertThat(marks(489, 491, 489, 490, 489)).as("down over 49, and to and fro over it").containsExactly(49L);
	}

	@Test
	void severalMarksAtOnceIsTheLast() {
		assertThat(marks(455, 812)).containsExactly(46L, 81L);
	}

	@Test
	void emptyIsAlwaysOne() {
		power.setSensitivity(args(30.0));
		assertThat(marks(299, 1, 0)).containsExactly(30L, 0L);
		power.setSensitivity(args(1000L)); // (wider than it's full)
		assertThat(marks(900, 1, 0)).containsExactly(0L);
	}

	@Test
	void aFractionsMarksAreCountedFromZero() {
		assertThat(power.sensitivity()).isEqualTo(1L);
		assertThat(marks(0)).containsExactly(0L);
		power.setSensitivity(args(0.3));
		assertThat(power.sensitivity()).isEqualTo(0.3);
		assertThat(marks(1, 3, 5, 6, 9, 12)).containsExactly(0.3, 0.6, 0.9, 1.2);
	}

	@Test
	void onlyAPositiveNumberIsASensitivity() {
		for (Object wrong : new Object[] {0L, -1.0, Double.NaN, Double.POSITIVE_INFINITY, "5", null}) {
			org.assertj.core.api.Assertions.assertThatThrownBy(() -> power.setSensitivity(args(wrong))).isInstanceOf(Arguments.ArgumentError.class);
		}
		assertThat(power.sensitivity()).isEqualTo(1L);
		power.setSensitivity(args(Double.MIN_VALUE)); // (any other goes: an event a look)
		assertThat(marks(499, 498)).containsExactly(49.9, 49.8);
	}

	@Test
	void eachBaySaysItsOwn() {
		bays.put(2, 800L);
		power.start();
		bays.put(0, 490L);
		bays.put(2, 790L);
		power.look();
		assertThat(next(power).get("bay")).isEqualTo(0L);
		assertThat(next(power)).isEqualTo(Map.of("seq", 2L, "event", "battery", "bay", 2L, "percent", 79L, "stored", 790L, "capacity", CAPACITY));
		assertThat(next(power)).isNull();
	}

	/** What the computer runs on changed: one put in says the mark it's at, and one swapped as any change of its bay's charge. */
	@Test
	void aBatteryPutInOrSwappedSaysItsCharge() {
		bays.put(1, 123L);
		power.look();
		assertThat(next(power).get("percent")).isEqualTo(12L);
		bays.remove(1);
		power.look();
		assertThat(next(power)).as("taken out: nothing to say of it").isNull();
		bays.put(1, 123L);
		power.look();
		assertThat(next(power).get("percent")).as("and in again").isEqualTo(12L);
		bays.put(1, 999L);
		power.look();
		assertThat(next(power).get("percent")).isEqualTo(99L);
	}

	@Test
	void whatChangedWithNoProgramIsNoNews() {
		power.stop();
		assertThat(marks(300)).isEmpty();
		power.start();
		assertThat(marks(300, 299, 290)).containsExactly(29L);
	}

	@Test
	void aLoadIsNoChangeAndKeepsWhatWaitsAndItsSensitivity() {
		power.setSensitivity(args(0.5));
		bays.put(0, 490L);
		power.look();
		BoardPower loaded = new BoardPower(this::batteries);
		loaded.restore(power.saved());
		loaded.look();
		loaded.resume();
		loaded.look();
		bays.put(0, 491L);
		loaded.look();
		bays.put(0, 490L);
		loaded.look();
		assertThat(next(loaded).get("percent")).isEqualTo(49L);
		assertThat(next(loaded)).as("its program was told of 49").isNull();
		assertThat(loaded.sensitivity()).isEqualTo(0.5);
	}

	@Test
	void oneThatNeverRunsOutSaysNothing() {
		infinite = true;
		power.look();
		assertThat(next(power)).isNull();
	}
}
