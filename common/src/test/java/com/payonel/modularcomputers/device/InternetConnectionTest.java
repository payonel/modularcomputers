package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.config.ModConfig;
import com.payonel.modularcomputers.internet.HttpExchange;
import com.payonel.modularcomputers.internet.InternetPolicy;
import com.payonel.modularcomputers.internet.TestInternet;
import com.payonel.modularcomputers.machine.Reads;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.MemoryAccount;
import com.payonel.modularcomputers.runtime.Result;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/** The internet card's raw connections, against a server on this machine: nothing of one waits, and its queues say how each step went. */
@ResourceLock("InternetCard.policy")
class InternetConnectionTest {
	/** How long anything on the loopback may take, in milliseconds. */
	private static final long ENDS_WITHIN = 20_000;
	/** Nothing more taken for this long, in milliseconds: everything between the two ends is full. */
	private static final long STILL = 400;
	private final InternetCard card = new InternetCard();
	private ServerSocket server;

	@BeforeEach
	void listen() throws IOException {
		server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
		server.setSoTimeout((int) ENDS_WITHIN);
		TestInternet.local();
		card.accepting(true);
	}

	@AfterEach
	void stop() throws IOException {
		card.accepting(false);
		server.close();
		TestInternet.restore();
	}

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	private Result connect(Object... values) {
		return card.connect(args(values));
	}

	private InternetConnection open(InternetCard card) {
		Result result = card.connect(args("127.0.0.1", (long) server.getLocalPort()));
		assertThat(result.failure()).isNull();
		return (InternetConnection) result.first();
	}

