package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The names of a holder's faces. */
class FaceTest {
	@Test
	void aFaceIsNamedFromItsHoldersFront() {
		assertThat(Face.NAMES).containsExactly("front", "back", "left", "right", "up", "down");
		for (Face face : Face.values()) {
			assertThat(Face.named(face.id())).isEqualTo(face);
		}
	}

	@Test
	void nothingElseIsAFace() {
		for (String name : new String[] {"north", "south", "east", "west", "sideways", "Front", ""}) {
			assertThatThrownBy(() -> Face.named(name)).hasMessage("no such face: " + name);
		}
	}
}
