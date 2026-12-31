package com.payonel.modularcomputers.runtime;

import java.util.List;

/**
 * A program running on a CPU, as the host drives it: each tick (and when it asks) the server thread
 * carries out its motherboard calls. A Java program attached to an EEPROM (a test's) runs as a
 * coroutine on a virtual thread, a fixed number of calls a tick ({@link ProgramRunner}); Lua on the computer's own thread,
 * its calls limited by server time ({@link LuaRunner}).
 */
public interface Runner {
	/** What a turn ended in. */
	enum State {
		/** Paused mid-run: the next tick carries on. */
		RUNNING,
		/** Waiting for an interrupt. */
		WAITING,
		/** The host stopped it (the machine lost power, aborted or unloaded). */
		STOPPED,
		/** The program turned the machine off (ACPI soft-off): the board cuts its power. */
		POWERED_OFF,
		/** The program asked for a restart: the board turns off and on again. */
		REBOOTING,
		/** The program returned out of its EEPROM: an abort, like Linux's init exiting. */
		RETURNED,
		/** The program threw; see {@link #crash()}. */
		CRASHED,
	}

	State state();

	/** The ids it waits on now, by name; none while it isn't waiting, or only sleeps. */
	default List<String> waitingFor() {
		return List.of();
	}

	/** Whether it sleeps for ever, waiting on nothing: a program that's done, leaving the machine on ({@code Program.park}). */
	default boolean parked() {
		return false;
	}

	/** How many calls the host has answered, all told. */
	long answered();

	/** Why the program crashed, when it did. */
	Throwable crash();

	/**
	 * Host side: lets the program run, answering at most {@code calls} motherboard calls with
	 * {@code board}, the real one, which says what's ready for a waiting program ({@link
	 * Board#ready}). {@code now} is the game tick.
	 */
	State tick(Board board, int calls, long now);

	/** Stops the program, wherever it's paused: the machine lost power or unloaded. */
	void stop();

	/** Whether the host limits it to so many calls a tick ({@link #tick}'s {@code calls}); a Lua CPU is limited by server time instead. */
	default boolean callLimited() {
		return true;
	}

	/**
	 * Server side: the program's state as it runs, to save; empty when it can't be saved (it comes
	 * back aborted, "unsaved"). {@code who}: the computer, as a log names it (which board, where).
	 */
	default java.util.Optional<byte[]> persist(Board board, String who) {
		return java.util.Optional.empty();
	}

	/** Bytes of memory the program holds now (a Lua CPU counts its VM's), for {@link Board#hardware}. */
	default long memoryUsed() {
		return 0;
	}

	/**
	 * Server thread: something changed in what's ready on {@code board}: published to the program as
	 * soon as it rises, like an interrupt controller's status register.
	 */
	default void interruptsRaised(Board board) {
	}

	/** Server thread: these devices, by their names, left the bus (or were replaced): what was taken from them for the program and not yet handed over goes. */
	default void devicesLeft(java.util.Collection<String> names) {
	}

	/** The program's memory, which devices charge what they hold for it to ({@link Arguments#account}). */
	default MemoryAccount memoryAccount() {
		return MemoryAccount.UNLIMITED;
	}

		/** Given how to ask the server thread to {@link #tick} it soon (a runner on its own thread asks when a request comes in). */
	default void serveWith(Runnable serveSoon) {
	}
}
