package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Failure;
import com.payonel.modularcomputers.runtime.Handle;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What an internet card's {@code request} and {@code connect} answer: an id as any, for what's under
 * way on threads of its own. Nothing of it waits, and each action on it is as a device's (the user's):
 * its call answers a number, and its result, in {@code actions}, says it. The start is one (the
 * response came; connected), its {@code close} the other. {@code data} is what comes, as bytes:
 * {@code ""} at the end, or why it broke.
 */
public abstract class InternetHandle implements Handle {
	static final String CLOSE = "close";
	/** At most: its start's result and its close's. */
	private static final int ACTIONS = 2;
	/** What's kept of one: its start's result isn't read yet; it was closed, and that result isn't. */
	private static final byte START_OWED = 1;
	private static final byte CLOSE_OWED = 2;
	/** Its card (null: a load left it, and nothing more comes of it). */
	final InternetCard card;
	/** Its start's arguments as given (a body cut to its start). */
	private final List<Object> given;
	private final long started = System.nanoTime();
	private final int capacity;
	private final BodyBuffer came;
	/** Its start's number, its close's. */
	private long action;
	private long closeAction;
	/** Its entry is in the card's log (once: a close and its thread's end can meet). */
	final AtomicBoolean logged = new AtomicBoolean();
	/** What its threads have to say, for the next tick to number and queue, in order. */
	private final ConcurrentLinkedQueue<Map<String, Object>> coming = new ConcurrentLinkedQueue<>();
	private final ArrayDeque<Map<String, Object>> results = new ArrayDeque<>();
	/** Its start's result has been said, one way or the other. */
	private boolean begun;
	/** Nothing more comes: its data is at its end. */
	volatile boolean ended;
	volatile Failure error;
	/** Its program closed it. */
	volatile boolean closing;
	/** Its close's result has been said: nothing more happens on it. */
	private volatile boolean over;
	/** It's no use any more: its close's result is read, its program let go of it, or its card stopped. */
	private volatile boolean gone;
	private volatile byte owed = START_OWED;

	InternetHandle(InternetCard card, List<Object> given, int capacity) {
		this.card = card;
		this.given = given;
		this.capacity = capacity;
		this.came = new BodyBuffer(capacity);
	}

	/** One a load left: what it still owed its program fails with {@code why}, as its calls do. */
	InternetHandle(byte[] kept, Failure why) {
		this(null, List.of(), 0);
		this.error = why;
		this.owed = kept.length == 0 ? 0 : kept[0];
		this.closing = (owed & CLOSE_OWED) != 0;
	}

	/** The method that started it: its result's event, and its log entry's. */
	abstract String method();

	/** Who it's with, for the log: always there, never only in its call (the user's). */
	abstract Map<String, Object> who();

	/** What the log says of one that went well. */
	abstract Map<String, Object> measures();

	/** How far it got, for a result that failed or was stopped. */
	abstract Map<String, Object> progress();

	/** Its program closed it: ends with {@link #closed}, now or later. */
	abstract void finish();

	/** What it does on its threads ends at once. Server thread. */
	abstract void abort();

	/** What it holds goes back: it's over. Server thread. */
	void release() {
	}

	/** Something of its own its threads said (no action's result), numbered. */
	void event(Map<String, Object> event) {
		throw new IllegalStateException("no events: " + event);
	}

	/** Its card's: it starts now. Its number. */
	long begin() {
		return action = card.next();
	}

	long millis() {
		return (System.nanoTime() - started) / 1_000_000;
	}

	/** How its start ended: done, its result {@code done} (null: none); why it failed; or {@code stopped} by its close. */
	private Map<String, Object> start(Failure why, boolean stopped, Object done) {
		if (why == null && !stopped) {
			return DeviceQueues.done(method(), done);
		}
		Map<String, Object> call = DeviceQueues.call(given, progress());
		return why != null ? DeviceQueues.failed(method(), why, call) : DeviceQueues.stoppedEnd(method(), call);
	}

	/** An end with its action's number after its event, and what else there is to say after its ok. */
	private static Map<String, Object> ofAction(Map<String, Object> end, long action, Map<String, Object> who) {
		Map<String, Object> said = new LinkedHashMap<>();
		said.put("event", end.remove("event"));
		said.put("action", action);
		said.put("ok", end.remove("ok"));
		said.putAll(who);
		said.putAll(end);
		return said;
	}

	/** Its entry in its card's log: how it went, with who. */
	Map<String, Object> entry(Failure why, boolean stopped) {
		return ofAction(start(why, stopped, measures()), action, who());
	}

	/** Each tick of its card's: what its threads said goes into its queues. True once nothing more will come. */
	boolean settled() {
		boolean last = over; // (looked at first: what comes before its end is never left behind)
		for (Map<String, Object> item; (item = coming.poll()) != null; ) {
			Map<String, Object> numbered = new LinkedHashMap<>();
			numbered.put("seq", card.next());
			numbered.putAll(item);
			if (item.containsKey("action")) {
				results.add(numbered);
			} else {
				event(numbered);
			}
		}
		if (last) {
			release();
		}
		return last;
	}

