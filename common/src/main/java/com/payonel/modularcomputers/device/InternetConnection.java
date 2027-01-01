package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.internet.InternetLimits;
import com.payonel.modularcomputers.internet.TcpConnection;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Failure;
import com.payonel.modularcomputers.runtime.Handle;
import com.payonel.modularcomputers.runtime.MemoryAccount;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * A TCP connection an internet card opened ({@link InternetCard#connect}), for its program to use as
 * any id. Nothing of it waits: its {@code actions} queue says how connecting went, and later how its
 * close did (once all it had to send has gone); {@code data} gives what comes, "" once the other end
 * has closed, or why it broke; {@code write} takes what there's room for, and {@code events} says when
 * there's room again. What it holds each way is its program's memory, given back once it's over.
 */
public final class InternetConnection extends InternetCard.Started implements Handle, TcpConnection.Listener {
	/** A connection's kind, for a saved program's: a dead one after a load. */
	public static final String KIND = "modularcomputers.connection";
	private static final String CLOSE = "close";
	/** At most: its connect's end and its close's. */
	private static final int ACTIONS = 2;
	/** What's kept of one: its connect's end isn't read yet; it was closed, and that end isn't. */
	private static final byte CONNECT_OWED = 1;
	private static final byte CLOSE_OWED = 2;
	/** Its card (null: a load left it, and nothing more comes of it). */
	private final InternetCard card;
	private final String host;
	private final long port;
	private final boolean tls;
	private final MemoryAccount account;
	private final int capacity;
	private final BodyBuffer came;
	TcpConnection tcp;
	/** What it holds of its program's memory. Server thread. */
	private long charged;
	/** What its threads have to say, for the next tick to number and queue, in order. */
	private final ConcurrentLinkedQueue<Map<String, Object>> coming = new ConcurrentLinkedQueue<>();
	private final ArrayDeque<Map<String, Object>> ends = new ArrayDeque<>();
	/** How full what it has to send is, as last said; and how many of those went unread. */
	private Map<String, Object> latest;
	private long lost;
	/** Its connect's end has come (one way or the other). */
	private boolean tried;
	/** Nothing more comes from the other end. */
	private volatile boolean ended;
	private volatile Failure error;
	/** Its program closed it. */
	private volatile boolean closing;
	/** Its close's end has come: nothing more happens on it. */
	private volatile boolean over;
	/** It's no use any more: its close's end is read, or its card or its program stopped. */
	private volatile boolean gone;
	private volatile byte owed = CONNECT_OWED;

	InternetConnection(InternetCard card, String host, long port, boolean tls, List<Object> given, MemoryAccount account, InternetLimits limits) {
		super(given);
		this.card = card;
		this.host = host;
		this.port = port;
		this.tls = tls;
		this.account = account;
		this.capacity = limits.connectionBytes();
		this.came = new BodyBuffer(capacity);
	}

	/** One a load left: what it still owed its program fails with {@code why}. */
	InternetConnection(byte[] kept, Failure why) {
		super(List.of());
		this.card = null;
		this.host = "";
		this.port = 0;
		this.tls = false;
		this.account = MemoryAccount.UNLIMITED;
		this.capacity = 0;
		this.came = new BodyBuffer(0);
		this.error = why;
		this.owed = kept.length == 0 ? 0 : kept[0];
		this.closing = (owed & CLOSE_OWED) != 0;
	}

	/** Takes what it holds, both ways, from its program's memory: false, and nothing taken, without room. */
	boolean charge() {
		long bytes = 2L * capacity;
		if (!account.charge(bytes)) {
			return false;
		}
		charged = bytes;
		return true;
	}

	private void release() {
		account.release(charged);
		charged = 0;
	}

	// Its card's.

	@Override
	Map<String, Object> entry(Failure error, boolean stopped) {
		Map<String, Object> who = new LinkedHashMap<>();
		who.put("host", DeviceQueues.logged(host));
		who.put("port", port);
		who.put("tls", tls);
		return InternetCard.entry(InternetCard.connectEnd(this, error, stopped, Map.of("millis", millis())), who);
	}

	/** Server thread. */
	@Override
	void cut() {
		gone = true;
		tcp.abort();
		release();
	}

	/** Each tick of its card's: what its threads said goes into its queues. True once nothing more will come, its memory given back. */
	boolean settled() {
		boolean last = over; // (looked at first: what comes before its end is never left behind)
		for (Map<String, Object> item; (item = coming.poll()) != null; ) {
			Map<String, Object> numbered = new LinkedHashMap<>();
			numbered.put("seq", card.next());
			numbered.putAll(item);
			if (item.containsKey("ok")) {
				ends.add(numbered);
				continue;
			}
			lost += latest != null ? 1 : 0;
			latest = numbered;
		}
		if (last) {
			release();
		}
		return last;
	}

	private void say(Map<String, Object> item) {
		coming.add(item);
		card.told();
	}

	// Its threads'.

	@Override
	public void connected() {
		tried(null, false);
	}

	/** Its connect's end, once: a close as it connects and its thread can meet. */
	private synchronized void tried(Failure why, boolean stopped) {
		if (tried) {
			return;
		}
		tried = true;
		card.connected(this, why, stopped);
		say(InternetCard.connectEnd(this, why, stopped, null));
	}

	@Override
	public boolean data(byte[] bytes) throws InterruptedException {
		return came.put(new String(bytes, StandardCharsets.ISO_8859_1), () -> !closing && !gone, InternetCard.ROOM_MILLIS, put -> card.told());
	}

	@Override
	public void end() {
		ended = true;
		card.told();
	}

	@Override
	public void unsent(int bytes) {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("event", "buffer");
		event.put("used", (long) bytes);
		event.put("capacity", (long) capacity);
		say(event);
	}

	@Override
	public void failed(Failure why) {
		error = why;
		tried(why, false);
		card.told();
	}

	@Override
	public void closed(Failure why, long sent) {
		tried(null, true); // (closed as it connected)
		say(why == null ? DeviceQueues.done(CLOSE, null) : DeviceQueues.failed(CLOSE, why, DeviceQueues.call(List.of(), Map.of("sent", sent))));
		over = true;
	}

	// Its program's.

	@Override
	public boolean isOpen() {
		return !gone;
	}

	@Override
	public String persistKind() {
		return KIND;
	}

	@Override
	public byte[] persisted() {
		return new byte[] {owed};
	}

	/** Its program let go of it: it closes, as a process's sockets do as it ends. */
	@Override
	public void abandon() {
		begin();
	}

	@Method(doc = "write(data): gives it bytes to send; returns how many it took (fewer, or 0, when it has no room, or isn't connected yet: its events say when there's room again), or false and why it broke")
	public Result write(Arguments args) {
		String data = args.checkString(0);
		if (closing) {
			return Result.fail(Disk.CLOSED);
		} else if (error != null) {
			return Result.fail(error);
		}
		int took = tcp.write(data);
		card.chargeData(took);
		return Result.ok((long) took);
	}

	@Method(doc = "close(): closes it: what it's still to send goes first, and its actions say when it has; what came and wasn't read goes. Still connecting, it gives that up")
	public Result close(Arguments args) {
		begin();
		return Result.ok();
	}

	private void begin() {
		if (closing || gone) {
			return;
		}
		owed |= CLOSE_OWED;
		closing = true;
		if (card != null) {
			tcp.close();
		}
	}

	@Override
	public List<DeviceQueue> queues() {
		return queues;
	}

	private final List<DeviceQueue> queues = List.of(new DeviceQueue() {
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
			return InternetConnection.ACTIONS;
		}

		@Override
		public long used() {
			return ends.size();
		}

		@Override
		public String doc() {
			return "how connecting went, then its close: {seq, event = \"connect\" or \"close\", ok = true}, or {seq, event, ok = false, why (network, denied, stopped: closed while it connected, or a fault), its why's fields, call = {args, progress}}";
		}

		@Override
		public Result read(long max) {
			Map<String, Object> end = ends.poll();
			if (end == null && (card != null || owed == 0)) {
				return Result.ok((Object) null);
			}
			boolean last = end == null ? (owed & CONNECT_OWED) == 0 : CLOSE.equals(end.get("event"));
			owed &= (byte) ~(last ? CLOSE_OWED : CONNECT_OWED);
			gone |= last;
			return end != null ? Result.ok(end) : Result.fail(error); // (after a load: what it owed is lost with it)
		}

		@Override
		public boolean ready() {
			return used() > 0 || card == null && owed != 0;
		}
	}, new DeviceQueue() {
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
			return "what comes, as bytes (full, the other end waits), \"\" once the other end has closed; a read fails with why it broke, or didn't connect, once it has given what came first, {why, ...}: network, denied";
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
	}, new DeviceQueue() {
		@Override
		public String name() {
			return EVENTS;
		}

		@Override
		public boolean lossless() {
			return false;
		}

		@Override
		public long capacity() {
			return 1;
		}

		@Override
		public long used() {
			return latest == null ? 0 : 1;
		}

		@Override
		public String doc() {
			return "how full what it has to send is, as it falls to half and as it empties: {seq, event = \"buffer\", used, capacity}, in bytes; only the last waits";
		}

		@Override
		public Result read(long max) {
			Map<String, Object> event = latest;
			if (event != null && lost > 0) {
				event.put("lost", lost);
			}
			latest = null;
			lost = 0;
			return Result.ok((Object) event);
		}
	});
}
