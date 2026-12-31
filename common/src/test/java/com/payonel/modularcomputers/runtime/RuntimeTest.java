package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.machine.Cpu;
import com.payonel.modularcomputers.machine.CpuTier;
import com.payonel.modularcomputers.machine.Eeprom;
import com.payonel.modularcomputers.machine.Hardware;
import com.payonel.modularcomputers.machine.Machine;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.TestBus;
import com.payonel.modularcomputers.machine.Program;
import com.payonel.modularcomputers.machine.Reads;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Mock programs running on a machine through the motherboard API, as Lua code will. */
class RuntimeTest {
	/** A device with a lossy queue of readings and a lossless one of results, and an interrupt of its own. */
	public static final class Sensor implements Device {
		private final com.payonel.modularcomputers.device.DeviceQueues queues = new com.payonel.modularcomputers.device.DeviceQueues(null,
			new com.payonel.modularcomputers.bus.InterruptLine(), () -> {
		}, () -> true).withActions("results").withEvents("readings");
		boolean own;

		void measure(long value) {
			queues.add(Map.of("event", "reading", "value", value));
		}

		void finish() {
			queues.ended("measure", null);
		}

		@Override
		public List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
			return queues.list();
		}

		@Override
		public DeviceType type() {
			return DeviceType.HEARING;
		}

		@Override
		public boolean interruptPending() {
			return own;
		}

		@Method(doc = "zero(): back to zero")
		public Result zero(Arguments args) {
			return Result.ok();
		}

