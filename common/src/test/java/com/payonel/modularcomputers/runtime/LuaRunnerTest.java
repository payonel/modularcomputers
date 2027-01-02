package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.machine.Cpu;
import com.payonel.modularcomputers.machine.CpuTier;
import com.payonel.modularcomputers.machine.Eeprom;
import com.payonel.modularcomputers.machine.Hardware;
import com.payonel.modularcomputers.machine.Machine;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.TestBus;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A Lua CPU runs the EEPROM's text as Lua, under its firmware (machine.lua), on the computer's own
 * thread; its board calls are carried out by the server thread, which this test plays: it runs the
 * tasks the machine asks for and ticks.
 */
class LuaRunnerTest {
	private final Terminal screen = new Terminal(Resolution.DEFAULT);
	private final Machine machine = new Machine(new Motherboard(Hardware.computer(), new Bus()));
	private final ConcurrentLinkedQueue<Runnable> server = new ConcurrentLinkedQueue<>();

	LuaRunnerTest() {
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		machine.board().setCpu(new Cpu(CpuTier.TIER_3));
		TestBus.of(machine, devices);
		machine.setServer(server::add);
	}

	@AfterEach
	void powerOff() {
		if (machine.isPowered()) {
			machine.pressPower();
		}
	}

	private void boot(String lua) {
		machine.board().setEeprom(new Eeprom(lua));
		assertThat(machine.pressPower()).isEqualTo(Machine.PowerPress.ON);
	}

	/** Plays the server thread until {@code done}: its asked-for tasks, and a tick a millisecond. */
	private void settle(BooleanSupplier done) {
		settle(machine, done);
	}

