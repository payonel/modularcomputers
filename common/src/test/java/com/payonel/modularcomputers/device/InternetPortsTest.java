package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.config.ModConfig;
import com.payonel.modularcomputers.internet.InternetPolicy;
import com.payonel.modularcomputers.internet.TestInternet;
import com.payonel.modularcomputers.internet.UdpPort;
import com.payonel.modularcomputers.machine.Reads;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.MemoryAccount;
import com.payonel.modularcomputers.runtime.Result;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

/** The internet card's ports: connections other computers open to one, and datagrams both ways. */
@ResourceLock("InternetCard.policy")
class InternetPortsTest {
	/** How long anything on the loopback may take, in milliseconds. */
	private static final int ENDS_WITHIN = 20_000;
	private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();
	private final InternetCard card = new InternetCard();
	private int port;

	@BeforeEach
	void start() throws IOException {
		TestInternet.local();
		port = TestInternet.ports();
		card.accepting(true);
	}

	@AfterEach
	void stop() {
		card.accepting(false);
		TestInternet.restore();
	}

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	private static DeviceQueue queue(InternetHandle handle, String name) {
		return handle.queues().stream().filter(one -> one.name().equals(name)).findFirst().orElseThrow();
	}

	private void until(BooleanSupplier done, String what) {
		long deadline = System.currentTimeMillis() + ENDS_WITHIN;
		while (!done.getAsBoolean()) {
			card.tick();
			assertThat(System.currentTimeMillis()).as(what).isLessThan(deadline);
			Thread.onSpinWait();
		}
	}

	/** The next item of its queue, waited for. */
	@SuppressWarnings("unchecked")
	private Map<String, Object> next(InternetHandle handle, String queue) {
		until(() -> queue(handle, queue).ready(), "its " + queue);
		return (Map<String, Object>) queue(handle, queue).read(Long.MAX_VALUE).first();
	}

