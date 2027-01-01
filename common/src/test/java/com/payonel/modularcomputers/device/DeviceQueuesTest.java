package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.bus.InterruptLine;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A device's queues (the user's, 2026-12-30: .agents/QUEUES.md): each lossless (refuses while it's
 * full, nothing ever thrown away) or lossy (its oldest goes, lost said), and one counter for all of
 * them.
 */
class DeviceQueuesTest {
	private static final int DEPTH = RingDepths.of(null);
	private boolean accepting = true;
	private int raised;
	private int changed;
	private final InterruptLine line = new InterruptLine();
	private final DeviceQueues queues = device();

	private DeviceQueues device() {
		line.connect(() -> raised++);
		return new DeviceQueues(null, line, () -> changed++, () -> accepting).withActions("results").withEvents("news");
	}

	private static List<Map<String, Object>> all(DeviceQueues queues, String name) {
		List<Map<String, Object>> taken = new ArrayList<>();
		for (Map<String, Object> item; (item = queues.take(name)) != null; ) {
			taken.add(item);
		}
		return taken;
	}

	private static List<Object> field(List<Map<String, Object>> items, String name) {
		return items.stream().map(item -> item.get(name)).toList();
	}

	@Test
	void eachSaysWhatItIsAndHowFull() {
		queues.ended("work", null);
		DeviceQueue actions = queues.queue("actions");
		DeviceQueue events = queues.queue("events");
		assertThat(List.of(actions.lossless(), actions.used(), actions.capacity(), actions.ready())).containsExactly(true, 1L, (long) DEPTH, true);
		assertThat(List.of(events.lossless(), events.used(), events.capacity(), events.ready())).containsExactly(false, 0L, (long) DEPTH, false);
		assertThat(queues.list()).extracting(DeviceQueue::name).containsExactly("actions", "events");
		queues.take("actions");
		assertThat(actions.ready()).as("read: not ready").isFalse();
	}

	@Test
	void aResultIsNeverDroppedHoweverManyEventsCome() {
		queues.ended("work", null);
		for (int i = 0; i < DEPTH * 3; i++) {
			queues.add(Map.of("event", "news"));
		}
		assertThat(all(queues, "actions")).hasSize(1).first().satisfies(result -> assertThat(result).containsEntry("event", "work"));
	}

	/** A tick is over, its program's turn with it. */
	private void trim() {
		queues.list().forEach(DeviceQueue::trim);
	}

	@Test
	void aLossyQueuePastItsCapacityDropsItsOldestAsTheTickEndsAndTheNextItemSaysHowMany() {
		int over = 5;
		for (int i = 0; i < DEPTH + over; i++) {
			queues.add(Map.of("event", "news", "n", (long) i));
		}
		assertThat(queues.queue("events").used()).as("a tick's are all kept").isEqualTo(DEPTH + over);
		trim();
		List<Map<String, Object>> events = all(queues, "events");
		assertThat(events).hasSize(DEPTH);
		assertThat(events.getFirst().get("n")).as("its oldest went").isEqualTo((long) over);
		assertThat(events.getFirst()).as("said by the one right after the gap").containsEntry("lost", (long) over);
		assertThat(events.subList(1, DEPTH)).as("and once").noneMatch(event -> event.containsKey("lost"));
	}

	/** Each gap is told where it is: what goes after a read is said by the next one read. */
	@Test
	void eachGapIsSaidByTheItemReadAfterIt() {
		for (int i = 0; i < DEPTH + 2; i++) {
			queues.add(Map.of("event", "news", "n", (long) i));
		}
		trim();
		assertThat(queues.take("events")).containsEntry("n", 2L).containsEntry("lost", 2L);
		for (int i = 0; i < 4; i++) { // (one fits in the room the read made: 3 go)
			queues.add(Map.of("event", "news", "n", -1L));
		}
		trim();
		assertThat(queues.take("events")).containsEntry("n", 6L).containsEntry("lost", 3L);
		assertThat(queues.take("events")).doesNotContainKey("lost");
	}

	/** A program saved has no turn to come: what goes on in the world meanwhile keeps its newest alone. */
	@Test
	void whileItsProgramIsSavedItsOldestGoAtOnce() {
		queues.suspend();
		accepting = false;
		for (int i = 0; i < DEPTH + 3; i++) {
			queues.shove(Map.of("forward", 1L));
		}
		assertThat(queues.queue("events").used()).isEqualTo(DEPTH);
		assertThat(queues.take("events")).containsEntry("lost", 3L);
	}

	/** What went before a save, not told yet, is told after the load. */
	@Test
	void aGapNotToldYetIsToldAfterALoad() {
		for (int i = 0; i < DEPTH + 7; i++) {
			queues.add(Map.of("event", "news"));
		}
		trim();
		Map<String, Object> saved = new java.util.LinkedHashMap<>();
		queues.save(saved);
		DeviceQueues loaded = new DeviceQueues(null, new com.payonel.modularcomputers.bus.InterruptLine(), () -> {
		}, () -> true).withActions("results").withEvents("events");
		loaded.restore(saved);
		assertThat(loaded.take("events")).containsEntry("lost", 7L);
	}