	/** Server thread: its card stopped, or its computer unloads. It ends at once, saying nothing. */
	void cut() {
		gone = true;
		abort();
		release();
	}

	void say(Map<String, Object> item) {
		coming.add(item);
		card.told();
	}

	// Its threads'.

	/** Its start's result, once: a close as it starts and its thread can meet. */
	synchronized void begun(Failure why, boolean stopped, Object done) {
		if (begun) {
			return;
		}
		begun = true;
		say(ofAction(start(why, stopped, done), action, Map.of()));
	}

	/** Puts what came where its program reads it, waiting for room for what doesn't fit: false once nobody will. */
	boolean put(byte[] bytes) throws InterruptedException {
		return came.put(new String(bytes, StandardCharsets.ISO_8859_1), () -> !closing && !gone, InternetCard.ROOM_MILLIS, this::came);
	}

	/** So many bytes more are there to read. */
	void came(int bytes) {
		card.told();
	}

	/** Its close's result: done, or why what it had still to send didn't go, {@code progress} what did. */
	void closed(Failure why, Map<String, Object> progress) {
		begun(null, true, null); // (closed as it started)
		say(ofAction(why == null ? DeviceQueues.done(CLOSE, null) : DeviceQueues.failed(CLOSE, why, DeviceQueues.call(List.of(), progress)),
			closeAction, Map.of()));
		over = true;
	}

	// Its program's.

	@Override
	public boolean isOpen() {
		return !gone;
	}

	@Override
	public byte[] persisted() {
		return new byte[] {owed};
	}

	/** Its program let go of it: it closes, as a process's files do as it ends, and nobody reads how that went. */
	@Override
	public void abandon() {
		if (!closing && !gone && card != null) {
			close();
		}
		gone = true;
	}

	@Method(doc = "close(): closes it: a request stops, a connection sends what it has still to send first; what came and wasn't read goes. Returns its number, its result in actions: {event = \"close\", action, ok = true}, or why what was still to send didn't go")
	public Result close(Arguments args) {
		if (card == null && !closing) {
			gone = true;
			return Result.fail(error); // (a load left it: there's nothing to close)
		}
		return closing ? Result.fail(Disk.CLOSED) : Result.ok(close());
	}

	private long close() {
		closeAction = card.next();
		owed |= CLOSE_OWED;
		closing = true;
		finish();
		return closeAction;
	}

	final DeviceQueue actions = new DeviceQueue() {
		@Override
		public String name() {
			return ACTIONS;
		}

		@Override
		public boolean lossless() {
			return true;
		}

		@Override
		public long capacity() {
			return InternetHandle.ACTIONS;
		}

		@Override
		public long used() {
			return results.size();
		}

		@Override
		public String doc() {
			return "how its start went, then its close: {seq, event (the method), action (the number its call gave), ok = true}, a request's with its response in result = {status, message, headers (by name, in lower case)}; or {seq, event, action, ok = false, why (network, denied, stopped: closed first, or a fault), its why's fields, call = {args, progress}}";
		}

		@Override
		public Result read(long max) {
			Map<String, Object> end = results.poll();
			if (end == null && (card != null || owed == 0)) {
				return Result.ok((Object) null);
			}
			boolean last = end == null ? (owed & START_OWED) == 0 : CLOSE.equals(end.get("event"));
			owed &= (byte) ~(last ? CLOSE_OWED : START_OWED);
			gone |= last;
			return end != null ? Result.ok(end) : Result.fail(error); // (after a load: what it owed is lost with it)
		}

		@Override
		public boolean ready() {
			return used() > 0 || card == null && owed != 0;
		}
	};

	final DeviceQueue data = new DeviceQueue() {
		@Override
		public String name() {
			return DATA;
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
			return closing ? 0 : came.size();
		}

		@Override
		public String doc() {
			return "what comes, as bytes: a request's body, or what a connection's other end sends (full, they wait), \"\" at the end; a read fails with why it broke, or never started, once it has given what came first, {why, ...}: network, denied";
		}

		@Override
		public Result read(long max) {
			if (closing) {
				return Result.fail(Disk.CLOSED);
			}
			boolean done = ended; // (looked at first: what its thread puts before its end is never missed)
			Failure why = error;
			String data = came.take(max);
			if (data != null) {
				card.chargeData(data.length());
				return Result.ok(data);
			}
			return done ? Result.ok("") : why != null ? Result.fail(why) : Result.ok((Object) null);
		}

		/** Its end and its failure too, for as long as it's open, as a file at its end is always readable. */
		@Override
		public boolean ready() {
			return !closing && (used() > 0 || ended || error != null);
		}
	};
}
