package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.device.Disk;
import com.payonel.modularcomputers.device.DiskTier;
import com.payonel.modularcomputers.device.RedstoneCard;
import com.payonel.modularcomputers.machine.Eeprom;
import com.payonel.modularcomputers.machine.LuaScripts;
import com.payonel.modularcomputers.machine.Machine;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.TestBus;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

/**
 * The manual's own-OS tutorials (docs/examples/os-*): each OS on a disk with nothing else, booted
 * by the factory EEPROM's bootloader, as a player would put it there. They check what each does
 * (the computer off, files on its disk, a redstone face), with keys typed as a player types them.
 */
class OwnOsExamplesTest extends McosHarness {
	/** Boots a disk holding only this /init.lua (and the files a test puts there first). */
	private void bootOwn(String init) {
		file("init.lua", init);
		devices.put("sata:0", new Disk(DiskTier.TIER_1, root()));
		Eeprom eeprom = new Eeprom(LuaScripts.read("eeprom/boot"));
		devices.put("eeprom", eeprom);
		TestBus.of(machine, devices);
		machine.board().setEeprom(eeprom);
		assertThat(machine.pressPower()).isEqualTo(Machine.PowerPress.ON);
	}

	/** Until the OS waits for keys (still running). */
	private void untilWaiting() {
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		settle(() -> machine.runner().isEmpty() || (!screen.hasKeys() && runner.state() == Runner.State.WAITING));
		assertThat(machine.runner()).as(() -> "still running; the screen:\n" + screen()).isPresent();
	}

	@Test
	void theHelloOsSaysHelloAndTurnsTheComputerOff() {
		bootOwn(example("os-hello"));
		untilOff();
	}

	@Test
	void theEchoOsReadsLinesWithBackspaceAndArrowsAndTurnsOffAtOff() {
		bootOwn(example("os-echo"));
		untilWaiting();
		type("hello\r");
		untilWaiting();
		type("ofx\u007Ff"); // (a typo, rubbed out)
		type("\u001B[A\u001B[D"); // (arrow keys: skipped)
		type("\r");
		untilOff();
	}

	@Test
	void theShellOsSavesFilesCallsMethodsRunsProgramsAndTurnsOff() throws Exception {
		RedstoneCard card = new RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		file("blink.lua", example("os-blink"));
		bootOwn(example("os-shell"));
		untilWaiting();
		type("sv\u007Fave /note.txt hello  world\r"); // (the text as typed, its spaces kept)
		untilFile(root().resolve("note.txt"), "hello  world\n");
		untilWaiting();
		type("call redstone set {north = {powered = 7}}\r");
		settle(() -> card.output(0) == 7);
		untilWaiting();
		// A program from the disk: it blinks the face twice, then saves a file through the shell's own commands.
		type("call redstone set {north = {powered = 0}}\r");
		settle(() -> card.output(0) == 0);
		untilWaiting();
		type("run /blink.lua 2\r");
		settle(() -> card.output(0) == 15);
		settle(() -> card.output(0) == 0);
		untilWaiting();
		type("nosuch\r"); // (no such command: the shell goes on)
		untilWaiting();
		type("cat /missing\r");
		untilWaiting();
		type("methods redstone\r");
		untilWaiting();
		type("devices\r");
		untilWaiting();
		type("ls /\r");
		untilWaiting();
		type("call redstone set {north = {powered = 3}}\r"); // (its result waits in the card)
		settle(() -> card.output(0) == 3);
		untilWaiting();
		type("wait 0.1\r");
		untilWaiting();
		type("queues redstone\r");
		untilWaiting();
		type("read redstone actions\r"); // (its oldest result, taken)
		untilWaiting();
		type("read redstone nosuch\r"); // (no such queue: it says so, and the shell goes on)
		untilWaiting();
		type("uptime\r");
		untilWaiting();
		type("help\r");
		untilWaiting();
		assertThat(Files.readString(root().resolve("note.txt"))).isEqualTo("hello  world\n");
		type("off\r");
		untilOff();
	}

	/** The tiny kernel: two programs at once, one blinking a lamp while the other waits for a line. */
	@Test
	void theTinyKernelRunsTwoProgramsAtOnceAndTurnsOffWhenBothHaveEnded() {
		RedstoneCard card = new RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		file("main.lua", example("os-kernel-main"));
		file("blink.lua", example("os-kernel-blink"));
		bootOwn(example("os-kernel"));
		settle(() -> card.output(0) == 15);
		type("helo\u007F\u007Flo\r");
		settle(() -> card.output(0) == 0);
		settle(() -> card.output(0) == 15); // (on, whatever's typed)
		type("off\r");
		untilOff();
		assertThat(card.output(0)).as("blink went on to its end").isZero();
	}

	/**
	 * What the page says of it: a program that never makes a call keeps none of the others from running, one whose
	 * file is set not to wait is told EAGAIN, and a wrong argument is its error, not the kernel's end.
	 */
	@Test
	void theTinyKernelsProgramsCantStopEachOtherAndNeedntWait() {
		RedstoneCard card = new RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		file("spin.lua", "while true do end");
		file("main.lua", """
			sys.spawn("/spin.lua")
			local card = sys.open("/dev/redstone0")
			local function show(face, signal)
			  assert(sys.ioctl(card, "set", {[face] = {powered = signal}}))
			  assert(sys.ioctl(card, "next", "actions").ok)
			end
			local ok, why = sys.sleep({})
			assert(ok == nil and why == "EINVAL", why)
			assert(board == nil)
			ok, why = sys.open("/dev/nosuch0")
			assert(ok == nil and why == "ENOENT", why)
			ok, why = sys.ioctl(card, "nosuch")
			assert(ok == nil and why == "not_found", why)
			sys.fcntl(card, "F_SETFL", {O_NONBLOCK = true})
			ok, why = sys.ioctl(card, "next", "events")
			assert(ok == nil and why == "EAGAIN", why)
			sys.fcntl(card, "F_SETFL", {O_NONBLOCK = false})
			sys.ioctl(card, "set", {south = {powered = 1}})
			sys.ioctl(card, "set", {south = {powered = 3}}) -- (busy, or not any more: it waits its turn)
			sys.ioctl(card, "next", "actions")
			sys.ioctl(card, "next", "actions")
			show("north", 9)
			""");
		bootOwn(example("os-kernel"));
		settle(() -> card.output(0) == 9);
		assertThat(card.output(1)).isEqualTo(3);
		assertThat(machine.runner()).as("spin runs on").isPresent();
	}

	/** The manual's layer 1: an OS of its own working the redstone card straight from the board. */
	@Test
	void theBoardLayersLampFollowsTheLever() {
		RedstoneCard card = new RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		bootOwn(example("layers-board"));
		untilWaiting();
		server.add(() -> card.sense(3, 15)); // west: the lever on
		settle(() -> card.output(2) == 15); // east: the lamp lit
		untilWaiting();
		server.add(() -> card.sense(3, 0));
		settle(() -> card.output(2) == 0);
	}
}
