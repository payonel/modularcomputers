package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import org.junit.jupiter.api.Test;

/**
 * mcos's signal handlers (user design, 2026-12-29), as Linux's: a handler begins as its signal comes,
 * whatever its thread is doing, on a stack of its own, and the thread goes on once it returns. Checked
 * by what the programs write, never the screen.
 */
class SignalTest extends McosHarness {
	/** What every program here starts with: {@code put(name, ...)} writes a file, {@code me} its pid. */
	private static final String START = """
		local sys = require("sys")
		local thread = require("thread")
		local me = sys.getpid()
		local function put(name, ...)
		  local out = io.open(name, "w")
		  out:write(table.concat({...}, " "))
		  out:close()
		end
		""";

	/** Runs a program to its end: its status. */
	private String run(String program) {
		file("t.lua", START + program);
		boot();
		type("lua /t.lua 2> /err; echo $? > /status\r");
		settle(() -> Files.exists(root().resolve("status")) && read(root().resolve("status")).endsWith("\n"));
		return read(root().resolve("status")).strip();
	}

	private void ranTo(String expected, String program) {
		assertThat(run(program)).as(() -> "its errors: " + read(root().resolve("err"))).isEqualTo("0");
		assertThat(read(root().resolve("out"))).isEqualTo(expected);
	}

	@Test
	void aHandlerRunsWhileItsProgramComputes() {
		file("t.lua", START + """
			local got
			sys.signal("SIGTERM", function(name) got = name end)
			put("/ready")
			while not got do end -- (not one syscall)
			put("/out", got)
			""");
		boot();
		type("lua /t.lua &\r");
		settle(() -> Files.exists(root().resolve("ready")));
		type("kill $!\r");
		untilFile(root().resolve("out"), "SIGTERM");
	}

	@Test
	void aBlockedCallReturnsEintrOnceTheHandlerHasRun() {
		ranTo("SIGTERM handled EINTR after", """
			local order = {}
			sys.signal("SIGTERM", function(name)
			  sys.sleep(0.2) -- (a handler's own calls block it, not end)
			  order[#order + 1] = name .. " handled"
			end)
			thread.create(function()
			  while sys.threads()[1].state ~= "suspended" do sys.sleep(0.05) end -- (the main thread, in its sleep)
			  sys.kill(me)
			end)
			local _, _, errno = sys.sleep(1000)
			order[#order + 1] = tostring(errno) .. " after"
			put("/out", table.unpack(order))
			""");
	}

	@Test
	void onlyTheInterruptedThreadWaitsForTheHandler() {
		ranTo("main stopped true, thread went on true", """
			local count, spins, before, after, went = 0, 0
			thread.create(function() while true do spins = spins + 1 end end)
			sys.signal("SIGTERM", function()
			  before = count
			  local s = spins
			  sys.sleep(0.3)
			  after, went = count, spins > s
			end)
			thread.create(function() sys.sleep(0.1) sys.kill(me) end)
			while after == nil do count = count + 1 end
			put("/out", "main stopped " .. tostring(before == after) .. ",", "thread went on " .. tostring(went))
			""");
	}

	@Test
	void aSignalInItsOwnHandlerWaitsAndComesOnceAndAnotherComesAtOnce() {
		ranTo("term{ hup term} term{ term}", """
			local order, terms = {}, 0
			local function say(word) order[#order + 1] = word end
			sys.signal("SIGHUP", function() say("hup") end)
			sys.signal("SIGTERM", function()
			  terms = terms + 1
			  say("term{")
			  if terms == 1 then
			    sys.kill(me, "SIGTERM") sys.kill(me, "SIGTERM") sys.kill(me, "SIGTERM")
			    sys.kill(me, "SIGHUP")
			  end
			  say("term}")
			end)
			sys.kill(me, "SIGTERM")
			put("/out", table.unpack(order))
			""");
	}

	@Test
	void aHandlersErrorEndsItsProcess() {
		assertThat(run("""
			sys.signal("SIGTERM", function() error("no good") end)
			pcall(function() sys.kill(me) while true do end end) -- (its own stack: no pcall of the program's catches it)
			put("/on")
			""")).isEqualTo("1");
		assertThat(read(root().resolve("err"))).contains("SIGTERM handler").contains("no good");
		assertThat(root().resolve("on")).doesNotExist();
	}

