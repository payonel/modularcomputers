package com.payonel.modularcomputers.internet;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * A TCP port of the server's an internet card listens on: a thread takes each connection as it comes,
 * and they wait here till its program accepts them, at most so many ({@code internet.listen_backlog});
 * one more is turned away (reset). With {@code internet.ipv6} off, so is one over IPv6.
 */
public final class TcpPort {
	private static final long FAILED_REST_MILLIS = 50;
	private final ServerSocket server;
	private final InternetPolicy policy;
	private final int backlog;
	/** Hears that one came, and how many wait now. On its thread. */
	private final IntConsumer came;
	private final ArrayDeque<Socket> waiting = new ArrayDeque<>();
	private boolean closed;

	/** It has the port, or why not (a {@link java.net.BindException}: another has it). Nothing comes till {@link #start}. */
	public TcpPort(int port, InternetPolicy policy, int backlog, IntConsumer came) throws IOException {
		this.server = new ServerSocket(port);
		this.policy = policy;
		this.backlog = backlog;
		this.came = came;
	}

	/** Takes what comes, from now on. */
	public void start() {
		Thread.ofVirtual().name("modularcomputers-internet-listen").start(this::listen);
	}

	private void listen() {
		while (!server.isClosed()) {
			try {
				arrived(server.accept());
			} catch (IOException e) {
				rest(); // (closed; or the host couldn't give one now)
			}
		}
	}

	/** After a failure of the host's, before asking it again: one that lasts mustn't keep a thread busy. */
	static void rest() {
		try {
			Thread.sleep(FAILED_REST_MILLIS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private void arrived(Socket socket) {
		int now;
		synchronized (this) {
			if (closed || waiting.size() >= backlog || policy.usable(List.<InetAddress>of(socket.getInetAddress())).isEmpty()) {
				now = 0;
			} else {
				waiting.add(socket);
				now = waiting.size();
			}
		}
		if (now == 0) {
			reset(socket);
		} else {
			came.accept(now);
		}
	}

	private static void reset(Socket socket) {
		try (socket) {
			socket.setSoLinger(true, 0);
		} catch (IOException e) {
			// (gone already)
		}
	}

	/** Whether one waits. */
	public synchronized boolean waits() {
		return !waiting.isEmpty();
	}

	/** The one that has waited longest, or null. */
	public synchronized Socket take() {
		return waiting.poll();
	}

	/** Gives the port back; those waiting are turned away. Any thread: it never waits. */
	public void close() {
		List<Socket> left;
		synchronized (this) {
			closed = true;
			left = List.copyOf(waiting);
			waiting.clear();
		}
		try {
			server.close();
		} catch (IOException e) {
			// (closing)
		}
		left.forEach(TcpPort::reset);
	}
}
