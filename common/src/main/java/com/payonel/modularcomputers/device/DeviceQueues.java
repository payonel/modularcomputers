package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.bus.InterruptLine;
import java.util.ArrayDeque;
import java.util.Map;

/**
 * A device's queues ({@link DeviceQueue}), its one counter, and the one way each thing a device says
 * is built. {@link #lossless} and {@link #lossy} make its queues; the builders here put a result in
 * its {@code actions} and a notice in its {@code events}, so no device can say one another way.
 * <p>
 * <b>{@code seq}</b> (the user's, 2026-12-30): one counter a device, for everything on it: an
 * action's start takes a number ({@link #begin}: its call answers it), and so does every item in
 * every queue of its. A result also says {@code action}, its start's number. Back to zero when its
 * program starts afresh ({@link #clear}); a load goes on from what was saved.
 */
public final class DeviceQueues {
	/** Its device's type, whose ring depth its queues keep ({@link RingDepths}), read as they fill (a reload applies at once); null: everyone's. */
	private final com.payonel.modularcomputers.bus.DeviceType type;
	private final InterruptLine line;
	/** Its card, told when its contents change. */
	private final Runnable changed;
	/** Whether its card takes data now: what comes while it doesn't is dropped. */
	private final java.util.function.BooleanSupplier accepting;
	private final Map<String, Items> queues = new java.util.LinkedHashMap<>();
	private final java.util.List<DeviceQueue> made = new java.util.ArrayList<>();
	/** The last number taken. */
	private long seq;
	/** The action under way's number (0: none): its result says it, however it's ended, given again after a load or a field too. */
	private long action;
	/**
	 * Its program is saved with its computer, which isn't loaded now (its chunk unloaded, or not
	 * loaded yet): what it holds is that program's, for when it goes on, as a save isn't a power cut.
	 * Meanwhile an action's result and a notice still go in (what the program asked for goes on in
	 * the world), but not what the world does, as nothing runs to be told.
	 */
	private boolean kept;
	/** Whose bus its device was on last: what it holds is that board's program's. */
	private final com.payonel.modularcomputers.bus.LastBus lastBus;

	/** The queues of a device of {@code type}. */
	public DeviceQueues(com.payonel.modularcomputers.bus.DeviceType type, InterruptLine line, Runnable changed, java.util.function.BooleanSupplier accepting) {
		this.type = type;
		this.line = line;
		this.changed = changed;
		this.accepting = accepting;
		this.lastBus = new com.payonel.modularcomputers.bus.LastBus(changed);
	}

	/** Its device's {@link com.payonel.modularcomputers.bus.Device#lastBus}, saved with the queues. */
	public com.payonel.modularcomputers.bus.LastBus lastBus() {
		return lastBus;
	}

	/** Its results' queue: what a program asked for is never thrown away. */
	public DeviceQueues withActions(String doc) {
		lossless(DeviceQueue.ACTIONS, doc);
		return this;
	}

	/** Its events' queue: what the world does, or a log. */
	public DeviceQueues withEvents(String doc) {
		lossy(DeviceQueue.EVENTS, doc);
		return this;
	}

	/** An events' queue one deep: each event says how its device is now ({@link #state}), so the last takes the place of the one before. */
	public DeviceQueues withLatest(String doc) {
		add(new Lossy(DeviceQueue.EVENTS, doc, 1));
		return this;
	}

	private void add(Items queue) {
		queues.put(queue.name(), queue);
		made.add(queue);
	}

	/** A lossless queue of its own: it refuses while it's full. */
	public Lossless lossless(String name, String doc) {
		Lossless queue = new Lossless(name, doc);
		add(queue);
		return queue;
	}

	/** A lossy queue of its own: its oldest go, a tick's at a time. */
	public Lossy lossy(String name, String doc) {
		Lossy queue = new Lossy(name, doc, 0);
		add(queue);
		return queue;
	}

	/** Its queues, in the order it made them. */
	public java.util.List<DeviceQueue> list() {
		return java.util.Collections.unmodifiableList(made);
	}

	public DeviceQueue queue(String name) {
		return queues.get(name);
	}

