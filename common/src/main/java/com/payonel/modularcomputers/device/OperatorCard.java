package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * An operator card (user design, 2026-10-24; OpenComputers' debug card, named for Minecraft's
 * operators: Lua has its own debug): creative only, it runs server commands as a command block
 * does, at its block, with a command block's permission ({@code time set day}, {@code weather
 * clear}, {@code give}...; not an operator's own, {@code op} or {@code stop}). Each command and what
 * it said go to the server's log. A command that ran answers with what Minecraft gave of it, as an
 * HTTP response is a server's (the user's, 2026-11-10: the card dispatched it; the rest is the
 * command's): how many of its runs succeeded (a command block's SuccessCount), its result, what it
 * said, and its last message's translation key. It keeps its last command's answer, as a command
 * block keeps its SuccessCount and LastOutput ({@link #get}), and a log of the commands it runs
 * ({@link #pull}: what's happening on it, a device's events). In mcos it's a file: a line written
 * is its command's call ({@code command time set day}), and a read gives its log from the file's
 * open on, an entry a line.
 */
public final class OperatorCard extends Card {
	/**
	 * What Minecraft gave of a command: how many of its runs succeeded ({@code successes}: a command
	 * block's SuccessCount), its last run's value ({@code result}: what /execute store result would
	 * keep), what it said ({@code message}: its lines), and its last message's translation key
	 * ({@code key}: the message a command block keeps as its LastOutput; "" for none, or a plain one).
	 */
	public record Outcome(long successes, long result, String message, String key) {
	}

	/** How its block runs a command (in its world, at its place); null: it isn't in one (a client's copy, a test's). */
	private Function<String, Outcome> runner = command -> null;
	/** Its log's event: a command it ran (the method that caused it). */
	public static final String COMMAND = "command";
	private final com.payonel.modularcomputers.bus.InterruptLine line = new com.payonel.modularcomputers.bus.InterruptLine();
	/** Its log: the commands it ran, kept as a device's events are (a window; lost said). Not saved. */
	private final EventQueue log = new EventQueue(com.payonel.modularcomputers.bus.DeviceType.OPERATOR, line, () -> { }, this::isAccepting);
	/** Its last command's answer (a command block's own state: its SuccessCount and LastOutput); null before the first. */
	private Map<String, Object> last;

	public OperatorCard() {
		super(CardKind.OPERATOR);
	}

	/** How its block runs a command. */
	public void runWith(Function<String, Outcome> runner) {
		this.runner = runner;
	}

	@Method(doc = "command(text): runs a server command (a leading / allowed) at the card's block, as a command block does; returns what Minecraft gave of it, {successes (how many of its runs succeeded: 0, it didn't), result (its last run's value), message (what it said), key (its last message's translation key, \"\" for none)}, or false and why: bad_argument (an empty command, or not UTF-8)")
	public Result command(Arguments args) {
		String given = args.checkString(0);
		String text = com.payonel.modularcomputers.runtime.ProgramText.text(given); // (the program's UTF-8, as the game's text)
		if (text == null) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, given, "printable"));
		}
		text = text.strip();
		if (text.startsWith("/")) {
			text = text.substring(1);
		}
		if (text.isEmpty()) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, text, "command")); // (an empty one: nothing to run)
		}
		Outcome outcome = runner.apply(text);
		if (outcome == null) { // (no world to run it in: the host's bug, never a program's)
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.internalError(type().name().toLowerCase(java.util.Locale.ROOT),
				new IllegalStateException("an operator card in no world")));
		}
		Map<String, Object> answer = new LinkedHashMap<>();
		answer.put("successes", outcome.successes());
		answer.put("result", outcome.result());
		answer.put("message", com.payonel.modularcomputers.runtime.ProgramText.bytes(outcome.message())); // (as the program's UTF-8)
		answer.put("key", outcome.key());
		last = answer;
		Map<String, Object> entry = new LinkedHashMap<>();
		entry.put("event", COMMAND);
		entry.put("command", com.payonel.modularcomputers.runtime.ProgramText.bytes(text));
		entry.putAll(answer);
		log.add(entry);
		return Result.ok(answer);
	}

	@Method(doc = "get(): its last command's answer, {successes, result, message, key}, as a command block keeps its own (nil before the first)")
	public Result get(Arguments args) {
		return Result.ok((Object) last);
	}

	@Method(doc = "pull(): its log's oldest entry, a command it ran, {event = \"command\", command (as run), successes, result, message, key}; lost (how many went before it, the log full) when some did; or nil")
	public Result pull(Arguments args) {
		return Result.ok(log.pull());
	}

	@Override
	public String streamMethod() {
		return "pull";
	}

	@Override
	public boolean interruptPending() {
		return log.pending();
	}

	@Override
	public com.payonel.modularcomputers.bus.InterruptLine interruptLine() {
		return line;
	}

	/** It stopped taking data: its log goes. */
	@Override
	protected void dropData() {
		log.clear();
	}

}
