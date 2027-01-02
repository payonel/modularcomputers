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
 * A TCP connection an internet card opened ({@link InternetCard#connect}), or one another computer opened to
 * a port it listens on ({@link InternetListener#accept}: connected already, no start's result), for its program to use as
 * any id ({@link InternetHandle}): its start's result says how connecting went, its close's comes once
 * all it had to send has gone, and so does a {@code shutdown}'s; {@code write} takes what there's room for, and {@code events} says when
 * there's room again. What it holds each way is its program's memory, given back once it's over.
 */
public final class InternetConnection extends InternetHandle implements TcpConnection.Listener {
	/** A connection's kind, for a saved program's: a dead one after a load. */
	public static final String KIND = "modularcomputers.connection";
	private static final String SHUTDOWN = "shutdown";
	/** What its program no longer sends, as its failures name it. */
	private static final Failure ENDED = Failure.badState("output", "", "open");
	private final String host;
	private final long port;
	private final boolean tls;
	private final MemoryAccount account;
	private final int capacity;
	TcpConnection tcp;
	/** What it holds of its program's memory. Server thread. */
	private long charged;
	/** Its program said it sends nothing more; that action's number. */
	private boolean shut;
	private volatile long shutAction;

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

	/** Its start's result, its shutdown's and its close's. */
	@Override
	int results() {
		return START_AND_CLOSE + 1;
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
		events.put(event);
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
	public void shut(Failure why, long sent) {
		did(SHUTDOWN, shutAction, null, why, List.of(), Map.of("sent", sent));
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
		} else if (shut) {
			return Result.fail(ENDED);
		}
		int took = tcp.write(data);
		card.chargeData(took);
		return Result.ok((long) took);
	}

	@Method(doc = "shutdown(): says nothing more will be sent, once what was written has gone: the other end reads its end, and what it sends still comes. Returns its number, its result in actions once it has gone: {event = \"shutdown\", action, ok = true}, or why it couldn't; or false and why: bad_state (not connected, or said already)")
	public Result shutdown(Arguments args) {
		if (closing) {
			return Result.fail(Disk.CLOSED);
		} else if (error != null) {
			return Result.fail(error);
		} else if (shut) {
			return Result.fail(ENDED);
		} else if (!tcp.connected()) {
			return Result.fail(Failure.badState("connection", "", "connected"));
		}
		shutAction = another(); // (before it's asked: its thread may say so at once)
		shut = true;
		if (!tcp.shutdown()) { // (it broke just now: nothing left to send)
			shut(Failure.network("connection_lost", null), tcp.sent());
		}
		return Result.ok(shutAction);
	}

	@Override
	public List<DeviceQueue> queues() {
		return queues;
	}

	private final Latest events = new Latest("how full what it has to send is, as it falls to half and as it empties (it broke: none of it is left): {seq, event = \"buffer\", used, capacity}, in bytes; only the last waits");
	private final List<DeviceQueue> queues = List.of(actions, data, events);
}
