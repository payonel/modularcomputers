package com.payonel.modularcomputers.machine;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.console.ConsoleSplitter;
import com.payonel.modularcomputers.device.Disk;
import com.payonel.modularcomputers.device.DiskTier;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Board;
import com.payonel.modularcomputers.runtime.Result;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * The console's group: every terminal is in it until a program unbinds one. There's one console
 * buffer and no graphics card, so a terminal that leaves the bus loses what it showed, and one
 * that joins (new, or plugged back in) is in the group and gets the console drawn on it. Keys
 * typed at a terminal in the group go to the console; at an unbound one, to the terminal alone.
 */
class ConsoleGroupTest {
	private final Terminal builtIn = new Terminal(Resolution.DEFAULT);
	private final Terminal first = new Terminal(Resolution.DEFAULT);
	private final Terminal second = new Terminal(Resolution.DEFAULT);
	private final Disk disk = new Disk(DiskTier.TIER_1);
	private final Machine machine = new Machine(new Motherboard(Hardware.computer(), new Bus()));
	private final List<Object> seen = new ArrayList<>();

	private final TestBus bus;
	/** Where the built-in terminal is: a case's own screen is in an expansion slot. */
	private static final String BUILT_IN = Motherboard.exp(0);

	ConsoleGroupTest() {
		machine.board().setCpu(new Cpu(CpuTier.TIER_3));
		bus = new TestBus(machine);
		bus.plug(BUILT_IN, builtIn);
		bus.disk(disk);
		plug(Map.of("id:first", first, "id:second", second));
	}

	/** These external terminals, cabled (in name order), with the built-in terminal and a disk. */
	private void plug(Map<String, Terminal> external) {
		bus.cabled(new TreeMap<>(external));
	}

	private ConsoleSplitter console() {
		return machine.board().virtualBus().console();
	}

	/** Runs a program until it parks. */
	private void boot(Program program) {
		machine.board().setEeprom(new Eeprom(program));
		machine.pressPower();
		for (int i = 0; i < 5 && !Parked.parked(machine); i++) {
			machine.tick();
		}
		assertThat(Parked.parked(machine)).as("parked").isTrue();
	}