	/** Its queue's next item, taken (null: none): a holder's own look, and tests'. */
	@SuppressWarnings("unchecked")
	public Map<String, Object> take(String name) {
		return (Map<String, Object>) queues.get(name).read(Long.MAX_VALUE).first();
	}

	/** A queue of items (tables), each with its number. */
	public abstract class Items implements DeviceQueue {
		private final String name;
		private final String doc;
		final ArrayDeque<Map<String, Object>> items = new ArrayDeque<>();

		private Items(String name, String doc) {
			this.name = name;
			this.doc = doc;
		}

		@Override
		public String name() {
			return name;
		}

		@Override
		public String doc() {
			return doc;
		}

		@Override
		public long capacity() {
			return RingDepths.of(type);
		}

		@Override
		public long used() {
			return items.size();
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result read(long max) {
			Map<String, Object> first = items.pollFirst();
			if (first != null) {
				changed.run();
			}
			return com.payonel.modularcomputers.runtime.Result.ok((Object) first);
		}

		/** Puts an item in, its number first, and raises the device's line. */
		void keep(Map<String, Object> item) {
			items.addLast(item);
			changed.run();
			line.raise();
		}

		void empty() {
			items.clear();
		}
	}

	/** A lossless queue: nothing in it is ever thrown away, so it refuses while it's full. */
	public final class Lossless extends Items {
		private Lossless(String name, String doc) {
			super(name, doc);
		}

		@Override
		public boolean lossless() {
			return true;
		}

		/** Puts an item in if there's room and its card takes data now: whether it did (its sender hears, and tries again). */
		public boolean offer(Map<String, Object> item) {
			if (!accepting.getAsBoolean() || full()) {
				return false;
			}
			keep(numbered(item, 0));
			return true;
		}

		/** Its refusal while it's full: a limit of this queue. */
		public com.payonel.modularcomputers.runtime.Failure refusal() {
			return com.payonel.modularcomputers.runtime.Failure.limit(name(), capacity());
		}
	}

	/**
	 * A lossy queue: past its capacity its oldest go, whatever they are, and the next item read says how
	 * many did ({@code lost}), as evdev's SYN_DROPPED comes where the gap is. They go once a tick, after
	 * its program's turn ({@link #trim}, its machine's), so nothing of a burst is gone before its program
	 * could read any; at once when nobody has a turn to come (its program's saved, its computer not
	 * loaded), and when only its last means anything.
	 */
	public final class Lossy extends Items {
		/** Gone since the last item read: what the next one says. */
		private long lost;

		/** The most it holds, its own (0: its device's ring depth). */
		private final int depth;

		private Lossy(String name, String doc, int depth) {
			super(name, doc);
			this.depth = depth;
		}

		@Override
		public long capacity() {
			return depth > 0 ? depth : super.capacity();
		}

		@Override
		public boolean lossless() {
			return false;
		}

		public void add(Map<String, Object> item) {
			if (accepting.getAsBoolean()) { // (else its card takes no data now)
				push(item);
			}
		}

		private void push(Map<String, Object> item) {
			Map<String, Object> numbered = numbered(item, 0);
			if (depth > 0 || !accepting.getAsBoolean()) {
				drop(capacity() - 1);
			}
			keep(numbered);
		}

		/** Its oldest go till {@code left} are left: whether any did. */
		private boolean drop(long left) {
			long before = lost;
			while (items.size() > left) {
				items.removeFirst();
				lost++;
			}
			return lost > before;
		}

		@Override
		public void trim() {
			if (drop(capacity())) {
				changed.run();
			}
		}

		@Override
		public com.payonel.modularcomputers.runtime.Result read(long max) {
			com.payonel.modularcomputers.runtime.Result read = super.read(max);
			if (lost > 0 && read.first() instanceof Map<?, ?> item) {
				@SuppressWarnings("unchecked")
				Map<String, Object> said = new java.util.LinkedHashMap<>((Map<String, Object>) item);
				said.put("lost", lost);
				lost = 0;
				return com.payonel.modularcomputers.runtime.Result.ok((Object) said);
			}
			return read;
		}

		@Override
		void empty() {
			super.empty();
			lost = 0;
		}
	}

