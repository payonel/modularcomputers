package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.device.NetworkCard;
import com.payonel.modularcomputers.device.RingDepths;
import com.payonel.modularcomputers.machine.Motherboard;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * mcos's TCP over cards that never lose a frame: what a card took arrives, so nothing is sent again;
 * only what a card refused is (busy: flow control). Its peer is played by the test on a card of its
 * own ({@link Peer}), so each segment that comes is seen. Not concurrent: one test shrinks the
 * network cards' rings, a setting every card reads.
 */
class TcpMcosTest extends McosHarness {
	private static final int TCP = 6;
	private static final int SYN = 1, ACK = 2, FIN = 4, RST = 8;
	/** What mcos's TCP holds received and unread (its window), and so what this peer says it has. */
	private static final int WINDOW = 8192;
	/** Ticks past the old 8 seconds with no progress after which a connection was reset (GIVE_UP_TICKS, 160). */
	private static final int PAST_THE_OLD_GIVE_UP = 300;
	/** How deep the cards' rings are when a test fills one: a few frames. */
	private static final int SHALLOW_RING = 2;
	/** Ticks past the old retransmission time (RTO_TICKS, 20), what a card took and wasn't acknowledged then sent again. */
	private static final int PAST_THE_OLD_RTO = 80;

	private final Object world = new Object();
	private final UUID mine = UUID.randomUUID();

	@AfterEach
	void ringsAsTheyWere() {
		RingDepths.configure(new RingDepths.Depths(com.payonel.modularcomputers.config.Defaults.Device.RingDepth.ALL, Map.of()));
	}

	private static Arguments args(Object... values) {
		return new Arguments(java.util.Arrays.asList(values));
	}

	/**
	 * A TCP peer played by the test on a card of its own, listening on a port: it takes the segments
	 * that come in order and within its room, records each data segment's sequence number, and answers
	 * as told: acknowledging or not, reading what it took or not (its room, its window).
	 */
	private final class Peer {
		final NetworkCard card = networkCard(world, UUID.randomUUID());
		final int port;
		/** Each data segment that came: its sequence number and length. */
		final List<long[]> segments = new ArrayList<>();
		final StringBuilder got = new StringBuilder();
		String client;
		int clientPort;
		long sndNxt = 1000, rcvNxt;
		/** What it took and hasn't read: its window is what's left of WINDOW. */
		int unread;
		boolean acking = true, reading = true, reset, finRcvd, finished;
		/** Whether it takes the frames its card holds (its kernel reading them). */
		boolean draining = true;
		/** Whether an answer is owed: the client's card was busy when it was sent. */
		boolean owed;
		/** The tick the first data segment came. */
		long firstData = -1;

		Peer(int port) {
			this.port = port;
			card.power().supply(this); // (a card on a running computer's bus elsewhere)
			card.accepting(true);
			ticks.add(this::tick);
		}

		void tick() {
			if (owed) {
				answer(); // (the client's card was busy: again, as it is now)
			}
			if (!draining) {
				return;
			}
			Object frame;
			while ((frame = com.payonel.modularcomputers.machine.Reads.raw(card, "data")) != null) {
				heard((Map<?, ?>) frame);
			}
		}

		private void heard(Map<?, ?> frame) {
			String d = (String) frame.get("data");
			if (d.charAt(0) != TCP) {
				return;
			}
			int sport = u16(d, 1);
			int flags = d.charAt(5);
			long seq = u32(d, 6);
			String payload = d.substring(16);
			if ((flags & RST) != 0) {
				reset = true;
				return;
			}
			if ((flags & SYN) != 0) {
				client = (String) frame.get("from");
				clientPort = sport;
				rcvNxt = seq + 1;
				assertThat(send(SYN | ACK)).as("its SYN|ACK taken").isTrue();
				sndNxt++;
				return;
			}
			if (!payload.isEmpty()) {
				segments.add(new long[] {seq, payload.length()});
				if (firstData < 0) {
					firstData = machine.uptime();
				}
				if (seq == rcvNxt && unread + payload.length() <= WINDOW) {
					got.append(payload);
					rcvNxt += payload.length();
					unread = reading ? 0 : unread + payload.length();
				}
			}
			boolean fin = (flags & FIN) != 0 && seq + payload.length() == rcvNxt;
			if (fin) {
				rcvNxt++;
				finRcvd = true;
			}
			if ((fin || !payload.isEmpty()) && acking) {
				answer();
			}
		}

