package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.device.Disk;
import com.payonel.modularcomputers.device.DiskTier;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.machine.Cpu;
import com.payonel.modularcomputers.machine.CpuTier;
import com.payonel.modularcomputers.machine.Eeprom;
import com.payonel.modularcomputers.machine.Hardware;
import com.payonel.modularcomputers.machine.LuaScripts;
import com.payonel.modularcomputers.machine.Machine;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.TestBus;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A computer booting mcos from a disk, as a player would, for tests to type commands at: its
 * bus (a case's), its server thread (played by {@link #settle}) and its disks' folders. Tests
 * bring their own programs and check what they do (files on the disks, the computer halting or
 * running), never what mcos says.
 */
abstract class McosHarness {
	final Terminal screen = new Terminal(Resolution.DEFAULT);
	final Machine machine = new Machine(new Motherboard(Hardware.computer(), new Bus()));
	final ConcurrentLinkedQueue<Runnable> server = new ConcurrentLinkedQueue<>();
	final Map<String, Device> devices = new LinkedHashMap<>();
	/** The case's bus once it's booted: what's plugged in or taken out while it runs. */
	TestBus bus;

	@TempDir
	Path world;
	/** This test's mark on its disks' folders: a disk is known by its folder's name (its id), so tests side by side never share one. */
	private final String run = java.util.UUID.randomUUID().toString();

	/** A disk's folder in the world, by a name unique to this test (as the game's are UUIDs). */
	Path diskFolder(String name) {
		return world.resolve(name + "-" + run);
	}

	/**
	 * What a program of a test starts with to wait for what an ioctl, which never waits, can't give yet: the
	 * loops a program writes over poll, as the manual shows them.
	 */
	static final String WAITS = """
		local sys = require("sys")
		-- The next item of a queue of a file's (nil: of any it listens to).
		local function waitread(fd, queue, n)
		  while true do
		    local answer = table.pack(sys.ioctl(fd, "read", queue, n))
		    if answer[1] ~= nil or answer[2] ~= nil then return table.unpack(answer, 1, answer.n) end
		    local ready, why, errno = sys.poll({[fd] = {PRI = true, queues = queue and {queue}}})
		    if not ready then return nil, why, errno end
		  end
		end
		-- A command, once its device can take it.
		local function waitcall(fd, method, ...)
		  while true do
		    local answer = table.pack(sys.ioctl(fd, method, ...))
		    if answer[3] ~= "EBUSY" then return table.unpack(answer, 1, answer.n) end
		    sys.poll({[fd] = {OUT = true}})
		  end
		end
		-- Till a device that takes commands is idle.
		local function waitsync(fd)
		  while sys.ioctl(fd, "sync") == false do sys.poll({[fd] = {OUT = true}}) end
		  return true
		end
		""";

	McosHarness() {
		devices.put("id:screen", screen);
		machine.board().setCpu(new Cpu(CpuTier.TIER_3));
		machine.setServer(server::add);
	}

	@AfterEach
	void powerOff() {
		if (machine.isPowered()) {
			machine.pressPower();
		}
	}

	/** The boot disk's folder (mcos's files, and the test's). */
	Path root() {
		return diskFolder("mcos-disk");
	}

	/** Puts a file on the boot disk before it boots. */
	void file(String path, String text) {
		try {
			Path at = root().resolve(path);
			Files.createDirectories(at.getParent());
			Files.writeString(at, text);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** A second disk, at sata:1, with its folder. */
	Path dataDisk() {
		Path folder = diskFolder("data-disk");
		devices.put("sata:1", new Disk(DiskTier.TIER_1, folder));
		return folder;
	}

	void boot() {
		boot(() -> {
		});
	}

	/** Boots, with {@code configure} changing mcos's own files on the disk first (its /etc). */
	void boot(Runnable configure) {
		LuaScripts.copyTree("mcos", root());
		configure.run();
		devices.put("sata:0", new Disk(DiskTier.TIER_1, root()));
		Eeprom eeprom = new Eeprom(LuaScripts.read("eeprom/boot"));
		devices.put("eeprom", eeprom); // (on the bus at its slot, as a board puts it)
		bus = TestBus.of(machine, devices);
		machine.board().setEeprom(eeprom);
		assertThat(machine.pressPower()).isEqualTo(Machine.PowerPress.ON);
		untilIdle();
	}

	/** Plays the server thread until {@code done}: its asked-for tasks, and a tick a millisecond. */
	void settle(BooleanSupplier done) {
		long end = System.nanoTime() + 20_000_000_000L;
		while (!done.getAsBoolean()) {
			assertThat(System.nanoTime()).as(() -> "settled in time (at tick " + machine.uptime() + ", its program "
				+ machine.runner().map(r -> r.state() + " on " + r.waitingFor()).orElse("gone") + "); the screen:\n" + screen()).isLessThan(end);
			Runnable task;
			while ((task = server.poll()) != null) {
				task.run();
			}
			TestServer.awaitHost(machine);
			machine.tick();
			for (Device device : devices.values()) {
				if (device instanceof com.payonel.modularcomputers.device.RedstoneCard redstone) {
					redstone.tick(); // (its block's tick, as the world's: a set waiting is applied)
				} else if (device instanceof com.payonel.modularcomputers.device.RoboticPiston piston) {
					piston.tick(); // (a move running counts down)
				}
			}
			for (Runnable tick : ticks) {
				tick.run(); // (another computer's, and what a test does each tick)
			}
			try {
				Thread.sleep(1);
			} catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	/** What else happens each tick: other computers' ticks, a test's own doings. */
	final java.util.List<Runnable> ticks = new java.util.ArrayList<>();

	/** What the console shows (to explain a failure: tests never assert on it). */
	String screen() {
		StringBuilder text = new StringBuilder();
		var console = machine.board().virtualBus().console().screen();
		for (int row = 0; row < Resolution.DEFAULT.rows(); row++) {
			text.append(console.row(row).stripTrailing()).append('\n');
		}
		return text.toString();
	}

	/** Until the server has done what it was given, and mcos has read every key and idles, waiting for more (still running). */
	void untilIdle() {
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		settle(() -> machine.runner().isEmpty() || (server.isEmpty() && !screen.hasKeys() && runner.state() == Runner.State.WAITING));
		assertThat(machine.runner()).as(() -> "still running; the screen:\n" + screen()).isPresent();
	}

	/** Until it's off, cleanly (mcos's poweroff, its halt), not by an abort. */
	void untilOff() {
		settle(() -> !machine.isPowered());
		assertThat(machine.isAborted()).as(() -> "clean, not an abort: " + machine.lastShutdown()).isFalse();
	}

	void type(String keys) {
		for (int i = 0; i < keys.length(); i++) {
			screen.press(keys.substring(i, i + 1));
		}
	}

	static String read(Path file) {
		try {
			return Files.readString(file);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Until a file is there with this text (a file appears when it's opened, its text when it's closed). */
	void untilFile(Path file, String text) {
		settle(() -> Files.isRegularFile(file) && read(file).equals(text));
	}

	/** A program of the manual (docs/examples), as a player reads it. */
	static String example(String name) {
		try {
			Path dir = Path.of("").toAbsolutePath();
			while (!Files.isDirectory(dir.resolve("docs/examples"))) {
				dir = dir.getParent();
			}
			return Files.readString(dir.resolve("docs/examples/" + name + ".lua"));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** A network card beside the test computer's (it and the peer: one world, one block), with its id. */
	com.payonel.modularcomputers.device.NetworkCard networkCard(Object world, java.util.UUID id) {
		var card = new com.payonel.modularcomputers.device.NetworkCard(com.payonel.modularcomputers.device.CardKind.TIER2_WLAN);
		card.idFrom(() -> id);
		card.place(world, net.minecraft.core.BlockPos.ZERO, 0);
		return card;
	}
}