	@Test
	void aLosslessQueueRefusesWhileItsFullAndTakesAgainOnceOneIsRead() {
		DeviceQueues.Lossless data = queues.lossless("data", "frames");
		for (int i = 0; i < DEPTH; i++) {
			assertThat(data.offer(Map.of("n", (long) i))).isTrue();
		}
		assertThat(data.full()).isTrue();
		assertThat(data.offer(Map.of("n", -1L))).as("refused, not dropped").isFalse();
		assertThat(data.refusal().table()).isEqualTo(Map.of("why", "limit", "of", "data", "max", (long) DEPTH));
		assertThat(queues.take("data")).containsEntry("n", 0L);
		assertThat(data.offer(Map.of("n", (long) DEPTH))).isTrue();
		assertThat(field(all(queues, "data"), "n")).as("all of them, in order").hasSize(DEPTH).startsWith(1L).endsWith((long) DEPTH);
	}

	/** One counter for everything on a device: whatever queue they're in, items sort into the order they happened. */
	@Test
	void everyItemOfEveryQueueHasTheNextNumberOfOneCounter() {
		queues.add(Map.of("event", "news"));
		long action = queues.begin();
		queues.shove(Map.of("forward", 1L));
		queues.ended("walk", null);
		queues.add(Map.of("event", "news"));
		assertThat(field(all(queues, "events"), "seq")).containsExactly(1L, 3L, 5L);
		assertThat(action).as("its start takes one").isEqualTo(2);
		Map<String, Object> result = queues.take("actions");
		assertThat(result).containsEntry("seq", 4L).containsEntry("action", 2L);
		assertThat(result.keySet()).as("its numbers first").startsWith("seq", "event", "action");
	}

	@Test
	void anEventHasNoActionAndAFailedResultHasOne() {
		queues.fall(Map.of(), "minecraft:stone");
		assertThat(queues.take("events")).doesNotContainKey("action");
		long action = queues.begin();
		queues.blocked("walk", "minecraft:stone", "front", Map.of());
		assertThat(queues.take("actions")).containsEntry("action", action).containsEntry("ok", false);
	}

	/** Given again (held in a field, or after a load), an action is the same one: its call answered its number already. */
	@Test
	void anActionGivenAgainKeepsItsNumberTillItEnds() {
		long action = queues.begin();
		queues.heldNotice("field");
		assertThat(queues.begin()).isEqualTo(action);
		queues.ended("walk", null);
		assertThat(queues.take("actions")).containsEntry("action", action);
		assertThat(queues.begin()).as("the next is another").isGreaterThan(action);
	}

	@Test
	void aSaveKeepsEveryQueueItsLossAndTheCounterAndAnActionUnderWaysNumber() {
		queues.ended("work", null);
		for (int i = 0; i < DEPTH + 2; i++) {
			queues.add(Map.of("event", "news"));
		}
		trim();
		long action = queues.begin();
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		DeviceQueues loaded = device();
		loaded.restore(saved);
		loaded.ended("walk", null);
		assertThat(field(all(loaded, "actions"), "event")).containsExactly("work", "walk");
		assertThat(all(loaded, "events")).isEqualTo(all(queues, "events"));
		loaded.ended("next", null);
		assertThat((long) loaded.take("actions").get("seq")).as("the counter goes on").isGreaterThan(action);
	}

	@Test
	void theActionUnderWayAtASaveIsWhatItsResultSaysAfterTheLoad() {
		queues.add(Map.of("event", "news"));
		long action = queues.begin();
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		DeviceQueues loaded = device();
		loaded.restore(saved);
		assertThat(loaded.begin()).as("given again: the same").isEqualTo(action);
		loaded.ended("walk", null);
		assertThat(loaded.take("actions")).containsEntry("action", action).containsEntry("seq", action + 1);
	}

	/** Its program's gone, or another starts: whatever it held, a load's too, isn't the next one's. */
	@Test
	void aClearEmptiesItAndPutsItsCounterBackToZeroAfterALoadToo() {
		queues.add(Map.of("event", "news"));
		queues.begin();
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		queues.clear();
		assertThat(queues.take("events")).isNull();
		assertThat(queues.begin()).as("from the start again").isEqualTo(1);
		accepting = false;
		DeviceQueues loaded = device();
		loaded.restore(saved);
		assertThat(loaded.kept()).as("a saved program's").isTrue();
		assertThat(loaded.queue("events").used()).isEqualTo(1);
		loaded.clear();
		assertThat(loaded.kept()).isFalse();
		assertThat(loaded.queue("events").used()).isZero();
		assertThat(loaded.begin()).isEqualTo(1);
	}

