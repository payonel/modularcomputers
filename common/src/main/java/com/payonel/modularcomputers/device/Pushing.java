package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.Set;

/**
 * What a program does with a piston, the same for every device that is one (the user's, 2027-01-02): a {@link
 * RoboticPiston}, a block on a cable, and a {@link PistonCard} in a robot. {@code push} is a pulse: the arm goes out
 * and comes back on its own; {@code extend} leaves it out until {@code retract}.
 */
public interface Pushing extends Buffered {
	/** Gives its arm on the face named a move ({@link PistonMoves#move}). */
	Result give(Arguments args, RoboticPiston.Motion motion);

	@Method(doc = "push(face): pushes as a piston does on that face (front, back, left, right, up or down: its own, or its robot's), and the arm comes back on its own. An action: its number at once (its result: push, once the arm is back; at once when its arm is out already, ok: nothing to do; or not ok, blocked: name, the first block down its line that won't move, \"\" when no one block is to blame, and face, the side), or false and why it can't start (bad_argument: no such face); a robotic piston's own cable port's side has no arm: its end is blocked at once, by its cable (air when it's linked by Bluetooth)")
	default Result push(Arguments args) {
		return give(args, RoboticPiston.Motion.PUSH);
	}

	@Method(doc = "extend(face): pushes on that face and leaves the arm out until retract(face), or till the robot it's in moves or turns. An action: its number at once (its result: extend, once it's out; at once when it's out already, ok and free; or not ok, blocked, as push's), or false and why it can't start (bad_argument: no such face)")
	default Result extend(Arguments args) {
		return give(args, RoboticPiston.Motion.EXTEND);
	}

	@Method(doc = "retract(face): takes the arm on that face back in (a sticky piston pulls what's in front of it). An action: its number at once (its result: retract, once it's in; at once when no arm is out there, ok: nothing to do; or blocked, on a cable port's side, as push's), or false and why it can't start (bad_argument: no such face)")
	default Result retract(Arguments args) {
		return give(args, RoboticPiston.Motion.RETRACT);
	}

	@Override
	default Set<String> free() {
		return Set.of();
	}

	@Override
	default Set<String> actions() {
		return Set.of("push", "extend", "retract");
	}
}