		/** It acknowledges all it took, and once the client's FIN came, ends its own side too (it has nothing to send). */
		void answer() {
			if (finRcvd && !finished) {
				owed = !send(FIN | ACK);
				if (!owed) {
					sndNxt++;
					finished = true;
				}
			} else {
				owed = !send(ACK);
			}
		}

		/** A segment to the client, acknowledging all it took, with its room: whether its card took it (else it's busy). */
		boolean send(int flags) {
			String frame = "" + (char) TCP + u16(port) + u16(clientPort) + (char) flags + u32(sndNxt) + u32(rcvNxt) + u16(WINDOW - unread);
			Result sent = card.send(args(client, frame));
			assertThat(sent.failed() ? sent.failure().why() : "").as("taken, or the client's card busy").isIn("", "limit");
			return !sent.failed();
		}

		/** It reads all it holds, and says so (its window opens). */
		void read() {
			reading = true;
			unread = 0;
			answer();
		}

		/** Whether a sequence number came twice: something the card took sent again. */
		boolean sentAgain() {
			return segments.stream().map(s -> s[0]).distinct().count() != segments.size();
		}
	}

	private static int u16(String s, int at) {
		return s.charAt(at) << 8 | s.charAt(at + 1);
	}

	private static long u32(String s, int at) {
		return (long) u16(s, at) << 16 | u16(s, at + 2);
	}

	private static String u16(int n) {
		return "" + (char) (n >> 8 & 0xff) + (char) (n & 0xff);
	}

	private static String u32(long n) {
		return u16((int) (n >> 16 & 0xffff)) + u16((int) (n & 0xffff));
	}

	private void until(long tick) {
		settle(() -> machine.uptime() >= tick);
	}

