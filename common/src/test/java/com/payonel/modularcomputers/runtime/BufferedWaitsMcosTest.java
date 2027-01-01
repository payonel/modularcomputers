package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.device.CraftingCard;
import com.payonel.modularcomputers.device.RoboticsDevice;
import com.payonel.modularcomputers.machine.GolemLayout;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.SlowDevice;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * What wakes a command waiting on a buffered device, in mcos (the code review's cases): another
 * device's news (a crafting card waits for its robot's moves), news another thread's waiting
 * command took, a stop written as a line, a close's last line, a write that never came back, and a
 * wait for an end with a time limit while other news keeps coming.
 */
class BufferedWaitsMcosTest extends McosHarness {
	private final RoboticsDevice robotics = new RoboticsDevice();
	/** What the robot's stand-in body was asked, in order. */
	private final List<String> asked = Collections.synchronizedList(new java.util.ArrayList<>());
	/** Ticks till the move under way ends. */
	private final int[] left = {0};
	/** How many ticks a walk takes (a block's worth, about). */
	private static final int WALK_TICKS = 6;
	/** The robot's crafting card (null: none), and what it was doing at each of the robot's arrivals. */
	private CraftingCard card;
	private final List<String> cardAtArrivals = Collections.synchronizedList(new java.util.ArrayList<>());

	BufferedWaitsMcosTest() {
		robotics.moveWith(new RoboticsDevice.Body() {
			@Override
			public String walk(double forward, double right, double up) {
				asked.add("walk " + (long) forward);
				left[0] = WALK_TICKS * (int) Math.max(1, Math.abs(forward));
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
				left[0] = 0;
			}

			@Override
			public Result position() {
				return Result.ok(Map.of("forward", 0L, "right", 0L, "up", 0L, "heading", 0L));
			}
		});
		ticks.add(() -> {
			if (left[0] > 0 && --left[0] == 0) {
				if (card != null) {
					cardAtArrivals.add(card.state());
				}
				robotics.arrived(); // (the move under way ends)
			}
		});
		devices.put(Motherboard.exp(GolemLayout.ROBOTICS_LANE), robotics);
	}

	/** A crafting card in the robot: its bench makes 4 sticks a craft, and stores all. */
	private CraftingCard card() {
		CraftingCard card = new CraftingCard();
		card.benchIn(new CraftingCard.Bench() {
			@Override
			public boolean robotics() {
				return true;
			}

			@Override
			public RoboticsDevice robot() {
				return robotics;
			}

			@Override
			public Result list() {
				return Result.ok(List.of());
			}

			@Override
			public Result craft() {
				return Result.ok(Map.of("name", "minecraft:stick", "count", 4L));
			}

			@Override
			public Result move(int from, int to, int count) {
				return Result.ok(0L);
			}

			@Override
			public Result equip(int slot) {
				return Result.ok();
			}

			@Override
			public Result pickup() {
				return Result.ok(0L);
			}

			@Override
			public Result drop(String face, int slot, int count) {
				asked.add("drop " + face + " " + slot + " " + count);
				return Result.ok(0L);
			}

			@Override
			public Result store(String face, int slot, int count, int to) {
				asked.add("store " + face);
				return Result.ok(true, 0L);
			}

			@Override
			public Result take(String face, int slot, int count, int to) {
				return Result.ok(0L);
			}
		});
		ticks.add(card::tick);
		devices.put(Motherboard.exp(0), card);
		this.card = card;
		return card;
	}

	/**
	 * A craft's start costs its robot nothing (the user's): the robot walks while its card crafts, the
	 * card's next craft waits for its own, and a sync waits for its queue to empty.
	 */
	@Test
	void theRobotWalksWhileItsCardCraftsAndTheCardsNextCraftWaitsForIt() {
		card();
		file("craftwalk.lua", """
			local devices = require("devices")
			local card = assert(devices.open("crafting0"))
			local robot = assert(devices.open("robotics0"))
			assert(card.craft(50))
			assert(robot.walk(1)) -- at once: the craft is the card's
			assert(devices.sync(robot))
			assert(card.craft(1)) -- waits: the card's crafting
			assert(devices.sync(card))
			local first, second = devices.event(card), devices.event(card) -- (each craft's end, in order)
			local ok = second.ok
			first, second = first.result, second.result
			local out = io.open("/out", "w")
			out:write(first.count, " ", tostring(ok), " ", second.count, "\\n")
			out:close()
			""");
		boot();
		type("lua /craftwalk.lua\r");
		untilFile(root().resolve("out"), "200 true 4\n");
		assertThat(asked).containsExactly("walk 1");
		assertThat(cardAtArrivals).as("the walk ended while the card crafted").containsExactly(CraftingCard.CRAFTING);
	}

