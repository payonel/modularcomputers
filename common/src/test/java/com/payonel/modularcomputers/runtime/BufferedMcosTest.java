package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.SlowDevice;
import com.payonel.modularcomputers.runtime.Result;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * A buffered device in mcos (.agents/BUFFERED.md): a command while one runs blocks its thread only;
 * a stop ends the threads waiting to give it one; every file open on it sees its events.
 */
class BufferedMcosTest extends McosHarness {
	private final SlowDevice slow = new SlowDevice();

	BufferedMcosTest() {
		devices.put(Motherboard.exp(0), slow);
		ticks.add(slow::tick); // (its ticks: a work counts down with the machine's)
	}

	/**
	 * A command refused busy whose running one ends before the kernel looks (its end taken into the
	 * files as the thread blocks) is asked again at once: else it waits for an end already come, for
	 * ever (a loaded host's race: the square example hung on it).
	 */
	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(ints = {1, 2, 3})
	void aCommandWhoseWaitEndedAsItWasRefusedRunsAtOnce(int refusal) {
		slow.endAsItRefuses(refusal); // (at the first refusal, or a later one: the kernel asks again before it idles)
		file("race.lua", """
			local devices = require("devices")
			local slow = assert(devices.open("fabricator0"))
			assert(slow.work(50))
			assert(slow.work(1)) -- refused busy, and the first's end comes with the refusal
			assert(devices.sync(slow)) -- (both done)
			local out = io.open("/out", "w")
			out:write(slow.peek(), "\\n")
			out:close()
			""");
		boot();
		type("lua /race.lua\r");
		untilFile(root().resolve("out"), "2\n");
	}

	/** The user's case: a thread through a series of blocking commands, another making progress all the while. */
	@Test
	void aThreadRunningBlockingCommandsLeavesItsOtherThreadsRunning() {
		file("series.lua", """
			local devices = require("devices")
			local sys = require("sys")
			local thread = require("thread")
			local slow = assert(devices.open("fabricator0"))
			local counted, done = 0, false
			local counter = thread.create(function()
			  while not done do
			    counted = counted + 1
			    sys.sleep(0.05)
			  end
			end)
			local seen = {}
			for _ = 1, 3 do
			  assert(slow.work(5)) -- the second and third wait for the one before: this thread only
			  seen[#seen + 1] = counted
			end
			local works = slow.peek() -- a command too: it waits for the third work's end
			done = true
			counter:join()
			local out = io.open("/out", "w")
			out:write(works, " ", seen[1], " ", seen[2], " ", seen[3], " ", counted, "\\n")
			out:close()
			""");
		boot();
		type("lua /series.lua\r");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n"));
		long[] got = Arrays.stream(read(root().resolve("out")).trim().split(" ")).mapToLong(Long::parseLong).toArray();
		assertThat(got[0]).as("every work done, in turn").isEqualTo(3);
		assertThat(got[2]).as("the other thread ran while the second waited for the first").isGreaterThan(got[1]);
		assertThat(got[3]).as("and while the third waited").isGreaterThan(got[2]);
		assertThat(got[4]).as("and while the peek did").isGreaterThan(got[3]);
	}

	/**
	 * The user's case on a robot: a thread walks it through a series of blocking commands (each waits
	 * for the one before: the robot does one at a time), another thread counting all the while.
	 */
	@Test
	void aThreadWalksARobotThroughASeriesOfBlockingCommandsWhileAnotherMakesProgress() {
		com.payonel.modularcomputers.device.RoboticsDevice robotics = new com.payonel.modularcomputers.device.RoboticsDevice();
		java.util.List<String> asked = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
		int[] left = {0}; // (ticks till the move under way ends)
		robotics.moveWith(new com.payonel.modularcomputers.device.RoboticsDevice.Body() {
			@Override
			public String walk(double forward, double right, double up) {
				asked.add("walk " + (long) forward);
				left[0] = 6;
				return null;
			}

			@Override
			public String turn(double degrees) {
				asked.add("turn " + (long) degrees);
				left[0] = 3;
				return null;
			}

			@Override
			public void stop() {
			}

			@Override
			public Result position() {
				return Result.ok(java.util.Map.of("forward", 0L, "right", 0L, "up", 0L, "heading", 0L));
			}
		});
		ticks.add(() -> {
			if (left[0] > 0 && --left[0] == 0) {
				robotics.arrived(); // (the move under way ends: walk or turn)
			}
		});
		devices.put(Motherboard.exp(com.payonel.modularcomputers.machine.GolemLayout.ROBOTICS_LANE), robotics);
		file("walker.lua", """
			local devices = require("devices")
			local sys = require("sys")
			local thread = require("thread")
			local robot = assert(devices.open("robotics0"))
			local counted, done = 0, false
			local counter = thread.create(function()
			  while not done do
			    counted = counted + 1
			    sys.sleep(0.05)
			  end
			end)
			local seen = {}
			local walker = thread.create(function()
			  for _, step in ipairs({{"walk", 3}, {"turn", "right"}, {"walk", 2}, {"turn", "right"}, {"walk", 1}}) do
			    assert(robot[step[1]](step[2])) -- each waits for the one before, this thread only
			    seen[#seen + 1] = counted
			  end
			  robot.position() -- (a command too: it waits for the last walk's end)
			  seen[#seen + 1] = counted
			end)
			walker:join()
			done = true
			counter:join()
			local out = io.open("/out", "w")
			out:write(table.concat(seen, " "), "\\n")
			out:close()
			""");
		boot();
		type("lua /walker.lua\r");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n"));
		assertThat(asked).as("every command, in order").containsExactly("walk 3", "turn 90", "walk 2", "turn 90", "walk 1");
		long[] seen = Arrays.stream(read(root().resolve("out")).trim().split(" ")).mapToLong(Long::parseLong).toArray();
		for (int i = 1; i < seen.length; i++) {
			assertThat(seen[i]).as("the other thread ran while command " + (i + 1) + " waited for the one before").isGreaterThan(seen[i - 1]);
		}
	}