	private static DeviceQueue queue(InternetConnection connection, String name) {
		return connection.queues().stream().filter(one -> one.name().equals(name)).findFirst().orElseThrow();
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
	private Map<String, Object> next(InternetConnection connection, String queue) {
		until(() -> queue(connection, queue).ready(), "its " + queue);
		return (Map<String, Object>) queue(connection, queue).read(Long.MAX_VALUE).first();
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

	private static long write(InternetConnection connection, String data) {
		return (Long) connection.write(args(data)).first();
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> entry() {
		until(() -> Reads.waiting(card), "its log's entry");
		return (Map<String, Object>) Reads.event(card);
	}

	private void settings(String... pairs) {
		Properties properties = new Properties();
		properties.setProperty("internet.connect_timeout", "10");
		for (int i = 0; i < pairs.length; i += 2) {
			properties.setProperty(pairs[i], pairs[i + 1]);
		}
		assertThat(ModConfig.apply(properties)).isEmpty();
	}

	@Test
	void itConnectsSendsReadsAndClosesEachSaidInItsQueues() throws Exception {
		InternetConnection connection = open(card);
		try (Socket peer = server.accept()) {
			Map<String, Object> connected = next(connection, "actions");
			assertThat(connected).containsEntry("event", "connect").containsEntry("ok", true).containsOnlyKeys("seq", "event", "action", "ok");
			assertThat(entry()).containsEntry("event", "connect").containsEntry("ok", true).containsEntry("host", "127.0.0.1")
				.containsEntry("port", (long) server.getLocalPort()).containsEntry("tls", false).containsKey("result");
			assertThat(queue(connection, "data").read(10).first()).as("nothing yet").isNull();
			assertThat(write(connection, "hello\u00ff")).isEqualTo(6);
			assertThat(peer.getInputStream().readNBytes(6)).isEqualTo("hello\u00ff".getBytes(StandardCharsets.ISO_8859_1));
			assertThat(next(connection, "events")).containsEntry("event", "buffer").containsEntry("used", 0L).containsEntry("capacity", 16384L);
			peer.getOutputStream().write("back".getBytes());
			assertThat(data(connection, 4)).isEqualTo("back");
			peer.shutdownOutput();
			until(() -> queue(connection, "data").ready(), "its end");
			assertThat(queue(connection, "data").read(10).first()).isEqualTo("");
			assertThat(write(connection, "bye")).as("the other way is open still").isEqualTo(3);
			Object number = connection.close(args()).first();
			assertThat(connection.close(args()).error()).as("closed already").isEqualTo("bad_state");
			assertThat(new String(peer.getInputStream().readAllBytes())).isEqualTo("bye");
			Map<String, Object> closed = next(connection, "actions");
			assertThat(closed).containsEntry("event", "close").containsEntry("action", number).containsEntry("ok", true);
			assertThat((Long) closed.get("seq")).isGreaterThan((Long) connected.get("seq"));
			assertThat(connection.isOpen()).as("its last item read").isFalse();
		}
	}

	@Test
	void oneThatCantConnectSaysWhyInItsResultItsDataAndTheLog() throws Exception {
		int port = server.getLocalPort();
		server.close();
		InternetConnection connection = (InternetConnection) connect("127.0.0.1", (long) port).first();
		assertThat(next(connection, "actions")).containsEntry("event", "connect").containsEntry("ok", false).containsEntry("why", "network")
			.containsEntry("reason", "connection_refused").containsKey("call");
		assertThat(queue(connection, "data").ready()).isTrue();
		assertThat(queue(connection, "data").read(10).failure().get("reason")).isEqualTo("connection_refused");
		assertThat(connection.write(args("x")).failure().get("reason")).isEqualTo("connection_refused");
		assertThat(entry()).containsEntry("ok", false).containsEntry("reason", "connection_refused").containsEntry("port", (long) port);
		connection.close(args());
		assertThat(next(connection, "actions")).containsEntry("event", "close").containsEntry("ok", true);
	}

	@Test
	void whatCantBeConnectedToIsRefusedAtOnce() {
		assertThat(connect("127.0.0.1", 25L).failure().table()).isEqualTo(Map.of("why", "denied", "reason", "port", "value", "25"));
		assertThat(card.request(args("http://127.0.0.1:25/")).failure().table()).as("a request's too")
			.isEqualTo(Map.of("why", "denied", "reason", "port", "value", "25"));
		assertThat(connect("", 80L).failure().table()).isEqualTo(Map.of("why", "bad_argument", "argument", 1L, "value", "", "expected", "host"));
		for (long port : new long[] {0, -1, 65536}) {
			assertThat(connect("127.0.0.1", port).failure().table()).isEqualTo(Map.of("why", "bad_argument", "argument", 2L, "value", port, "expected", "port"));
		}
		InternetCard.policyFrom(() -> new InternetPolicy(true, List.of("127.0.0.1"), List.of(), List.of(), false, false, false, false, false, List.of()));
		assertThat(connect("127.0.0.1", 80L).failure().table()).isEqualTo(Map.of("why", "denied", "reason", "disabled", "value", "connect"));
		InternetCard.policyFrom(() -> new InternetPolicy(false, List.of(), List.of()));
		assertThat(connect("127.0.0.1", 80L).failure().table()).isEqualTo(Map.of("why", "denied", "reason", "disabled", "value", ""));
	}

	@Test
	void theServerItselfIsRefusedAsARequestIs() {
		InternetCard.policyFrom(() -> InternetPolicy.DEFAULT);
		InternetConnection connection = open(card);
		assertThat(next(connection, "actions")).containsEntry("why", "denied").containsEntry("reason", "loopback").containsEntry("value", "127.0.0.1");
	}

	/** One of its card's few while it connects, and none of them once it has. */
	@Test
	void onlyOneConnectingCountsAsARequest() throws Exception {
		CountDownLatch resolve = new CountDownLatch(1);
		HttpExchange.Resolver slow = host -> {
			try {
				resolve.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return List.of(InetAddress.getLoopbackAddress());
		};
		InternetCard slowCard = new InternetCard(slow);
		slowCard.accepting(true);
		int most = ModConfig.internetLimits().perCard();
		List<InternetConnection> connecting = new ArrayList<>();
		for (int i = 0; i < most; i++) {
			connecting.add(open(slowCard));
		}
		assertThat(slowCard.connect(args("127.0.0.1", 80L)).failure().table()).isEqualTo(Map.of("why", "limit", "of", "open_requests", "max", (long) most));
		assertThat(write(connecting.getFirst(), "x")).as("not connected yet: no room").isZero();

		connecting.getFirst().close(args()); // (given up as it connects)
		slowCard.tick();
		assertThat(Reads.event(slowCard)).as("in the log").isInstanceOf(Map.class);
		DeviceQueue actions = queue(connecting.getFirst(), "actions");
		assertThat((Map<?, ?>) actions.read(1).first()).extracting("event", "ok", "why").containsExactly("connect", false, "stopped");
		assertThat((Map<?, ?>) actions.read(1).first()).extracting("event", "ok").containsExactly("close", true);
		resolve.countDown();
		slowCard.accepting(false);

		List<InternetConnection> open = new ArrayList<>();
		for (int i = 0; i < most + 2; i++) {
			open.add(open(card));
			assertThat(next(open.getLast(), "actions")).containsEntry("ok", true);
		}
		assertThat(open).allMatch(InternetConnection::isOpen);
	}

	/** Writes till nothing more is taken, both ends' hosts full: how much was. */
	private long fill(InternetConnection connection) throws InterruptedException {
		String piece = "x".repeat(64 * 1024);
		long took = 0;
		for (long last = System.currentTimeMillis(); System.currentTimeMillis() - last < STILL; ) {
			long now = write(connection, piece);
			if (now > 0) {
				took += now;
				last = System.currentTimeMillis();
			} else {
				Thread.sleep(1);
			}
		}
		return took;
	}

	private static long drain(Socket peer) throws IOException {
		InputStream in = peer.getInputStream();
		byte[] buffer = new byte[64 * 1024];
		long all = 0;
		for (int got; (got = in.read(buffer)) >= 0; ) {
			all += got;
		}
		return all;
	}

	/** The other end not reading, a write takes nothing; as it reads, its events say there's room, and its close sends all that's left. */
	@Test
	void aFullOneSaysWhenTheresRoomAndItsCloseSendsTheRest() throws Exception {
		settings("internet.write_timeout", "15");
		InternetConnection connection = open(card);
		try (Socket peer = server.accept()) {
			next(connection, "actions");
			long took = fill(connection);
			queue(connection, "events").read(1); // (what it said as it filled)
			card.tick();
			queue(connection, "events").read(1);
			assertThat(queue(connection, "events").ready()).isFalse();
			long read = peer.getInputStream().readNBytes((int) took).length;
			assertThat(read).isEqualTo(took);
			Map<String, Object> room = next(connection, "events");
			assertThat(room).containsEntry("event", "buffer");
			assertThat((Long) room.get("used")).isLessThanOrEqualTo(8192);

			long more = fill(connection);
			connection.close(args());
			assertThat(connection.write(args("x")).error()).as("closed").isEqualTo("bad_state");
			assertThat(queue(connection, "data").ready()).isFalse();
			assertThat(drain(peer)).as("all it took, then the end").isEqualTo(more);
			assertThat(next(connection, "actions")).containsEntry("event", "close").containsEntry("ok", true);
		}
	}

	/** It breaks while its program waits for room: its events say none of it is left, and the write then says why, so that wait ends. */
	@Test
	void oneThatBreaksWithMuchUnsentEndsItsWritersWait() throws Exception {
		InternetConnection connection = open(card);
		Socket peer = server.accept();
		next(connection, "actions");
		fill(connection);
		card.tick();
		queue(connection, "events").read(1); // (what it said as it filled)
		peer.setSoLinger(true, 0);
		peer.close(); // (reset)
		assertThat(next(connection, "events")).containsEntry("event", "buffer").containsEntry("used", 0L);
		assertThat(connection.write(args("x")).failure().get("reason")).isEqualTo("connection_lost");
	}

	/** The other end never reading again, a close gives up after its write timeout, and says so. */
	@Test
	void aCloseTheOtherEndTakesNothingOfTimesOut() throws Exception {
		settings("internet.write_timeout", "0.5");
		InternetConnection connection = open(card);
		try (Socket peer = server.accept()) {
			next(connection, "actions");
			fill(connection);
			connection.close(args());
			assertThat(next(connection, "actions")).containsEntry("event", "close").containsEntry("ok", false).containsEntry("why", "network")
				.containsEntry("reason", "timed_out").containsKey("call");
		}
	}

	/** What it holds both ways is its program's memory, had back once it's closed. */
	@Test
	void itsBuffersAreItsProgramsMemory() throws Exception {
		long[] held = {0};
		long most = 3 * 16384;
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
		Arguments there = new Arguments(List.of("127.0.0.1", (long) server.getLocalPort()), account);
		InternetConnection first = (InternetConnection) card.connect(there).first();
		next(first, "actions");
		assertThat(held[0]).isEqualTo(2 * 16384);
		assertThat(card.connect(there).failure().table()).isEqualTo(Map.of("why", "limit", "of", "memory", "max", most));
		first.close(args());
		until(() -> held[0] == 0, "it's given back");
		InternetConnection second = (InternetConnection) card.connect(there).first();
		next(second, "actions");
		card.accepting(false);
		assertThat(held[0]).as("its card stopped: at once").isZero();
	}

	/** A download full waits, as a request's does: nothing of it is lost. */
	@Test
	void whatComesWaitsForRoom() throws Exception {
		InternetConnection connection = open(card);
		int size = 200_000;
		Socket peer = server.accept();
		Thread sender = Thread.ofVirtual().start(() -> {
			try (peer) {
				peer.getOutputStream().write("y".repeat(size).getBytes());
			} catch (IOException e) {
				// (the count says it)
			}
		});
		until(() -> queue(connection, "data").full(), "it's full");
		assertThat(queue(connection, "data").used()).isEqualTo(16384);
		assertThat(data(connection, size)).hasSize(size);
		sender.join();
	}

	/** Its computer unloads: reset at once, what's unsent lost with it; an autosave before that leaves it open. */
	@Test
	void anUnloadDropsItAndASaveDoesnt() throws Exception {
		InternetConnection connection = open(card);
		try (Socket peer = server.accept()) {
			next(connection, "actions");
			entry();
			card.saved();
			assertThat(connection.isOpen()).isTrue();
			assertThat(write(connection, "still")).isEqualTo(5);
			assertThat(peer.getInputStream().readNBytes(5)).hasSize(5);
			fill(connection);
			card.suspend();
			assertThat(connection.isOpen()).isFalse();
			org.assertj.core.api.Assertions.assertThatThrownBy(() -> drain(peer)).as("reset, no end").isInstanceOf(java.net.SocketException.class);
			assertThat(Reads.waiting(card)).as("its connect was logged, its loss isn't another").isFalse();
		}
	}

	/** After a load, what a connection still owed its program says it's lost, each once. */
	@Test
	void oneFromASaveSaysItsLost() {
		InternetConnection connected = InternetCard.lostConnection(new byte[] {0});
		assertThat(queue(connected, "actions").ready()).isFalse();
		assertThat(queue(connected, "actions").read(1).first()).isNull();
		assertThat(queue(connected, "data").ready()).isTrue();
		assertThat(queue(connected, "data").read(1).failure().get("reason")).isEqualTo("connection_lost");
		assertThat(connected.write(args("x")).failure().get("reason")).isEqualTo("connection_lost");
		assertThat(queue(connected, "events").ready()).as("one waiting for room hears, once").isTrue();
		assertThat(queue(connected, "events").read(1).failure().get("reason")).isEqualTo("connection_lost");
		assertThat(queue(connected, "events").ready()).isFalse();
		assertThat(connected.close(args()).failure().get("reason")).isEqualTo("connection_lost");
		assertThat(connected.isOpen()).isFalse();

		InternetConnection connecting = InternetCard.lostConnection(new byte[] {1});
		assertThat(queue(connecting, "actions").ready()).isTrue();
		assertThat(queue(connecting, "actions").read(1).failure().get("reason")).isEqualTo("connection_lost");
		assertThat(connecting.isOpen()).isTrue();
		assertThat(queue(connecting, "actions").ready()).isFalse();

		InternetConnection closing = InternetCard.lostConnection(new byte[] {2});
		assertThat(queue(closing, "actions").ready()).isTrue();
		assertThat(queue(closing, "actions").read(1).failure().get("reason")).isEqualTo("connection_lost");
		assertThat(closing.isOpen()).isFalse();
	}

	/** TLS: the host's certificate is checked, and the same bytes come and go; a host that speaks none fails so. */
	@Test
	void tlsChecksTheHostAndCarriesTheSameBytes(@TempDir Path dir) throws Exception {
		Path keys = dir.resolve("keys.p12");
		Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair", "-alias", "test", "-keyalg", "EC",
			"-dname", "CN=pinned.example", "-ext", "san=dns:pinned.example", "-validity", "2", "-storetype", "PKCS12", "-keystore", keys.toString(),
			"-storepass", "password").redirectErrorStream(true).redirectOutput(dir.resolve("log").toFile()).start();
		assertThat(keytool.waitFor()).as(() -> read(dir.resolve("log"))).isZero();
		java.security.KeyStore store = java.security.KeyStore.getInstance(keys.toFile(), "password".toCharArray());
		KeyManagerFactory mine = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		mine.init(store, "password".toCharArray());
		TrustManagerFactory trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		trusted.init(store);
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(mine.getKeyManagers(), trusted.getTrustManagers(), null);
		SSLContext before = SSLContext.getDefault();
		InternetCard.policyFrom(() -> new InternetPolicy(true, List.of("pinned.example", "other.example"), List.of()));
		InternetCard named = new InternetCard(host -> List.of(InetAddress.getLoopbackAddress()));
		named.accepting(true);
		try (ServerSocket secure = context.getServerSocketFactory().createServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
			SSLContext.setDefault(context);
			Thread echo = Thread.ofVirtual().start(() -> {
				while (true) {
					try (Socket peer = secure.accept()) {
						peer.getInputStream().transferTo(peer.getOutputStream());
					} catch (IOException e) {
						if (secure.isClosed()) {
							return;
						}
					}
				}
			});
			InternetConnection connection = (InternetConnection) named.connect(args("pinned.example", (long) secure.getLocalPort(), true)).first();
			DeviceQueue actions = queue(connection, "actions");
			until(() -> ticked(named, actions), "connected");
			assertThat((Map<?, ?>) actions.read(1).first()).extracting("ok").isEqualTo(true);
			assertThat(write(connection, "secret")).isEqualTo(6);
			assertThat(data(connection, 6)).isEqualTo("secret");
			connection.close(args());
			until(() -> ticked(named, actions), "closed");
			assertThat((Map<?, ?>) actions.read(1).first()).extracting("event", "ok").containsExactly("close", true);

			InternetConnection other = (InternetConnection) named.connect(args("other.example", (long) secure.getLocalPort(), true)).first();
			until(() -> ticked(named, queue(other, "actions")), "refused");
			assertThat((Map<?, ?>) queue(other, "actions").read(1).first()).as("another host's certificate").extracting("ok", "reason").containsExactly(false, "tls");
			secure.close();
			echo.join();
		} finally {
			SSLContext.setDefault(before);
			named.accepting(false);
		}
	}

	private static boolean ticked(InternetCard card, DeviceQueue queue) {
		card.tick();
		return queue.ready();
	}

	private static String read(Path file) {
		try {
			return Files.readString(file);
		} catch (IOException e) {
			return e.toString();
		}
	}
}
