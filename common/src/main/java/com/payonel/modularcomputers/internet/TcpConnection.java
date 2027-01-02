package com.payonel.modularcomputers.internet;

import com.payonel.modularcomputers.runtime.Failure;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/**
 * One TCP connection to the internet, as an internet card makes it (TLS's too): {@link #run}
 * connects, on a thread of the card's; then a thread each way, which wait on the socket so that the
 * server's never does. What's written waits here, at most {@code internet.connection_buffer_kib} of it,
 * till the host has taken it; what comes goes to the {@link Listener} as it has room (a full one stops
 * the reading: TCP's own flow control).
 * <p>
 * {@link #close} sends what's still unsent, then closes, as a socket's close does; the other end taking
 * none of it for {@code internet.write_timeout} ends that. {@link #abort} drops it all at once.
 */
public final class TcpConnection implements Runnable {
	/** What's read or sent at a time, at most. */
	private static final int CHUNK = 4096;
	static final int PORT_MAX = 65535;
	/** Instead of a count to send: its end, then; or nothing more at all. */
	private static final int END = -1;
	private static final int OVER = 0;

	/** What it tells its card. Called on its own threads, but for what ends during {@link #close}. */
	public interface Listener {
		/** It's connected: what's written goes. */
		void connected();

		/** What came: returns once it's all taken (it waits for room); false: nobody reads it any more. */
		boolean data(byte[] bytes) throws InterruptedException;

		/** The other end sends nothing more. It can't wait. */
		void end();

		/** What's unsent fell to half its room, or to none (sent, or dropped as it broke: {@link #failed} first). */
		void unsent(int bytes);

		/**
		 * It couldn't connect, or it broke: nothing more comes or goes. {@code cut}: the {@link #end} said
		 * before was the break's own, and not the other end's.
		 */
		void failed(Failure why, boolean cut);

		/** It sends nothing more, as asked ({@link #shutdown}): {@code sent} bytes went in all; {@code why} what was left couldn't, or null. */
		default void shut(Failure why, long sent) {
		}

		/** It's closed, as asked: {@code sent} bytes went in all; {@code why} what was left couldn't, or null. */
		void closed(Failure why, long sent);
	}

	private final Dialer dialer;
	private final InternetLimits limits;
	private final Listener listener;
	/** What's written and not yet sent: a ring. */
	private final byte[] unsent;
	private int start;
	private int used;
	private long sent;
	private Socket socket;
	private boolean connected;
	private boolean closing;
	/** Its end is to be sent, after what's unsent: asked, and not yet gone. */
	private boolean shutting;
	/** Its program said it sends nothing more. */
	private boolean shut;
	/** Nothing more happens on it. */
	private boolean over;
	/** A piece is being given to the host. */
	private boolean sending;
	/**
	 * What came ended while a piece was: that's the other end's, or a reset the host told the sending of
	 * alone (it says one once; who reads then finds an end). How that piece goes says which.
	 */
	private boolean endedSending;
	/** All that was unsent has gone, and its socket's closing: the reader's error is that. */
	private volatile boolean finishing;
	/** The other end took nothing for too long after its close. */
	private volatile boolean stuck;

	TcpConnection(Dialer dialer, InternetLimits limits, Listener listener) {
		this.dialer = dialer;
		this.limits = limits;
		this.listener = listener;
		this.unsent = new byte[limits.connectionBytes()];
	}

	/** A connection, checked before any thread starts: why it can't be made, as an exception. */
	public static TcpConnection of(String host, long port, boolean tls, InternetPolicy policy, InternetLimits limits, HttpExchange.Resolver resolver,
		Listener listener) {
		if (host.isBlank()) {
			throw new HttpExchange.Refused(Failure.badArgument(1, host, "host"));
		}
		Failure refused = port < 1 || port > PORT_MAX ? Failure.badArgument(2, port, "port") : policy.portRefused((int) port);
		if (refused != null) {
			throw new HttpExchange.Refused(refused);
		}
		return new TcpConnection(new Dialer(host, (int) port, tls, policy, limits, resolver), limits, listener);
	}

	/** One another computer opened, to a listening port: {@link #run} only starts it, and never waits. */
	public static TcpConnection accepted(Socket socket, InternetLimits limits, Listener listener) {
		return new TcpConnection(new Dialer(socket), limits, listener);
	}

	@Override
	public void run() {
		Socket open;
		try {
			open = dialer.open();
			open.setSoTimeout(0); // (a connection may be quiet as long as it likes)
		} catch (IOException | RuntimeException e) {
			if (end()) {
				dialer.abort();
				listener.failed(Dialer.why(e), false);
			}
			return;
		}
		synchronized (this) {
			if (over) {
				return; // (ended as it connected, its socket with it)
			}
			socket = open;
			connected = true;
		}
		listener.connected();
		Thread.ofVirtual().name("modularcomputers-internet-read").start(this::receive);
		Thread.ofVirtual().name("modularcomputers-internet-write").start(this::send);
	}

