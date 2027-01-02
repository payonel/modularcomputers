package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.internet.HttpExchange;
import com.payonel.modularcomputers.internet.InternetLimits;
import com.payonel.modularcomputers.internet.InternetPolicy;
import com.payonel.modularcomputers.internet.TcpConnection;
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
 * ({@link InternetHandle}, the user's, 2026-12-30: as an open file is), which works wherever a
 * device's id does, and its number: its result, in the handle's {@code actions}, is its status and
 * headers once they've come, or why it failed; its {@code data} is its body as it comes ("" at its
 * end); its {@code close} stops it. Each request runs on a thread of its own
 * ({@link HttpExchange}, which keeps it to the public internet: {@link InternetPolicy}); its body
 * waits in the card, at most its setting's worth a request ({@code internet.response_buffer_kib}), and a request whose next piece
 * finds no room waits (the handshake: nothing dropped), so a download goes at the program's pace.
 * At most so many requests at a time, a card and on the server ({@code internet.requests_per_card},
 * {@code internet.requests_per_server}: {@link InternetLimits}, the server's settings).
 * {@link #connect} gives a raw TCP connection's handle the same way ({@link InternetConnection}), TLS's
 * too; it's a request while it connects, and counted as one only then. {@link #listen} gives a listener's
 * ({@link InternetListener}), which takes connections from others on a port of the server's, and {@link #openUdp}
 * a UDP port's ({@link InternetUdp}), if the server's settings allow those.
 * <p>
 * Its own queue, {@code events}, is its access log, as a web server's: each request as it ends, as a
 * command's end (the user's, 2026-11-05: a request is a command over time), its method and URL
 * always, and its number, then how it went: {@code {event = "request", action, ok = true, method, url, result = {status,
 * millis, bytes}}}, or {@code {event = "request", action, ok = false, method, url, why, ...its fields, call
 * = {args, progress = {status, millis, bytes, sent}}}} (its why flat, as an end's; stopped when its
 * program closed it first; its call the arguments as given, a body cut to {@link #BODY_KEPT} bytes).
 * A connection's entry is its {@code connect}'s end, with its host, port and tls; a listener's and a UDP
 * port's, their {@code listen}'s and {@code openUdp}'s, with the port.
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
	/** And a connection's: how connecting went. */
	public static final String CONNECT = "connect";
	/** A body's bytes a failed request's call keeps (the user's: its start, enough to tell which; its size is the progress's sent). */
	public static final int BODY_KEPT = 16;
	/** What its ports are opened by: one that takes connections, and one for UDP. Each in the log as it's opened, or wasn't. */
	public static final String LISTEN = "listen";
	public static final String OPEN_UDP = "openUdp";
	/** The card's part, as an internal error names it. */
	private static final String PART = "internet";
	/** How many bytes of a body cost its data cost ({@code power.cost.internet.data}; a part of them costs it whole): 4 KiB. */
	public static final int DATA_UNIT = 4096;
	/** How long what's downloaded waits for room before looking again whether its request was closed, in milliseconds. */
	static final long ROOM_MILLIS = 100;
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
	/** Under way, as its limit counts them: its requests till they're closed, its connections while they connect. */
	private final Set<InternetHandle> open = ConcurrentHashMap.newKeySet();
	/** Its requests and connections, from their start till they're closed and have said so. */
	private final Set<InternetHandle> handles = ConcurrentHashMap.newKeySet();
	/**
	 * Its access log, kept as a device's events are (the user's): a window, its oldest going past its
	 * capacity, the next entry saying how many as lost. Server thread only: entries made on a
	 * request's thread wait in {@link #ending} for the next tick.
	 */
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.INTERNET, line, this::changed, this::isAccepting)
		.withEvents("its access log: each request as it ended and each connection as it connected or didn't, a program's or another's, action the number its call gave: {event = \"connect\", action, ok = true, host, port, tls, result = {millis}}; {event = \"listen\" or \"openUdp\", action, ok = true, port, result = {millis}}; {event = \"request\", action, ok = true, method, url, result = {status, millis, bytes}}, or {event = \"request\", action, ok = false, method, url, why (network, denied, stopped: closed first, or a fault), its why's fields, call = {args (a body cut to its first 16 bytes), progress = {status (0: no response), millis, bytes, sent}}}");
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

	/** A request a saved program held, after a load: its connection is gone, and it says so. */
	public static Request lostRequest(byte[] kept) {
		return new Request(kept, LOST);
	}

	/** Why a request under way at a save failed, after the load: a connection doesn't outlast one. */
	private static final Failure LOST = Failure.network("connection_lost", null);

	/** A connection a saved program held, after a load: it's gone, and says so. */
	public static InternetConnection lostConnection(byte[] kept) {
		return new InternetConnection(kept, LOST);
	}

	/** A listener a saved program held, after a load: gone, as a connection is. */
	public static InternetListener lostListener(byte[] kept) {
		return new InternetListener(kept, LOST);
	}

	/** And a UDP port. */
	public static InternetUdp lostUdp(byte[] kept) {
		return new InternetUdp(kept, LOST);
	}

	/** A request: its start's result is its response's status and headers, its data its body as it comes. */
	public static final class Request extends InternetHandle implements HttpExchange.Listener {
		private final String verb;
		private final String url;
		/** Its own body's whole size. */
		private final long sent;
		/** Its response's status (0: none came). */
		private volatile long status;
		/** How much of its body has come. */
		private volatile long bytes;
		private HttpExchange exchange;

		private Request(InternetCard card, String verb, String url, List<Object> given, long sent) {
			super(card, given, bodyBytes); // (the setting as the request starts)
			this.verb = verb;
			this.url = url;
			this.sent = sent;
		}

		private Request(byte[] kept, Failure why) {
			super(kept, why);
			this.verb = "";
			this.url = "";
			this.sent = 0;
		}

		@Override
		String method() {
			return REQUEST;
		}

		@Override
		Map<String, Object> who() {
			Map<String, Object> who = new LinkedHashMap<>();
			who.put("method", verb);
			who.put("url", DeviceQueues.logged(url));
			return who;
		}

		@Override
		Map<String, Object> measures() {
			Map<String, Object> measures = new LinkedHashMap<>();
			measures.put("status", status);
			measures.put("millis", millis());
			measures.put("bytes", bytes);
			return measures;
		}

		@Override
		Map<String, Object> progress() {
			Map<String, Object> progress = measures();
			progress.put("sent", sent);
			return progress;
		}

		/** It stops: in the log too, if it hadn't ended. */
		@Override
		void finish() {
			synchronized (this) {
				if (!ended && error == null) {
					card.logged(this, null, true);
				}
				closed(null, Map.of());
			}
			exchange.close();
			card.finished(this);
		}

		@Override
		void abort() {
			exchange.close();
		}

		// Its thread's.

		@Override
		public void response(int status, String message, Map<String, String> headers) {
			this.status = status;
			Map<String, Object> response = new LinkedHashMap<>();
			response.put("status", (long) status);
			response.put("message", message);
			response.put("headers", new LinkedHashMap<String, Object>(headers));
			begun(null, false, response);
		}

		@Override
		public boolean data(byte[] bytes) throws InterruptedException {
			return put(bytes);
		}

		@Override
		void came(int bytes) {
			this.bytes += bytes; // (its download's thread alone writes it)
			super.came(bytes);
		}

		@Override
		public synchronized void end() {
			ended = true;
			card.logged(this, null, false);
			card.told();
		}

		@Override
		public synchronized void failed(Failure why) {
			error = why;
			card.logged(this, why, false);
			begun(why, false, null); // (its response had come: that was its result, and its data says why)
			card.told();
		}

		// Its program's.

		@Override
		public String persistKind() {
			return REQUEST_KIND;
		}

		@Override
		public List<DeviceQueue> queues() {
			return queues;
		}

		private final List<DeviceQueue> queues = List.of(actions, data);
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

	@Method(doc = "request(url[, method[, headers[, body]]]): starts an HTTP or HTTPS request (GET, or POST with a body; headers a table); returns its handle and its number at once, or false and why, {why, ...}: bad_argument, denied or limit. Its result, in the handle's actions, is the response: {status, message, headers}; the handle's data is its body; close it (its close) when done")
	public Result request(Arguments args) {
		if (!policy.get().enabled()) {
			return Result.fail(Failure.denied("disabled", ""));
		}
		InternetLimits limits = com.payonel.modularcomputers.config.ModConfig.internetLimits(); // (the settings as the request starts)
		Failure full = full(limits);
		if (full != null) {
			return Result.fail(full);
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
			request.exchange = HttpExchange.of(url, method, headers, body, policy.get(), limits, resolver, request);
		} catch (com.payonel.modularcomputers.internet.HttpExchange.Refused e) {
			return Result.fail(e.failure());
		}
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().internetRequest());
		return start(request, request.exchange);
	}

	@Method(doc = "connect(host, port[, tls]): opens a TCP connection (tls true: TLS, the host's certificate checked); returns its handle and its number at once, or false and why, {why, ...}: bad_argument, denied or limit. Its result, in the handle's actions, says how connecting went; write to it, read its data, and close it when done")
	public Result connect(Arguments args) {
		InternetPolicy policy = InternetCard.policy.get();
		if (!policy.enabled() || !policy.tcp()) {
			return Result.fail(Failure.denied("disabled", policy.enabled() ? CONNECT : ""));
		}
		InternetLimits limits = com.payonel.modularcomputers.config.ModConfig.internetLimits(); // (the settings as it starts)
		Failure full = full(limits);
		if (full != null) {
			return Result.fail(full);
		}
		String host = args.checkString(0);
		long port = args.checkInteger(1);
		boolean tls = args.optBoolean(2, false);
		InternetConnection connection = new InternetConnection(this, host, port, tls, DeviceQueues.given(args.values()), args.account(), limits);
		try {
			connection.tcp = TcpConnection.of(host, port, tls, policy, limits, resolver, connection);
		} catch (HttpExchange.Refused e) {
			return Result.fail(e.failure());
		}
		if (!connection.charge()) {
			return Result.fail(Failure.limit("memory", args.account().limit()));
		}
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().internetRequest());
		return start(connection, connection.tcp);
	}

	@Method(doc = "listen(port): takes TCP connections other computers open to a port of the server's; returns its handle and its number at once, or false and why, {why, ...}: bad_argument, or denied (disabled; port: not one the server gives). Its result, in the handle's actions, says whether it has the port (network port_in_use: another has). The handle's events say a connection waits, its accept takes it; close it when done")
	public Result listen(Arguments args) {
		InternetPolicy policy = InternetCard.policy.get();
		long port = args.checkInteger(0);
		Failure refused = !policy.enabled() || !policy.listen() ? Failure.denied("disabled", policy.enabled() ? LISTEN : "") : policy.notGiven(port);
		if (refused != null) {
			return Result.fail(refused);
		}
		InternetLimits limits = com.payonel.modularcomputers.config.ModConfig.internetLimits(); // (the settings as it starts)
		InternetListener listener = new InternetListener(this, port, DeviceQueues.given(args.values()), limits);
		return bind(listener, () -> {
			listener.listening = new com.payonel.modularcomputers.internet.TcpPort((int) port, policy, limits.backlog(), listener::came);
			listener.listening.start();
			return null;
		});
	}

	@Method(doc = "openUdp([port]): opens a UDP port of the server's (one it picks, without one given); returns its handle and its number at once, or false and why, {why, ...}: bad_argument, denied (disabled; port: not one the server gives) or limit (memory). Its result, in the handle's actions, says which it has, {port}, or that another has it (network port_in_use). The handle's send sends a datagram, its data is those that come; close it when done")
	public Result openUdp(Arguments args) {
		InternetPolicy policy = InternetCard.policy.get();
		long port = args.optInteger(0, 0);
		Failure refused = !policy.enabled() || !policy.udp() ? Failure.denied("disabled", policy.enabled() ? OPEN_UDP : "")
			: args.get(0) == null ? null : policy.notGiven(port);
		if (refused != null) {
			return Result.fail(refused);
		}
		InternetUdp udp = new InternetUdp(this, DeviceQueues.given(args.values()), args.account(),
			com.payonel.modularcomputers.config.ModConfig.internetLimits()); // (the settings as it starts)
		if (!udp.charge()) {
			return Result.fail(Failure.limit("memory", args.account().limit()));
		}
		return bind(udp, () -> {
			udp.udp = new com.payonel.modularcomputers.internet.UdpPort((int) port, policy, resolver, udp);
			udp.udp.start();
			return Map.of("port", (long) udp.udp.port());
		});
	}

	/** Takes a port of the server's, its host answering at once: how that went is its start's result, and in the log. */
	private Result bind(InternetHandle handle, java.util.concurrent.Callable<Object> port) {
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().internetRequest());
		long number = handle.begin();
		handles.add(handle);
		Object result = null;
		Failure why = null;
		try {
			result = port.call();
		} catch (java.net.BindException e) {
			why = Failure.network("port_in_use", e);
		} catch (Exception e) {
			why = Failure.internalError(PART, e);
		}
		handle.error = why;
		logged(handle, why, false);
		handle.begun(why, false, result);
		return Result.ok(handle, number);
	}

	/** A connection a listener of its took: it starts, connected. */
	void accepted(InternetConnection connection, java.net.Socket socket, InternetLimits limits) {
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().internetRequest());
		connection.given();
		connection.tcp = TcpConnection.accepted(socket, limits, connection);
		handles.add(connection);
		connection.tcp.run();
	}

	/** Why nothing more can start now (as many under way as its card or the server may have), or null. */
	private Failure full(InternetLimits limits) {
		if (InternetLimits.reached(open.size(), limits.perCard())) {
			return Failure.limit("open_requests", limits.perCard());
		} else if (InternetLimits.reached(RUNNING.get(), limits.perServer())) {
			return Failure.limit("server_requests", limits.perServer()); // (the server's, every card's: no device's news ends it, so not busy)
		}
		return null;
	}

	/** Runs it on a thread of its own, one of those under way: it and its number, its call's answer. */
	private Result start(InternetHandle handle, Runnable run) {
		long number = handle.begin();
		handles.add(handle);
		open.add(handle);
		RUNNING.incrementAndGet();
		THREADS.execute(() -> {
			try {
				run.run();
			} finally {
				RUNNING.decrementAndGet();
			}
		});
		return Result.ok(handle, number);
	}

	/** One of those under way is no more: it's closed, or it's connected. */
	void finished(InternetHandle handle) {
		open.remove(handle);
	}

	/** One of its handles has something for its program: its interrupt, at the next tick. */
	void told() {
		news.set(true);
	}

	/** The next number of its counter, for an item of a handle's. */
	long next() {
		return queues.next();
	}

	/** What moving {@code bytes} costs. */
	void chargeData(long bytes) {
		power.charge(com.payonel.modularcomputers.config.ModConfig.costs().internetData() * (int) Math.ceilDiv(bytes, DATA_UNIT));
	}

	/** What was started ended (done, failed, or {@code stopped} by its program): its entry in the access log, as a command's end. */
	void logged(InternetHandle handle, Failure error, boolean stopped) {
		synchronized (ending) {
			if (!handle.logged.compareAndSet(false, true)) {
				return;
			}
			ending.add(handle.entry(error, stopped)); // (the log's, at the next tick: it's the server thread's)
		}
		news.set(true);
	}

	/** Each server tick (its block's): what its threads said goes into its queues, and its interrupt for it. */
	public void tick() {
		handles.removeIf(InternetHandle::settled);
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
			for (InternetHandle handle : open) {
				if (!handle.logged.get()) {
					coming.add(handle.entry(LOST, false));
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

	/** Everything stops: its requests and connections end, what they had goes. */
	private void closeAll() {
		closeOpen();
		synchronized (ending) {
			ending.clear(); // (with those being put there now: none is made after, all marked logged)
		}
		queues.clear();
	}

	/** Its requests and connections end at once, saying nothing in the log: whoever ends them has said it, or has nobody to tell. */
	private void closeOpen() {
		handles.forEach(handle -> {
			handle.logged.set(true); // (its thread may still be ending: never in the next program's log)
			handle.cut();
		});
		handles.clear();
		open.clear();
	}

	/** Its computer unloads: a connection doesn't outlast that (reset at once, what's unsent dropped), so each request under way is lost, as {@link #saved} says it, and its log stays. */
	@Override
	public void suspend() {
		synchronized (ending) {
			for (Map<String, Object> ended; (ended = ending.poll()) != null; ) {
				queues.record(ended);
			}
			for (InternetHandle handle : open) {
				if (handle.logged.compareAndSet(false, true)) {
					queues.record(handle.entry(LOST, false));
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
