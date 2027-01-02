package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.device.InternetCard;
import com.payonel.modularcomputers.internet.TestInternet;
import com.payonel.modularcomputers.machine.Motherboard;
import java.net.InetAddress;
import java.nio.file.Files;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Whether a system call waits is its file's setting, as on Linux: it does, unless the file is set
 * {@code O_NONBLOCK}; then it fails with {@code EAGAIN} instead, and a write takes what fits.
 */
@ResourceLock(McosTest.INTERNET_POLICY)
class NonblockMcosTest extends McosHarness {
	@AfterEach
	void internet() {
		TestInternet.restore();
	}

	private void run(String program) {
		file("p.lua", """
			local sys = require("sys")
			local NOW = {O_NONBLOCK = true}
			-- A call's errno, or its answers.
			local function said(...)
			  local a, _, e = ...
			  if a == nil and e then return e end
			  local t = table.pack(...)
			  for i = 1, t.n do t[i] = tostring(t[i]) end
			  return table.concat(t, ",")
			end
			local function out(...)
			  local f = io.open("/out", "w")
			  f:write(table.concat({...}, " "), "\\n")
			  f:close()
			end
			""" + program);
		type("lua /p.lua 2> /err\r");
	}

	private void says(String text) {
		settle(() -> Files.isRegularFile(root().resolve("out")) && read(root().resolve("out")).endsWith("\n")
			|| Files.isRegularFile(root().resolve("err")) && !read(root().resolve("err")).isEmpty());
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("out"))).isEqualTo(text + "\n");
	}

	@Test
	void aFilesFlagsAreReadSetAndSharedByItsDescriptors() {
		boot();
		run("""
			local r, w = sys.pipe()
			local function flag(fd) return tostring(sys.fcntl(fd, "F_GETFL").O_NONBLOCK) end
			local before = flag(r)
			local set = said(sys.fcntl(r, "F_SETFL", NOW))
			local copy = sys.dup(r)
			local shared, other = flag(copy), flag(w)
			local empty = said(sys.read(copy))
			sys.fcntl(copy, "F_SETFL", {})
			local opened = assert(sys.open("/dev/tty", "r", NOW))
			out(before, set, shared, other, empty, flag(r), flag(opened), said(sys.fcntl(r, "F_SETFL")), said(sys.fcntl(r, "F_SETFL", {O_NONBLOK = true})),
			  said(sys.fcntl(r, "F_WHAT")), said(sys.fcntl(60, "F_GETFL")), said(sys.open("/dev/tty", "r", {nope = true})))
			""");
		says("false true true false EAGAIN false true EINVAL EINVAL EINVAL EBADF EINVAL");
	}

	/** A pipe: nothing there is EAGAIN, and a write takes what fits, one of PIPE_BUF or less all of it or none. */
	@Test
	void aPipeThatDoesntWaitTakesWhatFits() {
		boot();
		run("""
			local r, w = sys.pipe()
			sys.fcntl(r, "F_SETFL", NOW)
			sys.fcntl(w, "F_SETFL", NOW)
			local some, none = said(sys.write(w, ("x"):rep(5000))), said(sys.write(w, "y"))
			local read = #sys.read(r, 4000)
			local small = said(sys.write(w, ("y"):rep(4001)))
			local rest = #sys.read(r)
			local empty = said(sys.read(r))
			sys.close(w)
			out(some, none, read, small, rest, empty, tostring(sys.read(r) == ""))
			""");
		says("4096 EAGAIN 4000 EAGAIN 96 EAGAIN true");
	}

	/** What io couldn't write stays in its buffer, in order, for its next flush. */
	@Test
	void ioKeepsWhatAFullFileDidntTake() {
		boot();
		run("""
			local r, w = sys.pipe()
			local pid = sys.spawn("/bin/lua", {"/w.lua"}, {fds = {[1] = w}})
			sys.close(w)
			local got = ""
			while #got < 10000 do got = got .. sys.read(r) end
			local _, how, status = sys.waitpid(pid)
			out(#got, tostring(got == ("0123456789"):rep(1000)), how, status)
			""");
		file("w.lua", """
			local sys = require("sys")
			sys.fcntl(1, "F_SETFL", {O_NONBLOCK = true})
			io.stdout:setvbuf("full")
			local _, _, errno = io.write(("0123456789"):rep(1000))
			while errno == "EAGAIN" do
			  sys.poll({[1] = {OUT = true}})
			  _, _, errno = io.stdout:flush()
			end
			""");
		says("10000 true exited 0");
	}

	/** A raw terminal gives what's typed so far, and the shell gets its terminal back waiting, as bash sees to. */
	@Test
	void aTerminalThatDoesntWaitGivesWhatsTypedAndTheShellGoesOn() {
		boot();
		run("""
			local saved = sys.ioctl(0, "TCGETS")
			local raw = sys.ioctl(0, "TCGETS")
			raw.icanon, raw.echo, raw.vmin = false, false, 5
			sys.ioctl(0, "TCSETS", raw)
			sys.fcntl(0, "F_SETFL", NOW)
			local none = said(sys.read(0))
			io.open("/ready", "w"):close()
			sys.poll({[0] = {IN = true}})
			local some
			repeat
			  some = sys.read(0)
			until some
			sys.ioctl(0, "TCSETS", saved)
			out(none, some)
			""");
		settle(() -> Files.isRegularFile(root().resolve("ready")));
		type("k");
		says("EAGAIN k");
		untilIdle();
		type("echo on > /after\r");
		untilFile(root().resolve("after"), "on\n");
	}

	/** Sockets: accept and the reads say EAGAIN; a connect to this computer's own card is done at once (one that isn't: TcpMcosTest). */
	@Test
	void socketsThatDontWaitSayEagain() {
		devices.put(Motherboard.exp(0), networkCard(new Object(), UUID.randomUUID()));
		boot();
		run("""
			local me = sys.ioctl(assert(sys.open("/dev/network0")), "address")
			local u = assert(sys.socket("dgram"))
			sys.fcntl(u, "F_SETFL", NOW)
			assert(sys.bind(u, 7))
			local none = said(sys.recvfrom(u))
			assert(sys.sendto(u, "hi", me, 7))
			local some = sys.recvfrom(u)
			local l, c = assert(sys.socket("stream")), assert(sys.socket("stream"))
			sys.fcntl(l, "F_SETFL", NOW)
			sys.fcntl(c, "F_SETFL", NOW)
			assert(sys.bind(l, 80))
			assert(sys.listen(l))
			local nobody = said(sys.accept(l))
			local first, again = said(sys.connect(c, me, 80)), said(sys.connect(c, me, 80))
			local a = assert(sys.accept(l))
			local inherited = tostring(sys.fcntl(a, "F_GETFL").O_NONBLOCK)
			local quiet = said(sys.read(c))
			sys.write(a, "yo")
			sys.poll({[c] = {IN = true}})
			local data = sys.read(c)
			local r = assert(sys.socket("stream"))
			sys.fcntl(r, "F_SETFL", NOW)
			local refused = said(sys.connect(r, me, 9))
			sys.fcntl(r, "F_SETFL", {})
			local another = said(sys.connect(r, me, 80))
			out(none, some, nobody, first, again, inherited, quiet, data, refused, another)
			""");
		says("EAGAIN hi EAGAIN true EISCONN false EAGAIN yo ECONNREFUSED true");
	}

	@Test
	void anInternetSocketThatDoesntWaitConnectsByItself() throws Exception {
		java.util.concurrent.Semaphore connects = new java.util.concurrent.Semaphore(0); // (each goes on once its program knows it's going)
		InternetCard card = new InternetCard(host -> {
			connects.acquireUninterruptibly();
			return java.util.List.of(InetAddress.getByName(host));
		});
		TestInternet.local();
		devices.put(Motherboard.exp(0), card);
		ticks.add(card::tick);
		int closed;
		try (java.net.ServerSocket gone = new java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
			closed = gone.getLocalPort();
		}
		try (java.net.ServerSocket server = new java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
			boot();
			run("""
				local s = assert(sys.socket("stream", "inet"))
				sys.fcntl(s, "F_SETFL", NOW)
				local function told(path) io.open(path, "w"):close() end
				local first = said(sys.connect(s, "127.0.0.1", %1$d))
				told("/first")
				assert(sys.poll({[s] = {OUT = true}})[s].OUT)
				local done, over = said(sys.connect(s, "127.0.0.1", %1$d)), said(sys.connect(s, "127.0.0.1", %1$d))
				local quiet = said(sys.read(s))
				local took = 0
				repeat
				  local n, _, errno = sys.write(s, ("x"):rep(100000))
				  took = took + (n or 0)
				until errno == "EAGAIN"
				local r = assert(sys.socket("stream", "inet"))
				sys.fcntl(r, "F_SETFL", NOW)
				local going = said(sys.connect(r, "127.0.0.1", %2$d))
				told("/going")
				local state = sys.poll({[r] = {OUT = true}})[r]
				out(first, done, over, quiet, tostring(took > 0), going, tostring(state.ERR), said(sys.connect(r, "127.0.0.1", %2$d)))
				""".formatted(server.getLocalPort(), closed));
			for (String told : java.util.List.of("first", "going")) {
				settle(() -> Files.exists(root().resolve(told)) || Files.exists(root().resolve("out")));
				connects.release();
			}
			says("EINPROGRESS true EISCONN EAGAIN true EINPROGRESS true ECONNREFUSED");
		}
	}
}
