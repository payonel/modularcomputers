package com.payonel.modularcomputers.machine;

import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.runtime.Board;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A test's reads of a device's queues, as a program's {@code board.read}: an item without its
 * numbers ({@code seq}, {@code action}), which {@code DeviceQueuesTest} is about, so a test says
 * only what its item says.
 */
public final class Reads {
	private Reads() {
	}

	/** A queue's next item as it is, its numbers too, or null. */
	public static Object raw(Device device, String queue) {
		return device.queues().stream().filter(one -> one.name().equals(queue)).findFirst().orElseThrow().read(Long.MAX_VALUE).first();
	}

	/** The next result of an action, or null. */
	public static Object action(Device device) {
		return plain(raw(device, DeviceQueue.ACTIONS));
	}

	/** The next event, or null. */
	public static Object event(Device device) {
		return plain(raw(device, DeviceQueue.EVENTS));
	}

	/** The next item of any of its queues, or null: nothing waits. */
	public static Object any(Device device) {
		for (DeviceQueue queue : device.queues()) {
			Object item = plain(queue.read(Long.MAX_VALUE).first());
			if (item != null) {
				return item;
			}
		}
		return null;
	}

	/** Whether a program waiting on it would wake: any of its queues has something, or it has an interrupt of its own. */
	public static boolean waiting(Device device) {
		return device.interruptPending() || device.queues().stream().anyMatch(DeviceQueue::ready);
	}

	/** A program's read of a queue: its next item, or null. */
	public static Object next(Board board, Object id, String queue) {
		return plain(board.read(id, queue).first());
	}

	/** What a wait answered, as its program reads it: the queues ready, by id ("missing" among them when it isn't there). */
	public static Map<Object, java.util.List<String>> woke(Map<Object, com.payonel.modularcomputers.runtime.WaitSource.Ready> woke) {
		Map<Object, java.util.List<String>> queues = new LinkedHashMap<>();
		woke.forEach((id, ready) -> {
			java.util.List<String> all = new java.util.ArrayList<>(ready.queues());
			if (ready.missing()) {
				all.add("missing");
			}
			queues.put(id, all);
		});
		return queues;
	}

	/** An item without its numbers. */
	public static Object plain(Object item) {
		if (!(item instanceof Map<?, ?> map)) {
			return item;
		}
		Map<Object, Object> plain = new LinkedHashMap<>(map);
		plain.remove("seq");
		plain.remove("action");
		return plain;
	}
}
