package com.payonel.modularcomputers.internet;

import com.payonel.modularcomputers.runtime.Failure;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * A UDP port of the server's an internet card has, with a thread each way: one hears what comes (from any
 * address, but with {@code internet.ipv6} off none of IPv6's), the other sends, one at a time, in order, as
 * looking a name up takes a while. Where it sends is judged as where a connection goes ({@link InternetPolicy}),
 * but for an answer: whoever wrote to it can be written back to, wherever they are.
 */
public final class UdpPort {
	/** The most a datagram holds, in bytes: what IPv4 and UDP leave of 64 KiB. */
	public static final int MOST = 65507;
	/** The last port there is. */
	public static final int MOST_PORT = TcpConnection.PORT_MAX;
	/** How many of the last that wrote to it are remembered, to be answered. */
	private static final int HEARD = 1024;

	/** What it tells its card, on its own threads. */
	public interface Listener {
		/** A datagram came. */
		void datagram(InetAddress address, int port, byte[] data);

		/** All it was given to send before its close has gone, and its port is given back. */
		void closed();
	}

	/** What's to be sent; {@code done} hears how it went (null: it has gone). */
	private record Outgoing(String host, int port, byte[] data, java.util.function.Consumer<Failure> done) {
	}

	/** The end of what's to be sent. */
	private static final Outgoing LAST = new Outgoing("", 0, new byte[0], null);
	private final DatagramSocket socket;
	private final InternetPolicy policy;
	private final HttpExchange.Resolver resolver;
	private final Listener listener;
	private final LinkedBlockingQueue<Outgoing> outgoing = new LinkedBlockingQueue<>();
	private final Map<InetSocketAddress, Boolean> heard = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<InetSocketAddress, Boolean> eldest) {
			return size() > HEARD;
		}
	};
	private volatile Thread sender;

	/** It has the port (0: one the server's host picks), or why not (a {@link java.net.BindException}: another has it). Nothing comes till {@link #start}. */
	public UdpPort(int port, InternetPolicy policy, HttpExchange.Resolver resolver, Listener listener) throws IOException {
		this.socket = new DatagramSocket(port);
		this.policy = policy;
		this.resolver = resolver;
		this.listener = listener;
	}

	/** Which it has. */
	public int port() {
		return socket.getLocalPort();
	}

	/** Hears what comes, and sends, from now on. */
	public void start() {
		Thread.ofVirtual().name("modularcomputers-internet-hear").start(this::hear);
		sender = Thread.ofVirtual().name("modularcomputers-internet-send").start(this::send);
	}

	private void hear() {
		byte[] buffer = new byte[MOST];
		while (!socket.isClosed()) {
			DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
			try {
				socket.receive(packet);
			} catch (IOException e) {
				TcpPort.rest(); // (closed; or the host couldn't give one now)
				continue;
			}
			if (policy.usable(List.of(packet.getAddress())).isEmpty()) {
				continue;
			}
			synchronized (heard) {
				heard.put((InetSocketAddress) packet.getSocketAddress(), true);
			}
			listener.datagram(packet.getAddress(), packet.getPort(), java.util.Arrays.copyOf(buffer, packet.getLength()));
		}
	}

	private void send() {
		try {
			for (Outgoing one; (one = outgoing.take()) != LAST; ) {
				one.done.accept(sent(one));
			}
		} catch (InterruptedException e) {
			return; // (ended at once)
		}
		socket.close();
		listener.closed();
	}

	/** Sends one: null, or why it couldn't. */
	private Failure sent(Outgoing one) {
		try {
			List<InetAddress> addresses = resolver.resolve(one.host);
			InetAddress address = answered(addresses, one.port);
			if (address == null) {
				Failure refused = policy.portRefused(one.port);
				if (refused == null) {
					refused = policy.refused(one.host, addresses);
				}
				if (refused != null) {
					return refused;
				}
				address = policy.usable(addresses).getFirst(); // (one it judged)
			}
			socket.send(new DatagramPacket(one.data, one.data.length, address, one.port));
			return null;
		} catch (java.net.UnknownHostException e) {
			return Dialer.why(e);
		} catch (IOException e) {
			return Failure.network("no_route", e); // (nothing else of the network's keeps one from being sent)
		} catch (RuntimeException e) {
			return Dialer.why(e);
		}
	}

	/** The one of these addresses that wrote to it from that port, or null. */
	private InetAddress answered(List<InetAddress> addresses, int port) {
		synchronized (heard) {
			return addresses.stream().filter(address -> heard.containsKey(new InetSocketAddress(address, port))).findFirst().orElse(null);
		}
	}

	/** Gives it one to send, after those before it. */
	public void give(String host, int port, byte[] data, java.util.function.Consumer<Failure> done) {
		outgoing.add(new Outgoing(host, port, data, done));
	}

	/** Sends what it was given, then gives its port back, and says so. */
	public void close() {
		outgoing.add(LAST);
	}

	/** Ends it at once, saying nothing. Any thread: it never waits. */
	public void abort() {
		socket.close();
		Thread sending = sender;
		if (sending != null) {
			sending.interrupt();
		}
	}
}