	/** An item with its number ({@code seq}) first, and its action's when it's one's result. */
	private Map<String, Object> numbered(Map<String, Object> item, long action) {
		Map<String, Object> numbered = new java.util.LinkedHashMap<>();
		numbered.put("seq", ++seq);
		item.forEach((field, value) -> {
			numbered.put(field, value);
			if (action != 0 && field.equals("event")) {
				numbered.put("action", action);
			}
		});
		return numbered;
	}

	/** Another number of its counter (for what a handle of its device's says, in a queue of the handle's own). */
	long next() {
		return ++seq;
	}

	/**
	 * An action starts: its number, what its call answers and its result says ({@code action}). One
	 * already under way given again (taken while its robot was held, or under way at a save) keeps its own.
	 */
	public long begin() {
		if (action == 0) {
			action = ++seq;
		}
		return action;
	}

	/**
	 * An action's result, in {@code actions}: never refused here, as the board refused the action's
	 * start while the queue was full, and one runs at a time.
	 */
	private void put(Map<String, Object> result) {
		long of = begin(); // (one that ended with no start said: its own number)
		action = 0;
		if (accepting.getAsBoolean() || kept) {
			queues.get(DeviceQueue.ACTIONS).keep(numbered(result, of));
		}
	}

	/** A notice, in {@code events}: what no program asked for. */
	private void tell(Map<String, Object> notice) {
		if (accepting.getAsBoolean() || kept) {
			((Lossy) queues.get(DeviceQueue.EVENTS)).push(notice);
		}
	}

	/**
	 * An event without a why (a sensor's sighting, a change): a why is only ever built by its own
	 * method here (the user's: one shape each, no deviating), so an event that has one is refused.
	 */
	public void add(Map<String, Object> event) {
		if (event.containsKey("why")) {
			throw new IllegalArgumentException("a why is built by its own method, not added: " + event.get("why"));
		}
		((Lossy) queues.get(DeviceQueue.EVENTS)).add(event);
	}

	/**
	 * How its device is now, in {@code events}: what a program gave it goes on while that's saved with
	 * its computer unloaded (a sound card plays out), so it's told of it as of a notice.
	 */
	public void state(Map<String, Object> event) {
		tell(event);
	}

	/**
	 * A log's entry (a device's record of what a program was already answered: the network card's
	 * traffic, the internet card's requests), in {@code events}: built by its device from the
	 * builders (a refusal's fields a {@link com.payonel.modularcomputers.runtime.Failure}'s, an end's
	 * {@link #failed}), so its why isn't refused here as {@link #add}'s is.
	 */
	void record(Map<String, Object> entry) {
		((Lossy) queues.get(DeviceQueue.EVENTS)).add(entry);
	}

	/**
	 * A buffered device's command done ({@link Buffered}): {@code {event = method, ok = true[,
	 * result]}}. A command that didn't do it ends by its why's own method (stopped, blocked...), so
	 * no why is ever built another way (the user's). News.
	 */
	public void ended(String method, Object result) {
		Map<String, Object> event = new java.util.LinkedHashMap<>();
		event.put("event", method);
		event.put("ok", true);
		if (result != null) {
			event.put("result", com.payonel.modularcomputers.runtime.Values.normalize(result));
		}
		put(event);
	}

	/**
	 * A command refused as it was given again (taken while its robot was held, given once let go):
	 * its end says why in its why's shape, as the call's answer would have (the user's: an answer at
	 * once and the event it becomes are one shape). Only a refusal with an event's shape can be.
	 */
	public void refused(String event, com.payonel.modularcomputers.runtime.Result refusal, Map<String, Object> call) {
		if (Buffered.FAULT.equals(refusal.error())) {
			fault(event, refusal.failure(), call);
			return;
		}
		throw new IllegalArgumentException("no event shape for the refusal " + refusal.error());
	}

	/**
	 * Something wrong with the machine itself (the user's: one shape): {@code {event, ok = false, why =
	 * "fault", condition, part, message, call}}, the fault's own fields ({@link
	 * com.payonel.modularcomputers.runtime.Failure#missing}...).
	 */
	public void fault(String event, com.payonel.modularcomputers.runtime.Failure fault, Map<String, Object> call) {
		Map<String, Object> failed = withCall(event, faultOf(fault), call);
		failed.remove("call");
		failed.putAll(fault.fields());
		failed.put("call", call);
		put(failed);
	}

