package com.payonel.modularcomputers.runtime;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Text across the line between a program and the host. A program's strings are bytes, and reach
 * the host a char a byte (ISO-8859-1: what {@link Arguments} holds, and what a device answers with
 * goes back so); text the host keeps as text (a label, shown in an item's details) is UTF-8 in
 * those bytes, as everything a program writes is: decoded as it comes in, encoded as it goes out.
 */
public final class ProgramText {
	private ProgramText() {
	}

	/** Text as the bytes a program reads (UTF-8, a char a byte). */
	public static String bytes(String text) {
		return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
	}

	/** A program's bytes (a char a byte) as the text they encode, or null when they aren't UTF-8. */
	public static String text(String bytes) {
		try {
			return StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(bytes.getBytes(StandardCharsets.ISO_8859_1)))
				.toString();
		} catch (CharacterCodingException e) {
			return null;
		}
	}
}
