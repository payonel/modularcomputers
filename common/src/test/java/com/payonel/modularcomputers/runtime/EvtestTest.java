package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.device.CardKind;
import com.payonel.modularcomputers.device.Cards;
import com.payonel.modularcomputers.device.Disk;
import com.payonel.modularcomputers.device.DiskTier;
import com.payonel.modularcomputers.device.NetworkCard;
import com.payonel.modularcomputers.device.RoboticsDevice;
import com.payonel.modularcomputers.device.TerminalKeyboard;
import com.payonel.modularcomputers.machine.SlowDevice;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** mcos's evtest: what every device gives, a line an item, and the keys typed (the user's, 2026-12-31). */
class EvtestTest extends McosHarness {
	/** The lines evtest says before the first item: the device, its queues, that it's begun. */
	private static final int HEADER = 3;

	/** Until the computer waits on them all: each one's evtest has its file open, and hears what comes now. */
	private void untilWatched(java.util.Collection<String> ids) {
		settle(() -> machine.runner().map(runner -> runner.waitingFor().containsAll(ids)).orElse(false));
	}

	/** Every device with queues is watched: what the world gives it (DeviceInterruptsTest's stimuli) is a line, by its queue. */
	@Test
	void everyDeviceWithQueuesHasWhatItGivesSaid() {
		Map<String, Device> watched = new LinkedHashMap<>();
		for (CardKind kind : CardKind.values()) {
			Device card = Cards.make(kind);
			if (card instanceof NetworkCard network) {
				java.util.UUID address = java.util.UUID.randomUUID();
				network.idFrom(() -> address);
			}
			if (!card.queues().isEmpty()) {
				watched.put("id:" + kind.name().toLowerCase(java.util.Locale.ROOT), card);
			}
		}
		watched.put("id:robot", new RoboticsDevice());
		watched.put("id:disk", new Disk(DiskTier.TIER_1, DeviceInterruptsTest.folder()));
		devices.putAll(watched);
		// Each evtest ends as head has the line it waits for. Its lines are kept in /tmp till then: a disk has only so many
		// files open at once (Disk.MAX_HANDLES), fewer than there are devices.
		file("all.lua", """
			local sys, fs = require("sys"), require("fs")
			for _, device in ipairs(sys.devices()) do
			  if device.id ~= "id:screen" and fs.list("/sys/class/" .. device.type .. "/" .. device.name .. "/queues") and device.path ~= "sata:0" then
			    local out = "/watch/" .. device.id:sub(4)
			    local kept = "/tmp/" .. device.id:sub(4)
			    os.execute("sh -c 'evtest /dev/" .. device.name .. " | head -n %d > " .. kept .. "; cp " .. kept .. " " .. out .. "' &")
			  end
			end
			io.open("/started", "w"):close()
			""".formatted(HEADER + 1));
		boot(() -> file("watch/.keep", ""));
		type("lua /all.lua 2> /err\r");
		untilFile(root().resolve("started"), "");
		untilWatched(watched.keySet());
		watched.forEach((id, device) -> {
			var stimulus = DeviceInterruptsTest.STIMULI.get(device.getClass());
			assertThat(stimulus).as(id).isNotNull();
			server.add(() -> stimulus.accept(device));
		});
		for (var entry : watched.entrySet()) {
			var out = root().resolve("watch/" + entry.getKey().substring(3));
			settle(() -> Files.exists(out) && !read(out).isEmpty());
			List<String> lines = read(out).lines().toList();
			assertThat(lines).as(entry.getKey()).hasSize(HEADER + 1);
			assertThat(lines.getLast()).as(entry.getKey())
				.matches("\\d+ (" + String.join("|", entry.getValue().queues().stream().map(com.payonel.modularcomputers.bus.DeviceQueue::name).toList()) + ") event=\\w+.*");
		}
		assertThat(read(root().resolve("err"))).isEmpty();
	}

