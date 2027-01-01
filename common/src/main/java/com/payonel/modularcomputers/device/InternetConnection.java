package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.internet.InternetLimits;
import com.payonel.modularcomputers.internet.TcpConnection;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Failure;
import com.payonel.modularcomputers.runtime.MemoryAccount;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A TCP connection an internet card opened ({@link InternetCard#connect}), for its program to use as
 * any id ({@link InternetHandle}): its start's result says how connecting went, its close's comes once
 * all it had to send has gone; {@code write} takes what there's room for, and {@code events} says when
 * there's room again. What it holds each way is its program's memory, given back once it's over.
 */
public final class InternetConnection extends InternetHandle implements TcpConnection.Listener {
	/** A connection's kind, for a saved program's: a dead one after a load. */
	public static final String KIND = "modularcomputers.connection";
	private final String host;
	private final long port;
	private final boolean tls;
	private final MemoryAccount account;
	private final int capacity;
	TcpConnection tcp;
	/** What it holds of its program's memory. Server thread. */
	private long charged;
	/** How full what it has to send is, as last said; and how many of those went unread. */
	private Map<String, Object> latest;
	private long lost;
	/** After a load: its events' reader has been told it's lost. */
	private boolean toldLost;

	InternetConnection(InternetCard card, String host, long port, boolean tls, List<Object> given, MemoryAccount account, InternetLimits limits) {
		super(card, given, limits.connectionBytes());
		this.host = host;
		this.port = port;
		this.tls = tls;
		this.account = account;
		this.capacity = limits.connectionBytes();
	}

	InternetConnection(byte[] kept, Failure why) {
		super(kept, why);
		this.host = "";
		this.port = 0;
		this.tls = false;
		this.account = MemoryAccount.UNLIMITED;
		this.capacity = 0;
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

	@Override
	String method() {
		return InternetCard.CONNECT;
	}

	@Override
	Map<String, Object> who() {
		Map<String, Object> who = new LinkedHashMap<>();
		who.put("host", DeviceQueues.logged(host));
		who.put("port", port);
		who.put("tls", tls);
		return who;
	}

	@Override
	Map<String, Object> measures() {
		return Map.of("millis", millis());
	}

	@Override
	Map<String, Object> progress() {
		return measures();
	}

	@Override
	void finish() {
		tcp.close();
	}

	@Override
	void abort() {
		tcp.abort();
	}

	@Override
	void release() {
		account.release(charged);
		charged = 0;
	}

	@Override
	void event(Map<String, Object> event) {
		lost += latest != null ? 1 : 0;
		latest = event;
	}

	// Its threads'.

	@Override
	public void connected() {
		tried(null, false);
	}

	/** Connecting ended, once: it's one of its card's requests no more, it's in the log, and it's its start's result. */
	private synchronized void tried(Failure why, boolean stopped) {
		card.logged(this, why, stopped);
		card.finished(this);
		begun(why, stopped, null);
	}

	@Override
	public boolean data(byte[] bytes) throws InterruptedException {
		return put(bytes);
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
	public void failed(Failure why, boolean cut) {
		error = why;
		ended &= !cut; // (after why: a read finds one or the other)
		tried(why, false);
		card.told();
	}

	@Override
	public void closed(Failure why, long sent) {
		tried(null, true); // (closed as it connected)
		closed(why, Map.of("sent", sent));
	}

	// Its program's.

	@Override
	public String persistKind() {
		return KIND;
	}

	@Method(doc = "write(data): gives it bytes to send; returns how many it took (fewer, or 0, when it has no room: its events say when there's room again; 0 till it's connected), or false and why it broke")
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

	@Override
	public List<DeviceQueue> queues() {
		return queues;
	}

	private final List<DeviceQueue> queues = List.of(actions, data, new DeviceQueue() {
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
			return "how full what it has to send is, as it falls to half and as it empties (it broke: none of it is left): {seq, event = \"buffer\", used, capacity}, in bytes; only the last waits";
		}

		@Override
		public Result read(long max) {
			if (card == null && !toldLost) {
				toldLost = true;
				return Result.fail(error);
			}
			Map<String, Object> event = latest;
			if (event != null && lost > 0) {
				event.put("lost", lost);
			}
			latest = null;
			lost = 0;
			return Result.ok((Object) event);
		}

		/** After a load, once: a program that waited for room hears that none will come. */
		@Override
		public boolean ready() {
			return used() > 0 || card == null && !toldLost;
		}
	});
}
