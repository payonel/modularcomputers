package com.payonel.modularcomputers.internet;

import com.payonel.modularcomputers.runtime.Failure;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * How an internet card reaches a host, for a request and a connection alike: it resolves the name,
 * has the {@link InternetPolicy} judge every address it may use, and opens the socket to one it
 * judged, never looking the name up again (no DNS rebinding); with TLS, the certificate must name the
 * host. Connecting, TLS's handshake with it, is over within {@code internet.connect_timeout} in all
 * (looking the name up isn't in it).
 */
class Dialer {
	/** What ends what takes too long: one thread, a daemon; each task only closes a socket. */
	private static final ScheduledThreadPoolExecutor TIMER = timer();
	/** The card's part, as an internal error names it (its device's type). */
	private static final String PART = "internet";
	private final String host;
	private final int port;
	private final boolean tls;
	private final InternetPolicy policy;
	private final InternetLimits limits;
	private final HttpExchange.Resolver resolver;
	/** The socket under it all: closing it ends whatever waits on it, and never waits itself (a TLS socket's close writes). */
	private volatile Socket plain;
	private volatile boolean aborted;
	private volatile boolean late;

	Dialer(String host, int port, boolean tls, InternetPolicy policy, InternetLimits limits, HttpExchange.Resolver resolver) {
		this.host = host;
		this.port = port;
		this.tls = tls;
		this.policy = policy;
		this.limits = limits;
		this.resolver = resolver;
	}

	/** One whose socket is open already: another computer opened it, to a listening port. */
	Dialer(Socket accepted) {
		this(accepted.getInetAddress().getHostAddress(), accepted.getPort(), false, null, null, null);
		this.plain = accepted;
	}

	private static ScheduledThreadPoolExecutor timer() {
		ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, run -> {
			Thread thread = new Thread(run, "modularcomputers-internet-timer");
			thread.setDaemon(true);
			return thread;
		});
		timer.setRemoveOnCancelPolicy(true);
		return timer;
	}

	/** Runs {@code task} in {@code nanos}, on the timer's thread, unless it's cancelled. */
	static Future<?> after(long nanos, Runnable task) {
		return TIMER.schedule(task, nanos, TimeUnit.NANOSECONDS);
	}

	/** The open socket, its TLS done; refused ({@link HttpExchange.Refused}) when the policy says so. */
	Socket open() throws IOException {
		if (plain != null) {
			return plain;
		}
		List<InetAddress> addresses = resolver.resolve(host);
		Failure refused = policy.refused(host, addresses);
		if (refused != null) {
			throw new HttpExchange.Refused(refused);
		}
		Socket socket = new Socket();
		plain = socket;
		if (aborted) {
			socket.close();
			throw new SocketException("closed");
		}
		Future<?> timer = limits.connectMillis() == InternetLimits.NONE ? null : after(TimeUnit.MILLISECONDS.toNanos(limits.connectMillis()), () -> {
			late = true;
			abort();
		});
		boolean opened = false;
		try {
			socket.connect(new InetSocketAddress(policy.usable(addresses).getFirst(), port), limits.connectMillis()); // (an address it judged: no second lookup)
			Socket open = tls ? secure(socket) : socket;
			if (late) {
				throw new SocketTimeoutException();
			}
			opened = true;
			return open;
		} catch (IOException e) {
			throw late ? new SocketTimeoutException() : e;
		} finally {
			if (timer != null) {
				timer.cancel(false);
			}
			if (!opened) {
				abort();
			}
		}
	}

	private Socket secure(Socket socket) throws IOException {
		SSLSocket secure = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(socket, host, port, true);
		SSLParameters parameters = secure.getSSLParameters();
		parameters.setEndpointIdentificationAlgorithm("HTTPS"); // the certificate must name the host
		if (!host.matches("[0-9.]+|.*:.*")) {
			parameters.setServerNames(List.of(new SNIHostName(host)));
		}
		secure.setSSLParameters(parameters);
		secure.startHandshake();
		return secure;
	}

	/** Ends it at once, connecting or connected: reset, what's unsent dropped. Any thread: it never waits. */
	void abort() {
		aborted = true;
		Socket socket = plain;
		if (socket == null) {
			return;
		}
		try {
			socket.setSoLinger(true, 0); // (the host's own unsent bytes go too)
		} catch (SocketException e) {
			// (closed already)
		}
		try {
			socket.close();
		} catch (IOException e) {
			// (closing)
		}
	}

	/**
	 * Why it failed (the network's, one shape: its reason and that reason's words; Java's text only in
	 * the log, never the program's: it could tell of the server): anything not the network's (the
	 * card's own bug) is an internal error.
	 */
	static Failure why(Exception e) {
		return switch (e) {
			case HttpExchange.Refused refused -> refused.failure();
			case java.net.UnknownHostException unknown -> Failure.network("unknown_host", e);
			case SocketTimeoutException timeout -> Failure.network("timed_out", e);
			case java.net.NoRouteToHostException unreachable -> Failure.network("no_route", e);
			case java.net.ConnectException refused -> Failure.network("connection_refused", e);
			case javax.net.ssl.SSLException tls -> Failure.network("tls", e);
			case IOException lost -> Failure.network("connection_lost", e); // (reset, broken pipe: it broke mid-exchange)
			default -> Failure.internalError(PART, e);
		};
	}
}
