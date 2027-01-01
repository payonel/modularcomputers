package com.payonel.modularcomputers.bus;

import java.util.Map;
import java.util.UUID;

/**
 * Which bus a device was on last, by its board's id: the device's own memory, saved with it (the
 * user's, 2026-12-31). A computer that's saved and unloaded comes back to its devices as it left
 * them, so they keep what they hold for it; meanwhile any other board may take them ({@link
 * BusHolds}), never kept from it. A device taken by another board than its last starts over, as a
 * device unplugged and plugged in elsewhere does: what it held is nobody's now. So neither computer
 * ever reads the other's data, and the first, back, finds its device begun again too.
 */
public final class LastBus {
	/** What it's saved under, beside what its device saves. */
	private static final String BOARD = "board";
	private static final String SWITCHES = "switches";
	/** Its device's, told when what it saves changes. */
	private final Runnable changed;
	/** The board whose bus had it last (null: none yet). */
	private UUID board;
	/** How often it went from one board's bus to another's. */
	private long switches;

	public LastBus(Runnable changed) {
		this.changed = changed;
	}

	/** {@code now}'s bus takes its device, and is its last from here on: whether another board's was. */
	public boolean isAnother(UUID now) {
		if (now.equals(board)) {
			return false;
		}
		boolean another = board != null;
		board = now;
		if (another) {
			switches++;
		}
		changed.run();
		return another;
	}

	/** How often its device went to another board's bus: what a program had open on it before that isn't open now. */
	public long switches() {
		return switches;
	}

	/** Puts it with what its device saves. */
	public void save(Map<String, Object> saved) {
		if (board != null) {
			saved.put(BOARD, board.toString());
			saved.put(SWITCHES, switches);
		}
	}

	/** Takes back what {@link #save} put. */
	public void restore(Map<String, Object> saved) {
		board = saved.get(BOARD) instanceof String id ? UUID.fromString(id) : null;
		switches = saved.get(SWITCHES) instanceof Long n ? n : 0;
	}
}
