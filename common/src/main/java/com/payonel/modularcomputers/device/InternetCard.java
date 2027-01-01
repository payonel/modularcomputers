package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.internet.HttpExchange;
import com.payonel.modularcomputers.internet.InternetLimits;
import com.payonel.modularcomputers.internet.InternetPolicy;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Failure;
import com.payonel.modularcomputers.runtime.Handle;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * An internet card (user design, 2026-10-24, after OpenComputers'): HTTP and HTTPS requests to the
 * real internet, the card doing HTTP itself (a program's Lua can't do TLS; a real card offloading
 * it is the stand-in). A program uses it as any device, through its methods (in mcos, ioctls on
 * its /dev file), as OpenComputers' handles were used: {@link #request} gives a handle at once
 * ({@link Request}, the user's, 2026-12-30: as an open file is), which works wherever a device's id
 * does: its {@code head} queue gives its status and headers once they've come, its {@code body} its
 * body as it comes ("" at its end), and either fails with why the request did; its {@code close}
 * stops it. Each request runs on a thread of its own
 * ({@link HttpExchange}, which keeps it to the public internet: {@link InternetPolicy}); its body
 * waits in the card, at most its setting's worth a request ({@code internet.response_buffer_kib}), and a request whose next piece
 * finds no room waits (the handshake: nothing dropped), so a download goes at the program's pace.
 * At most so many requests at a time, a card and on the server ({@code internet.requests_per_card},
 * {@code internet.requests_per_server}: {@link InternetLimits}, the server's settings).
 * <p>
 * Its own queue, {@code events}, is its access log, as a web server's: each request as it ends, as a
 * command's end (the user's, 2026-11-05: a request is a command over time), its method and URL
 * always, then how it went: {@code {event = "request", ok = true, method, url, result = {status,
 * millis, bytes}}}, or {@code {event = "request", ok = false, method, url, why, ...its fields, call
 * = {args, progress = {status, millis, bytes, sent}}}} (its why flat, as an end's; stopped when its
 * program closed it first; its call the arguments as given, a body cut to {@link #BODY_KEPT} bytes).
 */
public final class InternetCard extends Card {
	/** Requests running on the whole server, every card's (bounded by {@link InternetLimits#perServer}: their threads). */
	private static final java.util.concurrent.atomic.AtomicInteger RUNNING = new java.util.concurrent.atomic.AtomicInteger();
	/** Bytes of a body a request holds unread, as last loaded ({@code internet.response_buffer_kib}: a data buffer, its own setting). */
	private static volatile int bodyBytes = bytes(com.payonel.modularcomputers.config.Defaults.Internet.RESPONSE_BUFFER_KIB);

	/** The server's setting (ModConfig's), in KiB. */
	public static void responseBuffer(int kib) {
		bodyBytes = bytes(kib);
	}

	private static int bytes(int kib) {
		return (int) Math.min(Integer.MAX_VALUE, (long) kib * 1024);
	}

	/** Its access log's event: a request's end. */
	public static final String REQUEST = "request";
	/** A body's bytes a failed request's call keeps (the user's: its start, enough to tell which; its size is the progress's sent). */
	public static final int BODY_KEPT = 16;
	/** How many bytes of a body cost its data cost ({@code power.cost.internet.data}; a part of them costs it whole): 4 KiB. */
	public static final int DATA_UNIT = 4096;
	/** How long what's downloaded waits for room before looking again whether its request was closed, in milliseconds. */
	private static final long ROOM_MILLIS = 100;
	/** The servers' settings, as loaded (a test's own). */
	private static volatile Supplier<InternetPolicy> policy = () -> InternetPolicy.DEFAULT;
	/** Its requests' threads: daemons, so a stopping server never waits on the internet. */
	private static final ExecutorService THREADS = Executors.newCachedThreadPool(run -> {
		Thread thread = new Thread(run, "modularcomputers-internet");
		thread.setDaemon(true);
		return thread;
	});
	private final InterruptLine line = new InterruptLine();
	private final BusPower power = new BusPower(() -> com.payonel.modularcomputers.config.ModConfig.draws().internetCard());
	private final Set<Request> open = ConcurrentHashMap.newKeySet();
	/**
	 * Its access log, kept as a device's events are (the user's): a window, its oldest going past its
	 * capacity, the next entry saying how many as lost. Server thread only: entries made on a
	 * request's thread wait in {@link #ending} for the next tick.
	 */
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.INTERNET, line, this::changed, this::isAccepting)
		.withEvents("its access log: each request as it ended, a program's or another's: {event = \"request\", ok = true, method, url, result = {status, millis, bytes}}, or {event = \"request\", ok = false, method, url, why (network, denied, stopped: closed first, or a fault), its why's fields, call = {args (a body cut to its first 16 bytes), progress = {status (0: no response), millis, bytes, sent}}}");
	/**
	 * Requests' ends made on their threads, for the next tick to put in the log, in order. Its lock is held
	 * as a request is marked logged and its entry put here, and as a save looks at both: between the two, a
	 * save would have it neither way.
	 */
	private final java.util.concurrent.ConcurrentLinkedQueue<Map<String, Object>> ending = new java.util.concurrent.ConcurrentLinkedQueue<>();
	private final HttpExchange.Resolver resolver;
	/** Something happened on a request's thread since the last tick: its interrupt, at the next. */
	private final java.util.concurrent.atomic.AtomicBoolean news = new java.util.concurrent.atomic.AtomicBoolean();

	/** A request's kind, for a saved program's: a dead one after a load ({@link #lostRequest}). */
	public static final String REQUEST_KIND = "modularcomputers.request";

	/** What a request a saved program held is after a load: its connection is gone, and it says so. */
	public static Request lostRequest() {
		Request request = new Request(null, "", "", java.util.List.of(), 0);
		request.error = LOST;
		return request;
	}

	/** Why a request under way at a save failed, after the load: a connection doesn't outlast one. */
	private static final Failure LOST = Failure.network("connection_lost", null);

	/** A request: what's come of it, as its thread fills it in, for the program to read as any id's queues. */
	public static final class Request implements Handle {
		/** Its card (null: a load left it, and it never comes to anything). */
		private final InternetCard card;
		final String method;
		final String url;
		/** Its arguments as given, its body cut to its start; and its body's whole size. */
		final List<Object> given;
		final long sent;
		final long started = System.nanoTime();
		/** Its end is in the log (once: a close and its thread's end can meet). */
		final java.util.concurrent.atomic.AtomicBoolean logged = new java.util.concurrent.atomic.AtomicBoolean();
		private final int capacity = bodyBytes; // (the setting as the request starts)
		final BodyBuffer body = new BodyBuffer(capacity);
		volatile Map<String, Object> response;
		/** Its response has been read: nothing more comes of that queue. */
		private boolean headRead;
		volatile boolean ended;
		volatile Failure error;
		volatile long bytes;
		volatile boolean closed;
		HttpExchange exchange;

		private Request(InternetCard card, String method, String url, List<Object> given, long sent) {
			this.card = card;
			this.method = method;
			this.url = url;
			this.given = given;
			this.sent = sent;
		}

		/** Its thread has something for its program: its card's interrupt, at the next tick. */
		private void told() {
			card.news.set(true);
		}

		@Override
		public boolean isOpen() {
			return !closed;
		}

		@Override
		public List<DeviceQueue> queues() {
			return queues;
		}

		@Override
		public String persistKind() {
			return REQUEST_KIND;
		}

		/** Its program let go of it: it stops, as if closed. */
		@Override
		public void abandon() {
			end();
		}

		@Method(doc = "close(): stops the request: its connection closes, and what it had waiting goes")
		public Result close(Arguments args) {
			end();
			return Result.ok();
		}

		private void end() {
			if (closed) {
				return;
			}
			closed = true;
			if (card != null) {
				card.open.remove(this);
				exchange.close();
				if (!ended && error == null) {
					card.logged(this, true); // (closed before its end: stopped, as an action its program stopped)
				}
			}
		}

		private final List<DeviceQueue> queues = List.of(new DeviceQueue() {
			@Override
			public String name() {
				return HEAD;
			}

			@Override
			public boolean lossless() {
				return true;
			}

			@Override
			public long capacity() {
				return 1;
			}

			@Override
			public long used() {
				return response != null && !headRead ? 1 : 0;
			}

			@Override
			public String doc() {
				return "one item, its response: {status, message, headers (by name, in lower case)}; a read fails with why the request did, {why, ...}: network, denied";
			}

			@Override
			public Result read(long max) {
				if (headRead) {
					return Result.fail(Failure.badState(HEAD, "read", "unread")); // (nothing more will ever come of it)
				}
				if (response == null) {
					return error != null ? Result.fail(error) : Result.ok((Object) null);
				}
				headRead = true;
				Map<String, Object> head = new LinkedHashMap<>();
				head.put("seq", card.queues.next()); // (its card's counter: a handle has none of its own)
				head.putAll(response);
				return Result.ok(head);
			}

			/** A failure too is something to read, as poll(2)'s POLLERR. */
			@Override
			public boolean ready() {
				return !headRead && (response != null || error != null);
			}
		}, new DeviceQueue() {
			@Override
			public String name() {
				return BODY;
			}

			@Override
			public boolean lossless() {
				return true;
			}

			@Override
			public long capacity() {
				return capacity;
			}

			@Override
			public long used() {
				return body.size();
			}

			@Override
			public String doc() {
				return "its body's bytes as they come (full, the download waits), \"\" at its end; a read fails with why the request did, once it has given what came first, {why, ...}: network, denied";
			}

			@Override
			public Result read(long max) {
				boolean over = ended; // (looked at first: what its thread puts before its end is never missed)
				Failure why = error;
				String data = body.take(max);
				if (data != null) {
					card.power.charge(com.payonel.modularcomputers.config.ModConfig.costs().internetData() * (int) Math.ceilDiv(data.length(), DATA_UNIT));
					return Result.ok(data);
				}
				return why != null ? Result.fail(why) : Result.ok(over ? "" : null);
			}

			/** Its end and its failure too, for as long as it's open, as a file at its end is always readable. */
			@Override
			public boolean ready() {
				return used() > 0 || ended || error != null;
			}
		});
	}

	public InternetCard() {
		this(HttpExchange.SYSTEM);
	}

	/** One with its own way of resolving names (a test's). */
	public InternetCard(HttpExchange.Resolver resolver) {
		super(CardKind.INTERNET);
		this.resolver = resolver;
	}

	/** Where the server's settings come from. */
	public static void policyFrom(Supplier<InternetPolicy> settings) {
		policy = settings;
	}

	@Method(doc = "request(url[, method[, headers[, body]]]): starts an HTTP or HTTPS request (GET, or POST with a body; headers a table); returns its handle, or false and why, {why, ...}: bad_argument, denied or limit. Read its queues, head and body, and close it (its close) when done")
	public Result request(Arguments args) {
		if (!policy.get().enabled()) {
			return Result.fail(Failure.denied("disabled", ""));
		}
		InternetLimits limits = com.payonel.modularcomputers.config.ModConfig.internetLimits(); // (the settings as the request starts)
		if (InternetLimits.reached(open.size(), limits.perCard())) {
			return Result.fail(Failure.limit("open_requests", limits.perCard()));
		} else if (InternetLimits.reached(RUNNING.get(), limits.perServer())) {
			return Result.fail(Failure.limit("server_requests", limits.perServer())); // (the server's, every card's: no device's news ends it, so not busy)
		}
		String url = args.checkString(0);
		String method = args.get(1) instanceof String verb ? verb : null;
		Map<String, String> headers = new LinkedHashMap<>();
		if (args.get(2) instanceof Map<?, ?> given) {
			given.forEach((name, value) -> headers.put(String.valueOf(name), String.valueOf(value)));
		}
		byte[] body = args.get(3) instanceof String text ? text.getBytes(StandardCharsets.ISO_8859_1) : null;
		List<Object> given = new java.util.ArrayList<>(DeviceQueues.given(args.values()));
		if (given.size() > 3 && given.get(3) instanceof String text && text.length() > BODY_KEPT) {
			given.set(3, text.substring(0, BODY_KEPT)); // (the log keeps its start, not the whole body)
		}
		Request request = new Request(this, method != null ? method.toUpperCase(java.util.Locale.ROOT) : body == null ? "GET" : "POST", url,
			java.util.Collections.unmodifiableList(given), body == null ? 0 : body.length);
		try {
			request.exchange = HttpExchange.of(url, method, headers, body, policy.get(), limits, resolver, listener(request));
		} catch (com.payonel.modularcomputers.internet.HttpExchange.Refused e) {
			return Result.fail(e.failure());
		}
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().internetRequest());
		open.add(request);
		RUNNING.incrementAndGet();
		THREADS.execute(() -> {
			try {
				request.exchange.run();
			} finally {
				RUNNING.decrementAndGet();
			}
		});
		return Result.ok(request);
	}

	/** What a request's thread tells it. */
	private HttpExchange.Listener listener(Request request) {
		return new HttpExchange.Listener() {
			@Override
			public void response(int status, String message, Map<String, String> headers) {
				Map<String, Object> response = new LinkedHashMap<>();
				response.put("status", (long) status);
				response.put("message", message);
				response.put("headers", new LinkedHashMap<String, Object>(headers));
				request.response = response;
				request.told();
			}

			@Override
			public boolean data(byte[] bytes) throws InterruptedException {
				// As much as there's room for at once, the rest as the program reads (closed: it stops).
				return request.body.put(new String(bytes, StandardCharsets.ISO_8859_1), request::isOpen, ROOM_MILLIS, put -> {
					request.bytes += put; // (its download's thread alone writes it)
					request.told();
				});
			}

			@Override
			public void end() {
				request.ended = true;
				logged(request, false);
				request.told();
			}

			@Override
			public void failed(Failure why) {
				request.error = why;
				logged(request, false);
				request.told();
			}
		};
	}

	/** A request ended (done, failed, or {@code stopped} by its program): its entry in the access log, as a command's end. */
	private void logged(Request request, boolean stopped) {
		synchronized (ending) {
			if (!request.logged.compareAndSet(false, true)) {
				return;
			}
			ending.add(entry(request, request.error, stopped)); // (the log's, at the next tick: it's the server thread's)
		}
		news.set(true);
	}

	/** A request's entry in the access log, ended so. */
	private static Map<String, Object> entry(Request request, Failure error, boolean stopped) {
		Object status = request.response != null ? request.response.get("status") : null;
		Map<String, Object> measures = new LinkedHashMap<>();
		measures.put("status", status != null ? status : 0L); // (0: no response came)
		measures.put("millis", (System.nanoTime() - request.started) / 1_000_000);
		measures.put("bytes", request.bytes);
		Map<String, Object> entry;
		if (error == null && !stopped) {
			entry = DeviceQueues.done(REQUEST, measures);
		} else {
			measures.put("sent", request.sent);
			Map<String, Object> call = DeviceQueues.call(request.given, measures);
			entry = error != null ? DeviceQueues.failed(REQUEST, error, call) : DeviceQueues.stoppedEnd(REQUEST, call);
		}
		Map<String, Object> said = new LinkedHashMap<>();
		said.put("event", entry.remove("event"));
		said.put("ok", entry.remove("ok"));
		said.put("method", request.method); // (what it is, always: never only in its call, the user's)
		said.put("url", DeviceQueues.logged(request.url));
		said.putAll(entry);
		return said;
	}

	/** Each server tick (its block's): its interrupt, for news that came on its requests' threads. */
	public void tick() {
		for (Map<String, Object> ended; (ended = ending.poll()) != null; ) {
			queues.record(ended);
		}
		if (news.getAndSet(false)) {
			line.raise();
		}
	}

	@Override
	public List<DeviceQueue> queues() {
		return queues.list();
	}

	@Override
	public BusPower power() {
		return power;
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	/**
	 * Its log's entries waiting, those on their way to it, and an end for each request under way: a
	 * connection doesn't outlast a load, so in the saved world it was lost (in this one it goes on).
	 */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		List<Map<String, Object>> coming;
		synchronized (ending) {
			coming = new java.util.ArrayList<>(ending);
			for (Request request : open) {
				if (!request.logged.get()) {
					coming.add(entry(request, LOST, false));
				}
			}
		}
		queues.save(saved, coming);
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
	}

	/** Everything stops: its requests close, what they had goes. */
	private void closeAll() {
		closeOpen();
		synchronized (ending) {
			ending.clear(); // (with those being put there now: none is made after, all marked logged)
		}
		queues.clear();
	}

	/** Its requests close, saying nothing in the log: whoever closes them has said it, or has nobody to tell. */
	private void closeOpen() {
		open.forEach(request -> {
			request.logged.set(true); // (its thread may still be ending: never in the next program's log)
			request.closed = true;
			request.exchange.close();
		});
		open.clear();
	}

	/** Its computer unloads: a connection doesn't outlast that, so each request under way is lost, as {@link #saved} says it, and its log stays. */
	@Override
	public void suspend() {
		synchronized (ending) {
			for (Map<String, Object> ended; (ended = ending.poll()) != null; ) {
				queues.record(ended);
			}
			for (Request request : open) {
				if (request.logged.compareAndSet(false, true)) {
					queues.record(entry(request, LOST, false));
				}
			}
		}
		closeOpen();
		super.suspend();
		queues.suspend();
	}

	@Override
	public boolean kept() {
		return queues.kept();
	}

	@Override
	public com.payonel.modularcomputers.bus.LastBus lastBus() {
		return queues.lastBus();
	}

	@Override
	protected void dropData() {
		closeAll();
	}

	@Override
	public void powerOff() {
		closeAll();
	}
}
