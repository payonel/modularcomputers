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
 * said, and its last message's translation key. It keeps a log of the commands it runs in its {@code
 * events} queue: what's happening on it. In mcos it's a file: a line written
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
	/** Its log: the commands it ran, kept as a device's events are (a window; lost said), saved with it. */
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.OPERATOR, line, this::changed, this::isAccepting)
		.withEvents("its log, each command it ran: {seq, event = \"command\", command (as run), successes, result, message, key}");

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
		Map<String, Object> entry = new LinkedHashMap<>();
		entry.put("event", COMMAND);
		entry.put("command", DeviceQueues.logged(com.payonel.modularcomputers.runtime.ProgramText.bytes(text)));
		entry.putAll(answer);
		queues.add(entry);
		return Result.ok(answer);
	}

	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues.list();
	}

	@Override
	public com.payonel.modularcomputers.bus.InterruptLine interruptLine() {
		return line;
	}

	/** Its log's entries waiting. */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
	}

	/** It stopped taking data: its log goes. */
	@Override
	protected void dropData() {
		queues.clear();
	}

	@Override
	public void suspend() {
		super.suspend();
		queues.suspend();
	}

	@Override
	public boolean kept() {
		return queues.kept();
	}

	@Override
	public com.payonel.modularcomputers.bus.LastBus lastBus() {
		return queues.lastBus();
	}
}
