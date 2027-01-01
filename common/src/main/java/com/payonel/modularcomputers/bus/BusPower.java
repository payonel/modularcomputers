package com.payonel.modularcomputers.bus;

import com.payonel.modularcomputers.runtime.Result;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.IntSupplier;

/**
 * A bus-powered device's power, like a USB device's: it has power while a running computer has it
 * on its bus (its supplier), and goes dark when that one lets go. Nothing here ticks: power comes
 * and goes on events (power on and off, hot-plug, a computer unloading), and what the device used
 * is settled lazily.
 * <p>
 * What it uses is a debt, in power units: its draw for every tick it's had power, plus whatever
 * its work cost ({@link #charge}), paid by its supplier at {@link #collect}. A device is on one bus
 * at a time ({@link BusHolds}: a board's layout leaves out what another board holds), so it has one
 * supplier, and no two computers ever share its debt. Its suppliers are still kept as a set, which
 * {@code BusHolds} leaves one at most: a supply and a release each come from the board holding it.
 */
public final class BusPower {
	/** What it uses each tick it has power: read as it's settled, so a setting changed reaches it. */
	private IntSupplier draw;
	private final Set<Object> suppliers = Collections.newSetFromMap(new IdentityHashMap<>());
	/** Game time it's paid up to, or -1 when it isn't powered (or no one has collected yet). */
	private long paidUntil = -1;
	private long owed;

	/** {@code draw}: what it uses each tick it has power, in power units ({@link com.payonel.modularcomputers.power.PowerUnits}). */
	public BusPower(int draw) {
		this(() -> draw);
	}

	/**
	 * {@code draw}: what it uses each tick it has power, read each time it's needed (a setting's
	 * value as loaded, {@code ModConfig.draws}), so a reload reaches a device already built: the ticks
	 * since its last settling are paid at the draw then.
	 */
	public BusPower(IntSupplier draw) {
		this.draw = draw;
	}

	public int draw() {
		return draw.getAsInt();
	}

	/** A device whose draw changes with what it's set to do (a motion sensor's range). */
	public void setDraw(int draw) {
		this.draw = () -> draw;
	}

	public boolean powered() {
		return !suppliers.isEmpty();
	}

	/** A running computer supplies it. Returns whether it just got power. */
	public boolean supply(Object supplier) {
		boolean was = powered();
		suppliers.add(supplier);
		return !was;
	}

	/** A computer stops supplying it. Returns whether that was the last: it has no power now. */
	public boolean release(Object supplier) {
		if (!suppliers.remove(supplier) || powered()) {
			return false;
		}
		paidUntil = -1;
		owed = 0; // what it owed goes unpaid: nobody's left to pay it
		return true;
	}

	/** Work it did (a write), in power units. */
	public void charge(int cost) {
		if (powered()) {
			owed += cost;
		}
	}

	/**
	 * Work a call did, charged once it's done: a call refused or failed costs nothing (the user's), so
	 * {@code done} is the work's own answer, never charged for before it. Answers it.
	 */
	public Result paid(Result done, int cost) {
		if (!done.failed()) {
			charge(cost);
		}
		return done;
	}

	/** Settles up to game time {@code now}: the units it owes, which the caller pays. */
	public long collect(long now) {
		if (!powered()) {
			return 0;
		}
		if (paidUntil >= 0 && now > paidUntil) {
			owed += (long) draw() * (now - paidUntil);
		}
		paidUntil = Math.max(paidUntil, now);
		long paid = owed;
		owed = 0;
		return paid;
	}
}