	/**
	 * An action done as it's given: from its start to its end, {@code work}, the number its call answers
	 * with its result in {@code actions} already. What's wrong with the call is refused before this, so
	 * what {@code work} fails with is the machine's: a fault.
	 */
	com.payonel.modularcomputers.runtime.Result atOnce(String method, java.util.List<Object> args, java.util.function.Supplier<com.payonel.modularcomputers.runtime.Result> work) {
		long number = begin();
		com.payonel.modularcomputers.runtime.Result done = work.get();
		if (done.failed()) {
			fault(method, done.failure(), call(given(args), 0L)); // (progress: none of it can be counted on)
		} else {
			ended(method, null);
		}
		return com.payonel.modularcomputers.runtime.Result.ok(number);
	}

	/** A fault no program's command met (a field letting go, its power gone), a notice: {@code {event = "notice", why = "fault", condition, part, message}}. */
	public void faultNotice(com.payonel.modularcomputers.runtime.Failure fault) {
		Map<String, Object> notice = notice(faultOf(fault));
		notice.putAll(fault.fields());
		tell(notice);
	}

	private static String faultOf(com.payonel.modularcomputers.runtime.Failure fault) {
		if (!Buffered.FAULT.equals(fault.why())) {
			throw new IllegalArgumentException("not a fault: " + fault.why());
		}
		return fault.why();
	}

	/** A robot shoved off where its last command left it, a notice: {@code {event = "notice", why = "shove", drift}}. */
	public void shove(Map<String, Object> drift) {
		Map<String, Object> notice = notice(Buffered.SHOVE);
		notice.put("drift", drift);
		tell(notice);
	}

	/** A robot's fall, as it begins and as it lands, a notice: {@code {event = "notice", why = "fall", drift, below}}. */
	public void fall(Map<String, Object> drift, String below) {
		Map<String, Object> notice = notice(Buffered.FALL);
		notice.put("drift", drift);
		notice.put("below", below);
		tell(notice);
	}

	/** A field taking hold of a robot ({@code id} the field's own) or letting go ({@code ""}), a notice: {@code {event = "notice", why = "held", id}}. */
	public void heldNotice(String id) {
		Map<String, Object> notice = notice(Buffered.HELD);
		notice.put("id", id == null ? "" : id);
		tell(notice);
	}

	private static Map<String, Object> notice(String why) {
		Map<String, Object> notice = new java.util.LinkedHashMap<>();
		notice.put("event", "notice");
		notice.put("why", why);
		return notice;
	}

	/**
	 * Something ended because a program called its device's stop (the user's: one shape, wherever
	 * it's said, always a method's end): {@code {event = method, ok = false, why = "stopped", call}}.
	 */
	public void stopped(String event, Map<String, Object> call) {
		put(withCall(event, Buffered.STOPPED, call));
	}

	/**
	 * What its input makes nothing (the user's: one shape, a craft's grid empty or matching no recipe):
	 * {@code {event, ok = false, why = "missing_inputs", name, call}}, {@code name} what it was making (its
	 * last craft's, "" when none was made).
	 */
	public void missingInputs(String event, String name, Map<String, Object> call) {
		put(named(withCall(event, Buffered.MISSING_INPUTS, call), name));
	}

	/**
	 * No room for its output (the user's: one shape, a craft's storage full): {@code {event, ok =
	 * false, why = "no_space", name, call}}, {@code name} what it would have made.
	 */
	public void noSpace(String event, String name, Map<String, Object> call) {
		put(named(withCall(event, Buffered.NO_SPACE, call), name));
	}

	/**
	 * Blocked, no program's command (a field let go of what it held, out of its reach), a notice:
	 * {@code {event = "notice", why = "blocked", name, face}}, as {@link #blocked}'s.
	 */
	public void blockedNotice(String block, String face) {
		Map<String, Object> notice = notice(Buffered.BLOCKED);
		notice.put("name", block == null ? "" : block);
		notice.put("face", face);
		tell(notice);
	}

