package com.payonel.modularcomputers.machine;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.device.DeviceQueues;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Board;
import com.payonel.modularcomputers.runtime.Result;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The computer's power as it changes (the user's, 2027-01-02): {@code board.read("power", "events")}, as a
 * laptop's firmware tells its OS of its batteries. A battery is no device: its charge is the power of the
 * computer it runs, so the events are the board's, and so is how often they come. A battery's charge is counted
 * in marks from empty, the sensitivity apart (1: 0%, 1%, 2%...); each mark it reaches, falling or rising, is an
 * event, and empty is always a mark.
 */
public final class BoardPower {
	/** How far apart the marks are, in percent, unless a program says otherwise (the user's: the whole numbers). */
	public static final double SENSITIVITY = 1;
	/** Its event: a battery's charge reached a mark, {event = "battery", bay, percent, stored, capacity}. */
	private static final String BATTERY = "battery";
	private static final double FULL = 100;
	private static final String SAVED_SENSITIVITY = "sensitivity";
	private static final String SAVED_SEEN = "seen";
	private static final String SAVED_SAID = "said";

	/** The batteries in the bays now. */
	private final Supplier<List<Board.BatteryInfo>> batteries;
	private double sensitivity = SENSITIVITY;
	private boolean accepting;
	private Runnable changed = () -> {
	};
	private final DeviceQueues queues = new DeviceQueues(null, new InterruptLine(), () -> this.changed.run(), () -> this.accepting)
		.withEvents("each battery's charge, as it reaches a mark of the sensitivity: {seq, event = \"battery\", bay, percent = the mark, stored, capacity}");
	/** Each battery's charge as it was last looked at, in percent, by bay. */
	private final Map<Integer, Double> seen = new LinkedHashMap<>();
	/** The mark last told of, by bay: going back over it says nothing, so a charge hovering at a mark is one event. */
	private final Map<Integer, Double> said = new LinkedHashMap<>();

	BoardPower(Supplier<List<Board.BatteryInfo>> batteries) {
		this.batteries = batteries;
	}

	public List<DeviceQueue> queues() {
		return queues.list();
	}

	/** Who to tell when what it saves changes. */
	public void onChange(Runnable changed) {
		this.changed = changed;
	}

	/** A percentage as a program sees it: a whole number where it's whole. */
	private static Object number(double percent) {
		return percent == Math.rint(percent) && Math.abs(percent) < Long.MAX_VALUE ? (Object) (long) percent : percent;
	}

	/** How far apart the marks are, in percent. */
	Object sensitivity() {
		return number(sensitivity);
	}

	/** The sensitivity as its computer's item keeps it: null for the default, as a new computer's. */
	public Double kept() {
		return sensitivity == SENSITIVITY ? null : sensitivity;
	}

	/** Takes what {@link #kept} gave. */
	public void keep(Double kept) {
		sensitivity = kept != null && kept > 0 ? kept : SENSITIVITY;
	}

	/** Sets how far apart the marks are, kept through power-offs and on the computer's item: any number over 0. */
	Result setSensitivity(Arguments args) {
		double percent = args.checkNumber(0);
		if (!(percent > 0) || Double.isInfinite(percent)) {
			throw new Arguments.ArgumentError(1, args.get(0), "positive_number");
		}
		sensitivity = percent;
		said.clear(); // (the marks are others)
		changed.run();
		return Result.ok(true);
	}

	private static double percent(Board.Store charge) {
		return charge.capacity() <= 0 ? 0 : charge.stored() * FULL / charge.capacity();
	}

	/** The batteries' charge may have changed (drained, charged, swapped): each mark reached since the last look is news, a battery's latest if it went over several. */
	public void look() {
		if (!accepting) {
			return;
		}
		List<Board.BatteryInfo> now = batteries.get();
		seen.keySet().removeIf(bay -> now.stream().noneMatch(battery -> battery.bay() == bay)); // (taken out)
		said.keySet().retainAll(seen.keySet());
		for (Board.BatteryInfo battery : now) {
			if (battery.charge().infinite()) {
				seen.remove(battery.bay()); // (always full: it has no news)
				said.remove(battery.bay());
			} else {
				look(battery);
			}
		}
	}

	private void look(Board.BatteryInfo battery) {
		double now = percent(battery.charge());
		Double before = seen.put(battery.bay(), now);
		if (before != null && now == before) {
			return;
		}
		boolean falling = before != null && now < before;
		double mark = mark(now, falling); // (one put in an empty bay: the mark it's at)
		if (before != null && (falling ? mark >= before : mark <= before) || Double.valueOf(mark).equals(said.get(battery.bay()))) {
			return; // (none between, or the one told of last)
		}
		said.put(battery.bay(), mark);
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("event", BATTERY);
		event.put("bay", (long) battery.bay());
		event.put("percent", number(mark));
		event.put("stored", battery.charge().stored());
		event.put("capacity", battery.charge().capacity());
		queues.add(event);
	}

	/** The mark {@code now} came to: the nearest at or over it falling, at or under it rising. In decimal, so the third of 0.3's is 0.9. */
	private double mark(double now, boolean falling) {
		BigDecimal apart = BigDecimal.valueOf(sensitivity);
		return BigDecimal.valueOf(now).divide(apart, 0, falling ? RoundingMode.CEILING : RoundingMode.FLOOR).multiply(apart).doubleValue();
	}

	/** A program starts afresh on its board: it finds the power as it is, nothing to tell. */
	void start() {
		queues.clear();
		said.clear();
		seen.clear();
		for (Board.BatteryInfo battery : batteries.get()) {
			if (!battery.charge().infinite()) {
				seen.put(battery.bay(), percent(battery.charge()));
			}
		}
		accepting = true;
	}

	/** The saved program goes on, from what it was told. */
	void resume() {
		accepting = true;
	}

	/** No program runs on its board. */
	void stop() {
		accepting = false;
	}

	/** Its sensitivity, its news waiting, and the charge its program was told of (so a load isn't a change). */
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		saved.put(SAVED_SENSITIVITY, sensitivity);
		saved.put(SAVED_SEEN, byBay(seen));
		saved.put(SAVED_SAID, byBay(said));
		return saved;
	}

	private static Map<String, Object> byBay(Map<Integer, Double> percents) {
		Map<String, Object> saved = new LinkedHashMap<>();
		percents.forEach((bay, percent) -> saved.put(String.valueOf(bay), percent));
		return saved;
	}

	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
		keep(saved.get(SAVED_SENSITIVITY) instanceof Number was ? was.doubleValue() : null);
		byBay(saved.get(SAVED_SEEN), seen);
		byBay(saved.get(SAVED_SAID), said);
	}

	private static void byBay(Object saved, Map<Integer, Double> percents) {
		percents.clear();
		if (saved instanceof Map<?, ?> bays) {
			bays.forEach((bay, percent) -> {
				if (percent instanceof Number was) {
					percents.put(Integer.valueOf(String.valueOf(bay)), was.doubleValue());
				}
			});
		}
	}
}
