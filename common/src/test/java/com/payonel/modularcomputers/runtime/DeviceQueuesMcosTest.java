package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.device.CardKind;
import com.payonel.modularcomputers.device.NetworkCard;
import com.payonel.modularcomputers.device.RedstoneCard;
import com.payonel.modularcomputers.device.RoboticPiston;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.SlowDevice;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

/**
 * A device's queues through its /dev file (the user's design, 2026-12-30: .agents/QUEUES.md): every
 * file open to read has a pipe a queue and is given everything; mcos goes only by a queue's lossless:
 * a full pipe holds a lossless queue up, and drops the oldest of a lossy one, saying so (lost).
 */
class DeviceQueuesMcosTest extends McosHarness {
	/** What devfs holds a file, of each queue (its FILE_ITEMS). */
	private static final int PIPE = 32;
	/** What the device holds of each queue (a queue's default capacity). */
	private static final int DEVICE = 512;
	/** Ticks a test watches something that must not happen. */
	private static final int WATCHED_TICKS = 60;

	private final SlowDevice slow = new SlowDevice();

	DeviceQueuesMcosTest() {
		devices.put(Motherboard.exp(0), slow);
		ticks.add(slow::tick);
	}

	/** What a program of these starts with: out(...) writes /out whole; say(name) and heard(name) are files between it and the test. */
	private static final String START = """
			local sys = require("sys")
		local DEV = "/dev/fabricator0"
		local function mark(name) io.open("/" .. name, "w"):close() end
		local function out(...)
		  local f = io.open("/out", "w")
		  f:write(table.concat({...}, " "), "\\n")
		  f:close()
		end
		local function more(fd) return next(sys.poll({[fd] = {PRI = true}}, 0)) ~= nil end
		""";

	private void run(String name, String program) {
		file(name + ".lua", START + program);
		type("lua /" + name + ".lua 2> /" + name + ".err\r");
	}

	private void background(String name, String program) {
		file(name + ".lua", START + program);
		type("lua /" + name + ".lua 2> /" + name + ".err &\r");
	}

	private void marked(String name) {
		settle(() -> Files.isRegularFile(root().resolve(name)));
	}

