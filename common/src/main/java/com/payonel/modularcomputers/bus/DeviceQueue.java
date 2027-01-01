package com.payonel.modularcomputers.bus;

import com.payonel.modularcomputers.runtime.Result;

/**
 * One of the queues a device (or a handle one gave) has for its program (the user's design,
 * 2026-12-30: {@code .agents/QUEUES.md}): everything a device gives a program waits in one, by
 * name, read by {@code board.read(id, queue)} and waited for by {@code
 * board.waitForInterrupt(seconds, {id, queue})}. A queue is lossless or lossy, never a mix:
 * lossless, nothing in it is ever thrown away, so whoever would add an item is refused while it's
 * full; lossy, all that comes in a tick is kept, then its oldest goes past its capacity ({@link #trim}),
 * and the next item says how many did ({@code lost}).
 */
public interface DeviceQueue {
	/** The names queues go by, the same on every device: results of what a program asked for; what happened, or a log; bytes or frames. */
	String ACTIONS = "actions";
	String EVENTS = "events";
	String DATA = "data";

	String name();

	/** Whether nothing in it is ever thrown away. */
	boolean lossless();

	/** The most it holds: items, or bytes for a queue of bytes. A lossy one holds more within a tick ({@link #trim}). */
	long capacity();

	/** What it holds now, still in the device: how close it is to refusing (lossless) or losing (lossy). */
	long used();

	/** Whether there's no room in it: a lossless one refuses now. */
	default boolean full() {
		return used() >= capacity();
	}

	/**
	 * A tick is over, and its program has had its turn: a lossy queue's oldest go, down to its
	 * capacity (the user's: a burst stays in the device, whole, till then).
	 */
	default void trim() {
	}

	/** What it's for, in a sentence. */
	String doc();

	/**
	 * Its next item (a queue of bytes: all it holds, at most {@code max}), taken out; {@code null}
	 * in it when there's nothing now. Fails only when nothing more can come (a request that failed).
	 */
	Result read(long max);

	/** Whether a wait for it ends: something to read (or a failure to be told). Level-triggered: until it's read. */
	default boolean ready() {
		return used() > 0;
	}
}
