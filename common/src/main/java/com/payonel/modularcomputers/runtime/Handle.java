package com.payonel.modularcomputers.runtime;

/**
 * A value a device hands a program to use later, like an open file: Lua's userdata. It offers
 * methods as a device does ({@link Method}), called through {@link Board#invoke(Handle, String,
 * Object...)}. On the host it holds the device that made it and whatever that needs (a real file).
 * It stops working when closed, or when its device loses power or leaves the bus.
 */
public interface Handle {
	boolean isOpen();

	/** What it has for the program, each in a queue of its own, as a device's ({@link com.payonel.modularcomputers.bus.Device#queues}): it works wherever a device's id does. */
	default java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return java.util.List.of();
	}

	/** What a saved program's is made again by after a load (a kind {@code LuaRunner} knows), or null: a program holding one can't be saved. */
	default String persistKind() {
		return null;
	}

	/** What's kept of it, for {@link #persistKind}'s. */
	default byte[] persisted() {
		return new byte[0];
	}

	/**
	 * The program let go of it without closing it (Lua collected it): it gives back what it holds
	 * (memory charged to the program, a disk's reserved space). Server thread.
	 */
	default void abandon() {
	}
}