	/** Two queues' items come in the order they happened, each named by its queue, none left out. */
	@Test
	void itemsOfTwoQueuesComeInOrder() {
		SlowDevice slow = new SlowDevice();
		devices.put("id:slow", slow);
		boot();
		int items = 40;
		type("evtest fabricator0 | head -n " + (HEADER + items) + " > /out; touch /done\r");
		untilWatched(List.of("id:slow"));
		server.add(() -> {
			for (int i = 0; i < items / 4; i++) {
				slow.newsBurst(1);
				slow.resultsUnread(2);
				slow.newsBurst(1);
			}
		});
		untilFile(root().resolve("done"), "");
		List<String> lines = read(root().resolve("out")).lines().skip(HEADER).toList();
		assertThat(lines).hasSize(items);
		assertThat(lines.stream().map(line -> Long.parseLong(line.split(" ")[0])).toList()).isSorted().doesNotHaveDuplicates();
		assertThat(lines.stream().filter(line -> line.contains(" actions event=work ")).count()).isEqualTo(items / 2);
		assertThat(lines.stream().filter(line -> line.contains(" events event=news")).count()).isEqualTo(items / 2);
	}

	/**
	 * At a terminal line, every key going down, repeating and up, Shift alone too (the user's, 2026-12-31: the
	 * kitty protocol, which the terminal has for it), till ^C, itself a key then; and the keyboard is as it was.
	 */
	@Test
	void everyKeyUpAndDownIsSaidAndTheKeyboardGivenBack() {
		boot();
		type("evtest /dev/tty > /keys; echo $? > /status\r");
		settle(() -> screen.decoder().keyboardFlags() != 0);
		screen.key(TerminalKeyboard.ENTER, 0, TerminalKeyboard.RELEASE); // (the one that started it)
		screen.key(TerminalKeyboard.LEFT_SHIFT, TerminalKeyboard.SHIFT, TerminalKeyboard.PRESS);
		screen.key('a', TerminalKeyboard.SHIFT, TerminalKeyboard.PRESS, "A");
		screen.key('a', TerminalKeyboard.SHIFT, TerminalKeyboard.REPEAT, "A");
		screen.key('a', TerminalKeyboard.SHIFT, TerminalKeyboard.RELEASE);
		screen.key(TerminalKeyboard.LEFT_SHIFT, 0, TerminalKeyboard.RELEASE);
		screen.key(TerminalKeyboard.UP, 0, TerminalKeyboard.PRESS);
		screen.key(TerminalKeyboard.UP, 0, TerminalKeyboard.RELEASE);
		screen.key(TerminalKeyboard.F1, 0, TerminalKeyboard.PRESS);
		screen.key(TerminalKeyboard.DELETE, TerminalKeyboard.ALT, TerminalKeyboard.PRESS);
		screen.key(0xE9, 0, TerminalKeyboard.PRESS, "\u00e9");
		screen.key(TerminalKeyboard.F1 + 12, 0, TerminalKeyboard.PRESS);
		screen.press("p"); // (pasted: text, no key's)
		untilIdle();
		screen.key('c', TerminalKeyboard.CONTROL, TerminalKeyboard.PRESS);
		untilFile(root().resolve("status"), "130\n");
		assertThat(read(root().resolve("keys")).lines().skip(2).toList()).containsExactly(
			"release key=13 (enter) bytes=\"\\27[13;1:3u\"",
			"press   key=57441 (left shift) mods=shift bytes=\"\\27[57441;2u\"",
			"press   key=97 (a) mods=shift text=\"A\" bytes=\"\\27[97;2;65u\"",
			"repeat  key=97 (a) mods=shift text=\"A\" bytes=\"\\27[97;2:2;65u\"",
			"release key=97 (a) mods=shift bytes=\"\\27[97;2:3u\"",
			"release key=57441 (left shift) bytes=\"\\27[57441;1:3u\"",
			"press   key=(up) bytes=\"\\27[A\"",
			"release key=(up) bytes=\"\\27[1;1:3A\"",
			"press   key=(f1) bytes=\"\\27OP\"",
			"press   key=(delete) mods=alt bytes=\"\\27[3;3~\"",
			"press   key=233 (\u00e9) text=\"\u00e9\" bytes=\"\\27[233;1;233u\"",
			"press   key=57376 (f13) bytes=\"\\27[57376u\"",
			"data \"p\"",
			"press   key=99 (c) mods=ctrl bytes=\"\\27[99;5u\"");
		assertThat(screen.decoder().keyboardFlags()).as("the keyboard as it was").isZero();
		type("echo fine > /after\r");
		untilFile(root().resolve("after"), "fine\n");
	}

	/** Ended by a signal it gives the keyboard back too. */
	@Test
	void killedItGivesTheKeyboardBack() {
		boot();
		file("kill.lua", """
			local sys = require("sys")
			local child = sys.spawn("/bin/evtest", {"/dev/tty"})
			while not io.open("/go") do sys.sleep(0.05) end
			sys.kill(child, "SIGTERM")
			sys.waitpid(child)
			io.open("/done", "w"):close()
			""");
		type("lua /kill.lua 2> /err\r");
		settle(() -> screen.decoder().keyboardFlags() != 0);
		file("go", "");
		untilFile(root().resolve("done"), "");
		assertThat(screen.decoder().keyboardFlags()).isZero();
	}

