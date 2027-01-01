package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.Map;

/**
 * An audio sensor card (user design, 2026-10-24): an event (its interrupt) for each sound the world
 * plays that a player standing at the block it's in would hear (the game's own range for that
 * sound): the sound the game plays, by its id ({@code sound}: {@code "minecraft:entity.pig.ambient"};
 * the user's pick, over its subtitle or a stand-in for the sound), and where it came from, in its
 * computer's frame ({@code forward, right, up}, as the motion sensor's). Nothing else of what made
 * it (no category, no mob). Its events wait in a buffer of its own, as the motion sensor's do,
 * until a program reads them, one each.
 */
public final class AudioSensorCard extends Card {
	private final InterruptLine line = new InterruptLine();
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.HEARING, line, this::changed, this::isAccepting)
		.withEvents("each sound it heard: {seq, event = \"sound\", name, at} (name its id: \"minecraft:entity.pig.ambient\"; at where, {forward, right, up}, in its computer's frame: forward out of its front, right, up; a robot's own)");
	private final BusPower power = new BusPower(() -> com.payonel.modularcomputers.config.ModConfig.draws().audioSensor());

	public AudioSensorCard() {
		super(CardKind.AUDIO_SENSOR);
	}

	/** A sound it heard, in the world: {event = "sound", name, at}. */
	public void hear(Map<String, Object> event) {
		queues.add(event);
	}

	@Override
	public BusPower power() {
		return power;
	}

	/** Its events waiting. */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new java.util.LinkedHashMap<>();
		queues.save(saved);
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
	}

	/** It stopped taking data: its events go. */
	@Override
	protected void dropData() {
		queues.clear();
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
