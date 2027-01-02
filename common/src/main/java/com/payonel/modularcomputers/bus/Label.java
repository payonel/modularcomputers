package com.payonel.modularcomputers.bus;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Where a device's label lives (its item's, the label's one home), read there and, when it can be
 * changed, written there: programs relabel a device through it, as OC's {@code setLabel} did.
 */
public record Label(Supplier<String> read, Consumer<String> write) {
	/** The longest label, in characters (code points): a disk label's, roughly (ext2's is 16, FAT's 11; a little more room). */
	public static final int MAX = 32;
	/** No label, and none to give: a device with no item to keep one on. */
	public static final Label NONE = new Label(() -> null, null);

	public String get() {
		return read.get();
	}

	/** Sets it (null: none); false if it can't be set here. */
	public boolean set(String label) {
		if (write == null) {
			return false;
		}
		write.accept(label);
		return true;
	}

	/**
	 * Gives {@code device} the label a program said ({@code given}, its bytes; null or empty: none), the call's
	 * {@code argument}: done, or why not (it can't be one, or the device {@code name} has no home for one).
	 */
	public static com.payonel.modularcomputers.runtime.Result give(Device device, String name, String given, int argument) {
		String text = null;
		if (given != null && !given.isEmpty()) {
			text = com.payonel.modularcomputers.runtime.ProgramText.text(given); // (kept as text: shown in its item's details)
			com.payonel.modularcomputers.runtime.Failure invalid = invalid(text, given, argument);
			if (invalid != null) {
				return com.payonel.modularcomputers.runtime.Result.fail(invalid);
			}
		}
		return device.relabel(text) ? com.payonel.modularcomputers.runtime.Result.ok()
			: com.payonel.modularcomputers.runtime.Result.fail(com.payonel.modularcomputers.runtime.Failure.denied("not_labelable", name));
	}

	/**
	 * Why {@code label}, text (a program's, decoded from its UTF-8: {@link
	 * com.payonel.modularcomputers.runtime.ProgramText#text}; null when it wasn't UTF-8), can't be
	 * one (its call's {@code argument}, {@code given} the program's bytes), or null: not UTF-8, too
	 * long (more than {@link #MAX} characters, each code point one: an emoji counts once), or not
	 * printable (a control character, C0 or C1).
	 */
	public static com.payonel.modularcomputers.runtime.Failure invalid(String label, String given, int argument) {
		if (label == null || !label.codePoints().allMatch(Label::printable)) {
			return com.payonel.modularcomputers.runtime.Failure.badArgument(argument, given, "printable");
		} else if (label.codePointCount(0, label.length()) > MAX) {
			return com.payonel.modularcomputers.runtime.Failure.limit("label", MAX);
		}
		return null;
	}

	/** A character a label can hold: none of the controls (C0, DEL, C1). */
	private static boolean printable(int c) {
		return c >= ' ' && (c < 0x7F || c > 0x9F);
	}
}
