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
 * A charging pad on the bus (user design, 2026-10-24): it charges a robot standing on it, from the
 * bus's power while a running computer has it on its bus, else from its own buffer (its battery
 * fills it). It reports what comes onto it and leaves (its interrupt): {@code docked} and {@code
 * undocked}, each with its board's id, {@code id}. Its pad ({@link Pad}: its block) says what's on
 * it: {@code docked}, the board id of what's on it, whatever it is (the user's: not always a robot),
 * {@code ""} for nothing, always there.
 */
public final class ChargingPad implements Device {
	/** What it says about itself, now: from its block. */
	public interface Pad {
		/** The board id of the robot on it, or null: none. */
		String robot();

		/** Whether it's charging now (a robot on it, with power to give). */
		boolean charging();

		/** Its buffer's level and capacity, in power units. */
		int buffer();

		int capacity();
	}

	private final InterruptLine line = new InterruptLine();
	private final BusPower power = new BusPower(0);
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.CHARGER, line, this::changed, () -> this.accepting)
		.withEvents("what came onto it and left: {seq, event = \"docked\" or \"undocked\", id = its board's id}");
	private final Pad pad;
	private boolean accepting;
	private Runnable onChange = () -> {
	};

	public ChargingPad(Pad pad) {
		this.pad = pad;
	}

	/** Where its label lives (its block's name). */
	private com.payonel.modularcomputers.bus.Label label = com.payonel.modularcomputers.bus.Label.NONE;

	/** Where its label lives. */
	public void labelIn(com.payonel.modularcomputers.bus.Label label) {
		this.label = label;
	}

	@Override
	public com.payonel.modularcomputers.bus.Label labelHome() {
		return label;
	}

	@Override
	public DeviceType type() {
		return DeviceType.CHARGER;
	}

	@Method(doc = "get(): {charging, docked (the board id of what's on it, \"\" for nothing), buffer, capacity (power units)}")
	public Result get(Arguments args) {
		Map<String, Object> now = new LinkedHashMap<>();
		now.put("charging", pad.charging());
		now.put("docked", pad.robot() != null ? pad.robot() : ""); // (always there: "" for nothing)
		now.put("buffer", (long) pad.buffer());
		now.put("capacity", (long) pad.capacity());
		return Result.ok(now);
	}

	/** A robot came onto it ({@code robot}: its board's id). */
	public void docked(String robot) {
		event("docked", robot);
	}

	/** The robot left it. */
	public void undocked(String robot) {
		event("undocked", robot);
	}

	private void event(String name, String robot) {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("event", name);
		event.put("id", robot); // (the thing the event is about: its board's id)
		queues.add(event);
	}

	/** Pays {@code units} from the bus's power, while a running computer supplies it: whether it did. */
	public boolean payFromBus(int units) {
		if (!power.powered()) {
			return false;
		}
		power.charge(units);
		return true;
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

	@Override
	public void accepting(boolean accepting) {
		this.accepting = accepting;
		if (!accepting) {
			queues.clear();
		}
	}

	/** What it holds stays, its program's ({@link com.payonel.modularcomputers.bus.Device#suspend}). */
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

	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
	}
}