	private void settle(Machine machine, BooleanSupplier done) {
		long end = System.nanoTime() + 10_000_000_000L;
		while (!done.getAsBoolean()) {
			assertThat(System.nanoTime()).as("settled in time").isLessThan(end);
			Runnable task;
			while ((task = server.poll()) != null) {
				task.run();
			}
			TestServer.awaitHost(machine);
			machine.tick();
			try {
				Thread.sleep(1);
			} catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	/** Until its program is parked (waiting for good, as every program here ends) or it stopped. */
	private void untilParked() {
		settle(() -> com.payonel.modularcomputers.machine.Parked.parked(machine));
	}

	private String row(int row) {
		return machine.board().virtualBus().console().screen().row(row).strip();
	}

	@Test
	void theProgramsMemoryIsTheRamInstalled() {
		ram(1); // a tier 1 stick: all the program's, on top of what the firmware and libraries take
		long stick = com.payonel.modularcomputers.machine.MemoryTier.TIER_1.bytes();
		boot("""
			local stick = %d
			local total = board.hardware().memoryTotal
			local big = string.rep("x", stick * 4 // 5) -- most of the stick: the firmware's memory isn't the program's
			local fits = #big == stick * 4 // 5
			big = nil
			collectgarbage()
			local used = board.hardware().memoryUsed
			local ok, err = pcall(function()
			  local t = {}
			  for i = 1, 1000000 do t[i] = string.rep("x", 1000) .. i end
			end)
			collectgarbage() -- (as stock Lua: growing a stack never collects, so the next call may fail until something does)
			board.invoke("console", "write", tostring(total == stick) .. " " .. tostring(fits) .. " "
			  .. tostring(used > 0 and used < 64 * 1024) .. " " .. tostring(ok) .. " " .. tostring(err))
			while true do board.waitForInterrupt() end
			""".formatted(stick));
		untilParked();
		assertThat(row(0)).as("the RAM is the program's; used is counted above the baseline; past it, Lua's own error")
			.isEqualTo("true true true false not enough memory");
	}

	@Test
	void noRamNoBoot() {
		machine.board().setChassis(new com.payonel.modularcomputers.machine.Chassis() {
			@Override
			public int tier() {
				return 3;
			}

			@Override
			public Board.PowerInfo power() {
				return com.payonel.modularcomputers.machine.Chassis.BENCH.power();
			}

			@Override
			public java.util.List<Board.MemoryInfo> memory() {
				return java.util.List.of();
			}
		});
		boot("while true do board.waitForInterrupt() end");
		assertThat(machine.isAborted()).as("off, its light blinking").isTrue();
		assertThat(machine.lastShutdown().cause()).isEqualTo(com.payonel.modularcomputers.machine.Shutdown.Cause.NO_PROGRAM);
		assertThat(machine.lastShutdown().message()).isEqualTo(Cpu.NO_RAM);
	}

	@Test
	void helloWorldOnTheConsoleThenHalt() {
		boot("""
			board.invoke("console", "write", "hello world\\n")
			while true do board.waitForInterrupt() end
			error("halt returned")
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("hello world");
		assertThat(screen.buffer().rows().getFirst().strip()).as("on the terminal too").isEqualTo("hello world");
		assertThat(machine.isPowered()).as("power stays on").isTrue();
	}

	@Test
	void itRunsOnItsOwnThreadAndAPowerOffEndsIt() {
		boot("while true do end");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		settle(runner::alive);
		machine.pressPower();
		settle(() -> !runner.alive());
	}

	@Test
	void busyComputersShareTheHostsCoresAndAllSpin() {
		// Twice as many busy loops as cores: at most the cores' many run Lua at once, and every one
		// gets its turns (a slice each, in turn), none starved.
		int computers = CpuCores.size() * 2;
		java.util.List<Machine> spinners = new java.util.ArrayList<>();
		java.util.List<LuaRunner> runners = new java.util.ArrayList<>();
		try {
			LuaRunner.PEAK_IN_LUA.set(0);
			for (int i = 0; i < computers; i++) {
				Machine spinner = new Machine(new Motherboard(Hardware.computer(), new Bus()));
				spinner.board().setCpu(new Cpu(CpuTier.TIER_3));
				TestBus.of(spinner, new LinkedHashMap<>());
				spinner.setServer(server::add);
				spinner.board().setEeprom(new Eeprom("while true do end"));
				assertThat(spinner.pressPower()).isEqualTo(Machine.PowerPress.ON);
				spinners.add(spinner);
			}
			for (Machine spinner : spinners) {
				settle(spinner, () -> spinner.runner().isPresent());
				runners.add((LuaRunner) spinner.runner().orElseThrow());
			}
			settle(spinners.getFirst(), () -> runners.stream().allMatch(runner -> runner.resumes() >= 5));
			assertThat(LuaRunner.PEAK_IN_LUA.get()).as("computers in Lua at once").isLessThanOrEqualTo(CpuCores.size());
		} finally {
			spinners.forEach(spinner -> {
				if (spinner.isPowered()) {
					spinner.pressPower();
				}
			});
		}
	}

	@Test
	void invokeAnswersAsPcallDoes() {
		boot("""
			local ok, w, h = board.invoke("id:screen", "getSize")
			local bad, why = board.invoke("id:nothing", "write", "x")
			board.invoke("console", "write", tostring(ok) .. " " .. w .. "x" .. h .. " " .. tostring(bad) .. " " .. type(why) .. " " .. why.why)
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).as("a failure: false and a table, its why").startsWith("true 50x16 false table not_found");
	}

	@Test
	void theBoardReportsAsTables() {
		boot("""
			local devices = board.list()
			local hw = board.hardware()
			board.invoke("console", "write", #devices .. " " .. devices[1].type .. " " .. hw.cpu.tier .. " " .. math.type(board.uptime()))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("1 terminal 3 integer");
	}

	@Test
	void aLoopThatNeverCallsIsFrozenAndGoesOn() {
		boot("""
			local n = 0
			for i = 1, 1000000 do n = n + 1 end
			board.invoke("console", "write", "counted " .. n)
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("counted 1000000");
	}

	@Test
	void manyCallsGoThroughTheServerThread() {
		boot("""
			for i = 1, 300 do board.invoke("id:screen", "getSize") end
			board.invoke("console", "write", "done")
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("done");
	}

	@Test
	void waitingForAnInterruptSleepsUntilItsTimeIsUp() {
		boot("""
			local pending = board.waitForInterrupt(1, "id:screen")
			board.invoke("console", "write", "woke " .. tostring(next(pending)))
			while true do board.waitForInterrupt() end
			""");
		settle(() -> machine.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false));
		untilParked();
		assertThat(row(0)).isEqualTo("woke nil");
	}

	@Test
	void anInterruptWakesItWithTheSourcesPending() {
		boot("""
			local pending = board.waitForInterrupt(nil, "console") -- a bound terminal's keys come through the console
			local ok, key = board.read("console", "data")
			board.invoke("console", "write", "woke " .. table.concat(pending.console, ",") .. " " .. key)
			while true do board.waitForInterrupt() end
			""");
		settle(() -> machine.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false));
		screen.press("x");
		untilParked();
		assertThat(row(0)).isEqualTo("woke data x");
	}

	/**
	 * A line typed a key at a time, each read after its own wait on the console (as a shell reads),
	 * then a wait on every source: nothing's raised, the console's keys all taken (its terminal's
	 * with them: they're one queue).
	 */
	@Test
	void aWaitAfterTheConsolesKeysAreReadReportsNothingRaised() {
		boot("""
			local line = ""
			repeat
			  board.waitForInterrupt(nil, "console")
			  local ok, keys = board.read("console", "data")
			  line = line .. (keys or "")
			until line:find("\\r")
			local after = board.waitForInterrupt(0.1, "console", "id:screen", "bus") -- nothing's left to read
			local again = board.waitForInterrupt(0.1, "console", "id:screen", "bus")
			board.invoke("console", "write", "read " .. line:gsub("\\r", "|") .. " then " .. tostring(next(after)) .. "," .. tostring(next(again)) .. " " .. tostring(select(2, board.read("console", "data")))
			  .. " " .. tostring(select(2, board.read("id:screen", "data"))))
			while true do board.waitForInterrupt() end
			""");
		for (String key : java.util.List.of("l", "s", " ", "/", "\r")) {
			settle(() -> machine.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false));
			screen.type(key);
			settle(() -> !com.payonel.modularcomputers.machine.Reads.waiting(screen)); // (taken before the next)
		}
		untilParked();
		assertThat(row(0)).isEqualTo("read ls /| then nil,nil nil nil");
	}

	@Test
	void aSyscallFreezesTheWholeChainFromWhereverItIs() {
		boot("""
			local inner = coroutine.wrap(function()
			  local t = {3, 1, 2}
			  table.sort(t, function(a, b) board.waitForInterrupt(0.05) return a < b end) -- no yield could get out of here
			  coroutine.yield("plain yield")
			  return t[1] .. t[2] .. t[3]
			end)
			local first = inner()
			local sorted = inner()
			board.invoke("console", "write", first .. " " .. sorted)
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("plain yield 123");
	}

	@Test
	void aPowerOffFromInsideASortStopsIt() {
		boot("""
			pcall(table.sort, {3, 1, 2}, function(a, b) board.poweroff() return a < b end)
			board.invoke("console", "write", "still here")
			""");
		settle(() -> !machine.isPowered());
		assertThat(row(0)).as("nothing after the power-off").isEmpty();
		assertThat(machine.lastShutdown().cause()).as("a clean way out").isEqualTo(com.payonel.modularcomputers.machine.Shutdown.Cause.CLEAN);
	}

	@Test
	void aProgramCanTurnTheMachineOff() {
		boot("board.invoke('console', 'write', 'bye') board.poweroff()");
		settle(() -> !machine.isPowered());
		assertThat(machine.runner()).isEmpty();
	}

	@Test
	void aProgramCanRestartTheMachine() {
		// a reboot runs the EEPROM afresh: the first boot marks the EEPROM, the second sees the mark
		Eeprom eeprom = new Eeprom("""
			local _, image = board.invoke("eeprom", "get")
			if string.match(image, "%-%- rebooted$") then
			  board.invoke("console", "write", "again")
			  while true do board.waitForInterrupt() end
			end
			board.invoke("eeprom", "set", image .. string.char(10) .. "-- rebooted")
			board.reboot()
			""");
		machine.board().setEeprom(eeprom);
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("eeprom", eeprom);
		TestBus.of(machine, devices);
		assertThat(machine.pressPower()).isEqualTo(Machine.PowerPress.ON);
		settle(() -> row(0).equals("again") || row(0).startsWith("ABRT"));
		assertThat(row(0)).isEqualTo("again");
		assertThat(machine.isPowered()).isTrue();
	}

	@Test
	void theProgramCantReachTheFirmware() {
		boot("""
			local names = {}
			for name in pairs(debug) do names[#names + 1] = name end
			table.sort(names)
			board.invoke("console", "write", table.concat(names, ",") .. "\\r\\n" .. tostring(host) .. " "
			  .. tostring(load("return debug")() == debug) .. " " .. tostring(debug.getregistry))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).as("the sandbox's debug has only what a program needs for its own coroutines: frozen ones, hooks, and a traceback")
			.isEqualTo("gethook,isfrozen,sethook,thaw,traceback");
		assertThat(row(1)).isEqualTo("nil true nil");
	}

	@Test
	void aLoopInAMetamethodIsPreemptedToo() {
		boot("""
			local evil = setmetatable({}, {__index = function() while true do end end})
			board.invoke("console", "write", evil.x)
			""");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		for (int i = 0; i < 20; i++) {
			machine.tick(); // the server thread is never held up by it
		}
		assertThat(runner.state()).isEqualTo(Runner.State.RUNNING);
		machine.pressPower();
		settle(() -> !runner.alive());
	}

	@Test
	void aReflashedImageKeepsItsBytesAcrossAReboot() {
		Eeprom eeprom = new Eeprom("""
			local next = 'board.invoke("console", "write", "length " .. #"' .. string.char(233) .. '") while true do board.waitForInterrupt() end'
			board.invoke("eeprom", "set", next)
			while true do board.waitForInterrupt() end
			""");
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("eeprom", eeprom);
		TestBus.of(machine, devices);
		machine.board().setEeprom(eeprom);
		machine.pressPower();
		untilParked();
		machine.pressPower();
		machine.pressPower();
		untilParked();
		assertThat(row(0)).as("one byte, still one byte").isEqualTo("length 1");
	}

	/** The same computer after a reload: a new machine with the same CPU and a new screen, on, nothing booted. */
	private Machine reloaded(Terminal screen) {
		Machine again = new Machine(new Motherboard(Hardware.computer(), new Bus()));
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		again.board().setCpu(new Cpu(CpuTier.TIER_3));
		TestBus.of(again, devices);
		again.setServer(server::add);
		again.restorePowered(true);
		return again;
	}

	@Test
	void aComputerSavedInAWaitGoesOnWhereItWas() {
		boot("""
			local total = 0
			for i = 1, 6 do
			  total = total + i
			  board.invoke("console", "write", tostring(i))
			  board.waitForInterrupt(0.25, "id:screen")
			end
			board.invoke("console", "write", " total " .. total)
			while true do board.waitForInterrupt() end
			""");
		settle(() -> row(0).startsWith("12"));
		byte[] saved = machine.persistProgram().orElseThrow();
		machine.pressPower(); // this one stops; the saved one goes on elsewhere
		Terminal screen2 = new Terminal(Resolution.DEFAULT);
		Machine again = reloaded(screen2);
		again.resumeProgram(saved);
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		assertThat(again.board().virtualBus().console().screen().row(0).strip()).as("its locals and its loop, as they were").endsWith("6 total 21");
		again.pressPower();
	}

	/** A device that counts its calls. */
	public static final class Counter implements Device {
		int hits;

		@Override
		public com.payonel.modularcomputers.bus.DeviceType type() {
			return com.payonel.modularcomputers.bus.DeviceType.REDSTONE;
		}

		@Method(doc = "hit(): counts a call")
		public Result hit(Arguments args) {
			hits++;
			return Result.ok((long) hits);
		}
	}

	/** A device that answers with what it's given. */
	public static final class Echo implements Device {
		@Override
		public com.payonel.modularcomputers.bus.DeviceType type() {
			return com.payonel.modularcomputers.bus.DeviceType.REDSTONE;
		}

		@Method(doc = "echo(x): x")
		public Result echo(Arguments args) {
			return Result.ok(args.get(0));
		}
	}

	@Test
	void finalizersMakingBoardCallsNeverTakeAnotherCallsReply() {
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("id:echo", new Echo());
		TestBus.of(machine, devices);
		boot("""
			local bad = 0
			local finalized = 0
			for i = 1, 300 do
			  -- garbage whose finalizers make board calls of their own, at whatever syscall they land in
			  for j = 1, 5 do
			    setmetatable({}, {__gc = function()
			      local _, got = board.invoke("id:echo", "echo", "gc")
			      if got ~= "gc" then bad = bad + 1 end
			      finalized = finalized + 1
			    end})
			  end
			  local _, got = board.invoke("id:echo", "echo", i)
			  if got ~= i then bad = bad + 1 end
			end
			collectgarbage()
			board.invoke("console", "write", "bad " .. bad .. (finalized > 0 and " finalized" or " none finalized"))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).as("every reply its own call's, and no call left spinning").isEqualTo("bad 0 finalized");
	}

	/**
	 * The collector runs during a board call too: a program's finalizer due then still runs in the program,
	 * never in the firmware's work. Its memory is part free, so that collections come at any allocation (with
	 * it full, they'd come only where the program's own fail).
	 */
	@Test
	void aFinalizerNeverRunsInTheFirmwareNorGetsItsReserve() {
		ram(1);
		boot("""
			local me = coroutine.running()
			local live = string.rep("x", 300000)
			collectgarbage()
			local over -- more than the program has free, by less than the reserve (32K)
			do local ram = board.hardware() over = ram.memoryTotal - ram.memoryUsed + 12000 end
			local function big() collectgarbage() return (pcall(string.rep, "y", over)) end
			local user = big()
			local ran, firmware, elsewhere, fits = 0, 0, 0, 0
			local meta = {__gc = function()
			  ran = ran + 1
			  if coroutine.running() ~= me then elsewhere = elsewhere + 1 end
			  if debug.traceback("", 2):find("machine:", 1, true) then firmware = firmware + 1 end
			  if big() then fits = fits + 1 end
			end}
			for i = 1, 1000 do
			  setmetatable({}, meta)
			  for j = 1, 20 do board.uptime() end
			end
			board.invoke("console", "write", (ran > 100 and "ran" or "few ran: " .. ran) .. " firmware " .. firmware
			  .. " elsewhere " .. elsewhere .. " fits " .. fits .. " " .. tostring(user))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("ran firmware 0 elsewhere 0 fits 0 false");
	}

	@Test
	void aSaveCarriesOutNoCallsSoTheDevicesAndTheProgramAgree() {
		Counter counter = new Counter();
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("id:counter", counter);
		TestBus.of(machine, devices);
		boot("""
			local _, n = board.invoke("id:counter", "hit")
			board.invoke("console", "write", "hits " .. n)
			while true do board.waitForInterrupt() end
			""");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		long end = System.nanoTime() + 5_000_000_000L;
		// A call queued, the server thread (this test) not making it: the hit, or the write after it when
		// the power-on's own turn made the hit (a fast computer's thread queues it in time for that).
		while (runner.queuedCalls() == 0 && !com.payonel.modularcomputers.machine.Parked.parked(machine)) {
			assertThat(System.nanoTime()).isLessThan(end);
			Thread.onSpinWait();
		}
		int before = counter.hits;
		byte[] saved = machine.persistProgram().orElseThrow();
		assertThat(counter.hits).as("the save made no call: the device is as the save found it").isEqualTo(before);
		machine.unload();
		Machine again = new Machine(new Motherboard(Hardware.computer(), new Bus()));
		again.board().setCpu(new Cpu(CpuTier.TIER_3));
		TestBus.of(again, devices);
		again.setServer(server::add);
		again.restorePowered(true);
		again.resumeProgram(saved);
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		assertThat(counter.hits).as("the saved program makes its call, once").isEqualTo(1);
		assertThat(again.board().virtualBus().console().screen().row(0).strip()).isEqualTo("hits 1");
		again.pressPower();
	}

	@Test
	void aSnapshotTakenAsASaveStartsIsntUsedOnceTheComputerWasHandedMore() {
		Counter counter = new Counter();
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("id:counter", counter);
		TestBus.of(machine, devices);
		boot("""
			local x = 0
			for i = 1, 2000000 do x = x + 1 end
			local _, n = board.invoke("id:counter", "hit")
			for i = 1, 3000000 do x = x + 1 end
			board.invoke("console", "write", "hits " .. n)
			while true do board.waitForInterrupt() end
			""");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		settle(runner::alive);
		LuaRunner.prepareAll(); // a save starts: every computer takes its snapshot, here before its call
		settle(() -> counter.hits == 1); // no save happened after all, and its call was made
		byte[] saved = machine.persistProgram().orElseThrow(); // the old snapshot would miss the call
		machine.unload();
		Machine again = new Machine(new Motherboard(Hardware.computer(), new Bus()));
		again.board().setCpu(new Cpu(CpuTier.TIER_3));
		TestBus.of(again, devices);
		again.setServer(server::add);
		again.restorePowered(true);
		again.resumeProgram(saved);
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		assertThat(again.board().virtualBus().console().screen().row(0).strip()).isEqualTo("hits 1");
		assertThat(counter.hits).as("the call was made once").isEqualTo(1);
		again.pressPower();
	}

	@Test
	void aWaitSavedPartwayEndsOnItsDeadlineOnTheSavedClock() {
		boot("board.waitForInterrupt(4) while true do board.waitForInterrupt() end"); // 80 ticks
		settle(() -> machine.uptime() >= 40 && machine.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false));
		byte[] saved = machine.persistProgram().orElseThrow();
		long at = machine.uptime();
		machine.unload(); // frozen: its clock stands still
		Machine again = reloaded(new Terminal(Resolution.DEFAULT));
		again.restoreUptime(at);
		again.resumeProgram(saved);
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		// (by its deadline, 80, on the saved clock; a starved host's ticks go on as its thread catches up,
		// so the bound is the mistake's: a whole wait after the restore, at + 80)
		assertThat(again.uptime()).as("it ended when it would have, not a whole wait later").isBetween(80L, at + 79);
		again.pressPower();
	}

	@Test
	void aComputerSavedInTheMiddleOfALoopGoesOn() {
		boot("""
			local n = 0
			for i = 1, 3000000 do n = n + 1 end
			board.invoke("console", "write", "counted " .. n)
			while true do board.waitForInterrupt() end
			""");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		settle(runner::alive);
		byte[] saved = machine.persistProgram().orElseThrow(); // at its next slice
		long baseline = runner.memory().baseline();
		machine.pressPower();
		Machine again = reloaded(new Terminal(Resolution.DEFAULT));
		again.resumeProgram(saved);
		assertThat(baseline).as("measured at boot").isPositive();
		assertThat(((LuaRunner) again.runner().orElseThrow()).memory().baseline()).as("kept with the save, not measured again").isEqualTo(baseline);
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		assertThat(again.board().virtualBus().console().screen().row(0).strip()).isEqualTo("counted 3000000");
		again.pressPower();
	}

	@Test
	void anOpenFileIsKeptWithTheComputersSavedState(@org.junit.jupiter.api.io.TempDir java.nio.file.Path world) throws Exception {
		com.payonel.modularcomputers.device.Disk disk = new com.payonel.modularcomputers.device.Disk(
			com.payonel.modularcomputers.device.DiskTier.TIER_1, world.resolve("disk-a"));
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("sata:0", disk);
		TestBus.of(machine, devices);
		boot("""
			local _, file = board.invoke("sata:0", "open", "/log.txt", "w")
			board.invoke(file, "write", "before ")
			board.waitForInterrupt(0.5)
			board.invoke(file, "write", "after")
			board.invoke(file, "close")
			while true do board.waitForInterrupt() end
			""");
		settle(() -> machine.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false));
		byte[] saved = machine.persistProgram().orElseThrow();
		machine.pressPower(); // the original stops: its open file's writes are lost with its power
		Machine again = reloaded(new Terminal(Resolution.DEFAULT));
		Map<String, Device> devices2 = new LinkedHashMap<>();
		devices2.put("sata:0", new com.payonel.modularcomputers.device.Disk(com.payonel.modularcomputers.device.DiskTier.TIER_1, world.resolve("disk-a")));
		TestBus.of(again, devices2);
		again.resumeProgram(saved);
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		assertThat(java.nio.file.Files.readString(world.resolve("disk-a/log.txt"))).as("its handle, writes and all, came back").isEqualTo("before after");
		again.pressPower();
	}

	@Test
	void theBootloaderRunsTheFirstDisksInit(@org.junit.jupiter.api.io.TempDir java.nio.file.Path world) throws Exception {
		java.nio.file.Path folder = world.resolve("boot-disk");
		java.nio.file.Files.createDirectories(folder);
		java.nio.file.Files.writeString(folder.resolve("init.lua"), "board.invoke('console', 'write', 'booted from ' .. ...) while true do board.waitForInterrupt() end");
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("sata:0", new com.payonel.modularcomputers.device.Disk(com.payonel.modularcomputers.device.DiskTier.TIER_1, world.resolve("empty-disk")));
		devices.put("sata:1", new com.payonel.modularcomputers.device.Disk(com.payonel.modularcomputers.device.DiskTier.TIER_1, folder));
		TestBus.of(machine, devices);
		boot(com.payonel.modularcomputers.machine.LuaScripts.read("eeprom/boot"));
		untilParked();
		assertThat(row(0)).isEqualTo("booted from sata:1");
	}

	@Test
	void theBootloaderWithNoBootableDiskSaysSo() {
		boot(com.payonel.modularcomputers.machine.LuaScripts.read("eeprom/boot"));
		settle(() -> machine.runner().map(r -> r.waitingFor().contains("console")).orElse(false));
		assertThat(row(0)).as("waiting for a key to try again").startsWith("boot: no bootable disk");
	}

	/** RAM sticks of {@code tier} in the case, for the board's ring. */
	private void ram(int tier) {
		machine.board().setChassis(new com.payonel.modularcomputers.machine.Chassis() {
			@Override
			public int tier() {
				return 3;
			}

			@Override
			public Board.PowerInfo power() {
				return com.payonel.modularcomputers.machine.Chassis.BENCH.power();
			}

			@Override
			public java.util.List<Board.MemoryInfo> memory() {
				return java.util.List.of(new Board.MemoryInfo(0, tier, com.payonel.modularcomputers.machine.MemoryTier.values()[tier - 1].bytes()));
			}
		});
	}

	// "local busy = board.uptime() while board.uptime() < busy + 2 do end", in the programs below:
	// busy (never waiting) until the machine's clock moves on, which only the test's ticks do, so
	// what the test does before it next ticks comes while the program is busy, however loaded the
	// host (a counted loop could end first on a starved test thread).

	/** Reads keys until it has 3, each read after a wait: the wait comes first. */
	private static final String WAITS_FOR_KEYS = """
		local keys = ""
		while #keys < 3 do
		  board.waitForInterrupt(nil, "console")
		  local _, bytes = board.read("console", "data") -- every byte waiting
		  keys = keys .. (bytes or "")
		end
		board.invoke("console", "write", keys)
		while true do board.waitForInterrupt() end
		""";

	/** Until its program waits on {@code source} at the server thread. */
	private void untilWaitingOn(String source) {
		settle(() -> machine.runner().map(r -> r.waitingFor().contains(source)).orElse(false));
	}

	private static final String TYPED = """
		local busy = board.uptime() while board.uptime() < busy + 2 do end -- (the keys are typed meanwhile)
		local keys = ""
		while #keys < 3 do
		  board.waitForInterrupt(nil, "console")
		  local _, bytes = board.read("console", "data") -- every byte waiting
		  keys = keys .. (bytes or "")
		end
		board.invoke("console", "write", keys)
		while true do board.waitForInterrupt() end
		""";

	@Test
	void aWaitFillsTheInboxSoReadsNeedNoCall() {
		ram(3); // 4 a device
		boot(WAITS_FOR_KEYS);
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		untilWaitingOn("console"); // its wait at the server thread, which answers it with the keys (into the inbox)
		screen.press("abc"); // (as one: a key a wake would answer with the first alone)
		untilParked();
		assertThat(row(0)).isEqualTo("abc");
		assertThat(runner.answered()).as("the read came from the inbox: only the write reached the server").isEqualTo(1);
	}

	private static final String LOOKS = """
		for _ = 1, 200 do
		  assert(select(2, assert(board.read("bus", "events"))) == nil)
		end
		board.invoke("console", "write", "looked")
		while true do board.waitForInterrupt() end
		""";

	/** A queue that never gave anything is read free too, once the server has said it's empty: a kernel looks at the bus's each pass. */
	@Test
	void readsOfAQueueThatNeverHadAnythingNeedNoCall() {
		ram(3);
		boot(LOOKS);
		untilParked();
		assertThat(row(0)).isEqualTo("looked");
		assertThat(((LuaRunner) machine.runner().orElseThrow()).answered()).as("calls for 200 reads and a write").isLessThan(20);
	}

	/** With tier 1 RAM alone there's no inbox: every read is a call (slow on purpose). */
	@Test
	void withTier1RamEveryReadIsACall() {
		ram(1);
		boot(LOOKS);
		untilParked();
		assertThat(row(0)).isEqualTo("looked");
		assertThat(((LuaRunner) machine.runner().orElseThrow()).answered()).as("200 reads and a write").isEqualTo(201);
	}

	@Test
	void aWaitTheInboxCanAnswerIsFree() {
		ram(3);
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("id:redstone", card);
		TestBus.of(machine, devices);
		boot("""
			local busy = board.uptime() while board.uptime() < busy + 2 do end -- (both events come meanwhile)
			board.waitForInterrupt(nil, "id:redstone") -- cold: the server thread answers, and fills the inbox
			board.read("id:redstone", "events")
			board.waitForInterrupt(nil, "id:redstone") -- warm: answered on the computer's thread
			board.read("id:redstone", "events")
			board.invoke("console", "write", "done")
			while true do board.waitForInterrupt() end
			""");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		card.sense(0, 1);
		card.sense(0, 2);
		untilParked();
		assertThat(row(0)).isEqualTo("done");
		assertThat(runner.handedOver()).as("one wait and the write reached the server thread").isEqualTo(2);
	}

	@Test
	void aKeyTypedWhileTheProgramIsBusyIsNewsItsNextWaitSeesAtOnce() {
		ram(3);
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("id:redstone", card);
		TestBus.of(machine, devices);
		boot("""
			board.waitForInterrupt(nil, "console", "id:redstone") -- cold: the card's events into the inbox
			board.invoke("console", "write", "busy")
			local n = 0
			for i = 1, 5000000 do n = n + 1 end -- a key is typed meanwhile
			local ready = board.waitForInterrupt(nil, "console", "id:redstone") -- the inbox has the card's events, but the key is news
			board.invoke("console", "write", " " .. table.concat(ready.console, ",") .. " " .. table.concat(ready["id:redstone"], ","))
			while true do board.waitForInterrupt() end
			""");
		for (int i = 1; i <= 3; i++) {
			card.sense(0, i);
		}
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		settle(() -> row(0).equals("busy"));
		screen.press("k"); // the line rises: the board's interrupt status shows it at once
		long end = System.nanoTime() + 10_000_000_000L;
		while (runner.state() != Runner.State.WAITING && runner.queuedCalls() == 0) { // no server thread meanwhile: no tick, no turn
			assertThat(System.nanoTime()).isLessThan(end);
			Thread.onSpinWait();
		}
		assertThat(runner.state()).as("its wait went to the server thread, not answered from the inbox without the key").isEqualTo(Runner.State.WAITING);
		untilParked();
		assertThat(row(0)).isEqualTo("busy data events");
	}

	/** Reads a ring's packets (between head and tail) as the program would, moving head on. */
	private static final String READ_RING = """
		local function take(ring)
		  local got = {}
		  while ring.head < ring.tail do
		    local slot = ring.head % ring.size + 1
		    got[#got + 1] = ring[slot]
		    ring[slot] = false
		    ring.head = ring.head + 1
		  end
		  return got
		end
		""";

	@Test
	void aRingFillsAsTheDeviceSendsWithNoCall() {
		boot(READ_RING + """
			local ring = board.ring("console", "data", 4)
			local typed = ""
			while #typed < 3 do -- busy: no call, no wait; the firmware fills the ring as it resumes
			  typed = typed .. table.concat(take(ring))
			end
			board.invoke("console", "write", typed)
			while true do board.waitForInterrupt() end
			""");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		settle(() -> runner.state() == Runner.State.RUNNING && runner.queuedCalls() == 0);
		screen.press("a");
		screen.press("b");
		screen.press("c");
		untilParked();
		assertThat(row(0)).isEqualTo("abc");
		assertThat(runner.answered()).as("the bytes came with no call: only the ring's making and the write reached the server").isEqualTo(2);
	}

	@Test
	void aRingTakesOnlyWhatItHasRoomForAndTheDeviceKeepsTheRest() {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("id:redstone", card);
		TestBus.of(machine, devices);
		boot(READ_RING + """
			local ring = board.ring("id:redstone", "events", 2)
			local n = 0
			local busy = board.uptime() while board.uptime() < busy + 2 do end -- the events come meanwhile
			local first = ring.tail - ring.head -- full: no more than its room
			local got = #take(ring)
			while got < 5 do -- room again: the rest comes
			  for i = 1, 100000 do n = n + 1 end
			  got = got + #take(ring)
			end
			board.invoke("console", "write", first .. " " .. got)
			while true do board.waitForInterrupt() end
			""");
		settle(() -> machine.runner().map(runner -> runner.state() == Runner.State.RUNNING).orElse(false));
		for (int i = 1; i <= 5; i++) {
			card.sense(0, i);
		}
		untilParked();
		assertThat(row(0)).as("2 at first (its room), then all 5").isEqualTo("2 5");
		assertThat(com.payonel.modularcomputers.machine.Reads.event(card)).as("none left in the card, none lost").isNull();
	}

	/**
	 * A key still in the device at a save (a busy tick's server time ran out before it was pushed)
	 * reaches the ring after the restore. The restored program finishes the wait it was saved in
	 * first, before the firmware has told the host which sources have rings again; that wait's
	 * answer takes the key, and it must go to the ring, not the inbox, which a ring reader never
	 * reads (it was stranded there: found as a test that failed only alone, on a cold JVM).
	 */
	@Test
	void aKeyLeftInTheDeviceAtASaveReachesTheRingAfterTheRestore() {
		boot(READ_RING + """
			local ring = board.ring("console", "data", 8)
			board.waitForInterrupt(0.5) -- parked: saved here
			local typed = ""
			while #typed < 2 do
			  local n = 0
			  for i = 1, 100000 do n = n + 1 end
			  typed = typed .. table.concat(take(ring))
			end
			board.invoke("console", "write", typed)
			while true do board.waitForInterrupt() end
			""");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		long end = System.nanoTime() + 10_000_000_000L;
		while (runner.state() != Runner.State.WAITING) {
			assertThat(System.nanoTime()).isLessThan(end);
			Runnable task;
			while ((task = server.poll()) != null) {
				task.run();
			}
			Thread.onSpinWait();
		}
		byte[] saved = machine.persistProgram().orElseThrow();
		machine.unload();
		Terminal loaded = new Terminal(Resolution.DEFAULT);
		loaded.restore(Map.of("input", java.util.List.of("b"))); // typed, and not pushed before the save
		Machine again = reloaded(loaded);
		again.resumeProgram(saved);
		settle(again, () -> again.runner().map(r -> r.state() == Runner.State.RUNNING).orElse(false));
		loaded.press("c");
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		assertThat(again.board().virtualBus().console().screen().row(0).strip()).as("none lost, in order").isEqualTo("bc");
		again.pressPower();
	}

	@Test
	void whatsOnItsWayToARingIsSavedWithTheComputer() {
		typedAcrossASave(false);
	}

	/** Keys typed before the restored wait is answered (its host hasn't heard of the ring yet) come after those the save held. */
	@Test
	void whatsTypedRightAfterALoadComesAfterWhatTheSaveHeld() {
		typedAcrossASave(true);
	}

	/** "ab" on its way to a ring at a save, "cd" typed once it's loaded: before its first tick, or once its wait is over. */
	private void typedAcrossASave(boolean atOnce) {
		boot(READ_RING + """
			local ring = board.ring("console", "data", 8)
			board.waitForInterrupt(0.5) -- parked: what's typed meanwhile waits in the mailbox, not in the ring
			local typed = ""
			while #typed < 4 do
			  local n = 0
			  for i = 1, 100000 do n = n + 1 end
			  typed = typed .. table.concat(take(ring))
			end
			board.invoke("console", "write", typed)
			while true do board.waitForInterrupt() end
			""");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		long end = System.nanoTime() + 10_000_000_000L;
		while (runner.state() != Runner.State.WAITING) { // (no ticks: the wait's half second doesn't pass)
			assertThat(System.nanoTime()).isLessThan(end);
			Runnable task;
			while ((task = server.poll()) != null) {
				task.run();
			}
			Thread.onSpinWait();
		}
		screen.press("a");
		screen.press("b");
		assertThat(runner.mailboxed()).as("pushed, not delivered: the program is parked").isPositive();
		// Saved as the world is, the program then its devices' blocks, on the server thread: nothing comes in between.
		byte[] saved = machine.persistProgram().orElseThrow(); // the mailbox goes with it
		Map<String, Object> terminalSaved = screen.saved();
		machine.unload();
		Terminal loaded = new Terminal(Resolution.DEFAULT);
		loaded.restore(terminalSaved);
		Machine again = reloaded(loaded);
		again.resumeProgram(saved);
		if (!atOnce) {
			settle(again, () -> again.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false)); // (its wait asked again)
			settle(again, () -> again.runner().map(r -> r.state() == Runner.State.RUNNING).orElse(false)); // (and over)
		}
		loaded.press("c");
		loaded.press("d");
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		assertThat(again.board().virtualBus().console().screen().row(0).strip()).as("none lost, in order").isEqualTo("abcd");
		again.pressPower();
	}

	/** Plays the server thread for {@code ticks} ticks, pressing keys at the ticks given. */
	private void typeAt(int ticks, Map<Integer, String> keys) {
		for (int tick = 0; tick < ticks && machine.runner().isPresent(); tick++) {
			Runnable task;
			while ((task = server.poll()) != null) {
				task.run();
			}
			TestServer.awaitHost(machine);
			machine.tick();
			if (keys.containsKey(tick)) {
				screen.press(keys.get(tick));
			}
			try {
				Thread.sleep(2);
			} catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	@Test
	void newInputStopsABusyChildAndItsSchedulerHearsAtOnce() {
		boot(READ_RING + """
			local ring = board.ring("console", "data", 4)
			local child = coroutine.create(function() local n = 0 while true do n = n + 1 end end)
			board.addstop(child)
			coroutine.resume(child) -- busy forever: only a stop brings the scheduler back
			while ring.head == ring.tail do
			  debug.thaw(child) -- (the timer stops it too: on until the key's in the ring)
			end
			local typed = table.concat(take(ring))
			board.invoke("console", "write", tostring(debug.isfrozen(child)) .. " " .. typed)
			while true do board.waitForInterrupt() end
			""");
		typeAt(200, Map.of(10, "k"));
		untilParked();
		assertThat(row(0)).as("the child stopped where it was; the key in the ring").isEqualTo("true k");
	}

	@Test
	void aTrapStopsAtTheNearestStopAndItsThawGoesOn() {
		boot("""
			local child = coroutine.create(function()
			  local inner = coroutine.wrap(function()
			    board.trap() -- (inside a coroutine of the child's own: the whole chain stops)
			    return "back"
			  end)
			  return inner()
			end)
			board.addstop(child)
			local ok, value = coroutine.resume(child)
			local first = tostring(ok) .. " " .. tostring(value) .. " " .. tostring(debug.isfrozen(child))
			local again, result = debug.thaw(child)
			board.trap() -- no stop in the chain: returns at once
			board.invoke("console", "write", first .. " | " .. tostring(again) .. " " .. tostring(result))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).as("the resume returned as if frozen; the thaw ran on to the end").isEqualTo("true nil true | true back");
	}

	@Test
	void aSpentSliceStopsABusyChild() {
		boot("""
			local child = coroutine.create(function()
			  local n = 0
			  for i = 1, 3000000 do n = n + 1 end -- many slices
			  return n
			end)
			board.addstop(child)
			local stops = 0
			local ok, n = coroutine.resume(child)
			while debug.isfrozen(child) do
			  stops = stops + 1
			  ok, n = debug.thaw(child)
			end
			board.invoke("console", "write", (stops > 1 and "stopped" or "ran through") .. " " .. tostring(n))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).as("the timer: its scheduler got control back each slice").isEqualTo("stopped 3000000");
	}

	/** A slice that runs out with nothing to stop (a kernel's own code) is still heard of: once, however many ran out. */
	@Test
	void expiredSaysASliceRanOutSinceItWasLastAsked() {
		boot("""
			local said = {}
			local function ask() said[#said + 1] = tostring(board.expired()) end
			board.waitForInterrupt(0) -- (a new slice)
			board.expired()
			ask()
			for i = 1, 1000000 do end -- many slices, in no stop's coroutine
			ask()
			ask()
			local n = 0
			repeat board.trap() n = n + 1 until board.expired() -- (nothing but traps: it still comes)
			ask()
			board.invoke("console", "write", table.concat(said, " "))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("false true false false");
	}

	@Test
	void aStopIsntRepeatedUntilTheProgramHasTakenTheData() {
		boot(READ_RING + """
			local ring = board.ring("console", "data", 4)
			local child = coroutine.create(function()
			  local start = board.uptime()
			  while board.uptime() < start + 40 do board.time() end -- busy for 40 ticks (each call a new slice: the timer never stops it)
			end)
			board.addstop(child)
			local stops = 0
			local ok = coroutine.resume(child)
			while debug.isfrozen(child) do
			  stops = stops + 1 -- (the data isn't taken: the next key isn't news)
			  debug.thaw(child)
			end
			board.invoke("console", "write", stops .. " " .. (ring.tail - ring.head))
			while true do board.waitForInterrupt() end
			""");
		typeAt(400, Map.of(5, "a", 20, "b"));
		untilParked();
		assertThat(row(0)).as("one stop; both keys came").isEqualTo("1 2");
	}

	@Test
	void withOnlyTier1RamTheresNoInboxAndEachReadIsACall() {
		ram(1);
		boot(TYPED);
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		screen.press("a");
		screen.press("b");
		screen.press("c");
		untilParked();
		assertThat(row(0)).isEqualTo("abc");
		assertThat(runner.answered()).as("the read went to the device (taking every byte), and the write").isEqualTo(2);
	}

	@Test
	void eachDeviceHasItsOwnRoomInTheInbox() {
		ram(2); // 2 a device
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("id:redstone", card);
		TestBus.of(machine, devices);
		boot("""
			local busy = board.uptime() while board.uptime() < busy + 2 do end -- (the keys and events come meanwhile)
			board.waitForInterrupt(nil, "console", "id:redstone") -- cold: every key in one read, and 2 events
			board.invoke("console", "write", "waited")
			board.waitForInterrupt(1000)
			""");
		for (int i = 1; i <= 5; i++) {
			screen.press("k" + i);
			card.sense(0, i);
		}
		settle(() -> row(0).equals("waited"));
		int events = 0;
		while (com.payonel.modularcomputers.machine.Reads.event(card) != null) {
			events++;
		}
		assertThat(events).as("the card keeps what its full queue had no room for").isEqualTo(3);
		assertThat(com.payonel.modularcomputers.machine.Reads.waiting(screen)).as("the keys went in one read: a packet of the console's room").isFalse();
	}

	@Test
	void theInboxIsSavedWithTheComputerAndTheDevicesKeepTheRest() {
		ram(2);
		boot("""
			board.waitForInterrupt(nil, "console") -- takes what's typed by then
			board.invoke("console", "write", "busy")
			local from = board.uptime()
			while board.uptime() < from + 100 do end -- busy for ticks (the test's, however slow the host), and saved meanwhile
			local keys = ""
			while #keys < 4 do
			  board.waitForInterrupt(nil, "console")
			  local _, bytes = board.read("console", "data")
			  keys = keys .. (bytes or "")
			end
			board.invoke("console", "write", keys)
			while true do board.waitForInterrupt() end
			""");
		for (String key : new String[] {"a", "b", "c", "d"}) {
			screen.press(key);
		}
		settle(() -> row(0).equals("busy"));
		// Saved as the world is: the program (its inbox), then the terminal's block (what came after).
		byte[] saved = machine.persistProgram().orElseThrow();
		Map<String, Object> terminalSaved = screen.saved();
		machine.unload();
		assertThat(screen.saved()).as("its program is saved, not gone: the live terminal keeps what it held for it").isEqualTo(terminalSaved);
		Terminal loaded = new Terminal(Resolution.DEFAULT);
		loaded.restore(terminalSaved); // its block loads
		Machine again = reloaded(loaded);
		again.resumeProgram(saved); // goes on: what its devices kept for it stays
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		assertThat(again.board().virtualBus().console().screen().row(0).strip()).as("none lost, in order").isEqualTo("abcd");
		again.pressPower();
	}

	@Test
	void anErrorAbortsWithItsMessage() {
		boot("local x = nil\nx.y = 1\n");
		settle(machine::isAborted);
		assertThat(machine.lastShutdown().message()).startsWith(Cpu.CRASHED + "eeprom:2:");
	}

	@Test
	void fallingOffTheEndAborts() {
		boot("local x = 1\n");
		settle(machine::isAborted);
		assertThat(machine.lastShutdown().message()).isEqualTo(Cpu.RETURNED);
	}

	@Test
	void textThatIsntLuaAbortsWithLuasMessage() {
		boot("This is not a Lua program.\n");
		settle(machine::isAborted);
		assertThat(machine.lastShutdown().message()).startsWith(Cpu.EEPROM + "eeprom:");
	}

	@Test
	void theFirmwareReadsWhyItLastStopped() {
		boot("local x = nil\nx.y = 1\n");
		settle(machine::isAborted);
		boot("""
			local last = board.lastShutdown()
			board.invoke("console", "write", last.cause .. "|" .. last.message:sub(1, 22))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("crashed|" + (Cpu.CRASHED + "eeprom:2:").substring(0, 22));
	}

	@Test
	void noFilesOrProcessesOfTheServer() {
		boot("""
			board.invoke("console", "write", tostring(io) .. tostring(os) .. tostring(require) .. tostring(dofile) .. tostring(print))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("nilnilnilnilnil");
	}

	/** A program that only makes calls answered without the server still comes to safe points: it's saved, and preempted. */
	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(strings = {
		"board.uptime()", "board.trap()", "board.removestop(co)", "board.addstop(co)"})
	void aSaveComesWhileAProgramOnlyMakesCallsTheServerNeverSees(String call) throws Exception {
		boot("local co = coroutine.create(print or type) board.invoke('console', 'write', 'up') while true do " + call + " end");
		settle(() -> row(0).equals("up"));
		java.util.concurrent.CompletableFuture<java.util.Optional<byte[]>> save = java.util.concurrent.CompletableFuture.supplyAsync(machine::persistProgram);
		assertThat(save.get(10, java.util.concurrent.TimeUnit.SECONDS)).as("saved at its next slice").isPresent();
	}

	// ---- a program's debug hooks (board calls are the host's functions, the firmware's work on its own coroutine) ----

	/** Asks a hook's every event inside a call for an error: the call is made whole or not at all, and its answer comes. */
	@Test
	void aHookCantStopABoardCallPartway() {
		Counter counter = new Counter();
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", screen);
		devices.put("id:counter", counter);
		TestBus.of(machine, devices);
		boot("""
			local firmware, wrong, made = 0, 0, 0
			for k = 1, 40 do
			  local event, on = 0, false
			  debug.sethook(function()
			    if not on then return end
			    if debug.traceback("", 2):find("machine:", 1, true) then firmware = firmware + 1 end
			    event = event + 1
			    if event == k then on = false error("injected", 0) end
			  end, "crl", 1)
			  local answered -- (its hits, once the call's answer reached the program)
			  pcall(function() on = true local _, n = board.invoke("id:counter", "hit") answered = n on = false end)
			  on = false
			  debug.sethook()
			  local _, now = board.invoke("id:counter", "hit")
			  if answered then made = made + 1 end
			  if answered and answered ~= now - 1 then wrong = wrong + 1 end
			end
			board.invoke("console", "write", "firmware " .. firmware .. " wrong " .. wrong .. " some made " .. tostring(made > 0))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).as("no event in the firmware's code").isEqualTo("firmware 0 wrong 0 some made true");
	}

	@Test
	void aHookNeverGetsTheFirmwaresReserve() {
		ram(1);
		boot("""
			local co = coroutine.create(function() end)
			local hold, n = table.create(512), 0
			while pcall(function() n = n + 1 hold[n] = string.rep("x", 4096) end) do end
			for i = 1, 3 do hold[#hold] = nil end -- 12K to work in
			collectgarbage()
			local on, events, fits, after = false, 0, 0, 0
			local function big() local ok = pcall(string.rep, "y", 20000) collectgarbage() return ok end
			for _, call in ipairs({function() board.addstop(co) end, function() board.uptime() end, function() board.list() end}) do
			  for k = 1, 20 do
			    local event = 0
			    debug.sethook(function()
			      if not on then return end
			      event = event + 1
			      events = events + 1
			      if big() then fits = fits + 1 end
			      if event == k then on = false error("injected", 0) end
			    end, "", 1)
			    pcall(function() on = true call() on = false end)
			    on = false
			    debug.sethook()
			    if big() then after = after + 1 end -- (left on by the error)
			  end
			end
			hold = nil
			collectgarbage()
			board.invoke("console", "write", "events " .. tostring(events > 0) .. " fits " .. fits .. " after " .. after)
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("events true fits 0 after 0");
	}

	@Test
	void aHookThatNeverReturnsIsPreemptedAndSaved() {
		boot("""
			board.invoke("console", "write", "up")
			debug.sethook(function() while true do end end, "", 1)
			local x = 1
			x = x + 1
			""");
		settle(() -> row(0).equals("up"));
		byte[] saved = machine.persistProgram().orElseThrow();
		machine.pressPower();
		Machine again = reloaded(new Terminal(Resolution.DEFAULT));
		again.resumeProgram(saved);
		assertThat(again.persistProgram()).as("restored in its hook, and saved there again").isPresent();
		again.pressPower();
	}

	/** Counts every kind of event, its hook longer than a slice now and then and making board calls. */
	private static final String HOOKED = """
		local events, calls, sum = 0, 0, 0
		local co = coroutine.create(function()
		  local s = 0
		  local function add(a, b)
		    return a + b
		  end
		  for i = 1, 3000 do
		    s = add(s, i)
		  end
		  return s
		end)
		debug.sethook(co, function(event, line)
		  events = events + 1
		  local k = 0
		  for j = 1, 60 do k = k + j end
		  sum = sum + k + (line or 0) + #event
		  if events % 2000 == 0 then calls = calls + 1 board.invoke("console", "write", ".") end
		end, "crl", 7)
		local _, s = coroutine.resume(co)
		local hook, mask, count = debug.gethook(co)
		board.invoke("console", "write", "\\r\\n" .. s .. " " .. events .. " " .. calls .. " " .. sum)
		board.invoke("console", "write", "\\r\\n" .. type(hook) .. " " .. mask .. " " .. count)
		while true do board.waitForInterrupt() end
		""";

	@Test
	void aProgramSavedWithAHookSetSeesTheSameEvents() {
		boot(HOOKED);
		untilParked();
		String straight = row(1) + "/" + row(2);
		assertThat(straight).startsWith("4501500 ").endsWith("/function crl 7");
		machine.pressPower();
		boot(HOOKED);
		settle(() -> row(0).length() >= 5 && row(1).isEmpty());
		byte[] saved = machine.persistProgram().orElseThrow();
		machine.pressPower();
		Terminal screen2 = new Terminal(Resolution.DEFAULT);
		Machine again = reloaded(screen2);
		again.resumeProgram(saved);
		settle(again, () -> com.payonel.modularcomputers.machine.Parked.parked(again));
		var console = again.board().virtualBus().console().screen();
		String text = "";
		for (int row = 0; row < 4; row++) {
			text += console.row(row).strip() + "/";
		}
		assertThat(text).as("as if it had never been saved").contains(straight);
		again.pressPower();
	}

	@Test
	void aBoardCallsWrongArgumentsAreTheProgramsErrors() {
		boot("""
			local function why(...) local _, e = pcall(...) return tostring(e) end
			local out = {
			  why(function() board.addstop(1) end),
			  why(function() board.ring("x", "data", 0) end),
			  why(function() board.waitForInterrupt("x") end),
			  why(function() board.removestop() end),
			  why(function() board.invoke("x", "y", table.unpack({}, 1, 100000)) end),
			}
			for i = 1, #out do board.invoke("console", "write", out[i]:gsub("bad argument", "bad") .. "\\r\\n") end
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("eeprom:3: bad #1 to 'addstop' (coroutine expected,");
		assertThat(row(1)).startsWith("got number)");
		assertThat(row(2)).startsWith("eeprom:4: bad #3 to 'ring' (an integer");
		assertThat(machine.isPowered()).as("a call with too many arguments is an error, not the firmware's end").isTrue();
		assertThat(screenText()).contains("eeprom:5: bad #1 to 'waitForInterrupt'").contains("eeprom:6: bad #1 to 'removestop'").contains("eeprom:7: too many arguments");
	}

	private String screenText() {
		StringBuilder text = new StringBuilder();
		for (int row = 0; row < 16; row++) {
			text.append(row(row)).append('\n');
		}
		return text.toString();
	}

	@Test
	void aRingIsTheProgramsMemory() {
		ram(1);
		boot("""
			local hold, n = table.create(512), 0
			while pcall(function() n = n + 1 hold[n] = string.rep("x", 4096) end) do end
			for i = 1, 2 do hold[#hold] = nil end -- 8K: less than the ring's 16K, which the firmware's reserve would hold
			collectgarbage()
			local ok, err = pcall(board.ring, "console", "data", 1024)
			hold = nil
			collectgarbage()
			board.invoke("console", "write", tostring(ok) .. " " .. tostring(err) .. " " .. tostring((pcall(board.ring, "console", "data", 1024))))
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("false not enough memory true");
	}

	/** The firmware serves a call with no budget: a program's metamethod run there would never be stopped. */
	@Test
	void aBoardCallNeverRunsAProgramsMetamethods() {
		boot("""
			local ran = 0
			local function forever() ran = ran + 1 while true do end end
			local meta = {}
			for _, name in ipairs({"__index", "__newindex", "__call", "__eq", "__lt", "__le", "__len", "__concat", "__tostring",
			  "__name", "__pairs", "__add", "__mul", "__unm", "__close"}) do meta[name] = forever end
			local function evil() return setmetatable({}, meta) end
			getmetatable("").__index = forever -- (strings' too: the firmware shares them)
			local names = {}
			for name in pairs(board) do names[#names + 1] = name end
			for _, name in ipairs(names) do
			  if name ~= "poweroff" and name ~= "reboot" then
			    pcall(board[name], evil(), evil(), evil())
			    if name ~= "waitForInterrupt" then pcall(board[name], "console", evil(), evil()) end
			  end
			end
			pcall(board.waitForInterrupt, 0, evil(), evil())
			board.invoke("console", "write", "ran " .. ran)
			while true do board.waitForInterrupt() end
			""");
		untilParked();
		assertThat(row(0)).isEqualTo("ran 0");
	}
}