	@Test
	void connectingToAnOffCardListeningForWakeReturnsHostUnreachable() {
		devices.put(Motherboard.exp(0), networkCard(world, mine));
		NetworkCard off = networkCard(world, UUID.randomUUID());
		off.setWake(args("please wake up"));
		file("c.lua", """
			local sys = require("sys")
			local s = assert(sys.socket("stream"))
			local _, _, errno = sys.connect(s, arg[1], 7)
			print(errno)
			""");
		boot();
		type("lua /c.lua " + off.address() + " > /result 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("result")).trim()).isEqualTo("EHOSTUNREACH");
	}

	/** A connect that doesn't wait goes on by itself: EALREADY till it's open or has failed, which poll says and connect says once. */
	@Test
	void aConnectThatDoesntWaitGoesOnByItself() {
		devices.put(Motherboard.exp(0), networkCard(world, mine));
		Peer peer = new Peer(7);
		peer.draining = false; // (its kernel isn't reading yet: no answer)
		file("c.lua", """
			local sys = require("sys")
			local function errno(...)
			  local ok, _, e = ...
			  return ok and "true" or e
			end
			local s = assert(sys.socket("stream"))
			sys.fcntl(s, "F_SETFL", {O_NONBLOCK = true})
			local first = errno(sys.connect(s, arg[1], 7))
			local again, read, write = errno(sys.connect(s, arg[1], 7)), errno(sys.read(s)), errno(sys.write(s, "x"))
			local quiet = next(sys.poll({[s] = {IN = true, OUT = true}}, 0)) == nil
			io.open("/trying", "w"):close()
			local ready = sys.poll({[s] = {OUT = true}})[s].OUT
			local done, over = errno(sys.connect(s, arg[1], 7)), errno(sys.connect(s, arg[1], 7))
			local r = assert(sys.socket("stream"))
			sys.fcntl(r, "F_SETFL", {O_NONBLOCK = true})
			local nobody = errno(sys.connect(r, "nobody", 7))
			local state = sys.poll({[r] = {OUT = true}})[r]
			local out = io.open("/result", "w")
			out:write(table.concat({first, again, read, write, tostring(quiet), tostring(ready), done, over, nobody, tostring(state.ERR),
			  errno(sys.connect(r, "nobody", 7)), errno(sys.connect(r, "nobody", 7))}, " "))
			out:close()
			""");
		boot();
		type("lua /c.lua " + peer.card.address() + " 2> /err; touch /done\r");
		settle(() -> java.nio.file.Files.isRegularFile(root().resolve("trying")));
		server.add(() -> peer.draining = true);
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("result"))).isEqualTo(
			"EINPROGRESS EALREADY EAGAIN EAGAIN true true true EISCONN EINPROGRESS true EHOSTUNREACH EINPROGRESS");
	}

	/** A peer whose card goes away mid-connection ends it at once, as its card's refusal says: no route to the host. */
	@Test
	void aPeerWhoseCardGoesAwayEndsTheConnectionAtOnce() {
		devices.put(Motherboard.exp(0), networkCard(world, mine));
		Peer peer = new Peer(7);
		file("c.lua", """
			local sys = require("sys")
			local s = assert(sys.socket("stream"))
			assert(sys.connect(s, arg[1], 7))
			assert(sys.write(s, "hello"))
			while not io.open("/gone") do sys.sleep(0.05) end
			sys.write(s, "more") -- (taken into its buffer: its segment, refused, ends the connection)
			local _, _, errno = sys.read(s)
			local out = io.open("/result", "w")
			out:write(tostring(errno))
			out:close()
			""");
		boot();
		type("lua /c.lua " + peer.card.address() + " 2> /err; touch /done\r");
		settle(() -> peer.got.toString().equals("hello"));
		peer.card.place(world, BlockPos.ZERO, -100); // (it hasn't said where it is for a long time: gone)
		file("gone", "");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("result"))).as("ended by its card's refusal, not after a time").isEqualTo("EHOSTUNREACH");
		assertThat(peer.got.toString()).isEqualTo("hello");
	}

	/**
	 * A socket its program closed takes nothing more: what comes for it, or what it left unread, is
	 * answered RST, as Linux's TCP does, so the peer hears nobody will read it and never waits for ever.
	 */
	@Test
	void whatNobodyWillReadIsAnsweredReset() {
		devices.put(Motherboard.exp(0), networkCard(world, mine));
		file("c.lua", """
			local sys = require("sys")
			sys.signal("SIGPIPE", "ignore")
			local l = assert(sys.socket("stream"))
			assert(sys.bind(l, 7))
			assert(sys.listen(l))
			local function pair()
			  local s = assert(sys.socket("stream"))
			  assert(sys.connect(s, arg[1], 7))
			  return s, (assert(sys.accept(l)))
			end
			local out = io.open("/result", "w")
			-- data after its close: the peer's write fails
			local s, c = pair()
			sys.close(c)
			local wrote, why, errno = 0
			repeat
			  local n
			  n, why, errno = sys.write(s, string.rep("x", 4096))
			  wrote = wrote + (n or 0)
			until not n or wrote > 100000
			out:write(tostring(errno), " ")
			-- closed with data unread: the peer's read says so, not a clean end
			s, c = pair()
			assert(sys.write(s, "hello"))
			while not sys.poll({[c] = {IN = true}}, 1)[c] do end
			sys.close(c)
			local _
			_, _, errno = sys.read(s)
			out:write(tostring(errno), " ")
			-- closed with all of it read: a clean end
			s, c = pair()
			assert(sys.write(s, "hello"))
			assert(sys.read(c) == "hello")
			sys.close(c)
			out:write(tostring(sys.read(s) == ""))
			out:close()
			""");
		boot();
		type("lua /c.lua " + mine + " 2> /err; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("result"))).isEqualTo("EPIPE ECONNRESET true");
	}

	/** A peer that stops reading closes its window, and the sender waits, however long: no reset, nothing sent past it. */
	@Test
	void aPeerThatStopsReadingHoldsTheSenderWaitingWithNoReset() {
		devices.put(Motherboard.exp(0), networkCard(world, mine));
		Peer peer = new Peer(7);
		peer.reading = false;
		file("c.lua", """
			local sys = require("sys")
			local s = assert(sys.socket("stream"))
			assert(sys.connect(s, arg[1], 7))
			local n, _, errno = sys.write(s, string.rep("0123456789", 2000))
			local out = io.open("/result", "w")
			out:write(tostring(n), " ", tostring(errno))
			out:close()
			sys.close(s)
			""");
		boot();
		type("lua /c.lua " + peer.card.address() + " 2> /err; touch /done\r");
		settle(() -> peer.unread == WINDOW); // (its window closed: it said so with its last acknowledgement)
		int segments = peer.segments.size();
		until(machine.uptime() + PAST_THE_OLD_GIVE_UP);
		assertThat(peer.reset).as("no reset").isFalse();
		assertThat(root().resolve("result")).as("the write still waits").doesNotExist();
		assertThat(peer.segments).as("nothing sent past its window (no probes)").hasSize(segments);
		server.add(peer::read);
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("result"))).isEqualTo("20000 nil");
		assertThat(peer.got.toString()).isEqualTo("0123456789".repeat(2000));
		assertThat(peer.reset).isFalse();
	}

	/** What the other card took is never sent again, however long its acknowledgement takes. */
	@Test
	void noFrameTheOtherCardTookIsSentAgain() {
		devices.put(Motherboard.exp(0), networkCard(world, mine));
		Peer peer = new Peer(7);
		peer.acking = false;
		file("c.lua", """
			local sys = require("sys")
			local s = assert(sys.socket("stream"))
			assert(sys.connect(s, arg[1], 7))
			assert(sys.write(s, string.rep("0123456789", 600)) == 6000)
			assert(sys.shutdown(s))
			local d, _, errno = sys.read(s)
			local out = io.open("/result", "w")
			out:write(string.format("%q %s", d, tostring(errno)))
			out:close()
			""");
		boot();
		type("lua /c.lua " + peer.card.address() + " 2> /err; touch /done\r");
		settle(() -> peer.got.length() == 6000); // (all of it taken: its window is the peer's room)
		until(peer.firstData + PAST_THE_OLD_RTO);
		assertThat(peer.sentAgain()).as("nothing it took came again").isFalse();
		peer.acking = true;
		server.add(peer::answer);
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("result"))).as("its end, after the peer's FIN").isEqualTo("\"\" nil");
		assertThat(peer.finished).isTrue();
		assertThat(peer.sentAgain()).as("nothing it took came again").isFalse();
		assertThat(peer.got.toString()).isEqualTo("0123456789".repeat(600));
		assertThat(peer.segments.stream().mapToLong(s -> s[1]).sum()).as("each byte sent once").isEqualTo(6000);
	}

	/**
	 * A segment the other card refused as busy (its ring full: flow control) is tried again, from
	 * where it was: the stream comes whole and in order, each byte once.
	 */
	@Test
	void aSegmentRefusedBusyIsTriedAgainInItsPlace() {
		RingDepths.configure(new RingDepths.Depths(com.payonel.modularcomputers.config.Defaults.Device.RingDepth.ALL, Map.of(DeviceType.NETWORK, SHALLOW_RING)));
		var card = networkCard(world, mine);
		devices.put(Motherboard.exp(0), card);
		Peer peer = new Peer(7);
		int[] busy = {0};
		ticks.add(() -> { // (its card's log, read as it goes: the sends refused busy)
			Object entry;
			while ((entry = com.payonel.modularcomputers.machine.Reads.event(card)) != null) {
				if ("send".equals(((Map<?, ?>) entry).get("event")) && "limit".equals(((Map<?, ?>) entry).get("why"))) {
					busy[0]++;
				}
			}
		});
		String data = "0123456789".repeat(3000);
		file("c.lua", """
			local sys = require("sys")
			local s = assert(sys.socket("stream"))
			assert(sys.connect(s, arg[1], 7))
			local n, _, errno = sys.write(s, string.rep("0123456789", 3000))
			assert(sys.shutdown(s))
			local d = sys.read(s)
			local out = io.open("/result", "w")
			out:write(tostring(n), " ", tostring(errno), " ", string.format("%q", d))
			out:close()
			""");
		boot();
		type("lua /c.lua " + peer.card.address() + " 2> /err; touch /done\r");
		settle(() -> peer.firstData >= 0);
		peer.draining = false; // (its kernel doesn't read its card: its ring fills, and refuses)
		settle(() -> busy[0] >= SHALLOW_RING);
		peer.draining = true;
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("result"))).isEqualTo("30000 nil \"\"");
		assertThat(peer.got.toString()).as("whole, in order").isEqualTo(data);
		assertThat(peer.sentAgain()).as("each taken once").isFalse();
		long next = peer.segments.get(0)[0];
		for (long[] segment : peer.segments) {
			assertThat(segment[0]).as("each segment where the last ended").isEqualTo(next);
			next = segment[0] + segment[1];
		}
	}
}