	private void says(String text) {
		settle(() -> Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n") || errors().length() > 0);
		assertThat(errors()).isEmpty();
		assertThat(read(root().resolve("out"))).isEqualTo(text + "\n");
	}

	private String errors() {
		try (var files = Files.list(root())) {
			StringBuilder all = new StringBuilder();
			files.filter(file -> file.toString().endsWith(".err")).forEach(file -> all.append(read(file)));
			return all.toString();
		} catch (java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	/**
	 * Runs for a while, then the computer must come to rest: what's held up waits, it doesn't spin. (On a
	 * loaded host what it was at can take a while yet: it has settle's time, which a spin never ends in.)
	 */
	private void watchedAndIdle() {
		int[] count = {0};
		settle(() -> ++count[0] > WATCHED_TICKS);
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		var waited = new java.util.ArrayDeque<Boolean>();
		settle(() -> {
			waited.add(runner.state() == Runner.State.WAITING);
			if (waited.size() > WATCHED_TICKS) {
				waited.remove();
			}
			return waited.size() == WATCHED_TICKS && waited.stream().filter(is -> is).count() > WATCHED_TICKS / 2;
		});
	}

	private void at(Runnable what) {
		server.add(what);
	}

	/**
	 * What a program gives actions with till they're held up: give(fd) starts a thread giving one after
	 * another (given counts them, failed is the errno that ended it), and stuck() returns once none goes any
	 * more. The program fills the device, never the test: the firmware takes a few items ahead as a wait
	 * ends, which makes room, so a device just filled may take an action yet, as it should. If actions are
	 * never held up, stuck() never returns.
	 */
	private static final String GIVE = """
		local given, failed = 0, nil
		local function give(fd)
		  return sys.thread(function()
		    while true do
		      local action, _, errno = sys.ioctl(fd, "work", 1)
		      if not action then failed = errno return end
		      assert(math.type(action) == "integer")
		      given = given + 1
		    end
		  end)
		end
		local function stuck()
		  local was
		  repeat was = given sys.sleep(2) until given == was
		  return was
		end
		""";

	// An ioctl waits, as Linux's, unless its file is set O_NONBLOCK: then poll does.

	/** On a file set O_NONBLOCK, no item is EAGAIN, a busy device's refusal EBUSY with the board's failure, a sync that isn't done EAGAIN; OUT waits till it can take a command. */
	@Test
	void onAFileSetNonblockNoIoctlWaitsAndPollSaysWhenToAskAgain() {
		boot();
		run("never", """
			local fd = assert(sys.open(DEV, "r", {O_NONBLOCK = true}))
			local function can(seconds) return next(sys.poll({[fd] = {OUT = true}}, seconds)) ~= nil end
			local function errno(...) local a, _, e = ... return a == nil and tostring(e) or "ok" end
			local nothing, named, idle = errno(sys.ioctl(fd, "next")), errno(sys.ioctl(fd, "next", "actions")), errno(sys.ioctl(fd, "sync"))
			local before = can(0)
			local first = assert(sys.ioctl(fd, "work", 200))
			local working, during = errno(sys.ioctl(fd, "sync")), can(0)
			local none, why, busy, failure = sys.ioctl(fd, "work", 1)
			local refused, unread = can(0), errno(sys.ioctl(fd, "next", "actions"))
			assert(can()) -- (it waits)
			local done = sys.ioctl(fd, "next", "actions")
			local second = sys.ioctl(fd, "work", 1)
			out(nothing, named, idle, tostring(before), working, tostring(during), tostring(none), why, busy, failure.why, failure.queue,
			  tostring(refused), unread, tostring(done.action == first), math.type(second))
			""");
		says("EAGAIN EAGAIN ok true EAGAIN false nil busy EBUSY busy actions false EAGAIN true integer");
	}

	/** Its own results, unread, fill their queue: an action is refused for now too, and a read of one makes room. */
	@Test
	void anActionWithItsResultsUnreadIsRefusedForNowTillOneIsRead() {
		boot();
		run("unread", """
			local fd = assert(sys.open(DEV, "r", {O_NONBLOCK = true}))
			local function can(seconds) return next(sys.poll({[fd] = {OUT = true}}, seconds)) ~= nil end
			local why, errno, failure
			repeat
			  local action
			  action, why, errno, failure = sys.ioctl(fd, "work", 1)
			  if why == "busy" then can() end
			until why == "limit"
			local full = can(0.5)
			local action
			repeat -- (the first reads make room in what the firmware had taken ahead, not in the device yet)
			  if can(0) then action = sys.ioctl(fd, "work", 1) else assert(sys.ioctl(fd, "next", "actions")) end
			until action
			out(errno, failure.of, tostring(full), math.type(action))
			""");
		says("EBUSY actions false integer");
	}

	/** PRI for the queues a poll names: what the others have doesn't end the wait. One the file hasn't is EINVAL, as is no list. */
	@Test
	void aPollForTheQueuesItNamesWaitsForThose() {
		boot();
		run("named", """
			local fd = assert(sys.open(DEV))
			local function has(queues, seconds)
			  local ready, _, errno = sys.poll({[fd] = {PRI = true, queues = queues}}, seconds)
			  return ready and tostring(ready[fd] ~= nil and ready[fd].PRI) or errno
			end
			mark("open")
			local any = has(nil, 60)
			local actions, events, nosuch = has({"actions"}, 0.2), has({"actions", "events"}, 0), has({"events", "nosuch"}, 0)
			local name, none, set = has("events", 0), has({}, 0), has({events = true}, 0)
			assert(sys.ioctl(fd, "subscribe", "events"))
			local unheard = has({"actions"}, 0)
			assert(sys.ioctl(fd, "subscribe"))
			assert(sys.ioctl(fd, "work", 5))
			out(any, actions, events, nosuch, name, none, set, unheard, has({"actions"}, 60), sys.ioctl(fd, "next", "actions").event)
			""");
		marked("open");
		at(() -> slow.newsBurst(3));
		says("true false true EINVAL EINVAL EINVAL EINVAL EINVAL true work");
	}

	// Actions and their results.

	@Test
	void anActionAnswersItsNumberAndItsResultNamesIt() {
		boot();
		run("a", """
			local fd = assert(sys.open(DEV))
			local first = assert(sys.ioctl(fd, "work", 2))
			local second = assert(sys.ioctl(fd, "work", 1))
			local a, b = sys.ioctl(fd, "next", "actions"), sys.ioctl(fd, "next", "actions")
			out(tostring(a.action == first), tostring(b.action == second), tostring(first < a.seq and a.seq < second and second < b.seq),
			  a.event, tostring(a.ok), math.type(first))
			""");
		says("true true true work true integer");
	}

	/** The user's worry, 2026-12-30: with one queue for both, a burst of the world's events lost a walk's result. */
	@Test
	void aBurstOfTheWorldsEventsNeverCostsAResult() {
		boot();
		run("burst", """
			local fd = assert(sys.open(DEV))
			local action = assert(sys.ioctl(fd, "work", 3))
			mark("working")
			sys.sleep(1) -- (a storm of events meanwhile)
			local done = sys.ioctl(fd, "next", "actions")
			out(tostring(done.action == action), tostring(done.ok), tostring(sys.ioctl(fd, "next", "events").lost))
			""");
		marked("working");
		at(() -> slow.newsBurst(DEVICE + 100));
		says("true true 100");
	}

	/**
	 * A program that only gives a device commands goes on for ever (the manual's blink example): a file
	 * open only to write has no pipes, and with no readers a lossless queue's items are dropped.
	 */
	@Test
	void aFileOpenOnlyToWriteNeverFillsAndNeverHoldsAnyoneUp() {
		RedstoneCard card = new RedstoneCard();
		devices.put(Motherboard.exp(1), card);
		boot();
		run("blink", """
			local fd = assert(sys.open("/dev/redstone0", "w"))
			local writes = 0
			for i = 1, %d do
			  assert(sys.ioctl(fd, "set", {north = {powered = i %% 16}}))
			  writes = writes + 1
			end
			assert(sys.ioctl(fd, "sync"))
			local late = assert(sys.open("/dev/redstone0")) -- (from its open on: none of them)
			out(writes, tostring(more(late)))
			""".formatted(DEVICE + PIPE + 60));
		says((DEVICE + PIPE + 60) + " false");
	}

	/** The user's rule: a lossless queue with a reader that doesn't read holds the next action, whoever gives it, till that reader reads or closes. */
	@Test
	void aReaderThatNeverReadsHoldsTheNextActionTillItCloses() {
		boot();
		background("holder", """
			local fd = assert(sys.open(DEV))
			mark("held")
			while not sys.stat("/letgo") do sys.sleep(0.2) end
			sys.close(fd)
			mark("closed")
			sys.sleep(1000)
			""");
		marked("held");
		at(() -> slow.resultsUnread(DEVICE)); // (its pipe takes some, the rest wait in the device)
		run("giver", GIVE + """
			give(assert(sys.open(DEV, "w")))
			local was = stuck() -- no room for a result: the next waits
			mark("stuck")
			while given == was do sys.sleep(1) end
			out("goes on")
			""");
		marked("stuck");
		watchedAndIdle();
		file("letgo", "");
		says("goes on");
	}

	@Test
	void aProgramThatNeverReadsItsOwnResultsWaitsOnItselfTillAnotherThreadReadsOne() {
		boot();
		run("self", GIVE + """
			local fd = assert(sys.open(DEV))
			mark("open")
			while not more(fd) do sys.sleep(0.1) end
			give(fd)
			local was = stuck() -- its own pipe full, and the device behind it
			while given == was do assert(sys.ioctl(fd, "next", "actions")) end -- (room in its pipe, so in the device)
			out("goes on")
			""");
		marked("open");
		at(() -> slow.resultsUnread(DEVICE));
		says("goes on");
	}

	/** With subscribe("events") a file isn't given results, so it needn't read them. */
	@Test
	void aFileSubscribedOnlyToEventsHoldsNoActionUp() {
		boot();
		run("events", """
			local fd = assert(sys.open(DEV))
			assert(sys.ioctl(fd, "subscribe", "events"))
			for i = 1, %d do assert(sys.ioctl(fd, "work", 1)) end
			assert(sys.ioctl(fd, "sync"))
			out(sys.ioctl(fd, "peek"), tostring(more(fd)))
			""".formatted(DEVICE + PIPE + 10));
		says((DEVICE + PIPE + 10) + " false");
	}

	@Test
	void aResultGoesToWhoeverElseReadsOnceItsGiversFileIsClosed() {
		boot();
		run("gone", """
			local other = assert(sys.open(DEV))
			local fd = assert(sys.open(DEV, "w"))
			local action = assert(sys.ioctl(fd, "work", 5))
			sys.close(fd) -- (the action goes on)
			local done = sys.ioctl(other, "next", "actions")
			out(tostring(done.action == action), tostring(done.ok))
			""");
		says("true true");
	}

	// Lossy queues.

	/**
	 * A reader that's late loses its own oldest, never another's, and is told how many: lost covers what
	 * the device lost and what its file did, one number, on the item right after the gap.
	 */
	@Test
	void aLateReaderIsToldAllItLostAndAnotherLosesNothing() {
		boot();
		background("late", """
			local late, quick = assert(sys.open(DEV)), assert(sys.open(DEV))
			local function take(fd, seen)
			  local item = sys.ioctl(fd, "next", "events")
			  seen.n, seen.lost = seen.n + 1, seen.lost + (item.lost or 0)
			  if seen.last and item.seq ~= seen.last + 1 + (item.lost or 0) then seen.wrong = seen.wrong + 1 end
			  seen.last = item.seq
			end
			local q, l = {n = 0, lost = 0, wrong = 0}, {n = 0, lost = 0, wrong = 0}
			mark("open")
			while q.n < 100 do take(quick, q) end -- (as they come: 'late' reads none of them)
			mark("taken")
			while not sys.stat("/filled") do sys.sleep(0.1) end
			while more(quick) do take(quick, q) end
			while more(late) do take(late, l) end
			out(q.n + q.lost, tostring(q.lost > 0), q.wrong, l.n, l.lost, l.wrong)
			""");
		marked("open");
		at(() -> slow.newsBurst(100));
		marked("taken");
		at(() -> {
			slow.newsBurst(DEVICE + 50); // (more than the device holds: it loses about 50, less what the kernel, woken by the first, took meanwhile)
			file("filled", "");
		});
		settle(() -> Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n"));
		assertThat(errors()).isEmpty();
		int total = 100 + DEVICE + 50;
		assertThat(read(root().resolve("out"))).as("each item read or counted, once: the quick one's, told of the device's; the late one's pipe holds " + PIPE)
			.isEqualTo(total + " true 0 " + PIPE + " " + (total - PIPE) + " 0\n");
	}

	/** Evdev's way: a file reads from its open on, never a backlog; nor is it told of what was lost before. */
	@Test
	void aFileReadsFromItsOpenOnWhateverWaitedBeforeEvenInAFullDevice() {
		boot();
		at(() -> slow.newsBurst(5));
		run("open", """
			local seen = {}
			for i, name in ipairs({"few", "full"}) do
			  local fd = assert(sys.open(DEV))
			  mark(name)
			  local a, b = sys.ioctl(fd, "next", "events"), sys.ioctl(fd, "next", "events")
			  seen[#seen + 1] = tostring(b.seq == a.seq + 1) .. " " .. tostring(a.lost) .. " " .. tostring(b.lost) .. " " .. tostring(more(fd))
			  sys.close(fd)
			  mark("closed" .. i)
			  if i == 1 then while not sys.stat("/filled") do sys.sleep(0.1) end end
			end
			out(table.unpack(seen))
			""");
		marked("few");
		at(() -> slow.newsBurst(2));
		marked("closed1");
		at(() -> {
			slow.newsBurst(DEVICE + 40); // (full, and it has lost some: none of that is the next file's)
			file("filled", "");
		});
		marked("full");
		at(() -> slow.newsBurst(2));
		says("true nil nil false true nil nil false");
	}

	/**
	 * A file opened in the tick of a burst its device then trims: what went meanwhile isn't waited for, so what
	 * comes after the open is the file's. (On a loaded host the open can be done before the burst, which is
	 * then the file's too, what it lost counted: so the numbers are checked for holes, not how many came.)
	 */
	@Test
	void aFileOpenedAsABurstIsTrimmedReadsAllThatComesAfter() {
		boot();
		boolean[] burst = {false};
		slow.asPeeked = () -> burst[0] = true;
		ticks.add(() -> { // (just before the turn that opens the file, and more than a turn reads: its trim comes while the file opens)
			if (burst[0]) {
				burst[0] = false;
				slow.newsBurst(DEVICE + 20_000);
			}
		});
		run("trimmed", """
			local w = assert(sys.open(DEV, "w"))
			local seen = {}
			for i = 1, 3 do
			  sys.ioctl(w, "peek")
			  local fd = assert(sys.open(DEV))
			  mark("open" .. i)
			  local a, b = sys.ioctl(fd, "next", "events"), sys.ioctl(fd, "next", "events")
			  seen[#seen + 1] = tostring(b.seq == a.seq + (b.lost or 0) + 1)
			  sys.close(fd)
			end
			out(table.unpack(seen))
			""");
		for (int i = 1; i <= 3; i++) {
			marked("open" + i);
			at(() -> slow.newsBurst(2));
		}
		says("true true true");
	}

	/** The same for a lossless queue another reader holds up: what waits in the device was there before. */
	@Test
	void aFileOpenedWhileAnotherHoldsAQueueUpReadsNoneOfWhatWaited() {
		boot();
		run("held", """
			local holder = assert(sys.open(DEV))
			mark("open")
			while not sys.stat("/filled") do sys.sleep(0.1) end
			local new = assert(sys.open(DEV))
			more(holder) -- (its pipe has what it holds; the rest wait in the device)
			local before = more(new)
			sys.close(holder)
			local action = assert(sys.ioctl(new, "work", 1))
			local done = sys.ioctl(new, "next", "actions")
			out(tostring(before), tostring(done.action == action), tostring(more(new)))
			""");
		marked("open");
		at(() -> {
			slow.resultsUnread(100);
			file("filled", "");
		});
		says("false true false");
	}

	// Reading them.

	@Test
	void aReadNamingNoQueueGivesEveryQueuesItemsInTheOrderTheyCame() {
		boot();
		background("order", """
			local fd = assert(sys.open(DEV))
			mark("open")
			local seen, last, ordered = {}, 0, true
			for i = 1, 6 do
			  local item = sys.ioctl(fd, "next")
			  ordered, last = ordered and item.seq > last, item.seq
			  seen[i] = item.event
			end
			out(tostring(ordered), table.unpack(seen))
			""");
		marked("open");
		at(() -> {
			slow.newsBurst(1);
			slow.resultsUnread(2);
			slow.newsBurst(2);
			slow.resultsUnread(1);
		});
		says("true news work work news news work");
	}

	@Test
	void subscribePicksWhatAFileIsGivenAndPollsFromNowOn() {
		boot();
		run("listen", """
			local fd = assert(sys.open(DEV))
			assert(sys.ioctl(fd, "subscribe", "actions"))
			mark("actions")
			while not sys.stat("/news") do sys.sleep(0.1) end
			local quiet = more(fd) -- (news came, which it doesn't listen to)
			local none, why, errno, failure = sys.ioctl(fd, "next", "events")
			assert(sys.ioctl(fd, "work", 1))
			local done = sys.ioctl(fd, "next") -- (named or not, it's all it listens to)
			assert(sys.ioctl(fd, "subscribe")) -- all of them again, from now on
			mark("all")
			local item = sys.ioctl(fd, "next")
			out(tostring(quiet), tostring(none), why, errno, failure.kind, failure.value, done.event, item.event, tostring(item.lost), tostring(more(fd)))
			""");
		marked("actions");
		at(() -> {
			slow.newsBurst(3);
			file("news", "");
		});
		marked("all");
		at(() -> slow.newsBurst(1));
		says("false nil not_found EINVAL queue events work news nil false");
	}

	@Test
	void whatAFileCantTakeOrSubscribeToSaysWhy() {
		RoboticPiston piston = new RoboticPiston();
		devices.put("id:piston", piston);
		boot();
		run("errors", """
			local function errno(...) local a, _, e = ... return a == nil and tostring(e) or "ok" end
			local w, r = assert(sys.open(DEV, "w")), assert(sys.open(DEV))
			local arm = assert(sys.open("/dev/actuator0", "w")) -- (takes no text, but its actions are ioctls)
			out(errno(sys.ioctl(w, "next")), errno(sys.ioctl(w, "next", "actions")), errno(sys.ioctl(w, "subscribe", "events")),
			  errno(sys.ioctl(r, "next", "nosuch")), errno(sys.ioctl(r, "next", 5)), errno(sys.ioctl(r, "subscribe", "nosuch")),
			  errno(sys.ioctl(r, "subscribe", "events", "nosuch")), errno(sys.ioctl(r, "next", "actions", 0)), errno(sys.write(arm, "push\\n")),
			  errno(sys.open("/dev/fabricator0/x")))
			""");
		settle(() -> Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n") || errors().length() > 0);
		assertThat(errors()).isEmpty();
		assertThat(read(root().resolve("out"))).isEqualTo("EBADF EBADF EBADF EINVAL EINVAL EINVAL EINVAL EINVAL EINVAL ENOENT\n");
	}

	@Test
	void aPollTakesNothingAndCanWaitForAResultWithATimeLimit() {
		boot();
		run("poll", """
			local fd = assert(sys.open(DEV))
			assert(sys.ioctl(fd, "subscribe", "actions"))
			assert(sys.ioctl(fd, "work", 30))
			local early = next(sys.poll({[fd] = {PRI = true}}, 0.1)) ~= nil
			local late = next(sys.poll({[fd] = {PRI = true}}, 60)) ~= nil
			local again = more(fd)
			local done = sys.ioctl(fd, "next")
			out(tostring(early), tostring(late), tostring(again), done.event, tostring(more(fd)))
			""");
		says("false true true work false");
	}

	// What there is to know of them.

	@Test
	void sysShowsADevicesQueues() {
		boot();
		at(() -> slow.newsBurst(3));
		run("sysfs", """
			local fs = require("fs")
			local base = "/sys/class/fabricator/fabricator0/queues"
			local names = {}
			for _, entry in ipairs(fs.list(base)) do names[#names + 1] = entry.name end
			table.sort(names)
			local function value(path) local f = assert(io.open(base .. "/" .. path)) local s = f:read("l") f:close() return s end
			out(table.concat(names, ","), value("actions/lossless"), value("events/lossless"), value("events/capacity"), value("events/used"),
			  value("actions/used"), tostring(#value("events/doc") > 0))
			""");
		says("actions,events true false " + DEVICE + " 3 0 true");
	}

	/** A network card's frames are its sockets': no program can take them by its file, nor does /sys show the queue. */
	@Test
	void aNetworkCardsFramesArentItsFiles() {
		NetworkCard card = new NetworkCard(CardKind.NETWORK);
		devices.put(Motherboard.exp(1), card);
		boot();
		run("net", """
			local fs = require("fs")
			local fd = assert(sys.open("/dev/network0"))
			local a, why, errno, failure = sys.ioctl(fd, "next", "data")
			local names = {}
			for _, entry in ipairs(fs.list("/sys/class/network/network0/queues")) do names[#names + 1] = entry.name end
			out(tostring(a), why, errno, failure.value, table.unpack(names))
			""");
		says("nil not_found EINVAL data events");
	}

	/** The kernel's own reader of a disk's changes (inotify) and a program's: each has them all. */
	@Test
	void inotifyAndAProgramEachSeeADisksChanges() {
		boot();
		run("watch", """
			local disk = assert(sys.open("/dev/storage0"))
			local watch = sys.inotify()
			assert(sys.watch(watch, "/home"))
			mark("home/seen")
			local notice, change = sys.read(watch, 4096), nil
			repeat change = sys.ioctl(disk, "next", "events") until tostring(change.path):find("seen")
			out(tostring(notice:find("seen") ~= nil), change.path)
			""");
		says("true /home/seen");
	}

	/**
	 * An opened device's wait (the user's) gives the result of the action with that number, past those before it, which
	 * are gone, and leaves what the world did to event, which gives everything in order. A failed call's answer is its
	 * answer, and with a time it gives up. A device with no queues has neither.
	 */
	@Test
	void anOpenedDevicesWaitIsHowThatActionWentAndItsEventWhatHappensNext() {
		boot();
		run("library", """
			local devices = require("devices")
			local slow = assert(devices.open("fabricator0"))
			local first, second = assert(slow.work(1)), assert(slow.work(1))
			local done = assert(slow.wait(second))
			local long = assert(slow.work(100000))
			local none, why = slow.wait(long, 0.1)
			mark("open")
			repeat local ready = sys.poll({[devices.info(slow).fd] = {PRI = true, queues = {"events"}}}) until next(ready)
			assert(slow.stop())
			local stopped = slow.wait(long)
			local news = slow.event()
			local nothing, late = slow.event(0.1)
			local refused, because, errno = slow.wait(slow.work(0))
			local _, odd = slow.wait("walk")
			local eeprom = assert(devices.open("eeprom"))
			out(tostring(first < second and done.action == second), tostring(none), why, stopped.why, news.event, tostring(nothing), late,
			  tostring(refused), because, errno, odd, tostring(eeprom.wait or eeprom.event), tostring(slow.wait):match("^wait%b()"), tostring(slow.event):match("^event%b()"))
			""");
		marked("open");
		at(() -> slow.newsBurst(1));
		says("true nil timed out stopped news nil timed out nil bad_argument EINVAL not an action's number nil wait(sid[, seconds]) event([seconds])");
	}

	/** Two threads that each open a device each wait for their own action's result, whichever ends first. */
	@Test
	void threadsThatEachOpenADeviceEachWaitForTheirOwnAction() {
		boot();
		run("each", """
			local devices, thread = require("devices"), require("thread")
			local function worker()
			  local slow = assert(devices.open("fabricator0"))
			  for _ = 1, 5 do
			    local sid = assert(slow.work(1))
			    local ret = assert(slow.wait(sid))
			    assert(ret.action == sid and ret.ok)
			  end
			  return "done"
			end
			local a, b = thread.create(worker), thread.create(worker)
			local _, one = a:join()
			local _, two = b:join()
			out(tostring(one), tostring(two))
			""");
		says("done done");
	}

	// A device that goes, and comes back.

	/** Its files say it's gone (HUP, as evdev's), one open to write too: never a poll that spins, nor one that waits for ever. */
	@Test
	void aPollOfADeviceThatsGoneHangsUp() {
		boot();
		run("gone", """
			local r, w = assert(sys.open(DEV)), assert(sys.open(DEV, "w"))
			local function seen(fd)
			  local state = sys.poll({[fd] = {PRI = true}}, 0)[fd] or {}
			  return tostring(state.HUP) .. " " .. tostring(state.PRI)
			end
			local before = seen(r) .. " " .. seen(w)
			mark("open")
			sys.poll({[w] = {PRI = true}}) -- (till it goes)
			local _, _, errno = sys.ioctl(r, "next", "events")
			out(before, seen(w), sys.poll({[r] = {PRI = true}}, 0)[r].HUP and "HUP", errno, select(3, sys.ioctl(w, "work", 1)))
			""");
		marked("open");
		watchedAndIdle();
		at(() -> bus.unplug(Motherboard.exp(0)));
		says("nil nil nil nil true nil HUP ENODEV ENODEV");
	}

	/** What waits in a device nobody reads is no news to a file that can't read it: a poll of one open to write waits. */
	@Test
	void aPollOfAFileOpenOnlyToWriteWaitsWithoutSpinningWhateverItsDeviceHolds() {
		boot();
		run("write", """
			local w = assert(sys.open(DEV, "w"))
			mark("open")
			local ready = next(sys.poll({[w] = {PRI = true}}, 100))
			out(tostring(ready))
			""");
		marked("open");
		at(() -> slow.newsBurst(5));
		watchedAndIdle();
	}

	/** An action held up by another's full pipe: its device gone, it fails; back (another boot's, its queues empty), it's taken. */
	@Test
	void anActionHeldUpByAFullQueueEndsAsItsDeviceGoesAndRunsIfItsBack() {
		boot();
		background("holder", """
			local fd = assert(sys.open(DEV))
			mark("held")
			sys.sleep(1000)
			""");
		marked("held");
		at(() -> slow.resultsUnread(DEVICE));
		background("giver", GIVE + """
			local giver = give(assert(sys.open(DEV, "w")))
			local was = stuck()
			mark("stuck")
			while given == was do assert(not failed, failed) sys.sleep(1) end -- held up, till its device has been out and in
			stuck()
			assert(not failed, failed)
			mark("again")
			assert(sys.join(giver)) -- held up, till its device goes
			out(failed)
			""");
		marked("stuck");
		watchedAndIdle();
		at(() -> {
			bus.unplug(Motherboard.exp(0));
			bus.plug(Motherboard.exp(0), slow);
		});
		marked("again");
		watchedAndIdle();
		at(() -> bus.unplug(Motherboard.exp(0)));
		says("ENODEV");
	}

	/** One reader's full pipe holds another's read up only while there's a device to read. */
	@Test
	void aReadHeldUpByAnothersFullPipeEndsAsItsDeviceGoes() {
		boot();
		run("two", """
			local slowpoke, reader = assert(sys.open(DEV)), assert(sys.open(DEV))
			assert(sys.ioctl(slowpoke, "subscribe", "actions"))
			assert(sys.ioctl(reader, "subscribe", "actions"))
			mark("open")
			for i = 1, %d do assert(sys.ioctl(reader, "next")) end
			mark("waiting")
			local none, _, errno = sys.ioctl(reader, "next")
			out(tostring(none), errno, tostring(sys.ioctl(slowpoke, "next").event)) -- (what its pipe holds is still its)
			""".formatted(PIPE));
		marked("open");
		at(() -> slow.resultsUnread(PIPE + 5));
		marked("waiting");
		watchedAndIdle();
		at(() -> bus.unplug(Motherboard.exp(0)));
		says("nil ENODEV work");
	}

	/** An open file goes on with its device back in: what it hadn't read comes first, though the device's count began again. */
	@Test
	void aFileReadsOnWhenItsDeviceIsBackWhatItHadFirst() {
		boot();
		run("back", """
			local fd = assert(sys.open(DEV))
			mark("open")
			while not sys.stat("/filled") do sys.sleep(0.1) end
			sys.ioctl(fd, "next") -- (to give the first of all it looked at both: a result is in its pipe)
			mark("taken")
			while not sys.stat("/replugged") do sys.sleep(0.1) end
			sys.sleep(0.2)
			local seen = {}
			repeat
			  local item = sys.ioctl(fd, "next")
			  seen[#seen + 1] = item.event .. item.seq
			until item.event == "work" and item.seq == 3
			out(table.unpack(seen))
			""");
		marked("open");
		at(() -> {
			slow.newsBurst(5);
			slow.resultsUnread(2);
			file("filled", "");
		});
		marked("taken");
		at(() -> {
			bus.unplug(Motherboard.exp(0));
			bus.plug(Motherboard.exp(0), slow);
		});
		int[] count = {0};
		settle(() -> ++count[0] > 20);
		at(() -> {
			slow.newsBurst(1);
			slow.resultsUnread(1);
			file("replugged", "");
		});
		settle(() -> Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n") || errors().length() > 0);
		assertThat(errors()).isEmpty();
		assertThat(read(root().resolve("out"))).as("the old ones, by their count (whatever of them had come out of the device), then the new")
			.matches("(news[2-5] )*(work[79] )+news1 work3\n");
	}

	/** What waited in a device as a file was opened isn't its to skip once the device has been out and in. */
	@Test
	void aFileOpenedWhileOthersHeldAQueueUpMissesNothingOnceItsDeviceIsBack() {
		boot();
		run("skip", """
			local holder = assert(sys.open(DEV))
			mark("open")
			while not sys.stat("/filled") do sys.sleep(0.1) end
			assert(more(holder))
			local fd = assert(sys.open(DEV)) -- (some 100 results are there before it)
			assert(not more(fd))
			sys.close(holder)
			mark("waiting")
			while not sys.stat("/replugged") do sys.sleep(0.1) end
			sys.sleep(0.2)
			local action = assert(sys.ioctl(fd, "work", 1))
			out(tostring(sys.ioctl(fd, "next", "actions").action == action))
			""");
		marked("open");
		at(() -> {
			slow.resultsUnread(100);
			file("filled", "");
		});
		marked("waiting");
		at(() -> {
			bus.unplug(Motherboard.exp(0));
			bus.plug(Motherboard.exp(0), slow);
			file("replugged", "");
		});
		says("true");
	}

	/** Devices come and go though a program never waits. */
	@Test
	void aDevicePutInIsSeenWhileAProgramNeverWaits() {
		boot();
		background("busy", "mark('busy') while true do end");
		marked("busy");
		run("look", """
			mark("looking")
			while not sys.stat("/dev/redstone0") do sys.sleep(0.1) end
			mark("came")
			while sys.stat("/dev/redstone0") do sys.sleep(0.1) end
			out("gone")
			""");
		marked("looking");
		at(() -> bus.plug(Motherboard.exp(1), new RedstoneCard()));
		marked("came");
		at(() -> bus.unplug(Motherboard.exp(1)));
		says("gone");
	}

	// What's said to be lost.

	/**
	 * The firmware takes a few items ahead of a queue its program reads, at any wait's end: the first of
	 * them, as a file is opened, can say what was lost before it. None of that is the file's.
	 */
	@Test
	void whatWasLostBeforeAFileOpenedIsntToldToItThoughTheFirmwareHoldsItsNews() {
		boot();
		run("lost", """
			local first = assert(sys.open(DEV))
			mark("reading")
			sys.ioctl(first, "next", "events") -- (it's a queue the program reads, from now on)
			sys.close(first)
			mark("closed")
			while not sys.stat("/filled") do sys.sleep(0.1) end
			sys.sleep(0.5) -- (a wait: what's taken ahead comes with its end)
			local fd = assert(sys.open(DEV))
			mark("open")
			local item = sys.ioctl(fd, "next", "events")
			out(tostring(item.lost), item.seq)
			""");
		marked("reading");
		at(() -> slow.newsBurst(1));
		marked("closed");
		at(() -> {
			slow.newsBurst(DEVICE + 40);
			file("filled", "");
		});
		marked("open");
		at(() -> slow.newsBurst(1));
		says("nil " + (1 + DEVICE + 40 + 1));
	}

	// The kernel's turns, and what a program gives it.

	/** A syscall the board answers ends its turn whatever it asks (a device's queues, the time, a list), so others have theirs. */
	@Test
	void aLoopThatOnlyAsksTheBoardLeavesTheOthersTheirTurns() {
		boot();
		background("queues", """
			mark("asking")
			while true do local f = io.open("/sys/class/fabricator/fabricator0/queues/events/used") f:read("a") f:close() end
			""");
		background("time", "while true do sys.time() end");
		marked("asking");
		run("other", "local n = 0 for i = 1, 200 do n = n + #tostring(sys.getpid()) end out('done')");
		says("done");
	}

	@Test
	void aTimeThatIsntOneIsRefusedAndOnePastCountingIsForEver() {
		boot();
		run("times", """
			local nan, huge = 0/0, {math.huge, 1e300, math.maxinteger}
			local function errno(...) local a, _, e = ... return a == nil and tostring(e) or "ok" end
			local fd = assert(sys.open(DEV))
			local m = assert(sys.mutex())
			assert(sys.lock(m))
			local ended = 0
			local first
			for _, seconds in ipairs(huge) do
			  first = first or sys.thread(function() sys.sleep(1000) end)
			  sys.thread(function() sys.sleep(seconds) ended = ended + 1 end)
			  sys.thread(function() sys.poll({[fd] = {PRI = true}}, seconds) ended = ended + 1 end)
			  sys.thread(function() sys.join(first, seconds) ended = ended + 1 end)
			  sys.thread(function() sys.lock(m, seconds) ended = ended + 1 end)
			end
			sys.sleep(1)
			out(errno(sys.sleep(nan)), errno(sys.poll({}, nan)), errno(sys.join(first, nan)), errno(sys.lock(m, nan)), errno(sys.sleep(-1)), ended)
			""");
		says("EINVAL EINVAL EINVAL EINVAL EINVAL 0");
	}

	/** What no device takes is refused by the kernel: the board's error for it would be the kernel's own. */
	@Test
	void anIoctlGivenAFunctionIsRefusedAndTheComputerRunsOn() {
		boot();
		run("args", """
			local fd = assert(sys.open(DEV))
			local function errno(...) local a, _, e = ... return a == nil and tostring(e) or "ok" end
			out(errno(sys.ioctl(fd, "work", print)), errno(sys.ioctl(fd, "peek", coroutine.create(print))), errno(sys.ioctl(fd, "setLabel", print)),
			  errno(sys.ioctl(fd, "next", print)), errno(sys.ioctl(fd, "peek", {print, {print}})), sys.ioctl(fd, "peek"))
			""");
		says("EINVAL EINVAL EINVAL EINVAL ok 0");
	}

	/** So is more than the board takes: a refusal with its why, never an error. */
	@Test
	void anIoctlGivenTooMuchIsRefusedAndTheComputerRunsOn() {
		boot();
		run("much", """
			local fd = assert(sys.open(DEV))
			local many = {}
			local text = ("x"):rep(1 << 16)
			for i = 1, 2000 do many[i] = text end -- (one string to Lua; 2000 to the board)
			local none, why, errno, failure = sys.ioctl(fd, "peek", many)
			out(tostring(none), why, errno, failure.of, sys.ioctl(fd, "peek"))
			""");
		says("nil limit EINVAL arguments 0");
	}

	// Threads and shared descriptors.

	@Test
	void twoThreadsReadingOneFileEachTakeWhatTheOtherDoesnt() {
		boot();
		run("threads", """
			local fd = assert(sys.open(DEV))
			local seen, count, twice = {}, 0, 0
			local function reader()
			  while count < 200 do
			    local item = sys.ioctl(fd, "next", "actions")
			    twice, seen[item.seq], count = twice + (seen[item.seq] and 1 or 0), true, count + 1
			  end
			end
			local a, b = sys.thread(reader), sys.thread(reader)
			local function waiting(thread)
			  for _, each in ipairs(sys.threads()) do if each.tid == thread then return each.state == "suspended" end end
			end
			while not (waiting(a) and waiting(b)) do sys.sleep(0.05) end
			mark("reading")
			while count < 200 do sys.sleep(0.1) end
			out(count, twice)
			""");
		marked("reading");
		at(() -> slow.resultsUnread(200));
		says("200 0");
	}

	/** listen while another thread waits in a read of the same file: the read goes on with what the file listens to now. */
	@Test
	void aReadUnderWayFollowsWhatItsFileListensTo() {
		boot();
		run("follow", """
			local fd = assert(sys.open(DEV))
			local got = {}
			local any = sys.thread(function() got.any = sys.ioctl(fd, "next").event end)
			local named = sys.thread(function() got.named = select(3, sys.ioctl(fd, "next", "events")) end)
			local function waiting(thread)
			  for _, each in ipairs(sys.threads()) do if each.tid == thread then return each.state == "suspended" end end
			end
			while not (waiting(any) and waiting(named)) do sys.sleep(0.05) end
			assert(sys.ioctl(fd, "subscribe", "actions"))
			assert(sys.join(named, 10))
			assert(sys.ioctl(fd, "work", 1))
			assert(sys.join(any, 10))
			out(got.any, got.named)
			""");
		says("work EINVAL");
	}

	// What a call's failure is to a program: its errno.

	/** The device's own fault is EIO, as Linux's drivers say, by an ioctl and by a line written in /sys; a wrong argument stays EINVAL (the user's, 2026-12-31). */
	@Test
	void aDevicesOwnFaultIsEioAndAWrongArgumentEinval() {
		devices.put(Motherboard.exp(1), new com.payonel.modularcomputers.device.CraftingCard()); // (in no robot: its methods are faults, robotics missing)
		devices.put(Motherboard.exp(2), new com.payonel.modularcomputers.device.SoundCard());
		boot();
		run("errnos", """
			local card = assert(sys.open("/dev/crafting0", "r+"))
			local none, why, errno, failure = sys.ioctl(card, "craft")
			local function write(method, line)
			  return (select(3, sys.write(assert(sys.open("/sys/class/crafting/crafting0/methods/" .. method, "w")), line .. "\\n")))
			end
			local line = write("drop", "")
			local notaline = write("drop", "\\"up")
			local dsp = assert(sys.open("/dev/dsp", "w"))
			local _, wrong, wrongerrno = sys.ioctl(dsp, "setFormat", {rate = 9})
			out(tostring(none), why, errno, failure.condition, failure.part, line, notaline, wrong, wrongerrno)
			""");
		says("nil fault EIO missing robotics EIO EINVAL bad_argument EINVAL");
	}

	// A sound card's events: how full its buffer is, only the last kept.

	/** A sound card that plays while {@code plays[0]}. */
	private com.payonel.modularcomputers.device.SoundCard sound(boolean[] plays) {
		var card = new com.payonel.modularcomputers.device.SoundCard();
		devices.put(Motherboard.exp(1), card);
		long[] time = {0};
		ticks.add(() -> {
			if (plays[0]) {
				card.play(time[0]++);
			}
		});
		return card;
	}

	@Test
	void aThreadWaitingForASoundCardToPlayOutIsToldThoughAnotherWrites() {
		boolean[] plays = {false};
		sound(plays);
		boot();
		run("two", """
			local thread = require("thread")
			local dsp = assert(sys.open("/dev/dsp", "w"))
			assert(sys.write(dsp, ("\\128"):rep(2000)))
			local devices = require("devices")
			local card = assert(devices.open("dsp"))
			local answer
			local syncer = thread.create(function() answer = devices.sync(card) end)
			while syncer:status() ~= "suspended" do sys.sleep(0.05) end
			assert(sys.write(dsp, ("\\128"):rep(400)))
			mark("written")
			syncer:join()
			out(tostring(answer), sys.ioctl(dsp, "getDelay"))
			""");
		marked("written");
		plays[0] = true;
		says("true 0");
	}

	/**
	 * A sync waits without spinning, though a write was refused before it: the card's event
	 * comes as its buffer falls to half, and isn't raised again from there on.
	 */
	@Test
	void aWriteAndASyncWaitAtRest() {
		boolean[] plays = {false};
		var card = sound(plays);
		boot();
		run("rest", """
			local dsp = assert(sys.open("/dev/dsp", "w"))
			local taken = sys.ioctl(dsp, "write", ("\\128"):rep(9000))
			mark("full")
			local devices = require("devices")
			local card = assert(devices.open("dsp"))
			assert(devices.sync(card))
			mark("synced")
			assert(sys.write(dsp, ("\\128"):rep(20000)))
			assert(devices.sync(card))
			assert(sys.ioctl(dsp, "SNDCTL_DSP_SYNC"))
			out(taken, sys.ioctl(dsp, "getDelay"))
			""");
		marked("full");
		watchedAndIdle();
		plays[0] = true;
		int part = 3000; // (under half: its event has come, and been taken)
		settle(() -> (Long) card.getDelay(new Arguments(java.util.List.of())).first() <= part);
		plays[0] = false;
		watchedAndIdle();
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		long before = runner.resumes();
		watchedAndIdle();
		assertThat(runner.resumes() - before).as("how often it ran while it waited").isLessThan(WATCHED_TICKS / 2);
		plays[0] = true;
		says("8000 0");
	}

	/** A write waiting for room asks the card again only on its news, so what computes beside it isn't held up by calls. */
	@Test
	void aWriteWaitingForRoomCostsAProgramBesideItNoCalls() {
		sound(new boolean[] {false});
		file("compute.lua", "local x = 0\nfor i = 1, 20000000 do x = x + i end\nlocal f = io.open('/computed', 'w')\nf:write('x\\n')\nf:close()\n");
		file("fill.lua", "local sys = require('sys')\nlocal dsp = assert(sys.open('/dev/dsp', 'w'))\nio.open('/filling', 'w'):close()\nassert(sys.write(dsp, ('x'):rep(50000)))\n");
		boot();
		type("lua /fill.lua &\r");
		settle(() -> Files.isRegularFile(root().resolve("filling")));
		watchedAndIdle();
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		long before = runner.answered();
		type("lua /compute.lua\r");
		untilFile(root().resolve("computed"), "x\n");
		assertThat(runner.answered() - before).as("calls while it computed for hundreds of slices (starting it takes some 30)").isLessThan(100);
	}

	/** Open only to read, a sound card's file gives its events and leaves what it plays alone: its format, and what's queued in it. */
	@Test
	void aSoundCardsFileOpenOnlyToReadGivesItsEventsAndLeavesItsSoundAlone() {
		boolean[] plays = {false};
		var card = sound(plays);
		boot();
		run("look", """
			local dsp = assert(sys.open("/dev/dsp", "w"))
			assert(sys.ioctl(dsp, "setFormat", {rate = 11025}))
			assert(sys.ioctl(dsp, "write", ("\\128"):rep(11025)) == 11025)
			local fd = assert(sys.open("/dev/dsp", "r"))
			local rate, queued = sys.ioctl(fd, "getFormat").rate, sys.ioctl(fd, "getDelay")
			local wrote, read = select(3, sys.write(fd, "x")), select(3, sys.read(fd, 1))
			mark("full")
			out(rate, queued, wrote, read, sys.ioctl(fd, "next", "events").event)
			""");
		marked("full");
		plays[0] = true;
		says("11025 11025 EBADF EINVAL buffer");
	}

	/** Open to write and to read, a sound card's file gives its events, with a time limit too; the devices library opens it so. */
	@Test
	void aSoundCardsFileOpenBothWaysGivesItsEvents() {
		boolean[] plays = {false};
		sound(plays);
		boot();
		run("both", """
			local devices = require("devices")
			local fd = assert(sys.open("/dev/dsp", "r+"))
			local dsp = assert(devices.open("dsp"))
			assert(dsp.write(("\\128"):rep(8000)) == 8000)
			local before = more(fd)
			mark("full")
			local half = sys.ioctl(fd, "next", "events")
			local same = dsp.event()
			local last = dsp.event(60)
			out(tostring(before), half.event, half.used, half.capacity, same.seq - half.seq, last.used)
			""");
		marked("full");
		plays[0] = true;
		says("false buffer 4000 8000 0 0");
	}

	/** /dev/dsp can be written to (OUT) till a write fills it, then once its event says it has played down to half; its sync, not waiting, says whether it has all played. */
	@Test
	void aFullSoundCardCantBeWrittenToTillItHasPlayedDown() {
		boolean[] plays = {false};
		sound(plays);
		boot();
		run("fill", """
			local dsp = assert(sys.open("/dev/dsp", "w", {O_NONBLOCK = true}))
			local function can(seconds) return next(sys.poll({[dsp] = {OUT = true}}, seconds)) ~= nil end
			local empty, idle = can(0), sys.ioctl(dsp, "SNDCTL_DSP_SYNC")
			local taken = sys.ioctl(dsp, "write", ("\\128"):rep(9000))
			local full, playing, same = can(0.2), select(3, sys.ioctl(dsp, "sync")), select(3, sys.ioctl(dsp, "SNDCTL_DSP_SYNC"))
			mark("full")
			assert(can())
			local more = sys.ioctl(dsp, "write", ("\\128"):rep(100))
			out(tostring(empty), tostring(idle), taken, tostring(full), playing, same, more)
			""");
		marked("full");
		plays[0] = true;
		says("true true 8000 false EAGAIN EAGAIN 100");
	}
}
