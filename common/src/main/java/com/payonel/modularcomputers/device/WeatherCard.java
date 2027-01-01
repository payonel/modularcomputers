package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A weather sensor card (user design, 2026-10-13): the weather where it's installed ({@code clear},
 * {@code rain}, {@code snow} or {@code thunder}), and an event (its interrupt) when it changes.
 */
public final class WeatherCard extends Card {
	private final InterruptLine line = new InterruptLine();
	/** It works while a running computer has it on its bus (it draws nothing to speak of). */
	private final com.payonel.modularcomputers.bus.BusPower power = new com.payonel.modularcomputers.bus.BusPower(0);
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.WEATHER, line, this::changed, this::isAccepting)
		.withEvents("each change: {seq, event = \"change\", old, new}");
	private String weather;
	/** The weather its program knows, from which a change is news (null: none seen yet). */
	private String told;
	/** Its event: the weather changed, {event = "change", old, new}. */
	public static final String CHANGE = "change";

	public WeatherCard() {
		super(CardKind.WEATHER_SENSOR);
	}

	/** The weather where it is, seen in the world: a change is an event (not the first look). */
	public void sense(String now) {
		if (!now.equals(weather)) {
			weather = now;
			changed();
		}
		if (queues.kept() || now.equals(told)) {
			return; // (its computer not loaded: it's told as it's back)
		}
		if (told != null) {
			Map<String, Object> event = new LinkedHashMap<>();
			event.put("event", CHANGE); // (its state changed: no method caused it)
			event.put("old", told);
			event.put("new", now);
			queues.add(event);
		}
		told = now;
		changed();
	}

	@Method(doc = "getWeather(): clear, rain, snow or thunder")
	public Result getWeather(Arguments args) {
		return Result.ok(weather == null ? "clear" : weather);
	}

	@Override
	public com.payonel.modularcomputers.bus.BusPower power() {
		return power;
	}

	/** Its events waiting, the weather it saw last and what its program knows (so a load isn't a change). */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		if (weather != null) {
			saved.put("weather", weather);
			saved.put("told", told);
		}
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
		weather = saved.get("weather") instanceof String seen ? seen : null;
		told = saved.get("told") instanceof String known ? known : null;
	}

	/** It stopped taking data: its events go. */
	@Override
	protected void dropData() {
		queues.clear();
		told = weather; // (the next program starts from what it is now)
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

	@Override
	public void powerOff() {
		queues.clear();
	}
}