	private void receive() {
		try {
			InputStream in = socket.getInputStream();
			byte[] buffer = new byte[CHUNK];
			boolean wanted = true;
			for (int got; (got = in.read(buffer)) >= 0; ) { // (read on when nobody wants it, or a close could wait on the other end for ever)
				wanted = wanted && listener.data(Arrays.copyOf(buffer, got));
			}
			synchronized (this) { // (before it breaks, or never: a break's end isn't the other end's)
				if (!over) {
					endedSending = sending;
					listener.end();
				}
			}
		} catch (IOException e) {
			broke(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private void send() {
		try {
			OutputStream out = socket.getOutputStream();
			byte[] piece = new byte[CHUNK];
			for (int count; (count = next(piece)) != OVER; ) {
				if (count == END) {
					socket.shutdownOutput();
					synchronized (this) {
						shutting = false;
						if (over) {
							return;
						}
					}
					listener.shut(null, sent());
					continue;
				}
				out.write(piece, 0, count);
				out.flush();
				went(count);
			}
			synchronized (this) {
				if (over) {
					return;
				}
			}
			finishing = true;
			try {
				socket.close();
			} catch (IOException e) {
				// (closing)
			}
			if (end()) {
				listener.closed(null, sent());
			}
		} catch (IOException e) {
			broke(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/** The next of what's unsent, waited for: how much; its {@link #END}, once all before it has gone; {@link #OVER} when it's over, or closing with none left. */
	private synchronized int next(byte[] piece) throws InterruptedException {
		while (used == 0 && !shutting && !closing && !over) {
			wait();
		}
		if (over) {
			return OVER;
		} else if (used == 0) {
			return shutting ? END : OVER;
		}
		sending = true;
		int count = Math.min(piece.length, used);
		for (int i = 0; i < count; i++) {
			piece[i] = unsent[(start + i) % unsent.length];
		}
		return count;
	}

	/** The host took {@code count} bytes more: there's room for as many. */
	private void went(int count) {
		int left;
		synchronized (this) {
			int half = unsent.length / 2;
			boolean said = used > half && used - count <= half || used == count;
			start = (start + count) % unsent.length;
			used -= count;
			sent += count;
			sending = endedSending = false;
			if (!said || closing) {
				return;
			}
			left = used;
		}
		listener.unsent(left);
	}

	/** Takes what there's room for to send: how much; none until it's connected. */
	public synchronized int write(String data) {
		if (!connected || shut || closing || over) {
			return 0;
		}
		byte[] bytes = data.substring(0, Math.min(data.length(), unsent.length - used)).getBytes(StandardCharsets.ISO_8859_1);
		for (int i = 0; i < bytes.length; i++) {
			unsent[(start + used + i) % unsent.length] = bytes[i];
		}
		used += bytes.length;
		notifyAll();
		return bytes.length;
	}

	/** Whether it has connected, whatever came of it since. */
	public synchronized boolean connected() {
		return connected;
	}

	/** How many bytes the host has taken in all. */
	public synchronized long sent() {
		return sent;
	}

	/**
	 * It sends nothing more: what's unsent goes, then its end (TLS's close_notify first), and the other end
	 * reads that as the end; what the other end sends still comes. False when it isn't connected, or has
	 * said so already. At once: the listener hears when it's gone.
	 */
	public synchronized boolean shutdown() {
		if (!connected || shut || closing || over) {
			return false;
		}
		shut = true;
		shutting = true;
		notifyAll();
		return true;
	}

	/** Sends what's unsent, then closes; still connecting, it gives that up. At once: the listener hears when it's done. */
	public void close() {
		boolean done;
		synchronized (this) {
			if (closing) {
				return;
			}
			closing = true;
			done = over || !connected;
			over |= done;
			notifyAll();
		}
		if (done) {
			dialer.abort();
			listener.closed(null, sent());
		} else {
			watch(sent());
		}
	}

	/** After its close: nothing taken since {@code before} for its write timeout, and it's given up. */
	private void watch(long before) {
		if (limits.writeMillis() == InternetLimits.NONE) {
			return;
		}
		Dialer.after(TimeUnit.MILLISECONDS.toNanos(limits.writeMillis()), () -> {
			long now;
			synchronized (this) {
				if (over) {
					return;
				}
				now = sent;
			}
			if (now == before) {
				stuck = true;
				dialer.abort();
			} else {
				watch(now);
			}
		});
	}

	/** Ends it at once, saying nothing: reset, what's unsent dropped. */
	public void abort() {
		end();
		dialer.abort();
	}

	/** It's over: false when it was already. */
	private synchronized boolean end() {
		if (over) {
			return false;
		}
		over = true;
		notifyAll();
		return true;
	}

	/** Its socket failed on one of its threads. */
	private void broke(IOException e) {
		boolean asked;
		boolean left;
		boolean cut;
		boolean unended;
		synchronized (this) {
			if (finishing || !end()) {
				return;
			}
			unended = shutting;
			asked = closing;
			left = used > 0;
			cut = endedSending;
			used = 0;
		}
		dialer.abort();
		Failure why = stuck ? Failure.network("timed_out", e) : Dialer.why(e);
		if (unended) {
			listener.shut(why, sent());
		}
		if (asked) {
			listener.closed(why, sent());
		} else {
			listener.failed(why, cut);
			if (left) {
				listener.unsent(0); // (who waits for room hears: their next write says why)
			}
		}
	}
}
