package com.payonel.modularcomputers.runtime;

import java.util.List;
import java.util.concurrent.SynchronousQueue;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Runs a program as a coroutine on its own virtual thread, handing control back and forth with
 * the host (the server tick) so only one side runs at a time. Every motherboard call the program
 * makes is a request the host carries out on its own thread, then answers; so device methods
 * always run on the server thread.
 * <p>
 * The host decides when the program runs: each {@link #tick} it answers at most a fixed number
 * of calls, then leaves the program paused in its next call until the next tick. A program
 * waiting for an interrupt stays paused until one is pending or its time is up. The program
 * can't refuse: every call is a point where the host takes over.
 * <p>
 * Not saveable: a running program's state lives in its thread. When the machine unloads, the
 * program stops.
 */
public final class ProgramRunner implements Runner {
	/** Something the program asks the host for. */
	public sealed interface Request {
	}

	/** A motherboard call, answered with its result. */
	public record Call(Function<Board, Object> call) implements Request {
	}

	/** Wait until one of {@code sources} is ready, or game tick {@code until}; answered with those that are, by id. */
	public record Wait(long until, List<WaitSource> sources) implements Request {
	}

	/** The program returned out of its EEPROM: an abort. */
	private record Returned() implements Request {
	}

	/** The program turned the machine off, or asked for a restart. */
	private record Power(State end) implements Request {
	}

	/** The program threw: the CPU's abort screen. */
	private record Crashed(Throwable error) implements Request {
	}

	/** Unwinds a stopped program's thread. An Error, so ordinary catch blocks let it through. */
	private static final class Stopped extends Error {
		Stopped() {
			super(null, null, false, false);
		}
	}

	private final SynchronousQueue<Object> toProgram = new SynchronousQueue<>();
	private final SynchronousQueue<Request> toHost = new SynchronousQueue<>();
	private final Thread thread;
	private Request pending;
	private Throwable crash;
	private State state = State.RUNNING;
	/** Calls answered so far, all told. */
	private long answered;

	/** {@code program} runs with a board that sends each call to the host. */
	public ProgramRunner(Consumer<Board> program, String name) {
		Board board = new RemoteBoard(this);
		this.thread = Thread.ofVirtual().name(name).unstarted(() -> {
			Request last;
			try {
				awaitHost();
				program.accept(board);
				last = new Returned();
			} catch (Stopped stopped) {
				return;
			} catch (Throwable error) {
				last = new Crashed(error);
			}
			try {
				toHost.put(last);
			} catch (InterruptedException e) {
				// stopped while reporting: nobody's listening
			}
		});
	}

	@Override
	public State state() {
		return state;
	}

	@Override
	public List<String> waitingFor() {
		return state == State.WAITING && pending instanceof Wait wait ? wait.sources().stream().map(source -> String.valueOf(source.id())).toList() : List.of();
	}

	@Override
	public boolean parked() {
		return state == State.WAITING && pending instanceof Wait wait && wait.sources().isEmpty() && wait.until() == Long.MAX_VALUE;
	}

	@Override
	public long answered() {
		return answered;
	}

	@Override
	public Throwable crash() {
		return crash;
	}

	@Override
	public State tick(Board board, int calls, long now) {
		if (state != State.RUNNING && state != State.WAITING) {
			return state;
		}
		Object answer = null;
		if (pending == null) {
			thread.start(); // the first tick: the program begins
		} else if (pending instanceof Wait wait) {
			answer = over(wait, board, now);
			if (answer == null) {
				return state = State.WAITING;
			}
		} else if (pending instanceof Call call) {
			answer = call.call().apply(board);
			answered++;
			calls--;
		}
		while (true) {
			pending = exchange(answer);
			switch (pending) {
				case Returned returned -> {
					return state = State.RETURNED;
				}
				case Power power -> {
					thread.interrupt(); // its poweroff() never returns: the thread unwinds
					return state = power.end();
				}
				case Crashed crashed -> {
					crash = crashed.error();
					return state = State.CRASHED;
				}
				case Wait wait -> {
					answer = over(wait, board, now);
					if (answer == null) {
						return state = State.WAITING;
					}
				}
				case Call call -> {
					if (calls <= 0) {
						return state = State.RUNNING; // out of calls this tick: the call waits for the next
					}
					answer = call.call().apply(board);
					answered++;
					calls--;
				}
			}
		}
	}

	/** What ends a wait now: what's ready (none: its time's up), or a queue it names that isn't there, looked for each time, as its device may have just come (null: it waits on). */
	private static Object over(Wait wait, Board board, long now) {
		for (WaitSource source : wait.sources()) {
			String unknown = source.unknownQueue(board);
			if (unknown != null) {
				return new Unknown("no queue " + unknown + " on " + source.id());
			}
		}
		java.util.Map<Object, WaitSource.Ready> ready = WaitSource.readyOf(board, wait.sources());
		return ready.isEmpty() && now < wait.until() ? null : ready;
	}

	/** A wait's answer: the program's mistake. */
	private record Unknown(String message) {
	}

	@Override
	public void stop() {
		state = State.STOPPED;
		thread.interrupt();
	}

	private Request exchange(Object answer) {
		try {
			toProgram.put(answer == null ? NOTHING : answer);
			return toHost.take();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted while running a program", e);
		}
	}

	private static final Object NOTHING = new Object();

	/** Program side: send a request, wait for the answer. */
	Object request(Request request) {
		try {
			toHost.put(request);
			return awaitHost();
		} catch (InterruptedException e) {
			throw new Stopped();
		}
	}

	private Object awaitHost() throws InterruptedException {
		Object answer = toProgram.take();
		return answer == NOTHING ? null : answer;
	}

	/** The board a program holds: every call becomes a request to the host. */
	private record RemoteBoard(ProgramRunner runner) implements Board {
		@SuppressWarnings("unchecked")
		private <T> T call(Function<Board, Object> call) {
			return (T) runner.request(new Call(call));
		}

		@Override
		public List<DeviceInfo> list() {
			return call(Board::list);
		}

		@Override
		public com.payonel.modularcomputers.bus.BusStatus status() {
			return call(Board::status);
		}

		@Override
		public java.util.Optional<String> type(String address) {
			return call(board -> board.type(address));
		}

		@Override
		public List<String> methods(String address) {
			return call(board -> board.methods(address));
		}

		@Override
		public java.util.Optional<String> doc(String address, String method) {
			return call(board -> board.doc(address, method));
		}

		@Override
		public Result invoke(String address, String method, Object... args) {
			return call(board -> board.invoke(address, method, args));
		}

		@Override
		public java.util.Optional<java.util.Map<String, QueueInfo>> queues(Object id) {
			return call(board -> board.queues(id));
		}

		@Override
		public Result read(Object id, String queue, long max) {
			return call(board -> board.read(id, queue, max));
		}

		@Override
		public java.util.Optional<List<String>> ready(Object id) {
			return call(board -> board.ready(id));
		}

		@Override
		@SuppressWarnings("unchecked")
		public java.util.Map<Object, WaitSource.Ready> waitForInterrupt(double seconds, Object... sources) {
			List<WaitSource> all = WaitSource.all(sources);
			long now = (long) (Long) runner.request(new Call(Board::uptime));
			long ticks = Math.max(0, Math.round(seconds * 20));
			long until = ticks > Long.MAX_VALUE - now ? Long.MAX_VALUE : now + ticks; // (a wait for ever doesn't wrap round into the past)
			Object answer = runner.request(new Wait(until, all));
			if (answer instanceof Unknown unknown) {
				throw new IllegalArgumentException(unknown.message());
			}
			return (java.util.Map<Object, WaitSource.Ready>) answer;
		}

		@Override
		public Result invoke(Handle handle, String method, Object... args) {
			return call(board -> board.invoke(handle, method, args));
		}

		@Override
		public PowerInfo power() {
			return call(Board::power);
		}

		@Override
		public Object getPowerSensitivity() {
			return call(Board::getPowerSensitivity);
		}

		@Override
		public Result setPowerSensitivity(Object percent) {
			return call(board -> board.setPowerSensitivity(percent));
		}

		@Override
		public java.util.Map<String, Object> lastShutdown() {
			return call(Board::lastShutdown);
		}

		@Override
		public HardwareInfo hardware() {
			return call(Board::hardware);
		}

		@Override
		public java.util.Optional<java.util.Map<String, Object>> info(String address) {
			return call(board -> board.info(address));
		}

		@Override
		public long uptime() {
			return call(Board::uptime);
		}

		@Override
		public long time() {
			return call(Board::time);
		}

		@Override
		public Result setLabel(String address, String label) {
			return call(board -> board.setLabel(address, label));
		}

		@Override
		public void poweroff() {
			runner.request(new Power(State.POWERED_OFF));
			throw new Stopped();
		}

		@Override
		public void reboot() {
			runner.request(new Power(State.REBOOTING));
			throw new Stopped();
		}
	}
}