	@Test
	void aHandlerIsItsThread() {
		ranTo("tid true relock EDEADLK join EDEADLK unlocked true", """
			local lock, done = sys.mutex()
			sys.lock(lock)
			sys.signal("SIGTERM", function()
			  local _, _, relock = sys.lock(lock)
			  local _, _, join = sys.join(me)
			  done = {"tid", tostring(sys.gettid() == me), "relock", tostring(relock), "join", tostring(join),
			    "unlocked", tostring(sys.unlock(lock))}
			end)
			sys.kill(me)
			put("/out", table.unpack(done))
			""");
	}

	@Test
	void aBrokenPipesSignalIsTheWritingThreads() {
		ranTo("handler on the writer true, EPIPE", """
			local r, w = sys.pipe()
			sys.close(r)
			local on, errno
			sys.signal("SIGPIPE", function() on = sys.gettid() end)
			local t = thread.create(function() errno = select(3, sys.write(w, "x")) return sys.gettid() end)
			local _, tid = t:join()
			put("/out", "handler on the writer", tostring(on == tid) .. ",", tostring(errno))
			""");
	}

	@Test
	void aProcessKilledInItsHandlerEnds() {
		file("t.lua", START + """
			sys.signal("SIGTERM", function() put("/in") while true do end end)
			sys.kill(me)
			""");
		boot();
		type("lua /t.lua; echo $? > /status\r");
		settle(() -> Files.exists(root().resolve("in")));
		type("\u0003"); // (SIGINT, not handled: it ends it, its SIGTERM handler under way)
		untilFile(root().resolve("status"), "130\n");
	}

	/** A debug hook can stop a syscall partway: it's made whole or not at all, never later, and one in the hook takes no other's place. */
	@Test
	void aHooksErrorLeavesNoCallToBeMadeLaterAndItsOwnCallsAreItsOwn() {
		ranTo("late 0 wrong 0 made some", """
			local late, wrong, made = 0, 0, 0
			local fd = sys.open("/tmp/log", "w+")
			for k = 1, 60 do
			  local event, on = 0, false
			  debug.sethook(function()
			    if not on then return end
			    event = event + 1
			    if event == k then on = false error("stop", 0) end
			  end, "", 1)
			  pcall(function() on = true sys.write(fd, "x") on = false end)
			  on = false
			  debug.sethook()
			  local size = sys.stat("/tmp/log").size
			  for i = 1, 200000 do end -- (slices enough for the kernel to serve what was left asked for)
			  if sys.stat("/tmp/log").size ~= size then late = late + 1 end
			  made = math.max(made, size)
			end
			for k = 1, 60 do -- (a call in the hook, at each instruction of another)
			  local event, on = 0, false
			  debug.sethook(function()
			    if not on then return end
			    event = event + 1
			    if event == k then on = false if sys.getpid() ~= me then wrong = wrong + 1 end end
			  end, "", 1)
			  on = true
			  local cwd = sys.getcwd()
			  on = false
			  debug.sethook()
			  if type(cwd) ~= "string" then wrong = wrong + 1 end
			end
			put("/out", "late", late, "wrong", wrong, "made", made > 0 and "some" or "none")
			""");
	}

	@Test
	void controlCStopsWhatTheReplIsRunning() {
		boot();
		type("lua\r");
		untilIdle();
		type("io.open('/spinning', 'w'):close() while true do end\r");
		settle(() -> Files.exists(root().resolve("spinning")));
		long spinning = System.nanoTime() + 300_000_000L; // (past its close: in the loop, not one syscall more)
		settle(() -> System.nanoTime() > spinning);
		type("\u0003");
		type("x = 'alive' require('sys').sleep(1000)\r"); // (a call it waits in, then)
		untilIdle();
		type("\u0003");
		type("f = io.open('/after', 'w') f:write(x) f:close()\r"); // (the same interpreter: its globals)
		untilFile(root().resolve("after"), "alive");
	}
}