	/**
	 * A robot's pathfinding walk met what the way it found didn't expect (the user's, 2026-11-14), a
	 * notice as it searches again from there: {@code {event = "notice", why = "blocked", name, face,
	 * position}}, as {@link #blocked}'s, {@code position} where it stood as it met it (from its origin,
	 * as a position is given: forward, right, up, heading).
	 */
	public void blockedOnItsWay(String block, String face, Map<String, Object> position) {
		Map<String, Object> notice = notice(Buffered.BLOCKED);
		notice.put("name", block == null ? "" : block);
		notice.put("face", java.util.Objects.requireNonNull(face, "face"));
		notice.put("position", java.util.Objects.requireNonNull(position, "position"));
		tell(notice);
	}

	/** An end with a thing's name ("" for none, never nil), before its call. */
	private static Map<String, Object> named(Map<String, Object> ended, String name) {
		Object call = ended.remove("call");
		ended.put("name", name == null ? "" : name);
		ended.put("call", call);
		return ended;
	}

	/**
	 * An end kept outside a queue (a record of its own: the internet card's access log), built here as
	 * every end is: done, {@code {event, ok = true, result}}; failed, {@code {event, ok = false, why,
	 * ...its fields, call}}, the failure's own shape; stopped, {@code {event, ok = false, why =
	 * "stopped", call}}.
	 */
	public static Map<String, Object> done(String event, Object result) {
		Map<String, Object> ended = new java.util.LinkedHashMap<>();
		ended.put("event", event);
		ended.put("ok", true);
		if (result != null) {
			ended.put("result", com.payonel.modularcomputers.runtime.Values.normalize(result));
		}
		return ended;
	}

	public static Map<String, Object> failed(String event, com.payonel.modularcomputers.runtime.Failure failure, Map<String, Object> call) {
		Map<String, Object> ended = withCall(event, failure.why(), call);
		ended.remove("call");
		ended.putAll(failure.fields());
		ended.put("call", call);
		return ended;
	}

	/** An end for a queue of a handle's own: its action's number after its event, and {@code who} it was with, if that's said, after its ok. */
	static Map<String, Object> ofAction(Map<String, Object> end, long action, Map<String, Object> who) {
		Map<String, Object> said = new java.util.LinkedHashMap<>();
		said.put("event", end.remove("event"));
		said.put("action", action);
		said.put("ok", end.remove("ok"));
		said.putAll(who);
		said.putAll(end);
		return said;
	}

	public static Map<String, Object> stoppedEnd(String event, Map<String, Object> call) {
		return withCall(event, Buffered.STOPPED, call);
	}

	/** A result that says only its why and its call. */
	private static Map<String, Object> withCall(String event, String why, Map<String, Object> call) {
		Map<String, Object> ended = new java.util.LinkedHashMap<>();
		ended.put("event", event);
		ended.put("ok", false);
		ended.put("why", why);
		ended.put("call", call);
		return ended;
	}

	/**
	 * A move a block stopped (the user's: one shape, wherever it's said): {@code {event = event, ok =
	 * false, why = "blocked", name, face}}, {@code name} the block's (its registry id; {@code ""} when no one
	 * block can be named: null given), {@code face} the side of what moved that met it, in the
	 * device's own terms; and its call.
	 */
	public void blocked(String event, String block, String face, Map<String, Object> call) {
		Map<String, Object> blocked = new java.util.LinkedHashMap<>();
		blocked.put("event", event);
		blocked.put("ok", false);
		blocked.put("why", Buffered.BLOCKED);
		blocked.put("name", block == null ? "" : block); // (a thing's name: its registry id, the user's)
		blocked.put("face", face);
		blocked.put("call", call);
		put(blocked);
	}

	/**
	 * A command under way at a save that couldn't go on after the load (the user's: one shape, a
	 * fallback: a command goes on after a load when it can): {@code {event = method, ok = false, why =
	 * "interrupted", call}}.
	 */
	public void interrupted(String event, Map<String, Object> call) {
		Map<String, Object> interrupted = new java.util.LinkedHashMap<>();
		interrupted.put("event", event);
		interrupted.put("ok", false);
		interrupted.put("why", Buffered.INTERRUPTED);
		interrupted.put("call", call);
		put(interrupted);
	}

