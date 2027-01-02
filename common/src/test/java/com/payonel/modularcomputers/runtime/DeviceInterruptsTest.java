package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.device.CardKind;
import com.payonel.modularcomputers.device.Cards;
import com.payonel.modularcomputers.device.Disk;
import com.payonel.modularcomputers.device.DiskTier;
import com.payonel.modularcomputers.device.MotionSensorCard;
import com.payonel.modularcomputers.device.NetworkCard;
import com.payonel.modularcomputers.device.RedstoneCard;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.device.WeatherCard;
import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.machine.Cpu;
import com.payonel.modularcomputers.machine.CpuTier;
import com.payonel.modularcomputers.machine.Eeprom;
import com.payonel.modularcomputers.machine.Hardware;
import com.payonel.modularcomputers.machine.Machine;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.TestBus;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every device that raises interrupts wakes a program waiting on it, by whichever of its names the
 * program used (its id, as mcos names every device, or its slot's path), within a tick, in a slot
 * as a case puts it. Every card kind is checked, so a new one is too: a card with an interrupt line
 * and no way here to give it data fails, until it gets one in {@link #STIMULI}.
 */
class DeviceInterruptsTest {
	/** How long the program waits, in seconds: far longer than a wake may take. */
	private static final int WAIT_SECONDS = 10;

	/** Where the network cards are (any key: a level). */
	private static final Object WORLD = new Object();

	/** Gives a device of each type something for its program, as the world would. */
	static final Map<Class<?>, Consumer<Device>> STIMULI = Map.ofEntries(
		Map.entry(RedstoneCard.class, device -> ((RedstoneCard) device).sense(0, 7)),
		Map.entry(WeatherCard.class, device -> {
			((WeatherCard) device).sense("clear");
			((WeatherCard) device).sense("rain"); // (a change is an event, not the first look)
		}),
		Map.entry(com.payonel.modularcomputers.device.GpsCard.class, device -> {
			var card = (com.payonel.modularcomputers.device.GpsCard) device;
			card.placeFrom(() -> new com.payonel.modularcomputers.device.GpsCard.Place(1, 2, 3, 0));
			card.tick();
			card.placeFrom(() -> new com.payonel.modularcomputers.device.GpsCard.Place(2, 2, 3, 0));
			card.tick(); // (a move is an event, not the first look)
		}),
		Map.entry(MotionSensorCard.class, device -> ((MotionSensorCard) device).sense(Map.of("event", "motion", "name", "minecraft:pig", "at", Map.of("forward", 1.0, "right", 0.0, "up", 0.0)))),
		Map.entry(com.payonel.modularcomputers.device.OperatorCard.class, device -> {
			var card = (com.payonel.modularcomputers.device.OperatorCard) device;
			card.runWith(command -> new com.payonel.modularcomputers.device.OperatorCard.Outcome(1, 1000, "Set the time to 1000\n", "commands.time.set.absolute"));
			card.command(new com.payonel.modularcomputers.runtime.Arguments(List.of("time set day"))); // (its log's entry)
		}),
		Map.entry(com.payonel.modularcomputers.device.SoundCard.class, device -> {
			var card = (com.payonel.modularcomputers.device.SoundCard) device;
			card.write(new com.payonel.modularcomputers.runtime.Arguments(List.of("x".repeat(20_000)))); // more than fits: refused
			card.play(0);
			card.play(20); // a second played: it ran out
		}),
		Map.entry(com.payonel.modularcomputers.device.InternetCard.class, device -> {
			var card = (com.payonel.modularcomputers.device.InternetCard) device;
			card.request(new com.payonel.modularcomputers.runtime.Arguments(List.of("http://127.0.0.1/"))); // (refused, on its thread: an event)
			long until = System.nanoTime() + 5_000_000_000L;
			while (!com.payonel.modularcomputers.machine.Reads.waiting(card) && System.nanoTime() < until) {
				card.tick(); // (its block's tick: its entry goes into its log)
				Thread.onSpinWait();
			}
		}),
		Map.entry(com.payonel.modularcomputers.device.AudioSensorCard.class, device -> ((com.payonel.modularcomputers.device.AudioSensorCard) device)
			.hear(Map.of("event", "sound", "name", "minecraft:entity.pig.ambient", "at", Map.of("forward", 1.0, "right", 0.0, "up", 0.0)))),
		Map.entry(NetworkCard.class, device -> {
			NetworkCard card = (NetworkCard) device;
			card.place(WORLD, net.minecraft.core.BlockPos.ZERO, 0);
			NetworkCard peer = new NetworkCard(card.kind());
			peer.idFrom(java.util.UUID::randomUUID);
			peer.place(WORLD, net.minecraft.core.BlockPos.ZERO, 0);
			peer.send(new com.payonel.modularcomputers.runtime.Arguments(List.of(card.address(), "frame")));
		}),
		Map.entry(Terminal.class, device -> ((Terminal) device).press("a")),
		Map.entry(com.payonel.modularcomputers.device.FieldCard.class, device -> {
			// What it held is gone: its event.
			var card = (com.payonel.modularcomputers.device.FieldCard) device;
			card.projectorIn(new HeldAPig());
			card.capture(new com.payonel.modularcomputers.runtime.Arguments(List.of("a")));
			card.lost("gone");
		}),
		Map.entry(com.payonel.modularcomputers.device.PistonCard.class, device -> {
			// A push, in a robot, its arm back: its result.
			var card = (com.payonel.modularcomputers.device.PistonCard) device;
			var robot = new com.payonel.modularcomputers.device.RoboticsDevice();
			card.robotIn(() -> robot, (face, motion) -> com.payonel.modularcomputers.device.RoboticPiston.Moved.DONE, face -> null);
			card.push(new com.payonel.modularcomputers.runtime.Arguments(List.of("front")));
			for (int tick = 0; tick <= com.payonel.modularcomputers.device.RoboticPiston.PUSH_TICKS; tick++) {
				card.tick();
			}
		}),
		Map.entry(com.payonel.modularcomputers.device.CraftingCard.class, device -> {
			// A craft, in a robot, done: its event.
			var card = (com.payonel.modularcomputers.device.CraftingCard) device;
			card.benchIn(new CraftedOnce());
			card.craft(new com.payonel.modularcomputers.runtime.Arguments(List.of()));
			for (int tick = 0; tick < com.payonel.modularcomputers.device.CraftingCard.CRAFT_TICKS; tick++) {
				card.tick();
			}
		}),
		Map.entry(com.payonel.modularcomputers.device.RoboticsDevice.class, device -> ((com.payonel.modularcomputers.device.RoboticsDevice) device).frozen("a field")),
		Map.entry(com.payonel.modularcomputers.device.ChargingPad.class, device -> ((com.payonel.modularcomputers.device.ChargingPad) device).docked("a robot")),
		Map.entry(com.payonel.modularcomputers.device.DiskStation.class, device -> ((com.payonel.modularcomputers.device.DiskStation) device)
			.format(new com.payonel.modularcomputers.runtime.Arguments(List.of()))),
		Map.entry(Disk.class, device -> ((Disk) device).mkdir(new com.payonel.modularcomputers.runtime.Arguments(List.of("/made")))));

	private static final String BY_ID = "by its id";
	private static final String BY_SLOT = "by its slot";

	private final Terminal screen = new Terminal(Resolution.DEFAULT);
	private final Machine machine = new Machine(new Motherboard(Hardware.computer(), new Bus()));
	private final ConcurrentLinkedQueue<Runnable> server = new ConcurrentLinkedQueue<>();

	/** A device of every type (a new one each time: a test changes it), and the connector a case puts it on. */
	private static List<Map.Entry<String, java.util.function.Supplier<Device>>> devices() {
		List<Map.Entry<String, java.util.function.Supplier<Device>>> devices = new ArrayList<>();
		for (CardKind kind : CardKind.values()) {
			devices.add(Map.entry(Motherboard.exp(0), () -> Cards.make(kind)));
		}
		devices.add(Map.entry(Motherboard.exp(0), () -> new Terminal(Resolution.DEFAULT)));
		devices.add(Map.entry(Motherboard.sata(0), () -> new Disk(DiskTier.TIER_1, folder())));
		devices.add(Map.entry(Motherboard.exp(3), com.payonel.modularcomputers.device.RoboticsDevice::new)); // (a golem's, soldered)
		devices.add(Map.entry(Motherboard.exp(0), () -> new com.payonel.modularcomputers.device.ChargingPad(new com.payonel.modularcomputers.device.ChargingPad.Pad() {
			public String robot() { return null; }
			public boolean charging() { return false; }
			public int buffer() { return 0; }
			public int capacity() { return 0; }
		}))); // (a block's: cabled, in a test at a slot)
		devices.add(Map.entry(Motherboard.exp(0), () -> {
			Disk target = new Disk(DiskTier.TIER_1, folder());
			return new com.payonel.modularcomputers.device.DiskStation(new com.payonel.modularcomputers.device.DiskStation.Bay() {
				public Disk disk(String which) { return which.equals(com.payonel.modularcomputers.device.DiskStation.TARGET) ? target : null; }
				public boolean pay(int cost) { return true; }
				public List<Path> copyImage(String image, Path folder, boolean replace) { return List.of(); }
			});
		}));
		return devices;
	}

	static Stream<Arguments> wakes() {
		return devices().stream().filter(entry -> entry.getValue().get().interruptLine() != null)
			.flatMap(entry -> Stream.of(BY_ID, BY_SLOT).map(by -> Arguments.of(name(entry.getValue().get()), by, entry.getKey(), entry.getValue())));
	}

	static Path folder() {
		try {
			Path folder = java.nio.file.Files.createTempDirectory("disk");
			folder.toFile().deleteOnExit();
			return folder;
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	private static String name(Device device) {
		return device instanceof com.payonel.modularcomputers.device.Card card ? card.kind().name() : device.getClass().getSimpleName();
	}

	@AfterEach
	void powerOff() {
		if (machine.isPowered()) {
			machine.pressPower();
		}
	}

	@Test
	void everyDeviceWithAnInterruptHasAStimulusHere() {
		for (var entry : devices()) {
			Device device = entry.getValue().get();
			if (device.interruptLine() != null && !STIMULI.containsKey(device.getClass())) {
				fail(name(device) + " raises interrupts: give it data in DeviceInterruptsTest.STIMULI");
			}
		}
	}

	@ParameterizedTest(name = "{0}, waited on {1}")
	@MethodSource("wakes")
	void aDeviceWithDataWakesAProgramWaitingOnItByAnyName(String type, String by, String connector, java.util.function.Supplier<Device> make) {
		Device device = make.get();
		machine.board().setCpu(new Cpu(CpuTier.TIER_3));
		machine.setServer(server::add);
		TestBus bus = new TestBus(machine);
		bus.cable("id:screen", screen);
		String id = bus.plug(connector, device);
		String name = by.equals(BY_ID) ? id : connector;
		bus.eeprom(new Eeprom("""
			local got = board.waitForInterrupt(%d, "%s")
			local id, queues = next(got)
			local item = select(2, board.read(id, queues[1]))
			board.invoke("console", "write", id .. "\\r\\n" .. type(item) .. "\\r\\n" .. table.concat(queues, ",") .. "\\r\\n" .. tostring(queues.missing))
			while true do board.waitForInterrupt() end
			""".formatted(WAIT_SECONDS, name)));
		assertThat(machine.pressPower()).isEqualTo(Machine.PowerPress.ON);
		settle(() -> machine.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false));
		STIMULI.get(device.getClass()).accept(device);
		serve();
		machine.tick(); // the tick after its data came: the wait is answered in it
		assertThat(machine.runner().map(Runner::waitingFor).orElse(java.util.List.of())).as("woken at the next tick: its wait answered (its thread goes on when it's scheduled)")
			.doesNotContain(name);
		settle(() -> com.payonel.modularcomputers.machine.Parked.parked(machine));
		assertThat(screen.buffer().row(0).strip()).as("answered by the name it was asked by").isEqualTo(name);
		assertThat(screen.buffer().row(1).strip()).as("the queue it says is ready has an item").isIn("table", "string");
		assertThat(screen.buffer().row(2).strip()).as("which queue").isIn(device.queues().stream().map(com.payonel.modularcomputers.bus.DeviceQueue::name).toList());
		assertThat(screen.buffer().row(3).strip()).isEqualTo("nil");
	}

	static Stream<Arguments> holders() {
		return devices().stream().filter(entry -> !entry.getValue().get().queues().isEmpty())
			.map(entry -> Arguments.of(name(entry.getValue().get()), entry.getValue()));
	}

	/** A bus a device is cabled to: board {@code id}'s, off (taking a device is enough). */
	private static Machine board(java.util.UUID id, Device device) {
		Machine board = new Machine(new Motherboard(Hardware.computer(), new Bus()));
		board.board().idFrom(() -> id);
		board.board().setCpu(new Cpu(CpuTier.TIER_3));
		new TestBus(board).cable("id:dev", device);
		return board;
	}

	private static long used(Device device) {
		return device.queues().stream().mapToLong(com.payonel.modularcomputers.bus.DeviceQueue::used).sum();
	}

	/**
	 * What a device holds as its computer unloads waits for that computer, saved or not; another
	 * computer may take the device meanwhile, and then it starts over (the user's): neither ever
	 * reads what was the other's.
	 */
	@ParameterizedTest(name = "{0}")
	@MethodSource("holders")
	void aDeviceKeepsWhatItHoldsForItsOwnComputerAndStartsOverOnAnothers(String type, java.util.function.Supplier<Device> make) {
		java.util.UUID first = java.util.UUID.randomUUID();
		java.util.UUID second = java.util.UUID.randomUUID();
		Device device = make.get();
		if (device instanceof com.payonel.modularcomputers.device.Card card) {
			java.util.UUID id = java.util.UUID.randomUUID();
			card.idFrom(() -> id); // (its item's)
		}
		assertThat(device.lastBus()).as("it remembers its last bus").isNotNull();
		Machine unloaded = board(first, device);
		if (device.power() != null) {
			device.power().supply(unloaded);
		}
		device.accepting(true); // (its program runs)
		STIMULI.get(device.getClass()).accept(device);
		long held = used(device);
		assertThat(held).as("it has something for its program").isPositive();
		device.suspend();
		if (device.power() != null) {
			device.power().release(unloaded);
		}
		unloaded.unload();
		Map<String, Object> saved = device.saved();

		Machine back = board(first, device);
		assertThat(used(device)).as("its own computer back: all there").isEqualTo(held);
		back.unload();
		Machine another = board(second, device);
		assertThat(another.board().bus().devices()).as("never kept from another").contains(device);
		assertThat(used(device)).as("another's: it starts over").isZero();
		assertThat(device.kept()).isFalse();
		another.unload();

		Device loaded = make.get();
		loaded.restore(saved);
		back = board(first, loaded);
		assertThat(used(loaded)).as("loaded with its world, its own computer's still").isEqualTo(held);
		back.unload();
		loaded = make.get();
		loaded.restore(saved);
		another = board(second, loaded);
		assertThat(used(loaded)).as("loaded, and another's first").isZero();
		another.unload();
	}

	/** The tasks the machine asked the server thread for. */
	private void serve() {
		Runnable task;
		while ((task = server.poll()) != null) {
			task.run();
		}
	}

	/** Plays the server thread until {@code done}: its asked-for tasks, and a tick a millisecond. */
	private void settle(java.util.function.BooleanSupplier done) {
		long end = System.nanoTime() + 10_000_000_000L;
		while (!done.getAsBoolean()) {
			assertThat(System.nanoTime()).as("settled in time").isLessThan(end);
			assertThat(machine.isPowered()).as(() -> "still on: " + machine.lastShutdown().message()).isTrue();
			serve();
			TestServer.awaitHost(machine);
			machine.tick();
			try {
				Thread.sleep(1);
			} catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	/** A robot's crafting card's bench that makes a stick each craft (and does nothing else). */
	private static final class CraftedOnce implements com.payonel.modularcomputers.device.CraftingCard.Bench {
		@Override
		public boolean robotics() {
			return true;
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result craft() {
			return com.payonel.modularcomputers.runtime.Result.ok(Map.of("name", "minecraft:stick", "count", 4));
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result list() {
			return com.payonel.modularcomputers.runtime.Result.ok(List.of());
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result move(int from, int to, int count) {
			return com.payonel.modularcomputers.runtime.Result.ok(0);
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result equip(int slot) {
			return com.payonel.modularcomputers.runtime.Result.ok(true);
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result pickup() {
			return com.payonel.modularcomputers.runtime.Result.ok(0);
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result drop(String face, int slot, int count) {
			return com.payonel.modularcomputers.runtime.Result.ok(0);
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result store(String face, int slot, int count, int to) {
			return com.payonel.modularcomputers.runtime.Result.ok(true, 0);
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result take(String face, int slot, int count, int to) {
			return com.payonel.modularcomputers.runtime.Result.ok(0);
		}
	}

	/** An energy field card's projector that holds a pig, and does nothing else. */
	private static final class HeldAPig implements com.payonel.modularcomputers.device.FieldCard.Projector {
		@Override
		public com.payonel.modularcomputers.runtime.Result scan(double range) {
			return com.payonel.modularcomputers.runtime.Result.ok(List.of());
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result capture(String id, double[] at) {
			return com.payonel.modularcomputers.runtime.Result.ok("minecraft:pig");
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result move(double forward, double right, double up) {
			return com.payonel.modularcomputers.runtime.Result.ok(true);
		}

		@Override
		public void stop() {
		}

		@Override
		public void release() {
		}

		@Override
		public Map<String, Object> where() {
			return null;
		}

		@Override
		public String check() {
			return null;
		}
	}
}