	/**
	 * Its computer's chunk unloaded, its program saved: what it holds stays, what the program asked
	 * for still ends in a result, with a notice, but the world isn't told to a program that doesn't
	 * run. Saved so, it's still the program's.
	 */
	@Test
	void whileItsComputerIsUnloadedItKeepsWhatItHoldsAndTakesResultsButNoNews() {
		queues.add(Map.of("event", "news"));
		long action = queues.begin();
		accepting = false;
		queues.suspend();
		queues.ended("work", null);
		queues.heldNotice("");
		queues.add(Map.of("event", "world"));
		assertThat(queues.kept()).isTrue();
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		DeviceQueues loaded = device();
		loaded.restore(saved);
		assertThat(loaded.kept()).isTrue();
		for (DeviceQueues one : List.of(queues, loaded)) {
			assertThat(one.take("actions")).containsEntry("event", "work").containsEntry("action", action);
			assertThat(field(all(one, "events"), "event")).containsExactly("news", "notice");
		}
		accepting = true;
		assertThat(queues.kept()).as("its program goes on").isFalse();
	}

	/** One whose computer was off as it was saved holds nothing of a program's. */
	@Test
	void savedWithNoProgramItsNobodys() {
		accepting = false;
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		DeviceQueues loaded = device();
		loaded.restore(saved);
		assertThat(loaded.kept()).isFalse();
		loaded.ended("work", null);
		assertThat(loaded.take("actions")).isNull();
	}

	/** A result holds its call's arguments in the server's memory till it's read, so only as much of them as any action takes. */
	@Test
	void aCallsArgumentsAreKeptOnlySoFar() {
		assertThat(DeviceQueues.given(java.util.Arrays.asList(3L, null, "north", Map.of("a", List.of(1.5, true)), null)))
			.as("an action's own, whole").isEqualTo(java.util.Arrays.asList(3L, null, "north", Map.of("a", List.of(1.5, true))));
		String huge = "x".repeat(1 << 20);
		List<Object> kept = DeviceQueues.given(List.of("walk", huge, List.of(huge, Map.of("deep", huge)), huge));
		assertThat(kept).first().isEqualTo("walk");
		assertThat(kept.toString().length()).isLessThan(2 * DeviceQueues.KEPT_BYTES);
		List<Object> many = java.util.Collections.nCopies(100_000, 1L);
		assertThat(DeviceQueues.given(many).size()).isLessThan(DeviceQueues.KEPT_BYTES);
		assertThat(DeviceQueues.given(List.of(many)).toString().length()).isLessThan(DeviceQueues.KEPT_BYTES);
	}

	@Test
	void itTakesNothingWhileItsCardDoesntAndTellsWhoItShould() {
		int before = raised;
		accepting = false;
		queues.add(Map.of("event", "news"));
		queues.ended("work", null);
		assertThat(queues.lossless("data", "frames").offer(Map.of())).as("its sender hears").isFalse();
		assertThat(queues.list()).allMatch(queue -> queue.used() == 0);
		assertThat(raised).isEqualTo(before);
		accepting = true;
		int saves = changed;
		queues.add(Map.of("event", "news"));
		assertThat(raised).as("its line raised").isEqualTo(before + 1);
		assertThat(changed).as("its card saved").isEqualTo(saves + 1);
		queues.take("events");
		assertThat(changed).as("and as it's read").isEqualTo(saves + 2);
	}

	/** A result can't be refused: a device's queue full of them takes the one under way's all the same (its start was let in with room). */
	@Test
	void theActionUnderWaysResultAlwaysHasItsPlace() {
		for (int i = 0; i < DEPTH - 1; i++) {
			queues.ended("work", null);
		}
		assertThat(queues.queue("actions").full()).as("room for one: it may start").isFalse();
		queues.begin();
		queues.ended("last", null);
		assertThat(queues.queue("actions").full()).isTrue();
		assertThat(field(all(queues, "actions"), "event")).endsWith("last");
	}

	@Test
	void noWhyIsBuiltButByItsOwnMethod() {
		assertThatThrownBy(() -> queues.add(Map.of("event", "swing", "why", "unbreakable"))).isInstanceOf(IllegalArgumentException.class);
	}

	/** A log's entries on their way to it (made on a request's thread) are saved after those in it. */
	@Test
	void entriesOnTheirWayToALogAreSavedAfterThoseInIt() {
		queues.record(Map.of("event", "one"));
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved, List.of(Map.of("event", "two")));
		DeviceQueues loaded = device();
		loaded.restore(saved);
		List<Map<String, Object>> events = all(loaded, "events");
		assertThat(field(events, "event")).containsExactly("one", "two");
		assertThat(field(events, "seq")).containsExactly(1L, 2L);
		assertThat(all(queues, "events")).as("the running one's aren't its yet").hasSize(1);
	}
}
