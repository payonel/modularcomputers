package com.payonel.modularcomputers.bus;

/**
 * Something attached to a computer's bus. Devices describe themselves; there are no drivers.
 * Programs use a device through its methods (public methods annotated
 * {@link com.payonel.modularcomputers.runtime.Method}), by its address on the bus.
 */
public interface Device {
	DeviceType type();

	/** Where its label lives; {@link Label#NONE} for a device with no home for one. */
	default Label labelHome() {
		return Label.NONE;
	}

	/** Its label, if it has one, as a disk's: its item's name, its block's or its robot's ({@link Label}). */
	default String label() {
		return labelHome().get();
	}

	/** Gives it a label (null: none); false if it can't have one (it has no home for it). */
	default boolean relabel(String label) {
		return labelHome().set(label);
	}

	/**
	 * What it says of itself beyond its address, id, type and label (see
	 * {@link com.payonel.modularcomputers.runtime.Board#info}): its tier, its size. Values a
	 * program can hold.
	 */
	default java.util.Map<String, Object> info() {
		return java.util.Map.of();
	}

	/**
	 * What it has for its program, each kind in a queue of its own (see {@link DeviceQueue}): its
	 * interrupt is on while any has something unread. Level-triggered, as on real hardware: the data
	 * stays in the device, not in a machine-wide queue. None: it has nothing to give but its answers.
	 */
	default java.util.List<DeviceQueue> queues() {
		return java.util.List.of();
	}

	/**
	 * Its power from the bus, if it takes any (see {@link BusPower}): it has power while a running
	 * computer has it on its bus, and owes what it draws. Null for a device that takes none; such
	 * a device just loses power when it leaves a running computer's bus, or the computer goes off.
	 */
	default BusPower power() {
		return null;
	}

	/** Its interrupt line, if it can wake a computer the moment it has data (see {@link InterruptLine}). */
	default InterruptLine interruptLine() {
		return null;
	}

	/**
	 * Its wake line, if it can turn its computer on (PCI's PME#: a NIC's Wake-on-LAN): raised, the
	 * computer whose bus holds it, while that's off, switches on as its power button would. Wired
	 * whether the computer is on or off.
	 */
	default InterruptLine wakeLine() {
		return null;
	}

	/** A program's turn changed it: push what it shows out now (to players), rather than at the next tick. */
	default void flush() {
	}

	/** It lost power. Volatile state goes away (a display goes black). */
	default void powerOff() {
	}

	/**
	 * What it holds that must outlast a save or an unload, as runtime values: data waiting for the
	 * program (keys, events), settings a program made. A save isn't a power cut: nothing is lost.
	 * The block it's in keeps it, and hands it back with {@link #restore}.
	 */
	default java.util.Map<String, Object> saved() {
		return java.util.Map.of();
	}

	/** Takes back what {@link #saved} gave, after a load. */
	default void restore(java.util.Map<String, Object> saved) {
	}

	/**
	 * Whether it takes data (keys typed, events sensed) now (user, 2026-10-13): only while a board
	 * holds it on its bus, powers it and runs a program. False: it drops everything it holds for a
	 * program, and drops what comes in until it's true again. Set by the board; false at first. (A
	 * program saved as its computer unloads isn't gone: {@link #suspend}.)
	 */
	default void accepting(boolean accepting) {
	}

	/**
	 * Its computer unloads with its program saved ({@code Machine.unload}): it takes no data till
	 * that's back ({@code accepting(true)}), but what it holds is the saved program's, so it stays,
	 * and what the program asked of it goes on ({@link #kept}). A device whose {@link #accepting}
	 * drops anything has its own.
	 */
	default void suspend() {
	}

	/** Whether what it holds is a saved program's: joining its computer again, it isn't cleared. */
	default boolean kept() {
		return false;
	}

	/**
	 * Which bus it was on last ({@link LastBus}): taken by another board's, it starts over, as its
	 * {@link #kept} data was the other's. Null for a device that holds nothing for a program: every
	 * one with {@link #queues} has it.
	 */
	default LastBus lastBus() {
		return null;
	}

	/**
	 * Who to tell, at once, when what it saves ({@link #saved}) or shows changes: the block it's in,
	 * which marks its chunk changed. Minecraft writes only chunks marked changed, at a save or an
	 * unload, so an unmarked change would leave the old copy on disk. Server thread.
	 */
	default void onChange(Runnable changed) {
	}
}