	/** The card waits for its robot's walk (the robot's end ends it). */
	@Test
	void aCardsCommandWaitingForItsRobotsWalkRunsOnceItsWalked() {
		card();
		file("walkstore.lua", """
			local devices = require("devices")
			local card = assert(devices.open("crafting0"))
			local robot = assert(devices.open("robotics0"))
			assert(robot.walk(3))
			local stored, left = card.store("front") -- waits: its robot's walking
			local out = io.open("/out", "w")
			out:write(tostring(stored), " ", tostring(left), "\\n")
			out:close()
			""");
		boot();
		type("lua /walkstore.lua\r");
		untilFile(root().resolve("out"), "true 0\n");
		assertThat(asked).containsExactly("walk 3", "store front");
	}

	/**
	 * A line written to a crafting card's file is drop's call by its own name, its arguments as the
	 * method takes them (the user's: no exceptions), its face left off its own default (below); the
	 * old lines (a face alone, an empty line) aren't calls: EINVAL.
	 */
	@Test
	void aLineWrittenToACraftingCardsFileCallsDropWithItsArguments() {
		card();
		file("lines.lua", """
			local sys = require("sys")
			local out = io.open("/out", "w")
			for _, line in ipairs({"drop", "drop up", "drop up 3", "drop up 3 2", "drop 4", "down", "", "drop up 3 2 1", "drop up x"}) do
			  local fd = assert(sys.open("/dev/crafting0", "w"))
			  local wrote, why, errno = sys.write(fd, line .. "\\n")
			  sys.close(fd)
			  out:write("[", line, "] ", tostring(errno or "ok"), "\\n")
			end
			out:close()
			""");
		boot();
		type("lua /lines.lua\r");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).lines().count() == 9);
		int all = Integer.MAX_VALUE; // (no count given: all of it)
		assertThat(asked).as("drop's calls, in order").containsExactly("drop down 0 " + all, "drop up 0 " + all, "drop up 3 " + all,
			"drop up 3 2", "drop down 4 " + all);
		assertThat(read(root().resolve("out"))).as("the old lines, and too many or bad arguments, are no calls")
			.contains("[down] EINVAL\n", "[] EINVAL\n", "[drop up 3 2 1] EINVAL\n", "[drop up x] EINVAL\n");
	}

	/** A card's craft is its own: its robot's stop leaves it, and the card's stop ends it, which says so. */
	@Test
	void aCardsStopEndsItsCraftAndItsRobotsStopLeavesIt() {
		CraftingCard card = card();
		file("stopcraft.lua", """
			local devices = require("devices")
			local card = assert(devices.open("crafting0"))
			local robot = assert(devices.open("robotics0"))
			assert(card.craft(50))
			robot.stop() -- (the robot's own: the craft goes on)
			assert(robot.walk(1))
			assert(devices.sync(robot))
			card.stop()
			local ended = devices.event(card)
			local ok, why, call = ended.ok, ended.why, ended.call -- (its call: the count asked, the crafts done)
			local out = io.open("/out", "w")
			out:write(tostring(ok), " ", why, " ", tostring(call.args[1]), " ", tostring(call.progress > 0), "\\n") -- (crafts done while it walked)
			out:close()
			""");
		boot();
		type("lua /stopcraft.lua\r");
		untilFile(root().resolve("out"), "false stopped 50 true\n");
		assertThat(card.state()).as("its craft's over").isEqualTo(CraftingCard.IDLE);
	}

	/** A card refused for its robot's sake can take a command (poll's OUT) once its robot's moves end, not before: the refusal names the robot. */
	@Test
	void aCardBusyForItsRobotCanTakeACommandOnceItsRobotIsIdle() {
		card();
		file("cardout.lua", """
			local sys = require("sys")
			local robot, card = assert(sys.open("/dev/robotics0")), assert(sys.open("/dev/crafting0"))
			assert(sys.ioctl(robot, "walk", 60))
			local _, _, errno, failure = sys.ioctl(card, "store", "front")
			local early = next(sys.poll({[card] = {OUT = true}}, 0))
			sys.poll({[card] = {OUT = true}})
			local idle, stored = sys.ioctl(robot, "sync"), sys.ioctl(card, "store", "front")
			local file = io.open("/sys/class/robotics/robotics0/id")
			local out = io.open("/out", "w")
			out:write(errno, " ", tostring(failure.id == file:read("l")), " ", tostring(early), " ", tostring(idle), " ", tostring(stored), "\\n")
			out:close()
			""");
		boot();
		type("lua /cardout.lua\r");
		untilFile(root().resolve("out"), "EBUSY true nil true true\n");
	}

	/**
	 * A robot's stop ends the threads waiting on its crafting card for its moves (devfs's stops, by
	 * the card's blocker): what they'd have done came after what was stopped, as a thread waiting on
	 * the robot itself is ended. The card's command never goes.
	 */
	@Test
	void aRobotsStopEndsTheThreadsWaitingOnItsCardForItsMoves() {
		card();
		file("stopcard.lua", """
			local sys = require("sys")
			local thread = require("thread")
			local devices = require("devices")
			local robot = assert(devices.open("robotics0"))
			assert(robot.walk(60))
			local answer
			local storer = thread.create(function()
			  local card = assert(devices.open("crafting0"))
			  answer = table.pack(card.store("front")) -- waits: its robot's walking
			end)
			while storer:status() ~= "suspended" do sys.sleep(0.05) end -- (waiting in its store)
			robot.stop()
			storer:join()
			local out = io.open("/out", "w")
			out:write(tostring(answer[1]), " ", tostring(answer[3]), "\\n")
			out:close()
			""");
		boot();
		type("lua /stopcard.lua\r");
		untilFile(root().resolve("out"), "nil ECANCELED\n");
		assertThat(asked).as("the card's store never went").containsExactly("walk 60");
	}

	/** "stop" written as a line (a set's stop) ends the threads waiting to give the robot commands, as stop() does. */
	@Test
	void aStopWrittenAsALineEndsTheWaitsAsAStopDoes() {
		file("linestop.lua", """
			local sys = require("sys")
			local thread = require("thread")
			local fd = assert(sys.open("/dev/robotics0", "w"))
			local answer
			local feeder = thread.create(function()
			  answer = table.pack(sys.write(fd, "walk 60\\nturn right\\nwalk 2\\n")) -- the turn waits for the walk
			end)
			while feeder:status() ~= "suspended" do sys.sleep(0.05) end -- (waiting in its write)
			local stop = assert(sys.open("/dev/robotics0", "w"))
			assert(sys.write(stop, "stop\\n"))
			feeder:join()
			local out = io.open("/out", "w")
			out:write(tostring(answer[1]), " ", tostring(answer[3]), "\\n")
			out:close()
			""");
		boot();
		type("lua /linestop.lua\r");
		untilFile(root().resolve("out"), "nil ECANCELED\n");
		assertThat(asked).as("nothing after the stop").containsExactly("walk 60");
	}

	/** A last line with no end, written to a busy robot, goes at the close, which waits for it (its descriptor open meanwhile). */
	@Test
	void aClosesLastLineWaitsForABusyRobotAndGoes() {
		file("lastline.lua", """
			local sys = require("sys")
			local fd = assert(sys.open("/dev/robotics0", "w"))
			assert(sys.write(fd, "walk 2\\nturn right"))
			local closed, why, errno = sys.close(fd)
			local out = io.open("/out", "w")
			out:write(tostring(closed), " ", tostring(errno), "\\n")
			out:close()
			""");
		boot();
		type("lua /lastline.lua\r");
		untilFile(root().resolve("out"), "true nil\n");
		assertThat(asked).containsExactly("walk 2", "turn 90");
	}

	/**
	 * A last line with no end, written to a busy robot by a process that ends without closing its
	 * file, goes as it ends (its files closed as close does, Linux's filp_close flushing them), and
	 * the process ends only once it's gone: however it ends (its end, os.exit, an error), its exit
	 * status as it was. Its exit released the descriptor straight to the file's close, which
	 * dropped the line the busy robot refused.
	 */
	@Test
	void aLastLineAProcessLeavesForABusyRobotGoesAsItEnds() {
		file("ends.lua", """
			local sys = require("sys")
			local fd = assert(sys.open("/dev/robotics0", "w"))
			assert(sys.write(fd, "walk 2\\nturn " .. arg[1]))
			if arg[2] == "exit" then
			  os.exit(3)
			elseif arg[2] == "error" then
			  error("ends here")
			end
			""");
		boot();
		type("lua /ends.lua right; echo $? > /st1; lua /ends.lua left exit; echo $? > /st2; "
			+ "lua /ends.lua around error 2> /dev/null; echo $? > /st3; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(asked).as("each last line went, each after its walk")
			.containsExactly("walk 2", "turn 90", "walk 2", "turn -90", "walk 2", "turn 180");
		assertThat(read(root().resolve("st1"))).isEqualTo("0\n");
		assertThat(read(root().resolve("st2"))).isEqualTo("3\n");
		assertThat(read(root().resolve("st3"))).isEqualTo("1\n");
	}

	/** A write that waited and never came back (its thread killed) leaves nothing behind: the next write on the file is its own. */
	@Test
	void aWriteThatNeverCameBackLeavesNoLinesForTheNext() {
		file("killed.lua", """
			local sys = require("sys")
			local thread = require("thread")
			local fd = assert(sys.open("/dev/robotics0", "w"))
			local feeder = thread.create(function()
			  sys.write(fd, "walk 3\\nturn right\\n") -- the turn waits for the walk
			end)
			while feeder:status() ~= "suspended" do sys.sleep(0.05) end -- (waiting in its write)
			feeder:kill()
			assert(sys.write(fd, "walk 1\\n")) -- waits for the walk 3, then goes: only it
			local out = io.open("/out", "w")
			out:write("done\\n")
			out:close()
			""");
		boot();
		type("lua /killed.lua\r");
		untilFile(root().resolve("out"), "done\n");
		assertThat(asked).as("the killed write's turn never went").containsExactly("walk 3", "walk 1");
	}

	/**
	 * News a waiting command's retry took into another thread's file wakes that thread (the retry
	 * counts as the pass's progress): its wait on the device would otherwise sleep through it, the
	 * device's interrupt already down.
	 */
	@Test
	void newsAWaitingCommandTookWakesTheThreadPollingTheSameFile() {
		SlowDevice slow = new SlowDevice();
		devices.put(Motherboard.exp(1), slow);
		ticks.add(slow::tick);
		file("news.lua", """
			local devices = require("devices")
			local thread = require("thread")
			local slow = assert(devices.open("fabricator0"))
			local worker = thread.create(function()
			  assert(slow.work(100000))
			  slow.work(1) -- waits: busy
			end)
			local ready = io.open("/ready", "w")
			ready:write("1\\n")
			ready:close()
			local got
			repeat
			  got = devices.event(slow)
			until got.event == "news"
			local out = io.open("/out", "w")
			out:write(got.event, "\\n")
			out:close()
			""");
		boot();
		type("lua /news.lua\r");
		untilFile(root().resolve("ready"), "1\n");
		settle(() -> slow.working());
		untilIdle(); // (both threads waiting: the worker's command, the main thread's poll)
		// A wake no thread takes (a device joining: the bus's interrupt), so the pass it makes moves no
		// thread on but the waiting command's retry, whose call brings the news.
		server.add(() -> {
			slow.newsAtNextRefusal(); // (the waiting command's look, in the pass this wake makes: news comes during its call)
			devices.put("id:joining", new SlowDevice());
			com.payonel.modularcomputers.machine.TestBus.of(machine, devices);
		});
		untilFile(root().resolve("out"), "news\n");
	}

	/**
	 * A sync waits until the device's queue is empty, however much news comes meanwhile, its thread
	 * only, and takes none of the device's events: how the work went is still there to read.
	 */
	@Test
	void aSyncWaitsForTheQueueThroughOtherNewsAndLeavesItsEvents() {
		SlowDevice slow = new SlowDevice();
		slow.chatterEvery(5); // (news four times a second: none of it the work's end)
		devices.put(Motherboard.exp(1), slow);
		ticks.add(slow::tick);
		file("sync.lua", """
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
			assert(slow.work(30))
			local before = counted
			local synced = devices.sync(slow)
			local after = counted
			local working = slow.get().working
			local ended
			repeat
			  ended = devices.event(slow, 0)
			until not ended or ended.event == "work"
			done = true
			counter:join()
			local out = io.open("/out", "w")
			out:write(tostring(synced), " ", tostring(working), " ", tostring(ended and ended.ok), " ", tostring(after > before), "\\n")
			out:close()
			""");
		boot();
		type("lua /sync.lua\r");
		untilFile(root().resolve("out"), "true false true true\n");
	}

	/** The robot's sync (the user's case: its walk done before a field picks it up) waits for its walk, its end left to read. */
	@Test
	void theRobotsSyncWaitsForItsWalkAndLeavesItsEnd() {
		file("syncwalk.lua", """
			local devices = require("devices")
			local robot = assert(devices.open("robotics0"))
			assert(robot.walk(3))
			assert(devices.sync(robot))
			local f = io.open("/synced", "w")
			f:write(tostring(robot.get().state), "\\n")
			f:close()
			local ended = devices.event(robot, 0)
			local out = io.open("/out", "w")
			out:write(tostring(ended and ended.event), " ", tostring(ended and ended.ok), "\\n")
			out:close()
			""");
		boot();
		type("lua /syncwalk.lua\r");
		untilFile(root().resolve("out"), "walk true\n");
		assertThat(read(root().resolve("synced"))).as("synced once its walk was done").isEqualTo("idle\n");
		assertThat(asked).containsExactly("walk 3");
	}

	/**
	 * A field's stop never waits (the user's: a stop is a stop): written as a line while a move runs,
	 * it ends the move, stopped, and the field holds on; a release after it lets go. (One door: a
	 * release is a command, waiting for a move under way.)
	 */
	@Test
	void aStopWrittenAsALineEndsAMoveAtOnceAndAReleaseThenLetsGo() {
		com.payonel.modularcomputers.device.FieldCard field = new com.payonel.modularcomputers.device.FieldCard();
		boolean[] holding = {false};
		boolean[] stopped = {false};
		field.projectorIn(new com.payonel.modularcomputers.device.FieldCard.Projector() {
			@Override
			public Result scan(double range) {
				return Result.ok(List.of());
			}

			@Override
			public Result capture(String id, double[] at) {
				holding[0] = true;
				return Result.ok("minecraft:pig");
			}

			@Override
			public Result move(double forward, double right, double up) {
				return Result.ok(true); // (it moves until it's told it arrived: never, here)
			}

			@Override
			public void stop() {
				stopped[0] = holding[0]; // (still holding as it stops)
			}

			@Override
			public void release() {
				holding[0] = false;
			}

			@Override
			public Map<String, Object> where() {
				return holding[0] ? Map.of("name", "minecraft:pig", "id", "pig", "at", Map.of("forward", 0.0, "right", 0.0, "up", 0.0)) : null;
			}

			@Override
			public String check() {
				return null;
			}
		});
		devices.put(Motherboard.exp(1), field);
		file("letgo.lua", """
			local devices = require("devices")
			local field = assert(devices.open("field0"))
			assert(field.capture("pig"))
			assert(field.move(0, 0, 3)) -- (it never arrives)
			local f = assert(io.open("/dev/field0", "w"))
			f:write("stop\\nrelease\\n")
			f:close()
			local ended = devices.event(field)
			while ended.event ~= "move" do
			  ended = devices.event(field)
			end
			local ok, why = ended.ok, ended.why
			local out = io.open("/out", "w")
			out:write(tostring(ok), " ", why, "\\n")
			out:close()
			""");
		boot();
		type("lua /letgo.lua\r");
		untilFile(root().resolve("out"), "false stopped\n");
		assertThat(stopped[0]).as("stopped, still holding").isTrue();
		assertThat(holding[0]).as("then let go").isFalse();
	}

	/** A redstone file read anew from its start (seek, the GPIO way) keeps an action's result for its read (a lossless queue): only the faces' changes are in the state. */
	@Test
	void aRedstoneFileReadAnewKeepsASetsEnd() {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(1), card);
		file("seek.lua", WAITS + """
			local sys = require("sys")
			local fd = assert(sys.open("/dev/redstone0"))
			assert(sys.ioctl(fd, "set", {north = {powered = 7}}))
			sys.sleep(0.5) -- (its tick applies it: its end waits)
			sys.poll({[fd] = {PRI = true}}, 1) -- (a poll takes what's come into the file)
			assert(sys.lseek(fd, 0))
			sys.read(fd, 1000)
			local ended = waitread(fd)
			local out = io.open("/out", "w")
			out:write(tostring(ended and ended.event), " ", tostring(ended and ended.ok), "\\n")
			out:close()
			""");
		boot();
		type("lua /seek.lua\r");
		untilFile(root().resolve("out"), "set true\n");
	}
}
