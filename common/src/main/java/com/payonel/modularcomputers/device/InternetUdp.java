package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.internet.InternetLimits;
import com.payonel.modularcomputers.internet.UdpPort;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Failure;
import com.payonel.modularcomputers.runtime.MemoryAccount;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A UDP port an internet card opened ({@link InternetCard#openUdp}), for its program to use as any id
 * ({@link InternetHandle}): its start's result says which port it has; {@link #send} answers a number, its
 * result said once the datagram has gone; what comes is in {@code data}, a datagram an item, lossy, as UDP
 * is. What it holds of those is its program's memory, given back once it's over; so is a datagram to be
 * sent, till it has gone.
 */
public final class InternetUdp extends InternetHandle implements UdpPort.Listener {
	/** A UDP port's kind, for a saved program's: a dead one after a load. */
	public static final String KIND = "modularcomputers.udp";
	private static final String SEND = "send";
	/** What a datagram takes of its room beside its data, in bytes: an empty one takes some too. */
	public static final int OVERHEAD = 128;
	/** How many times its room it takes in between two ticks (a burst is the device's till its program has had its turn), past which the oldest go at once. */
	private static final int BURST = 16;
	/** The fewest results it has room for, whatever its type's rings: its start's, a send's, its close's. */
	private static final int FEWEST = 3;
	private final MemoryAccount account;
	private final int capacity;
	private final int depth;
	UdpPort udp;
	/** What it holds of its program's memory. Server thread. */
	private long charged;
	/** Of that, what has been sent, or couldn't be, since the last tick: given back at the next. */
	private final AtomicLong gone = new AtomicLong();
	/** What came since the last tick (its own lock), and before it, for its program to read. */
	private final Datagrams arriving = new Datagrams();
	private final Datagrams held = new Datagrams();
	private boolean toldLost;

	/** One waiting: as its program reads it, what it takes of the room, and how many before it were lost. */
	private record Datagram(Map<String, Object> item, int bytes, long lost) {
	}

	/** Datagrams in order, their oldest going when there's no room: the next says how many did. */
	private static final class Datagrams {
		private final ArrayDeque<Datagram> waiting = new ArrayDeque<>();
		private long bytes;
		/** Lost with none after them yet. */
		private long lost;

		void add(Map<String, Object> item, int size, long before) {
			waiting.add(new Datagram(item, size, before + lost));
			lost = 0;
			bytes += size;
		}

		Datagram next() {
			Datagram next = waiting.poll();
			bytes -= next != null ? next.bytes : 0;
			return next;
		}

		void trim(long most) {
			while (bytes > most) {
				Datagram oldest = next();
				lost += oldest.lost + 1;
			}
			if (lost > 0 && !waiting.isEmpty()) {
				Datagram first = waiting.poll();
				waiting.addFirst(new Datagram(first.item, first.bytes, first.lost + lost));
				lost = 0;
			}
		}
	}

	InternetUdp(InternetCard card, List<Object> given, MemoryAccount account, InternetLimits limits) {
		super(card, given, 0);
		this.account = account;
		this.capacity = limits.connectionBytes();
		this.depth = Math.max(FEWEST, RingDepths.of(DeviceType.INTERNET));
	}

	InternetUdp(byte[] kept, Failure why) {
		super(kept, why);
		this.account = MemoryAccount.UNLIMITED;
		this.capacity = 0;
		this.depth = FEWEST;
	}

	/** Takes its room for what comes from its program's memory: false, and nothing taken, without that much. */
	boolean charge() {
		if (!account.charge(capacity)) {
			return false;
		}
		charged = capacity;
		return true;
	}

	@Override
	int results() {
		return depth;
	}

	@Override
	String method() {
		return InternetCard.OPEN_UDP;
	}

	@Override
	Map<String, Object> who() {
		return Map.of("port", udp == null ? 0L : udp.port());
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
		if (udp == null) {
			closed(); // (it never had a port)
		} else {
			udp.close();
		}
	}

	@Override
	void abort() {
		if (udp != null) {
			udp.abort();
		}
	}

	@Override
	void release() {
		account.release(charged);
		charged = 0;
	}

	@Override
	boolean settled() {
		held.trim(capacity); // (its program has had its turn)
		synchronized (arriving) {
			for (Datagram came; (came = arriving.next()) != null; ) {
				Map<String, Object> item = new LinkedHashMap<>();
				item.put("seq", card.next());
				item.putAll(came.item);
				held.add(item, came.bytes, came.lost);
			}
		}
		long over = gone.getAndSet(0);
		account.release(over);
		charged -= over;
		return super.settled();
	}

	// Its threads'.

	@Override
	public void datagram(InetAddress address, int port, byte[] data) {
		Map<String, Object> item = new LinkedHashMap<>();
		item.put("event", "datagram");
		item.put("address", address.getHostAddress());
		item.put("port", (long) port);
		item.put("data", new String(data, StandardCharsets.ISO_8859_1));
		synchronized (arriving) {
			arriving.add(item, data.length + OVERHEAD, 0);
			arriving.trim((long) capacity * BURST);
		}
		card.told();
	}

	@Override
	public void closed() {
		closed(null, Map.of());
	}

	// Its program's.

	@Override
	public String persistKind() {
		return KIND;
	}

	@Method(doc = "send(host, port, data): sends a datagram; returns its number at once, its result in actions once it has gone: {event = \"send\", action, ok = true}, or why it couldn't; or false and why, {why, ...}: bad_argument, or limit (datagram: too long; actions: no room for its result; memory). Whether it arrives isn't known, as UDP's never is. Whoever wrote to this port can be answered, wherever they are; else a host is judged as connect's")
	public Result send(Arguments args) {
		String host = args.checkString(0);
		long port = args.checkInteger(1);
		String data = args.checkString(2);
		if (closing) {
			return Result.fail(Disk.CLOSED);
		} else if (error != null) {
			return Result.fail(error);
		} else if (host.isBlank()) {
			return Result.fail(Failure.badArgument(1, host, "host"));
		} else if (port < 1 || port > UdpPort.MOST_PORT) {
			return Result.fail(Failure.badArgument(2, port, "port"));
		} else if (data.length() > UdpPort.MOST) {
			return Result.fail(Failure.limit("datagram", UdpPort.MOST));
		} else if (crowded()) {
			return Result.fail(Failure.limit(DeviceQueue.ACTIONS, depth));
		}
		long size = data.length() + OVERHEAD;
		if (!account.charge(size)) {
			return Result.fail(Failure.limit("memory", account.limit()));
		}
		charged += size;
		long number = another();
		List<Object> given = DeviceQueues.given(List.of(host, port, data.substring(0, Math.min(data.length(), InternetCard.BODY_KEPT))));
		udp.give(host, (int) port, data.getBytes(StandardCharsets.ISO_8859_1), why -> {
			gone.addAndGet(size);
			did(SEND, number, null, why, given, Map.of());
		});
		card.chargeData(Math.max(1, data.length()));
		return Result.ok(number);
	}

	@Override
	public List<DeviceQueue> queues() {
		return queues;
	}

	private final List<DeviceQueue> queues = List.of(actions, new DeviceQueue() {
		@Override
		public String name() {
			return DATA;
		}

		@Override
		public boolean lossless() {
			return false;
		}

		@Override
		public long capacity() {
			return capacity;
		}

		@Override
		public long used() {
			return closing ? 0 : held.bytes;
		}

		@Override
		public String doc() {
			return "what comes, a datagram an item: {seq, event = \"datagram\", address, port, data}, who sent it and its bytes; its room is in bytes, each datagram taking " + OVERHEAD + " beside its data, and when it's full the oldest go (lost, in the next: how many)";
		}

		@Override
		public Result read(long max) {
			if (closing) {
				return Result.fail(Disk.CLOSED);
			}
			Datagram next = held.next();
			if (next == null) {
				if (error != null) {
					toldLost = true;
					return Result.fail(error);
				}
				return Result.ok((Object) null);
			}
			if (next.lost > 0) {
				next.item.put("lost", next.lost);
			}
			card.chargeData(next.bytes);
			return Result.ok((Object) next.item);
		}

		/** Its failure too, once. */
		@Override
		public boolean ready() {
			return !closing && (used() > 0 || error != null && !toldLost);
		}
	});
}