	/**
	 * What a command was acting on is gone (the user's: one shape): {@code {event, ok = false, why =
	 * "lost", name, id, at, call}}: its name (registry id), its own id ("" for a block), where it last
	 * was ({forward, right, up}, the device's frame).
	 */
	public void lost(String event, String name, String id, Map<String, Object> at, Map<String, Object> call) {
		put(thing(event, Buffered.LOST, name, id, at, call));
	}

	/**
	 * The game won't let what a command acted on be broken (the user's: one shape, the same fields as
	 * {@link #lost}'s): {@code {event, ok = false, why = "unbreakable", name, id, at, call}}.
	 */
	public void unbreakable(String event, String name, String id, Map<String, Object> at, Map<String, Object> call) {
		put(thing(event, Buffered.UNBREAKABLE, name, id, at, call));
	}

	/** A result over a thing: its why, what (its name, its id) and where, and the call. */
	private static Map<String, Object> thing(String event, String why, String name, String id, Map<String, Object> at, Map<String, Object> call) {
		Map<String, Object> thing = new java.util.LinkedHashMap<>();
		thing.put("event", event);
		thing.put("ok", false);
		thing.put("why", why);
		thing.put("name", name == null ? "" : name);
		thing.put("id", id == null ? "" : id);
		thing.put("at", at);
		thing.put("call", call);
		return thing;
	}

	/** Its own loss, no program's command (a field's: what it held is gone), a notice: {@code {event = "notice", why = "lost", name, id, at}}. */
	public void lostNotice(String name, String id, Map<String, Object> at) {
		Map<String, Object> lost = new java.util.LinkedHashMap<>();
		lost.put("event", "notice");
		lost.put("why", Buffered.LOST);
		lost.put("name", name == null ? "" : name);
		lost.put("id", id == null ? "" : id);
		lost.put("at", at);
		tell(lost);
	}

	/**
	 * A positional command over time given off where its last command left it (the user's: one
	 * shape): {@code {event, ok = false, why = "drifted", drift = {forward, right, up, heading}, call}}.
	 */
	public void drifted(String event, Map<?, ?> drift, Map<String, Object> call) {
		Map<String, Object> drifted = new java.util.LinkedHashMap<>();
		drifted.put("event", event);
		drifted.put("ok", false);
		drifted.put("why", Buffered.DRIFTED);
		drifted.put("drift", drift);
		drifted.put("call", call);
		put(drifted);
	}

	/**
	 * The most of a call's arguments a device keeps, in bytes (a string's; each value costs {@link
	 * #KEPT_VALUE} too): a result holds them till it's read, in the server's memory, not the
	 * program's, and no action takes near as much.
	 */
	public static final int KEPT_BYTES = 1024;
	private static final int KEPT_VALUE = 8;
	/** The most of a text a log's entry keeps, in bytes (a command, a URL), for the same reason. */
	public static final int LOGGED_BYTES = 2048;

	/** A text as a log's entry keeps it: its start, if it's longer than {@link #LOGGED_BYTES}. */
	static String logged(String text) {
		return text.length() > LOGGED_BYTES ? text.substring(0, LOGGED_BYTES) : text;
	}

	/** A call's arguments as kept: as given, their trailing nils dropped (a Lua call's count), and what's past {@link #KEPT_BYTES}. */
	public static java.util.List<Object> given(java.util.List<Object> args) {
		int n = args.size();
		while (n > 0 && args.get(n - 1) == null) {
			n--;
		}
		return kept(args.subList(0, n), new int[] {KEPT_BYTES});
	}

	/** As much of a list as there's room left for. */
	private static java.util.List<Object> kept(java.util.List<?> values, int[] left) {
		java.util.List<Object> kept = new java.util.ArrayList<>();
		for (Object value : values) {
			if (left[0] < KEPT_VALUE) {
				break;
			}
			kept.add(kept(value, left));
		}
		return java.util.Collections.unmodifiableList(kept);
	}

