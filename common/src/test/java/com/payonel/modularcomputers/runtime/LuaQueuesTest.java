package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.device.CardKind;
import com.payonel.modularcomputers.device.InternetCard;
import com.payonel.modularcomputers.device.NetworkCard;
import com.payonel.modularcomputers.device.RingDepths;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.display.Resolution;
import com.payonel.modularcomputers.internet.TestInternet;
import com.payonel.modularcomputers.machine.Cpu;
import com.payonel.modularcomputers.machine.CpuTier;
import com.payonel.modularcomputers.machine.Eeprom;
import com.payonel.modularcomputers.machine.Hardware;
import com.payonel.modularcomputers.machine.Machine;
import com.payonel.modularcomputers.machine.MemoryTier;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.machine.Parked;
import com.payonel.modularcomputers.machine.Reads;
import com.payonel.modularcomputers.machine.SlowDevice;
import com.payonel.modularcomputers.machine.TestBus;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Devices' queues as an EEPROM's Lua sees them (the user's design, 2026-12-30: .agents/QUEUES.md):
 * {@code board.queues}, {@code board.read} and {@code board.waitForInterrupt}, through the firmware
 * and its inbox. The program says what it found a line each; {@code dev} is a {@link SlowDevice}
 * with a lossless queue ({@code actions}) and a lossy one ({@code events}).
 */
class LuaQueuesTest {
	/** What every program here starts with. */
	private static final String PRELUDE = """
		local dev = "id:dev"
		local function say(...)
		  local words = table.pack(...)
		  for i = 1, words.n do words[i] = tostring(words[i]) end
		  board.invoke("console", "write", table.concat(words, " ") .. "\\r\\n")
		end
		local function names(queues) -- a wait's answer about one id
		  if not queues then return "-" end
		  local all = table.move(queues, 1, #queues, 1, {})
		  table.sort(all)
		  return "[" .. table.concat(all, ",") .. "]" .. (queues.missing and "missing" or "")
		end
		local function park() while true do board.waitForInterrupt() end end
		""";

	private final Terminal screen = new Terminal(Resolution.DEFAULT);
	private final Machine machine = new Machine(new Motherboard(Hardware.computer(), new Bus()));
	private final ConcurrentLinkedQueue<Runnable> server = new ConcurrentLinkedQueue<>();
	private final SlowDevice dev = new SlowDevice();
	private final TestBus bus;

	LuaQueuesTest() {
		machine.board().setCpu(new Cpu(CpuTier.TIER_3));
		bus = new TestBus(machine);
		bus.cable("id:screen", screen);
		bus.cable("id:dev", dev);
		machine.setServer(server::add);
		ram(3);
	}

	@AfterEach
	void powerOff() {
		if (machine.isPowered()) {
			machine.pressPower();
		}
	}

	private void ram(int tier) {
		ram(machine, tier);
	}

	/** One RAM stick of {@code tier}: the inbox's room (none with tier 1). */
	private static void ram(Machine machine, int tier) {
		ram(machine, tier, 1);
	}

	private static void ram(Machine machine, int tier, int sticks) {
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
			public List<Board.MemoryInfo> memory() {
				return java.util.Collections.nCopies(sticks, new Board.MemoryInfo(0, tier, MemoryTier.values()[tier - 1].bytes()));
			}
		});
	}

	private void boot(String lua) {
		bus.eeprom(new Eeprom(PRELUDE + lua)); // (laid out on the bus, as a case's is)
		assertThat(machine.pressPower()).isEqualTo(Machine.PowerPress.ON);
	}

	private void settle(BooleanSupplier done) {
		settle(machine, done);
	}

	/** Plays the server thread until {@code done}: its asked-for tasks, and a tick a millisecond. */
	private void settle(Machine machine, BooleanSupplier done) {
		long end = System.nanoTime() + 10_000_000_000L;
		while (!done.getAsBoolean()) {
			assertThat(System.nanoTime()).as("settled in time; it said %s", said(machine)).isLessThan(end);
			assertThat(machine.isPowered()).as(() -> "still on: " + machine.lastShutdown().message()).isTrue();
			serve();
			TestServer.awaitHost(machine);
			machine.tick();
			try {
				Thread.sleep(1);
			} catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	private void serve() {
		Runnable task;
		while ((task = server.poll()) != null) {
			task.run();
		}
	}

	/** What the program said once it's parked, a line each. */
	private List<String> said() {
		settle(() -> Parked.parked(machine));
		assertThat(machine.isPowered()).as(() -> "still on: " + machine.lastShutdown().message()).isTrue();
		return said(machine);
	}

	private static List<String> said(Machine machine) {
		List<String> lines = new ArrayList<>();
		for (int row = 0; row < 16; row++) {
			String line = machine.board().virtualBus().console().screen().row(row).strip();
			if (!line.isEmpty()) {
				lines.add(line);
			}
		}
		return lines;
	}

	/** Until its program waits on {@code id} at the server thread. */
	private void untilWaitingOn(String id) {
		settle(() -> machine.runner().map(r -> r.waitingFor().contains(id)).orElse(false));
	}

	@Test
	void queuesSaysWhichAreLosslessHowFullAndWhatTheFirmwareHoldsAlready() {
		boot("""
			board.waitForInterrupt(nil, {dev, "events"}) -- its answer tops the inbox up
			local all = board.queues(dev)
			for _, name in ipairs({"actions", "events"}) do
			  local q = all[name]
			  say(name, q.lossless, q.capacity, q.used + q.prefetched, q.prefetched > 0, #q.doc > 0)
			end
			local count = 0
			while select(2, board.read(dev, "events")) do count = count + 1 end
			say("read", count, board.queues(dev).events.prefetched)
			say(board.queues("id:nothing"), next(board.queues("eeprom")))
			park()
			""");
		untilWaitingOn("id:dev");
		dev.newsBurst(6); // (more than the inbox has room for)
		assertThat(said()).containsExactly("actions true 512 0 false true", "events false 512 6 true true", "read 6 0", "nil nil");
	}

	@Test
	void aWaitForOneQueueSleepsThroughAnothersItems() {
		boot("""
			say(names(board.waitForInterrupt(nil, dev)[dev])) -- (the inbox takes some of the events)
			say(names(board.waitForInterrupt(0.1, {dev, "actions"})[dev])) -- its events wait on: not what this waits for
			say(names(board.waitForInterrupt(nil, {dev, "actions"})[dev]))
			say(names(board.waitForInterrupt(nil, {dev, "events", "actions"})[dev]))
			park()
			""");
		untilWaitingOn("id:dev");
		dev.newsBurst(6);
		settle(() -> said(machine).size() == 2);
		untilWaitingOn("id:dev");
		dev.resultsUnread(1);
		assertThat(said()).containsExactly("[events]", "-", "[actions]", "[actions,events]");
	}

	/** Bytes from the inbox and from the device alike: at most {@code n}, and none lost between reads. */
	@ParameterizedTest
	@ValueSource(ints = {1, 3})
	void aReadOfBytesTakesAtMostWhatItAsksAndLeavesTheRest(int ram) {
		ram(ram);
		boot("""
			board.waitForInterrupt(nil, "console")
			local function read(n) return select(2, board.read("console", "data", n)) end
			local one, two = read(1), read(2)
			local q = board.queues("console").data
			local rest = read()
			say(one, two, q.used + q.prefetched, rest, read(4))
			park()
			""");
		untilWaitingOn("console");
		screen.press("abcdef");
		assertThat(said()).containsExactly("a bc 3 def nil");
	}

	@Test
	void anIdThatIsntThereEndsAWaitAtOnceAndSoDoesOneThatLeavesDuringIt() {
		boot("""
			local woke = board.waitForInterrupt(nil, dev, "id:nothing")
			say(names(woke[dev]), names(woke["id:nothing"]))
			say(names(board.waitForInterrupt(nil, {dev, "actions"})[dev]))
			local ok, why = board.read(dev, "actions")
			say(ok, why.why, why.kind, why.value == dev)
			park()
			""");
		settle(() -> said(machine).size() == 1);
		untilWaitingOn("id:dev");
		bus.uncable("id:dev");
		assertThat(said()).containsExactly("- []missing", "[]missing", "false not_found device true");
	}

	/** Whatever a device had that the program hadn't read goes with it, but what's already in the computer's memory. */
	@Test
	void whatTheFirmwareHeldOfADeviceThatLeftIsStillRead() {
		boot("""
			board.waitForInterrupt(nil, dev)
			say("up")
			board.waitForInterrupt(nil, "bus")
			while not board.waitForInterrupt(0, dev)[dev].missing do end
			local count = 0
			while select(2, board.read(dev, "events")) == nil and count < 1 do count = count + 1 end
			say(count)
			park()
			""");
		settle(() -> machine.runner().map(r -> r.waitingFor().contains("id:dev")).orElse(false));
		dev.newsBurst(6);
		settle(() -> said(machine).size() == 1);
		bus.uncable("id:dev");
		assertThat(said()).containsExactly("up", "0");
	}

	@Test
	void anIdGivenTwiceIsOneEntryWithBothItsQueues() {
		boot("""
			board.waitForInterrupt(nil, "console") -- (till both are in: a wait ends with the first that comes)
			local woke = board.waitForInterrupt(nil, {dev, "events"}, {dev, "actions"}, {dev, "events"})
			local ids = 0
			for _ in pairs(woke) do ids = ids + 1 end
			say(ids, names(woke[dev]))
			park()
			""");
		untilWaitingOn("console");
		dev.newsBurst(1);
		dev.resultsUnread(1);
		screen.press("k");
		assertThat(said()).containsExactly("1 [actions,events]");
	}

	@Test
	void whatIsWrongWithAWaitOrAReadIsTheProgramsErrorAtItsLine() {
		boot("""
			local function why(f, ...) local ok, e = pcall(f, ...) return tostring(e):gsub("^.-bad argument ", ""):sub(1, 40) end
			say(why(board.waitForInterrupt, nil, {dev}))
			say(why(board.waitForInterrupt, nil, {}))
			say(why(board.waitForInterrupt, nil, {dev, 5}))
			say(why(board.waitForInterrupt, nil, 5))
			say(why(board.waitForInterrupt, nil, dev, {dev, "nope"}))
			say(why(board.waitForInterrupt, nil, {dev, table.unpack({}, 1, 0)}))
			say(why(board.read, dev))
			say(why(board.read, nil, "events"))
			say(why(board.read, dev, "events", 0))
			say(why(board.ring, dev, "nope", 4))
			say(why(board.queues))
			local ok, failure = board.read(dev, "nope")
			say(ok, failure.why, failure.kind, failure.value)
			park()
			""");
		assertThat(said()).containsExactly("#2 to 'waitForInterrupt' (a queue's name", "#2 to 'waitForInterrupt' (a device's id",
			"#2 to 'waitForInterrupt' (a queue's name", "#2 to 'waitForInterrupt' (a device's id", "#3 to 'waitForInterrupt' (no queue 'nope",
			"#2 to 'waitForInterrupt' (a queue's name", "#2 to 'read' (a queue's name expected, g", "#1 to 'read' (a device's id or a handle",
			"#3 to 'read' (a positive integer expecte", "#2 to 'ring' (no queue 'nope' on it)", "#1 to 'queues' (a device's id or a handl",
			"false not_found queue nope");
	}

	@Test
	void aWaitOnNothingIsASleepWhateverComes() {
		boot("""
			local from = board.uptime()
			say(next(board.waitForInterrupt(0.5)), board.uptime() - from >= 10)
			say(next(board.waitForInterrupt(0)))
			board.waitForInterrupt() -- for ever
			say("woken")
			""");
		dev.newsBurst(1);
		assertThat(said()).containsExactly("nil true", "nil");
		for (int tick = 0; tick < 50; tick++) {
			dev.newsBurst(1);
			machine.tick();
		}
		assertThat(said()).as("nothing wakes a sleep").hasSize(2);
	}

	/** An action's call answers its number, its result says it, and every item of the device's is in order by seq. */
	@Test
	void aResultSaysTheNumberItsCallAnsweredAndEveryItemIsInOrder() {
		boot("""
			local _, first = board.invoke(dev, "work", 1)
			say(math.type(first))
			board.waitForInterrupt(nil, {dev, "actions"})
			local _, a = board.read(dev, "actions")
			local _, second = board.invoke(dev, "work", 1)
			board.waitForInterrupt(nil, {dev, "actions"})
			local _, b = board.read(dev, "actions")
			local _, news = board.read(dev, "events")
			say(a.action == first, a.seq > first, second > a.seq, b.action == second, b.event, b.ok)
			say(news.seq > first, news.seq ~= a.seq and news.seq ~= second and news.seq ~= b.seq, news.action)
			park()
			""");
		settle(() -> said(machine).size() == 1 && dev.working());
		dev.newsBurst(1);
		dev.tick();
		settle(dev::working);
		dev.tick();
		assertThat(said()).containsExactly("integer", "true true true true work true", "true true nil");
	}

	/** A full lossless queue refuses the next action, naming itself and its capacity; a read makes room; what adds nothing always goes. */
	@Test
	void aFullLosslessQueueRefusesTheNextActionTillItsRead() {
		boot("""
			board.waitForInterrupt(nil, {dev, "events"})
			local function try() local ok, why = board.invoke(dev, "work", 1) return ok, ok or why.why .. " " .. why.of .. " " .. why.max end
			say(try())
			say(board.invoke(dev, "peek"))
			say(board.queues(dev).actions.used)
			board.read(dev, "actions")
			say(try())
			park()
			""");
		untilWaitingOn("id:dev");
		dev.resultsUnread(RingDepths.of(dev.type()));
		dev.newsBurst(1);
		assertThat(said()).containsExactly("false limit actions 512", "true 0", "512", "true true");
	}

	@Test
	void aLossyQueueGoesOnAndItsNextItemSaysHowManyWent() {
		boot("""
			board.waitForInterrupt(nil, "console")
			local count, lost, last = 0, 0
			while true do
			  local _, item = board.read(dev, "events")
			  if not item then break end
			  count, lost, last = count + 1, lost + (item.lost or 0), item.seq
			end
			say(count, lost, last)
			park()
			""");
		untilWaitingOn("console");
		int depth = RingDepths.of(dev.type());
		dev.newsBurst(depth + 3);
		assertThat(news()).as("a tick's are all kept").isEqualTo(depth + 3);
		machine.tick();
		assertThat(news()).as("its program had its turn").isEqualTo(depth);
		screen.press("k");
		assertThat(said()).containsExactly("512 3 515");
	}

	private long news() {
		return dev.queues().stream().filter(queue -> queue.name().equals("events")).findFirst().orElseThrow().used();
	}

	@Test
	void aBusyRefusalNamesTheIdAndTheQueueToWaitOn() {
		boot("""
			board.invoke(dev, "work", 2)
			local ok, why = board.invoke(dev, "work", 2)
			say(ok, why.why, why.id == dev, why.queue)
			board.waitForInterrupt(nil, {why.id, why.queue})
			say((board.invoke(dev, "work", 2)))
			park()
			""");
		settle(() -> said(machine).size() == 1);
		dev.tick();
		dev.tick();
		assertThat(said()).containsExactly("false busy true actions", "true");
	}

	/** A ring is one queue's: the device's others are read as ever. */
	@Test
	void aRingIsOneQueuesAndTheOthersAreReadAsEver() {
		boot("""
			local ring = board.ring(dev, "events", 8)
			say(names(board.waitForInterrupt(nil, {dev, "actions"})[dev]))
			while ring.tail < 3 do for i = 1, 10000 do end end
			say(ring.tail, ring[1].event, board.queues(dev).events.prefetched)
			say(select(2, board.read(dev, "actions")).event, select(2, board.read(dev, "actions")))
			park()
			""");
		untilWaitingOn("id:dev");
		dev.newsBurst(3);
		dev.resultsUnread(1);
		assertThat(said()).containsExactly("[actions]", "3 news 3", "work nil");
	}

	/** Names nobody has, more than the host remembers: a program's names fill nothing, and its reads and waits go on as ever. */
	@Test
	void aFloodOfNamesNobodyHasLeavesTheOthersWorking() {
		boot("""
			for i = 1, 600 do
			  board.waitForInterrupt(0, "x" .. i)
			  board.read("y" .. i, "z" .. i)
			end
			say("asked")
			board.waitForInterrupt(nil, "console") -- (till all are in)
			say(names(board.waitForInterrupt(nil, dev)[dev]))
			local count = 0
			while select(2, board.read(dev, "events")) do count = count + 1 end
			say(count)
			park()
			""");
		settle(() -> said(machine).size() == 1);
		untilWaitingOn("console");
		dev.newsBurst(6);
		screen.press("k");
		assertThat(said()).containsExactly("asked", "[events]", "6");
	}

	/** A computer saved in a wait for one queue is loaded in it: another's items don't end it, its own does. */
	@Test
	void aWaitForOneQueueSavedPartwayIsStillForThatQueue() {
		boot("""
			say(names(board.waitForInterrupt(nil, {dev, "actions"})[dev]))
			say(select(2, board.read(dev, "actions")).event)
			park()
			""");
		untilWaitingOn("id:dev");
		byte[] saved = machine.persistProgram().orElseThrow();
		machine.unload();
		SlowDevice loaded = new SlowDevice();
		Machine again = reloaded(loaded);
		again.resumeProgram(saved);
		settle(again, () -> again.runner().map(r -> r.waitingFor().contains("id:dev")).orElse(false));
		loaded.newsBurst(2);
		for (int tick = 0; tick < 20; tick++) {
			serve();
			again.tick();
		}
		assertThat(said(again)).as("its events aren't what it waits for").isEmpty();
		loaded.resultsUnread(1);
		settle(again, () -> Parked.parked(again));
		assertThat(said(again)).containsExactly("[actions]", "work");
		again.pressPower();
	}

	/** Plays {@code data} on a sound card, more than it holds, and waits till it's all played: a wait an event, then a try. */
	private static final String PLAY = """
		local data, woke = ("\\128"):rep(12000), 0
		local function event()
		  board.waitForInterrupt(nil, {dev, "events"})
		  assert(select(2, board.read(dev, "events")).event == "buffer")
		  woke = woke + 1
		end
		while #data > 0 do
		  local _, taken = board.invoke(dev, "write", data)
		  data = data:sub(taken + 1)
		  if #data > 0 then event() end
		end
		while not select(2, board.invoke(dev, "sync")) do event() end
		""";

	/** Waiting for the end of what's queued, a program is woken once an event (half, the end), never each tick from half on. */
	@Test
	void aProgramPlayingMoreThanASoundCardHoldsIsWokenAnEventAtATime() {
		var card = new com.payonel.modularcomputers.device.SoundCard();
		bus.cable("id:dev", card);
		boot(PLAY + """
			local queue = board.queues(dev).events
			say(woke <= 4, queue.capacity, queue.lossless) -- (its 12000 bytes fill the card twice at most: a half and an end each)
			park()
			""");
		long[] time = {0};
		int[] played = {0};
		settle(() -> {
			byte[] out = card.play(time[0]++);
			played[0] += out == null ? 0 : out.length;
			return Parked.parked(machine);
		});
		assertThat(said()).containsExactly("true 1 false");
		assertThat(played[0]).isEqualTo(12000);
	}

	/** A program waiting for room as the world is saved gets it after the load: the card's queued sound and its event are saved. */
	@Test
	void aProgramWaitingForASoundCardsRoomPlaysOnAfterALoad() {
		var card = new com.payonel.modularcomputers.device.SoundCard();
		bus.cable("id:dev", card);
		boot(PLAY + """
			say("played")
			park()
			""");
		untilWaitingOn("id:dev");
		byte[] saved = machine.persistProgram().orElseThrow();
		Map<String, Object> held = card.saved();
		machine.unload();
		var loaded = new com.payonel.modularcomputers.device.SoundCard();
		loaded.restore(held);
		Machine again = reloaded(loaded);
		again.resumeProgram(saved);
		long[] time = {0};
		int[] played = {0};
		settle(again, () -> {
			byte[] out = loaded.play(time[0]++);
			played[0] += out == null ? 0 : out.length;
			return Parked.parked(again);
		});
		assertThat(said(again)).containsExactly("played");
		assertThat(played[0]).as("what the save held, and the rest").isEqualTo(12000);
		again.pressPower();
	}

	/** The same computer after a reload: on, nothing booted, {@code device} in {@code dev}'s place. */
	private Machine reloaded(Device device) {
		Machine again = new Machine(new Motherboard(Hardware.computer(), new Bus()));
		again.board().setCpu(new Cpu(CpuTier.TIER_3));
		ram(again, 3);
		Map<String, Device> devices = new LinkedHashMap<>();
		devices.put("id:screen", new Terminal(Resolution.DEFAULT));
		devices.put("id:dev", device);
		TestBus.of(again, devices);
		again.setServer(server::add);
		again.restorePowered(true);
		return again;
	}

	/** Runs {@code test} with a web server on the loopback that requests may reach. */
	private static void web(com.sun.net.httpserver.HttpHandler answers, java.util.function.Consumer<String> test) throws Exception {
		HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		web.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
		web.createContext("/", answers);
		web.start();
		TestInternet.local();
		try {
			test.accept("http://127.0.0.1:" + web.getAddress().getPort() + "/");
		} finally {
			TestInternet.restore();
			web.stop(0);
		}
	}

	private static void says(com.sun.net.httpserver.HttpExchange exchange, String body) throws java.io.IOException {
		exchange.sendResponseHeaders(200, body.length());
		exchange.getResponseBody().write(body.getBytes());
		exchange.close();
	}

	/** Its card in a test's machine is ticked by its block: here, by the test. */
	private void untilParkedTicking(InternetCard card) {
		settle(() -> {
			card.tick();
			return Parked.parked(machine);
		});
	}

	/** An internet request's handle works wherever an id does: queues, waits (as a key of what woke), reads, methods. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestsHandleWorksWhereverAnIdDoes() throws Exception {
		InternetCard card = new InternetCard();
		bus.cable("id:net", card);
		web(exchange -> says(exchange, "hello there"), base -> {
			boot("""
				local _, page, n = board.invoke("id:net", "request", "%s")
				local woke = board.waitForInterrupt(nil, {page, "actions"}, dev)
				say(names(woke[page]), names(woke[dev]))
				local _, got = board.read(page, "actions")
				say(got.event, got.action == n, got.ok, got.result.status, math.type(got.seq), got.result.headers["content-length"])
				say(board.read(page, "actions"))
				local body = ""
				while true do
				  board.waitForInterrupt(nil, {page, "data"})
				  local _, bytes = board.read(page, "data", 4)
				  if bytes == "" then break end
				  body = body .. (bytes and "<" .. bytes .. ">" or "")
				end
				say(body)
				local q = board.queues(page)
				say(q.actions.lossless, q.data.lossless, q.actions.capacity, q.data.prefetched)
				local _, m = board.invoke(page, "close")
				board.waitForInterrupt(nil, {page, "actions"})
				_, got = board.read(page, "actions")
				say(got.event, got.action == m, got.ok)
				local read, closed = board.read(page, "data")
				say(names(board.waitForInterrupt(nil, page)[page]), board.queues(page), read, closed.why)
				park()
				""".formatted(base));
			untilParkedTicking(card);
		});
		List<String> said = said(machine);
		assertThat(said.get(0)).isEqualTo("[actions] -");
		assertThat(said.get(1)).isEqualTo("request true true 200 integer 11");
		assertThat(said.get(2)).isEqualTo("true nil");
		assertThat(said.get(3).replaceAll("[<>]", "")).as("in pieces of 4 at most").isEqualTo("hello there");
		assertThat(said.get(3)).doesNotContainPattern("<[^>]{5,}>");
		assertThat(said.get(4)).isEqualTo("true true 2 0");
		assertThat(said.get(5)).isEqualTo("close true true");
		assertThat(said.get(6)).isEqualTo("[]missing nil false bad_state");
	}

	/** A download isn't kept across a save: its handle is there, and its reads say the connection is lost. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestSavedPartwaySaysItsConnectionIsLostAfterTheLoad() throws Exception {
		InternetCard card = new InternetCard();
		bus.cable("id:net", card);
		java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
		web(exchange -> {
			try {
				done.await(20, java.util.concurrent.TimeUnit.SECONDS); // (never an answer while the test runs)
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		}, base -> {
			boot("""
				local _, page = board.invoke("id:net", "request", "%s")
				say("asked")
				local woke = board.waitForInterrupt(nil, page)
				say(names(woke[page]))
				local ok, why = board.read(page, "actions")
				say(ok, why.why, why.reason)
				ok, why = board.read(page, "data")
				say(ok, why.why, why.reason)
				say((board.invoke(page, "close")))
				park()
				""".formatted(base));
			settle(() -> said(machine).size() == 1 && machine.runner().orElseThrow().state() == Runner.State.WAITING);
			byte[] saved = machine.persistProgram().orElseThrow();
			machine.unload();
			Machine again = reloaded(new SlowDevice());
			again.resumeProgram(saved);
			settle(again, () -> Parked.parked(again));
			assertThat(said(again)).containsExactly("[actions,data]", "false network connection_lost", "false network connection_lost", "false");
			again.pressPower();
			done.countDown();
		});
	}

	/** A server on the loopback that says back what it hears, for a connection. */
	private static java.net.ServerSocket echo() throws java.io.IOException {
		java.net.ServerSocket server = new java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress());
		Thread.ofVirtual().start(() -> {
			while (!server.isClosed()) {
				try (java.net.Socket peer = server.accept()) {
					peer.getInputStream().transferTo(peer.getOutputStream());
				} catch (java.io.IOException e) {
					// (reset, or the test's over)
				}
			}
		});
		return server;
	}

	/** A connection's handle too: nothing of it waits, its queues say how each step went, and its last item read, it's gone. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aConnectionsHandleSaysEachStepInItsQueues() throws Exception {
		InternetCard card = new InternetCard();
		bus.cable("id:net", card);
		TestInternet.local();
		try (java.net.ServerSocket server = echo()) {
			boot("""
				local _, c, n = board.invoke("id:net", "connect", "127.0.0.1", %d)
				local q = board.queues(c)
				say(q.actions.lossless, q.data.lossless, q.events.lossless, q.events.capacity)
				say(names(board.waitForInterrupt(nil, {c, "actions"})[c]))
				local _, it = board.read(c, "actions")
				say(it.event, it.action == n, it.ok, math.type(it.seq))
				say(board.invoke(c, "write", "a\\0\\xff"))
				board.waitForInterrupt(nil, {c, "events"})
				local _, room = board.read(c, "events")
				say(room.event, room.used, room.capacity == q.data.capacity)
				local came = ""
				while #came < 3 do
				  board.waitForInterrupt(nil, {c, "data"})
				  came = came .. (select(2, board.read(c, "data")) or "")
				end
				say(came == "a\\0\\xff")
				local _, m = board.invoke(c, "close")
				board.waitForInterrupt(nil, c)
				_, it = board.read(c, "actions")
				say(it.event, it.action == m, it.ok, board.queues(c))
				park()
				""".formatted(server.getLocalPort()));
			untilParkedTicking(card);
			assertThat(said(machine)).containsExactly("true true false 1", "[actions]", "connect true true integer", "true 3", "buffer 0 true", "true",
				"close true true nil");
		} finally {
			TestInternet.restore();
		}
	}

	/** A connection isn't kept across a save: what its program waits for after the load says it's lost. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aConnectionSavedSaysItsLostAfterTheLoad() throws Exception {
		InternetCard card = new InternetCard();
		bus.cable("id:net", card);
		TestInternet.local();
		try (java.net.ServerSocket server = echo()) {
			boot("""
				local _, c = board.invoke("id:net", "connect", "127.0.0.1", %d)
				board.waitForInterrupt(nil, {c, "actions"})
				board.read(c, "actions")
				say("connected")
				say(names(board.waitForInterrupt(nil, c)[c]))
				local ok, why = board.read(c, "data")
				say(ok, why.why, why.reason)
				ok, why = board.invoke(c, "write", "x")
				say(ok, why.reason)
				ok, why = board.invoke(c, "close")
				say(ok, why.reason, board.queues(c))
				park()
				""".formatted(server.getLocalPort()));
			settle(() -> {
				card.tick();
				return said(machine).size() == 1 && machine.runner().orElseThrow().state() == Runner.State.WAITING;
			});
			byte[] saved = machine.persistProgram().orElseThrow();
			machine.unload();
			Machine again = reloaded(new SlowDevice());
			again.resumeProgram(saved);
			settle(again, () -> Parked.parked(again));
			assertThat(said(again)).containsExactly("[data,events]", "false network connection_lost", "false connection_lost", "false connection_lost nil");
			again.pressPower();
		} finally {
			TestInternet.restore();
		}
	}

	/** Nor are its ports: whoever waited for a connection or a datagram hears. */
	@Test
	@ResourceLock("InternetCard.policy")
	void portsSavedSayTheyreLostAfterTheLoad() throws Exception {
		InternetCard card = new InternetCard();
		bus.cable("id:net", card);
		TestInternet.local();
		int port = TestInternet.ports();
		try {
			boot("""
				local _, l = board.invoke("id:net", "listen", %1$d)
				local _, u = board.invoke("id:net", "openUdp", %1$d)
				board.waitForInterrupt(nil, {l, "actions"})
				board.waitForInterrupt(nil, {u, "actions"})
				say(select(2, board.read(l, "actions")).ok, select(2, board.read(u, "actions")).ok)
				local woke = board.waitForInterrupt(nil, {l, "events"}, {u, "data"})
				say(names(woke[l]), names(woke[u]))
				local ok, why = board.invoke(l, "accept")
				say(ok, why.reason)
				ok, why = board.invoke(u, "send", "127.0.0.1", 9, "x")
				say(ok, why.reason)
				park()
				""".formatted(port));
			settle(() -> {
				card.tick();
				return said(machine).size() == 1 && machine.runner().orElseThrow().state() == Runner.State.WAITING;
			});
			byte[] saved = machine.persistProgram().orElseThrow();
			machine.unload();
			Machine again = reloaded(new SlowDevice());
			again.resumeProgram(saved);
			settle(again, () -> Parked.parked(again));
			assertThat(said(again)).containsExactly("[events] [data]", "false connection_lost", "false connection_lost");
			again.pressPower();
		} finally {
			TestInternet.restore();
		}
	}

	/** What the program knew of the bus is told as it changes: a device come, one gone, each once. */
	@Test
	void theBusesEventsSayWhatCameAndWhatWent() {
		boot("""
			while select(2, board.read("bus", "events")) do end -- (the boot's)
			say("ready")
			for i = 1, 2 do
			  board.waitForInterrupt(nil, "bus")
			  local _, e = board.read("bus", "events")
			  say(e.event, e.id, e.type, math.type(e.seq))
			end
			say(names(board.waitForInterrupt(0, "bus").bus))
			park()
			""");
		settle(() -> said(machine).size() == 1);
		bus.uncable("id:dev");
		settle(() -> said(machine).size() == 2);
		bus.cable("id:dev", dev);
		List<String> said = said();
		assertThat(said.get(1)).startsWith("left ").endsWith("fabricator integer");
		assertThat(said.get(2)).startsWith("joined ").endsWith("fabricator integer");
		assertThat(said.get(1).split(" ")[1]).as("the same id both times").isEqualTo(said.get(2).split(" ")[1]);
		assertThat(said.get(3)).isEqualTo("-");
		assertThat(Reads.waiting(dev)).isFalse();
	}

	/** Ticks a machine a while: what would come of it, had it something to do. */
	private void ticks(Machine machine, int count) {
		for (int tick = 0; tick < count; tick++) {
			serve();
			machine.tick();
			TestServer.awaitHost(machine);
		}
	}

	/**
	 * Its computer's chunk unloads and loads again while a cabled device stays: what the device held
	 * for the program, and an action that ended meanwhile, are there as it goes on; the world's news
	 * meanwhile isn't, as nothing ran to be told.
	 */
	@Test
	void aCabledDeviceStillLoadedKeepsItsProgramsResultsWhileItsComputerIsUnloaded() {
		boot("""
			board.waitForInterrupt(nil, "bus") -- (nothing of the bus's: it's saved here)
			say("woken by the bus")
			""");
		untilWaitingOn("bus");
		dev.resultsUnread(1);
		dev.newsBurst(2);
		byte[] saved = machine.persistProgram().orElseThrow();
		machine.unload();
		assertThat(dev.kept()).isTrue();
		dev.resultsUnread(1);
		dev.newsBurst(5);
		Machine again = reloaded(dev);
		again.resumeProgram(saved);
		assertThat(Reads.action(dev)).isNotNull();
		assertThat(Reads.action(dev)).as("ended while it was unloaded").isNotNull();
		assertThat(Reads.event(dev)).isNotNull();
		assertThat(Reads.event(dev)).isNotNull();
		assertThat(Reads.event(dev)).as("nobody ran to be told").isNull();
		again.pressPower();
	}

	/**
	 * Another computer had its device while it was unloaded (the user's): back, its program hears the
	 * device leave and join, as it began again, and finds nothing of what it held, its own or the other's.
	 */
	@Test
	void aComputerBackAfterAnotherHadItsDeviceHearsItBeginAgain() {
		boot("""
			while select(2, board.read("bus", "events")) do end -- (the boot's)
			board.waitForInterrupt(nil, "bus")
			while true do
			  local _, e = board.read("bus", "events")
			  if not e then break end
			  say(e.event, e.type)
			end
			say(select(2, board.read(dev, "actions")), select(2, board.read(dev, "events")))
			park()
			""");
		untilWaitingOn("bus");
		dev.resultsUnread(2);
		byte[] saved = machine.persistProgram().orElseThrow();
		Map<String, Object> news = machine.board().bus().saved();
		machine.unload();

		Machine other = new Machine(new Motherboard(Hardware.computer(), new Bus()));
		other.board().idFrom(() -> new java.util.UUID(1, 1));
		other.board().setCpu(new Cpu(CpuTier.TIER_3));
		new TestBus(other).cable("id:dev", dev);
		assertThat(Reads.waiting(dev)).as("the other's now: it starts over").isFalse();
		dev.accepting(true); // (the other's program runs)
		dev.resultsUnread(1);
		dev.suspend();
		other.unload();

		Machine again = reloaded(new SlowDevice()); // (its screen; its device is found after, as a load's is)
		again.board().bus().restore(news);
		TestBus.of(again, Map.of("id:screen", new Terminal(Resolution.DEFAULT), "id:dev", dev));
		again.resumeProgram(saved);
		settle(again, () -> Parked.parked(again));
		assertThat(said(again).stream().filter(line -> !line.contains("eeprom"))).as("(its EEPROM isn't in this bench's)").containsExactly("left fabricator", "joined fabricator", "nil nil");
		again.pressPower();
	}

	/** A computer gone (broken, not unloaded) takes its program with it: its devices hold nothing for the next. */
	@Test
	void aComputerBrokenLeavesItsDevicesNothing() {
		boot("park()");
		said();
		dev.resultsUnread(1);
		machine.removed();
		assertThat(dev.kept()).isFalse();
		assertThat(Reads.waiting(dev)).isFalse();
	}

	/** A device that joins a running computer with what a load of its own chunk brought keeps it; another's leftovers go. */
	@Test
	void aDeviceBackFromItsOwnLoadKeepsWhatItHeld() {
		boot("park()");
		said();
		dev.resultsUnread(1);
		Map<String, Object> saved = dev.saved();
		bus.uncable("id:dev");
		assertThat(Reads.waiting(dev)).as("off its bus: what it held goes").isFalse();
		SlowDevice loaded = new SlowDevice();
		loaded.restore(saved);
		bus.cable("id:dev", loaded);
		assertThat(Reads.action(loaded)).as("its chunk loaded again: its program's still").isNotNull();
	}

	/**
	 * Data pushed for a ring as the world is saved: the wait it's in is answered for it, in this world
	 * and in the loaded one, though the device has nothing left to raise.
	 */
	@Test
	void dataOnItsWayToARingAtASaveStillEndsItsWait() {
		boot("""
			local ring = board.ring(dev, "events", 8)
			say("ringed")
			board.waitForInterrupt(nil, {dev, "events"})
			say("woken", ring.tail)
			park()
			""");
		settle(() -> said(machine).size() == 1);
		untilWaitingOn("id:dev");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		runner.mail("id:dev", "events", Map.of("event", "news", "seq", 1L));
		byte[] saved = machine.persistProgram().orElseThrow();
		assertThat(said()).containsExactly("ringed", "woken 1");
		machine.unload();
		Machine again = reloaded(new SlowDevice());
		again.resumeProgram(saved);
		settle(again, () -> Parked.parked(again));
		assertThat(said(again)).containsExactly("woken 1");
		again.pressPower();
	}

	/** Names a program makes up are bounded in length, and those nobody has aren't remembered as queues it reads. */
	@Test
	void namesAreBoundedAndMadeUpOnesArentKept() {
		boot("""
			local long = ("x"):rep(300)
			local function why(f, ...) local ok, e = pcall(f, ...) return tostring(e):match("%((.-)%)") end
			say(why(board.read, long, "events"))
			say(why(board.read, dev, long))
			say(why(board.waitForInterrupt, 0, {dev, long}))
			say(why(board.waitForInterrupt, 0, long))
			say(why(board.ring, long, "events", 4))
			say(why(board.queues, long))
			for i = 1, 300 do
			  board.read("y" .. i, "z" .. i)
			  board.read(dev, "z" .. i)
			  board.waitForInterrupt(0, "w" .. i, {"v" .. i, "u" .. i})
			end
			board.read(dev, "events")
			park()
			""");
		assertThat(said()).containsExactly("an id of at most 256 bytes expected", "a queue's name of at most 256 bytes expected",
			"a queue's name of at most 256 bytes expected", "an id of at most 256 bytes expected", "an id of at most 256 bytes expected",
			"an id of at most 256 bytes expected");
		assertThat(((LuaRunner) machine.runner().orElseThrow()).wantedCount()).as("only what's there").isEqualTo(1);
	}

	/** What a device can't take is its caller's error, in the program; too much is a refusal: never the end of the computer. */
	@Test
	void whatADeviceCantTakeIsTheProgramsErrorAndTooMuchIsRefused() {
		boot("""
			local function why(f, ...) local ok, e = pcall(f, ...) return ok and "ok" or tostring(e) end
			say(why(board.invoke, dev, "work", say))
			say(why(board.invoke, dev, "work", {{coroutine.create(say)}}))
			say(why(board.setLabel, dev, say))
			local deep = {}
			for i = 1, 40 do deep = {deep} end
			say(why(board.invoke, dev, "work", deep))
			local round = {}
			round.round = round
			say(why(board.invoke, dev, "work", round))
			local big, many = ("x"):rep(100000), {}
			for i = 1, 5000 do many[i] = big end
			local ok, failure = board.invoke(dev, "work", many)
			say(ok, failure.why, failure.of, math.type(failure.max))
			say((board.invoke(dev, "work", {1, 2, {3}, a = true})))
			say((board.invoke(dev, "work", 5)))
			park()
			""");
		assertThat(said()).containsExactly("a device can't take a function", "a device can't take a function", "a device can't take a function",
			"tables nest too deep for a device", "tables nest too deep for a device", "false limit arguments integer", "false", "true");
	}

	/**
	 * What comes from outside (another computer's frames, say) is taken ahead for a program only while
	 * its memory has room: a program with none left reads them one at a time, and its computer runs on.
	 */
	@Test
	void aFloodToAProgramWhoseMemoryIsFullLeavesItRunning() {
		NetworkCard card = new NetworkCard(CardKind.TIER2_WLAN);
		NetworkCard other = new NetworkCard(CardKind.TIER2_WLAN);
		java.util.UUID one = java.util.UUID.randomUUID();
		java.util.UUID two = java.util.UUID.randomUUID();
		card.idFrom(() -> one);
		other.idFrom(() -> two);
		other.power().supply(this);
		other.accepting(true);
		Object world = new Object();
		card.place(world, BlockPos.ZERO, 0);
		other.place(world, new BlockPos(1, 0, 0), 0);
		bus.cable("id:lan", card);
		ram(machine, 3, 4); // (room for 16 of each queue's: more than its firmware's reserve holds of frames)
		boot("""
			local hog = table.create(10000)
			local i = 0
			while true do
			  local ok, more = pcall(string.rep, "x", 8000)
			  if not ok then break end
			  i = i + 1
			  hog[i] = more
			end
			hog[i], hog[i - 1], hog[i - 2] = nil -- (a little room, less than a few frames)
			say("full")
			while board.queues("id:lan").data.used < 40 do board.waitForInterrupt(0.05) end
			board.waitForInterrupt(nil, {"id:lan", "data"}) -- (all of them there: as many come ahead as there's room for)
			local bytes = 0
			while true do
			  local ok, frame = board.read("id:lan", "data")
			  if not frame then break end
			  bytes = bytes + #frame.data
			end
			hog = nil
			say("read", bytes)
			park()
			""");
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		settle(() -> said(machine).contains("full"));
		String frame = "f".repeat(NetworkCard.MTU);
		assertThat(runner.memory().cap() - runner.memory().used()).as("no room for them all").isLessThan(20L * frame.length());
		for (int i = 0; i < 40; i++) {
			assertThat(other.broadcast(new Arguments(List.of(frame))).first()).as("taken").isEqualTo(1L);
		}
		assertThat(said()).containsExactly("full", "read " + 40 * frame.length());
	}

	/** A wait's seconds that aren't a length (NaN, negative) end it at once; longer than the clock counts, never. */
	@Test
	void anOddLengthOfAWaitIsNoneOrForEver() {
		boot("""
			for _, seconds in ipairs({0/0, -1, -math.huge, math.mininteger}) do
			  board.waitForInterrupt(seconds)
			end
			say("at once")
			say(names(board.waitForInterrupt(math.maxinteger, dev)[dev]))
			say(names(board.waitForInterrupt(1e300, dev)[dev]))
			park()
			""");
		untilWaitingOn("id:dev");
		ticks(machine, 20);
		assertThat(said(machine)).containsExactly("at once");
		dev.newsBurst(1);
		assertThat(said()).containsExactly("at once", "[events]", "[events]");
	}
}
