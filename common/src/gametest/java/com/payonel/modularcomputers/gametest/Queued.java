package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.runtime.Board;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * The game tests' reads of a device's queues: the next item of any of them, in the order they came
 * ({@code seq}), without its numbers, so a test says only what its item says.
 */
final class Queued {
	private Queued() {
	}

	/** What was read of a device's queues and not given yet, in order. */
	private static final Map<Device, Deque<Object>> READ = Collections.synchronizedMap(new WeakHashMap<>());

	/** A device's next item, or null: nothing waits. */
	static Object next(Device device) {
		Deque<Object> read = READ.computeIfAbsent(device, unused -> new ArrayDeque<>());
		if (read.isEmpty()) {
			List<Object> all = new ArrayList<>();
			for (DeviceQueue queue : device.queues()) {
				Object item;
				while ((item = queue.read(Long.MAX_VALUE).first()) != null) {
					all.add(item);
				}
			}
			read.addAll(ordered(all));
		}
		return read.poll();
	}

	/** Whether a method's answer is an action's start: its number, which its result says. */
	static boolean started(com.payonel.modularcomputers.runtime.Result answer) {
		return !answer.failed() && answer.first() instanceof Long action && action > 0;
	}

	/** The next item of one queue of a device, as it is. */
	static Object raw(Device device, String queue) {
		return device.queues().stream().filter(one -> one.name().equals(queue)).findFirst().orElseThrow().read(Long.MAX_VALUE).first();
	}

	/** Every item of these queues of a device, as a program reads them, in order. */
	static List<Object> all(Board board, Object id, String... queues) {
		List<Object> all = new ArrayList<>();
		for (String queue : queues) {
			Object item;
			while ((item = board.read(id, queue).first()) != null) {
				all.add(item);
			}
		}
		return ordered(all);
	}

	/** Whether a program waiting on it would wake: a queue of its has something. */
	static boolean waiting(Device device) {
		return device.queues().stream().anyMatch(DeviceQueue::ready);
	}

	private static List<Object> ordered(List<Object> items) {
		items.sort(Comparator.comparingLong(item -> item instanceof Map<?, ?> map && map.get("seq") instanceof Long seq ? seq : 0));
		items.replaceAll(Queued::plain);
		return items;
	}

	private static Object plain(Object item) {
		if (!(item instanceof Map<?, ?> map)) {
			return item;
		}
		Map<Object, Object> plain = new LinkedHashMap<>(map);
		plain.remove("seq");
		plain.remove("action");
		return plain;
	}
}
