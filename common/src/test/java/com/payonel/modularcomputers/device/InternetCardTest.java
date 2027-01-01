package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.internet.TestInternet;
import com.payonel.modularcomputers.runtime.Arguments;
import com.sun.net.httpserver.HttpServer;
import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.device.InternetCard.Request;
import com.payonel.modularcomputers.runtime.Result;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import com.payonel.modularcomputers.machine.Reads;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

/** The internet card: a request's handle and its queues, and the card's own log of them. */
class InternetCardTest {
	/** How long a request on the loopback may take to end, in milliseconds. */
	private static final long ENDS_WITHIN = 10_000;

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	/**
	 * A log entry is the card's news until it's taken: a program's call about its own
	 * request answers for that request's news only. Else one program's read of its body, between the
	 * entry and the kernel's look, left the entry in the card with nothing pending: a log reader
	 * never woke for it (the internet log example, now and then, on a loaded host).
	 */
	@Test
	@ResourceLock("InternetCard.policy")
	void aLogEntryStaysPendingTillItsTakenWhateverElseIsAsked() throws Exception {
		HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		web.createContext("/", exchange -> {
			byte[] body = "hi".getBytes();
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		web.start();
		TestInternet.local();
		try {
			InternetCard card = new InternetCard();
			card.accepting(true); // (as on a running computer's bus: it takes data)
			Request page = (Request) card.request(args("http://127.0.0.1:" + web.getAddress().getPort() + "/")).first();
			long deadline = System.currentTimeMillis() + ENDS_WITHIN;
			Object piece;
			do {
				piece = read(page, "data").first(); // (as curl reads its body: an ask about its own request)
				assertThat(System.currentTimeMillis()).as("it ended in time").isLessThan(deadline);
			} while (!"".equals(piece));
			while (!Reads.waiting(card)) { // (its log entry comes as it ends)
				card.tick();
				assertThat(System.currentTimeMillis()).as("its log entry came").isLessThan(deadline);
				Thread.onSpinWait();
			}
			card.tick(); // (its end on its way into the log)
			read(page, "actions"); // (its request read again: that news is taken)
			assertThat(Reads.waiting(card)).as("its log entry, untaken, is still news").isTrue();
			assertThat(Reads.event(card)).isInstanceOf(Map.class);
			assertThat(Reads.waiting(card)).as("taken: nothing left").isFalse();
			page.close(args());
		} finally {
			TestInternet.restore();
			web.stop(0);
		}
	}

	/** A tiny chunk, as a server dripping its body sends. */
	private static final int TINY_CHUNK = 10;

	/** A request's queue, by name. */
	private static DeviceQueue queue(Request page, String name) {
		return page.queues().stream().filter(one -> one.name().equals(name)).findFirst().orElseThrow();
	}

	private static Result read(Request page, String name) {
		return read(page, name, Long.MAX_VALUE);
	}

	private static Result read(Request page, String name, long most) {
		return queue(page, name).read(most);
	}

	/** Waits till the request holds {@code bytes} of its body unread. */
	private static void untilHeld(Request page, long bytes) throws Exception {
		long deadline = System.currentTimeMillis() + ENDS_WITHIN;
		while (queue(page, "data").used() < bytes) {
			assertThat(System.currentTimeMillis()).as("it holds " + bytes + " bytes in time").isLessThan(deadline);
			Thread.sleep(1);
		}
	}

	/**
	 * A read takes everything the request holds, up to what it asks (the user's, 2026-11-13: read(2)'s
	 * way, the card joining what came, never the program): a body of three socket reads is one read.
	 */
	@Test
	@ResourceLock("InternetCard.policy")
	void aReadTakesEverythingHeldUpToWhatItAsks() throws Exception {
		int size = 3 * com.payonel.modularcomputers.internet.HttpExchange.CHUNK; // (three socket reads' worth)
		HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		web.createContext("/", exchange -> {
			exchange.sendResponseHeaders(200, size);
			exchange.getResponseBody().write(new byte[size]);
			exchange.close();
		});
		web.start();
		TestInternet.local();
		try {
			InternetCard card = new InternetCard();
			card.accepting(true);
			Request page = (Request) card.request(args("http://127.0.0.1:" + web.getAddress().getPort() + "/")).first();
			untilHeld(page, size);
			assertThat(((String) read(page, "data", 100).first()).length()).as("at most what it asks").isEqualTo(100);
			assertThat(((String) read(page, "data").first()).length()).as("the rest, at once").isEqualTo(size - 100);
			page.close(args());
		} finally {
			TestInternet.restore();
			web.stop(0);
		}
	}

	/**
	 * The response buffer is bytes (the user's, 2026-11-13): a server sending its body in tiny chunks
	 * still fills a request's whole buffer before its download waits, and one read takes it all.
	 */
	@Test
	@ResourceLock("InternetCard.policy")
	void tinyChunksStillFillTheWholeBuffer() throws Exception {
		int buffer = com.payonel.modularcomputers.config.Defaults.Internet.RESPONSE_BUFFER_KIB * 1024;
		HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		web.createContext("/", exchange -> {
			exchange.sendResponseHeaders(200, 0); // (chunked)
			try (var out = exchange.getResponseBody()) {
				for (int sent = 0; sent < 4 * buffer; sent += TINY_CHUNK) {
					out.write(new byte[TINY_CHUNK]);
					out.flush(); // (a chunk each)
				}
			} catch (java.io.IOException closed) {
				// (the card closed it)
			}
		});
		web.start();
		TestInternet.local();
		InternetCard.responseBuffer(com.payonel.modularcomputers.config.Defaults.Internet.RESPONSE_BUFFER_KIB);
		try {
			InternetCard card = new InternetCard();
			card.accepting(true);
			Request page = (Request) card.request(args("http://127.0.0.1:" + web.getAddress().getPort() + "/")).first();
			untilHeld(page, buffer);
			assertThat(((String) read(page, "data").first()).length()).as("its whole buffer, in one read").isEqualTo(buffer);
			page.close(args());
		} finally {
			TestInternet.restore();
			web.stop(0);
		}
	}

	/** Waits till the card's log has an entry, and takes it. */
	@SuppressWarnings("unchecked")
	private static Map<Object, Object> entry(InternetCard card) {
		long deadline = System.currentTimeMillis() + ENDS_WITHIN;
		Object entry;
		while ((entry = Reads.event(card)) == null) {
			card.tick(); // (its block's tick: what ended on a request's thread goes into its log)
			assertThat(System.currentTimeMillis()).as("its entry came").isLessThan(deadline);
			Thread.onSpinWait();
		}
		return (Map<Object, Object>) entry;
	}

	/**
	 * A request's log entry is its end (the user's, 2026-11-05): done, its method and URL and how it
	 * went in result; closed by its program first, stopped, its call the arguments as given (its body
	 * cut to its first 16 bytes) and its progress, the body's whole size in sent. Logged once, the
	 * close and its thread's end meeting or not.
	 */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestsEntryIsItsEndDoneOrStoppedWithItsCall() throws Exception {
		java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
		HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		web.createContext("/", exchange -> {
			byte[] body = "hi".getBytes();
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		web.createContext("/slow", exchange -> {
			exchange.getRequestBody().readAllBytes();
			try {
				hold.await(); // (never answers till the test lets it go)
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		web.start();
		TestInternet.local();
		try {
			String base = "http://127.0.0.1:" + web.getAddress().getPort();
			InternetCard card = new InternetCard();
			card.accepting(true); // (as on a running computer's bus: it takes data)
			Request done = (Request) card.request(args(base + "/")).first();
			Map<Object, Object> ended = entry(card);
			assertThat(ended).containsEntry("event", "request").containsEntry("ok", true).containsEntry("method", "GET")
				.containsEntry("url", base + "/").doesNotContainKey("call");
			assertThat(ended.get("result")).isEqualTo(Map.of("status", 200L, "bytes", 2L, "millis", ((Map<?, ?>) ended.get("result")).get("millis")));
			done.close(args());

			String body = "0123456789abcdef-and-the-rest";
			Request slow = (Request) card.request(args(base + "/slow", "POST", Map.of(), body)).first();
			Thread.sleep(200); // (under way: sent, waiting for its answer)
			slow.close(args());
			Map<Object, Object> stopped = entry(card);
			assertThat(stopped).containsEntry("event", "request").containsEntry("ok", false).containsEntry("method", "POST")
				.containsEntry("url", base + "/slow").containsEntry("why", "stopped");
			Map<?, ?> call = (Map<?, ?>) stopped.get("call");
			assertThat(call.get("args")).as("as given, its body's start").isEqualTo(List.of(base + "/slow", "POST", Map.of(), "0123456789abcdef"));
			Map<?, ?> progress = (Map<?, ?>) call.get("progress");
			assertThat(progress).isEqualTo(Map.of("status", 0L, "bytes", 0L, "sent", (long) body.length(), "millis", progress.get("millis")));
			assertThat(Reads.any(card)).as("logged once").isNull();
		} finally {
			hold.countDown();
			TestInternet.restore();
			web.stop(0);
		}
	}

	/**
	 * How many requests a card has open, and the server runs, are settings (the user's, 2026-11-21:
	 * internet.requests_per_card, internet.requests_per_server), and a request past either is refused
	 * saying the max set. A request this card has open stays open till it's closed, however it went
	 * (the default policy refuses its address as it runs); one that's running (a server that takes it
	 * and never answers) runs till then too. 0 refuses none (the user's, 2026-12-31).
	 */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestPastTheCountsSetIsRefusedSayingTheMaxSet() throws Exception {
		java.util.Properties set = new java.util.Properties();
		set.setProperty("internet.requests_per_card", "2");
		try (java.net.ServerSocket quiet = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { // (never answers)
			assertThat(com.payonel.modularcomputers.config.ModConfig.apply(set)).isEmpty();
			InternetCard card = new InternetCard();
			card.accepting(true); // (as on a running computer's bus: it takes data)
			List<Request> handles = new java.util.ArrayList<>();
			for (int i = 0; i < 2; i++) {
				handles.add((Request) card.request(args("http://127.0.0.1:1/")).first()); // (refused as it runs: open till closed)
			}
			var full = card.request(args("http://127.0.0.1:1/"));
			assertThat(full.failed()).isTrue();
			assertThat(full.failure().table()).isEqualTo(Map.of("why", "limit", "of", "open_requests", "max", 2L));
			handles.forEach(page -> page.close(args()));

			TestInternet.local();
			set.setProperty("internet.requests_per_server", "1");
			set.setProperty("internet.read_timeout", "0"); // (it runs till it's closed)
			assertThat(com.payonel.modularcomputers.config.ModConfig.apply(set)).isEmpty();
			String url = "http://127.0.0.1:" + quiet.getLocalPort() + "/";
			Result started;
			do {
				started = card.request(args(url)); // (refused while one of those before still runs)
				Thread.onSpinWait();
			} while (started.failed());
			var first = started;
			var next = card.request(args(url));
			assertThat(next.failed()).isTrue();
			assertThat(next.failure().table()).isEqualTo(Map.of("why", "limit", "of", "server_requests", "max", 1L));
			((Request) first.first()).close(args());

			set.setProperty("internet.requests_per_card", "0");
			set.setProperty("internet.requests_per_server", "0");
			assertThat(com.payonel.modularcomputers.config.ModConfig.apply(set)).isEmpty();
			List<Request> many = new java.util.ArrayList<>();
			for (int i = 0; i < MORE_THAN_ANY_DEFAULT; i++) {
				var one = card.request(args(url));
				assertThat(one.failed()).as("no limit").isFalse();
				many.add((Request) one.first());
			}
			many.forEach(page -> page.close(args()));
		} finally {
			TestInternet.restore();
		}
	}

	/** More requests than a server's default count, or a card's. */
	private static final int MORE_THAN_ANY_DEFAULT = com.payonel.modularcomputers.config.Defaults.Internet.REQUESTS_PER_SERVER + 1;

	/** Runs {@code test} with a card and a server on the loopback answering {@code answers} (its requests by path). */
	private interface With {
		void run(InternetCard card, String base) throws Exception;
	}

	private static void web(com.sun.net.httpserver.HttpHandler answers, With test) throws Exception {
		HttpServer web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		web.createContext("/", answers);
		web.setExecutor(run -> {
			Thread thread = new Thread(run);
			thread.setDaemon(true);
			thread.start();
		});
		web.start();
		TestInternet.local();
		try {
			InternetCard card = new InternetCard();
			card.accepting(true);
			test.run(card, "http://127.0.0.1:" + web.getAddress().getPort());
			card.accepting(false);
			card.powerOff();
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

	private static void until(java.util.function.BooleanSupplier done, String what) throws InterruptedException {
		long deadline = System.currentTimeMillis() + ENDS_WITHIN;
		while (!done.getAsBoolean()) {
			assertThat(System.currentTimeMillis()).as(what).isLessThan(deadline);
			Thread.sleep(1);
		}
	}

	/** Its result, waited for over its card's ticks. */
	private static Map<?, ?> result(InternetCard card, Request page) throws InterruptedException {
		until(() -> {
			card.tick();
			return queue(page, "actions").ready();
		}, "its result came");
		return (Map<?, ?>) read(page, "actions").first();
	}

	/** Its call answers a number, as any action's: its result says it, with the response, and so does its entry in the log; its close is another. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestsResultIsItsResponseAndItsClosesAnotherEachByItsNumber() throws Exception {
		web(exchange -> says(exchange, "hi"), (card, base) -> {
			Result started = card.request(args(base + "/"));
			Request page = (Request) started.first();
			assertThat(started.values()).hasSize(2);
			Object number = started.values().get(1);
			assertThat(number).isInstanceOf(Long.class);
			Map<?, ?> result = result(card, page);
			assertThat(List.copyOf(result.keySet())).isEqualTo(List.of("seq", "event", "action", "ok", "result"));
			assertThat(result.get("event")).isEqualTo("request");
			assertThat(result.get("action")).isEqualTo(number);
			assertThat(result.get("ok")).isEqualTo(true);
			Map<?, ?> response = (Map<?, ?>) result.get("result");
			assertThat(response.get("status")).isEqualTo(200L);
			assertThat(((Map<?, ?>) response.get("headers")).get("content-length")).isEqualTo("2");
			assertThat(queue(page, "actions").ready()).as("read: no more to wait for").isFalse();
			assertThat(read(page, "actions").first()).isNull();
			until(() -> {
				card.tick();
				return Reads.waiting(card);
			}, "its log entry came");
			assertThat(((Map<?, ?>) Reads.raw(card, "events")).get("action")).isEqualTo(number);

			Object close = page.close(args()).first();
			assertThat((Long) close).isGreaterThan((Long) number);
			assertThat(page.close(args()).error()).as("closed already").isEqualTo("bad_state");
			assertThat(read(page, "data").error()).isEqualTo("bad_state");
			Map<?, ?> closed = result(card, page);
			assertThat(List.of(closed.get("event"), closed.get("action"), closed.get("ok"))).isEqualTo(List.of("close", close, true));
			assertThat(page.isOpen()).as("its last result read").isFalse();
		});
	}

	/** Closed before its response came, its start was stopped, and its close is done. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestClosedFirstIsStopped() throws Exception {
		java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
		web(exchange -> {
			try {
				hold.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		}, (card, base) -> {
			Request page = (Request) card.request(args(base + "/")).first();
			page.close(args());
			Map<?, ?> stopped = result(card, page);
			assertThat(List.of(stopped.get("event"), stopped.get("ok"), stopped.get("why"))).isEqualTo(List.of("request", false, "stopped"));
			assertThat(((Map<?, ?>) stopped.get("call")).get("args")).isEqualTo(List.of(base + "/"));
			assertThat(result(card, page).get("event")).isEqualTo("close");
			hold.countDown();
		});
	}

	/** At its end its data says so, and goes on being ready, as a file at its end is always readable. */
	@Test
	@ResourceLock("InternetCard.policy")
	void itsDataAtItsEndIsReadyAndGivesTheEmptyString() throws Exception {
		web(exchange -> says(exchange, "hi"), (card, base) -> {
			Request page = (Request) card.request(args(base + "/")).first();
			untilHeld(page, 2);
			assertThat(read(page, "data").first()).isEqualTo("hi");
			until(() -> queue(page, "data").ready(), "its end came");
			assertThat(read(page, "data").first()).isEqualTo("");
			assertThat(queue(page, "data").ready()).isTrue();
			assertThat(queue(page, "data").used()).isZero();
		});
	}

	/** A request that never gets an answer: its result says why, and so does its data, as often as it's asked. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aFailedRequestSaysWhyInItsResultAndItsData() throws Exception {
		web(com.sun.net.httpserver.HttpExchange::close, (card, base) -> {
			TestInternet.restore(); // (the loopback refused)
			Request page = (Request) card.request(args("http://127.0.0.1:1/")).first();
			Map<?, ?> result = result(card, page);
			assertThat(List.of(result.get("event"), result.get("ok"), result.get("why"), result.get("reason"))).isEqualTo(List.of("request", false, "denied", "loopback"));
			assertThat(queue(page, "data").ready()).isTrue();
			assertThat(read(page, "data").error()).isEqualTo("denied");
			assertThat(read(page, "data").error()).as("again").isEqualTo("denied");
		});
	}

	/** A download cut short gives what came first, then why it failed; its result was its response, and there's no other. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aDownloadCutShortGivesWhatCameThenWhy() throws Exception {
		web(exchange -> {
			exchange.sendResponseHeaders(200, 100);
			exchange.getResponseBody().write("part".getBytes());
			exchange.getResponseBody().flush();
			throw new java.io.IOException("the server dies"); // (its connection closes, 96 bytes short)
		}, (card, base) -> {
			Request page = (Request) card.request(args(base + "/")).first();
			assertThat(result(card, page).get("ok")).isEqualTo(true);
			until(() -> page.error != null, "it failed");
			card.tick();
			assertThat(queue(page, "actions").ready()).isFalse();
			assertThat(read(page, "data", 2).first()).isEqualTo("pa");
			assertThat(read(page, "data").first()).isEqualTo("rt");
			assertThat(read(page, "data").error()).isEqualTo("network");
		});
	}

	/** A connection doesn't outlast a load: the saved world's request is dead, and its card's log says so; the running one goes on. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestUnderWayAtASaveIsLostInTheSavedWorldAndGoesOnInThisOne() throws Exception {
		java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
		web(exchange -> {
			try {
				hold.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			says(exchange, "hi");
		}, (card, base) -> {
			Request page = (Request) card.request(args(base + "/")).first();
			InternetCard loaded = new InternetCard();
			loaded.restore(card.saved());
			loaded.accepting(true);
			@SuppressWarnings("unchecked")
			Map<String, Object> lost = (Map<String, Object>) Reads.event(loaded);
			assertThat(lost).containsEntry("event", "request").containsEntry("ok", false).containsEntry("url", base + "/")
				.containsEntry("why", "network").containsEntry("reason", "connection_lost");
			assertThat(Reads.event(loaded)).as("said once").isNull();

			Request dead = InternetCard.lostRequest(page.persisted());
			for (String queue : List.of("actions", "data")) {
				assertThat(queue(dead, queue).ready()).isTrue();
				assertThat(read(dead, queue).failure().get("reason")).isEqualTo("connection_lost");
			}
			assertThat(queue(dead, "actions").ready()).as("said once").isFalse();
			assertThat(dead.close(args()).failure().get("reason")).isEqualTo("connection_lost");
			assertThat(dead.isOpen()).isFalse();

			hold.countDown();
			assertThat(entry(card)).as("this world's went on").containsEntry("ok", true);
			page.close(args());
		});
	}

	/** A program that lets a request go without closing it doesn't keep one of its card's few. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestItsProgramLetGoOfStopsAndIsLogged() throws Exception {
		java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
		web(exchange -> {
			try {
				hold.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		}, (card, base) -> {
			Request page = (Request) card.request(args(base + "/")).first();
			page.abandon();
			assertThat(page.isOpen()).isFalse();
			assertThat(entry(card)).containsEntry("why", "stopped");
			hold.countDown();
		});
	}

	/**
	 * Its computer unloads: a request doesn't outlast that, so it closes, lost, as the saved world says
	 * it, once, and the log stays for the program's return.
	 */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestUnderWayAsItsComputerUnloadsIsLostAndTheLogStays() throws Exception {
		java.util.concurrent.CountDownLatch hold = new java.util.concurrent.CountDownLatch(1);
		web(exchange -> {
			try {
				hold.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		}, (card, base) -> {
			Request page = (Request) card.request(args(base + "/")).first();
			card.suspend();
			assertThat(page.isOpen()).isFalse();
			hold.countDown();
			assertThat(card.kept()).isTrue();
			card.accepting(true);
			assertThat(entry(card)).containsEntry("why", "network").containsEntry("reason", "connection_lost");
			card.tick();
			assertThat(Reads.event(card)).as("said once").isNull();
		});
	}

	/** A request that ended as its program did, its entry on its way to the log, isn't in the next program's. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aRequestEndedWithItsProgramIsntInTheNextOnesLog() throws Exception {
		web(exchange -> says(exchange, "hi"), (card, base) -> {
			Request page = (Request) card.request(args(base + "/")).first();
			until(() -> page.logged.get(), "it ended");
			card.accepting(false);
			card.accepting(true);
			card.tick();
			assertThat(Reads.event(card)).isNull();
		});
	}

	/** A log's entry holds a long URL's start only: 512 entries are the server's memory, not the program's. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aLongUrlIsLoggedByItsStart() throws Exception {
		web(exchange -> says(exchange, "hi"), (card, base) -> {
			card.request(args(base + "/" + "x".repeat(5000))).first();
			String url = (String) entry(card).get("url");
			assertThat(url).startsWith(base + "/xxx").hasSize(DeviceQueues.LOGGED_BYTES);
		});
	}

	/** Its card off its bus, or its computer off: its requests close with it. */
	@Test
	@ResourceLock("InternetCard.policy")
	void aCardOffItsBusClosesItsRequests() throws Exception {
		web(exchange -> says(exchange, "hi"), (card, base) -> {
			Request page = (Request) card.request(args(base + "/")).first();
			card.accepting(false);
			assertThat(page.isOpen()).isFalse();
		});
	}
}