	private static Object kept(Object value, int[] left) {
		left[0] -= KEPT_VALUE;
		if (value instanceof String text) {
			int length = Math.min(text.length(), Math.max(0, left[0]));
			left[0] -= length;
			return length == text.length() ? text : text.substring(0, length);
		} else if (value instanceof java.util.List<?> list) {
			return kept(list, left);
		} else if (value instanceof Map<?, ?> map) {
			Map<Object, Object> kept = new java.util.LinkedHashMap<>();
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				if (left[0] < 2 * KEPT_VALUE) {
					break;
				}
				kept.put(kept(entry.getKey(), left), kept(entry.getValue(), left));
			}
			return java.util.Collections.unmodifiableMap(kept);
		}
		return value;
	}

	/**
	 * A cut-short command's call (the user's): {@code {args, progress}}, its arguments as the program
	 * gave them (a list, {@link #given}) and how far it got, in their terms.
	 */
	public static Map<String, Object> call(java.util.List<Object> args, Object progress) {
		Map<String, Object> call = new java.util.LinkedHashMap<>();
		call.put("args", args);
		call.put("progress", progress);
		return call;
	}

	/** Its program's gone, or another starts: its queues empty, its counter back to zero. */
	public void clear() {
		kept = false;
		boolean had = queues.values().stream().anyMatch(queue -> !queue.items.isEmpty());
		queues.values().forEach(Items::empty);
		seq = 0;
		action = 0;
		if (had) {
			changed.run();
		}
	}

	/** Its computer unloads, its program saved: what it holds stays, for when it's back ({@link #kept}). */
	public void suspend() {
		kept = true;
	}

	/** Whether what it holds is a saved program's, not going on yet. */
	public boolean kept() {
		return kept && !accepting.getAsBoolean();
	}

	/** What it holds, to save: each queue's items, how many its lossy ones lost since the last kept, and its counter. */
	public void save(Map<String, Object> saved) {
		save(saved, java.util.List.of());
	}

	/** And a log's entries on their way to it ({@link #record}, at its device's next tick), after those. */
	void save(Map<String, Object> saved, java.util.Collection<Map<String, Object>> coming) {
		Map<String, Object> kept = new java.util.LinkedHashMap<>();
		long last = seq;
		for (Items queue : queues.values()) {
			java.util.List<Object> items = new java.util.ArrayList<>(queue.items);
			if (queue.name().equals(DeviceQueue.EVENTS)) {
				for (Map<String, Object> entry : coming) {
					Map<String, Object> numbered = new java.util.LinkedHashMap<>();
					numbered.put("seq", ++last);
					numbered.putAll(entry);
					items.add(numbered);
				}
			}
			Map<String, Object> one = new java.util.LinkedHashMap<>();
			one.put("items", items);
			if (queue instanceof Lossy lossy) {
				one.put("lost", lossy.lost);
			}
			kept.put(queue.name(), one);
		}
		saved.put("queues", kept);
		saved.put("seq", last);
		saved.put("action", action);
		saved.put("kept", accepting.getAsBoolean() || this.kept);
		lastBus.save(saved);
	}

	/** Takes back what {@link #save} kept. */
	@SuppressWarnings("unchecked")
	public void restore(Map<String, Object> saved) {
		Map<?, ?> kept = saved.get("queues") instanceof Map<?, ?> map ? map : Map.of();
		for (Items queue : queues.values()) {
			queue.empty();
			Map<?, ?> one = kept.get(queue.name()) instanceof Map<?, ?> map ? map : Map.of();
			if (one.get("items") instanceof java.util.List<?> items) {
				for (Object item : items) { // (all of them: a setting made smaller since refuses, or drops, after its program's turn)
					if (item instanceof Map<?, ?> map) {
						queue.items.addLast((Map<String, Object>) map);
					}
				}
			}
			if (queue instanceof Lossy lossy) {
				lossy.lost = one.get("lost") instanceof Long n ? n : 0;
			}
		}
		seq = saved.get("seq") instanceof Long n ? n : 0;
		action = saved.get("action") instanceof Long n ? n : 0;
		this.kept = Boolean.TRUE.equals(saved.get("kept"));
		lastBus.restore(saved);
	}
}
