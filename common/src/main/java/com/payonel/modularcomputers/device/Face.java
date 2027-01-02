package com.payonel.modularcomputers.device;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * A face, as every device's methods name one and as every device answers (the user's, 2027-01-02):
 * the faces are those of what holds the device (a computer's block, a hub, a robotic piston, a robot), from its
 * front; a card has none of its own. Left and right are the holder's own, as if it stood facing out of its
 * front (the user's, 2026-10-29, as OpenComputers' sides), not a viewer's facing it. Nothing of a
 * device knows the world's directions (north, south...): what holds it turns its faces into them
 * ({@code FieldProjector.Frame}).
 */
public enum Face {
	FRONT, BACK, LEFT, RIGHT, UP, DOWN;

	/** Every face's name, in order. */
	public static final List<String> NAMES = Arrays.stream(values()).map(Face::id).toList();

	/** Its name, as programs see it. */
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** The face {@code name} is. Fails (an {@link IllegalArgumentException}) for a name that's no face's. */
	public static Face named(String name) {
		int at = NAMES.indexOf(name);
		if (at < 0) {
			throw new IllegalArgumentException("no such face: " + name);
		}
		return values()[at];
	}
}