		@Method
		public Result explode(Arguments args) {
			throw new IllegalStateException("boom");
		}
	}

	private final Terminal display = new Terminal(Resolution.DEFAULT);
	private final Sensor sensor = new Sensor();
	private final boolean[] power = {true};
	private final Machine machine = new Machine(new Motherboard(Hardware.computer(), new Bus()), () -> power[0]);

	private final TestBus bus;
	/** The sensor's id, when it's a card in a slot. */
	private static final java.util.UUID CARD = java.util.UUID.fromString("00000000-0000-0000-0000-000000000007");

	RuntimeTest() {
		machine.board().setCpu(new Cpu(CpuTier.TIER_3));
		bus = new TestBus(machine);
		bus.cable("id:screen", display);
		bus.cable("id:sensor-1", sensor);
	}

	@AfterEach
	void powerDown() {
		if (machine.isPowered()) {
			machine.pressPower();
		}
	}

	/** A reading's value (null: none came). */
	private static Object value(Object reading) {
		return reading == null ? null : ((Map<?, ?>) reading).get("value");
	}

	private void run(Program program) {
		machine.board().setEeprom(new Eeprom(program));
		assertThat(machine.pressPower()).isEqualTo(Machine.PowerPress.ON);
	}

	/** {@link #run}, its EEPROM laid out on the bus first, as a case's is: then nothing but the test's own changes come or go. */
	private void runWithItsChipOnTheBus(Program program) {
		bus.eeprom(new Eeprom(program));
		assertThat(machine.pressPower()).isEqualTo(Machine.PowerPress.ON);
	}

	@Test
	void callsAreImmediateButAMachineGetsTwentyATickThenWaitsForTheNext() {
		AtomicInteger calls = new AtomicInteger();
		run(board -> {
			for (int i = 0; i < 50; i++) {
				board.invoke("id:screen", "getSize");
				calls.incrementAndGet();
			}
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(calls.get()).as("power-on runs the first turn").isEqualTo(20);
		machine.tick();
		assertThat(calls.get()).isEqualTo(40);
		machine.tick();
		assertThat(calls.get()).isEqualTo(50);
		assertThat(com.payonel.modularcomputers.machine.Parked.parked(machine)).as("done: parked").isTrue();
		assertThat(machine.isPowered()).as("power stays on").isTrue();
	}

	@Test
	void devicesAreFoundByAddressInBusOrderWithTheirMethods() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			seen.add(board.list());
			seen.add(board.type("id:screen").orElseThrow());
			seen.add(board.type("console").orElseThrow());
			seen.add(board.methods("id:screen"));
			seen.add(board.doc("id:sensor-1", "zero").orElseThrow());
			seen.add(board.invoke("id:screen", "getSize").values());
			seen.add(board.status().capacity());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).containsExactly(
			List.of(new Board.DeviceInfo("id:screen", "id:screen", "terminal"), new Board.DeviceInfo("id:sensor-1", "id:sensor-1", "hearing")),
			"terminal", "console", List.of("getSize", "write"), "zero(): back to zero", List.of(50L, 16L, 50L, 16L), CpuTier.TIER_3.busCapacity());
	}

	@Test
	@SuppressWarnings("unchecked")
	void aCardInACaseSlotAnswersToItsPathAndItsId() {
		bus.uncable("id:sensor-1");
		String card = bus.plug(Motherboard.exp(0), sensor, CARD);
		sensor.measure(7);
		List<Object> seen = new ArrayList<>();
		run(board -> {
			seen.add(board.list());
			seen.add(board.type(card).orElseThrow());
			seen.add(value(board.read(card, "events").first()));
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat((List<Object>) seen.get(0)).as("listed once, by its path, with its id").containsExactlyInAnyOrder(
			new Board.DeviceInfo("id:screen", "id:screen", "terminal"), new Board.DeviceInfo("exp:0", card, "hearing"));
		assertThat(seen.subList(1, 3)).containsExactly("hearing", 7L);
	}

	@Test
	void deviceFailuresAreSoftAndNeverStopTheMachine() {
		List<String> errors = new ArrayList<>();
		run(board -> {
			errors.add(board.invoke("nowhere", "zero").error());
			errors.add(board.invoke("id:sensor-1", "fly").error());
			errors.add(board.invoke("id:screen", "write", true).error());
			Result exploded = board.invoke("id:sensor-1", "explode");
			errors.add(exploded.error());
			errors.add(String.valueOf(exploded.failure().table()));
			errors.add(board.invoke("id:screen", "write", "hi").failed() ? "failed" : "ok");
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(errors).containsExactly("not_found", "not_found", "bad_argument", "fault",
			String.valueOf(Failure.internalError("hearing", new IllegalStateException("boom")).table()), "ok"); // (the host's error logged, never said)
		assertThat(display.buffer().row(0)).startsWith("hi");
		assertThat(machine.isPowered()).isTrue();
	}

	@Test
	void waitingEndsOnAnInterruptAndReadingClearsIt() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			seen.add(Reads.woke(board.waitForInterrupt(60, "id:sensor-1")));
			seen.add(value(board.read("id:sensor-1", "events").first()));
			seen.add(Reads.woke(board.waitForInterrupt(0, "id:sensor-1")));
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		machine.tick();
		machine.tick();
		assertThat(seen).as("still waiting").isEmpty();
		sensor.measure(42);
		machine.tick();
		assertThat(seen).containsExactly(Map.of("id:sensor-1", List.of("events")), 42L, Map.of());
	}

	@Test
	void waitingTimesOut() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			board.list();
			seen.add(board.waitForInterrupt(0.5)); // 10 ticks
			seen.add(board.uptime());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		for (int i = 0; i < 9; i++) {
			machine.tick();
		}
		assertThat(seen).isEmpty();
		machine.tick();
		assertThat(seen).containsExactly(Map.of(), 10L);
	}

	@Test
	void theBusSaysWhichDevicesComeAndGo() {
		List<Object> seen = new ArrayList<>();
		runWithItsChipOnTheBus(board -> {
			seen.add(Reads.woke(board.waitForInterrupt(60, "bus")));
			seen.add(Reads.next(board, "bus", "events"));
			seen.add(board.read("bus", "events").first());
			seen.add(board.list().stream().map(Board.DeviceInfo::address).toList());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		machine.tick();
		bus.uncable("id:sensor-1"); // the sensor was unplugged
		machine.tick();
		assertThat(seen).containsExactly(Map.of(Board.BUS, List.of("events")), Map.of("event", "left", "id", "id:sensor-1", "type", "hearing"), null,
			List.of("eeprom", "id:screen"));
	}

	@Test
	void theMotherboardChecksItsCpuAndPowerEveryTick() {
		run(com.payonel.modularcomputers.machine.Program::park); // (a wait for any interrupt would end at the screen's, and the program with it: an abort)
		assertThat(machine.tick()).isEqualTo(Machine.Supervision.OK);
		power[0] = false;
		assertThat(machine.tick()).isEqualTo(Machine.Supervision.LOST_POWER);
		assertThat(machine.isPowered()).isFalse();
		power[0] = true;
		run(com.payonel.modularcomputers.machine.Program::park); // (a wait for any interrupt would end at the screen's, and the program with it: an abort)
		machine.board().setCpu(null);
		assertThat(machine.tick()).isEqualTo(Machine.Supervision.LOST_CPU);
		assertThat(machine.isPowered()).isFalse();
	}

	@Test
	void powerOffStopsAWaitingProgramsThread() throws InterruptedException {
		CountDownLatch ended = new CountDownLatch(1);
		run(board -> {
			try {
				board.waitForInterrupt(600);
			} finally {
				ended.countDown();
			}
		});
		machine.pressPower();
		assertThat(ended.await(5, TimeUnit.SECONDS)).as("the program's thread unwinds").isTrue();
		assertThat(machine.runner()).isEmpty();
	}

	@Test
	void aCrashAbortsAfterTheCallsBeforeIt() {
		run(board -> {
			for (int i = 0; i < 25; i++) {
				board.uptime();
			}
			throw new IllegalStateException("out of cheese");
		});
		assertThat(display.buffer().isBlank()).as("still running its first turn").isTrue();
		machine.tick();
		assertThat(machine.lastShutdown().message()).isEqualTo(Cpu.CRASHED + "out of cheese");
		assertThat(machine.isAborted()).isTrue();
	}

	@Test
	void poweringOffEndsTheProgramCleanly() {
		List<String> after = new ArrayList<>();
		run(board -> {
			board.invoke("console", "write", "bye\n");
			board.poweroff();
			after.add("ran on"); // never: poweroff doesn't return
		});
		machine.tick();
		assertThat(machine.isPowered()).isFalse();
		assertThat(machine.isAborted()).as("a clean way out").isFalse();
		assertThat(after).isEmpty();
	}

	@Test
	void returningOutOfTheEepromAborts() {
		run(board -> board.invoke("console", "write", "bye\n"));
		assertThat(machine.isAborted()).isTrue();
		assertThat(machine.lastShutdown().cause()).isEqualTo(com.payonel.modularcomputers.machine.Shutdown.Cause.RETURNED);
	}

	@Test
	void argumentsConvertLikeLua() {
		Arguments args = new Arguments(java.util.Arrays.asList(3, 2.0, 2.5, "7", null, true));
		assertThat(args.checkInteger(0)).isEqualTo(3L);
		assertThat(args.checkInteger(1)).as("a float with an integer value").isEqualTo(2L);
		assertThat(args.checkNumber(2)).isEqualTo(2.5);
		assertThat(args.checkString(0)).as("numbers convert to strings").isEqualTo("3");
		assertThat(args.optInteger(4, 9)).isEqualTo(9L);
		assertThat(args.checkBoolean(5)).isTrue();
		assertThat(Values.typeName(args.get(4))).isEqualTo("nil");
		assertThat(Values.normalize(List.of(1, 2.5f))).isEqualTo(List.of(1L, 2.5));
	}

	// ---- queues (.agents/QUEUES.md) ----------------------------------------------------------------

	/** Runs a program to its park, and gives what it noted. */
	private List<Object> note(java.util.function.BiConsumer<Board, List<Object>> program) {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			program.accept(board, seen);
			Program.park(board);
		});
		for (int i = 0; i < 40 && !com.payonel.modularcomputers.machine.Parked.parked(machine); i++) {
			machine.tick();
		}
		assertThat(com.payonel.modularcomputers.machine.Parked.parked(machine)).as("parked").isTrue();
		return seen;
	}

	@Test
	void queuesSaysEachOfAnIdsQueuesAndNothingForWhatIsntThere() {
		assertThat(note((board, seen) -> {
			sensor.measure(1);
			sensor.measure(2);
			Map<String, Board.QueueInfo> queues = board.queues("id:sensor-1").orElseThrow();
			seen.add(List.copyOf(queues.keySet()));
			seen.add(List.of(queues.get("actions").lossless(), queues.get("actions").used()));
			seen.add(List.of(queues.get("events").lossless(), queues.get("events").used()));
			seen.add(queues.get("events").doc());
			seen.add(List.copyOf(board.queues("console").orElseThrow().keySet()));
			seen.add(List.copyOf(board.queues("bus").orElseThrow().keySet()));
			seen.add(board.queues("id:nobody"));
		})).containsExactly(List.of("actions", "events"), List.of(true, 0L), List.of(false, 2L), "readings",
			List.of("data"), List.of("events"), java.util.Optional.empty());
	}

	@Test
	void aReadGivesItemsOldestFirstThenNothingAndAnUnknownQueueOrIdSaysSo() {
		assertThat(note((board, seen) -> {
			sensor.measure(1);
			sensor.measure(2);
			seen.add(value(board.read("id:sensor-1", "events").first()));
			seen.add(value(board.read("id:sensor-1", "events").first()));
			seen.add(board.read("id:sensor-1", "events").failed());
			seen.add(board.read("id:sensor-1", "events").first());
			seen.add(board.read("id:sensor-1", "nothing").failure().table());
			seen.add(board.read("id:nobody", "events").failure().table());
		})).containsExactly(1L, 2L, false, null, Map.of("why", "not_found", "kind", "queue", "value", "nothing"),
			Map.of("why", "not_found", "kind", "device", "value", "id:nobody"));
	}

	/** A wait naming a queue isn't ended by another's items, however many: an action's result is waited for past any noise. */
	@Test
	void aWaitForOneQueueSleepsThroughTheOthers() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			seen.add(Reads.woke(board.waitForInterrupt(60, WaitSource.of("id:sensor-1", "actions"))));
			seen.add(Reads.woke(board.waitForInterrupt(60, "id:sensor-1")));
			Program.park(board);
		});
		sensor.measure(1);
		machine.tick();
		machine.tick();
		assertThat(seen).as("a reading isn't a result").isEmpty();
		sensor.finish();
		machine.tick();
		assertThat(seen).containsExactly(Map.of("id:sensor-1", List.of("actions")), Map.of("id:sensor-1", List.of("actions", "events")));
	}

	/** Level-triggered: what isn't read is still ready at the next wait. */
	@Test
	void aQueueStaysReadyTillItsRead() {
		assertThat(note((board, seen) -> {
			sensor.measure(1);
			seen.add(board.waitForInterrupt(60, "id:sensor-1").size());
			seen.add(board.waitForInterrupt(60, "id:sensor-1").size());
			board.read("id:sensor-1", "events");
			seen.add(board.waitForInterrupt(0, "id:sensor-1").size());
		})).containsExactly(1, 1, 0);
	}

	@Test
	void anIdThatIsntThereEndsAWaitAtOnceAndSoDoesOneThatLeaves() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			seen.add(Reads.woke(board.waitForInterrupt(60, "id:nobody", "id:sensor-1")));
			seen.add(Reads.woke(board.waitForInterrupt(60, WaitSource.of("id:sensor-1", "actions"))));
			Program.park(board);
		});
		assertThat(seen).containsExactly(Map.of("id:nobody", List.of("missing")));
		bus.uncable("id:sensor-1");
		machine.tick();
		assertThat(seen.getLast()).isEqualTo(Map.of("id:sensor-1", List.of("missing")));
	}

	/** With nothing to wait on it's a sleep: no device's news ends it. */
	@Test
	void aWaitOnNothingIsASleep() {
		List<Object> seen = new ArrayList<>();
		run(board -> {
			seen.add(board.waitForInterrupt(0.25)); // 5 ticks
			seen.add(board.uptime());
			Program.park(board);
		});
		sensor.measure(1);
		display.press("a");
		for (int i = 0; i < 5; i++) {
			machine.tick();
		}
		assertThat(seen).containsExactly(Map.of(), 5L);
	}

	@Test
	void anInterruptOfADevicesOwnEndsAWaitOnItsIdNamingNoQueue() {
		sensor.own = true;
		assertThat(note((board, seen) -> {
			seen.add(Reads.woke(board.waitForInterrupt(60, "id:sensor-1")));
			seen.add(Reads.woke(board.waitForInterrupt(0, WaitSource.of("id:sensor-1", "events"))));
		})).containsExactly(Map.of("id:sensor-1", List.of()), Map.of());
	}

	@Test
	void anIdGivenTwiceIsOneItsQueuesTogether() {
		assertThat(note((board, seen) -> {
			sensor.measure(1);
			sensor.finish();
			seen.add(Reads.woke(board.waitForInterrupt(0, WaitSource.of("id:sensor-1", "events"), WaitSource.of("id:sensor-1", "actions"), "id:sensor-1")));
		})).containsExactly(Map.of("id:sensor-1", List.of("events", "actions")));
	}

	@Test
	void aWaitForAQueueItsDeviceHasntGotIsAMistakeSaid() {
		assertThat(note((board, seen) -> {
			try {
				board.waitForInterrupt(60, WaitSource.of("id:sensor-1", "nothing"));
			} catch (IllegalArgumentException e) {
				seen.add(e.getMessage());
			}
		})).containsExactly("no queue nothing on id:sensor-1");
	}

	/** The bus's own news: what came and what went, a fresh program told nothing of what was there before it. */
	@Test
	void theBusTellsAJoinAndAPartSwappedInItsPlaceIsTheOneGoneThenTheOtherCome() {
		java.util.UUID other = java.util.UUID.fromString("00000000-0000-0000-0000-000000000008");
		bus.uncable("id:sensor-1");
		String first = bus.plug(Motherboard.exp(0), sensor, CARD);
		List<Object> seen = new ArrayList<>();
		runWithItsChipOnTheBus(board -> {
			seen.add(board.read("bus", "events").first());
			for (int i = 0; i < 2; i++) {
				board.waitForInterrupt(60, "bus");
				seen.add(Reads.next(board, "bus", "events"));
			}
			Program.park(board);
		});
		String second = bus.plug(Motherboard.exp(0), new Sensor(), other);
		machine.tick();
		assertThat(seen).containsExactly(null, Map.of("event", "left", "id", first, "type", "hearing"), Map.of("event", "joined", "id", second, "type", "hearing"));
	}

	/** What the bus's program was told, and what it knew was there, are saved: devices that came or went while it wasn't loaded are told. */
	@Test
	void whatCameOrWentWhileItWasntLoadedIsToldAfterTheLoad() {
		Bus saved = new Bus();
		saved.setDevices(Map.of("id:a", new Sensor(), "id:b", new Sensor()), Map.of());
		saved.start();
		Bus loaded = new Bus();
		loaded.setDevices(Map.of("id:b", new Sensor(), "id:c", new Sensor()), Map.of());
		loaded.restore(saved.saved());
		assertThat(loaded.queues().getFirst().used()).as("told once it goes on").isZero();
		loaded.resume();
		List<Object> told = new ArrayList<>();
		for (Object item; (item = loaded.queues().getFirst().read(1).first()) != null; ) {
			told.add(Reads.plain(item));
		}
		assertThat(told).containsExactly(Map.of("event", "left", "id", "id:a", "type", "hearing"), Map.of("event", "joined", "id", "id:c", "type", "hearing"));
	}
}
