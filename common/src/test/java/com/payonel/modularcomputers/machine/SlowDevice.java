package com.payonel.modularcomputers.machine;

import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.device.Buffered;
import com.payonel.modularcomputers.device.DeviceQueues;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.Map;
import java.util.Set;

/**
 * The tests' buffered device: {@code work(ticks)} runs for that many of its ticks ({@link #tick},
 * the test's), {@code peek()} is a command done at once (its answer: works done), {@code get}
 * and {@code stop} are free.
 */
public final class SlowDevice implements com.payonel.modularcomputers.bus.Device, Buffered {
	private final InterruptLine line = new InterruptLine();
	private boolean accepting;
	private final DeviceQueues queues = new DeviceQueues(DeviceType.FABRICATOR, line, () -> {
	}, () -> accepting).withActions("works done").withEvents("news of its own");

	@Override
	public Set<String> actions() {
		return Set.of("work");
	}

	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues.list();
	}

	/** {@code n} events of its own news at once (a burst). */
	public void newsBurst(int n) {
		for (int i = 0; i < n; i++) {
			queues.add(Map.of("event", "news"));
		}
	}

	/** Results of work it did, unread, {@code n} of them (a program that never read them). */
	public void resultsUnread(int n) {
		for (int i = 0; i < n; i++) {
			queues.ended("work", null);
		}
	}

	/** Ticks left of the command running (0: idle). */
	private long left;
	private long done;
	/**
	 * Which refusal (busy) the work running ends at, just as it refuses (0: none): its end comes
	 * between the refusal and the kernel's next look, the race a loaded host makes now and then, made
	 * on purpose.
	 */
	private int endsAtRefusal;
	private int refusals;

	/** Its work's end comes just as it refuses a command, the {@code nth} time it does. */
	public void endAsItRefuses(int nth) {
		endsAtRefusal = nth;
	}

	/** Which refusal raises news as it's given (0: none): news coming during a waiting command's call, on purpose. */
	private int newsAtRefusal;

	public void newsAsItRefuses(int nth) {
		newsAtRefusal = nth;
	}

	/** Its next refusal raises news as it's given. */
	public void newsAtNextRefusal() {
		newsAtRefusal = refusals + 1;
	}

	/** How often it raises news of its own, in its ticks (0: never): a device that's never quiet. */
	private int chatter;
	private int ticked;

	public void chatterEvery(int ticks) {
		chatter = ticks;
	}

	@Override
	public DeviceType type() {
		return DeviceType.FABRICATOR;
	}

	@Override
	public Set<String> free() {
		return Set.of("get", "stop");
	}

	/** The work asked for, and its arguments as the board gave them (a stopped work's call). */
	private long asked;
	private java.util.List<Object> workArgs = java.util.List.of();

	@Override
	public void called(String method, java.util.List<Object> args) {
		if ("work".equals(method)) {
			workArgs = DeviceQueues.given(args);
		}
	}

	@Override
	public boolean busy() {
		return left > 0;
	}

	@Override
	public String refusal(String method) {
		if (left <= 0) {
			return null;
		}
		refusals++;
		if (refusals == newsAtRefusal) {
			queues.add(Map.of("event", "news"));
		}
		if (refusals == endsAtRefusal) {
			left = 1;
			tick(); // (busy, and then done: its end is waiting before anyone looks)
		}
		return BUSY;
	}

	/** Whether it's idle: a look too, that what comes at a refusal comes at (news, its work's end). */
	@Method(doc = "sync(): whether it's idle")
	@Override
	public Result sync(Arguments args) {
		return Result.ok(refusal(SYNC) == null);
	}

	@Method(doc = "work(ticks): works that many ticks; its number at once (its result: work)")
	public Result work(Arguments args) {
		long ticks = args.checkInteger(0);
		if (ticks < 1) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.badArgument(1, ticks, "count"));
		}
		left = ticks;
		asked = ticks;
		return Result.ok(queues.begin());
	}

	/** What the world does as a program's peek is served: within its turn. */
	public Runnable asPeeked = () -> {
	};

	@Method(doc = "peek(): how many works it's done")
	public Result peek(Arguments args) {
		asPeeked.run();
		return Result.ok(done);
	}

	@Method(doc = "get(): {working}")
	public Result get(Arguments args) {
		return Result.ok(Map.of("working", left > 0));
	}

	@Method(doc = "stop(): stops its work (its event: work, stopped)")
	public Result stop(Arguments args) {
		if (left > 0) {
			queues.stopped("work", DeviceQueues.call(workArgs, (long) (asked - left)));
			left = 0;
		}
		return Result.ok();
	}

	/** One of its ticks: a work counts down, and ends; its chatter, if it has some. */
	public void tick() {
		if (chatter > 0 && ++ticked % chatter == 0) {
			queues.add(Map.of("event", "news"));
		}
		if (left > 0 && --left == 0) {
			done++;
			queues.ended("work", null);
		}
	}

	public boolean working() {
		return left > 0;
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	@Override
	public void suspend() {
		accepting = false;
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

	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new java.util.LinkedHashMap<>();
		queues.save(saved);
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
	}

	@Override
	public void accepting(boolean accepting) {
		this.accepting = accepting;
		if (!accepting) {
			queues.clear();
			left = 0;
		}
	}
}
