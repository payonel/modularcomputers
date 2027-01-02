package com.payonel.modularcomputers.bus;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.runtime.ProgramText;
import org.junit.jupiter.api.Test;

/** What can be a label: text, from a program's UTF-8. */
class LabelTest {
	private static final String FLOPPY = "💾"; // U+1F4BE: two UTF-16 units, four UTF-8 bytes

	private static com.payonel.modularcomputers.runtime.Failure invalid(String text) {
		String given = ProgramText.bytes(text); // (as a program gives it)
		return Label.invalid(ProgramText.text(given), given, 1);
	}

	/** A label's length is in characters: neither the program's UTF-8 bytes nor Java's UTF-16 units. */
	@Test
	void aLabelsLengthIsInCharacters() {
		assertThat(invalid(FLOPPY.repeat(Label.MAX))).as("counted neither in bytes nor in UTF-16 units").isNull();
		assertThat(invalid("é".repeat(Label.MAX))).isNull();
		assertThat(invalid(FLOPPY.repeat(Label.MAX + 1)).table()).containsEntry("why", "limit");
		assertThat(invalid("x".repeat(Label.MAX + 1)).table()).containsEntry("why", "limit");
	}

	@Test
	void aLabelIsPrintableUtf8() {
		assertThat(invalid("backups")).isNull();
		assertThat(invalid("back\nups").table()).containsEntry("why", "bad_argument").containsEntry("expected", "printable");
		assertThat(invalid("back\u0085ups").table()).as("a C1 control").containsEntry("expected", "printable");
		String broken = "Ã("; // (bytes C3 28: not UTF-8)
		assertThat(Label.invalid(ProgramText.text(broken), broken, 1).table()).containsEntry("expected", "printable").containsEntry("value", broken);
	}
}
