package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.internet.InternetLimits;
import com.payonel.modularcomputers.internet.TcpPort;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Failure;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A port of the server's an internet card listens on ({@link InternetCard#listen}), for its program to
 * use as any id ({@link InternetHandle}): its start's result says whether it has the port; each
 * connection another computer opens to it waits, at most {@code internet.listen_backlog} of them, till
 * {@link #accept} takes it, and {@code events} say how many wait.
 */
public final class InternetListener extends InternetHandle {
	/** A listener's kind, for a saved program's: a dead one after a load. */
	public static final String KIND = "modularcomputers.listener";
	private final long port;
	private final InternetLimits limits;
	TcpPort listening;

	InternetListener(InternetCard card, long port, List<Object> given, InternetLimits limits) {
		super(card, given, 0);
		this.port = port;
		this.limits = limits;
	}

	InternetListener(byte[] kept, Failure why) {
		super(kept, why);
		this.port = 0;
		this.limits = null;
	}

	@Override
	String method() {
		return InternetCard.LISTEN;
	}

	@Override
	Map<String, Object> who() {
		return Map.of("port", port);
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
		abort();
		closed(null, Map.of());
	}

	@Override
	void abort() {
		if (listening != null) { // (null: the port wasn't to be had)
			listening.close();
		}
	}

	@Override
	void event(Map<String, Object> event) {
		events.put(event);
	}

	/** Its thread's: another computer connected, and so many wait. */
	void came(int waiting) {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("event", "connection");
		event.put("waiting", (long) waiting);
		say(event);
	}

	// Its program's.

	@Override
	public String persistKind() {
		return KIND;
	}

	@Method(doc = "accept(): takes the connection that has waited longest: its handle (connected: write to it, read its data, shut it down and close it as one of connect's), the other end's address and port; nil when none waits; or false and why, {why, ...}: limit (memory: the computer has no room for its buffers, and it waits on)")
	public Result accept(Arguments args) {
		if (closing) {
			return Result.fail(Disk.CLOSED);
		} else if (error != null) {
			return Result.fail(error);
		}
		if (!listening.waits()) {
			return Result.ok((Object) null);
		}
		InternetConnection connection = new InternetConnection(card, "", port, false, List.of(), args.account(), limits);
		if (!connection.charge()) {
			return Result.fail(Failure.limit("memory", args.account().limit()));
		}
		Socket socket = listening.take();
		card.accepted(connection, socket, limits);
		return Result.ok(connection, socket.getInetAddress().getHostAddress(), (long) socket.getPort());
	}

	@Override
	public List<DeviceQueue> queues() {
		return queues;
	}

	private final Latest events = new Latest("that another computer connected: {seq, event = \"connection\", waiting}, waiting how many connections wait for accept; only the last waits");
	private final List<DeviceQueue> queues = List.of(actions, events);
}