	/** With -a, each key as a Lua string of its bytes, an arrow's sequence and a UTF-8 character whole; ^C gives the line back, and none of it was typed at the shell. */
	@Test
	void theKeysTypedAreSaidAsLuaStrings() {
		boot();
		type("evtest -a > /keys; echo $? > /status\r");
		untilIdle();
		type("a \r\t\"\\");
		screen.press("\u001b[A");
		screen.press("\u001bOP");
		screen.press("\u001bb");
		screen.press("\u00c3\u00a9"); // (é, its bytes)
		screen.press("\u0001");
		untilIdle();
		type("\u0003");
		untilFile(root().resolve("status"), "130\n");
		assertThat(read(root().resolve("keys")).lines().skip(2).toList()).containsExactly("data \"a\"", "data \" \"", "data \"\\r\"", "data \"\\t\"",
			"data \"\\\"\"", "data \"\\\\\"", "data \"\\27[A\"", "data \"\\27OP\"", "data \"\\27b\"", "data \"\u00e9\"", "data \"\\1\"");
		type("stty > /line; echo fine > /after\r");
		untilFile(root().resolve("after"), "fine\n");
	}

	/** What can't be watched says so, and exits 1; with no device it lists what can be, and takes a name. */
	@Test
	void whatCantBeWatchedSaysWhyAndWithNoDeviceItAsks() {
		var motion = Cards.make(CardKind.MOTION_SENSOR);
		devices.put("id:motion", motion);
		boot();
		type("evtest /dev/eeprom 2> /a; echo $? >> /a; evtest /dev/terminal0 2> /b; echo $? >> /b; evtest nosuch0 2> /c; echo $? >> /c\r");
		type("evtest /etc/profile 2> /d; echo $? >> /d; evtest -x 2> /e; echo $? >> /e; evtest -a storage0 2> /f; echo $? >> /f; touch /done\r");
		untilFile(root().resolve("done"), "");
		for (String name : List.of("a", "b", "c", "d", "e", "f")) {
			assertThat(read(root().resolve(name)).lines().toList()).as(name).hasSize(2).last().isEqualTo("1");
		}
		assertThat(read(root().resolve("b"))).as("where its keys are").contains("/dev/tty");
		type("echo motion0 | evtest | head -n 9 > /list; touch /listed\r");
		untilWatched(List.of("id:motion"));
		server.add(() -> DeviceInterruptsTest.STIMULI.get(motion.getClass()).accept(motion));
		server.add(() -> DeviceInterruptsTest.STIMULI.get(motion.getClass()).accept(motion));
		untilFile(root().resolve("listed"), "");
		assertThat(read(root().resolve("list"))).contains("/dev/tty\t", "/dev/motion0\tmotion", "/dev/storage0\tstorage", " events event=motion ")
			.doesNotContain("/dev/eeprom", "/dev/terminal0");
	}

	/** The boot disk's own changes, by path (the manual's sample, docs/devices/disk.md): its output goes to /tmp, as a file on that disk would be a change too. */
	@Test
	void aDisksChangesAreSaidByPath() {
		boot();
		type("evtest storage0 | head -n 7 > /tmp/out &\r");
		untilIdle();
		type("echo hello > /note; mv /note /old; rm /old\r");
		untilIdle();
		type("cp /tmp/out /out; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("out")).lines().skip(HEADER).map(line -> line.replaceFirst("^\\d+ ", "")).toList()) // (its numbers: every file closed on it takes some)
			.containsExactly("events event=create path=/note", "events event=modify path=/note", "events event=rename from=/note path=/old", "events event=remove path=/old");
	}

	/** Its device leaving the bus ends it, as Linux's does when one's unplugged. */
	@Test
	void itsDeviceGoneEndsIt() {
		devices.put("id:motion", Cards.make(CardKind.MOTION_SENSOR));
		boot();
		type("evtest motion0 > /out 2> /err; echo $? > /status\r");
		untilWatched(List.of("id:motion"));
		server.add(() -> bus.uncable("id:motion"));
		untilFile(root().resolve("status"), "1\n");
		assertThat(read(root().resolve("err"))).contains("/dev/motion0");
	}
}
