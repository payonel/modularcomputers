package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.config.ModConfig;
import com.payonel.modularcomputers.device.InternetCard;
import com.payonel.modularcomputers.internet.TestInternet;
import com.payonel.modularcomputers.machine.Motherboard;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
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
		file("p.lua", """
			local sys = require("sys")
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
			    parts[#parts + 1] = assert(sys.read(page))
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
			local got = assert(sys.ioctl(page, "next", "actions"))
			local body = all(page)
			local atend = sys.read(page) == ""
			local m = assert(sys.ioctl(page, "close"))
			local _, why, errno, failure = sys.ioctl(page, "close")
			local closed = assert(sys.ioctl(page, "next", "actions"))
			local entry = sys.ioctl(card, "next", "events")
			out(math.type(page), got.event, tostring(got.action == n), tostring(got.ok), got.result.status, math.type(got.seq), body, tostring(atend),
			  why, errno, failure.expected, closed.event, tostring(closed.action == m), tostring(closed.ok), entry.event, tostring(entry.action == n))
			""");
		says("integer request true true 200 integer hello world true bad_state EINVAL open close true true request true");
	}

	@Test
	void aRequestsFileIsReadAndTakesNoWrites() {
		boot();
		run("""
			local page = assert(sys.ioctl(card, "request", URL .. "/x"))
			local function errno(...) local a, _, e = ... return a == nil and tostring(e) or "ok" end
			out(sys.read(page, 5), errno(sys.write(page, "x")), errno(sys.ioctl(page, "next")), errno(sys.ioctl(page, "next", "nosuch")),
			  errno(sys.ioctl(page, "subscribe", "nosuch")), errno(sys.ioctl(page, "next", "data", 0)), errno(sys.ioctl(page, "nosuch")),
			  errno(sys.close(page)), errno(sys.ioctl(page, "next", "data")))
			""");
		says("hello EINVAL EINVAL EINVAL EINVAL EINVAL EINVAL ok EBADF");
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
			assert(sys.ioctl(slow, "next", "actions"))
			assert(sys.ioctl(slow, "subscribe", "data"))
			sys.poll({[slow] = {PRI = true}}, 30)
			local piece = sys.ioctl(slow, "next", "data", 5) .. sys.ioctl(slow, "next", "data")
			local quiet = next(sys.poll(watch, 0.2)) == nil
			io.open("/go", "w"):close()
			local rest = all(slow)
			assert(sys.ioctl(late, "subscribe", "actions"))
			sys.poll({[late] = {PRI = true}})
			out(first, piece .. "|", tostring(quiet), rest, sys.ioctl(late, "next", "actions").result.status, all(late))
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

	/** A connection is a file of the program's: its bytes by read and write, its card's methods and queues by its ioctls. */
	@Test
	void aConnectionIsAFileReadWrittenAndUsedByItsIoctls() throws Exception {
		var heard = new java.util.concurrent.ConcurrentLinkedQueue<String>();
		try (java.net.ServerSocket server = echo(heard)) {
			boot();
			run("""
				local c, n = assert(sys.ioctl(card, "connect", "127.0.0.1", %d))
				local connected = assert(sys.ioctl(c, "next", "actions"))
				assert(sys.ioctl(c, "subscribe", "data"))
				local quiet = next(sys.poll({[c] = {PRI = true}}, 0.2)) == nil
				local other = select(3, sys.poll({[c] = {PRI = true, queues = {"actions"}}}, 0)) -- (it isn't given them, as its next wouldn't)
				assert(sys.ioctl(c, "subscribe"))
				local took = assert(sys.write(c, "hello"))
				local ready = assert(sys.poll({[c] = {PRI = true, IN = true, queues = {"data"}}}, 30)[c]) -- (not its events: what it sent having gone is one)
				local came = assert(sys.ioctl(c, "next", "data", 2))
				while #came < 5 do came = came .. assert(sys.read(c, 2)) end
				assert(sys.ioctl(c, "write", " bye") == 4)
				local m = assert(sys.ioctl(c, "close"))
				local closed = assert(sys.ioctl(c, "next", "actions")) -- (waits till all of it has gone)
				assert(sys.close(c))
				local entry = assert(sys.ioctl(card, "next"))
				out(connected.event, tostring(connected.ok), other, tostring(ready.PRI), tostring(ready.IN), tostring(quiet), took, came, closed.event, tostring(closed.ok), entry.event, entry.host,
				  tostring(connected.action == n and closed.action == m and entry.action == n))
				""".formatted(server.getLocalPort()));
			says("connect true EINVAL true true true 5 hello close true connect 127.0.0.1 true");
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
				assert(sys.ioctl(c, "next", "actions"))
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
				local s, u = assert(sys.socket("stream", "inet")), assert(sys.socket("dgram", "inet"))
				out(errno(sys.socket("raw", "inet")), errno(sys.socket("stream", "ax25")), errno(sys.listen(s)), errno(sys.bind(s, 25600)), errno(sys.listen(s)),
				  errno(sys.accept(s)), errno(sys.shutdown(s)), errno(sys.ioctl(s, "SIOCGIFCONF")), errno(sys.write(s, "x")),
				  errno(sys.bind(u, 25600)), errno(sys.sendto(u, "x", "127.0.0.1", 9)), errno(sys.sendto(u, "x")), errno(sys.recvfrom(u)), errno(sys.connect(u, "127.0.0.1", 9)),
				  errno(sys.listen(u)), errno(sys.sendto(s, "x", "127.0.0.1", 9)),
				  errno(sys.connect(s, "127.0.0.1", 0)), errno(sys.connect(s, "127.0.0.1", 25)), errno(sys.connect(s, "127.0.0.2", 80)),
				  errno(sys.connect(s, "127.0.0.1", %d)), errno(sys.connect(s, "127.0.0.1", %d)))
				""".formatted(closed, server.getLocalPort()));
			says("EPROTONOSUPPORT EAFNOSUPPORT EINVAL ok EACCES:denied EINVAL ENOTCONN ENOTTY ENOTCONN "
				+ "EACCES:denied EACCES:denied EDESTADDRREQ EINVAL EOPNOTSUPP EOPNOTSUPP EOPNOTSUPP "
				+ "EINVAL EACCES:denied EACCES:denied ECONNREFUSED:network ok");
		}
	}

	/** bind, listen and accept take connections, as Linux's do; shutdown ends one way and the other goes on. */
	@Test
	void anInternetSocketListensAcceptsAndShutsDown() throws Exception {
		int port = TestInternet.ports();
		boot();
		run("""
			local l = assert(sys.socket("stream", "inet"))
			assert(sys.bind(l, %1$d))
			assert(sys.listen(l))
			sys.thread(function() -- (the other end, this computer's too)
			  local s = assert(sys.socket("stream", "inet"))
			  assert(sys.connect(s, "127.0.0.1", %1$d))
			  assert(sys.write(s, "a question"))
			  assert(sys.shutdown(s))
			  local said = {}
			  repeat said[#said + 1] = assert(sys.read(s)) until said[#said] == ""
			  io.open("/said", "w"):write(table.concat(said)):close()
			  io.open("/late", "w"):close()
			end)
			local ready = sys.poll({[l] = {IN = true}}, 30)[l]
			local c, address, from = assert(sys.accept(l))
			local heard = {}
			repeat heard[#heard + 1] = assert(sys.read(c)) until heard[#heard] == ""
			assert(sys.write(c, "an answer"))
			sys.close(c)
			sys.fcntl(l, "F_SETFL", {O_NONBLOCK = true})
			local _, _, none = sys.accept(l)
			sys.close(l)
			out(tostring(ready.IN), address, math.type(from), table.concat(heard), none)
			while not io.open("/late") do sys.sleep(0.05) end
			""".formatted(port));
		says("true 127.0.0.1 integer a question EAGAIN");
		settle(() -> Files.isRegularFile(root().resolve("said")) && read(root().resolve("said")).equals("an answer"));
	}

	/** The manual's web server, asked by another program for its page, for one it hasn't, and by one who only hangs on. */
	@Test
	void theManualsWebServerAnswersEachVisitorWhileAnotherIsSlow() throws Exception {
		int port = TestInternet.ports();
		boot();
		file("web.lua", example("internet-web"));
		file("log.lua", example("internet-log"));
		type("lua /log.lua /log 2> /logerr &\r");
		untilIdle();
		type("lua /web.lua " + port + " > /dev/null 2> /weberr &\r");
		untilIdle();
		try (Socket slow = visit(port)) {
			assertThat(ask(port, "GET / HTTP/1.1\r\nHost: here\r\n\r\n")).startsWith("HTTP/1.1 200 OK\r\n").contains("<h1>", "Memory free: ");
			assertThat(ask(port, "GET /nosuch HTTP/1.1\r\n\r\n")).startsWith("HTTP/1.1 404 Not Found\r\n").endsWith("nothing here\n");
		}
		settle(() -> read(root().resolve("log")).startsWith("LISTEN " + port + " ok "));
	}

	private static Socket visit(int port) throws Exception {
		return new Socket(InetAddress.getLoopbackAddress(), port);
	}

	/** What the server says to a request, whole, the computer's ticks going on meanwhile. */
	private String ask(int port, String request) throws Exception {
		var answer = new java.util.concurrent.CompletableFuture<String>();
		Thread.ofVirtual().start(() -> {
			try (Socket visitor = visit(port)) {
				visitor.getOutputStream().write(request.getBytes());
				answer.complete(new String(visitor.getInputStream().readAllBytes()));
			} catch (Exception e) {
				answer.completeExceptionally(e);
			}
		});
		settle(answer::isDone);
		return answer.get();
	}

	/** The manual's datagram: a time server asked what time it is, its first answer lost on the way. */
	@Test
	void theManualsTimeQuestionIsAskedAgainWhenItsAnswerIsLost() throws Exception {
		TestInternet.ports();
		try (java.net.DatagramSocket time = new java.net.DatagramSocket(0, InetAddress.getLoopbackAddress())) {
			Thread.ofVirtual().start(() -> {
				try {
					var packet = new java.net.DatagramPacket(new byte[100], 100);
					time.receive(packet); // (never answered)
					packet = new java.net.DatagramPacket(new byte[100], 100);
					time.receive(packet);
					byte[] answer = new byte[48];
					java.nio.ByteBuffer.wrap(answer).putInt(40, (int) (2208988800L + 3600 * 13 + 60 * 7 + 9));
					time.send(new java.net.DatagramPacket(answer, answer.length, packet.getSocketAddress()));
				} catch (java.io.IOException e) {
					// (the test says what didn't come)
				}
			});
			boot();
			file("time.lua", example("internet-udp"));
			type("lua /time.lua 127.0.0.1 " + time.getLocalPort() + " > /out 2> /err; echo $? > /status\r");
			untilFile(root().resolve("status"), "0\n");
			assertThat(read(root().resolve("out"))).isEqualTo("127.0.0.1 says it's 13:07:09 UTC\n");
		}
	}

	/** A port another has is listen's to say; given back as its socket closes, or its program ends. */
	@Test
	void aPortIsGivenBackAsItsSocketCloses() throws Exception {
		int port = TestInternet.ports();
		boot();
		run("""
			local function listening()
			  local s = assert(sys.socket("stream", "inet"))
			  assert(sys.bind(s, %1$d))
			  local ok, _, errno, failure = sys.listen(s)
			  return s, ok and "ok" or errno .. ":" .. failure.reason
			end
			local one, first = listening()
			local two, second = listening()
			sys.close(one)
			local third
			repeat _, third = listening() until third ~= "EADDRINUSE:port_in_use"
			out(first, second, third)
			""".formatted(port));
		says("ok EADDRINUSE:port_in_use ok");
		settle(() -> {
			try (java.net.ServerSocket again = new java.net.ServerSocket(port)) {
				return true;
			} catch (java.io.IOException e) {
				return false;
			}
		});
	}

	/** A listener's descriptor and its connections' at the ioctl level: the card's own methods, accept waiting for one. */
	@Test
	void aListenerIsAFileOfIoctls() throws Exception {
		int port = TestInternet.ports();
		boot();
		run("""
			local l, n = assert(sys.ioctl(card, "listen", %1$d))
			local listening = assert(sys.ioctl(l, "next", "actions"))
			local _, _, unread = sys.read(l)
			sys.fcntl(l, "F_SETFL", {O_NONBLOCK = true})
			local _, _, none = sys.ioctl(l, "accept")
			sys.fcntl(l, "F_SETFL", {})
			local c = assert(sys.ioctl(card, "connect", "127.0.0.1", %1$d))
			local s, address, from = assert(sys.ioctl(l, "accept"))
			assert(sys.ioctl(c, "next", "actions"))
			assert(sys.write(c, "hello"))
			local m = assert(sys.ioctl(c, "shutdown"))
			local shut = assert(sys.ioctl(c, "next", "actions"))
			local heard = {}
			repeat heard[#heard + 1] = assert(sys.read(s)) until heard[#heard] == ""
			out(listening.event, tostring(listening.action == n), unread, none, math.type(s), address, math.type(from), shut.event, tostring(shut.action == m), table.concat(heard))
			""".formatted(port));
		says("listen true EINVAL EAGAIN integer 127.0.0.1 integer shutdown true hello");
	}

	/** Datagrams, by Linux's calls: sendto waits till it's gone or says why not, recvfrom for one, with who sent it. */
	@Test
	void anInternetSocketSendsAndTakesDatagrams() throws Exception {
		int port = TestInternet.ports();
		try (java.net.DatagramSocket peer = new java.net.DatagramSocket(0, InetAddress.getLoopbackAddress())) {
			Thread.ofVirtual().start(() -> {
				try {
					var packet = new java.net.DatagramPacket(new byte[100], 100);
					peer.receive(packet);
					byte[] back = ("re: " + new String(packet.getData(), 0, packet.getLength())).getBytes();
					peer.send(new java.net.DatagramPacket(back, back.length, packet.getSocketAddress()));
					peer.send(new java.net.DatagramPacket(back, 2, packet.getSocketAddress()));
				} catch (java.io.IOException e) {
					// (the test says what didn't come)
				}
			});
			boot();
			run("""
				local function errno(...) local a, _, e, f = ... return a == nil and e .. (f and ":" .. (f.reason or f.why) or "") or "ok" end
				local u = assert(sys.socket("dgram", "inet"))
				local bound = assert(sys.bind(u, %1$d))
				local sent = assert(sys.sendto(u, "hello", "127.0.0.1", %2$d))
				local ready = sys.poll({[u] = {IN = true, OUT = true}}, 30)[u]
				local data, address, from = assert(sys.recvfrom(u))
				local second = assert(sys.read(u))
				local refused = errno(sys.sendto(u, "x", "127.0.0.2", 9))
				local long = errno(sys.sendto(u, ("x"):rep(65508), "127.0.0.1", 9))
				sys.fcntl(u, "F_SETFL", {O_NONBLOCK = true})
				local none = errno(sys.recvfrom(u))
				local now = errno(sys.sendto(u, "x", "127.0.0.2", 9))
				local later
				repeat later = errno(sys.recvfrom(u)) until later ~= "EAGAIN"
				out(tostring(bound == %1$d), sent, tostring(ready.OUT), data, address, tostring(from == %2$d), second, refused, long, none, now, later)
				""".formatted(port, peer.getLocalPort()));
			says("true 5 true re: hello 127.0.0.1 true re EACCES:loopback EMSGSIZE:limit EAGAIN ok EACCES:loopback");
		}
	}

	/** Two threads on one UDP socket, one waiting for what comes, the other sending: neither keeps the other. */
	@Test
	void aThreadSendsDatagramsWhileAnotherWaitsForOne() throws Exception {
		int port = TestInternet.ports();
		boot();
		run("""
			local u = assert(sys.socket("dgram", "inet"))
			assert(sys.bind(u, %1$d))
			local got = {}
			local t = sys.thread(function()
			  while #got < 20 do got[#got + 1] = assert(sys.recvfrom(u)) end
			end)
			for i = 1, 20 do
			  assert(sys.sendto(u, tostring(i), "127.0.0.1", %1$d))
			  while #got < i do sys.sleep(0) end
			end
			sys.join(t)
			out(table.concat(got, ","))
			""".formatted(port));
		says("1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20");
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

	/** The card's events are its log: an item a connection, as it connected or didn't. */
	@Test
	void theCardsLogHasAnItemAConnection() throws Exception {
		var heard = new java.util.concurrent.ConcurrentLinkedQueue<String>();
		try (java.net.ServerSocket server = echo(heard)) {
			boot();
			run("""
				local good = assert(sys.ioctl(card, "connect", "127.0.0.1", %1$d))
				assert(sys.ioctl(good, "next", "actions"))
				local made = sys.ioctl(card, "next")
				local bad = assert(sys.ioctl(card, "connect", "127.0.0.2", %1$d))
				assert(sys.ioctl(bad, "next", "actions"))
				local _, why, errno, failure = sys.ioctl(card, "connect", "127.0.0.1", 25)
				local refused = sys.ioctl(card, "next")
				out(made.event, made.host, made.port, tostring(made.ok), refused.host, tostring(refused.ok), refused.reason, why, errno, failure.reason)
				""".formatted(server.getLocalPort()));
			says("connect 127.0.0.1 " + server.getLocalPort() + " true 127.0.0.2 false loopback denied EINVAL port");
		}
	}

	/** A request that fails says why in its result, at each read of its data, and in its log entry. */
	@Test
	void aRequestsFailureIsItsResultAndItsDatasAnswer() {
		boot();
		run("""
			local page = assert(sys.ioctl(card, "request", "http://127.0.0.2:1/"))
			local ready = next(sys.poll({[page] = {PRI = true}}, 30)) ~= nil
			local result = sys.ioctl(page, "next", "actions")
			local a, why, errno, failure = sys.ioctl(page, "next", "data")
			local b, again = sys.ioctl(page, "next", "data")
			local entry = sys.ioctl(card, "next")
			out(tostring(ready), tostring(result.ok), result.why, result.reason, tostring(a), why, errno, failure.reason, tostring(b), again,
			  entry.event, tostring(entry.ok), entry.reason)
			""");
		says("true false denied loopback nil Permission denied EACCES loopback nil Permission denied request false loopback");
	}

	/** The card taken out while a program waits for a page: the read ends, saying so, never waits for ever. */
	@Test
	void theCardTakenOutEndsAWaitForItsPage() {
		boot();
		run("""
			local page = assert(sys.ioctl(card, "request", URL .. "/late"))
			io.open("/asked", "w"):close()
			local a, why, errno = sys.ioctl(page, "next", "actions")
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
			local status = sys.ioctl(again, "next", "actions").result.status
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
