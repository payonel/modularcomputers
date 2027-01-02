package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.device.CardKind;
import com.payonel.modularcomputers.device.Cards;
import com.payonel.modularcomputers.device.NetworkCard;
import com.payonel.modularcomputers.device.RoboticsDevice;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.SlowDevice;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Devices in /sys: their state and settings as small files, and their methods' files, which a line written calls. */
class SysMcosTest extends McosHarness {
	private void run(String name, String program) {
		file(name + ".lua", """
			local sys = require("sys")
			local function out(...)
			  local f = io.open("/out", "w")
			  f:write(table.concat({...}, " "), "\\n")
			  f:close()
			end
			local function errno(...) local a, _, e = ... return a == nil and tostring(e) or "ok" end
			""" + program);
		type("lua /" + name + ".lua 2> /err\r");
	}

	private void says(String text) {
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n")
			|| java.nio.file.Files.isRegularFile(root().resolve("err")) && !read(root().resolve("err")).isEmpty());
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("out"))).isEqualTo(text + "\n");
	}

	/** Every device's directory: no name twice (a driver's file over one every device has), and each of its files read or failing by an errno. */
	@Test
	void everyDevicesDirectoryHasEachNameOnceAndItsFilesRead() {
		for (CardKind kind : CardKind.values()) {
			var card = Cards.make(kind);
			if (card instanceof NetworkCard network) {
				UUID address = UUID.randomUUID();
				network.idFrom(() -> address);
			}
			devices.put("id:" + kind.name().toLowerCase(java.util.Locale.ROOT), card);
		}
		devices.put("id:robot", new RoboticsDevice());
		boot();
		run("walk", """
			local fs = require("fs")
			local twice, files, broken = {}, 0, {}
			local function walk(dir)
			  local seen = {}
			  for _, entry in ipairs(assert(fs.list(dir))) do
			    local path = dir .. "/" .. entry.name
			    if seen[entry.name] then twice[#twice + 1] = path end
			    seen[entry.name] = true
			    if entry.type == "directory" then
			      walk(path)
			    else
			      files = files + 1
			      local fd = assert(sys.open(path))
			      local text, why, e = sys.read(fd)
			      if not (text and text:sub(-1) == "\\n" or e == "EIO" or e == "EINVAL") then broken[#broken + 1] = path .. ": " .. tostring(why) end
			      sys.close(fd)
			    end
			  end
			end
			for _, class in ipairs(fs.list("/sys/class")) do
			  if class.name ~= "power_supply" then walk("/sys/class/" .. class.name) end
			end
			out("twice:", table.concat(twice, " "), "broken:", table.concat(broken, " "), tostring(files > 100))
			""");
		says("twice:  broken:  true");
	}

	/** A robot's label is one thing by every door: its own methods, mcos's label program and its file in /sys. */
	@Test
	void aRobotsLabelIsTheSameByEveryDoor() {
		String[] home = {null};
		RoboticsDevice robot = new RoboticsDevice();
		robot.labelIn(new com.payonel.modularcomputers.bus.Label(() -> home[0], text -> home[0] = text));
		devices.put("id:robot", robot);
		boot();
		run("label", """
			local devices = require("devices")
			local robot = assert(devices.open("robotics0"))
			local seen = {robot.getLabel() == ""}
			assert(robot.setLabel("digger"))
			seen[2] = io.open("/sys/class/robotics/robotics0/label"):read("a") == "digger\\n"
			os.execute("label robotics0 hauler")
			seen[3] = robot.getLabel() == "hauler"
			assert(robot.setLabel())
			seen[4] = robot.getLabel() == ""
			out(tostring(seen[1]), tostring(seen[2]), tostring(seen[3]), tostring(seen[4]))
			""");
		says("true true true true");
		assertThat(home[0]).isNull();
	}

	/** A robot named by a name tag as mcos runs: its label program and /sys say what it is now. */
	@Test
	void aLabelGivenInTheWorldIsSeenAsItIsNow() throws java.io.IOException {
		String[] home = {"digger"};
		RoboticsDevice robot = new RoboticsDevice();
		robot.labelIn(new com.payonel.modularcomputers.bus.Label(() -> home[0], text -> home[0] = text));
		devices.put("id:robot", robot);
		boot();
		run("before", """
			out(io.popen("label robotics0"):read("l"))
			""");
		says("digger");
		home[0] = "hauler"; // (the tag's)
		java.nio.file.Files.delete(root().resolve("out"));
		run("after", """
			out(io.popen("label robotics0"):read("l"), io.open("/sys/class/robotics/robotics0/label"):read("l"))
			""");
		says("hauler hauler");
	}

	/** mcos has no limit of its own on open files: a program opens as many as its disk allows, its refusal EMFILE. */
	@Test
	void onlyTheDiskLimitsHowManyFilesAProgramOpens() {
		int most = com.payonel.modularcomputers.config.ModConfig.openFiles();
		boot();
		run("many", """
			local r = sys.pipe()
			for i = 1, %1$d do assert(sys.dup(r)) end
			local opened, errno = 0
			repeat
			  local fd, _, e = sys.open("/etc/rc")
			  opened, errno = opened + (fd and 1 or 0), e
			until not fd
			for fd = 3, 2 * %1$d + 10 do sys.close(fd) end
			out(tostring(opened > %1$d - 10 and opened <= %1$d), errno)
			""".formatted(most));
		says("true EMFILE");
	}

	/** Linux's receive buffer: 212992 bytes, each datagram's overhead counted, so a small one fits 278 times; what's over is dropped. */
	@Test
	void aUdpSocketHoldsLinuxsReceiveBufferAndDropsTheRest() {
		devices.put(Motherboard.exp(0), networkCard(new Object(), UUID.randomUUID()));
		boot();
		run("udp", """
			local s = assert(sys.socket())
			assert(sys.bind(s, 7))
			local me = sys.ioctl(s, "SIOCGIFCONF")[1].address
			local function held(data)
			  for i = 1, 300 do assert(sys.sendto(s, data, me, 7)) end
			  local n = 0
			  while sys.poll({[s] = {IN = true}}, 0)[s] do
			    assert(sys.recvfrom(s) == data)
			    n = n + 1
			  end
			  return n
			end
			out(held(""), held(("x"):rep(8000)), held(""))
			""");
		says("278 25 278"); // (the first past 212992 is the last taken; read, its room is free again)
	}

	/** As Linux's: the backlog and one more wait, the next is refused; listening again changes it and loses none that wait. */
	@Test
	void aListenersBacklogIsLinuxs() {
		devices.put(Motherboard.exp(0), networkCard(new Object(), UUID.randomUUID()));
		boot();
		run("backlog", """
			local l = assert(sys.socket("stream"))
			assert(sys.bind(l, 7))
			local me = sys.ioctl(l, "SIOCGIFCONF")[1].address
			local function connects(most)
			  for n = 0, most - 1 do
			    local ok, _, e = sys.connect(assert(sys.socket("stream")), me, 7)
			    if not ok then return n .. e end
			  end
			  return most
			end
			local bad = errno(sys.listen(l, "x"))
			assert(sys.listen(l, 1))
			local one = connects(5)
			assert(sys.listen(l))
			local more = connects(20)
			local waiting = 0
			while sys.poll({[l] = {IN = true}}, 0)[l] do
			  assert(sys.accept(l))
			  waiting = waiting + 1
			end
			out(bad, one, more, waiting)
			""");
		says("EINVAL 2ECONNREFUSED 20 22");
	}

	/** Linux's max_queued_events: a program that never reads holds so many notices, then OVERFLOW once, and hears on once it's read. */
	@Test
	void inotifyHoldsSoManyNoticesThenSaysOverflowOnce() {
		boot();
		run("many", """
			local fd = assert(sys.inotify())
			io.open("/tmp/a", "w"):close()
			assert(sys.watch(fd, "/tmp"))
			for i = 1, 4200 do
			  assert(os.rename("/tmp/a", "/tmp/b"))
			  assert(os.rename("/tmp/b", "/tmp/a"))
			end
			local n, last, over = 0, nil, 0
			local function read()
			  while sys.poll({[fd] = {IN = true}}, 0)[fd] do
			    last, n = sys.read(fd), n + 1
			    if last == "OVERFLOW\\n" then over = over + 1 end
			  end
			end
			read()
			local first, final = n, last:sub(1, -2)
			os.rename("/tmp/a", "/tmp/c")
			read()
			out(first, final, over, n - first, last:sub(1, -2))
			""");
		says("16385 OVERFLOW 1 2 MOVED_TO /tmp/c");
	}

	@Test
	void dupRefusesADescriptorThatCantBeOne() {
		boot();
		run("dup", """
			out(errno(sys.dup(1, -1)), errno(sys.dup(1, 1.5)), errno(sys.dup(1, "x")), sys.dup(1, 5000))
			""");
		says("EINVAL EINVAL EINVAL 5000");
	}

	/** A line's words are the arguments as Lua takes them: numbers, true and false, a text in quotes whole; anything else a word. */
	@Test
	void aLinesWordsAreItsMethodsArguments() {
		List<String> ran = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
		var card = new com.payonel.modularcomputers.device.OperatorCard();
		card.runWith(command -> {
			ran.add(command);
			return new com.payonel.modularcomputers.device.OperatorCard.Outcome(1, 1, "", "");
		});
		devices.put(Motherboard.exp(0), card);
		boot();
		run("words", """
			local said = {}
			for i, line in ipairs({'"time set day"', 'seed', '"say \\\\"hi\\\\" \\\\\\\\"', '"no end', 'say hi', '"a"b', 'one\\ntwo', ''}) do
			  local fd = assert(sys.open("/sys/class/operator/operator0/methods/command", "w"))
			  said[i] = errno(sys.write(fd, line))
			  sys.close(fd)
			end
			out(table.unpack(said))
			""");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n"));
		assertThat(ran).contains("time set day", "seed", "say \"hi\" \\");
		assertThat(read(root().resolve("out"))).startsWith("ok ok ok EINVAL ").contains(" EINVAL EINVAL ");
		assertThat(ran).as("none of two lines, or of a quote with no end").noneMatch(command -> command.contains("two") || command.contains("no end") || command.contains("ab"));
	}

	/** A method's file waits its turn as its ioctl does; set O_NONBLOCK, it's EBUSY. */
	@Test
	void aMethodsFileWaitsItsTurnOrSaysBusy() {
		SlowDevice slow = new SlowDevice();
		devices.put(Motherboard.exp(1), slow);
		ticks.add(slow::tick);
		boot();
		run("turn", """
			local work = "/sys/class/fabricator/fabricator0/methods/work"
			local waits, doesnt = assert(sys.open(work, "w")), assert(sys.open(work, "w", {O_NONBLOCK = true}))
			assert(sys.write(waits, "20"))
			local busy = errno(sys.write(doesnt, "1"))
			local device = assert(sys.open("/dev/fabricator0"))
			local second = errno(sys.write(waits, "1")) -- waits for the first
			local first = assert(sys.ioctl(device, "next", "actions"))
			assert(sys.ioctl(device, "sync"))
			out(busy, second, first.event, tostring(first.ok))
			""");
		says("EBUSY ok work true");
	}

	/** A value's read at the first read and kept to its end, and again from its start. */
	@Test
	void anAttributeIsReadAgainFromItsStart() {
		var card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		boot();
		run("again", """
			local front = assert(sys.open("/sys/class/redstone/redstone0/front/powered", "r+"))
			local before, over = sys.read(front), sys.read(front)
			assert(sys.write(front, "7"))
			local still = sys.read(front)
			assert(sys.lseek(front, 0))
			out(before:sub(1, -2), #over, #still, sys.read(front):sub(1, -2), sys.stat("/sys/class/redstone/redstone0/front/powered").size,
			  errno(sys.open("/sys/class/redstone/redstone0/front/level", "w")))
			""");
		says("0 0 0 7 4096 EACCES");
	}
}
