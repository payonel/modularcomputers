package com.payonel.modularcomputers.internet;

/**
 * How far internet cards' requests and connections may go (a server's settings: {@code internet.*}, as loaded by
 * {@code ModConfig}): their timeouts, the sizes of what they send and take in, and how many run at
 * once. Each takes them as it starts, so a reload reaches those made after it. A timeout
 * or a count of {@link #NONE} is no limit (the user's, 2026-12-31, as curl's --max-time 0); a size always is one.
 *
 * @param connectMillis how long connecting may take
 * @param readMillis how long a request's read may wait with nothing coming
 * @param writeMillis how long a closed connection may go on with nothing of what's left to send taken
 * @param requestNanos how long a request may take in all, time waiting for room counted
 * @param maxHeaderBytes the most a response's status line and headers may take together
 * @param maxUploadBytes the most a request's own body may be
 * @param connectionBytes what a connection holds each way: come and unread, written and unsent
 * @param perCard requests a card has open at once, one a connection while it connects
 * @param perServer requests running at once on the whole server
 * @param backlog connections waiting to be accepted at once on a port that's listened on
 */
public record InternetLimits(int connectMillis, int readMillis, int writeMillis, long requestNanos, int maxHeaderBytes, int maxUploadBytes,
	int connectionBytes, int perCard, int perServer, int backlog) {
	/** No limit: a timeout's, a count's. */
	public static final int NONE = 0;
	/** The longest a request may be given in all, in nanoseconds (146 years): any longer is for ever, and still fits a long. */
	private static final long LONGEST_NANOS = Long.MAX_VALUE / 2;

	/** Limits from settings in an admin's units: seconds (0: no limit) and KiB, as {@code ModConfig} reads them. */
	public static InternetLimits of(double connectSeconds, double readSeconds, double writeSeconds, double requestSeconds, int maxHeaderKib,
		int maxUploadKib, int connectionKib, int perCard, int perServer, int backlog) {
		return new InternetLimits(millis(connectSeconds), millis(readSeconds), millis(writeSeconds), nanos(requestSeconds), bytes(maxHeaderKib),
			bytes(maxUploadKib), bytes(connectionKib), perCard, perServer, backlog);
	}

	/** Whether {@code open} requests are as many as {@code most} allows. */
	public static boolean reached(int open, int most) {
		return most != NONE && open >= most;
	}

	/** Seconds as a request's time in all: none for 0, else at least a nanosecond, at most {@link #LONGEST_NANOS}. */
	private static long nanos(double seconds) {
		if (seconds == 0) {
			return NONE;
		}
		double nanos = seconds * 1e9;
		return nanos >= LONGEST_NANOS ? LONGEST_NANOS : Math.max(1, (long) nanos);
	}

	/** Seconds as a socket's timeout: none for 0 (a socket's 0 is none too), else at least a millisecond, at most what it takes. */
	private static int millis(double seconds) {
		if (seconds == 0) {
			return NONE;
		}
		return (int) Math.min(Integer.MAX_VALUE, Math.max(1, Math.round(seconds * 1000)));
	}

	private static int bytes(int kib) {
		return (int) Math.min(Integer.MAX_VALUE, (long) kib * 1024);
	}
}
