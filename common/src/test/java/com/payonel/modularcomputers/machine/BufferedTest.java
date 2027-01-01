package com.payonel.modularcomputers.machine;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.Bus;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A buffered device on the board (.agents/BUFFERED.md): one command at a time, the rest refused at once. */
class BufferedTest {
	private final Machine machine = new Machine(new Motherboard(Hardware.computer(), new Bus()));
	private final SlowDevice slow = new SlowDevice();
	private static final int DEPTH = com.payonel.modularcomputers.device.RingDepths.of(com.payonel.modularcomputers.bus.DeviceType.FABRICATOR);

	BufferedTest() {
		machine.board().setCpu(new Cpu(CpuTier.TIER_3));
		new TestBus(machine).cable("id:slow", slow);
	}

	/** Runs {@code program} to its park, the device ticking with the machine. */
	private void run(Program program) {
		machine.board().setEeprom(new Eeprom(program));
		machine.pressPower();
		for (int i = 0; i < 200 && !Parked.parked(machine); i++) {
			slow.tick();
			machine.tick();
		}
		assertThat(Parked.parked(machine)).as("parked").isTrue();
	}

	@Test
	void aCommandWhileAnotherRunsIsRefusedBusyAndAFreeMethodAnswers() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			seen.add(board.invoke("id:slow", "work", 3L).values()); // starts: its number at once
			seen.add(board.invoke("id:slow", "work", 1L).error()); // another command: refused, nothing done
			seen.add(board.invoke("id:slow", "peek").error()); // a read is a command too: it waits its turn
			seen.add(board.invoke("id:slow", "get").first()); // free: its live state, at once
			board.waitForInterrupt(10, "id:slow"); // its end
			seen.add(Reads.next(board, "id:slow", "actions"));
			seen.add(board.invoke("id:slow", "peek").first()); // idle: it takes commands again
			Program.park(board);
		});
		assertThat(seen).containsExactly(List.of(1L), "busy", "busy", Map.of("working", true),
			Map.of("event", "work", "ok", true), 1L);
	}

	/**
	 * Its results are never dropped (the user's: a lossless queue): with as many unread as it
	 * holds, its next action is refused, a limit of actions, till its program reads one.
	 */
	@Test
	void withItsResultsUnreadFillingTheirQueueItsNextActionIsRefusedTillOneIsRead() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			slow.resultsUnread(DEPTH);
			seen.add(board.invoke("id:slow", "work", 1L).failure().table());
			board.read("id:slow", "actions");
			seen.add(board.invoke("id:slow", "work", 1L).first());
			Program.park(board);
		});
		assertThat(seen).containsExactly(Map.of("why", "limit", "of", "actions", "max", (long) DEPTH), DEPTH * 2L + 1);
	}

	private long news() {
		return slow.queues().stream().filter(queue -> queue.name().equals("events")).findFirst().orElseThrow().used();
	}

	/** A burst past what a lossy queue holds is its program's to read till its turn is over (the user's): nothing of it's lost. */
	@Test
	void aBurstReadInItsTickIsReadWhole() {
		List<Object> seen = new ArrayList<>();
		machine.setCallsPerTick(DEPTH * 3); // (all in its turn)
		run(board -> {
			slow.newsBurst(DEPTH * 2);
			for (int i = 0; i < DEPTH * 2; i++) {
				seen.add(((Map<?, ?>) board.read("id:slow", "events").first()).get("lost"));
			}
			Program.park(board);
		});
		assertThat(seen).hasSize(DEPTH * 2).containsOnlyNulls();
		slow.newsBurst(DEPTH * 2);
		machine.tick();
		assertThat(news()).as("nobody read these: its newest").isEqualTo(DEPTH);
	}

	/** A computer loaded and not ticked (at the edge of what is) has no turn to come: a device that goes on never grows without end. */
	@Test
	void whatComesToAComputerThatIsntTickedIsTrimmedAsItComes() {
		long[] time = {1};
		machine.board().setChassis(new Chassis() {
			@Override
			public int tier() {
				return BENCH.tier();
			}

			@Override
			public com.payonel.modularcomputers.runtime.Board.PowerInfo power() {
				return BENCH.power();
			}

			@Override
			public List<com.payonel.modularcomputers.runtime.Board.MemoryInfo> memory() {
				return BENCH.memory();
			}

			@Override
			public long time() {
				return time[0];
			}
		});
		run(Program::park);
		time[0]++; // (the next tick, which may not have come to it yet)
		slow.newsBurst(DEPTH * 2);
		assertThat(news()).as("its turn is to come").isEqualTo(DEPTH * 2);
		time[0]++;
		slow.newsBurst(DEPTH);
		assertThat(news()).as("it had none").isEqualTo(DEPTH);
	}

	/** A refusal always names the device whose news ends the wait (the user's: one shape), its own too: false, why, its id. */
	@Test
	void aRefusalAlwaysNamesTheDeviceToWaitOnItsOwnToo() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			board.invoke("id:slow", "work", 3L);
			var refused = board.invoke("id:slow", "work", 1L);
			seen.add(refused.error());
			seen.add(refused.failure().get("id") instanceof String);
			seen.add(!board.waitForInterrupt(10, String.valueOf(refused.failure().get("id"))).isEmpty()); // (its work's end comes on it)
			Program.park(board);
		});
		assertThat(seen).containsExactly("busy", true, true);
	}

	/** Every buffered device's sync, free: whether its queue is empty, false while a command runs; it takes no events. */
	@Test
	void syncSaysWhetherItsQueueIsEmptyAndTakesNoEvents() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			seen.add(board.invoke("id:slow", "sync").first()); // idle: empty
			seen.add(board.invoke("id:slow", "work", 3L).first());
			seen.add(board.invoke("id:slow", "sync").first()); // free while it works: not empty
			board.waitForInterrupt(10, "id:slow"); // its end
			seen.add(board.invoke("id:slow", "sync").first()); // empty again
			seen.add(Reads.next(board, "id:slow", "actions")); // its end still there
			Program.park(board);
		});
		assertThat(seen).containsExactly(true, 1L, false, true, Map.of("event", "work", "ok", true));
	}

	@Test
	void aRefusedCommandDoesNothingAndAStopEndsTheOneRunning() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			seen.add(board.invoke("id:slow", "work", 0L).error()); // the device's own refusal: nothing starts
			seen.add(board.invoke("id:slow", "peek").first()); // (idle still)
			seen.add(board.invoke("id:slow", "work", 50L).first());
			seen.add(board.invoke("id:slow", "stop").failed()); // free: never busy
			seen.add(Reads.next(board, "id:slow", "actions")); // the one running ended, stopped
			seen.add(board.invoke("id:slow", "peek").first()); // and it's idle at once
			Program.park(board);
		});
		assertThat(seen).containsExactly("bad_argument", 0L, 1L, false,
			Map.of("event", "work", "ok", false, "why", "stopped", "call", Map.of("args", java.util.List.of(50L), "progress", 0L)), 0L);
		assertThat(slow.working()).isFalse();
	}
}
