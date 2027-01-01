package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.Set;

/**
 * A buffered device (AGENTS.md: buffered devices): it runs one command at a time. Its methods are
 * commands, but {@link #SYNC} and those it names {@link #free} (its live state, its events, {@code stop}): the board refuses a
 * command at once while the device {@link #refusal refuses} one (another is running: {@link #BUSY}),
 * doing nothing; a command that runs over time (an action: {@link #actions}) answers its number and ends in a
 * result, named after its method ({@link DeviceQueues#ended}), its "idle again". Every other device is direct.
 */
public interface Buffered {
	/** Why a command is refused while another is running. */
	String BUSY = "busy";

	/**
	 * Why a move ended: a block in its way (the user's: one shape, wherever it's said). Its event
	 * says which block ({@code name}, the block's id; "" when no one block can be named, never nil) and
	 * which face of what moved met it ({@code face}, in the device's own terms), as {@link DeviceQueues#blocked}
	 * gives them ({@link DeviceQueues#blocked}, the one way it's built).
	 */
	String BLOCKED = "blocked";

	/** Why something ended: a program called its device's stop (the user's: one shape, {@link DeviceQueues#stopped}). */
	String STOPPED = "stopped";

	/**
	 * Why a positional command can't act (the user's: positional, always): its device is off where
	 * its last command left it (a shove, a fall). Answering at once, it fails so; over time, its
	 * event ends so ({@link DeviceQueues#drifted}).
	 */
	String DRIFTED = "drifted";

	/**
	 * Why a command under way at a save ended at the load: it couldn't go on (the user's: a fallback;
	 * a command goes on after a load when it can). One shape ({@link DeviceQueues#interrupted}).
	 */
	String INTERRUPTED = "interrupted";

	/**
	 * Why a command ended: what it was acting on is gone (the user's, one shape: {@link
	 * DeviceQueues#lost}), its name (registry id), its own id ("" for a block) and where it last was.
	 */
	String LOST = "lost";

	/**
	 * Why a command ended: the game won't let what it acted on be broken (the user's, one shape: {@link
	 * DeviceQueues#unbreakable}): its name, its id ("" for a block) and where it is, as {@link #LOST}'s.
	 */
	String UNBREAKABLE = "unbreakable";

	/**
	 * Why a craft ended: what's in its grid makes nothing (the user's, one shape: {@link
	 * DeviceQueues#missingInputs}): an empty grid, or no recipe its pattern matches; and its call.
	 */
	String MISSING_INPUTS = com.payonel.modularcomputers.runtime.Failure.MISSING_INPUTS;

	/**
	 * Why a craft ended: there's no room for what it makes (the user's, one shape: {@link
	 * DeviceQueues#noSpace}): its storage can't take it, or a leftover its grid can't take back; and its call.
	 */
	String NO_SPACE = com.payonel.modularcomputers.runtime.Failure.NO_SPACE;

	/**
	 * Why a command ended, a call was refused, or a notice: something wrong with the machine itself
	 * (the user's, one shape, {@link DeviceQueues#fault}): {@code condition}, {@code part} and {@code
	 * message}; what it needs not there is condition {@code missing}, part one of the {@code MISSING_}
	 * words. A call refused so answers {@code false, {why = "fault", condition, part, message}}.
	 */
	String FAULT = com.payonel.modularcomputers.runtime.Failure.FAULT;
	/** What's missing: a robot's legs (it's on its thrusters, or they're gone). */
	String MISSING_LEGS = "legs";
	/** What's missing: a robot's thrusters (a tier 1 has none). */
	String MISSING_THRUSTERS = "thrusters";
	/** What's missing: power. */
	String MISSING_POWER = "power";
	/** What's missing: a robot's robotics, to work a crafting card (in a case there's none). */
	String MISSING_ROBOTICS = "robotics";

	/** A refusal: a part it needs is missing (a {@link #FAULT}, and what). */
	static com.payonel.modularcomputers.runtime.Result missing(String part) {
		return com.payonel.modularcomputers.runtime.Result.fail(com.payonel.modularcomputers.runtime.Failure.missing(part));
	}

	/** A robot's drift on its spot: none, every field there. */
	java.util.Map<String, Object> NO_DRIFT = java.util.Map.of("forward", 0L, "right", 0L, "up", 0L, "heading", 0L);

	/** How far it is off where its last command left it, {forward, right, up, heading}, for a drifted refusal (a robot's; nothing else drifts). */
	default java.util.Map<String, Object> drift() {
		return NO_DRIFT;
	}

	/** A notice's why: a robot shoved off where its last command left it ({@code drift}), once the shove's over. */
	String SHOVE = "shove";
	/**
	 * A notice's why: a robot's fall nothing asked for, said as it begins and as it lands (the user's,
	 * 2026-11-04): {@code drift}, how far it is off where its last command left it, and {@code below},
	 * the block under it then.
	 */
	String FALL = "fall";
	/**
	 * A refusal (wait: a field holds it), and a notice's why: a field taking hold of a robot, and
	 * letting go ({@code id}: the field's, or "").
	 */
	String HELD = "held";

	/**
	 * The board gives a command (a method not free) with these arguments, as the program gave them,
	 * before calling it: a stopped, blocked or drifted end says them in its call.
	 */
	default void called(String method, java.util.List<Object> args) {
	}

	/** Its methods that answer at once, always: not commands (and {@link #SYNC}, every one's). */
	Set<String> free();

	/** Whether {@code method} answers at once, always: {@link #SYNC}, or one it names {@link #free}. */
	default boolean isFree(String method) {
		return SYNC.equals(method) || free().contains(method);
	}

	/** Whether a command of its own is under way: its queue (one deep) isn't empty. */
	boolean busy();

	/** Every buffered device's sync: whether its queue is empty (the user's: as the sound card's, OSS's). */
	String SYNC = "sync";

	@Method(doc = "sync(): true when no command of its own is under way (its queue is empty), else false, its interrupt saying when; never waits (mcos's devices.sync does). How its actions went is in its results (actions)")
	default Result sync(Arguments args) {
		return Result.ok(!busy());
	}

	/**
	 * Why it can't take {@code method}'s command now (null: it can): {@link #BUSY} while one runs, or
	 * its own reason (a golem in a field: held). Asked only for commands, as each comes. No method of a
	 * device fails with these reasons itself: they mean "wait" (mcos's ioctls say EBUSY, and its lines written and devices library wait).
	 */
	String refusal(String method);

	/**
	 * The device whose news ends the wait {@link #refusal} just gave, when it isn't this one (null): a
	 * crafting card waiting for its robot's moves to end. The board's
	 * refusal names it, so a program (and mcos) knows which device to wait on.
	 */
	default Object blocker(String method) {
		return null;
	}

	/**
	 * The queue of that device whose news ends the wait: its results, as an action of its runs; a
	 * falling robot's {@link com.payonel.modularcomputers.bus.DeviceQueue#EVENTS events} (its landing is
	 * a notice, no program's action), and a held one's.
	 */
	default String waitsFor() {
		return com.payonel.modularcomputers.bus.DeviceQueue.ACTIONS;
	}

	/**
	 * Its actions: the commands that end in a result, in its lossless queue of them ({@link
	 * com.payonel.modularcomputers.bus.DeviceQueue#ACTIONS}). While that's full the board refuses
	 * them (a limit of it), and only them: a call that adds nothing to it is never refused for it.
	 */
	Set<String> actions();
}
