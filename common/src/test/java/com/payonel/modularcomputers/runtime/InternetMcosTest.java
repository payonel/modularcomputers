package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.config.ModConfig;
import com.payonel.modularcomputers.device.InternetCard;
import com.payonel.modularcomputers.internet.TestInternet;
import com.payonel.modularcomputers.machine.Motherboard;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * An internet request in mcos (the user's design, 2026-12-30: .agents/QUEUES.md): the handle its card
 * answers is a file of the program that asked, with two queues, head and body, closed by it or with it.
 */
@ResourceLock(McosTest.INTERNET_POLICY)
class InternetMcosTest extends McosHarness {
	private final InternetCard card = new InternetCard();
	/** Lets the server's /slow answer its body's end, and /late its head. */
	private final CountDownLatch go = new CountDownLatch(1);
	private HttpServer web;
	private String url;

	@BeforeEach
	void serve() throws Exception {
		web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		web.setExecutor(Executors.newCachedThreadPool());
		web.createContext("/", exchange -> {
			String path = exchange.getRequestURI().getPath();
			try {
				if (path.equals("/late")) {
					go.await();
				}
				exchange.sendResponseHeaders(200, 0);
				var body = exchange.getResponseBody();
				body.write("hello ".getBytes());
				body.flush();
				if (path.equals("/slow")) {
					go.await();
				}
				body.write("world".getBytes());
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		web.start();
		url = "http://127.0.0.1:" + web.getAddress().getPort();
		TestInternet.local();
		devices.put(Motherboard.exp(0), card);
		ticks.add(card::tick);
	}

	@AfterEach
	void close() {
		go.countDown();
		TestInternet.restore();
		web.stop(0);
	}

	private void run(String program) {
		file("p.lua", WAITS + """
			local URL = "%s"
			local card = assert(sys.open("/dev/internet0", "r"))
			local function out(...)
			  local f = io.open("/out", "w")
			  f:write(table.concat({...}, " "), "\\n")
			  f:close()
			end
			local function all(page)
			  local parts = {}
			  repeat
			    parts[#parts + 1] = assert(waitread(page, "data"))
			  until parts[#parts] == ""
			  return table.concat(parts)
			end
			""".formatted(url) + program);
		type("lua /p.lua 2> /err\r");
	}

	private void says(String text) {
		settle(() -> Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n")
			|| Files.isRegularFile(root().resolve("err")) && !read(root().resolve("err")).isEmpty());
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("out"))).isEqualTo(text + "\n");
	}

	@Test
	void aRequestIsAFileItsResultInItsActionsAndItsBodyItsData() {
		boot();
		run("""
			local page, n = assert(sys.ioctl(card, "request", URL .. "/x"))
			local got = assert(waitread(page, "actions"))
			local body = all(page)
			local atend = waitread(page, "data") == ""
			local m = assert(sys.ioctl(page, "close"))
			local _, why, errno, failure = sys.ioctl(page, "close")
			local closed = assert(waitread(page, "actions"))
			local entry = waitread(card, "events")
			out(math.type(page), got.event, tostring(got.action == n), tostring(got.ok), got.result.status, math.type(got.seq), body, tostring(atend),
			  why, errno, failure.expected, closed.event, tostring(closed.action == m), tostring(closed.ok), entry.event, tostring(entry.action == n))
			""");
		says("integer request true true 200 integer hello world true bad_state EINVAL open close true true request true");
	}

	@Test
	void aRequestsFileTakesNoOtherReadsOrWrites() {
		boot();
		run("""
			local page = assert(sys.ioctl(card, "request", URL .. "/x"))
			local function errno(...) local a, _, e = ... return a == nil and tostring(e) or "ok" end
			out(errno(sys.read(page, 10)), errno(sys.write(page, "x")), errno(waitread(page)), errno(waitread(page, "nosuch")),
			  errno(sys.ioctl(page, "listen", "nosuch")), errno(waitread(page, "data", 0)), errno(sys.ioctl(page, "nosuch")),
			  errno(sys.close(page)), errno(waitread(page, "data")))
			""");
		says("EINVAL EINVAL EINVAL EINVAL EINVAL EINVAL EINVAL ok EBADF");
	}

	/** PRI for the queues it listens to: both, or only those named; a poll takes nothing. */
	@Test
	void pollSaysWhichRequestHasSomethingToRead() {
		boot();
		run("""
			local slow, late = assert(sys.ioctl(card, "request", URL .. "/slow")), assert(sys.ioctl(card, "request", URL .. "/late"))
			local watch = {[slow] = {PRI = true}, [late] = {PRI = true}}
			local ready = sys.poll(watch, 30)
			local first = tostring(ready[slow] ~= nil) .. " " .. tostring(ready[late] ~= nil)
			assert(waitread(slow, "actions"))
			assert(sys.ioctl(slow, "listen", "data"))
			sys.poll({[slow] = {PRI = true}}, 30)
			local piece = waitread(slow, "data", 5) .. waitread(slow, "data")
			local quiet = next(sys.poll(watch, 0.2)) == nil
			io.open("/go", "w"):close()
			local rest = all(slow)
			assert(sys.ioctl(late, "listen", "actions"))
			sys.poll({[late] = {PRI = true}})
			out(first, piece .. "|", tostring(quiet), rest, waitread(late, "actions").result.status, all(late))
			""");
		settle(() -> Files.isRegularFile(root().resolve("go")) || Files.isRegularFile(root().resolve("err")) && !read(root().resolve("err")).isEmpty());
		go.countDown();
		says("true false hello | true world 200 hello world");
	}

	/** With no descriptor left for it, a request is closed, not left open in the card. */
	@Test
	void aRequestWithNoDescriptorLeftIsRefusedAndClosed() {
		boot();
		run("""
			local fds = {}
			while true do
			  local fd = sys.dup(card)
			  if not fd then break end
			  fds[#fds + 1] = fd
			end
			local errnos = {}
			for i = 1, %d do -- (more than the card has open at once: each was closed)
			  local page, _, errno = sys.ioctl(card, "request", URL .. "/slow")
			  errnos[tostring(page) .. " " .. tostring(errno)] = true
			end
			for _, fd in ipairs(fds) do sys.close(fd) end
			local seen = {}
			for text in pairs(errnos) do seen[#seen + 1] = text end
			local page = assert(sys.ioctl(card, "request", URL .. "/x"))
			out(#seen, seen[1], all(page))
			""".formatted(ModConfig.internetLimits().perCard() + 2));
		says("1 nil EMFILE hello world");
	}

	/** A server that says back what it hears, one connection after another; what each sent is in {@code heard} once it ended. */
	private java.net.ServerSocket echo(java.util.Queue<String> heard) throws Exception {
		java.net.ServerSocket server = new java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress());
		Thread.ofVirtual().start(() -> {
			while (!server.isClosed()) {
				java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
				try (java.net.Socket peer = server.accept()) {
					byte[] some = new byte[4096];
					for (int got; (got = peer.getInputStream().read(some)) >= 0; ) {
						all.write(some, 0, got);
						peer.getOutputStream().write(some, 0, got);
					}
				} catch (java.io.IOException e) {
					all.writeBytes("!".getBytes()); // (reset)
				}
				heard.add(all.toString());
			}
		});
		return server;
	}

	/** A connection is a file of the program's, used by its ioctls as a request's is: no read or write of its own, polled by its queues. */
	@Test
	void aConnectionIsAFileUsedByItsIoctls() throws Exception {
		var heard = new java.util.concurrent.ConcurrentLinkedQueue<String>();
		try (java.net.ServerSocket server = echo(heard)) {
			boot();
			run("""
				local c, n = assert(sys.ioctl(card, "connect", "127.0.0.1", %d))
				local connected = assert(waitread(c, "actions"))
				local _, _, r = sys.read(c, 1)
				local _, _, w = sys.write(c, "x")
				assert(sys.ioctl(c, "listen", "data"))
				local quiet = next(sys.poll({[c] = {PRI = true}}, 0.2)) == nil
				assert(sys.poll({[c] = {PRI = true, queues = {"actions"}}}, 0)) -- (any of its queues, as its read)
				local took = assert(sys.ioctl(c, "write", "hello"))
				assert(sys.poll({[c] = {PRI = true}}, 30)[c])
				local came = ""
				while #came < 5 do came = came .. assert(waitread(c, "data", 2)) end
				sys.ioctl(c, "write", " bye")
				local m = assert(sys.ioctl(c, "close"))
				local closed = assert(waitread(c, "actions")) -- (waits till all of it has gone)
				assert(sys.close(c))
				local entry = assert(waitread(card))
				out(connected.event, tostring(connected.ok), r, w, tostring(quiet), took, came, closed.event, tostring(closed.ok), entry.event, entry.host,
				  tostring(connected.action == n and closed.action == m and entry.action == n))
				""".formatted(server.getLocalPort()));
			says("connect true EINVAL EINVAL true 5 hello close true connect 127.0.0.1 true");
			settle(() -> !heard.isEmpty());
			assertThat(heard).containsExactly("hello bye");
		}
	}

	/** A program that ends leaves no connection: what it wrote goes, then it closes, as a process's sockets do. */
	@Test
	void aProgramsConnectionsCloseAsItEndsWhatItWroteGoingFirst() throws Exception {
		var heard = new java.util.concurrent.ConcurrentLinkedQueue<String>();
		try (java.net.ServerSocket server = echo(heard)) {
			boot();
			run("""
				local c = assert(sys.ioctl(card, "connect", "127.0.0.1", %d))
				assert(waitread(c, "actions"))
				sys.ioctl(c, "write", "last words")
				out("gone")
				""".formatted(server.getLocalPort()));
			says("gone");
			settle(() -> !heard.isEmpty());
			assertThat(heard).containsExactly("last words");
		}
	}

	/** An internet socket is a file as any: connect waits, then reads and writes do, poll says when they won't, and a close's rest still goes. */
	@Test
	void anInternetSocketConnectsReadsAndWritesAsAnyFile() throws Exception {
		var heard = new java.util.concurrent.ConcurrentLinkedQueue<String>();
		try (java.net.ServerSocket server = echo(heard)) {
			boot();
			run("""
				local s = assert(sys.socket("stream", "inet"))
				local _, _, early = sys.read(s)
				assert(sys.connect(s, "127.0.0.1", %1$d))
				local _, _, again = sys.connect(s, "127.0.0.1", %1$d)
				local now = sys.poll({[s] = {IN = true, OUT = true}}, 0)[s]
				local wrote = assert(sys.write(s, "hello"))
				local ready = sys.poll({[s] = {IN = true}}, 30)[s]
				local came = ""
				while #came < 5 do came = came .. assert(sys.read(s, 2)) end
				sys.write(s, " bye")
				assert(sys.close(s))
				out(early, again, tostring(now.IN), tostring(now.OUT), wrote, tostring(ready.IN), came)
				""".formatted(server.getLocalPort()));
			says("ENOTCONN EISCONN nil true 5 true hello");
			settle(() -> !heard.isEmpty());
			assertThat(heard).containsExactly("hello bye");
		}
	}

	/** A write of more than the connection holds waits for room till it's all taken; the other end's close is the end of what's read. */
	@Test
	void anInternetSocketsWriteWaitsForRoomAndItsReadForTheEnd() throws Exception {
		int size = 300_000;
		long[] got = {0};
		try (java.net.ServerSocket server = new java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
			Thread.ofVirtual().start(() -> {
				try (java.net.Socket peer = server.accept()) {
					got[0] = peer.getInputStream().readNBytes(size).length;
					peer.getOutputStream().write("y".repeat(size).getBytes());
				} catch (java.io.IOException e) {
					got[0] = -1;
				}
			});
			boot();
			run("""
				local s = assert(sys.socket("stream", "inet"))
				assert(sys.connect(s, "127.0.0.1", %d))
				local wrote = assert(sys.write(s, ("x"):rep(%d)))
				local read = 0
				while true do
				  local data = assert(sys.read(s))
				  if data == "" then break end
				  read = read + #data
				end
				out(wrote, read, tostring(sys.read(s) == ""), tostring(sys.poll({[s] = {IN = true}}, 0)[s].IN))
				""".formatted(server.getLocalPort(), size));
			says(size + " " + size + " true true");
			assertThat(got[0]).isEqualTo(size);
		}
	}

	/** What can't be done says so by Linux's names, and the card's own failure comes last. */
	@Test
	void anInternetSocketsFailuresAreErrnosAndTheCardsOwn() throws Exception {
		int closed;
		try (java.net.ServerSocket server = new java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
			closed = server.getLocalPort();
		}
		var heard = new java.util.concurrent.ConcurrentLinkedQueue<String>();
		try (java.net.ServerSocket server = echo(heard)) {
			boot();
			run("""
				local function errno(...) local a, _, e, f = ... return a == nil and e .. (f and ":" .. f.why or "") or "ok" end
				local s = assert(sys.socket("stream", "inet"))
				out(errno(sys.socket("dgram", "inet")), errno(sys.socket("stream", "ax25")), errno(sys.bind(s, 1)), errno(sys.listen(s)),
				  errno(sys.accept(s)), errno(sys.shutdown(s)), errno(sys.ioctl(s, "SIOCGIFCONF")), errno(sys.write(s, "x")),
				  errno(sys.connect(s, "127.0.0.1", 0)), errno(sys.connect(s, "127.0.0.1", 25)), errno(sys.connect(s, "127.0.0.2", 80)),
				  errno(sys.connect(s, "127.0.0.1", %d)), errno(sys.connect(s, "127.0.0.1", %d)))
				""".formatted(closed, server.getLocalPort()));
			says("EPROTONOSUPPORT EAFNOSUPPORT EOPNOTSUPP EOPNOTSUPP EOPNOTSUPP EOPNOTSUPP ENOTTY ENOTCONN EINVAL EACCES:denied EACCES:denied "
				+ "ECONNREFUSED:network ok");
		}
	}

	/** A connection reset while its program waits for room ends the write, as a broken pipe; and a read says it was reset. */
	@Test
	void anInternetSocketResetEndsTheWriteWaitingOnIt() throws Exception {
		try (java.net.ServerSocket server = new java.net.ServerSocket()) {
			server.setReceiveBufferSize(4096); // (soon full)
			server.bind(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
			boot();
			run("""
				sys.signal("SIGPIPE", "ignore")
				local s = assert(sys.socket("stream", "inet"))
				assert(sys.connect(s, "127.0.0.1", %d))
				io.open("/writing", "w"):close()
				local w, f
				repeat -- (till both ends' hosts are full, and it waits)
				  local wrote, _, errno, failure = sys.write(s, ("x"):rep(65536))
				  w, f = errno, failure
				until not wrote
				local _, _, r = sys.read(s)
				local state = sys.poll({[s] = {OUT = true}}, 30)[s]
				out(w, f.reason, r, tostring(state.OUT), tostring(state.ERR))
				""".formatted(server.getLocalPort()));
			settle(() -> Files.isRegularFile(root().resolve("writing")) || Files.isRegularFile(root().resolve("err")) && !read(root().resolve("err")).isEmpty());
			try (java.net.Socket peer = server.accept()) {
				LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
				int[] rested = {0};
				settle(() -> { // (waiting, tick after tick: full)
					rested[0] = runner.state() == Runner.State.WAITING ? rested[0] + 1 : 0;
					return rested[0] > 60;
				});
				peer.setSoLinger(true, 0);
			}
			says("EPIPE connection_lost ECONNRESET true true");
		}
	}

	/** No card, or it's taken out while a program reads: the network's unreachable, and nothing waits for ever. */
	@Test
	void anInternetSocketWithItsCardGoneIsUnreachable() throws Exception {
		try (java.net.ServerSocket server = new java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
			boot();
			run("""
				local s = assert(sys.socket("stream", "inet"))
				assert(sys.connect(s, "127.0.0.1", %1$d))
				io.open("/asked", "w"):close()
				local _, _, r = sys.read(s)
				local t = assert(sys.socket("stream", "inet"))
				local _, _, c = sys.connect(t, "127.0.0.1", %1$d)
				out(r, c)
				""".formatted(server.getLocalPort()));
			settle(() -> Files.isRegularFile(root().resolve("asked")));
			untilIdle();
			takeTheCardOut();
			says("ENETUNREACH ENETUNREACH");
		}
	}

	private void takeTheCardOut() {
		server.add(() -> bus.unplug(Motherboard.exp(0)));
	}

	/** The card's file is its log: a line a connection, as it connected or didn't. */
	@Test
	void theCardsLogHasALineAConnection() throws Exception {
		var heard = new java.util.concurrent.ConcurrentLinkedQueue<String>();
		try (java.net.ServerSocket server = echo(heard)) {
			boot();
			run("""
				local good = assert(sys.ioctl(card, "connect", "127.0.0.1", %1$d))
				assert(waitread(good, "actions"))
				local line = sys.read(card)
				local bad = assert(sys.ioctl(card, "connect", "127.0.0.2", %1$d))
				assert(waitread(bad, "actions"))
				local _, why, errno, failure = sys.ioctl(card, "connect", "127.0.0.1", 25)
				out((line:gsub("%%d+ms", "Nms"):gsub("\\n", "")), (sys.read(card):gsub("%%d+ms", "Nms"):gsub("\\n", "")), why, errno, failure.reason)
				""".formatted(server.getLocalPort()));
			String port = ":" + server.getLocalPort();
			says("CONNECT 127.0.0.1" + port + " ok Nms CONNECT 127.0.0.2" + port + " - Nms denied loopback 127.0.0.2 denied EINVAL port");
		}
	}

	/** A request that fails says why in its result, at each read of its data, and in its log entry. */
	@Test
	void aRequestsFailureIsItsResultAndItsDatasAnswer() {
		boot();
		run("""
			local page = assert(sys.ioctl(card, "request", "http://127.0.0.2:1/"))
			local ready = next(sys.poll({[page] = {PRI = true}}, 30)) ~= nil
			local result = waitread(page, "actions")
			local a, why, errno, failure = waitread(page, "data")
			local b, again = waitread(page, "data")
			local entry = waitread(card)
			out(tostring(ready), tostring(result.ok), result.why, result.reason, tostring(a), why, errno, failure.reason, tostring(b), again,
			  entry.event, tostring(entry.ok), entry.reason)
			""");
		says("true false denied loopback nil denied EIO loopback nil denied request false loopback");
	}

	/** The card taken out while a program waits for a page: the read ends, saying so, never waits for ever. */
	@Test
	void theCardTakenOutEndsAWaitForItsPage() {
		boot();
		run("""
			local page = assert(sys.ioctl(card, "request", URL .. "/late"))
			io.open("/asked", "w"):close()
			local a, why, errno = waitread(page, "actions")
			out(tostring(a), tostring(why ~= nil), tostring(errno ~= nil))
			""");
		settle(() -> Files.isRegularFile(root().resolve("asked")));
		untilIdle();
		server.add(() -> bus.unplug(Motherboard.exp(0)));
		says("nil true true");
	}

	/** A poll for something else of a request with news waits at rest: what's there unread doesn't wake it again and again. */
	@Test
	void aPollThatDoesntAskForARequestsNewsRests() {
		boot();
		run("""
			local page = assert(sys.ioctl(card, "request", URL .. "/x"))
			assert(sys.poll({[page] = {PRI = true}}, 30)[page])
			io.open("/polling", "w"):close()
			sys.poll({[page] = {IN = true}}, 1000)
			""");
		settle(() -> Files.isRegularFile(root().resolve("polling")));
		LuaRunner runner = (LuaRunner) machine.runner().orElseThrow();
		int[] rested = {0};
		settle(() -> { // (at rest it waits for the bus and the console alone; told of the request too, each wait would end at once)
			rested[0] = runner.state() == Runner.State.WAITING && runner.waitingFor().size() == 2 ? rested[0] + 1 : 0;
			return rested[0] > 60;
		});
	}

	/** A request open under two descriptors goes on till both are closed, and then its card has room again. */
	@Test
	void aRequestDupedClosesWithItsLastDescriptor() {
		boot();
		run("""
			local pages = {}
			for i = 1, %1$d do pages[i] = assert(sys.ioctl(card, "request", URL .. "/slow")) end
			local none, why = sys.ioctl(card, "request", URL .. "/x")
			local again = assert(sys.dup(pages[1]))
			assert(sys.close(pages[1]))
			local still = sys.ioctl(card, "request", URL .. "/x")
			local status = waitread(again, "actions").result.status
			assert(sys.close(again))
			local page = assert(sys.ioctl(card, "request", URL .. "/x"))
			out(tostring(none), why, tostring(still), status, all(page))
			""".formatted(ModConfig.internetLimits().perCard()));
		says("nil limit nil 200 hello world");
	}

	/** Asking after a request in a loop ends a turn each time, as any call of the board does: others have theirs. */
	@Test
	void aLoopAskingAfterARequestLeavesTheOthersTheirTurns() {
		boot();
		file("busy.lua", """
			local sys = require("sys")
			local card = assert(sys.open("/dev/internet0", "r"))
			local page = assert(sys.ioctl(card, "request", "%s/late"))
			io.open("/busy", "w"):close()
			while true do sys.poll({[page] = {PRI = true}}, 0) end
			""".formatted(url));
		type("lua /busy.lua &\r");
		settle(() -> Files.isRegularFile(root().resolve("busy")));
		run("""
			local page = assert(sys.ioctl(card, "request", URL .. "/x"))
			out(all(page))
			""");
		says("hello world");
	}
}