	/** Greets on the console, then takes every terminal for itself and labels it, then halts. */
	private void bootLabellingScreens() {
		boot(board -> {
			board.invoke("console", "write", "hello world\n");
			int screen = 0;
			for (Board.DeviceInfo device : board.list()) {
				if ("terminal".equals(device.type())) {
					seen.add(board.invoke("console", "unbind", device.address()).first());
					board.invoke(device.address(), "write", "\u001B[2J\u001B[Hscreen " + screen++);
				}
			}
			seen.add(board.invoke("console", "terminals").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
	}

	private static Arguments address(String address) {
		return new Arguments(List.<Object>of(address));
	}

	private static String top(Terminal terminal) {
		return terminal.buffer().row(0).strip();
	}

	@Test
	void everyTerminalIsInTheGroupByDefault() {
		boot(board -> {
			seen.add(board.invoke("console", "terminals").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(seen).containsExactly(List.of(BUILT_IN, "id:first", "id:second"));
	}

	@Test
	void unboundTerminalsKeepWhatTheProgramWroteOnThem() {
		bootLabellingScreens();
		assertThat(seen).containsExactly(true, true, true, List.of());
		assertThat(List.of(top(builtIn), top(first), top(second))).containsExactly("screen 0", "screen 1", "screen 2");
		assertThat(console().screen().row(0).strip()).as("the console's own copy").isEqualTo("hello world");
	}

	@Test
	void consoleOutputSkipsUnboundTerminals() {
		bootLabellingScreens();
		console().write("more");
		assertThat(first.buffer().row(1).strip()).isEmpty();
		assertThat(console().screen().row(1).strip()).isEqualTo("more");
	}

	@Test
	void aTerminalPluggedBackInIsNewAndGetsTheConsoleBack() {
		bootLabellingScreens();
		plug(Map.of("id:second", second)); // first's cable is cut
		assertThat(top(first)).as("no graphics card: it lost what it showed").isEmpty();
		plug(Map.of("id:first", first, "id:second", second));
		assertThat(top(first)).isEqualTo("hello world");
		assertThat(console().isBound("id:first")).isTrue();
		assertThat(top(second)).as("still the program's").isEqualTo("screen 2");
		assertThat(console().isBound("id:second")).isFalse();
	}

	@Test
	void aNewTerminalJoinsTheGroupAndShowsTheConsole() {
		bootLabellingScreens();
		Terminal third = new Terminal(Resolution.DEFAULT);
		plug(Map.of("id:first", first, "id:second", second, "id:third", third));
		assertThat(top(third)).isEqualTo("hello world");
		assertThat(List.of(top(builtIn), top(first), top(second))).containsExactly("screen 0", "screen 1", "screen 2");
	}

	@Test
	void bindingATerminalBackRedrawsTheConsoleOnIt() {
		bootLabellingScreens();
		Result bound = console().bind(address("id:second"));
		assertThat(bound.failed()).isFalse();
		assertThat(top(second)).isEqualTo("hello world");
		assertThat(top(first)).isEqualTo("screen 1");
	}

	@Test
	void onlyTerminalsOnTheBusCanBeUnbound() {
		var refused = console().unbind(address("sata:0")).failure();
		assertThat(java.util.List.of(refused.why(), refused.get("argument"), refused.get("expected"))).isEqualTo(java.util.List.of("bad_argument", 1L, "terminal"));
		assertThat(console().unbind(address("id:gone")).failed()).isTrue();
		assertThat(console().unbind(address("id:first")).failed()).isFalse();
		assertThat(console().isBound("id:first")).isFalse();
	}

	@Test
	void powerOffPutsEveryTerminalBackInTheGroup() {
		bootLabellingScreens();
		machine.pressPower();
		assertThat(List.of(BUILT_IN, "id:first", "id:second")).allMatch(console()::isBound);
	}

	@Test
	void keysAtTerminalsInTheGroupReachTheConsoleMergedAndRaiseItsInterruptAndTheirOwn() {
		List<Object> keys = new ArrayList<>();
		machine.board().setEeprom(new Eeprom(board -> {
			keys.add(Reads.woke(board.waitForInterrupt(60, "console", "id:first", "id:second")));
			keys.add(board.read("console", "data").first());
			keys.add(Reads.woke(board.waitForInterrupt(60, "console", "id:first", "id:second")));
			keys.add(board.read("console", "data").first());
			keys.add(board.read("console", "data").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		}));
		first.press("x"); // typed before power-on: dropped (no program runs to take it)
		machine.pressPower();
		first.press("a"); // each wakes the waiting program at once
		second.press("b");
		machine.tick();
		assertThat(keys).containsExactly(Map.of("console", List.of("data"), "id:first", List.of("data")), "a",
			Map.of("console", List.of("data"), "id:second", List.of("data")), "b", null);
	}

	@Test
	void aTerminalInTheGroupCanBeReadDirectlyRacingTheConsole() {
		List<Object> keys = new ArrayList<>();
		machine.board().setEeprom(new Eeprom(board -> {
			board.waitForInterrupt(60, "console");
			keys.add(board.read("console", "data").first()); // the console takes the first key
			board.waitForInterrupt(60, "id:first");
			keys.add(board.read("id:first", "data").first()); // the terminal's own read the second
			keys.add(board.read("console", "data").first()); // so the console finds nothing left
			com.payonel.modularcomputers.machine.Program.park(board);
		}));
		machine.pressPower();
		first.press("a");
		first.press("b");
		machine.tick();
		assertThat(keys).containsExactly("a", "b", null);
	}

	@Test
	void waitingOnTheConsoleIgnoresKeysAtAnUnboundTerminal() {
		List<Object> seen = new ArrayList<>();
		machine.board().setEeprom(new Eeprom(board -> {
			board.invoke("console", "unbind", "id:second");
			seen.add(Reads.woke(board.waitForInterrupt(60, "console")));
			seen.add(board.read("console", "data").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		}));
		machine.pressPower();
		second.press("ignored"); // its own interrupt is on, but nobody waits on it
		machine.tick();
		machine.tick();
		assertThat(seen).as("still waiting").isEmpty();
		first.press("a");
		machine.tick();
		assertThat(seen).containsExactly(Map.of("console", List.of("data")), "a");
	}

	@Test
	void aKeyWakesAWaitingProgramAtOnceAndItsOutputIsFlushed() {
		int[] flushes = {0};
		first.setFlusher(() -> flushes[0]++);
		machine.board().setEeprom(new Eeprom(board -> {
			board.list();
			while (true) {
				board.waitForInterrupt(3600, "console");
				Object key;
				while ((key = board.read("console", "data").first()) != null) {
					board.invoke("console", "write", key.toString());
				}
			}
		}));
		machine.pressPower();
		int before = flushes[0];
		first.press("a"); // no tick in between: the interrupt line wakes it
		assertThat(top(first)).isEqualTo("a");
		assertThat(flushes[0]).as("pushed to players right away").isGreaterThan(before);
	}

	@Test
	void wakingOftenBuysNoMoreThanATicksCalls() {
		int[] calls = {0};
		machine.board().setEeprom(new Eeprom(board -> {
			board.list();
			while (true) {
				board.waitForInterrupt(3600, "console");
				for (int i = 0; i < 15; i++) {
					calls[0]++;
					board.read("console", "data");
				}
			}
		}));
		machine.pressPower();
		machine.tick();
		first.press("a");
		first.press("b");
		first.press("c");
		assertThat(calls[0]).as("20 calls this tick, however many wakes").isLessThanOrEqualTo(Machine.DEFAULT_CALLS_PER_TICK);
		machine.tick();
		assertThat(calls[0]).as("the next tick carries on").isGreaterThan(Machine.DEFAULT_CALLS_PER_TICK - 2);
	}

	@Test
	void anUnboundTerminalsKeysAreItsOwn() {
		List<Object> keys = new ArrayList<>();
		machine.board().setEeprom(new Eeprom(board -> {
			board.invoke("console", "unbind", "id:second");
			keys.add(Reads.woke(board.waitForInterrupt(60, "console", "id:second")));
			keys.add(board.read("console", "data").first());
			keys.add(board.read("id:second", "data").first());
			com.payonel.modularcomputers.machine.Program.park(board);
		}));
		machine.pressPower();
		machine.tick();
		second.press("z");
		machine.tick();
		assertThat(keys).containsExactly(Map.of("id:second", List.of("data")), null, "z");
	}

	// ---- the terminals its EEPROM's NVRAM lists (UEFI's ConOut) -------------------------------

	private static final String WALL = "id:0f4c2a10-7b3e-4d9a-9e1f-2c5b8a6d3e71";
	private static final String DESK = "id:5a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d";

	/** Powers it on with a chip listing these terminals, greeting on the console. */
	private Eeprom bootListing(Object... terminals) {
		Eeprom chip = new Eeprom(board -> {
			board.invoke("console", "write", "hello world\n");
			com.payonel.modularcomputers.machine.Program.park(board);
		});
		assertThat(chip.setConsole(new Arguments(List.of(terminals))).failed()).isFalse();
		machine.board().setEeprom(chip);
		machine.pressPower();
		for (int i = 0; i < 5 && !Parked.parked(machine); i++) {
			machine.tick();
		}
		return chip;
	}

	private List<String> shown() {
		return List.of(top(builtIn), top(first), top(second));
	}

	@Test
	void theConsoleUsesOnlyTheTerminalsTheChipListsByTheirIds() {
		Terminal small = new Terminal(new Resolution(20, 5));
		plug(Map.of(WALL, first, DESK, small));
		bootListing(WALL);
		assertThat(top(first)).isEqualTo("hello world");
		assertThat(top(builtIn)).isEmpty();
		assertThat(small.buffer().isBlank()).isTrue();
		assertThat(console().size()).as("a screen that isn't listed doesn't make it smaller").isEqualTo(Resolution.DEFAULT);
		assertThat(console().queues().getFirst().used()).isZero();
		small.press("x");
		assertThat(console().queues().getFirst().used()).as("nor are its keys the console's").isZero();
		first.press("y");
		assertThat(console().queues().getFirst().used()).isEqualTo(1);
	}

	@Test
	void aScreenInASlotIsListedByItsIdToo() {
		plug(Map.of(WALL, first, DESK, second));
		bootListing(machine.board().bus().id(BUILT_IN), DESK);
		assertThat(shown()).containsExactly("hello world", "", "hello world");
	}

	@Test
	void aTerminalLeftOutIsItsOwnLargestSize() {
		Terminal small = new Terminal(new Resolution(20, 5));
		Terminal big = new Terminal(new Resolution(90, 30));
		plug(Map.of(WALL, small, DESK, big));
		bootListing(WALL, machine.board().bus().id(BUILT_IN));
		assertThat(console().size()).isEqualTo(new Resolution(20, 5));
		assertThat(big.buffer().resolution()).isEqualTo(new Resolution(90, 30));
	}

	@Test
	void withNoneOfThemThereItUsesEveryTerminalTillOneIsBack() {
		plug(Map.of(WALL, first, DESK, second));
		bootListing(WALL);
		assertThat(shown()).containsExactly("", "hello world", "");
		plug(Map.of(DESK, second)); // the listed one's cable is cut
		assertThat(List.of(top(builtIn), top(second))).as("drawn on those there").containsExactly("hello world", "hello world");
		plug(Map.of(WALL, first, DESK, second));
		assertThat(top(first)).isEqualTo("hello world");
		console().write("\u001B[H\u001B[2Kback");
		assertThat(shown()).as("the others are let go, what was on them stays").containsExactly("hello world", "back", "hello world");
	}

	@Test
	void withNoneOfThemThereAtPowerOnItUsesEveryTerminal() {
		plug(Map.of(DESK, second));
		bootListing(WALL);
		assertThat(List.of(top(builtIn), top(second))).containsExactly("hello world", "hello world");
	}

	@Test
	void aNewTerminalDoesntJoinAConsoleWithAList() {
		plug(Map.of(WALL, first));
		bootListing(WALL);
		plug(Map.of(WALL, first, DESK, second));
		assertThat(top(second)).isEmpty();
	}

	@Test
	void bindAndUnbindChangeTheGroupTillThePowerGoes() {
		plug(Map.of(WALL, first, DESK, second));
		bootListing(WALL);
		assertThat(console().bind(address(DESK)).failed()).isFalse();
		assertThat(console().unbind(address(WALL)).failed()).isFalse();
		assertThat(top(second)).isEqualTo("hello world");
		assertThat(console().terminals(new Arguments(List.of())).first()).isEqualTo(List.of(DESK));
		machine.pressPower();
		machine.pressPower();
		machine.tick();
		assertThat(console().terminals(new Arguments(List.of())).first()).as("the chip's list again").isEqualTo(List.of(WALL));
	}

	@Test
	void theListIsReadAtPowerOnAndNoneIsEveryTerminal() {
		plug(Map.of(WALL, first, DESK, second));
		Eeprom chip = bootListing(WALL);
		chip.setConsole(new Arguments(List.of()));
		assertThat(chip.getConsole(new Arguments(List.of())).first()).isEqualTo(List.of());
		assertThat(console().terminals(new Arguments(List.of())).first()).as("as it was till the power goes").isEqualTo(List.of(WALL));
		machine.pressPower();
		machine.pressPower();
		machine.tick();
		assertThat(shown()).containsOnly("hello world");
	}

	/** A save isn't a power cut: the list read at power-on, and what programs bound and unbound, go on after a load. */
	@Test
	void itsGroupAndSizeGoOnAfterALoad() {
		plug(Map.of(WALL, first, DESK, second));
		bootListing(WALL);
		console().bind(address(DESK));
		console().unbind(address(WALL));
		console().write("\u001B[8;10;30t");
		Map<String, Object> saved = console().saved();
		com.payonel.modularcomputers.bus.BusHolds.releaseAll(machine.board());

		Machine again = new Machine(new Motherboard(Hardware.computer(), new Bus()));
		again.board().setCpu(new Cpu(CpuTier.TIER_3));
		TestBus loaded = new TestBus(again);
		ConsoleSplitter console = again.board().virtualBus().console();
		loaded.plug(BUILT_IN, builtIn);
		console.restored(saved);
		loaded.plug(BUILT_IN, builtIn); // (its bus laid out again before its cables are looked along)
		Map<String, Terminal> cabled = new TreeMap<>(Map.of(WALL, first, DESK, second));
		loaded.cabled(cabled);
		console.resumed();
		assertThat(console.terminals(new Arguments(List.of())).first()).isEqualTo(List.of(DESK));
		assertThat(console.size()).isEqualTo(new Resolution(30, 10));
	}

	/** A screen off the bus and back while its computer is loading (its part's hold let go of late) has lost what it showed: it's drawn on again. */
	@Test
	void aScreenThatLeavesAndIsBackDuringALoadIsDrawnOnAgain() {
		bootListing();
		Map<String, Object> saved = console().saved();
		console().restored(saved);
		bus.unplug(BUILT_IN);
		assertThat(top(builtIn)).isEmpty();
		bus.plug(BUILT_IN, builtIn);
		assertThat(console().resumed()).containsExactly(builtIn);
	}

	/** Its size is kept: a smaller screen makes it smaller only while it's there, and with none there it waits as it is. */
	@Test
	void aSmallerTerminalMakesItSmallerOnlyWhileItsThere() {
		plug(Map.of(WALL, first));
		bootListing();
		Terminal small = new Terminal(new Resolution(20, 5));
		plug(Map.of(WALL, first, DESK, small));
		assertThat(console().size()).isEqualTo(new Resolution(20, 5));
		plug(Map.of(WALL, first));
		assertThat(console().size()).isEqualTo(Resolution.DEFAULT);
		assertThat(first.buffer().resolution()).isEqualTo(Resolution.DEFAULT);
	}

	/** The console's size is chosen at power-on, from the screens there then, whatever was there while it was off. */
	@Test
	void itsSizeIsChosenAtPowerOn() {
		Terminal small = new Terminal(new Resolution(20, 5));
		Terminal big = new Terminal(new Resolution(90, 30));
		bus.unplug(BUILT_IN);
		plug(Map.of(DESK, small));
		plug(Map.of());
		plug(Map.of(WALL, big));
		bootListing();
		assertThat(console().size()).isEqualTo(new Resolution(90, 30));
		plug(Map.of()); // its one screen gone (its chunk unloaded, say)
		console().write("\u001B[25;1Hlow");
		plug(Map.of(WALL, big));
		assertThat(big.buffer().resolution()).isEqualTo(new Resolution(90, 30));
		assertThat(big.buffer().row(24).strip()).isEqualTo("low");
	}
}
