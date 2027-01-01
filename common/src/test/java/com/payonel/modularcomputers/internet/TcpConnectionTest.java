package com.payonel.modularcomputers.internet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.payonel.modularcomputers.runtime.Failure;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A connection's two threads, in an order of the test's: a host's own comes as it likes. */
class TcpConnectionTest {
	private static final long SECONDS = 30;
	private final List<String> said = new CopyOnWriteArrayList<>();
	private final CountDownLatch connected = new CountDownLatch(1);
	private final CountDownLatch writing = new CountDownLatch(1);
	private final CountDownLatch ended = new CountDownLatch(1);
	private final CountDownLatch failed = new CountDownLatch(1);

	private final TcpConnection.Listener listener = new TcpConnection.Listener() {
		@Override
		public void connected() {
			connected.countDown();
		}

		@Override
		public boolean data(byte[] bytes) {
			return true;
		}

		@Override
		public void end() {
			said.add("end");
			ended.countDown();
		}

		@Override
		public void unsent(int bytes) {
		}

		@Override
		public void failed(Failure why, boolean cut) {
			said.add("failed " + why.fields().get("reason") + (cut ? " cut" : ""));
			failed.countDown();
		}

		@Override
		public void closed(Failure why, long sent) {
		}
	};

	private static void await(CountDownLatch latch) throws IOException {
		try {
			assertTrue(latch.await(SECONDS, TimeUnit.SECONDS), "it never came");
		} catch (InterruptedException e) {
			throw new IOException(e);
		}
	}

	/** A connection whose other end seems to send nothing more once {@code quiet} is through, and whose first write breaks after that. */
	private TcpConnection connection(CountDownLatch quiet) {
		Socket socket = new Socket() {
			@Override
			public void setSoTimeout(int millis) {
			}

			@Override
			public InputStream getInputStream() {
				return new InputStream() {
					@Override
					public int read() throws IOException {
						await(quiet);
						return -1;
					}
				};
			}

			@Override
			public OutputStream getOutputStream() {
				return new OutputStream() {
					@Override
					public void write(int b) throws IOException {
						writing.countDown();
						await(ended);
						throw new SocketException("Connection reset");
					}
				};
			}
		};
		InternetLimits limits = com.payonel.modularcomputers.config.ModConfig.internetLimits();
		return new TcpConnection(new Dialer("host", 1, false, null, limits, null) {
			@Override
			Socket open() {
				return socket;
			}

			@Override
			void abort() {
			}
		}, limits, listener);
	}

	/** The host says a reset once: told to the sending, the reading finds an end, which isn't the other end's. */
	@Test
	void aResetTheSendingHearsAloneIsNoEnd() throws Exception {
		TcpConnection connection = connection(writing);
		connection.run();
		await(connected);
		connection.write("x");
		await(failed);
		assertEquals(List.of("end", "failed connection_lost cut"), said);
	}

	/** An end that came with nothing being sent is the other end's, whatever breaks later. */
	@Test
	void anEndBeforeAWriteBreaksIsTheOtherEnds() throws Exception {
		TcpConnection connection = connection(connected);
		connection.run();
		await(ended);
		connection.write("x");
		await(failed);
		assertEquals(List.of("end", "failed connection_lost"), said);
	}
}