	/**
	 * A line written to a robot's file is a method's call by the method's own name (the user's,
	 * 2026-11-18: one name, the shell's and Lua's alike): walkTo, flyTo, land true, setPosition and
	 * setPathfinding reach the methods they name, and the old words (walkto, land force, position,
	 * pathfinding on) are no lines at all.
	 */
	@Test
	void aLineWrittenToARobotsFileCallsTheMethodItNames() {
		com.payonel.modularcomputers.device.RoboticsDevice robotics = new com.payonel.modularcomputers.device.RoboticsDevice();
		java.util.List<String> asked = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
		boolean[] moving = {false}; // (a move under way, ended at the next tick, as a body's moves end)
		robotics.moveWith(new com.payonel.modularcomputers.device.RoboticsDevice.Body() {
			@Override
			public String walk(double forward, double right, double up) {
				asked.add("walk " + (long) forward + " " + (long) right + " " + (long) up);
				moving[0] = true;
				return null;
			}

			@Override
			public String turn(double degrees) {
				return null;
			}

			@Override
			public String walkTo(double forward, double right, double up) {
				asked.add("walkTo " + (long) forward + " " + (long) right + " " + (long) up);
				moving[0] = true;
				return null;
			}

			@Override
			public String land(boolean force) {
				asked.add("land " + force);
				moving[0] = true;
				return null;
			}

			@Override
			public String setPosition(long forward, long right, long up, int heading) {
				asked.add("setPosition " + forward + " " + right + " " + up + " " + heading);
				return null;
			}

			@Override
			public void pathfinding(boolean on) {
				asked.add("setPathfinding " + on);
			}

			@Override
			public void stop() {
			}

			@Override
			public Result position() {
				return Result.ok(java.util.Map.of("forward", 0L, "right", 0L, "up", 0L, "heading", 0L));
			}
		});
		ticks.add(() -> {
			if (moving[0]) {
				moving[0] = false;
				robotics.arrived();
			}
		});
		devices.put(Motherboard.exp(com.payonel.modularcomputers.machine.GolemLayout.ROBOTICS_LANE), robotics);
		file("lines.lua", """
			local sys = require("sys")
			local out = io.open("/out", "w")
			for _, line in ipairs({"setPathfinding true", "walkTo 3 0 5", "land true", "setPosition 1 2 0 0", "setPathfinding false",
			    "walkto 3 0 5", "land force", "position 1 2 0 0", "pathfinding on"}) do
			  local fd = assert(sys.open("/dev/robotics0", "w"))
			  local wrote, why, errno = sys.write(fd, line .. "\\n")
			  sys.close(fd)
			  out:write(line, " ", tostring(errno or "ok"), "\\n")
			end
			out:close()
			""");
		boot();
		type("lua /lines.lua\r");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).lines().count() == 9);
		assertThat(asked).as("the methods named, in order").containsExactly("setPathfinding true", "walkTo 3 0 5", "land true",
			"setPosition 1 2 0 0", "setPathfinding false");
		assertThat(read(root().resolve("out"))).as("the old words are no lines").contains("walkto 3 0 5 EINVAL\n", "land force EINVAL\n",
			"position 1 2 0 0 EINVAL\n", "pathfinding on EINVAL\n");
	}

	/** A robot's file says how far it's off where its last command left it, one only turned there too: its heading last. */
	@Test
	void aRobotsFileSaysItsDriftAndItsHeadingInIt() {
		var drift = new java.util.concurrent.atomic.AtomicReference<java.util.Map<String, Object>>();
		var robotics = new com.payonel.modularcomputers.device.RoboticsDevice();
		robotics.moveWith(new com.payonel.modularcomputers.device.RoboticsDevice.Body() {
			@Override
			public String walk(double forward, double right, double up) {
				return null;
			}

			@Override
			public String turn(double degrees) {
				return null;
			}

			@Override
			public void stop() {
			}

			@Override
			public Result position() {
				return Result.ok(java.util.Map.of("forward", 0L, "right", 0L, "up", 0L, "heading", 0L));
			}

			@Override
			public java.util.Map<String, Object> drift() {
				return drift.get();
			}
		});
		devices.put(Motherboard.exp(com.payonel.modularcomputers.machine.GolemLayout.ROBOTICS_LANE), robotics);
		boot();
		type("cat /dev/robotics0 > /on\r");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("on")) && read(root().resolve("on")).contains("position"));
		assertThat(read(root().resolve("on"))).as("on its spot").doesNotContain("drift");
		drift.set(java.util.Map.of("forward", 0L, "right", 0L, "up", 0L, "heading", -90L));
		type("cat /dev/robotics0 > /turned\r");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("turned")) && read(root().resolve("turned")).contains("position"));
		assertThat(read(root().resolve("turned"))).endsWith("drift 0 0 0 -90\n");
	}

	@Test
	void aStopEndsTheThreadsWaitingToGiveItACommand() {
		file("stop.lua", """
			local devices = require("devices")
			local sys = require("sys")
			local thread = require("thread")
			local slow = assert(devices.open("fabricator0"))
			assert(slow.work(100000))
			local answer
			local waiter = thread.create(function()
			  answer = table.pack(slow.work(1)) -- waits: the device is busy
			end)
			while waiter:status() ~= "suspended" do sys.sleep(0.05) end -- (waiting in its work)
			assert(slow.stop()) -- free: at once; and the waiter's wait ends with it
			waiter:join()
			local out = io.open("/out", "w")
			out:write(tostring(answer[1]), " ", tostring(answer[2]), " ", tostring(answer[3]), " ", slow.peek(), "\\n")
			out:close()
			""");
		boot();
		type("lua /stop.lua\r");
		untilFile(root().resolve("out"), "nil stopped ECANCELED 0\n");
		assertThat(slow.working()).as("nothing started after the stop").isFalse();
	}

	@Test
	void everyFileOpenOnADeviceSeesItsEventsAndAnEndSaysHowItsCommandWent() {
		file("files.lua", """
			local devices = require("devices")
			local one = assert(devices.open("fabricator0"))
			local two = assert(devices.open("fabricator0"))
			assert(one.work(2))
			local a, b = devices.event(one), devices.event(two)
			assert(two.work(50))
			assert(one.stop())
			local ended = devices.event(two) -- (the second work's end: the stop's)
			local ok, why = ended.ok, ended.why
			local _, refused, errno = one.work(0) -- the device's own refusal: at once, nothing started
			local out = io.open("/out", "w")
			out:write(a.event, " ", tostring(a.ok), " ", b.event, " ", tostring(b.ok), " ", tostring(ok), " ", why, " ", refused, " ", errno, "\\n")
			out:close()
			""");
		boot();
		type("lua /files.lua\r");
		untilFile(root().resolve("out"), "work true work true false stopped bad_argument EINVAL\n");
	}

	/** A reader that keeps reading, however late, until it has its action's result: its events, how many were lost. */
	private static final String READER = """
		local sys = require("sys")
		local fd = assert(sys.open("/dev/fabricator0"))
		local started = io.open("/started", "w") started:close()
		assert(sys.ioctl(fd, "work", %d))
		sys.sleep(%s) -- (late: more than its file's pipe holds come meanwhile)
		local news, lost, ended = 0, 0, false
		while not ended do
		  local event = sys.ioctl(fd, "read")
		  lost = lost + (event.lost or 0)
		  if event.event == "work" then ended = true else news = news + 1 end
		end
		local out = io.open("/out", "w")
		out:write(news, " ", lost, "\\n")
		out:close()
		""";

	/**
	 * A reader that's late loses nothing the device had room for: what nobody asks for waits in the
	 * device, so a program that sleeps has its queue's whole capacity, not only its file's pipe.
	 */
	@Test
	void aReaderThatReadsLateLosesNothing() {
		slow.chatterEvery(1); // (an event a tick: far more than a file's room while it sleeps)
		file("reader.lua", READER.formatted(60, "2"));
		boot();
		type("lua /reader.lua\r");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n"));
		String[] said = read(root().resolve("out")).strip().split(" ");
		assertThat(Long.parseLong(said[1])).as("none lost").isZero();
		assertThat(Long.parseLong(said[0])).as("more than a file holds came while it slept: they waited in the device").isGreaterThan(32);
	}
}