	private String data(InternetConnection connection, int bytes) {
		StringBuilder came = new StringBuilder();
		until(() -> {
			if (queue(connection, "data").read(Long.MAX_VALUE).first() instanceof String piece) {
				came.append(piece);
			}
			return came.length() >= bytes;
		}, bytes + " bytes");
		return came.toString();
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> entry() {
		until(() -> Reads.waiting(card), "its log's entry");
		return (Map<String, Object>) Reads.event(card);
	}

	private InternetListener listener() {
		Result result = card.listen(args((long) port));
		assertThat(result.failure()).isNull();
		InternetListener listener = (InternetListener) result.first();
		assertThat(next(listener, "actions")).containsEntry("event", "listen").containsEntry("ok", true).containsOnlyKeys("seq", "event", "action", "ok");
		return listener;
	}

	/** The next to connect, waited for: what accept answers. */
	private List<Object> accept(InternetListener listener) {
		List<Object> answer = new ArrayList<>();
		until(() -> {
			Result result = listener.accept(args());
			assertThat(result.failure()).isNull();
			answer.addAll(result.values());
			answer.removeIf(java.util.Objects::isNull);
			return !answer.isEmpty();
		}, "a connection");
		return answer;
	}

	@Test
	void whoConnectsWaitsTillItsAcceptedAndIsThenAConnectionAsAny() throws Exception {
		InternetListener listener = listener();
		assertThat(entry()).containsEntry("event", "listen").containsEntry("ok", true).containsEntry("port", (long) port).containsKey("result");
		assertThat(listener.accept(args()).first()).as("nobody yet").isNull();
		try (Socket peer = new Socket(LOOPBACK, port)) {
			peer.setSoTimeout(ENDS_WITHIN);
			assertThat(next(listener, "events")).containsEntry("event", "connection").containsEntry("waiting", 1L);
			List<Object> accepted = accept(listener);
			InternetConnection connection = (InternetConnection) accepted.getFirst();
			assertThat(accepted.subList(1, 3)).containsExactly("127.0.0.1", (long) peer.getLocalPort());
			assertThat(listener.accept(args()).first()).as("taken").isNull();
			assertThat(queue(connection, "actions").ready()).as("connected already: nothing to say").isFalse();
			assertThat(connection.write(args("hello")).first()).as("at once").isEqualTo(5L);
			assertThat(new String(peer.getInputStream().readNBytes(5))).isEqualTo("hello");
			peer.getOutputStream().write("back".getBytes());
			assertThat(data(connection, 4)).isEqualTo("back");
			Object number = connection.close(args()).first();
			assertThat(next(connection, "actions")).containsEntry("event", "close").containsEntry("action", number).containsEntry("ok", true);
			assertThat(connection.isOpen()).isFalse();
			assertThat(peer.getInputStream().read()).as("its end").isEqualTo(-1);
		}
		Object number = listener.close(args()).first();
		assertThat(next(listener, "actions")).containsEntry("event", "close").containsEntry("action", number);
		until(() -> {
			try (ServerSocket again = new ServerSocket(port)) {
				return true;
			} catch (IOException e) {
				return false; // (its thread is letting go of it)
			}
		}, "the port given back");
		assertThat(Reads.waiting(card)).as("who was accepted isn't in the log: the program knows").isFalse();
	}

	/** At most so many wait; one more is turned away, and those waiting as the port closes are too. */
	@Test
	void moreThanTheBacklogAreTurnedAway() throws Exception {
		Properties few = new Properties();
		few.setProperty(ModConfig.INTERNET_LISTEN_BACKLOG.key(), "2");
		ModConfig.apply(few);
		InternetListener listener = listener();
		try (Socket one = new Socket(LOOPBACK, port)) {
			assertThat(next(listener, "events")).containsEntry("waiting", 1L);
			try (Socket two = new Socket(LOOPBACK, port)) {
				assertThat(next(listener, "events")).containsEntry("waiting", 2L);
				try (Socket three = new Socket(LOOPBACK, port)) {
					three.setSoTimeout(ENDS_WITHIN);
					assertThat(ended(three)).as("turned away").isTrue();
				}
				assertThat(accept(listener).get(2)).as("the longest first").isEqualTo((long) one.getLocalPort());
				listener.close(args());
				two.setSoTimeout(ENDS_WITHIN);
				assertThat(ended(two)).as("the port closed").isTrue();
			}
		}
	}

	private static boolean ended(Socket socket) {
		try {
			return socket.getInputStream().read() < 0;
		} catch (java.net.SocketTimeoutException e) {
			return false;
		} catch (IOException e) {
			return true; // (reset)
		}
	}

	@Test
	void aPortAnotherHasIsInUse() throws Exception {
		try (ServerSocket other = new ServerSocket(port)) {
			InternetListener listener = (InternetListener) card.listen(args((long) port)).first();
			assertThat(next(listener, "actions")).containsEntry("event", "listen").containsEntry("ok", false).containsEntry("why", "network")
				.containsEntry("reason", "port_in_use").containsEntry("message", "port in use").containsKey("call");
			assertThat(entry()).containsEntry("event", "listen").containsEntry("ok", false).containsEntry("reason", "port_in_use").containsEntry("port", (long) port);
			assertThat(listener.accept(args()).failure().get("reason")).isEqualTo("port_in_use");
			listener.close(args());
			assertThat(next(listener, "actions")).containsEntry("event", "close").containsEntry("ok", true);
		}
		InternetUdp first = (InternetUdp) card.openUdp(args((long) port)).first();
		assertThat(next(first, "actions")).containsEntry("ok", true).containsEntry("result", Map.of("port", (long) port));
		InternetUdp second = (InternetUdp) card.openUdp(args((long) port)).first();
		assertThat(next(second, "actions")).containsEntry("event", "openUdp").containsEntry("ok", false).containsEntry("reason", "port_in_use");
		assertThat(second.send(args("127.0.0.1", 9L, "x")).failure().get("reason")).isEqualTo("port_in_use");
		second.close(args());
		assertThat(next(second, "actions")).containsEntry("event", "close").containsEntry("ok", true);
	}

	@Test
	void theServersPortsAreItsSettingsToGive() {
		assertThat(card.listen(args((long) port + 1)).failure().table()).isEqualTo(Map.of("why", "denied", "reason", "port", "value", String.valueOf(port + 1)));
		assertThat(card.openUdp(args((long) port + 1)).failure().table()).isEqualTo(Map.of("why", "denied", "reason", "port", "value", String.valueOf(port + 1)));
		assertThat(card.listen(args(0L)).failure().table()).isEqualTo(Map.of("why", "bad_argument", "argument", 1L, "value", 0L, "expected", "port"));
		assertThat(card.openUdp(args(65536L)).failure().why()).isEqualTo("bad_argument");
		InternetCard.policyFrom(() -> InternetPolicy.DEFAULT);
		assertThat(card.listen(args(25600L)).failure().table()).as("off by default").isEqualTo(Map.of("why", "denied", "reason", "disabled", "value", "listen"));
		assertThat(card.openUdp(args()).failure().table()).isEqualTo(Map.of("why", "denied", "reason", "disabled", "value", "openUdp"));
		InternetCard.policyFrom(() -> new InternetPolicy(false, List.of(), List.of()).withPorts(true, true, "25600"));
		assertThat(card.listen(args(25600L)).failure().table()).isEqualTo(Map.of("why", "denied", "reason", "disabled", "value", ""));
	}

	/** What it says goes, then its end; what the other end still sends comes. */
	@Test
	void aShutdownSendsItsEndAfterWhatWasWrittenAndStillReads() throws Exception {
		try (ServerSocket server = new ServerSocket(0, 5, LOOPBACK)) {
			InternetConnection connection = (InternetConnection) card.connect(args("127.0.0.1", (long) server.getLocalPort())).first();
			try (Socket peer = server.accept()) {
				next(connection, "actions");
				connection.write(args("a question"));
				Object number = connection.shutdown(args()).first();
				assertThat(connection.write(args("x")).failure().table()).isEqualTo(Map.of("why", "bad_state", "of", "output", "value", "", "expected", "open"));
				assertThat(connection.shutdown(args()).failure().get("of")).isEqualTo("output");
				assertThat(new String(peer.getInputStream().readAllBytes())).as("all of it, then the end").isEqualTo("a question");
				assertThat(next(connection, "actions")).containsEntry("event", "shutdown").containsEntry("action", number).containsEntry("ok", true);
				peer.getOutputStream().write("its answer".getBytes());
				peer.shutdownOutput();
				assertThat(data(connection, 10)).isEqualTo("its answer");
				connection.close(args());
				assertThat(next(connection, "actions")).containsEntry("event", "close").containsEntry("ok", true);
			}
		}
	}

	/** One that breaks before its end has gone says so, and its close still ends it. */
	@Test
	void aShutdownThatCantGoSaysWhy() throws Exception {
		try (ServerSocket server = new ServerSocket()) {
			server.setReceiveBufferSize(4096); // (soon full)
			server.bind(new java.net.InetSocketAddress(LOOPBACK, 0));
			InternetConnection connecting = (InternetConnection) card.connect(args("127.0.0.1", (long) server.getLocalPort(), true)).first(); // (TLS, which this end never answers: it stays connecting)
			assertThat(connecting.shutdown(args()).failure().table()).as("connecting").isEqualTo(Map.of("why", "bad_state", "of", "connection", "value", "", "expected", "connected"));
			server.accept().close();
			assertThat(next(connecting, "actions")).containsEntry("event", "connect").containsEntry("ok", false);
			connecting.close(args());
			InternetConnection connection = (InternetConnection) card.connect(args("127.0.0.1", (long) server.getLocalPort())).first();
			try (Socket peer = server.accept()) {
				next(connection, "actions");
				String piece = "x".repeat(64 * 1024);
				long quiet = System.nanoTime();
				while (System.nanoTime() - quiet < 400_000_000L) { // (till both ends' hosts are full)
					if ((Long) connection.write(args(piece)).first() > 0) {
						quiet = System.nanoTime();
					}
					Thread.onSpinWait();
				}
				Object number = connection.shutdown(args()).first();
				peer.setSoLinger(true, 0);
				peer.close();
				assertThat(next(connection, "actions")).containsEntry("event", "shutdown").containsEntry("action", number).containsEntry("ok", false)
					.containsEntry("reason", "connection_lost").containsKey("call");
			}
			connection.close(args());
			assertThat(next(connection, "actions")).containsEntry("event", "close").containsEntry("ok", true);
			assertThat(connection.isOpen()).isFalse();
		}
	}

	private InternetUdp udp(Object... values) {
		Result result = card.openUdp(args(values));
		assertThat(result.failure()).isNull();
		return (InternetUdp) result.first();
	}

	@Test
	void datagramsGoAndComeEachWithWhoItsFrom() throws Exception {
		InternetUdp udp = udp();
		Map<String, Object> opened = next(udp, "actions");
		assertThat(opened).containsEntry("event", "openUdp").containsEntry("ok", true);
		long mine = (Long) ((Map<?, ?>) opened.get("result")).get("port");
		assertThat(entry()).containsEntry("event", "openUdp").containsEntry("port", mine);
		try (DatagramSocket peer = new DatagramSocket(0, LOOPBACK)) {
			peer.setSoTimeout(ENDS_WITHIN);
			Object number = udp.send(args("127.0.0.1", (long) peer.getLocalPort(), "ping\u00ff")).first();
			assertThat(next(udp, "actions")).containsEntry("event", "send").containsEntry("action", number).containsEntry("ok", true);
			DatagramPacket packet = new DatagramPacket(new byte[100], 100);
			peer.receive(packet);
			assertThat(new String(packet.getData(), 0, packet.getLength(), java.nio.charset.StandardCharsets.ISO_8859_1)).isEqualTo("ping\u00ff");
			assertThat((long) packet.getPort()).isEqualTo(mine);
			peer.send(new DatagramPacket("pong".getBytes(), 4, packet.getSocketAddress()));
			peer.send(new DatagramPacket(new byte[0], 0, packet.getSocketAddress()));
			assertThat(next(udp, "data")).containsEntry("event", "datagram").containsEntry("address", "127.0.0.1").containsEntry("port", (long) peer.getLocalPort())
				.containsEntry("data", "pong").containsOnlyKeys("seq", "event", "address", "port", "data");
			assertThat(next(udp, "data")).as("an empty one is one").containsEntry("data", "");
			assertThat(queue(udp, "data").read(1).first()).isNull();
			udp.send(args("127.0.0.1", (long) peer.getLocalPort(), "last"));
			Object close = udp.close(args()).first();
			assertThat(next(udp, "actions")).as("what it was given goes first").containsEntry("event", "send").containsEntry("ok", true);
			assertThat(next(udp, "actions")).containsEntry("event", "close").containsEntry("action", close).containsEntry("ok", true);
			peer.receive(packet);
			assertThat(new String(packet.getData(), 0, packet.getLength())).isEqualTo("last");
		}
	}

	/** Where it sends is judged as where it connects; but whoever wrote to it can be answered. */
	@Test
	void aDatagramGoesWhereAConnectionMayOrBackToWhoWrote() throws Exception {
		InternetCard.policyFrom(() -> InternetPolicy.DEFAULT.withPorts(false, true, ""));
		InternetUdp udp = udp();
		long mine = (Long) ((Map<?, ?>) next(udp, "actions").get("result")).get("port");
		try (DatagramSocket peer = new DatagramSocket(0, LOOPBACK)) {
			peer.setSoTimeout(ENDS_WITHIN);
			long theirs = peer.getLocalPort();
			udp.send(args("127.0.0.1", theirs, "a body longer than is kept"));
			assertThat(next(udp, "actions")).containsEntry("event", "send").containsEntry("ok", false).containsEntry("why", "denied")
				.containsEntry("reason", "loopback").containsEntry("call", Map.of("args", List.of("127.0.0.1", theirs, "a body longer th"), "progress", Map.of()));
			peer.send(new DatagramPacket("hi".getBytes(), 2, LOOPBACK, (int) mine));
			next(udp, "data");
			udp.send(args("127.0.0.1", theirs, "hi yourself"));
			assertThat(next(udp, "actions")).containsEntry("ok", true);
			udp.send(args("127.0.0.1", theirs == 9 ? 10L : 9L, "x"));
			assertThat(next(udp, "actions")).as("another port of theirs never wrote").containsEntry("reason", "loopback");
		}
	}

	@Test
	void whatCantBeSentIsRefusedAtOnce() {
		InternetUdp udp = udp();
		next(udp, "actions");
		assertThat(udp.send(args("", 9L, "x")).failure().table()).isEqualTo(Map.of("why", "bad_argument", "argument", 1L, "value", "", "expected", "host"));
		assertThat(udp.send(args("127.0.0.1", 0L, "x")).failure().get("expected")).isEqualTo("port");
		assertThat(udp.send(args("127.0.0.1", 9L, "x".repeat(UdpPort.MOST + 1))).failure().table())
			.isEqualTo(Map.of("why", "limit", "of", "datagram", "max", (long) UdpPort.MOST));
		udp.close(args());
		assertThat(udp.send(args("127.0.0.1", 9L, "x")).failure().get("expected")).isEqualTo("open");
	}

	/** Its results unread, a send is refused while one more could leave its close's no room. */
	@Test
	void aSendWithNoRoomForItsResultIsRefused() {
		InternetUdp udp = udp();
		long most = queue(udp, "actions").capacity();
		long went = 0;
		Result refused;
		while ((refused = udp.send(args("127.0.0.1", 9L, "x"))).failure() == null) {
			went++;
		}
		assertThat(went).as("its start's and its close's have their places").isEqualTo(most - 2);
		assertThat(refused.failure().table()).isEqualTo(Map.of("why", "limit", "of", "actions", "max", most));
		udp.close(args());
		until(() -> queue(udp, "actions").used() == most, "all of them");
	}

	/** What its program doesn't read in time is lost, its oldest first, and the next one read says how many. */
	@Test
	void whatIsntReadIsLostAndCounted() throws Exception {
		Properties small = new Properties();
		small.setProperty(ModConfig.INTERNET_CONNECTION_BUFFER.key(), "1");
		ModConfig.apply(small);
		InternetUdp udp = udp();
		long mine = (Long) ((Map<?, ?>) next(udp, "actions").get("result")).get("port");
		int sent = 30;
		try (DatagramSocket peer = new DatagramSocket(0, LOOPBACK)) {
			for (int i = 1; i <= sent; i++) {
				byte[] data = "%03d".formatted(i).getBytes();
				peer.send(new DatagramPacket(data, data.length, LOOPBACK, (int) mine));
			}
			long room = queue(udp, "data").capacity() / (InternetUdp.OVERHEAD + 3);
			assertThat(room).isEqualTo(7);
			long counted = 0;
			String last = "";
			while (!last.equals("030")) { // (however the ticks fell: what was read and what was lost add up)
				Map<String, Object> item = next(udp, "data");
				last = (String) item.get("data");
				counted += 1 + (Long) item.getOrDefault("lost", 0L);
				assertThat(counted).as("in order, none unsaid").isEqualTo(Long.parseLong(last));
				card.tick();
			}
			for (int i = 1; i <= sent; i++) {
				peer.send(new DatagramPacket(new byte[3], 3, LOOPBACK, (int) mine));
			}
			until(() -> queue(udp, "data").used() > 0, "some");
			long quiet = System.nanoTime();
			while (System.nanoTime() - quiet < 300_000_000L) {
				card.tick();
			}
			assertThat(queue(udp, "data").used()).as("its program's turn over, no more than its room").isLessThanOrEqualTo(queue(udp, "data").capacity());
			assertThat((Long) next(udp, "data").get("lost")).isEqualTo(sent - room);
		}
	}

	/** Its room for what comes, and what's on its way, are its program's memory; given back once it's closed. */
	@Test
	void whatItHoldsIsItsProgramsMemory() {
		long[] held = {0};
		long most = 16384 + 1000;
		MemoryAccount account = new MemoryAccount() {
			@Override
			public boolean charge(long bytes) {
				if (held[0] + bytes > most) {
					return false;
				}
				held[0] += bytes;
				return true;
			}

			@Override
			public void force(long bytes) {
				held[0] += bytes;
			}

			@Override
			public void release(long bytes) {
				held[0] -= bytes;
			}

			@Override
			public long limit() {
				return most;
			}
		};
		InternetUdp udp = (InternetUdp) card.openUdp(new Arguments(List.of(), account)).first();
		next(udp, "actions");
		assertThat(held[0]).isEqualTo(16384);
		assertThat(card.openUdp(new Arguments(List.of(), account)).failure().table()).isEqualTo(Map.of("why", "limit", "of", "memory", "max", most));
		assertThat(udp.send(new Arguments(List.of("127.0.0.1", 9L, "x".repeat(1000)), account)).failure().table())
			.isEqualTo(Map.of("why", "limit", "of", "memory", "max", most));
		udp.send(new Arguments(List.of("127.0.0.1", 9L, "x".repeat(500)), account));
		next(udp, "actions");
		card.tick();
		assertThat(held[0]).as("gone").isEqualTo(16384);
		udp.close(args());
		next(udp, "actions");
		card.tick();
		assertThat(held[0]).isZero();
	}

	/** Without room for its buffers, one that connected waits on, and is accepted once there's some. */
	@Test
	void acceptWithoutTheMemoryLeavesItWaiting() throws Exception {
		InternetListener listener = listener();
		MemoryAccount none = new MemoryAccount() {
			@Override
			public boolean charge(long bytes) {
				return false;
			}

			@Override
			public void force(long bytes) {
			}

			@Override
			public void release(long bytes) {
			}
		};
		try (Socket peer = new Socket(LOOPBACK, port)) {
			next(listener, "events");
			assertThat(listener.accept(new Arguments(List.of(), none)).failure().get("of")).isEqualTo("memory");
			assertThat(accept(listener).get(2)).isEqualTo((long) peer.getLocalPort());
		}
	}

	/** Its computer unloading gives the ports back at once; after the load each says it's lost, once for each thing it owed. */
	@Test
	void portsDontOutlastALoad() throws Exception {
		InternetListener listener = listener();
		InternetUdp udp = udp();
		next(udp, "actions");
		udp.send(args("127.0.0.1", 9L, "x"));
		udp.send(args("127.0.0.1", 9L, "y"));
		byte[] kept = udp.persisted();
		card.suspend();
		assertThat(listener.isOpen()).isFalse();
		until(() -> {
			try (ServerSocket again = new ServerSocket(port)) {
				return true;
			} catch (IOException e) {
				return false; // (its thread is letting go of it)
			}
		}, "the port given back");
		InternetUdp later = InternetCard.lostUdp(kept);
		assertThat(queue(later, "actions").ready()).isTrue();
		assertThat(queue(later, "actions").read(1).failure().get("reason")).isEqualTo("connection_lost");
		assertThat(queue(later, "actions").ready()).isFalse();
		assertThat(queue(later, "data").read(1).failure().get("reason")).isEqualTo("connection_lost");
		assertThat(later.send(args("127.0.0.1", 9L, "z")).failure().get("reason")).isEqualTo("connection_lost");
		InternetListener dead = InternetCard.lostListener(listener.persisted());
		assertThat(queue(dead, "actions").ready()).as("it owed nothing").isFalse();
		assertThat(queue(dead, "events").ready()).as("who waits for one hears").isTrue();
		assertThat(queue(dead, "events").read(1).failure().get("reason")).isEqualTo("connection_lost");
		assertThat(dead.accept(args()).failure().get("reason")).isEqualTo("connection_lost");
	}
}
