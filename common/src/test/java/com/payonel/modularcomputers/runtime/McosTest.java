package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.device.Disk;
import com.payonel.modularcomputers.device.DiskTier;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.internet.TestInternet;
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
 * mcos (Lua), booted from a disk through the bootloader, as a player would: commands typed at its
 * shell. Tests bring their own programs and check what they do (files on the disks, the computer
 * off or running), never what mcos says. Its tests run side by side (the suite's longest class):
 * each its own machine, disk folder and world.
 */
@org.junit.jupiter.api.parallel.Execution(org.junit.jupiter.api.parallel.ExecutionMode.CONCURRENT)
class McosTest extends McosHarness {
	/** Another computer running mcos from a disk of its own, on this test's server thread, with a network card in {@code world}. */
	private final class Other {
		final Terminal screen = new Terminal(Resolution.DEFAULT);
		final Machine machine = new Machine(new Motherboard(Hardware.computer(), new Bus()));
		final Path root;
		final com.payonel.modularcomputers.device.NetworkCard card;

		Other(String name, Object world, java.util.UUID id) {
			root = diskFolder(name);
			LuaScripts.copyTree("mcos", root);
			card = networkCard(world, id);
			Eeprom eeprom = new Eeprom(LuaScripts.read("eeprom/boot"));
			Map<String, Device> devices = new LinkedHashMap<>();
			devices.put("id:screen", screen);
			devices.put("sata:0", new Disk(DiskTier.TIER_1, root));
			devices.put("eeprom", eeprom);
			devices.put(Motherboard.exp(0), card);
			machine.board().setCpu(new Cpu(CpuTier.TIER_3));
			machine.setServer(server::add);
			TestBus.of(machine, devices);
			machine.board().setEeprom(eeprom);
			assertThat(machine.pressPower()).isEqualTo(Machine.PowerPress.ON);
			ticks.add(() -> {
				TestServer.awaitHost(machine); // (the server ticks at every computer's pace, this one's too)
				machine.tick();
			});
		}

		void type(String keys) {
			for (int i = 0; i < keys.length(); i++) {
				screen.press(keys.substring(i, i + 1));
			}
		}
	}

	@Test
	void keysTypedWhileItBootsShowAfterThePromptAndTheLineRuns() {
		LuaScripts.copyTree("mcos", root());
		devices.put("sata:0", new Disk(DiskTier.TIER_1, root()));
		Eeprom eeprom = new Eeprom(LuaScripts.read("eeprom/boot"));
		devices.put("eeprom", eeprom);
		TestBus.of(machine, devices);
		machine.pressPower();
		machine.tick();
		type("echo"); // (before the shell reads: the tty echoes them where the cursor is)
		settle(() -> !screen.hasKeys() && machine.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false)
			&& screen().lines().anyMatch(row -> row.contains("$")));
		untilIdle();
		String row = screen().lines().filter(r -> r.contains("$")).reduce((a, b) -> b).orElseThrow().stripTrailing();
		assertThat(row).as("the line, after the prompt, where readline drew it: not over the prompt").endsWith(" echo");
		type(" ahead > /ahead\r");
		untilFile(root().resolve("ahead"), "ahead\n");
	}

	/**
	 * Reading the clock costs no ticks: board.uptime is the firmware's clock, answered at once, never a
	 * call to the server thread (a tick a read).
	 */
	@Test
	void readingTheClockCostsNoTicks() {
		// Counted in board calls, not time (a loaded host's ticks go on whatever the program does):
		// the same script reading the clock 40 times or none costs the same calls, give or take the
		// shell's own; a read a call (the clock as a board call) would be 40 more.
		for (int reads : new int[] {0, CLOCK_READS}) {
			file("clock" + reads + ".lua", """
				local sys = require("sys")
				for _ = 1, %d do
				  sys.uptime()
				end
				local out = io.open("/out%d", "w")
				out:write("done\\n")
				out:close()
				""".formatted(reads, reads));
		}
		boot();
		long[] calls = new long[2];
		int run = 0;
		for (int reads : new int[] {0, CLOCK_READS}) {
			untilIdle();
			long before = machine.runner().orElseThrow().answered();
			type("lua /clock" + reads + ".lua\r");
			untilFile(root().resolve("out" + reads), "done\n");
			untilIdle();
			calls[run++] = machine.runner().orElseThrow().answered() - before;
		}
		assertThat(calls[1] - calls[0]).as("calls for %d reads of the clock, more than for none: %s", CLOCK_READS, java.util.Arrays.toString(calls))
			.isLessThan(CLOCK_READS / 2);
	}

	/** How often the clock test reads the clock. */
	private static final int CLOCK_READS = 40;

	/** recvmsg says where a datagram came in: the card it came in on, and how far it came. */
	@Test
	void recvmsgSaysWhereADatagramCameIn() {
		devices.put(Motherboard.exp(0), networkCard(new Object(), java.util.UUID.randomUUID()));
		file("udp.lua", """
			local sys = require("sys")
			local card = sys.ioctl(assert(sys.socket()), "SIOCGIFCONF")[1]
			local s = assert(sys.socket())
			assert(sys.bind(s, 7000))
			assert(sys.sendto(s, "hi", card.address, 7000))
			local data, from, port, where = sys.recvmsg(s)
			local out = io.open("/out", "w")
			out:write(data, " ", tostring(from == card.address), " ", port, " ", where.interface, " ", tostring(where.to == card.address), " ",
			  where.distance, "\\n")
			out:close()
			""");
		boot();
		type("lua /udp.lua 2> /err\r");
		settle(() -> Files.exists(root().resolve("out")) && read(root().resolve("out")).endsWith("\n")
			|| Files.exists(root().resolve("err")) && !read(root().resolve("err")).isEmpty());
		assertThat(read(root().resolve("out"))).isEqualTo("hi true 7000 wlan0 true 0\n");
	}

	@Test
	void haltPowersOff() {
		boot();
		type("halt\r");
		untilOff();
	}

	@Test
	void ctrlCDropsTheLineAndTheShellReadsOn() {
		boot();
		type("hal\u0003"); // what was typed is dropped with the ^C
		untilIdle();
		type("t\r"); // not "halt": the line was flushed
		untilIdle();
		type("halt\r");
		untilOff();
	}

	@Test
	void backspaceErasesBackAcrossAWrappedLine() {
		boot();
		type("x".repeat(60)); // past the screen's 50 columns: the line wraps
		untilIdle();
		type("\u007f".repeat(15)); // back across the wrap
		untilIdle();
		long shown = screen().chars().filter(c -> c == 'x').count();
		assertThat(shown).as("what's left of the line, and nothing erased still showing").isEqualTo(45);
		type("\u007f".repeat(45) + "y\r");
		untilIdle();
		assertThat(screen().chars().filter(c -> c == 'x').count()).as("all of it erased").isZero();
	}

	@Test
	void theShellEditsItsLineAndKeepsAHistory() {
		boot();
		type("echo bc > /h1\r");
		untilFile(root().resolve("h1"), "bc\n");
		untilIdle(); // (the shell back at its prompt: keys typed sooner are the tty's to echo, as bash's are)
		type("\u001B[A"); // up: the last line again
		type("\u001B[D\u001B[D\u001B[D\u001B[D\u001B[D\u001B[D\u001B[D\u001B[D"); // left, onto "c > /h1"... back to "bc"
		type("a"); // inserted mid-line: echo abc > /h1 ... with the file name left to fix
		type("\u0005\u007f2\r"); // ^E, erase the 1, a 2: echo abc > /h2
		untilFile(root().resolve("h2"), "abc\n");
		type("stty -echo; stty > /flags; stty sane\r");
		settle(() -> Files.isRegularFile(root().resolve("flags")) && read(root().resolve("flags")).contains("-echo"));
		assertThat(read(root().resolve("flags"))).as("while the shell isn't reading, the tty is as programs set it").contains("icanon");
	}

	@Test
	void aMultiLinePasteGoesIntoTheLineAndRunsOnlyAtEnter() {
		boot();
		untilIdle();
		screen.paste("touch /p1\ntouch /p2\n");
		untilIdle();
		assertThat(root().resolve("p1")).as("pasted: nothing runs yet").doesNotExist();
		type("\r");
		untilFile(root().resolve("p2"), "");
		assertThat(root().resolve("p1")).as("then all of it").exists();
	}

	@Test
	void ctrlArrowsMoveAWordAsBashs() {
		boot();
		type("echo two > /w");
		type("\u001B[1;5D\u001B[1;5D"); // a word back (to w's start), and another (to two's start)
		type("one ");
		type("\u001B[1;5C"); // a word on: to two's end
		type("s\r");
		untilFile(root().resolve("w"), "one twos\n");
	}

	@Test
	void whatsTypedAheadGoesToTheCommand() {
		boot();
		type("cat > /typed\rhello\r\u0004"); // at once: the shell's line, then cat's input and its end
		untilFile(root().resolve("typed"), "hello\n");
	}

	@Test
	void theShellEndingIsStartedAgain() {
		boot();
		type("exit\r");
		untilIdle();
		type("\u0004"); // end of file ends it too
		untilIdle();
		type("halx\u007ft\r"); // Backspace erases
		untilOff();
	}

	@Test
	void poweroffTurnsTheComputerOff() {
		boot();
		type("poweroff\r");
		settle(() -> !machine.isPowered());
	}

	@Test
	void rebootStartsItAgain() {
		boot();
		Runner first = machine.runner().orElseThrow();
		type("touch /before; reboot\r");
		settle(() -> machine.runner().isPresent() && machine.runner().get() != first);
		assertThat(machine.isPowered()).isTrue();
		untilIdle(); // booted again, at a new shell
		assertThat(root().resolve("before")).as("written before it went down").isRegularFile();
	}

	@Test
	void devHoldsOnlyDataTheEepromIsReadAndWrittenThroughItAndLsdevAsksTheKernel() {
		dataDisk();
		boot();
		String image = machine.board().eeprom().orElseThrow().image();
		type("ls /dev > /ld; cat /dev/eeprom > /e; lsdev -i > /devs\r");
		untilFile(root().resolve("e"), image);
		settle(() -> Files.isRegularFile(root().resolve("devs")) && read(root().resolve("devs")).contains("terminal0"));
		assertThat(read(root().resolve("ld"))).as("every device has a file")
			.contains("console\n", "null\n", "eeprom\n", "storage0\n", "storage1\n", "terminal0\n");
		assertThat(read(root().resolve("devs"))).contains("storage0", "storage1", "sata:1", "eeprom ", "terminal0", "id:");
		// written: one set at close, the whole of it (cp writes it in pieces)
		file("new.lua", "-- " + "x".repeat(9000) + "\nwhile true do board.waitForInterrupt() end\n");
		type("cp /new.lua /dev/eeprom; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(machine.board().eeprom().orElseThrow().image()).isEqualTo(read(root().resolve("new.lua")));
	}

	@Test
	void aRedstoneCardsFacesAreFilesInSysAndPoweredIsSetByWritingIt() {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(0), card); // (a card in a slot, as in a case)
		boot();
		file("codes.lua", """
			local sys = require("sys")
			local out = io.open("/codes", "w")
			for _, line in ipairs({"", "x", "3 4"}) do
			  local fd = assert(sys.open("/sys/class/redstone/redstone0/back/powered", "w"))
			  local errno = select(3, sys.write(fd, line .. "\\n"))
			  sys.close(fd)
			  out:write("[", line, "] ", tostring(errno or "ok"), "\\n")
			end
			out:write("level ", select(3, sys.open("/sys/class/redstone/redstone0/back/level", "w")), "\\n")
			out:close()
			""");
		type("cd /sys/class/redstone/redstone0; echo 11 > front/powered; echo 4 > left/powered; ls > /ls; ls front > /n; "
			+ "cat front/powered front/level left/level back/level > /r; lua /codes.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(card.output(0)).as("front, as written").isEqualTo(11);
		assertThat(card.output(2)).as("left").isEqualTo(4);
		assertThat(read(root().resolve("ls"))).as("a directory a face").contains("front\n", "back\n", "left\n", "right\n", "up\n", "down\n", "methods\n");
		assertThat(read(root().resolve("n"))).isEqualTo("level\npowered\n");
		assertThat(read(root().resolve("r"))).as("read after the writes, as they left it").isEqualTo("11\n11\n4\n0\n");
		assertThat(read(root().resolve("codes"))).as("what isn't one signal is refused, and level is only read")
			.isEqualTo("[] EINVAL\n[x] EINVAL\n[3 4] EINVAL\nlevel EACCES\n");
	}


	/** A WAV file: its format chunk (tag, channels, rate, bits, block align) and its data. */
	private static byte[] wav(int tag, int channels, int rate, int bits, int block, byte[] data) {
		java.nio.ByteBuffer out = java.nio.ByteBuffer.allocate(44 + data.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
		out.put("RIFF".getBytes()).putInt(36 + data.length).put("WAVE".getBytes());
		out.put("fmt ".getBytes()).putInt(16).putShort((short) tag).putShort((short) channels).putInt(rate).putInt(rate * block)
			.putShort((short) block).putShort((short) bits);
		out.put("data".getBytes()).putInt(data.length).put(data);
		return out.array();
	}

	private static byte[] noise(int length, long seed) {
		byte[] data = new byte[length];
		new java.util.Random(seed).nextBytes(data);
		return data;
	}

	@Test
	void aplayPlaysWavFilesOnTheSoundCardInTheirFormatAndCatARawOneAtOssDefaults() throws IOException {
		com.payonel.modularcomputers.device.SoundCard card = new com.payonel.modularcomputers.device.SoundCard();
		devices.put(Motherboard.exp(0), card);
		java.io.ByteArrayOutputStream played = new java.io.ByteArrayOutputStream();
		java.util.List<com.payonel.modularcomputers.device.SoundFormat> formats = new java.util.ArrayList<>();
		long[] time = {0};
		ticks.add(() -> {
			byte[] out = card.play(time[0]++); // (its block's tick: a game tick each)
			if (out != null) {
				played.writeBytes(out);
				if (formats.isEmpty() || !formats.getLast().equals(card.format())) {
					formats.add(card.format());
				}
			}
		});
		boot();
		byte[] stereo = noise(22050 * 4 * 3 / 2, 1); // a second and a half of 16-bit stereo: more than its buffer holds
		byte[] adpcm = noise(256 * 6, 2); // six blocks of mono ADPCM
		byte[] raw = noise(4000, 3);
		Files.write(root().resolve("s.wav"), wav(1, 2, 22050, 16, 4, stereo));
		Files.write(root().resolve("a.wav"), wav(0x11, 1, 8000, 4, 256, adpcm));
		Files.write(root().resolve("r.raw"), raw);
		type("aplay /s.wav /a.wav 2> /err; echo $? > /status; cat /r.raw > /dev/dsp; touch /done\r");
		untilFile(root().resolve("done"), "");
		settle(() -> card.format().equals(com.payonel.modularcomputers.device.SoundFormat.DEFAULT) && !card.playing() && played.size() > stereo.length + adpcm.length);
		assertThat(read(root().resolve("status"))).as("played: " + read(root().resolve("err"))).isEqualTo("0\n");
		java.io.ByteArrayOutputStream expected = new java.io.ByteArrayOutputStream();
		expected.writeBytes(stereo);
		expected.writeBytes(adpcm);
		expected.writeBytes(raw);
		assertThat(played.toByteArray()).as("every byte, in order").isEqualTo(expected.toByteArray());
		assertThat(formats).as("each in its own format").containsExactly(
			new com.payonel.modularcomputers.device.SoundFormat(22050, "s16le", 2, 0),
			new com.payonel.modularcomputers.device.SoundFormat(8000, "ima_adpcm", 1, 256),
			com.payonel.modularcomputers.device.SoundFormat.DEFAULT);
	}

	/** A card's volume is a file in /sys, and an open to write, which sets OSS's format, leaves it. */
	@Test
	void aSoundCardsVolumeIsSetInSysAndLeftByAnOpen() {
		com.payonel.modularcomputers.device.SoundCard card = new com.payonel.modularcomputers.device.SoundCard();
		devices.put(Motherboard.exp(0), card);
		boot();
		type("echo 40 > /sys/class/sound/dsp/volume; echo -n > /dev/dsp; cat /sys/class/sound/dsp/volume > /volume\r");
		untilFile(root().resolve("volume"), "40\n");
		assertThat(card.volume()).isEqualTo(0.4);
	}

	/** Files of one format play on with no gap between them, the card never running out. */
	@Test
	void aplayPlaysFilesOfOneFormatWithNoGap() throws IOException {
		com.payonel.modularcomputers.device.SoundCard card = new com.payonel.modularcomputers.device.SoundCard();
		devices.put(Motherboard.exp(0), card);
		java.io.ByteArrayOutputStream played = new java.io.ByteArrayOutputStream();
		int[] gaps = {0};
		int total = 3 * 6000;
		long[] time = {0};
		ticks.add(() -> {
			if (time[0] == 0 && (Long) card.getDelay(new Arguments(java.util.List.of())).first() < 8000) {
				return; // (it plays from a full buffer on: the computer, on a loaded host, is never what's late)
			}
			byte[] out = card.play(time[0]++);
			if (out != null) {
				played.writeBytes(out);
			} else if (played.size() < total) {
				gaps[0]++;
			}
		});
		boot();
		byte[] sound = noise(6000, 1);
		for (String name : new String[] {"a", "b", "c"}) {
			Files.write(root().resolve(name + ".wav"), wav(1, 1, 8000, 8, 1, sound));
		}
		type("aplay /a.wav /b.wav /c.wav 2> /err; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(played.size()).as("all played as it ends").isEqualTo(total);
		assertThat(gaps[0]).as("ticks with nothing to play").isZero();
	}

	/** What a program prints goes to the screen a turn at a time, before anything else it asks a device. */
	@Test
	void linesPrintedTogetherGoToTheScreenTogetherAndBeforeAnyOtherCall() {
		file("lines.lua", """
			for i = 1, 200 do print(i) end
			local sys = require("sys")
			io.write("\\27[8;12;40t")
			io.flush()
			local columns, rows = sys.ioctl(1, "TIOCGWINSZ")
			local out = io.open("/size", "w")
			out:write(columns, " ", rows, "\\n")
			out:close()
			""");
		boot();
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		long before = runner.answered();
		type("lua /lines.lua\r");
		untilFile(root().resolve("size"), "40 12\n");
		assertThat(runner.answered() - before).as("calls for 200 lines, and starting lua").isLessThan(120);
	}

	@Test
	void theConsolesShellIsALoginShellRunningTheProfileGoingHomeThenTheShrc() {
		boot(() -> file("home/.shrc", "touch /shrc-ran; alias mine='echo mine'\n"));
		type("echo $HOME > /h; pwd > /p; alias ll > /a; mine > /m; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("h"))).as("the profile's HOME").isEqualTo("/home\n");
		assertThat(read(root().resolve("p"))).as("and there it starts").isEqualTo("/home\n");
		assertThat(read(root().resolve("a"))).as("its aliases").contains("ls -alF");
		assertThat(root().resolve("shrc-ran")).as("then the file ENV names").exists();
		assertThat(read(root().resolve("m"))).as("in the shell itself").isEqualTo("mine\n");
	}

	@Test
	void anUpdateLeavesTheUsersHomeAsItIs() throws IOException {
		file("home/.shrc", "mine\n");
		LuaScripts.copyTree("mcos", root(), true);
		assertThat(read(root().resolve("home/.shrc"))).isEqualTo("mine\n");
		assertThat(root().resolve("etc/profile")).as("the rest written").exists();
	}

	/**
	 * A label is text: the program's UTF-8 decoded on its item (shown in its details), given back as
	 * the same bytes, and at most so many characters, however many bytes each takes (an
	 * emoji is one of them, not four).
	 */
	@Test
	void aLabelIsTextOnItsHomeAndItsLimitIsInCharacters() {
		String[] home = {null};
		dataDisk();
		((Disk) devices.get("sata:1")).labelIn(new com.payonel.modularcomputers.bus.Label(() -> home[0], label -> home[0] = label));
		String floppies = "💾".repeat(com.payonel.modularcomputers.bus.Label.MAX);
		boot();
		type(com.payonel.modularcomputers.runtime.ProgramText.bytes("label storage1 " + floppies + " 2> /err; echo $? > /st; label /dev/storage1 > /l; touch /done\r"));
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("st"))).as("four bytes a character").isEqualTo("0\n");
		assertThat(home[0]).as("on its item, as text").isEqualTo(floppies);
		assertThat(read(root().resolve("l"))).as("read back as its UTF-8").isEqualTo(floppies + "\n");
	}

	@Test
	void labelSetsADevicesLabelOnItsHomeAndShowsIt() {
		String[] home = {null};
		dataDisk();
		((Disk) devices.get("sata:1")).labelIn(new com.payonel.modularcomputers.bus.Label(() -> home[0], label -> home[0] = label));
		boot();
		type("label storage1 backups; label /dev/storage1 > /l; lsdev > /d; label storage1 " + "x".repeat(com.payonel.modularcomputers.bus.Label.MAX + 1) + " 2> /dev/null; echo $? > /st; "
			+ "label storage0 boot 2> /dev/null; echo $? > /st0; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(home[0]).as("on its home: its item").isEqualTo("backups");
		assertThat(read(root().resolve("l"))).isEqualTo("backups\n");
		assertThat(read(root().resolve("d"))).as("lsdev shows it").contains("backups");
		assertThat(read(root().resolve("st"))).as("too long").isEqualTo("1\n");
		assertThat(read(root().resolve("st0"))).as("a device with no home for one").isEqualTo("1\n");
	}

	/**
	 * A label's errno comes from its failure's shape: a device with no home for a label (its item) is
	 * EPERM, one that can't be a label (too long) EINVAL. The kernel read the board's failure as
	 * text once ("can't have"), and a failure is a table now: every refusal said EINVAL.
	 */
	@Test
	void aLabelsErrnoComesFromItsFailuresShape() {
		dataDisk();
		((Disk) devices.get("sata:1")).labelIn(new com.payonel.modularcomputers.bus.Label(() -> null, label -> { }));
		file("lab.lua", """
			local sys = require("sys")
			local function errno(path, label)
			  local file = assert(io.open(path))
			  local _, _, name = sys.ioctl(sys.fileno(file), "setLabel", label)
			  file:close()
			  return tostring(name)
			end
			local out = assert(io.open("/e", "w"))
			out:write(errno("/dev/storage0", "boot"), "|", errno("/dev/storage1", string.rep("x", 60)))
			out:close()
			""");
		boot();
		type("lua /lab.lua; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("e"))).isEqualTo("EPERM|EINVAL");
	}

	@Test
	void dmesgShowsDevicesJoiningAndMountsNeverWhatTheyGiveAndClears() {
		com.payonel.modularcomputers.device.MotionSensorCard motion = new com.payonel.modularcomputers.device.MotionSensorCard();
		devices.put(Motherboard.exp(0), motion);
		boot();
		file("log.lua", LOG);
		type("lua /log.lua motion0 name > /m; dmesg > /d; dmesg -C; dmesg > /e; touch /done\r");
		untilIdle(); // (it waits: a device file gives events from its open on)
		server.add(() -> motion.sense(Map.of("event", "motion", "name", "minecraft:pig", "at", Map.of("forward", 1.5, "right", -3.0, "up", 0.0))));
		untilFile(root().resolve("done"), "");
		String log = read(root().resolve("d"));
		assertThat(log).as("a device joining").containsPattern("motion0 +" + "[0-9a-f-]+ +attached: motion at exp:0");
		assertThat(read(root().resolve("m"))).as("its event is its file's").contains("minecraft:pig");
		assertThat(log).as("and not the log's, as Linux's").doesNotContain("minecraft:pig");
		assertThat(log).as("a mount").contains("mount");
		assertThat(log).as("plain into a file: no colors").doesNotContain("\u001b[");
		assertThat(log.lines().findFirst().orElse("")).as("[time] first").matches("\\[\\d\\d:\\d\\d:\\d\\d\\] .*");
		assertThat(read(root().resolve("e"))).as("cleared").isEmpty();
	}

	@Test
	void sysClassHasADirectoryAKindAndADeviceWithItsAttributesAndAFileAMethod() {
		file("api.lua", """
			local fs = require("fs")
			local out = assert(io.open("/api", "w"))
			for _, entry in ipairs(assert(fs.list("/sys/class/eeprom/eeprom/methods"))) do
			  local f = assert(io.open("/sys/class/eeprom/eeprom/methods/" .. entry.name))
			  out:write(entry.name, "=", (f:read("l")), "\\n")
			  f:close()
			end
			out:close()
			""");
		boot();
		type("ls /sys/class > /k; ls /sys/class/eeprom/eeprom > /a; cat /sys/class/eeprom/eeprom/type /sys/class/eeprom/eeprom/path > /t; "
			+ "cat /sys/class/eeprom/eeprom/methods/get > /e; lua /api.lua; echo x 2> /dev/null > /sys/class/eeprom/eeprom/type; echo $? > /status\r");
		untilFile(root().resolve("status"), "1\n"); // (read only: the write is refused)
		assertThat(read(root().resolve("k"))).as("a directory a kind of device").contains("eeprom\n", "terminal\n", "storage\n");
		assertThat(read(root().resolve("a"))).as("its attributes, a file each, and its methods").isEqualTo("id\nlabel\nmethods\npath\ntype\n"); // (ls sorts)
		assertThat(read(root().resolve("t"))).isEqualTo("eeprom\neeprom\n");
		assertThat(read(root().resolve("e"))).as("its signature, then what it does, indented").containsPattern("^get\\(\\)\n    \\S");
		assertThat(read(root().resolve("api"))).as("a program lists and reads them as files").contains("get=get()\n", "set=set(");
	}

	@Test
	void theDevicesLibraryOpensADeviceAsATableOfItsMethods() {
		file("open.lua", """
			local devices = require("devices")
			local out = assert(io.open("/o", "w"))
			for _, device in ipairs(devices.list("eeprom")) do out:write("listed ", device.name, " ", device.type, "\\n") end
			local eeprom = assert(devices.open("eeprom"))
			local names = {}
			for name, method in pairs(eeprom) do names[#names + 1] = name end
			table.sort(names)
			out:write("methods ", table.concat(names, " "), "\\n")
			out:write("doc ", tostring(eeprom.get):match("^[^\\n]*"), "\\n")
			out:write("called ", #eeprom.get(), "\\n")
			out:write("info ", devices.info(eeprom).type, " ", tostring(devices.info(eeprom).fd ~= nil), "\\n")
			local named = devices.info("/dev/eeprom")
			out:write("named ", named.name, " ", named.type, " ", named.path, " ", tostring(named.fd), " ", tostring(#named.methods > 0), "\\n")
			out:write("label [", tostring(named.label), "]\\n") -- (none: "", as a device's answer says it)
			devices.close(eeprom)
			out:write("missing ", tostring(select(2, devices.open("nosuch0"))), "\\n")
			out:close()
			""");
		boot();
		String image = machine.board().eeprom().orElseThrow().image();
		type("lua /open.lua; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(read(root().resolve("o"))).contains("listed eeprom eeprom\n", "doc get()\n", "called " + image.length() + "\n", "info eeprom true\n", "named eeprom eeprom eeprom -1 true\n", "label []\n",
			"missing no such device: nosuch0\n").containsPattern("methods .*\\bget\\b.*\\bset\\b");
	}

	@Test
	void aProgramWaitingOnDevHearsADeviceComeOntoTheBus() {
		file("wait.lua", """
			local devices = require("devices")
			local sys = require("sys")
			local watch = sys.inotify()
			sys.watch(watch, "/dev")
			io.open("/ready", "w"):close()
			local name = devices.wait("motion")
			local f = io.open("/came", "w"); f:write(name, "\\n", (sys.read(watch, 4096))); f:close()
			""");
		boot();
		type("lua /wait.lua 2> /err\r");
		settle(() -> Files.exists(root().resolve("ready")));
		devices.put(Motherboard.exp(0), new com.payonel.modularcomputers.device.MotionSensorCard());
		TestBus.of(machine, devices); // plugged in: the bus's interrupt
		settle(() -> Files.exists(root().resolve("came")) && Files.exists(root().resolve("err")));
		untilIdle();
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("came"))).as("devices.wait's name, and inotify's notice of /dev").isEqualTo("motion0\nCREATE /dev/motion0\n");
	}

	/** An opened device's event: its next item, waited for; with seconds and none coming, nil and "timed out"; a device without queues has none. */
	@Test
	void devicesEventWaitsForADevicesNextEventOrTimesOut() {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		file("event.lua", """
			local devices = require("devices")
			local card = assert(devices.open("redstone0"))
			local none, why = card.event(0.2)
			local eeprom = assert(devices.open("eeprom"))
			local refused = eeprom.event
			io.open("/ready", "w"):close()
			local change = card.event()
			local f = io.open("/got", "w"); f:write(tostring(none), " ", why, "\\n", tostring(refused), "\\n", change.face, " ", change.level, "\\n"); f:close()
			""");
		boot();
		type("lua /event.lua 2> /err\r");
		settle(() -> Files.exists(root().resolve("ready")) || Files.exists(root().resolve("err")) && !read(root().resolve("err")).isEmpty());
		assertThat(Files.exists(root().resolve("err")) ? read(root().resolve("err")) : "").isEmpty();
		untilIdle();
		server.add(() -> card.sense(3, 9)); // right: 9 comes in
		settle(() -> Files.exists(root().resolve("got")) && read(root().resolve("got")).endsWith("\n") && read(root().resolve("got")).split("\n").length == 3);
		assertThat(read(root().resolve("got"))).isEqualTo("nil timed out\nnil\nright 9\n");
	}

	/** The computer's power as Linux's power_supply class: its case's store (a UPS) and a battery a bay, in Linux's units. */
	@Test
	void sysShowsThePowerSupplies() {
		long[] stored = {36_000}; // (half a watt-hour of 72000 units in its case)
		machine.board().setChassis(new com.payonel.modularcomputers.machine.Chassis() {
			@Override
			public int tier() {
				return 3;
			}

			@Override
			public Board.PowerInfo power() {
				return new Board.PowerInfo(new Board.Store(stored[0], 72_000, false),
					java.util.List.of(new Board.BatteryInfo(0, 1, new Board.Store(1_440_000, 1_440_000, false))), 110);
			}

			@Override
			public java.util.List<Board.MemoryInfo> memory() {
				return com.payonel.modularcomputers.machine.Chassis.BENCH.memory();
			}
		});
		boot();
		type("ls /sys/class/power_supply > /supplies; ls /sys/class/power_supply/case > /files; cd /sys/class/power_supply/case; cat type status capacity > /case; cd; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("files"))).contains("type\n", "status\n", "capacity\n", "power_now\n");
		assertThat(read(root().resolve("supplies"))).isEqualTo("BAT0\ncase\n");
		assertThat(read(root().resolve("case"))).as("half full, drawing 110 W").isEqualTo("UPS\nDischarging\n50\n");
		untilIdle();
		type("cd /sys/class/power_supply; cat case/energy_now case/energy_full case/power_now BAT0/type BAT0/status BAT0/capacity BAT0/energy_full > /more; cd; touch /done2\r");
		untilFile(root().resolve("done2"), "");
		assertThat(read(root().resolve("more"))).isEqualTo("500000\n1000000\n110000000\nBattery\nFull\n100\n20000000\n");
		untilIdle();
		stored[0] = 54_000; // (it charged)
		type("cat /sys/class/power_supply/case/status > /charging\r");
		untilFile(root().resolve("charging"), "Charging\n");
	}

	/** A battery's charge is the board's news: a program watches its capacity (inotify), as often as the computer's sensitivity says. */
	@Test
	void aWatchedBatterySaysEachMarkOfTheComputersSensitivity() {
		long[] stored = {500};
		machine.board().setChassis(new com.payonel.modularcomputers.machine.Chassis() {
			@Override
			public int tier() {
				return 3;
			}

			@Override
			public Board.PowerInfo power() {
				return new Board.PowerInfo(new Board.Store(1, 1, false), java.util.List.of(new Board.BatteryInfo(0, 1, new Board.Store(stored[0], 1000, false))), 110);
			}

			@Override
			public java.util.List<Board.MemoryInfo> memory() {
				return com.payonel.modularcomputers.machine.Chassis.BENCH.memory();
			}
		});
		file("watch.lua", """
			local sys = require("sys")
			local CASE, BATTERY = "/sys/class/power_supply/case/sensitivity", "/sys/class/power_supply/BAT0"
			local function file(path) return (io.open(path):read("l")) end
			local function set(text) -- (each write is one setting)
			  local fd = assert(sys.open(CASE, "w"))
			  local ok, why, errno = sys.write(fd, text)
			  sys.close(fd)
			  return ok, why, errno
			end
			local out = {file(CASE)}
			local _, _, errno = set("0")
			out[#out + 1] = tostring(errno)
			_, _, errno = set("much")
			out[#out + 1] = tostring(errno)
			assert(set("2.5\\n"))
			out[#out + 1] = file(CASE)
			local fd = sys.inotify()
			sys.watch(fd, BATTERY)
			out[#out + 1] = tostring(sys.poll({[fd] = {IN = true}}, 0) ~= nil and next(sys.poll({[fd] = {IN = true}}, 0) or {}) == nil)
			io.open("/ready", "w"):close()
			for _ = 1, 2 do
			  out[#out + 1] = sys.read(fd):gsub("\\n", "") .. " " .. file(BATTERY .. "/capacity")
			  io.open("/seen" .. _, "w"):close()
			end
			local f = io.open("/out", "w")
			f:write(table.concat(out, "\\n"), "\\n")
			f:close()
			""");
		boot();
		stored[0] = 490; // (before it's watched: no news of its)
		server.add(() -> machine.board().power().look());
		type("lua /watch.lua 2> /err\r");
		settle(() -> Files.exists(root().resolve("ready")) || Files.exists(root().resolve("err")) && !read(root().resolve("err")).isEmpty());
		assertThat(read(root().resolve("err"))).isEmpty();
		untilIdle();
		server.add(() -> {
			stored[0] = 480; // (between two marks)
			machine.board().power().look();
			stored[0] = 474;
			machine.board().power().look();
		});
		settle(() -> Files.exists(root().resolve("seen1")));
		untilIdle();
		server.add(() -> {
			stored[0] = 0;
			machine.board().power().look();
		});
		settle(() -> Files.exists(root().resolve("out")) && read(root().resolve("out")).endsWith("\n"));
		String notice = "MODIFY /sys/class/power_supply/BAT0/capacity ";
		assertThat(read(root().resolve("out"))).isEqualTo("1\nEINVAL\nEINVAL\n2.5\ntrue\n" + notice + "47\n" + notice + "0\n");
	}

	@Test
	void lsDashLhShowsSizesForPeopleAndColorSaysWhen() {
		file("s/a", "a");
		file("s/b", "x".repeat(1536));
		file("s/c", "x".repeat(12 * 1024 + 5));
		file("s/d/inside", "");
		boot();
		type("ls -lh /s > /o; ls --color=always /s > /c; ls --color=never /s > /n; ls --color=bogus /s 2> /bad; echo $? > /status\r");
		untilFile(root().resolve("status"), "2\n");
		assertThat(read(root().resolve("o"))).as("bytes under 1K, a tenth under 10 of a unit, whole above, rounded up (GNU's)")
			.isEqualTo("-        1 a\n-     1.5K b\n-      13K c\nd        0 d\n");
		assertThat(read(root().resolve("c"))).as("colored into a file when always").contains("\u001B[1;34md\u001B[0m");
		assertThat(read(root().resolve("n"))).doesNotContain("\u001B");
		assertThat(read(root().resolve("bad"))).isNotEmpty();
	}

	@Test
	void lsDashSSortsBySizeLargestFirst() {
		file("s/small", "a");
		file("s/big", "abcdef");
		file("s/mid", "abc");
		file("s/also", "abc");
		boot();
		type("ls -S /s > /o; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("o"))).as("largest first; ties by name").isEqualTo("big\nalso\nmid\nsmall\n");
	}

	@Test
	void aWlanCardsStrengthIsSetByItsDeviceFile() {
		var card = new com.payonel.modularcomputers.device.NetworkCard(com.payonel.modularcomputers.device.CardKind.TIER1_WLAN);
		card.idFrom(java.util.UUID::randomUUID);
		devices.put(Motherboard.exp(0), card);
		file("tx.lua", """
			local sys = require("sys")
			local card = assert(sys.open("/dev/network0"))
			local before = sys.ioctl(card, "getStrength")
			local set = sys.ioctl(card, "setStrength", 999)
			local lowered = sys.ioctl(card, "setStrength", 4)
			local out = io.open("/tx", "w")
			out:write(before, " ", set, " ", lowered)
			out:close()
			""");
		boot();
		type("lua /tx.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("tx"))).as("its tier's at first; at most its tier's; turned down").isEqualTo("16 16 4");
		assertThat(card.range()).isEqualTo(4);
	}

	/** What the tests that change the internet card's policy (one for every card) lock: tests here run side by side. */
	static final String INTERNET_POLICY = "InternetCard.policy";

	/** lua /log.lua device field...: the next item of a device's events, from its file's open on: those fields of it. */
	private static final String LOG = """
		local sys = require("sys")
		local item = assert(sys.ioctl(assert(sys.open("/dev/" .. arg[1])), "next", "events"))
		local values = {}
		for i = 2, #arg do values[#values + 1] = item[arg[i]] end
		print(table.concat(values, " "))
		""";

	@Test
	@org.junit.jupiter.api.parallel.ResourceLock(INTERNET_POLICY)
	void curlAndWgetMakeRequestsThroughTheInternetCardAndTheServersOwnMachineIsRefused() throws IOException {
		com.sun.net.httpserver.HttpServer web = com.sun.net.httpserver.HttpServer.create(
			new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
		web.createContext("/", exchange -> {
			byte[] body = switch (exchange.getRequestURI().getPath()) {
				case "/moved" -> {
					exchange.getResponseHeaders().add("Location", "/file.txt");
					exchange.sendResponseHeaders(302, -1);
					yield null;
				}
				case "/file.txt" -> "x".repeat(10_000).getBytes();
				case "/missing" -> {
					exchange.sendResponseHeaders(404, -1);
					yield null;
				}
				default -> (exchange.getRequestMethod() + " " + new String(exchange.getRequestBody().readAllBytes())).getBytes();
			};
			if (body != null) {
				exchange.sendResponseHeaders(200, body.length);
				exchange.getResponseBody().write(body);
			}
			exchange.close();
		});
		web.start();
		String url = "http://127.0.0.1:" + web.getAddress().getPort();
		TestInternet.local();
		// (a server whose body ends before the length it said)
		try (var cut = new java.net.ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress())) {
			Thread.ofVirtual().start(() -> {
				try (var socket = cut.accept()) {
					var in = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream()));
					for (String line = in.readLine(); line != null && !line.isEmpty(); line = in.readLine()) {
						// (its request's head)
					}
					socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nshort".getBytes());
				} catch (IOException e) {
					// (the test's over)
				}
			});
			var card = new com.payonel.modularcomputers.device.InternetCard();
			devices.put(Motherboard.exp(0), card);
			ticks.add(card::tick); // (its block's tick)
			boot();
			type("curl -d hi " + url + "/post > /c1; wget -q " + url + "/moved; curl -sf " + url + "/missing > /c2; echo $? > /c3; "
				+ "curl -s http://127.0.0.2:1/ > /dev/null; echo $? > /c4; touch /done\r");
			untilFile(root().resolve("done"), "");
			type("curl -s http://127.0.0.1:" + cut.getLocalPort() + "/ > /dev/null; echo $? > /c5; touch /done2\r");
			untilFile(root().resolve("done2"), "");
			assertThat(read(root().resolve("c1"))).as("a POST and its body").isEqualTo("POST hi");
			assertThat(read(root().resolve("home/file.txt"))).as("followed, named by its URL, every byte, where the shell is (home)").isEqualTo("x".repeat(10_000));
			assertThat(read(root().resolve("c3"))).as("-f: an HTTP error, no output").isEqualTo("22\n");
			assertThat(read(root().resolve("c2"))).isEmpty();
			assertThat(read(root().resolve("c4"))).as("not allowed: refused").isEqualTo("7\n");
			assertThat(read(root().resolve("c5"))).as("its body ended early: curl's own status for it").isEqualTo("18\n");
		} finally {
			TestInternet.restore();
			web.stop(0);
		}
	}

	/**
	 * The internet card's failures are one shape each (the user's): an ioctl gives its why, its errno,
	 * and the failure itself, {why, ...}, every field of its why there: a limit's of and max, a
	 * denied address's reason and value, a queue its request hasn't got; and its log's
	 * entry is the request's end: its method and URL, its why's fields flat, and its call.
	 */
	@Test
	@org.junit.jupiter.api.parallel.ResourceLock(INTERNET_POLICY)
	void theInternetCardsFailuresComeInTheirWhysShapes() {
		var card = new com.payonel.modularcomputers.device.InternetCard();
		devices.put(Motherboard.exp(0), card);
		ticks.add(card::tick); // (its block's tick)
		file("fail.lua", """
			local sys = require("sys")
			local card = assert(sys.open("/dev/internet0"))
			local url = "http://127.0.0.2:1/" -- (loopback: denied, once its thread judges it)
			local pages = {}
			for i = 1, %d do
			  pages[i] = assert(sys.ioctl(card, "request", url))
			end
			local out = io.open("/out", "w")
			local h, why, errno, f = sys.ioctl(card, "request", url)
			out:write(tostring(h), " ", why, " ", errno, " ", f.why, " ", f.of, " ", f.max, "\\n")
			local r, _, e2, f2 = sys.read(pages[1]) -- (waits until it has failed)
			out:write(tostring(r), " ", e2, " ", f2.reason, " ", f2.value, "\\n")
			local _, w3, _, f3 = sys.ioctl(pages[1], "next", "tail")
			out:write(w3, " ", f3.kind, " ", f3.value, "\\n")
			local entry = sys.ioctl(card, "next", "events")
			out:write(entry.event, " ", tostring(entry.ok), " ", entry.method, " ", entry.url, " ", entry.why, " ", entry.reason, " ", entry.value, " ",
			  entry.call.args[1], " ", entry.call.progress.status, " ", tostring(entry.failure), "\\n")
			out:close()
			""".formatted(com.payonel.modularcomputers.config.ModConfig.internetLimits().perCard()));
		boot();
		type("lua /fail.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		String err = read(root().resolve("err"));
		assertThat(java.nio.file.Files.isRegularFile(root().resolve("out"))).as(err).isTrue();
		assertThat(read(root().resolve("out"))).as(err).isEqualTo("""
			nil limit EINVAL limit open_requests %d
			nil EACCES loopback 127.0.0.2
			not_found queue tail
			request false GET http://127.0.0.2:1/ denied loopback 127.0.0.2 http://127.0.0.2:1/ 0 nil
			""".formatted(com.payonel.modularcomputers.config.ModConfig.internetLimits().perCard()));
	}

	/**
	 * A request a process leaves open is closed with its file (as a socket's connection is): a
	 * response that never ends would otherwise hold one of the card's few requests for good.
	 */
	@Test
	@org.junit.jupiter.api.parallel.ResourceLock(INTERNET_POLICY)
	void requestsAProcessLeavesOpenCloseWithItsFile() throws IOException {
		java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
		com.sun.net.httpserver.HttpServer web = com.sun.net.httpserver.HttpServer.create(
			new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
		web.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
		web.createContext("/", exchange -> {
			exchange.sendResponseHeaders(200, 0); // (a body that never ends)
			exchange.getResponseBody().write("x".getBytes());
			exchange.getResponseBody().flush();
			try {
				done.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		web.start();
		String url = "http://127.0.0.1:" + web.getAddress().getPort() + "/";
		TestInternet.local();
		try {
			var card = new com.payonel.modularcomputers.device.InternetCard();
			devices.put(Motherboard.exp(0), card);
			ticks.add(card::tick); // (its block's tick)
			file("leave.lua", """
				local sys = require("sys")
				local card = assert(sys.open("/dev/internet0"))
				for _ = 1, %d do
				  assert(sys.ioctl(card, "request", "%s"))
				end
				-- (ends without closing them)
				""".formatted(com.payonel.modularcomputers.config.ModConfig.internetLimits().perCard(), url));
			file("again.lua", """
				local sys = require("sys")
				local card = assert(sys.open("/dev/internet0"))
				local handle, why = sys.ioctl(card, "request", "%s")
				local out = io.open("/again", "w")
				out:write(handle and "taken" or tostring(why), "\\n")
				out:close()
				""".formatted(url));
			boot();
			type("lua /leave.lua; lua /again.lua\r");
			settle(() -> java.nio.file.Files.isRegularFile(root().resolve("again")) && read(root().resolve("again")).endsWith("\n")); // (written at its close)
			assertThat(read(root().resolve("again"))).as("the first program's requests closed with its file: room for another").isEqualTo("taken\n");
		} finally {
			done.countDown();
			TestInternet.restore();
			web.stop(0);
		}
	}

	@Test
	void vtdemoRunsFromUsrBinAndDrawsItsPictureOnATier3Terminal() {
		boot();
		type("vtdemo.lua > /dev/tty; echo $? > /st\r");
		untilFile(root().resolve("st"), "0\n");
		assertThat(screen.buffer().hasTiles()).as("its sixel picture").isTrue();
	}


	/** A command given in /sys as one quoted text runs, and the card's log says it from a file's open on. */
	@Test
	void anOperatorCardRunsACommandWrittenInSysAndItsLogSaysIt() {
		var card = new com.payonel.modularcomputers.device.OperatorCard();
		java.util.List<String> ran = new java.util.ArrayList<>();
		card.runWith(command -> {
			ran.add(command);
			return new com.payonel.modularcomputers.device.OperatorCard.Outcome(1, 1000, "Set the time to 1000\n", "commands.time.set.absolute");
		});
		devices.put(Motherboard.exp(0), card);
		boot();
		file("log.lua", LOG);
		type("echo '\"time set night\"' > /sys/class/operator/operator0/methods/command; lua /log.lua operator0 command message > /o &\r");
		untilIdle(); // (its log, from its open: not the one before)
		type("echo '\"/time set day\"' > /sys/class/operator/operator0/methods/command; echo $? > /st\r");
		untilFile(root().resolve("st"), "0\n");
		assertThat(ran).as("each command one argument, its / dropped").containsExactly("time set night", "time set day");
		untilFile(root().resolve("o"), "time set day Set the time to 1000\n\n");
	}


	@Test
	void dateIsTheWorldsClockOnItsCalendar() {
		long noonOfTheThirdDay = 2 * 24000 + 6000; // (game time: 0 is the first sunrise, 6000 its noon)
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
				return com.payonel.modularcomputers.machine.Chassis.BENCH.memory();
			}

			@Override
			public long time() {
				return noonOfTheThirdDay;
			}
		});
		boot();
		type("date > /d1; date +%s > /d2; date +%H:%M > /d3; date +%Q 2> /dev/null; echo $? > /done\r");
		untilFile(root().resolve("done"), "1\n");
		assertThat(read(root().resolve("d1"))).isEqualTo("Day 3 12:00:00\n");
		assertThat(read(root().resolve("d2"))).as("seconds since the epoch: game time's").isEqualTo(noonOfTheThirdDay / 20 + "\n");
		assertThat(read(root().resolve("d3"))).isEqualTo("12:00\n");
	}


	@Test
	void aBluetoothCardsLinkAndBoardAreFilesInSysAndWritingItsLinkRelinksIt() {
		com.payonel.modularcomputers.device.BluetoothCard card = new com.payonel.modularcomputers.device.BluetoothCard();
		java.util.UUID[] link = {null};
		java.util.UUID board = java.util.UUID.randomUUID();
		java.util.UUID other = java.util.UUID.randomUUID();
		card.linkIn(() -> link[0], id -> link[0] = id);
		card.boardFrom(() -> board);
		devices.put(Motherboard.exp(0), card);
		boot();
		type("cd /sys/class/bluetooth/bluetooth0; cat link board > /b1; echo " + other + " > link; cat link > /b2; echo nonsense > link; echo $? > /st; "
			+ "cat link > /b3; echo - > link; cat link > /b4; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("b1"))).isEqualTo("-\n" + board + "\n");
		assertThat(read(root().resolve("b2"))).isEqualTo(other + "\n");
		assertThat(read(root().resolve("st"))).as("no id").isEqualTo("1\n");
		assertThat(read(root().resolve("b3"))).as("as it was").isEqualTo(other + "\n");
		assertThat(read(root().resolve("b4"))).isEqualTo("-\n");
		assertThat(link[0]).as("unlinked").isNull();
	}



	@Test
	void catPassesAPipesDataOnAsItComesNotWhenItsReadFills() {
		file("feed.lua", """
			print("first")
			io.stdout:flush()
			io.read("l") -- (the pipe stays open till Enter)
			""");
		boot();
		type("lua /feed.lua | cat | head -n 1 > /m\r"); // (head ends at its line; cat goes on until it writes again)
		untilFile(root().resolve("m"), "first\n");
	}



	@Test
	void aDiskStationsDocksAreDirectoriesInSysAndItsMethodsFilesItsActions() {
		Disk target = new Disk(DiskTier.TIER_2, diskFolder("station-disk"));
		var station = new com.payonel.modularcomputers.device.DiskStation(new com.payonel.modularcomputers.device.DiskStation.Bay() {
			@Override
			public Disk disk(String which) {
				return which.equals(com.payonel.modularcomputers.device.DiskStation.TARGET) ? target : null;
			}

			@Override
			public boolean pay(int cost) {
				return true;
			}

			@Override
			public java.util.List<Path> copyImage(String image, Path folder, boolean replace) {
				return java.util.List.of();
			}
		});
		devices.put("id:station", station); // (cabled, as a station is)
		boot();
		type("cd /sys/class/disk_station/diskstation0; cat target/tier target/mode target/used target/capacity source/tier source/mode > /s; "
			+ "echo > methods/wipe; echo $? > /done\r");
		untilFile(root().resolve("done"), "0\n");
		assertThat(read(root().resolve("s"))).as("a file a value, - with no disk")
			.isEqualTo("2\nhfs\n0\n" + DiskTier.TIER_2.bytes() + "\n-\n-\n");
		assertThat(target.getMode(new Arguments(java.util.List.of())).first()).as("wiped").isEqualTo(Disk.RAW);
		target.retire();
	}


	/** A file's close waits till its disk has written it, and says why when it couldn't: closed all the same, as close(2)'s EIO. */
	@Test
	void aCloseWhoseDiskCantWriteItFails() throws Exception {
		Path folder = diskFolder("failing-disk");
		Files.writeString(folder.resolveSibling(folder.getFileName() + ".tmp"), "in the way"); // (the host can't build the new file)
		Disk failing = new Disk(DiskTier.TIER_1, folder);
		devices.put("sata:1", failing);
		boot();
		file("c.lua", """
			local sys = require("sys")
			local fd = assert(sys.open("/mnt/sata/1/f", "w"))
			assert(sys.write(fd, "data"))
			local closed, _, errno = sys.close(fd)
			local _, _, again = sys.close(fd)
			local left = assert(sys.open("/left", "w"))
			assert(sys.write(left, "its process ended\\n"))
			local out = io.open("/out", "w")
			out:write(tostring(closed), " ", errno, " ", again, "\\n")
			out:close()
			""");
		type("lua /c.lua 2> /err; echo $? > /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("out"))).isEqualTo("nil EIO EBADF\n");
		assertThat(read(root().resolve("left"))).isEqualTo("its process ended\n");
		failing.retire();
	}

	@Test
	void aDisksFileIsItsBytesByOffsetAndAFilesystemsDiskRefusesIt() {
		Path folder = diskFolder("raw-disk");
		Disk raw = new Disk(DiskTier.TIER_1, folder);
		raw.format(Disk.RAW);
		devices.put("sata:1", raw);
		boot();
		file("d.lua", """
			local sys = require("sys")
			local function put(name, text)
			  local out = io.open(name, "w")
			  out:write(tostring(text))
			  out:close()
			end
			local disk = io.open("/dev/storage1", "r+")
			disk:seek("set", 100)
			disk:write("bytes")
			disk:flush()
			disk:seek("set", 98)
			put("/raw", disk:read(9))
			put("/end", disk:seek("end"))
			disk:close()
			local fs = io.open("/dev/storage0", "r")
			local data, why, errno = fs:read(4)
			put("/hfs", tostring(data) .. " " .. tostring(errno))
			put("/done", "")
			""");
		type("lua /d.lua 2> /err; touch /done2\r");
		untilFile(root().resolve("done2"), "");
		assertThat(read(root().resolve("raw"))).as("zeros, then what it wrote").isEqualTo("\0\0bytes\0\0");
		assertThat(raw.read(new Arguments(java.util.List.of(100L, 5L))).first()).as("on the disk").isEqualTo("bytes");
		assertThat(read(root().resolve("end"))).isEqualTo(String.valueOf(DiskTier.TIER_1.bytes()));
		assertThat(read(root().resolve("hfs"))).as("a filesystem's disk refuses").endsWith("EMEDIUMTYPE");
		raw.retire();
	}

	@Test
	void pollWaitsForARedstoneChangeOrAPipesDataOrItsTime() {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(0), card); // (a card in a slot, as in a case)
		boot();
		file("p.lua", """
			local sys = require("sys")
			local function put(name, text)
			  local out = io.open(name, "w")
			  out:write(text)
			  out:close()
			end
			local r, w = sys.pipe()
			local IN = {IN = true}
			local empty = sys.poll({[r] = IN}, 0.1)
			sys.write(w, "x")
			local data = sys.poll({[r] = IN}, 0.1)
			sys.read(r)
			sys.close(w)
			local hup = sys.poll({[r] = IN}, 0.1)
			put("/pipe", tostring(next(empty) == nil) .. " " .. tostring(data[r].IN) .. " " .. tostring(hup[r].HUP))
			local fd = assert(sys.open("/dev/redstone0"))
			local attribute = assert(sys.open("/sys/class/redstone/redstone0/right/level"))
			local function right()
			  sys.lseek(attribute, 0)
			  return sys.read(attribute):match("%d+")
			end
			local before = right()
			local always = sys.poll({[attribute] = IN}, 0) -- an attribute: always readable
			local quiet = sys.poll({[fd] = {PRI = true}}, 0.1) -- nothing changed
			put("/started", "")
			local changed = sys.poll({[fd] = {PRI = true}})
			put("/polled", before .. " " .. right() .. " " .. tostring(always[attribute].IN) .. " " .. tostring(next(quiet) == nil) .. " " .. tostring(changed[fd].PRI))
			""");
		type("lua /p.lua; touch /done\r");
		settle(() -> Files.isRegularFile(root().resolve("started")));
		server.add(() -> card.sense(3, 9)); // right: 9 comes in
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("pipe"))).as("nothing, then the pipe's data, then its writer gone").isEqualTo("true true true");
		assertThat(read(root().resolve("polled"))).as("readable at once; PRI waited for the change, which the attribute read from its start shows")
			.isEqualTo("0 9 true true true");
	}

	@Test
	void aSignalWrittenInSysTakesEffectAtItsNextTickSoAPulseWorks() {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(0), card); // (a card in a slot, as in a case)
		boot();
		file("pulse.lua", """
			local sys = require("sys")
			local f = io.open("/sys/class/redstone/redstone0/front/powered", "w")
			f:write("15\\n")
			f:flush()
			local started = io.open("/started", "w")
			started:close()
			sys.sleep(0.5)
			f:write("0\\n")
			f:close()
			""");
		type("lua /pulse.lua; touch /done\r");
		settle(() -> Files.isRegularFile(root().resolve("started")) && card.output(0) == 15); // (the first line, set with the file still open, at its tick)
		untilFile(root().resolve("done"), "");
		assertThat(card.output(0)).isZero();
	}

	@Test
	void pollWaitsOnASensorAndTheKeyboardAtOnce() {
		com.payonel.modularcomputers.device.MotionSensorCard motion = new com.payonel.modularcomputers.device.MotionSensorCard();
		devices.put(Motherboard.exp(0), motion); // (a card in a slot, as in a case)
		boot();
		file("m.lua", """
			local sys = require("sys")
			local f = io.open("/dev/motion0")
			local fd = sys.fileno(f)
			local started = io.open("/started", "w")
			started:close()
			local ready = sys.poll({[0] = {IN = true}, [fd] = {PRI = true}})
			local out = io.open("/m", "w")
			out:write(tostring(ready[fd] ~= nil and ready[0] == nil), " ", sys.ioctl(fd, "next").name)
			out:close()
			""");
		type("lua /m.lua; touch /done\r");
		settle(() -> Files.isRegularFile(root().resolve("started")));
		server.add(() -> motion.sense(Map.of("event", "motion", "name", "minecraft:pig", "at", Map.of("forward", 1.5, "right", -3.0, "up", 0.0))));
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("m"))).isEqualTo("true minecraft:pig");
	}


	@Test
	void pollingADeviceFileTakesNothingAReadWouldGive() {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		com.payonel.modularcomputers.device.MotionSensorCard motion = new com.payonel.modularcomputers.device.MotionSensorCard();
		devices.put(Motherboard.exp(0), card);
		devices.put(Motherboard.exp(1), motion);
		boot();
		file("p.lua", """
			local sys = require("sys")
			local out = io.open("/got", "w")
			local sensor = assert(sys.open("/dev/motion0"))
			sys.poll({[sensor] = {PRI = true}})
			out:write(sys.ioctl(sensor, "next").name, "\\n")
			local red = assert(sys.open("/dev/redstone0"))
			sys.poll({[red] = {PRI = true}})
			local n = 0
			while next(sys.poll({[red] = {PRI = true}}, 0)) do sys.ioctl(red, "next") n = n + 1 end
			out:write(n, " ", tostring(sys.poll({[red] = {PRI = true}}, 0)[red] ~= nil), "\\n")
			out:close()
			""");
		type("lua /p.lua 2> /err; touch /done\r");
		untilIdle();
		assertThat(Files.exists(root().resolve("done")) ? read(root().resolve("err")) : "").as("still waiting").isEmpty();
		server.add(() -> motion.sense(Map.of("event", "motion", "name", "minecraft:pig", "at", Map.of("forward", 1.0, "right", 0.0, "up", 0.0))));
		settle(() -> server.isEmpty());
		untilIdle();
		server.add(() -> card.sense(3, 9));
		untilFile(root().resolve("got"), "minecraft:pig\n1 false\n");
	}

	@Test
	void aDisksChangesAreReadFromItsFilesEventsQueue() {
		Path data = dataDisk();
		boot();
		file("c.lua", """
			local sys = require("sys")
			local disk = assert(sys.open("/dev/storage1"))
			sys.poll({[disk] = {PRI = true}})
			local change = sys.ioctl(disk, "next", "events")
			local out = io.open("/got", "w")
			out:write(tostring(type(change) == "table"), "\\n")
			out:close()
			""");
		type("lua /c.lua 2> /err; touch /done\r");
		untilIdle();
		assertThat(Files.exists(root().resolve("done")) ? read(root().resolve("err")) : "").as("still waiting").isEmpty();
		Disk disk = (Disk) devices.get("sata:1");
		server.add(() -> disk.mkdir(new Arguments(java.util.List.of("/made"))));
		untilFile(root().resolve("got"), "true\n");
	}

	@Test
	void aMethodWhoseAnswerIsNoneSaysNil() {
		dataDisk();
		boot();
		file("n.lua", """
			local sys = require("sys")
			local disk = assert(sys.open("/dev/storage1"))
			local missing = sys.ioctl(disk, "stat", "/nothing")
			local made = sys.ioctl(disk, "mkdir", "/made")
			local out = io.open("/got", "w")
			out:write(tostring(missing), " ", tostring(made), "\\n")
			out:close()
			""");
		type("lua /n.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("got"))).as("none: nil; done: true").isEqualTo("nil true\n");
	}

	/**
	 * A disk's open is the board's (its handle stays in the kernel): through mcos it isn't there, its
	 * ioctl answering as a method the disk doesn't have, and its /sys lists no such method.
	 */
	@Test
	void aDisksOpenIsntOfferedThroughItsFileOrSys() {
		dataDisk();
		boot();
		file("o.lua", """
			local sys = require("sys")
			local disk = assert(sys.open("/dev/storage1"))
			local out = io.open("/got", "w")
			for _, method in ipairs({"open", "frobnicate"}) do
			  local answer = table.pack(sys.ioctl(disk, method, "/f", "w"))
			  local failure = answer[4] or {}
			  out:write(answer.n, " ", tostring(answer[1]), " ", tostring(answer[2]), " ", tostring(answer[3]), " ",
			    tostring(failure.why), " ", tostring(failure.kind), " ", tostring(failure.value), "\\n")
			end
			out:write(tostring(io.open("/sys/class/storage/storage1/methods/open") ~= nil), " ",
			  tostring(io.open("/sys/class/storage/storage1/methods/stat") ~= nil), "\\n")
			local listed = false
			for _, name in ipairs(require("devices").info("storage1").methods) do
			  listed = listed or name == "open"
			end
			out:write(tostring(listed), "\\n")
			out:close()
			""");
		type("lua /o.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("got"))).as("open answers as a method it hasn't; /sys has no open, stat still")
			.isEqualTo("4 nil not_found EINVAL not_found method open\n4 nil not_found EINVAL not_found method frobnicate\nfalse true\nfalse\n");
	}

	@Test
	void osExecuteRunsACommandThroughShAndGivesHowItEnded() {
		boot();
		file("killed.lua", """
			local sys = require("sys")
			sys.kill(sys.getpid(), "SIGTERM")
			sys.sleep(10)
			""");
		file("x.lua", """
			local out = io.open("/got", "w")
			local function show(...) local t = table.pack(...) for i = 1, t.n do t[i] = tostring(t[i]) end out:write(table.concat(t, " "), "\\n") end
			show(os.execute())
			show(os.execute("touch /made"))
			show(os.execute("false"))
			show(os.execute("lua /killed.lua"))
			out:close()
			""");
		type("lua /x.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(Files.exists(root().resolve("made"))).as("the command ran").isTrue();
		assertThat(read(root().resolve("got"))).isEqualTo("true\ntrue exit 0\nnil exit 1\nnil exit 143\n");
	}

	@Test
	void controlCDuringOsExecuteIsTheCommandsNotTheCallers() {
		boot();
		file("x.lua", """
			local ok, how, status = os.execute("sleep 100")
			local out = io.open("/got", "w")
			out:write(tostring(ok), " ", tostring(how), " ", tostring(status), "\\n")
			out:close()
			""");
		type("lua /x.lua\r");
		untilIdle();
		type("\u0003"); // ^C: the sleeping command's (and its shell's), not the caller's
		untilFile(root().resolve("got"), "nil signal SIGINT\n");
	}

	@Test
	void rawReadsWaitAsVminAndVtimeSay() {
		boot();
		file("r.lua", """
			local sys = require("sys")
			local out = io.open("/got", "w")
			local saved = sys.ioctl(0, "TCGETS")
			local function mode(min, time)
			  sys.ioctl(0, "TCSETS", {icanon = false, echo = false, vmin = min, vtime = time})
			end
			mode(0, 0)
			local start = sys.uptime()
			out:write("now ", tostring(sys.read(0, 10)), " ", tostring(sys.uptime() - start < 0.2), "\\n")
			mode(0, 5)
			start = sys.uptime()
			local got = sys.read(0, 10)
			out:write("timed ", tostring(got), " ", tostring(sys.uptime() - start >= 0.45), "\\n")
			mode(3, 0)
			io.open("/ready3", "w"):close() -- (the test types once the read waits)
			out:write("three ", tostring(sys.read(0, 10)), "\\n")
			mode(5, 2)
			io.open("/ready5", "w"):close()
			out:write("gap ", tostring(sys.read(0, 10)), "\\n")
			sys.ioctl(0, "TCSETS", saved)
			out:close()
			""");
		type("lua /r.lua 2> /err; touch /done\r");
		settle(() -> Files.isRegularFile(root().resolve("ready3")));
		untilIdle();
		// (it waits for three bytes: two, then the third)
		type("ab");
		untilIdle();
		type("c");
		settle(() -> Files.isRegularFile(root().resolve("ready5")));
		untilIdle();
		type("xy"); // (five wanted: two come, and a fifth of a second passes)
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("got"))).isEqualTo("now  true\ntimed  true\nthree abc\ngap xy\n");
	}

	@Test
	void sttyGSettingsComeBackAsTheyWere() {
		boot();
		file("g.lua", """
			local sys = require("sys")
			local before = sys.ioctl(0, "TCGETS")
			local saved = io.popen("stty -g"):read("l")
			os.execute("stty raw -echo min 0 time 7")
			local changed = sys.ioctl(0, "TCGETS")
			os.execute("stty " .. saved)
			local after = sys.ioctl(0, "TCGETS")
			local same = true
			for name, value in pairs(before) do
			  same = same and after[name] == value
			end
			local out = io.open("/got", "w")
			out:write(tostring(changed.vtime), " ", tostring(changed.icanon), " ", tostring(same), "\\n")
			out:close()
			""");
		type("lua /g.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("got"))).isEqualTo("7 false true\n");
	}

	@Test
	void lineEditingOverWideCharactersKeepsTheCursorWhereTheScreenHasIt() {
		boot();
		untilIdle();
		type("echo ");
		screen.type("中文"); // (as a player types them: UTF-8, two cells each)
		untilIdle();
		int start = "~ $ echo ".length();
		assertThat(screen.cursor().column()).as("after 中文: four cells on").isEqualTo(start + 4);
		type("\u001B[D"); // left: over 文, two cells back
		untilIdle();
		assertThat(screen.cursor().column()).isEqualTo(start + 2);
		type("x");
		untilIdle();
		assertThat(screen.cursor().column()).isEqualTo(start + 3);
		assertThat(screen.buffer().get(start, screen.cursor().row())).isEqualTo(0x4E2D);
		assertThat(screen.buffer().get(start + 2, screen.cursor().row())).isEqualTo('x');
		assertThat(screen.buffer().get(start + 3, screen.cursor().row())).isEqualTo(0x6587);
		type("\u0005 > /o\r"); // ^E, to the end: the line's as it shows
		untilFile(root().resolve("o"), "中x文\n");
	}

	@Test
	void aCombiningMarkTypedJoinsItsLetterForTheCursor() {
		boot();
		untilIdle();
		type("echo e");
		screen.type("\u0301"); // a combining acute: on the e
		type("x");
		untilIdle();
		int start = "~ $ echo ".length();
		assertThat(screen.cursor().column()).as("é is one cell").isEqualTo(start + 2);
		type("\u001B[D\u001B[D\u007F"); // left twice (over x, over é), then nothing to erase before: still all there
		type("\u0005\u007F\u007F > /o\r"); // to the end, erase x and é (with its mark, as one)
		untilFile(root().resolve("o"), "\n");
	}

	@Test
	void inotifyTellsOfChangesOnADiskAndInTmp() {
		boot();
		file("n.lua", """
			local sys = require("sys")
			local fd = sys.inotify()
			sys.watch(fd, "/data.txt")
			sys.watch(fd, "/tmp")
			local function write(name, text)
			  local f = io.open(name, "w")
			  f:write(text)
			  f:close()
			end
			write("/data.txt", "one")
			write("/other.txt", "unwatched")
			write("/tmp/t", "x")
			os.rename("/tmp/t", "/tmp/u")
			local seen = {}
			while sys.poll({[fd] = {IN = true}}, 0.5)[fd] do
			  seen[#seen + 1] = sys.read(fd)
			end
			write("/seen", table.concat(seen))
			""");
		type("lua /n.lua; touch /done\r");
		untilFile(root().resolve("done"), "");
		String seen = read(root().resolve("seen"));
		assertThat(seen.lines()).contains("CREATE /tmp/t", "MODIFY /tmp/t", "MOVED_FROM /tmp/t", "MOVED_TO /tmp/u", "MODIFY /data.txt")
			.noneMatch(line -> line.contains("other.txt"));
	}

	@Test
	void theKernelsViewOfTheBusCatchesUpWithAHotPlug() {
		boot();
		type("lsdev > /before\r");
		settle(() -> Files.isRegularFile(root().resolve("before")) && read(root().resolve("before")).contains("storage0"));
		assertThat(read(root().resolve("before"))).doesNotContain("storage1");
		devices.put("sata:1", new Disk(DiskTier.TIER_1, diskFolder("late")));
		TestBus.of(machine, devices);
		untilIdle();
		type("lsdev > /after\r");
		settle(() -> Files.isRegularFile(root().resolve("after")) && read(root().resolve("after")).contains("storage1"));
	}

	@Test
	void lsIntoAFileIsOneNameALineAndFreeSaysTheMemory() {
		boot();
		type("ls / > /listing; free > /mem\r");
		settle(() -> Files.isRegularFile(root().resolve("mem")) && read(root().resolve("mem")).contains("Mem:"));
		assertThat(read(root().resolve("listing"))).contains("bin\n", "dev\n", "lib\n");
		assertThat(read(root().resolve("mem")).lines().toList()).hasSize(2);
	}

	@Test
	void theEditorWritesWhatsTyped() {
		boot();
		type("edit /notes.txt\r");
		untilIdle();
		type("first\rsecond\rthird"); // three lines
		type("\u001B[A\u000B"); // up, ^K: "second" cut
		type("\u001B[B\u0015"); // down (past the end: the last line), ^U: pasted above it
		type("\u000F\r"); // ^O, Enter: written under its name
		type("\u0018"); // ^X
		untilFile(root().resolve("notes.txt"), "first\nsecond\nthird\n");
		untilIdle();
		type("touch /back\r"); // the shell has the terminal again
		untilFile(root().resolve("back"), "");
	}

	@Test
	void aProgramMakesDirectoriesAndWritesReadsAndRenamesFiles() {
		file("t.lua", """
			local fs = require("fs")
			assert(fs.mkdir("/out/deep", true))
			local f = assert(io.open("/out/deep/a.txt", "w"))
			f:write("hello ", 42, "\\n")
			f:close()
			local g = assert(io.open("/out/deep/a.txt"))
			local line = g:read("l")
			g:close()
			assert(os.rename("/out/deep/a.txt", "/out/b.txt"))
			local missing, why, errno = io.open("/out/deep/a.txt")
			local h = assert(io.open("/out/result", "w"))
			h:write(line, "|", tostring(fs.isdir("/out")), "|", #fs.list("/out/deep"), "|", errno)
			h:close()
			""");
		boot();
		type("/t.lua\r");
		untilFile(root().resolve("out/result"), "hello 42|true|0|ENOENT");
		assertThat(read(root().resolve("out/b.txt"))).isEqualTo("hello 42\n");
	}

	@Test
	void theShellPipesAndRedirects() {
		boot();
		type("echo hello  world | cat | cat > /piped; ls / > /listing; cat /nothing 2> /err; echo $? >> /piped\r");
		untilFile(root().resolve("piped"), "hello world\n1\n");
		assertThat(read(root().resolve("listing"))).contains("bin\n").contains("dev\n").contains("tmp\n");
		assertThat(read(root().resolve("err"))).contains("No such file or directory");
	}

	@Test
	void anotherDiskIsMountedUnderMnt() throws Exception {
		Path data = dataDisk();
		Files.createDirectories(data);
		Files.writeString(data.resolve("hello.txt"), "from the other disk");
		boot();
		type("cp /mnt/sata/1/hello.txt /copied; echo x > /mnt/sata/1/new; mv /copied /mnt/sata/1/moved\r");
		untilFile(data.resolve("moved"), "from the other disk");
		settle(() -> !Files.exists(root().resolve("copied"))); // moved across disks: copied, then removed
		assertThat(read(data.resolve("new"))).isEqualTo("x\n");
	}

	@Test
	void aDiskAddedWhileItRunsIsMounted() {
		boot();
		Path data = dataDisk();
		TestBus.of(machine, devices); // plugged in: the bus's interrupt
		untilIdle();
		type("echo hot > /mnt/sata/1/plugged\r");
		untilFile(data.resolve("plugged"), "hot\n");
	}

	@Test
	void ctrlCEndsABusyCommandAndTheKernelClosesWhatItHad() {
		file("busy.lua", """
			local f = assert(io.open("/kept", "w"))
			f:write("kept")
			f:flush() -- in the kernel's hands now (a buffer in the process is lost with it)
			io.open("/ready", "w"):close()
			while true do end
			""");
		boot();
		type("/busy.lua\r");
		untilFile(root().resolve("ready"), "");
		type("\u0003");
		untilFile(root().resolve("kept"), "kept"); // closed as the process ended: its writes are on the disk
		type("touch /alive\r"); // the shell lived on
		untilFile(root().resolve("alive"), "");
	}

	/** A killed process is dropped where it stopped: a __close it has pending would run in the kernel (mcos hung). */
	@Test
	void aProcessKilledWhileItHadYieldedRunsNoneOfItsCode() {
		file("yielded.lua", """
			local x <close> = setmetatable({}, {__close = function()
			  while true do end
			end})
			io.open("/ready", "w"):close()
			while true do coroutine.yield() end -- (at its top: it gives up its turn)
			""");
		boot();
		type("/yielded.lua &\r");
		untilFile(root().resolve("ready"), "");
		type("kill -9 $!; touch /after\r");
		untilFile(root().resolve("after"), ""); // (mcos went on)
	}

	@Test
	void aBusyBackgroundProgramDoesntStopTheShell() {
		file("spin.lua", """
			io.open("/spinning", "w"):close()
			while true do end
			""");
		boot();
		type("/spin.lua &\r");
		untilFile(root().resolve("spinning"), "");
		type("touch /meanwhile\r"); // preempted: the shell and touch run while it spins
		untilFile(root().resolve("meanwhile"), "");
		type("\u0003touch /still\r"); // ^C doesn't reach it (a background job ignores it); halt ends it
		untilFile(root().resolve("still"), "");
		type("halt\r");
		untilOff();
	}

	@Test
	void requireFindsModulesInLibAndTmpIsInMemory() {
		file("lib/greeting.lua", """
			return {text = "hi from a module"}
			""");
		file("t.lua", """
			local greeting = require("greeting")
			local f = assert(io.open("/tmp/note", "w"))
			f:write(greeting.text)
			f:close()
			local text = io.open("/tmp/note"):read("a")
			local out = assert(io.open("/result", "w"))
			out:write(text, "|", tostring(require("greeting") == greeting))
			out:close()
			""");
		boot();
		type("/t.lua; sleep 0.1; touch /slept\r");
		untilFile(root().resolve("result"), "hi from a module|true");
		untilFile(root().resolve("slept"), "");
		assertThat(root().resolve("tmp")).as("/tmp is the kernel's memory, not the disk").doesNotExist();
	}

	/** One tier 1 stick (1 MiB): mcos with its shell and a pipeline. */
	@Test
	void aPipelineRunsOnOneTier1Stick() {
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
				return java.util.List.of(new Board.MemoryInfo(0, 1, com.payonel.modularcomputers.machine.MemoryTier.TIER_1.bytes()));
			}
		});
		file("count.lua", """
			collectgarbage()
			print(math.floor(collectgarbage("count")) .. " KiB")
			""");
		boot();
		type("echo a | cat | cat > /x; /count.lua | cat > /used\r");
		untilFile(root().resolve("x"), "a\n");
		settle(() -> Files.isRegularFile(root().resolve("used")) && read(root().resolve("used")).endsWith("KiB\n"));
		System.out.println("mcos, a shell and a pipeline of two: " + read(root().resolve("used")).strip() + " in the VM");
	}

	@Test
	void theShellExpandsAndSubstitutesAndKeepsStatus() {
		file("t.sh", """
			X=hello
			echo "$X world" > /o1
			echo $(echo inner $(echo nested)) `echo back` > /o2
			Y="a   b"
			echo $Y > /o3
			echo "$Y" >> /o3
			echo ${UNSET:-dflt} ${#X} ${X:+set} "${UNSET}" > /o4
			false; echo $? > /o5
			true && echo and >> /o5
			false || echo or >> /o5
			false && echo no >> /o5
			false && echo no || echo yes >> /o5
			! false && echo negated >> /o5
			nosuchcmd 2> /dev/null; echo $? >> /o5
			/bin 2> /dev/null; echo $? >> /o5
			cat /missing 2> /dev/null; echo $? >> /o5
			cd /tmp; pwd > /o6; cd / ; pwd >> /o6
			A=1 sh -c 'echo $A' > /o7
			echo "[$A]" >> /o7
			sh -c 'echo $0 $# $1 "$2"' name one "two words" > /o8
			echo one | cat | wc 2> /dev/null; echo $? > /o9
			""");
		boot();
		type("sh /t.sh; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("o1"))).isEqualTo("hello world\n");
		assertThat(read(root().resolve("o2"))).as(() -> screen()).isEqualTo("inner nested back\n");
		assertThat(read(root().resolve("o3"))).as("unquoted: split into fields; quoted: as it is").isEqualTo("a b\na   b\n");
		assertThat(read(root().resolve("o4"))).isEqualTo("dflt 5 set \n");
		assertThat(read(root().resolve("o5"))).as(() -> screen()).isEqualTo("1\nand\nor\nyes\nnegated\n127\n126\n1\n");
		assertThat(read(root().resolve("o6"))).isEqualTo("/tmp\n/\n");
		assertThat(read(root().resolve("o7"))).as("A=1 cmd: that command's only").isEqualTo("1\n[]\n");
		assertThat(read(root().resolve("o8"))).isEqualTo("name 2 one two words\n");
		assertThat(read(root().resolve("o9"))).as("a pipeline's status is its last command's").isEqualTo("127\n");
	}

	@Test
	void redirectionsAreMadeBeforeTheCommandIsLookedFor() {
		boot();
		type("nosuch > /made 2> /err; echo $? > /st\r");
		untilFile(root().resolve("st"), "127\n");
		assertThat(root().resolve("made")).as("made (empty), though the command never ran").isRegularFile();
		assertThat(read(root().resolve("made"))).isEmpty();
		assertThat(read(root().resolve("err"))).as("not found: said on the command's own stderr").isNotEmpty();
	}

	@Test
	void theShellGlobs() throws Exception {
		for (String name : new String[] {"a.txt", "b.txt", "c.lua", ".hidden"}) {
			file("g/" + name, "");
		}
		boot();
		type("cd /g; echo * > /r1; echo *.txt ?.lua > /r2; echo [!a]* [[:alpha:]].lua > /r3;"
			+ " echo \"*.txt\" '*' \\*.txt none* .h* > /r4; echo /g/*.lua > /r5\r");
		untilFile(root().resolve("r5"), "/g/c.lua\n");
		assertThat(read(root().resolve("r1"))).as("no dot files").isEqualTo("a.txt b.txt c.lua\n");
		assertThat(read(root().resolve("r2"))).isEqualTo("a.txt b.txt c.lua\n");
		assertThat(read(root().resolve("r3"))).isEqualTo("b.txt c.lua c.lua\n");
		assertThat(read(root().resolve("r4"))).as("quoted: no glob; no match: the word").isEqualTo("*.txt * *.txt none* .hidden\n");
	}

	@Test
	void grepHeadAndTail() {
		file("f", "alpha\nbeta\nGamma\ndelta\nepsilon\nbbc\n");
		boot();
		type("grep -n a /f > /r1; grep -c b /f > /r2; grep -v a /f > /r3; cat /f | grep -i GAMMA > /r4;"
			+ " grep -E '^b+c$' /f > /r5; grep zzz /f; echo $? > /r6; head -n 2 /f > /r7; tail -n 2 /f > /r8;"
			+ " tail -n +5 /f > /r9; grep -l eta /f /f > /r10\r");
		untilFile(root().resolve("r10"), "/f\n/f\n");
		assertThat(read(root().resolve("r1"))).isEqualTo("1:alpha\n2:beta\n3:Gamma\n4:delta\n");
		assertThat(read(root().resolve("r2"))).isEqualTo("2\n");
		assertThat(read(root().resolve("r3"))).isEqualTo("epsilon\nbbc\n");
		assertThat(read(root().resolve("r4"))).isEqualTo("Gamma\n");
		assertThat(read(root().resolve("r5"))).isEqualTo("bbc\n");
		assertThat(read(root().resolve("r6"))).as("no line selected").isEqualTo("1\n");
		assertThat(read(root().resolve("r7"))).isEqualTo("alpha\nbeta\n");
		assertThat(read(root().resolve("r8"))).isEqualTo("epsilon\nbbc\n");
		assertThat(read(root().resolve("r9"))).isEqualTo("epsilon\nbbc\n");
	}

	@Test
	void aProgramsErrorIsReportedWithItsStackTraceback() {
		file("crash.lua", """
			local function inner()
			  error("boom")
			end
			inner()
			""");
		file("refuse.lua", """
			return false, "nope"
			""");
		boot();
		type("/crash.lua 2> /err; echo $? > /st; /refuse.lua 2> /err2; echo $? >> /st\r");
		untilFile(root().resolve("st"), "1\n1\n");
		assertThat(read(root().resolve("err")))
			.contains("/crash.lua:2: boom", "stack traceback:", "/crash.lua:2: in", "/crash.lua:4: in")
			.as("the loader's own frames are cut").doesNotContain("/lib/ld.lua");
		assertThat(read(root().resolve("err2"))).isEqualTo("nope\n");
	}

	@Test
	void statOnADiskSaysEachTypeWithItsSizeAndALinksTarget() {
		file("real/a.txt", "through\n");
		file("t.lua", """
			local sys = require("sys")
			assert(sys.symlink("real", "/rel"))
			local out = assert(io.open("/r", "w"))
			for _, at in ipairs({{"/real/a.txt"}, {"/real"}, {"/rel"}, {"/rel", true}}) do
			  local st = assert((at[2] and sys.lstat or sys.stat)(at[1]))
			  out:write(st.type, " ", st.size, " ", tostring(st.target), " ", math.type(st.modified), "\\n")
			end
			out:close()
			""");
		boot();
		type("/t.lua\r");
		untilFile(root().resolve("r"), "file 8 nil integer\ndirectory 0 nil integer\ndirectory 0 nil integer\nlink 4 real integer\n");
	}

	@Test
	void symbolicLinksAreKeptByTheDiskAndFollowedByTheKernel() {
		file("real/a.txt", "through\n");
		file("t.lua", """
			local sys = require("sys")
			local out = assert(io.open("/r", "w"))
			out:write(tostring(sys.readlink("/rel")), "|", sys.lstat("/rel").type, "|", sys.stat("/rel").type, "|",
			  tostring(select(3, sys.stat("/loop"))), "|", sys.realpath("/rel/a.txt"), "|", tostring(select(3, sys.link("/real/a.txt", "/hard"))))
			out:close()
			""");
		boot();
		type("ln -s real /rel; ln -s /tmp /tmplink; ln -s loop /loop; echo new > /rel/b.txt\r");
		untilIdle();
		type("echo over /tmplink > /tmplink/c; cat /tmp/c > /r2; cat /rel/a.txt > /r3; ln -s gone /dangle\r");
		untilIdle();
		type("echo made > /dangle; ls -l / > /r4; /t.lua; cd /rel; pwd > /r5; cd /\r");
		untilIdle();
		type("mkdir /d; ln -s /real /d/in; rm -r /d; rm /rel; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("real/b.txt"))).as("written through a link").isEqualTo("new\n");
		assertThat(read(root().resolve("r2"))).as("a link to another filesystem").isEqualTo("over /tmplink\n");
		assertThat(read(root().resolve("r3"))).isEqualTo("through\n");
		assertThat(read(root().resolve("gone"))).as("a link to nothing makes its target").isEqualTo("made\n");
		assertThat(read(root().resolve("r4"))).contains("dangle -> gone", "tmplink -> /tmp");
		assertThat(read(root().resolve("r"))).isEqualTo("real|link|directory|ELOOP|/real/a.txt|EPERM");
		assertThat(read(root().resolve("r5"))).as("cd through a link: the real path").isEqualTo("/real\n");
		assertThat(root().resolve("real/a.txt")).as("rm -r never follows a link").exists();
		assertThat(root().resolve("rel")).as("rm takes the link, not what it points to").doesNotExist();
		assertThat(root().resolve("real")).exists();
	}

	@Test
	void findDuTreeYesTimeUptimeMktempAndLsdev() {
		file("w/a.txt", "x".repeat(1500));
		file("w/s/b.lua", "y");
		file("w/s/.h", "");
		boot();
		type("find /w -name '*.lua' > /r1; find /w -type d > /r2; find /w -mindepth 1 -maxdepth 1 -not -name s > /r3\r");
		untilIdle();
		type("du /w > /r4; du -s -b /w > /r5; tree /w > /r6; yes hi | head -n 3 > /r7\r");
		untilIdle();
		type("time true 2> /r8; uptime > /r9; mktemp > /r10; mktemp -d -p /w dXXX > /r11; lsdev > /r12; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("r1"))).isEqualTo("/w/s/b.lua\n");
		assertThat(read(root().resolve("r2"))).isEqualTo("/w\n/w/s\n");
		assertThat(read(root().resolve("r3"))).isEqualTo("/w/a.txt\n");
		assertThat(read(root().resolve("r4"))).as("1 KiB blocks").isEqualTo("1\t/w/s\n3\t/w\n");
		assertThat(read(root().resolve("r5"))).isEqualTo("1501\t/w\n");
		assertThat(read(root().resolve("r6"))).isEqualTo("/w\n├── a.txt\n└── s\n    └── b.lua\n\n1 directory, 2 files\n");
		assertThat(read(root().resolve("r7"))).isEqualTo("hi\nhi\nhi\n");
		assertThat(read(root().resolve("r8"))).matches("\nreal\t0m\\d\\.\\d{3}s\n");
		assertThat(read(root().resolve("r9"))).matches(" up \\d+ min\n");
		assertThat(read(root().resolve("r10"))).matches("/tmp/tmp\\.[A-Za-z0-9]{10}\n");
		String dir = read(root().resolve("r11")).strip();
		assertThat(dir).matches("/w/d[A-Za-z0-9]{3}");
		assertThat(root().resolve(dir.substring(1))).isDirectory();
		assertThat(read(root().resolve("r12"))).startsWith("NAME").contains("storage0", "sata:0");
	}

	@Test
	void commandRunsPastAliasesAndSaysHowNamesWouldRun() {
		file("w/f", "");
		boot();
		type("alias ls='echo aliased'\r"); // (an alias counts from the next line read, as POSIX has it)
		untilIdle();
		type("ls > /r1; command ls /w > /r2; command -v ls cd sh nosuch > /r3; echo $? >> /r3\r");
		untilFile(root().resolve("r3"), "alias ls='echo aliased'\ncd\n/bin/sh\n1\n");
		assertThat(read(root().resolve("r1"))).isEqualTo("aliased\n");
		assertThat(read(root().resolve("r2"))).isEqualTo("f\n");
	}

	@Test
	void tabCompletesCommandsAndFileNamesInTheShellAndLuaNamesInTheRepl() {
		file("w/long name.txt", "spaced\n");
		file("w/other", "");
		boot();
		type("ec\t hi > /r1; cat /w/lo\t > /r2\r");
		untilFile(root().resolve("r2"), "spaced\n");
		assertThat(read(root().resolve("r1"))).as("the command completed").isEqualTo("hi\n");
		type("lua\r");
		untilIdle();
		type("t = {3, 1, k = \"v\"}\r");
		untilIdle();
		type("io.op\t'/r3', 'w'):write(require('serialization').serialize(t)):close()\r");
		untilIdle();
		type("\4");
		untilIdle();
		assertThat(read(root().resolve("r3"))).as("io.op completed to io.open(; tables serialize").isEqualTo("{3, 1, k = \"v\"}");
	}

	@Test
	void lessPagesAndQuitsAndIntoAFileIsCat() {
		file("f", "one\ntwo\n");
		boot();
		type("less /f > /r1; cat /f | less > /r2\r");
		untilFile(root().resolve("r2"), "one\ntwo\n");
		assertThat(read(root().resolve("r1"))).isEqualTo("one\ntwo\n");
		type("less /f\r");
		untilIdle();
		type("G/two\rq");
		untilIdle();
		type("touch /done\r");
		untilFile(root().resolve("done"), "");
	}

	@Test
	void manFormatsAManPage() {
		file("usr/share/man/man1/t.1", """
			.TH T 1
			.SH NAME
			t \\- a test
			.SH OPTIONS
			.TP
			.B \\-x
			does x
			.PP
			Some words that are filled into one line.
			.nf
			kept   as is
			.fi
			""");
		boot();
		type("man t > /r; man nosuch 2> /dev/null; echo $? > /st\r");
		untilFile(root().resolve("st"), "16\n");
		assertThat(read(root().resolve("r"))).contains("NAME\n       t - a test\n", "OPTIONS\n       -x     does x\n",
			"       Some words that are filled into one line.\n", "       kept   as is\n", "T(1)");
	}

	@Test
	void anAssignmentsStatusIsItsSubstitutions() {
		boot();
		type("false; x=$(false); echo $? > /r; true; y=1; echo $? >> /r\r");
		untilFile(root().resolve("r"), "1\n0\n");
	}

	@Test
	void backgroundListsAliasesBuiltinAssignmentsReadAndDollarStarAsPosixHasThem() {
		file("in1", "a:b:c\n");
		file("in2", "  one   two  three  \n");
		file("in3", "a\\ b c\n");
		boot();
		// a whole && || list in the background; y runs (x failed)
		type("true && echo a > /b1 &\r");
		untilIdle();
		type("false || echo y > /b2 &\r");
		untilFile(root().resolve("b2"), "y\n");
		untilFile(root().resolve("b1"), "a\n");
		// an alias's operators; a quoted name isn't one; a blank at its end makes the next word a name
		type("alias c='echo hi | cat > /a1'; alias e='echo '; alias w=world\r");
		untilIdle();
		type("c; 'c' 2> /dev/null; echo $? > /a2; e w > /a3\r");
		untilFile(root().resolve("a3"), "world\n");
		assertThat(read(root().resolve("a1"))).isEqualTo("hi\n");
		assertThat(read(root().resolve("a2"))).isEqualTo("127\n");
		// assignments before a builtin: only while it runs, but for a special builtin
		type("X=old; X=new cd /; echo $X > /c1; X=b export Z=1; echo $X > /c2\r");
		untilFile(root().resolve("c2"), "b\n");
		assertThat(read(root().resolve("c1"))).isEqualTo("old\n");
		// read splits on IFS (IFS=: just for it), trims blanks, the last takes the rest; \ quotes
		type("IFS=: read x y < /in1; echo \"$x|$y\" > /d1; read p q < /in2; echo \"[$p][$q]\" > /d2\r");
		untilFile(root().resolve("d2"), "[one][two  three]\n");
		assertThat(read(root().resolve("d1"))).isEqualTo("a|b:c\n");
		type("read u v < /in3; echo \"[$u][$v]\" > /d3; read -r u v < /in3; echo \"[$u][$v]\" > /d4\r");
		untilFile(root().resolve("d4"), "[a\\][b c]\n");
		assertThat(read(root().resolve("d3"))).isEqualTo("[a b][c]\n");
		// "$*" joins with IFS's first character
		type("sh -c 'IFS=:; echo \"$*\" > /f1' x a b c\r");
		untilFile(root().resolve("f1"), "a:b:c\n");
	}

	@Test
	void anUnsetParameterWithColonQuestionEndsAScriptButNotAnInteractiveShell() {
		boot();
		type("sh -c 'echo ${NOPE:?gone}; touch /e1' 2> /dev/null; echo $? > /e2\r");
		untilFile(root().resolve("e2"), "1\n");
		assertThat(root().resolve("e1")).doesNotExist();
		type("echo ${NOPE:?x} 2> /dev/null; touch /e3\r");
		untilFile(root().resolve("e3"), "");
	}

	@Test
	void grepCaseClassesWithIAndTailFollows() {
		file("log", "first\n");
		boot();
		type("echo Hello | grep -i '[[:upper:]]ello' > /g1; echo a1 | grep '[[:digit:]]' >> /g1; tail -x 2> /dev/null; echo $? > /h1\r");
		untilFile(root().resolve("h1"), "1\n");
		assertThat(read(root().resolve("g1"))).isEqualTo("Hello\na1\n");
		// (into /tmp: a file on a disk shows its writes at close, and tail -f keeps it open)
		type("tail -f /log > /tmp/out &\r");
		untilIdle();
		type("echo more >> /log\r");
		untilIdle(); // (no timer: tail has shown it by the time mcos is idle again)
		type("cp /tmp/out /h2\r");
		untilFile(root().resolve("h2"), "first\nmore\n");
		type("kill $!\r");
		untilIdle();
	}

	@Test
	void fixesFoundByTheFootprintAudit() {
		file("t.lua", """
			local sys, fs = require("sys"), require("fs")
			local out = {}
			local function say(...) out[#out + 1] = table.concat({...}, " ") end
			-- a file under a directory that isn't there: ENOENT, and nothing made (tmpfs)
			local _, _, e1 = sys.open("/tmp/nodir/file", "w")
			say("nodir", tostring(e1), tostring(sys.stat("/tmp/nodir") ~= nil))
			-- the open's mode is enforced for every file, devices too
			local r = sys.open("/dev/null", "r")
			local w = sys.open("/dev/null", "w")
			say("modes", tostring(select(3, sys.write(r, "x"))), tostring(select(3, sys.read(w, 1))))
			-- a glob's \\d is the letter d
			say("glob", tostring(string.find("d", fs.pattern([[\\d*]])) ~= nil), tostring(string.find("1", fs.pattern([[\\d*]])) ~= nil))
			-- os.remove takes a link, never what it points to
			sys.symlink("/tmp", "/lk")
			say("remove", tostring(os.remove("/lk")), tostring(sys.stat("/tmp") ~= nil))
			-- io.lines with several formats gives them all
			io.open("/two", "w"):write("a\\nb\\n"):close()
			for x, y in io.lines("/two", "l", "l") do say("lines", x, y) end
			-- an orphan that had ended is reaped (no zombie left)
			local zombies = 0
			for _, p in ipairs(sys.processes()) do
			  if p.state == "zombie" then zombies = zombies + 1 end
			end
			say("zombies", zombies)
			io.open("/r", "w"):write(table.concat(out, "\\n")):close()
			""");
		file("orphan.lua", """
			require("sys").spawn("/bin/true", {})
			require("sys").sleep(0.3) -- (the child ends: a zombie, never waited for)
			""");
		file("fd1.lua", """
			io.stderr:write(tostring(select(3, require("sys").write(1, "x"))))
			""");
		file("crash.lua", "local function f() error('boom') end f()\n");
		boot();
		type("/orphan.lua; /t.lua 2> /terr; /fd1.lua >&- 2> /r2; pwd >&- 2> /r3; echo $? >> /r3\r");
		settle(() -> Files.isRegularFile(root().resolve("r3")) && read(root().resolve("r3")).endsWith("1\n"));
		type("lua /crash.lua 2> /r4; echo \"a\\\r");
		untilIdle();
		type("b\" > /r5\r");
		untilFile(root().resolve("r5"), "ab\n");
		assertThat(root().resolve("r")).as(() -> read(root().resolve("terr"))).exists();
		assertThat(read(root().resolve("r"))).isEqualTo(String.join("\n", "nodir ENOENT false", "modes EBADF EBADF",
			"glob true false", "remove true true", "lines a b", "zombies 0"));
		assertThat(read(root().resolve("r2"))).as("n>&- closes it in the child").isEqualTo("EBADF");
		assertThat(read(root().resolve("r3"))).as("a builtin's closed stdout").contains("write error: Bad file descriptor").endsWith("1\n");
		assertThat(read(root().resolve("r4"))).as("lua's own frames are cut").contains("/crash.lua:1").doesNotContain("/bin/lua:");
	}

	@Test
	void fieldSplittingIsPosixs() {
		file("args.lua", """
			local out = assert(io.open("/r", "a"))
			out:write(select("#", ...), ":", table.concat({...}, "|"), "\\n")
			out:close()
			""");
		boot();
		type("a='a::b'; b=':a'; c='a:'; d='  x  y  '; IFS=:; /args.lua $a; /args.lua $b; /args.lua $c\r");
		untilIdle();
		type("unset IFS; /args.lua $d; /args.lua x${d}y; touch /done\r");
		untilFile(root().resolve("done"), "");
		// two IFS characters that aren't white space make an empty field; one at the start does too, one
		// at the end doesn't; white space runs separate, and at an expansion's ends end the word's field
		assertThat(read(root().resolve("r"))).isEqualTo("3:a||b\n2:|a\n1:a\n2:x|y\n4:x|x|y|y\n");
	}

	@Test
	void everyCommandHasAManPageThatRenders() {
		file("t.lua", """
			local fs = require("fs")
			local out = assert(io.open("/r", "w"))
			for _, entry in ipairs(assert(fs.list("/bin"))) do
			  local pipe = assert(io.popen("man " .. entry.name))
			  local text = pipe:read("a")
			  local ok = pipe:close()
			  if not ok or not string.find(text, "NAME\\n       " .. entry.name, 1, true) then
			    out:write(entry.name, " ")
			  end
			end
			out:write("done")
			out:close()
			""");
		boot();
		type("/t.lua\r");
		untilFile(root().resolve("r"), "done");
	}

	@Test
	void binLuaIsLuasStandaloneInterpreter() {
		file("s.lua", """
			local out = assert(io.open("/r1", "w"))
			out:write(arg[0], " ", arg[-1], " ", table.concat({...}, ","), " ", tostring(greeting))
			out:close()
			return 7
			""");
		file("lib/greet.lua", """
			return "hi"
			""");
		file("in.lua", """
			io.open("/r3", "w"):write("from stdin"):close()
			""");
		boot();
		type("lua -l greeting=greet /s.lua a b; echo $? > /st;"
			+ " lua -e 'io.open(\"/r2\", \"w\"):write(1 + 1):close()'; lua - < /in.lua;"
			+ " lua -e 'error(\"x\")' 2> /dev/null; echo $? >> /st\r");
		untilFile(root().resolve("st"), "0\n1\n");
		assertThat(read(root().resolve("r1"))).as("arg, ... and -l; what it returns is ignored")
			.isEqualTo("/s.lua greeting=greet a,b hi");
		assertThat(read(root().resolve("r2"))).isEqualTo("2");
		assertThat(read(root().resolve("r3"))).isEqualTo("from stdin");
	}

	@Test
	void aLineThatGoesOnIsReadOnAndThePromptShowsTheDirectory() {
		boot();
		type("echo 'a\rb' |\r cat > /q\r");
		untilFile(root().resolve("q"), "a\nb\n");
		type("export PS1='[\\w]# '; cd /tmp\r");
		untilIdle();
		assertThat(screen()).contains("[/tmp]#");
	}

	@Test
	void ioPopenReadsACommandsOutput() {
		file("t.lua", """
			local p = assert(io.popen("echo piped through"))
			local text = p:read("a")
			local ok, how, status = p:close()
			local out = assert(io.open("/result", "w"))
			out:write(text, "|", tostring(ok), " ", how, " ", status)
			out:close()
			""");
		boot();
		type("/t.lua\r");
		untilFile(root().resolve("result"), "piped through\n|true exit 0");
	}

	/** A UDP datagram, as a card's frame carries it: its protocol (IP's number for UDP, 17), source and destination port, then the data. */
	private static String datagram(int from, int to, String data) {
		return "" + (char) 17 + (char) (from >> 8) + (char) (from & 0xff) + (char) (to >> 8) + (char) (to & 0xff) + data;
	}

	private static Arguments args(Object... values) {
		return new Arguments(java.util.Arrays.asList(values));
	}

	@Test
	void aSocketTakesDatagramsOnItsPortAndAnswersTheirSenders() {
		Object world = new Object();
		java.util.UUID mine = java.util.UUID.randomUUID();
		var card = networkCard(world, mine);
		devices.put(Motherboard.exp(0), card); // (a card in a slot, as in a case)
		var peer = networkCard(world, java.util.UUID.randomUUID());
		peer.power().supply(this); // (a card on a running computer's bus elsewhere)
		peer.accepting(true);
		file("u.lua", """
			local sys = require("sys")
			local function put(name, text)
			  local out = io.open(name, "w")
			  out:write(text)
			  out:close()
			end
			local s = assert(sys.socket())
			assert(sys.bind(s, 7))
			local _, _, inuse = sys.bind(assert(sys.socket()), 7)
			local quiet = sys.poll({[s] = {IN = true}}, 0)
			put("/ready", "")
			local ready = sys.poll({[s] = {IN = true}})
			local data, from, port = sys.recvfrom(s)
			assert(sys.sendto(s, "pong", from, port))
			local _, _, unreachable = sys.sendto(s, "x", "nobody", 1)
			local _, _, toolong = sys.sendto(s, string.rep("x", 9000), from, port)
			local back = assert(sys.socket())
			assert(sys.bind(back, 9))
			assert(sys.sendto(s, "all", "broadcast", 9))
			local mine = sys.ioctl(back, "SIOCGIFCONF")[1]
			assert(sys.sendto(s, "self", mine.address, 9))
			local all = sys.recvfrom(back)
			local looped, _, loopport = sys.recvfrom(back)
			looped = all .. "+" .. looped
			put("/got", table.concat({tostring(next(quiet) == nil), tostring(ready[s].IN), data, from, port, inuse,
			  unreachable, toolong, looped, loopport, mine.name}, " "))
			""");
		boot();
		type("lua /u.lua 2> /err; touch /done\r");
		settle(() -> Files.isRegularFile(root().resolve("ready")));
		server.add(() -> peer.send(args(mine.toString(), datagram(5000, 7, "ping"))));
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("got"))).as("nothing waited, then the ping, from its card and port; the errors; its own broadcast and datagram looped back")
			.isEqualTo("true true ping " + peer.address() + " 5000 EADDRINUSE EHOSTUNREACH EMSGSIZE all+self 7 wlan0");
		@SuppressWarnings("unchecked") var pong = (Map<String, Object>) com.payonel.modularcomputers.machine.Reads.raw(peer, "data");
		assertThat(pong).containsEntry("from", mine.toString()).containsEntry("data", datagram(7, 5000, "pong"));
		@SuppressWarnings("unchecked") var all = (Map<String, Object>) com.payonel.modularcomputers.machine.Reads.raw(peer, "data");
		assertThat(all).containsEntry("data", datagram(7, 9, "all")).containsEntry("broadcast", true);
	}

	/** The harness's own: idle is after what a test gave the server to do, never before it's begun. */
	@Test
	void idleIsAfterWhatTheServerWasGivenToDo() {
		boot();
		boolean[] done = new boolean[1];
		server.add(() -> done[0] = true);
		untilIdle();
		assertThat(done[0]).isTrue();
	}

	/** A background job reads /dev/null (POSIX's, without job control), a list's too, but what it's redirected from. */
	@Test
	void aBackgroundJobNeverTakesWhatsTypedAtTheShell() {
		file("in", "mine\n");
		boot();
		type("cat > /alone &\r");
		type("cat > /listed && touch /listedended &\r");
		type("cat < /in > /redirected &\r");
		untilIdle(); // (each waiting for input now, if it had the terminal's)
		type("echo typed > /typed; wait; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("typed"))).isEqualTo("typed\n");
		assertThat(read(root().resolve("alone"))).isEmpty();
		assertThat(root().resolve("listedended")).as("ended, its input at its end").exists();
		assertThat(read(root().resolve("redirected"))).isEqualTo("mine\n");
	}

	@Test
	void ncListensAndSendsAndASocketsIoctlSetsTheWakeMessage() {
		Object world = new Object();
		java.util.UUID mine = java.util.UUID.randomUUID();
		var card = networkCard(world, mine);
		devices.put(Motherboard.exp(0), card); // (a card in a slot, as in a case)
		var peer = networkCard(world, java.util.UUID.randomUUID());
		peer.power().supply(this);
		peer.accepting(true);
		file("w.lua", """
			local sys = require("sys")
			sys.ioctl(assert(sys.open("/dev/network0")), "setWake", "secret") -- (it answers the one before: none)
			""");
		boot();
		type("lua /w.lua; touch /set\r");
		untilFile(root().resolve("set"), "");
		assertThat(card.getWake(args()).first()).isEqualTo("secret");
		type("nc -ul 7 > /tmp/heard &\r");
		untilIdle();
		server.add(() -> peer.send(args(mine.toString(), datagram(5000, 7, "hello\n"))));
		untilIdle();
		type("cp /tmp/heard /heard; echo hi | nc -u " + peer.address() + " 6 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("heard"))).isEqualTo("hello\n");
		assertThat(read(root().resolve("err"))).isEmpty();
		var hi = (Map<?, ?>) com.payonel.modularcomputers.machine.Reads.raw(peer, "data");
		assertThat(hi).isNotNull();
		assertThat((String) hi.get("data")).endsWith("hi\n");
	}
	@Test
	void anEnabledServiceStartsAtBootOutOfTheConsolesReachAndRcStopsIt() {
		file("etc/rc.d/testd", """
			-- a test's service: settings, and an action of its own
			description = "waits"
			command = "/testd.lua"
			command_args = {"one", "two"}
			function hello()
			  local out = io.open("/hello", "w")
			  out:write(name)
			  out:close()
			  return 4
			end
			""");
		file("testd.lua", """
			local sys = require("sys")
			local function put(name, text)
			  local out = io.open(name, "w")
			  out:write(text)
			  out:close()
			end
			sys.signal("SIGTERM", function()
			  put("/stopped", "")
			  sys.exit(0)
			end)
			put("/started", table.concat(arg, " ") .. " " .. tostring(sys.isatty(0)))
			while true do
			  sys.sleep(1000)
			end
			""");
		boot(() -> file("etc/rc.conf", "testd_enable=YES\n"));
		untilFile(root().resolve("started"), "one two false");
		type("\u0003rc testd status > /dev/null; echo $? > /s1; rc testd stop; rc testd status > /dev/null; echo $? > /s2\r");
		untilFile(root().resolve("s2"), "3\n");
		assertThat(read(root().resolve("s1"))).as("running, though ^C was typed at the console").isEqualTo("0\n");
		assertThat(root().resolve("stopped")).as("stopped by SIGTERM").exists();
		type("rc testd hello; echo $? > /h; rc testd disable; rc other enable 2> /dev/null; echo $? > /none\r");
		untilFile(root().resolve("none"), "1\n"); // no such service
		assertThat(read(root().resolve("hello"))).as("its own action, with its name").isEqualTo("testd");
		assertThat(read(root().resolve("h"))).as("its status").isEqualTo("4\n");
		assertThat(read(root().resolve("etc/rc.conf"))).isEqualTo("testd_enable=NO\n");
	}

	@Test
	void aShellOnAPtyTakesWhatItsMasterTypesAndHangsUpWhenItCloses() {
		file("winsize.lua", """
			local sys = require("sys")
			local out = io.open("/size", "w")
			out:write(table.concat({sys.ioctl(0, "TIOCGWINSZ")}, " "))
			out:close()
			""");
		file("pty.lua", """
			local sys = require("sys")
			local function put(name, text)
			  local out = io.open(name, "w")
			  out:write(text)
			  out:close()
			end
			local function exists(name)
			  return sys.stat(name) ~= nil
			end
			local master, terminal = assert(sys.openpty())
			assert(sys.ioctl(master, "TIOCSWINSZ", {30, 10}))
			local pid = assert(sys.spawn("/bin/sh", {}, {setsid = true, fds = {[0] = terminal, [1] = terminal, [2] = terminal}}))
			sys.close(terminal)
			local shown = ""
			-- reads what the terminal shows until 'name' exists (or a while passes)
			local function until_(name)
			  for _ = 1, 400 do
			    if exists(name) then
			      return true
			    end
			    local ready = sys.poll({[master] = {IN = true}}, 0.05)
			    if ready[master] then
			      local got = sys.read(master) or ""
			      if got:find("\\27[6n", 1, true) then
			        sys.write(master, "\\27[1;1R") -- (as a terminal: where its cursor is, for readline)
			      end
			      shown = shown .. got
			    end
			  end
			  return false
			end
			sys.write(master, "echo typed > /p1\\r")
			local typed = until_("/p1")
			sys.write(master, "lua /winsize.lua\\r")
			until_("/size")
			sys.write(master, "sleep 100\\r")
			local function sleeping()
			  for _, q in ipairs(sys.processes()) do
			    if q.path == "/bin/sleep" then
			      return true
			    end
			  end
			  return false
			end
			for _ = 1, 400 do
			  if sleeping() then
			    break
			  end
			  sys.sleep(0.05)
			end
			sys.write(master, "\\3") -- ^C: the sleep ends
			sys.write(master, "echo after > /p2\\r") -- at once, not in 100 seconds
			local interrupted = until_("/p2")
			sys.close(master) -- the line hangs up: the shell gets SIGHUP
			local got, how, value = sys.waitpid(pid)
			put("/result", table.concat({tostring(typed), tostring(interrupted), tostring(how), tostring(value),
			  tostring(shown:find("typed", 1, true) ~= nil)}, " "))
			""");
		boot();
		type("lua /pty.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("p1"))).isEqualTo("typed\n");
		assertThat(read(root().resolve("size"))).as("the size its master set").isEqualTo("30 10");
		assertThat(read(root().resolve("result"))).as("typed, interrupted by ^C, ended by the hangup; its echo shown to the master")
			.isEqualTo("true true killed SIGHUP true");
	}

	/**
	 * A ^D waiting at the start of a line (an end of file, in canonical mode) when a program turns
	 * the tty raw is the ^D typed, and an end of file again back in canonical mode (found as a
	 * kernel error when the shell's line editor went raw after a ^D was typed under a command).
	 */
	@Test
	void anEndOfFileWaitingWhenTheTtyGoesRawIsTheCtrlDTyped() {
		file("eof.lua", """
			local sys = require("sys")
			local cooked = sys.ioctl(0, "TCGETS")
			local raw = {}
			for k, v in pairs(cooked) do raw[k] = v end
			raw.icanon, raw.echo = false, false
			assert(sys.ioctl(0, "TIOCSTI", "\\4")) -- ^D at the start of a line: an end of file
			assert(sys.ioctl(0, "TCSETS", raw))
			local rawread = sys.read(0)
			assert(sys.ioctl(0, "TIOCSTI", "\\4"))
			assert(sys.ioctl(0, "TCSETS", cooked))
			local cookedread = sys.read(0)
			local out = io.open("/eof", "w")
			out:write(string.format("%q %q", rawread, cookedread))
			out:close()
			""");
		boot();
		type("lua /eof.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("eof"))).as("raw: the ^D byte; cooked again: an end of file").isEqualTo("\"\\4\" \"\"");
	}

	/** A syscall doesn't end its task's turn, but a turn ends: a loop of nothing but quick syscalls leaves the others theirs, and ^C stops it. */
	@Test
	void aLoopOfSyscallsLeavesTheOthersTheirTurns() {
		file("spin.lua", "local sys = require('sys') io.open(arg[1], 'w'):close() while true do sys.getpid() end\n");
		boot();
		type("lua /spin.lua /spinning &\r");
		untilFile(root().resolve("spinning"), "");
		type("echo went on > /other\r");
		untilFile(root().resolve("other"), "went on\n");
		type("lua /spin.lua /front; echo $? > /stopped\r");
		untilFile(root().resolve("front"), "");
		type("\u0003");
		untilFile(root().resolve("stopped"), "130\n");
	}

	/**
	 * Whatever a loop's length: one whose steps divide the slice's evenly has the timer fire in the
	 * kernel every time, which hears of it only by board.expired(). Which length that is moves with
	 * the kernel's code, so many are tried.
	 */
	@Test
	void aLoopOfSyscallsOfAnyLengthLeavesTheOthersTheirTurns() {
		file("spin.lua", "local sys, pad = require('sys'), tonumber(arg[1]) while true do sys.getpid() for i = 1, pad do end end\n");
		file("lengths.lua", """
			local sys = require("sys")
			for pad = 0, 24 do
			  local pid = assert(sys.spawn("/bin/lua", {"/spin.lua", tostring(pad)}))
			  sys.sleep(0.2)
			  sys.kill(pid, "SIGKILL")
			  sys.waitpid(pid)
			end
			""");
		boot();
		type("lua /lengths.lua; echo $? > /tried\r");
		untilFile(root().resolve("tried"), "0\n");
	}

	@Test
	void resizeMakesTheTerminalAnotherSizeAndTheProgramInFrontHearsOfIt() {
		file("w.lua", """
			local sys = require("sys")
			local heard = 0
			sys.signal("SIGWINCH", function() heard = heard + 1 end)
			local pid = sys.spawn("/bin/resize", {"-s", "10", "30"}, {fds = {[1] = sys.open("/dev/null", "w")}})
			sys.waitpid(pid)
			local out = io.open("/w", "w")
			out:write(heard, " ", table.concat({sys.ioctl(0, "TIOCGWINSZ")}, " "))
			out:close()
			""");
		boot();
		type("lua /w.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(screen.buffer().resolution()).isEqualTo(new Resolution(30, 10));
		assertThat(read(root().resolve("w"))).as("SIGWINCH, and the size the kernel gives now").isEqualTo("1 30 10");
		type("resize -s 0 0 > /dev/null; touch /done2\r");
		untilFile(root().resolve("done2"), "");
		assertThat(screen.buffer().resolution()).as("0: as large as it can be").isEqualTo(Resolution.DEFAULT);
	}

	/** man's bold and underline reach the terminal as styles, not as ^[ (less -R, which man puts in LESS, as man-db does). */
	@Test
	void aManPageShowsItsStylesNotTheirEscapeSequences() {
		file("usr/share/man/man1/t.1", """
			.TH T 1
			.SH NAME
			t \\- a test
			.SH DESCRIPTION
			.B emphatic
			words
			""");
		boot();
		type("man t\r");
		settle(() -> screen().contains("emphatic"));
		String shown = screen();
		type("q");
		untilIdle();
		assertThat(shown).as("no escape sequence shown as text").doesNotContain("^[");
		type("less -Z /dev/null 2> /err; echo $? > /st\r");
		untilFile(root().resolve("st"), "1\n");
	}

	/** A service's name may have what its script's file name may ({@code -}, {@code .}): its line in rc.conf is read back. */
	@Test
	void aServiceWithADashInItsNameIsEnabledOnceAndStartsAtBoot() {
		file("etc/rc.d/my-svc.x", """
			command = "/svc.lua"
			""");
		file("svc.lua", """
			io.open("/started", "w"):close()
			require("sys").sleep(1000)
			""");
		boot();
		type("rc my-svc.x enable; rc my-svc.x enable; cp /etc/rc.conf /conf; rc boot; rc my-svc.x disable; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("conf")).lines().filter(line -> line.startsWith("my-svc.x"))).as("one line, however often it's enabled")
			.containsExactly("my-svc.x_enable=YES");
		untilFile(root().resolve("started"), "");
		assertThat(read(root().resolve("etc/rc.conf"))).contains("my-svc.x_enable=NO\n").doesNotContain("my-svc.x_enable=YES");
	}

	/** The shell's {@code wait}, each answer as bash's in POSIX mode gives for the same script. */
	@Test
	void waitGivesTheStatusOfBackgroundProcesses() {
		file("w.sh", """
			sh -c 'exit 3' & p=$!; wait $p; echo "pid $?"; wait $p 2> /dev/null; echo "again $?"
			sh -c 'exit 4' & p=$!; sh -c 'exit 5' & q=$!; wait $p $q; echo "two $?"
			sh -c 'sleep 0.3; echo x > /slow' & p=$!; sh -c 'exit 5' & wait; echo "all $?"; cat /slow; wait $p 2> /dev/null; echo "after $?"
			wait 99999 2> /dev/null; echo "unknown $?"
			wait abc 2> /dev/null; echo "bad $?"
			sleep 50 & p=$!; kill $p; wait $p; echo "killed $?"
			true | sh -c 'exit 7' & wait $!; echo "pipeline $?"
			sh -c 'exit 7' & p=$!; sleep 0.3; wait $p; echo "ended before $?"
			""");
		boot();
		type("sh /w.sh > /result 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("result"))).isEqualTo("""
			pid 3
			again 127
			two 5
			all 0
			x
			after 127
			unknown 127
			bad 1
			killed 143
			pipeline 7
			ended before 7
			""");
		// at a prompt: a job reported as ended keeps its status, and ^C ends a wait, not the job
		type("sh -c 'exit 6' &\r");
		untilIdle();
		type("sleep 0.3\r");
		untilIdle();
		type("wait $!; echo $? > /kept\r");
		untilFile(root().resolve("kept"), "6\n");
		type("sleep 1000 &\r");
		untilIdle();
		type("wait; echo $? > /stopped\r");
		untilIdle();
		type("\u0003");
		untilFile(root().resolve("stopped"), "130\n");
		type("kill $!; wait $!; echo $? > /ended\r");
		untilFile(root().resolve("ended"), "143\n");
	}

	/** A command that ends with its input unread still gives its output and its status, and rsh doesn't wait for ever. */
	@Test
	void rshOfACommandThatLeavesItsInputUnreadEndsWithItsStatus() {
		java.util.UUID mine = java.util.UUID.randomUUID();
		devices.put(Motherboard.exp(0), networkCard(new Object(), mine));
		file("big", "0123456789".repeat(6000)); // (more than the pipe and both ends' windows hold)
		boot();
		type("rc rshd start; sleep 0.5; rsh " + mine + " 'echo hi; exit 3' < /big > /o 2> /e; echo $? > /st\r");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("st")) && !read(root().resolve("st")).isEmpty());
		assertThat(read(root().resolve("e"))).isEmpty();
		assertThat(read(root().resolve("st"))).isEqualTo("3\n");
		assertThat(read(root().resolve("o"))).isEqualTo("hi\n");
	}

	/** A command that writes much before it reads its input doesn't lock rshd up: each side waits only for its own. */
	@Test
	void rshOfACommandThatWritesMuchBeforeItReadsGivesAllOfIt() {
		java.util.UUID mine = java.util.UUID.randomUUID();
		devices.put(Motherboard.exp(0), networkCard(new Object(), mine));
		file("big", "0123456789".repeat(3000)); // (more than a pipe holds, each way)
		boot();
		type("rc rshd start; sleep 0.5; rsh " + mine + " 'cat /big -' < /big > /o 2> /e; echo $? > /st\r");
		untilFile(root().resolve("st"), "0\n");
		assertThat(read(root().resolve("e"))).isEmpty();
		assertThat(read(root().resolve("o"))).isEqualTo("0123456789".repeat(6000));
	}

	@Test
	void aStreamCarriesEveryByteInOrderAndEndsAtItsShutdown() {
		java.util.UUID mine = java.util.UUID.randomUUID();
		devices.put(Motherboard.exp(0), networkCard(new Object(), mine)); // (a card in a slot, as in a case)
		file("client.lua", """
			local sys = require("sys")
			local s = assert(sys.socket("stream"))
			assert(sys.connect(s, arg[1], 7))
			local data = string.rep("0123456789", 2000)
			assert(sys.write(s, data) == #data)
			assert(sys.shutdown(s))
			local reply = ""
			while true do
			  local d = sys.read(s)
			  if not d or d == "" then break end
			  reply = reply .. d
			end
			local out = io.open("/client", "w")
			out:write(reply)
			out:close()
			""");
		file("server.lua", """
			local sys = require("sys")
			local me = sys.ioctl(assert(sys.socket()), "SIOCGIFCONF")[1].address
			local l = assert(sys.socket("stream"))
			assert(sys.bind(l, 7))
			assert(sys.listen(l))
			local _, _, refused = sys.connect(assert(sys.socket("stream")), me, 9)
			local pid = assert(sys.spawn("/client.lua", {me}))
			local c, from = assert(sys.accept(l))
			local got, ok = "", true
			while true do
			  local d = sys.read(c, 4096)
			  if not d or d == "" then break end
			  got = got .. d
			end
			ok = got == string.rep("0123456789", 2000)
			sys.write(c, "got " .. #got)
			sys.close(c)
			sys.waitpid(pid)
			local out = io.open("/server", "w")
			out:write(table.concat({tostring(refused), #got, tostring(ok), tostring(from == me)}, " "))
			out:close()
			""");
		boot();
		type("lua /server.lua 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("server"))).as("refused where nothing listens; every byte, in order, from its own address").isEqualTo("ECONNREFUSED 20000 true true");
		assertThat(read(root().resolve("client"))).isEqualTo("got 20000");
	}

	@Test
	void theHostsNameIsItsCardsAddressUntilSetAndRshFindsItByName() {
		java.util.UUID mine = java.util.UUID.randomUUID();
		devices.put(Motherboard.exp(0), networkCard(new Object(), mine));
		boot();
		type("hostname > /h1; hostname lab; hostname > /h2; hostname 'bad name' 2> /dev/null; echo $? > /st; "
			+ "rc rshd start; sleep 0.5; rsh lab 'hostname' > /h3; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("h1"))).as("unset: the first card's address").isEqualTo(mine + "\n");
		assertThat(read(root().resolve("h2"))).isEqualTo("lab\n");
		assertThat(read(root().resolve("etc/hostname"))).as("kept for the next boot").isEqualTo("lab\n");
		assertThat(read(root().resolve("st"))).as("not a name").isEqualTo("1\n");
		assertThat(read(root().resolve("h3"))).as("rsh finds it by name").isEqualTo("lab\n");
	}

	@Test
	void theBootSetsTheHostsNameFromEtcHostname() {
		boot(() -> file("etc/hostname", "kept\n"));
		type("hostname > /h; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("h"))).isEqualTo("kept\n");
	}

	@Test
	void rshRunsCommandsAndLoginsAndRcpCopiesThroughRshd() {
		java.util.UUID mine = java.util.UUID.randomUUID();
		devices.put(Motherboard.exp(0), networkCard(new Object(), mine)); // (a card in a slot, as in a case)
		String host = mine.toString().substring(0, 6); // (a prefix: found by asking every rshd in reach)
		file("f", "a file\n");
		boot();
		type("rc rshd start; sleep 0.5; rsh " + host + " 'echo out; echo err >&2; exit 3' > /o 2> /e; echo $? > /st\r");
		untilFile(root().resolve("st"), "3\n");
		assertThat(read(root().resolve("o"))).as("its output").isEqualTo("out\n");
		assertThat(read(root().resolve("e"))).as("its errors, apart").isEqualTo("err\n");
		type("rcp /f " + host + ":/copied; rcp " + host + ":/copied /back; echo $? > /st2\r");
		untilFile(root().resolve("st2"), "0\n");
		assertThat(read(root().resolve("copied"))).isEqualTo("a file\n");
		assertThat(read(root().resolve("back"))).isEqualTo("a file\n");
		// (each rsh, then a local touch: what's typed next waits for rsh to be gone, or rsh would take it)
		type("rsh " + host + "; touch /back1\r");
		untilIdle();
		type("echo remote > /p; exit\r");
		untilFile(root().resolve("p"), "remote\n");
		untilFile(root().resolve("back1"), "");
		type("rsh " + host + "; touch /back2\r");
		untilIdle();
		type("\r~.");
		untilFile(root().resolve("back2"), "");
	}
	@Test
	void rcpCopiesSeveralFilesAndWithRDirectoriesBothWays() {
		java.util.UUID mine = java.util.UUID.randomUUID();
		devices.put(Motherboard.exp(0), networkCard(new Object(), mine)); // (a card in a slot, as in a case)
		String host = mine.toString().substring(0, 6);
		file("a/one.txt", "one\n");
		file("a/sub/two.txt", "two\n");
		file("f1", "f1\n");
		file("f2", "f2\n");
		boot();
		type("rc rshd start; sleep 0.5; mkdir /many; rcp /f1 /f2 " + host + ":/many; rcp /a " + host + ":/no 2> /refused; echo $? > /st1\r");
		untilFile(root().resolve("st1"), "1\n");
		assertThat(read(root().resolve("many/f1")) + read(root().resolve("many/f2"))).isEqualTo("f1\nf2\n");
		assertThat(root().resolve("no")).as("a directory, without -r: refused").doesNotExist();
		type("rcp -r /a " + host + ":/copy; mkdir /back; rcp -r " + host + ":/copy /back; echo $? > /st2\r");
		untilFile(root().resolve("st2"), "0\n");
		assertThat(read(root().resolve("copy/one.txt")) + read(root().resolve("copy/sub/two.txt"))).as("there").isEqualTo("one\ntwo\n");
		assertThat(read(root().resolve("back/copy/one.txt")) + read(root().resolve("back/copy/sub/two.txt"))).as("and back, into the directory")
			.isEqualTo("one\ntwo\n");
		// what can't be copied is said, and the rest goes on, each way; a directory asked for must be one
		type("rcp /gone /f1 " + host + ":/back 2> /e1; echo $? > /s1; rcp " + host + ":/gone " + host + ":/f2 /back 2> /e2; echo $? > /s2; "
			+ "rcp /f1 /f2 " + host + ":/f1 2> /e3; echo $? > /s3; rcp /f1 " + host + ":/new/ 2> /e4; echo $? > /s4\r");
		untilFile(root().resolve("s4"), "1\n");
		assertThat(read(root().resolve("s1")) + read(root().resolve("s2")) + read(root().resolve("s3"))).isEqualTo("1\n1\n1\n");
		assertThat(read(root().resolve("back/f1")) + read(root().resolve("back/f2"))).isEqualTo("f1\nf2\n");
		assertThat(read(root().resolve("f1"))).as("not written over by two").isEqualTo("f1\n");
		assertThat(root().resolve("new")).doesNotExist();
		for (int i = 1; i <= 4; i++) {
			assertThat(read(root().resolve("e" + i))).as("said, copy " + i).isNotEmpty();
		}
	}

	/** A name that leads out of the directory it's sent into is refused, whatever the other end says. */
	@Test
	void rcpTakesNoNameThatLeavesItsDirectory() {
		file("evil.lua", """
			io.write(({up = "C0644 3 ../out\\nabc\\0", dots = "D0755 0 ..\\nC0644 3 out\\nabc\\0E\\n", abs = "C0644 3 /out\\nabc\\0"})[arg[1]])
			""");
		file("into/keep", "");
		boot();
		for (String how : new String[] {"up", "dots", "abs"}) {
			type("lua /evil.lua " + how + " | rcp -r -t /into > /said; echo $? > /" + how + "\r");
			untilFile(root().resolve(how), "1\n");
		}
		assertThat(root().resolve("out")).doesNotExist();
		assertThat(root().resolve("into").toFile().list()).containsExactly("keep");
	}

	@Test
	void twoComputersCopyABigFileThereAndBackWholeThroughTheirCards() {
		Object world = new Object();
		java.util.UUID mine = java.util.UUID.randomUUID();
		java.util.UUID theirs = java.util.UUID.randomUUID();
		var card = networkCard(world, mine);
		devices.put(Motherboard.exp(0), card); // (a card in a slot, as in a case)
		file("big.lua", """
			local out = io.open("/big", "w")
			for i = 1, 3000 do
			  out:write(string.format("line %05d of the file that goes there and back\\n", i))
			end
			out:close()
			""");
		boot();
		Other other = new Other("other", world, theirs);
		settle(() -> other.machine.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false));
		other.type("rc rshd start; touch /started\r");
		settle(() -> Files.exists(other.root.resolve("started"))); // (its rshd is up)
		type("lua /big.lua; rcp /big " + theirs + ":/big; rsh " + theirs + " cat /big > /back; echo $? > /st\r");
		untilFile(root().resolve("st"), "0\n");
		String sent = read(root().resolve("big"));
		assertThat(sent).hasSize(3000 * 48);
		assertThat(read(other.root.resolve("big"))).as("there, whole").isEqualTo(sent);
		assertThat(read(root().resolve("back"))).as("and back, whole").isEqualTo(sent);
		type("rm /back; rcp " + theirs + ":/big /again; echo $? > /st2\r"); // (the disk holds no third copy)
		untilFile(root().resolve("st2"), "0\n");
		assertThat(read(root().resolve("again"))).as("and by rcp").isEqualTo(sent);
	}
	@Test
	void rshFindsAnotherComputerByAPrefixEveryTime() {
		Object world = new Object();
		java.util.UUID mine = java.util.UUID.randomUUID();
		java.util.UUID theirs = java.util.UUID.randomUUID();
		var card = networkCard(world, mine);
		devices.put(Motherboard.exp(0), card);
		file("tries.lua", """
			local sys = require("sys")
			-- First, until it answers (its rshd up and warm: asking sooner is the asker's mistake).
			repeat
			  local pid = assert(sys.spawn("/bin/rsh", {arg[1], "true"}, {fds = {[2] = assert(sys.open("/dev/null", "w"))}}))
			  local _, how, value = sys.waitpid(pid)
			until how == "exited" and value == 0
			local out = io.open("/tries", "w")
			for i = 1, 20 do
			  local pid = assert(sys.spawn("/bin/rsh", {arg[1], "true"}, {}))
			  local _, how, value = sys.waitpid(pid)
			  out:write(tostring(how), " ", tostring(value), "\\n")
			end
			out:close()
			""");
		boot();
		Other other = new Other("other", world, theirs);
		settle(() -> other.machine.runner().map(r -> r.state() == Runner.State.WAITING).orElse(false));
		other.type("rc rshd start; touch /started\r");
		long[] tick = {0};
		ticks.add(() -> { // (each card says where it is every tick, as its block does)
			tick[0]++;
			card.place(world, net.minecraft.core.BlockPos.ZERO, tick[0]);
			other.card.place(world, new net.minecraft.core.BlockPos(3, 0, 0), tick[0]);
		});
		settle(() -> Files.exists(other.root.resolve("started"))); // (its rshd is up: not a race with a sleep)
		type("sleep 0.2; lua /tries.lua " + theirs.toString().substring(0, 4) + " 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("tries"))).as(() -> "errors: " + read(root().resolve("err"))).isEqualTo("exited 0\n".repeat(20));
	}

	/** An rshd on a card of the test's own: it answers a probe with its host's name, {@code after} ticks later. */
	private void rshdNamed(String name, Object world, java.util.UUID id, int after) {
		var card = networkCard(world, id);
		card.power().supply(this);
		card.accepting(true);
		java.util.List<Object[]> due = new java.util.ArrayList<>(); // {ticks left, to, its port}
		ticks.add(() -> {
			if (com.payonel.modularcomputers.machine.Reads.raw(card, "data") instanceof Map<?, ?> frame) {
				String data = (String) frame.get("data");
				if (data.charAt(0) == 17 && data.endsWith("rsh?")) {
					due.add(new Object[] {after, frame.get("from"), data.charAt(1) << 8 | data.charAt(2)});
				}
			}
			for (Object[] answer : due) {
				answer[0] = (int) answer[0] - 1;
				if ((int) answer[0] == 0) {
					card.send(args(answer[1], datagram(514, (int) answer[2], "rshd " + name)));
				}
			}
		});
	}

	/** rsh looks at every answer that comes in its scan time, so two of a name are said; --first takes the first, and doesn't wait. */
	@Test
	void rshScansAsLongAsToldOrTakesTheFirstThatAnswers() {
		Object world = new Object();
		devices.put(Motherboard.exp(0), networkCard(world, java.util.UUID.randomUUID()));
		java.util.UUID soon = java.util.UUID.randomUUID(), late = java.util.UUID.randomUUID();
		rshdNamed("lab", world, soon, 1);
		rshdNamed("lab", world, late, 40); // (past the half a second it looks for by itself)
		file("scan.lua", """
			local sys, rsh = require("sys"), require("rsh")
			local function look(name, scan)
			  local from = sys.uptime()
			  local address, why = rsh.resolve(sys, name, scan)
			  return tostring(address or why:match("^%a+ ?%a*")), sys.uptime() - from
			end
			local half = look("lab")
			local both = look("lab", {seconds = 10})
			local first, took = look("lab", {seconds = 1000, first = true})
			local part, parttook = look(arg[1]:sub(1, 7), {seconds = 1000, first = true})
			local none = look("nobody", {seconds = 0.1, first = true})
			local out = io.open("/out", "w")
			out:write(table.concat({half, both, first, tostring(took < 500), part, tostring(parttook < 500), none}, "\\n"), "\\n")
			out:close()
			""");
		boot();
		type("lua /scan.lua " + late + " 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("out"))).isEqualTo(soon + "\nambiguous\n" + soon + "\ntrue\n" + late + "\ntrue\nunknown host\n");
	}

	@Test
	void rshAndRcpTakeHowTheirHostIsLookedFor() {
		java.util.UUID mine = java.util.UUID.randomUUID();
		devices.put(Motherboard.exp(0), networkCard(new Object(), mine));
		file("from", "copied");
		boot();
		type("hostname lab; rc rshd start; sleep 0.5; rsh -n --scantime 1000 --first lab 'echo hi' > /o 2> /e; echo $? > /a; "
			+ "rcp --first --scantime=1000 /from lab:/to 2>> /e; echo $? > /b\r");
		untilFile(root().resolve("b"), "0\n");
		type("rsh --scantime x lab true 2> /dev/null; echo $? > /c; rsh --scantime 2> /dev/null; echo $? > /d; "
			+ "rsh --last lab true 2> /dev/null; echo $? > /f; rcp --scantime 0 /from lab:/no 2> /dev/null; echo $? > /g\r");
		untilFile(root().resolve("g"), "1\n");
		assertThat(read(root().resolve("e"))).isEmpty();
		assertThat(read(root().resolve("a")) + read(root().resolve("o")) + read(root().resolve("to"))).isEqualTo("0\nhi\ncopied");
		assertThat(read(root().resolve("c")) + read(root().resolve("d")) + read(root().resolve("f"))).as("no time, none given, no such option").isEqualTo("1\n1\n1\n");
		assertThat(Files.exists(root().resolve("no"))).isFalse();
	}

	@Test
	void sendtoSaysWhenTheOtherCardIsBusy() {
		Object world = new Object();
		java.util.UUID mine = java.util.UUID.randomUUID();
		devices.put(Motherboard.exp(0), networkCard(world, mine)); // (a card in a slot, as in a case)
		var peer = networkCard(world, java.util.UUID.randomUUID());
		peer.power().supply(this); // on a computer whose program takes no data: it takes nothing
		file("b.lua", """
			local sys = require("sys")
			local s = assert(sys.socket())
			local _, _, busy = sys.sendto(s, "x", arg[1], 7)
			local out = io.open("/b", "w")
			out:write(tostring(busy))
			out:close()
			""");
		boot();
		type("lua /b.lua " + peer.address() + " 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("b"))).isEqualTo("ENOBUFS");
	}
}
