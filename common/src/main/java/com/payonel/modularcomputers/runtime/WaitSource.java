package com.payonel.modularcomputers.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One thing a program waits on ({@link Board#waitForInterrupt}): {@code id}, a device's name, {@link
 * Board#BUS}, a virtual device's or a {@link Handle}, as the program gave it, and which of its queues
 * (none named: any).
 */
public record WaitSource(Object id, List<String> queues) {
	/** An interrupt of a device's own that's about no queue ({@link com.payonel.modularcomputers.bus.Device#interruptPending}), among its queues' names. */
	public static final String ITS_OWN = "";

	/** What ended a wait of an id: its queues with something in them (none: an interrupt of its own), and whether it isn't there. */
	public record Ready(List<String> queues, boolean missing) {
	}

	public WaitSource {
		queues = List.copyOf(queues);
	}

	/** Some of an id's queues. */
	public static WaitSource of(Object id, String... queues) {
		return new WaitSource(id, List.of(queues));
	}

	/** As a program gives one: an id, or one of these. */
	static List<WaitSource> all(Object... sources) {
		List<WaitSource> all = new ArrayList<>();
		for (Object source : sources) {
			all.add(source instanceof WaitSource given ? given : new WaitSource(source, List.of()));
		}
		return all;
	}

	/** A queue it names that its device hasn't got (null: none such, or it isn't there): the program's mistake, as a wait for it would never end. */
	String unknownQueue(Board board) {
		if (queues.isEmpty()) {
			return null;
		}
		Optional<Map<String, Board.QueueInfo>> has = board.queues(id);
		return has.isEmpty() ? null : queues.stream().filter(queue -> !has.get().containsKey(queue)).findFirst().orElse(null);
	}

	/** What of it ends a wait now (null: nothing); {@code already}: its queues with items the program's side holds, whatever its device has. */
	Ready ready(Board board, Collection<String> already) {
		Optional<List<String>> raised = board.ready(id);
		List<String> ready = new ArrayList<>();
		boolean own = false;
		for (String queue : raised.orElse(List.of())) {
			if (queue.equals(ITS_OWN)) {
				own = queues.isEmpty();
			} else if (queues.isEmpty() || queues.contains(queue)) {
				ready.add(queue);
			}
		}
		for (String queue : already) {
			if (!ready.contains(queue) && (queues.isEmpty() || queues.contains(queue))) {
				ready.add(queue);
			}
		}
		return ready.isEmpty() && !own && raised.isPresent() ? null : new Ready(List.copyOf(ready), raised.isEmpty());
	}

	/** What of {@code sources} ends a wait now, by id: the same id given twice is one, its queues together. */
	static Map<Object, Ready> readyOf(Board board, List<WaitSource> sources) {
		Map<Object, Ready> woke = new LinkedHashMap<>();
		for (WaitSource source : sources) {
			Ready ready = source.ready(board, List.of());
			if (ready != null) {
				woke.merge(source.id(), ready, WaitSource::together);
			}
		}
		return woke;
	}

	private static Ready together(Ready one, Ready other) {
		List<String> queues = new ArrayList<>(one.queues());
		other.queues().stream().filter(queue -> !queues.contains(queue)).forEach(queues::add);
		return new Ready(List.copyOf(queues), one.missing() || other.missing());
	}
}
