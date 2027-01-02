package com.payonel.modularcomputers.runtime;

import static com.payonel.lungolua.api.LuaApi.*;
import static com.payonel.lungolua.api.LuaAuxLib.luaL_checklstring;
import static com.payonel.lungolua.api.LuaAuxLib.luaL_checkstack;
import static com.payonel.lungolua.api.LuaAuxLib.luaL_error;
import static com.payonel.lungolua.api.LuaAuxLib.luaL_loadbufferx;
import static com.payonel.lungolua.api.LuaAuxLib.luaL_newstate;
import static com.payonel.lungolua.api.LuaAuxLib.luaL_where;
import static com.payonel.lungolua.lib.Linit.luaL_openselectedlibs;
import static com.payonel.lungolua.object.Lnames.lua_registerk;
import static com.payonel.lungolua.lib.Lualib.*;
import static com.payonel.styxlua.Lstyx.luaL_persiststate;
import static com.payonel.styxlua.Lstyx.luaL_restorestate;
import static com.payonel.lungolua.runtime.Ldo.lua_resume;
import static com.payonel.lungolua.runtime.Lstate.lua_newthread;
import static com.payonel.lungolua.vm.Ldebug.lua_budgetleft;

import com.payonel.lungolua.api.HostString;
import com.payonel.lungolua.api.lua_Alloc;
import com.payonel.lungolua.api.lua_KFunction;
import com.payonel.lungolua.api.lua_ResumeResult;
import com.payonel.lungolua.api.lua_UserObject;
import com.payonel.lungolua.api.lua_Writer;
import com.payonel.styxlua.luaL_Restored;
import com.payonel.styxlua.luaL_StyxResult;
import com.payonel.lungolua.bytes.ByteView;
import com.payonel.lungolua.runtime.lua_State;
import com.payonel.modularcomputers.machine.LuaScripts;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * The Lua CPU's host (user design, 2026-10-13): a plain runner for a LungoLua VM, on the computer's
 * own thread (a low-priority platform thread). It runs the CPU's firmware, {@code lua/cpu/machine.lua},
 * as the firmware coroutine and lets it run freely, not once a tick; everything else (the sandbox, the
 * budget and freezes, syscalls) is the firmware's. The firmware coroutine's yields are its requests:
 * <ul>
 * <li>{@code "slice"}: its budget froze the EEPROM's code; a safe point. Resumed at once.</li>
 * <li>{@code "call", name, args...}: a board call. Devices live on the server thread, so the call is
 * carried out there ({@link #tick}, and as soon as the server can: {@code serveSoon}), and the
 * computer's thread waits for its answer.</li>
 * <li>{@code "wait", deadline, held, sources}: the thread sleeps until one of the sources has
 * something in a queue, or isn't there, or the deadline comes ({@code -1}: none); answered with which.</li>
 * <li>{@code "poweroff"}, {@code "reboot"}: the machine turns off (ACPI soft-off), or off and on again; the thread ends.</li>
 * </ul>
 * The firmware coroutine ends with {@code "returned"} (the EEPROM's code returned: a panic), {@code "abort",
 * why} (its text didn't load), or an error (the EEPROM's code crashed).
 * <p>
 * <b>The server's tick is protected by time, not by counting calls</b>: each tick, a computer's calls
 * get {@link #SERVER_NANOS_PER_TICK} of the server thread; past that, they wait for the next tick.
 * Lua itself runs on the computer's thread and costs the server nothing; at most {@link CpuCores}'s
 * many computers run it at once, each holding a core from a resume to its next request.
 * <p>
 * Values cross as {@link Values}: strings as bytes (ISO-8859-1), handles as userdata, the board's
 * records as tables. The Lua state is only ever touched by the computer's thread.
 * <p>
 * <b>Saving a running computer</b> (Styx, LungoLua's persistence, which works from the main thread
 * only, so it's the host's): the server thread pins a request ({@link #persist}) and the computer's
 * thread honours it at its next safe point: the firmware coroutine suspended in a yield, its request still on its
 * stack (a slice, a board call not yet made, or a wait, honoured at once). No Lua runs while it
 * persists. {@link #restore} makes the state again; the restored firmware coroutine's request is on its stack,
 * and the computer's thread carries on with it (a wait starts over). The permanents (the standard
 * library's functions and userdata, named by their path) are worked out the same way in both.
 */
public final class LuaRunner implements Runner {
	/**
	 * How long a computer's board calls may use the server thread each tick: a millisecond, or what
	 * the {@link #SERVER_MILLIS_PROPERTY} system property says (the unit tests give a whole tick: their
	 * host runs them all at once, and a starved test thread spent its millisecond before it worked).
	 */
	public static final long SERVER_NANOS_PER_TICK = TimeUnit.MILLISECONDS.toNanos(Long.getLong(LuaRunner.SERVER_MILLIS_PROPERTY, 1));
	/** The system property that sets {@link #SERVER_NANOS_PER_TICK}, in milliseconds. */
	public static final String SERVER_MILLIS_PROPERTY = "modularcomputers.serverMillisPerTick";
	/** The firmware, in the mod's Lua scripts. */
	private static final String FIRMWARE = "cpu/machine";
	/** What the VM opens: the firmware needs debug (budgets, freezing); it hands out what it chooses. */
	private static final int LIBRARIES = LUA_GLIBK | LUA_COLIBK | LUA_TABLIBK | LUA_STRLIBK | LUA_MATHLIBK | LUA_UTF8LIBK | LUA_DBLIBK;
	/** How deep tables nest between programs and devices. */
	private static final int MAX_DEPTH = 16;
	/** Registry keys: the firmware coroutine, and the permanents (object to name). */
	private static final String FIRMWARE_CO = "modularcomputers.firmware";
	private static final String PERMANENTS = "modularcomputers.perms";
	/** Where the memory baseline rides in the registry, so Styx keeps it with the computer. */
	private static final String BASELINE = "modularcomputers.baseline";
	/**
	 * A save waits as long as it takes (user, 2026-10-13: no timeouts, no kills: the server must try;
	 * a Styx persist that never ends is a real bug). Past this, it's logged, naming the computer:
	 * while it waits (again at each doubling), and once it's done, how long the computer took to
	 * reach a safe point (its freeze) and how long Styx took.
	 */
	private static final long SLOW_SAVE_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
	/**
	 * The permanents: every C function and userdata reachable from the registry and the string
	 * metatable once the libraries are open, and each such userdata's metatable, named by its path
	 * (keys sorted, so two states with the same libraries agree); kept in the registry (object to
	 * name), and the inverse returned. LungoLua's own gate works them out this way.
	 */
	private static final String PERMANENTS_WALK = """
		local perms, seen = {}, {}
		local function upv(f) local _, x = debug.getupvalue(f, 1) return x end
		local function walk(t, name)
		  if seen[t] then return end
		  seen[t] = true
		  local keys = {}
		  for k in pairs(t) do keys[#keys + 1] = k end
		  table.sort(keys, function(a, b) return tostring(a) < tostring(b) end)
		  for _, k in ipairs(keys) do
		    local v = t[k]
		    local n = name .. '.' .. tostring(k)
		    if (type(v) == 'function' and debug.getinfo(v, 'S').what == 'C' and type(upv(v)) ~= 'table') or type(v) == 'userdata' then
		      if perms[v] == nil then perms[v] = n end
		      local mt = type(v) == 'userdata' and debug.getmetatable(v)
		      if mt and perms[mt] == nil then perms[mt] = n .. '<mt>' end
		    elseif type(v) == 'table' then
		      walk(v, n)
		    end
		  end
		  local mt = getmetatable(t)
		  if mt then walk(mt, name .. '<mt>') end
		end
		walk(getmetatable(''), 'smt')
		walk(debug.getregistry(), 'R')
		local back = {}
		for v, n in pairs(perms) do back[n] = v end
		debug.getregistry()['modularcomputers.perms'] = perms
		return back
		""";

	/** Lua's error, as the program left it. */
	public static final class LuaException extends RuntimeException {
		LuaException(String message) {
			super(message);
		}
	}

	/** The EEPROM's text didn't load: the abort screen says why. */
	public static final class Aborted extends RuntimeException {
		Aborted(String why) {
			super(why);
		}
	}

	/** The computer's thread was stopped (power off, unload): it unwinds. */
	private static final class Stopped extends RuntimeException {
		Stopped() {
			super(null, null, false, false);
		}
	}

	/** A handle (an open file, say) held by a program: Lua userdata, kept by Styx when its kind can be. */
	private record HandleObject(Handle handle) implements lua_UserObject {
		@Override
		public String persistkind() {
			return handle.persistKind();
		}

		@Override
		public ByteView persistbytes() {
			byte[] kept = handle.persisted();
			return kept.length == 0 ? ByteView.EMPTY : new ByteView(kept);
		}

		/** Lua collected it (the computer's thread): the server thread lets it go, as devices are its. */
		@Override
		public void freed(lua_State L) {
			((Memory) lua_getallocf(L)).abandoned.add(handle);
		}
	}

	static {
		com.payonel.lungolua.object.Lnames.lua_registerobjectkind(com.payonel.modularcomputers.device.Disk.FileHandle.KIND, (L, ints, count, bytes) ->
		{
			var handle = com.payonel.modularcomputers.device.Disk.FileHandle.restore(
				java.util.Arrays.copyOfRange(bytes.array(), bytes.offset(), bytes.offset() + bytes.size()));
			handle.chargeTo((Memory) lua_getallocf(L)); // its buffered writes, the restored program's memory again
			return new HandleObject(handle);
		});
		com.payonel.lungolua.object.Lnames.lua_registerobjectkind(com.payonel.modularcomputers.device.InternetCard.REQUEST_KIND,
			(L, ints, count, bytes) -> new HandleObject(com.payonel.modularcomputers.device.InternetCard.lostRequest( // (a connection doesn't outlast a load)
				java.util.Arrays.copyOfRange(bytes.array(), bytes.offset(), bytes.offset() + bytes.size()))));
		com.payonel.lungolua.object.Lnames.lua_registerobjectkind(com.payonel.modularcomputers.device.InternetConnection.KIND, (L, ints, count, bytes) ->
			new HandleObject(com.payonel.modularcomputers.device.InternetCard.lostConnection(
				java.util.Arrays.copyOfRange(bytes.array(), bytes.offset(), bytes.offset() + bytes.size()))));
		com.payonel.lungolua.object.Lnames.lua_registerobjectkind(com.payonel.modularcomputers.device.InternetListener.KIND, (L, ints, count, bytes) ->
			new HandleObject(com.payonel.modularcomputers.device.InternetCard.lostListener(
				java.util.Arrays.copyOfRange(bytes.array(), bytes.offset(), bytes.offset() + bytes.size()))));
		com.payonel.lungolua.object.Lnames.lua_registerobjectkind(com.payonel.modularcomputers.device.InternetUdp.KIND, (L, ints, count, bytes) ->
			new HandleObject(com.payonel.modularcomputers.device.InternetCard.lostUdp(
				java.util.Arrays.copyOfRange(bytes.array(), bytes.offset(), bytes.offset() + bytes.size()))));
	}

	/** One of an id's queues, by the name the program gave the id. */
	private record Key(String id, String queue) {
	}

	/** A board call waiting for the server thread. */
	private record Call(Function<Board, Object> call, CompletableFuture<Object> answer) {
	}

	/**
	 * A wait, answered by the server thread with what ended it and the device data taken for the
	 * firmware's inbox; {@code held}: how much of each queue the program's side holds now, unread.
	 */
	private record Wait(long until, List<WaitSource> sources, Map<Key, Integer> held, CompletableFuture<List<Object>> answer) {
	}

	/** What ended a wait, for the firmware: which of its sources (from 1), its queues with something in them, and whether it isn't there. */
	private record Woken(long index, List<String> queues, boolean missing) {
	}

	/** A queue a wait named that its device hasn't got: which source (from 1), and the name. */
	private record Unknown(long index, String queue) {
	}

	/** An item taken for the program: whose, of which queue. */
	private record Taken(String id, String queue, Object value) {
	}

	/**
	 * The program's memory, counted by LungoLua's allocator hook ({@code lua_Alloc.permit}, asked
	 * for every allocation, growth and free): everything in the VM, the firmware's and the standard
	 * library's included. Past its cap, an allocation is refused (after a full collection) and Lua
	 * raises "not enough memory", in the program.
	 */
	/** The most bytes one packet of pushed device data holds (a terminal's read takes up to this, in whole keys). */
	public static final int PUSH_PACKET_BYTES = 256;
	/** What a pushed packet costs the program's memory beyond its bytes (a string's header, a ring slot), counted when the host checks room. */
	public static final int PUSH_PACKET_OVERHEAD = 64;

	/**
	 * Device data pushed to the program as it arrives (user design, 2026-10-14), as a device writes
	 * into a ring a driver gave it, by DMA, then interrupts: the program registers a ring for a source
	 * with the firmware ({@code board.ring}), and the firmware tells the host how many slots each ring
	 * has free (a credit, as PCIe flow control or a TCP window). On the computer's turns the
	 * server thread takes from each such device up to its credit, a packet a slot, while the program's
	 * memory has room, into the mailbox; the firmware moves the mailbox into the rings at every resume.
	 * The host pushes on the computer's turns (each tick, and each turn that serves its calls or its
	 * wait, as a key typed at a waiting computer runs one), not at every key: a push a key spent the
	 * computer's server time and slowed a burst of typing down (measured, 2026-10-14).
	 * No credit: the data stays in the device, which drops what it has no room for itself. All under
	 * this object's lock (the server thread pushes; the computer's thread drains and gives credit).
	 */
	static final class Push {
		/** Slots the host may still fill, by the ring's queue: what the firmware last said is free, less what's taken since. */
		final Map<Key, Integer> credit = new java.util.HashMap<>();
		/** Taken, not handed to the firmware yet, oldest first. */
		final List<Taken> mailbox = new ArrayList<>();
		/** How many of each queue's are on their way: the mailbox's, and those a save put aside ({@link #MAILBOX}). */
		final Map<Key, Integer> inFlight = new java.util.HashMap<>();
		/** What the mailbox will cost the program's memory. */
		long bytes;
	}

	public static final class Memory implements lua_Alloc, MemoryAccount {
		/** The RAM installed, in bytes: what user code may hold above the baseline; 0 while unset (no limit). Set by the server thread at power-on. */
		private volatile long cap;
		/**
		 * What the firmware and the standard library hold at rest, measured once after a full
		 * collection, before the EEPROM's code loads (as OC's kernelMemory; user, 2026-10-13): user
		 * code gets the whole RAM on top of it, so what a stick means to a program doesn't change
		 * when the firmware or the engine's accounting does. -1 until measured: no limit meanwhile.
		 * Saved with the computer (in the registry), so a reload keeps it.
		 */
		private volatile long baseline = -1;
		/** Bytes held now. Written only by the thread running the VM. */
		private volatile long used;
		/**
		 * User code is running (the firmware says so around each resume of it): it may use the RAM
		 * above the baseline; {@link #RESERVE} above that is the firmware's, so a program that fills
		 * its memory gets Lua's error and the firmware can still answer the host.
		 */
		private boolean user;
		/** What the firmware keeps for itself above the program's RAM, as a kernel reserves memory. */
		public static final long RESERVE = 32 << 10;
		/**
		 * What's ready now, as the server thread last published it (the board's interrupt status
		 * register: the firmware reads it with {@code pending()}): by each name the program uses
		 * ({@link #known}), its queues with something in them; {@link #GONE} when it isn't there,
		 * which is the server's to say. It lives here, with what else of the VM's the host keeps, as the C function finds it from its state.
		 */
		volatile Map<String, List<String>> raised = Map.of();
		/** Whether the RAM gives the program an inbox: with none (tier 1's alone), every read is a call. */
		volatile boolean caches;
		/** What's ready of what isn't there, in {@link #raised}: no queue's name. */
		private static final List<String> GONE = List.of("");
		/** The names the program uses for what's on the bus: those it read, waited on or gave a ring for. Any thread. */
		final Set<String> known = java.util.concurrent.ConcurrentHashMap.newKeySet();
		/** Past this many, the names of what isn't there are forgotten: a program may make any number up. */
		private static final int KNOWN_MAX = 256;

		/** Server thread: publishes what's ready on {@code board}, by the program's names. */
		void publish(Board board) {
			Map<String, List<String>> now = new java.util.HashMap<>();
			boolean forget = known.size() > KNOWN_MAX;
			for (String name : known) {
				List<String> ready = board.ready(name).orElse(null);
				if (ready == null && forget) {
					known.remove(name); // (its next use goes to the server, as any unknown name's)
				} else {
					now.put(name, ready == null ? GONE : ready);
				}
			}
			raised = now;
			caches = board.inboxSize() > 0;
		}

		/** Handles Lua collected unclosed, for the server thread to let go ({@link Handle#abandon}). */
		final ConcurrentLinkedQueue<Handle> abandoned = new ConcurrentLinkedQueue<>();
		/** What devices hold for the program outside the VM (a file's buffered writes): any thread. */
		private final java.util.concurrent.atomic.AtomicLong held = new java.util.concurrent.atomic.AtomicLong();
		/** Device data on its way to the firmware's rings ({@link Push}); here, as the C functions find it from their state. */
		final Push push = new Push();
		/** Asks the server thread to serve the computer (a ring got room again): the runner's. */
		volatile Runnable serveSoon = () -> {
		};

		/** Whether the program's memory has room for {@code bytes} more (no limit yet: yes). */
		boolean roomFor(long bytes) {
			return !limited() || used + held.get() + bytes <= baseline + cap;
		}

		/** How much more the program's memory has room for. */
		long room() {
			return limited() ? Math.max(0, baseline + cap - used - held.get()) : Long.MAX_VALUE;
		}

		/** Whether there's a limit yet: the RAM is known and the baseline measured. */
		private boolean limited() {
			return cap > 0 && baseline >= 0;
		}

		@Override
		public boolean permit(long osize, long nsize, int tag) {
			long grow = nsize - osize;
			if (grow > 0 && limited() && used + held.get() + grow > baseline + cap + (user ? 0 : RESERVE)) {
				return false;
			}
			used += grow;
			return true;
		}

		/** Devices' charges: what the program may hold (user code's share). Not exact across threads, but bounded. */
		@Override
		public long limit() {
			return cap;
		}

		@Override
		public boolean charge(long bytes) {
			if (limited() && used + held.get() + bytes > baseline + cap) {
				return false;
			}
			held.addAndGet(bytes);
			return true;
		}

		@Override
		public void force(long bytes) {
			held.addAndGet(bytes);
		}

		@Override
		public void release(long bytes) {
			held.addAndGet(-bytes);
		}

		/** What the program holds: the VM's above the baseline, and what devices hold for it. */
		public long used() {
			return Math.max(0, used + held.get() - Math.max(0, baseline));
		}

		/** Measures the baseline: what the VM holds now (after a full collection). */
		void measureBaseline() {
			baseline = used;
		}

		long baseline() {
			return baseline;
		}

		void restoreBaseline(long saved) {
			baseline = saved;
		}

		public long cap() {
			return cap;
		}

		void cap(long cap) {
			this.cap = cap;
		}
	}

	private final Memory memory;
	private final lua_State main;
	private final lua_State firmwareCo;
	/** The EEPROM's text, for a fresh start; null for a restored one (its request is on the firmware coroutine's stack). */
	private final String image;
	/** A pinned request to persist, answered with the state's bytes (or null, when it can't be). */
	private final AtomicReference<Snapshot> pin = new AtomicReference<>();
	/**
	 * A save asked of the computer's thread: its state's bytes once it's at a safe point (null when it
	 * can't be saved, or it ended). {@code servedAt}: what the server thread had handed it then
	 * ({@link #served}); bytes taken after more was handed over would miss it, so they're not used.
	 */
	private static final class Snapshot {
		final long servedAt;
		final CompletableFuture<byte[]> bytes = new CompletableFuture<>();
		/** When it was asked for, when the computer's thread got to it, and how long Styx took (nanos). */
		final long askedAt = System.nanoTime();
		volatile long frozeAt;
		volatile long styxNanos;

		Snapshot(long servedAt) {
			this.servedAt = servedAt;
		}

		long servedAt() {
			return servedAt;
		}

		CompletableFuture<byte[]> bytes() {
			return bytes;
		}
	}

	/** The computer's thread has ended: set before it looks for a save asked, so one asked after sees it. */
	private volatile boolean ended;
	/** Server side: counts what's handed to the computer's thread (calls' and waits' answers). */
	private volatile long served;
	/** The computers whose threads run, for {@link #prepareAll}. */
	private static final java.util.Set<LuaRunner> LIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();
	private final ConcurrentLinkedQueue<Call> calls = new ConcurrentLinkedQueue<>();
	private volatile Wait wait;
	/**
	 * Server side: the queues the program asked for, by reading them or naming them in a wait. The
	 * inbox caches only those (and what it holds already, as after a load), so it never takes data from
	 * a device the program doesn't use: a terminal in the console's group would lose its keys to a
	 * queue nobody reads, a race the program never started. It may start one: reading a bound
	 * terminal and the console both race, as in UEFI.
	 */
	private final Set<Key> wanted = new HashSet<>();
	private volatile State state = State.RUNNING;
	private volatile Throwable crash;
	private volatile boolean stopping;
	private volatile long answered;
	private Thread thread;
	/** Asks the server thread to serve this computer as soon as it can (a call or a wait came in). */
	private Runnable serveSoon = () -> {
	};
	/** Server side: the tick the time budget is for, and what's spent of it. */
	private long budgetTick = -1;
	private long spentNanos;
	/** Server side: the tick it last saw, for waits with a limit. */
	private volatile long now;

	/** A CPU about to run {@code image}, the EEPROM's text; the firmware loads it when the thread starts. */
	public LuaRunner(String image) {
		this.image = image;
		this.memory = new Memory();
		main = com.payonel.lungolua.runtime.Lstate.lua_newstate(memory, com.payonel.lungolua.api.LuaAuxLib.luaL_makeseed(null)); // counted from its first byte
		prepare(main);
		lua_pop(main, 1); // (the inverse permanents: only a restore needs them)
		firmwareCo = lua_newthread(main);
		lua_setfield(main, LUA_REGISTRYINDEX, new HostString(FIRMWARE_CO)); // kept from the collector, and found again after a restore
		byte[] firmware = LuaScripts.read(FIRMWARE).getBytes(StandardCharsets.ISO_8859_1);
		if (luaL_loadbufferx(firmwareCo, new ByteView(firmware), new HostString("=machine"), new HostString("t")) != LUA_OK) {
			throw new IllegalStateException("the CPU's firmware doesn't load: " + text(firmwareCo, -1)); // a bug in the mod
		}
		// The EEPROM's text, for the firmware to take (and let go of once compiled: a chunk's arguments
		// would stay in its frame for as long as it runs).
		push(main, image);
		lua_setfield(main, LUA_REGISTRYINDEX, new HostString(IMAGE));
	}

	/** The EEPROM's text, in the registry until the firmware has taken it. */
	private static final String IMAGE = "modularcomputers.image";

	/** A computer coming back from its saved state ({@link #persist}). */
	private LuaRunner(lua_State main, Memory memory) {
		this.image = null;
		this.memory = memory;
		this.main = main;
		lua_getfield(main, LUA_REGISTRYINDEX, new HostString(FIRMWARE_CO));
		this.firmwareCo = lua_tothread(main, -1);
		lua_pop(main, 1);
		lua_getfield(main, LUA_REGISTRYINDEX, new HostString(BASELINE));
		if (lua_isinteger(main, -1)) {
			memory.restoreBaseline(lua_tointegerx(main, -1).getAsLong()); // measured at its first boot: the same limit after a reload
		}
		lua_pop(main, 1);
		// What was on its way to the rings at the save still is: it ends the wait it's in, if that asked for it.
		lua_getfield(main, LUA_REGISTRYINDEX, new HostString(MAILBOX));
		if (lua_type(main, -1) == LUA_TTABLE) {
			long count = lua_rawlen(main, -1);
			for (long i = 1; i + 1 <= count; i += 3) {
				lua_rawgeti(main, -1, i);
				lua_rawgeti(main, -2, i + 1);
				memory.push.inFlight.merge(new Key(string(main, -2), string(main, -1)), 1, Integer::sum);
				lua_pop(main, 2);
			}
		}
		lua_pop(main, 1);
	}

	/**
	 * The firmware's switch around user code ({@code usermode(true)} before resuming it, false after):
	 * user code may use the RAM less the firmware's reserve ({@link Memory#user}). In the registry, so
	 * it's a permanent Styx names by its path.
	 */
	private static final String USER_MODE = "modularcomputers.usermode";

	private static int userMode(lua_State L) {
		((Memory) lua_getallocf(L)).user = lua_toboolean(L, 1);
		return 0;
	}

	/**
	 * The firmware's read of the board's interrupt status, for a wait ({@code pending(sources)}, each
	 * {@code {id, queue...}}): what's raised of their ids, a flat sequence (the source's index, a
	 * queue's name or "", ...); nil when only the server can say (a handle, or an id it hasn't
	 * heard of from this program yet).
	 */
	private static final String PENDING = "modularcomputers.pending";

	private static int pending(lua_State L) {
		Map<String, List<String>> raised = ((Memory) lua_getallocf(L)).raised;
		List<Object> all = new ArrayList<>();
		long count = lua_rawlen(L, 1);
		for (long i = 1; i <= count; i++) {
			lua_rawgeti(L, 1, i);
			lua_rawgeti(L, -1, 1);
			List<String> ready = lua_type(L, -1) == LUA_TSTRING ? raised.get(string(L, -1)) : null;
			lua_pop(L, 2);
			if (ready == null) {
				return 0;
			}
			for (String queue : ready) {
				all.add(i);
				all.add(queue);
			}
		}
		push(L, all);
		return 1;
	}

	/**
	 * The firmware's take of pushed device data ({@code drain()}): the mailbox, as a flat sequence
	 * (id, queue, value, id, queue, value...), or nothing when it's empty (no allocation then). What a
	 * save put in the registry comes first.
	 */
	private static final String DRAIN = "modularcomputers.drain";
	/** What a save holds of the mailbox (it's out of the devices, not in the rings yet), in the registry so it's saved with the state. */
	private static final String MAILBOX = "modularcomputers.mailbox";

	private static int drain(lua_State L) {
		Memory memory = (Memory) lua_getallocf(L);
		List<Taken> items;
		synchronized (memory.push) {
			items = memory.push.mailbox.isEmpty() ? List.of() : new ArrayList<>(memory.push.mailbox);
			memory.push.mailbox.clear();
			memory.push.inFlight.clear();
			memory.push.bytes = 0;
		}
		lua_getfield(L, LUA_REGISTRYINDEX, new HostString(MAILBOX));
		boolean saved = lua_type(L, -1) == LUA_TTABLE;
		if (!saved) {
			lua_pop(L, 1);
			if (items.isEmpty()) {
				return 0;
			}
			lua_createtable(L, items.size() * 3, 0);
		} else {
			lua_pushnil(L);
			lua_setfield(L, LUA_REGISTRYINDEX, new HostString(MAILBOX));
		}
		appendItems(L, items);
		return 1;
	}

	/** Appends items (id, queue, value) to the flat sequence on top of the stack. */
	private static void appendItems(lua_State L, List<Taken> items) {
		long next = lua_rawlen(L, -1) + 1;
		for (Taken item : items) {
			push(L, item.id());
			lua_rawseti(L, -2, next++);
			push(L, item.queue());
			lua_rawseti(L, -2, next++);
			push(L, item.value());
			lua_rawseti(L, -2, next++);
		}
	}

	/** The firmware's report of a ring's room ({@code credit(id, queue, free)}): slots free now, the drained mailbox already in. */
	private static final String CREDIT = "modularcomputers.credit";

	private static int credit(lua_State L) {
		Memory memory = (Memory) lua_getallocf(L);
		Key key = new Key(string(L, 1), string(L, 2));
		long free = lua_tointegerx(L, 3).orElse(0);
		boolean more;
		synchronized (memory.push) {
			int now = (int) Math.max(0, free - memory.push.inFlight.getOrDefault(key, 0));
			Integer before = memory.push.credit.put(key, now);
			memory.known.add(key.id());
			more = now > 0 && (before == null || before <= 0);
		}
		if (more) {
			memory.serveSoon.run(); // room again: the server takes what waits in the device
		}
		return 0;
	}

	// ---- board calls: the program's side (user design, 2026-12-29) -----------------------------------

	/**
	 * The board's calls, as the program has them ({@code board}): host functions, which only leave a
	 * request and freeze the program where it is, as a syscall instruction does. The firmware does
	 * the work on its own coroutine ({@code machine.lua}) and leaves the answer in the request. So
	 * none of the firmware's work is on the program's coroutine, where its debug hooks and finalizers
	 * run: nothing the program sets can stop it partway, or run on its memory reserve.
	 */
	private static final List<String> BOARD_CALLS = List.of("list", "status", "type", "methods", "doc", "info", "uptime", "time",
		"setLabel", "power", "getPowerSensitivity", "setPowerSensitivity", "lastShutdown", "hardware", "invoke", "queues", "read", "waitForInterrupt", "ring", "addstop", "removestop", "trap",
		"poweroff", "reboot");
	/** The one that may answer from the inbox, with no freeze. */
	private static final String READ = "read";
	/** Registry: {@link #BOARD_CALLS}'s functions by name, for the firmware's sandbox. */
	private static final String CALLS = "modularcomputers.calls";
	/** Registry: {@link #expired}'s function, for the firmware's sandbox. */
	private static final String EXPIRED = "modularcomputers.expired";
	/** Registry: whether a slice has run out since the program last asked: the firmware sets it, {@link #expired} clears it. */
	private static final String SPENT = "modularcomputers.spent";
	/** Registry: the request of the call that froze the program: {name, arguments..., n, left}, false when none did. */
	private static final String REQUEST = "modularcomputers.request";
	/** Registry: the firmware's inbox: by id, then by queue, {[1] = the oldest item, ...}. */
	private static final String INBOX = "modularcomputers.inbox";
	/** The most arguments a board call takes: the firmware copies them on its reserve ({@link Memory#RESERVE}). */
	private static final int MAX_ARGUMENTS = 250;
	/** What a thawed call goes on with, by a name for saves. */
	private static final lua_KFunction BOARD_ANSWER = LuaRunner::boardAnswer;

	static {
		lua_registerk("modularcomputers.boardAnswer", BOARD_ANSWER);
	}

	/** {@code read(id, queue[, n])}: one the inbox can answer is answered here; else a call. */
	private static int read(lua_State L) {
		if (lua_type(L, 1) == LUA_TSTRING && lua_type(L, 2) == LUA_TSTRING && readInbox(L)) {
			return 2;
		}
		return boardCall(L);
	}

	/**
	 * A read of a queue from the inbox: its oldest item (a string: at most n bytes of it), or nil when
	 * there's none and the queue has nothing in its device (level-triggered: a key arriving meanwhile
	 * raises it, so the next wait or read sees it). Leaves {@code true} and the item on the stack; or
	 * the stack as it was, when only the server can answer.
	 */
	private static boolean readInbox(lua_State L) {
		int given = lua_gettop(L);
		long most = Long.MAX_VALUE;
		if (given > 2 && lua_type(L, 3) != LUA_TNIL) {
			if (lua_type(L, 3) != LUA_TNUMBER || !lua_isinteger(L, 3) || lua_tointegerx(L, 3).getAsLong() < 1) {
				return false; // (the firmware says what's wrong with it)
			}
			most = lua_tointegerx(L, 3).getAsLong();
		}
		lua_getfield(L, LUA_REGISTRYINDEX, new HostString(INBOX));
		lua_pushvalue(L, 1);
		lua_rawget(L, -2);
		if (lua_type(L, -1) != LUA_TTABLE) {
			lua_settop(L, given);
			return false;
		}
		lua_pushvalue(L, 2);
		lua_rawget(L, -2);
		if (lua_type(L, -1) != LUA_TTABLE) {
			lua_settop(L, given);
			return false;
		}
		int queue = lua_gettop(L);
		long count = lua_rawlen(L, queue);
		if (count == 0) {
			Memory memory = (Memory) lua_getallocf(L);
			List<String> raised = memory.raised.get(string(L, 1));
			if (!memory.caches || raised == null || raised.equals(Memory.GONE) || raised.contains(string(L, 2))) {
				lua_settop(L, given);
				return false;
			}
			lua_pushboolean(L, true);
			lua_pushnil(L);
			return true;
		}
		lua_pushboolean(L, true);
		lua_rawgeti(L, queue, 1);
		if (lua_type(L, -1) == LUA_TSTRING && lua_rawlen(L, -1) > most) {
			ByteView bytes = lua_tolstring(L, -1);
			lua_pushlstring(L, bytes, (int) most, (int) (bytes.size() - most));
			lua_rawseti(L, queue, 1); // (what's left stays, the next to be read)
			lua_pushlstring(L, bytes, 0, (int) most);
			lua_remove(L, -2);
			return true;
		}
		for (long i = 1; i <= count; i++) {
			lua_rawgeti(L, queue, i + 1);
			lua_rawseti(L, queue, i);
		}
		return true;
	}

	/**
	 * {@code board.expired()} (the user's, 2026-12-29): whether a slice has run out since it was last
	 * asked, as a timer's status register that a read clears. Answered here, with no freeze, as a
	 * kernel asks after every syscall it serves.
	 */
	private static int expired(lua_State L) {
		lua_getfield(L, LUA_REGISTRYINDEX, new HostString(SPENT));
		boolean spent = lua_toboolean(L, -1);
		if (spent) {
			lua_pushboolean(L, false);
			lua_setfield(L, LUA_REGISTRYINDEX, new HostString(SPENT));
		}
		lua_pushboolean(L, spent);
		return 1;
	}

	/** The board calls that take a program's values to the host as they are, and how many: the firmware checks the others'. */
	private static final Map<String, Integer> PASSED = Map.of("invoke", MAX_ARGUMENTS, "type", 1, "methods", 1, "info", 1, "doc", 2, "setLabel", 2, "setPowerSensitivity", 1);
	/** What a call with too much in its arguments is refused for ({@code limit {of, max}}), {@code max} in bytes: the RAM's. */
	private static final String ARGUMENTS = "arguments";
	/** The most in a call's arguments while the RAM isn't known (a program can't run then). */
	private static final long ARGUMENTS_MIN = 1 << 10;

	/**
	 * A program's value a device is to take, checked where it's an error of the program's: a kind a
	 * device can't take, tables nested too deep, and how much it is as the host copies it, in {@code
	 * left}: a table naming one long string many times costs the program one, the host as many.
	 * Tables are read raw: no metamethod runs.
	 */
	private static void checkArgument(lua_State L, int idx, int depth, long[] left) {
		left[0] -= VALUE_COST;
		if (left[0] < 0) {
			return;
		}
		switch (lua_type(L, idx)) {
			case LUA_TNIL, LUA_TBOOLEAN, LUA_TNUMBER -> {
			}
			case LUA_TSTRING -> left[0] -= lua_rawlen(L, idx);
			case LUA_TTABLE -> {
				if (depth >= MAX_DEPTH) {
					luaL_error(L, new HostString("tables nest too deep for a device"));
				}
				luaL_checkstack(L, 3, new HostString("tables nest too deep for a device"));
				int at = lua_absindex(L, idx);
				lua_pushnil(L);
				while (lua_next(L, at)) {
					checkArgument(L, -2, depth + 1, left);
					checkArgument(L, -1, depth + 1, left);
					if (left[0] < 0) {
						lua_pop(L, 2);
						return;
					}
					lua_pop(L, 1);
				}
			}
			case LUA_TUSERDATA -> {
				if (!(lua_touserobject(L, idx) instanceof HandleObject)) {
					luaL_error(L, new HostString("a device can't take this userdata"));
				}
			}
			default -> luaL_error(L, new HostString("a device can't take a " + typeName(L, idx)));
		}
	}

	/** A board call: its request, then a freeze, here; the answer is {@link #boardAnswer}'s. */
	private static int boardCall(lua_State L) {
		int count = lua_gettop(L);
		if (count > MAX_ARGUMENTS) {
			return luaL_error(L, new HostString("too many arguments to a board call (limit is " + MAX_ARGUMENTS + ")"));
		}
		luaL_checkstack(L, 3, new HostString("too many arguments to a board call"));
		String name = string(L, lua_upvalueindex(1));
		int passed = Math.min(count, PASSED.getOrDefault(name, 0));
		if (passed > 0) {
			long max = Math.max(ARGUMENTS_MIN, ((Memory) lua_getallocf(L)).cap());
			long[] left = {max};
			for (int i = 1; i <= passed; i++) {
				checkArgument(L, i, 0, left);
			}
			if (left[0] < 0) {
				lua_pushboolean(L, false);
				push(L, Failure.limit(ARGUMENTS, max).table());
				return 2;
			}
		}
		// (made in the program's memory: without room for it, the error is the program's, and nothing was asked)
		int request = count + 1;
		lua_createtable(L, count + 1, 2);
		lua_pushvalue(L, lua_upvalueindex(1));
		lua_rawseti(L, request, 1);
		for (int i = 1; i <= count; i++) {
			lua_pushvalue(L, i);
			lua_rawseti(L, request, i + 1);
		}
		lua_pushinteger(L, count + 1);
		lua_setfield(L, request, new HostString("n"));
		long left = lua_budgetleft(L); // what the slice had left: the firmware gives it back
		lua_pushinteger(L, left);
		lua_setfield(L, request, new HostString("left"));
		lua_pushvalue(L, request);
		lua_setfield(L, LUA_REGISTRYINDEX, new HostString(REQUEST));
		lua_spend(L, (int) Math.max(1, left));
		lua_checkpointk(L, request, BOARD_ANSWER);
		// The firmware's budget callback always freezes the program (or ends it): never here.
		lua_pushboolean(L, false);
		lua_setfield(L, LUA_REGISTRYINDEX, new HostString(REQUEST));
		return luaL_error(L, new HostString("a board call can't be made here"));
	}

	/** A board call, thawed: what the firmware left in its request ({@code reply}: true and the values; or false, the error, and whether it's about the arguments). */
	private static int boardAnswer(lua_State L, int status, long request) {
		lua_getfield(L, (int) request, new HostString("reply"));
		int reply = lua_gettop(L);
		lua_rawgeti(L, reply, 1);
		if (!lua_toboolean(L, -1)) {
			lua_rawgeti(L, reply, 3);
			boolean arguments = lua_toboolean(L, -1);
			if (!arguments) {
				lua_rawgeti(L, reply, 2);
				return lua_error(L);
			}
			luaL_where(L, 1); // (the program's line, as any function's argument error)
			lua_rawgeti(L, reply, 2);
			lua_concat(L, 2);
			return lua_error(L);
		}
		lua_getfield(L, reply, new HostString("n"));
		int count = (int) lua_tointegerx(L, -1).getAsLong() - 1;
		luaL_checkstack(L, count, new HostString("too many results"));
		for (int i = 1; i <= count; i++) {
			lua_rawgeti(L, reply, i + 1);
		}
		return count;
	}

	/** The same libraries and permanents for a new state and a restored one; leaves the inverse permanents (name to object) on the stack. */
	private static void prepare(lua_State L) {
		luaL_openselectedlibs(L, LIBRARIES, 0);
		lua_pushcfunction(L, LuaRunner::drain);
		lua_setfield(L, LUA_REGISTRYINDEX, new HostString(DRAIN));
		lua_pushcfunction(L, LuaRunner::credit);
		lua_setfield(L, LUA_REGISTRYINDEX, new HostString(CREDIT));
		lua_pushcfunction(L, LuaRunner::userMode);
		lua_setfield(L, LUA_REGISTRYINDEX, new HostString(USER_MODE));
		lua_pushcfunction(L, LuaRunner::pending);
		lua_setfield(L, LUA_REGISTRYINDEX, new HostString(PENDING));
		lua_pushcfunction(L, LuaRunner::expired);
		lua_setfield(L, LUA_REGISTRYINDEX, new HostString(EXPIRED));
		lua_createtable(L, 0, BOARD_CALLS.size());
		for (String name : BOARD_CALLS) {
			lua_pushstring(L, new HostString(name));
			lua_pushcclosure(L, name.equals(READ) ? LuaRunner::read : LuaRunner::boardCall, 1);
			lua_setfield(L, -2, new HostString(name));
		}
		lua_setfield(L, LUA_REGISTRYINDEX, new HostString(CALLS));
		byte[] walk = PERMANENTS_WALK.getBytes(StandardCharsets.UTF_8);
		if (luaL_loadbufferx(L, new ByteView(walk), new HostString("=permanents"), new HostString("t")) != LUA_OK) {
			throw new IllegalStateException("the permanents don't load: " + text(L, -1));
		}
		lua_call(L, 0, 1);
	}

	/** Makes a saved computer again ({@link #persist}'s bytes); it carries on from where it was saved when its thread starts. */
	public static LuaRunner restore(byte[] saved) {
		Memory memory = new Memory(); // counts the restored state as it's made
		luaL_Restored restored = luaL_restorestate(memory, new ByteView(saved), LuaRunner::prepare);
		if (restored.L == null) {
			throw new IllegalStateException("the computer's saved state doesn't restore: " + restored.msg);
		}
		lua_settop(restored.L, 0); // (nothing of the host's is left on it)
		return new LuaRunner(restored.L, memory);
	}

	/**
	 * Server side, as a world save starts (autosave, /save-all, shutdown: MinecraftServerSaves):
	 * every running computer is asked for its state at once, and each saves itself on its own
	 * thread, in parallel, at its next safe point. Each case's save then takes its computer's bytes,
	 * so the save waits about as long as the slowest computer, not all of them one after another.
	 * Nothing is handed to the computers until the save is over, so the snapshots stay good.
	 */
	public static void prepareAll() {
		LIVE.forEach(LuaRunner::prepare);
	}

	/** Server side, as a world save ends: snapshots no case took are dropped (they'd go stale). */
	public static void releaseAll() {
		LIVE.forEach(runner -> runner.pin.set(null));
	}

	/** Server side: asks for a snapshot now, unless a good one is asked for already. */
	private Snapshot prepare() {
		Snapshot current = pin.get();
		if (current != null && current.servedAt() == served) {
			return current;
		}
		Snapshot fresh = new Snapshot(served);
		pin.set(fresh);
		ring();
		if (thread == null || ended) {
			fresh.bytes().complete(null); // not running, or it ended: nothing will honour it
		}
		return fresh;
	}

	/**
	 * Server side: saves the computer as it runs: the snapshot asked for as the save started
	 * ({@link #prepareAll}), or one asked for now (a chunk unloading), taken by the computer's thread
	 * at its next safe point. It carries out no calls meanwhile: a call queued but not made is a safe
	 * point itself (the computer's thread takes it back, saves with the request still on the firmware coroutine's
	 * stack, then queues it again), so a save never moves data between the program and its devices,
	 * and every block's saved copy agrees with the program's. Empty when it can't be saved now (it's
	 * not running, the state holds what can't be persisted, or it took too long); the computer then
	 * comes back aborted ("unsaved").
	 */
	@Override
	public Optional<byte[]> persist(Board board, String who) {
		if (thread == null || !thread.isAlive() || state != State.RUNNING) {
			return Optional.empty();
		}
		Snapshot snapshot = prepare();
		try {
			long waited = SLOW_SAVE_NANOS;
			while (true) {
				try {
					byte[] bytes = snapshot.bytes().get(SLOW_SAVE_NANOS, TimeUnit.NANOSECONDS);
					logSlow(snapshot, who);
					return Optional.ofNullable(bytes);
				} catch (TimeoutException e) {
					long now = System.nanoTime() - snapshot.askedAt;
					if (now >= waited) {
						com.payonel.modularcomputers.ModularComputers.LOGGER.warn("Saving {}: still waiting after {} ms for it {}", who, TimeUnit.NANOSECONDS.toMillis(now),
							snapshot.frozeAt == 0 ? "to reach a safe point (its program is in a long step)" : "to persist (Styx)");
						waited *= 2;
					}
				}
			}
		} catch (InterruptedException | ExecutionException e) {
			com.payonel.modularcomputers.ModularComputers.LOGGER.error("Saving {}: it couldn't be saved; it will come back aborted", who, e);
			return Optional.empty();
		} finally {
			pin.compareAndSet(snapshot, null);
		}
	}

	/** Logs a save that took long: how long to its safe point (the freeze), and how long Styx took. */
	private static void logSlow(Snapshot snapshot, String who) {
		if (snapshot.frozeAt == 0) {
			return; // it ended, or was never frozen for this: nothing to time
		}
		long freeze = snapshot.frozeAt - snapshot.askedAt;
		if (freeze >= SLOW_SAVE_NANOS || snapshot.styxNanos >= SLOW_SAVE_NANOS) {
			com.payonel.modularcomputers.ModularComputers.LOGGER.warn("Saving {} took long: {} ms to reach a safe point, {} ms to persist",
				who, TimeUnit.NANOSECONDS.toMillis(freeze), TimeUnit.NANOSECONDS.toMillis(snapshot.styxNanos));
		}
	}

	/** Wakes the computer's thread: it has news (an answer, a save asked for, a stop), like an interrupt pulling a CPU out of HLT. */
	private void ring() {
		Thread waiting = thread;
		if (waiting != null) {
			java.util.concurrent.locks.LockSupport.unpark(waiting);
		}
	}

	/** Computer's thread: whether a save is asked for and not yet taken. */
	private boolean saveAsked() {
		Snapshot asked = pin.get();
		return asked != null && !asked.bytes().isDone();
	}

	/** Computer's thread, at a safe point: honours a pinned save. */
	private void honour() {
		honour(null);
	}

	/**
	 * {@link #honour()}, unless {@code answered} (the wait it's in) has its answer: then the answer
	 * (it may carry device data, out of the devices now) goes into the VM first, and the pin is
	 * honoured at the next safe point. The server thread answers a wait before it pins a save, so
	 * seeing the pin means seeing the answer.
	 */
	private void honour(CompletableFuture<?> answered) {
		Snapshot asked = pin.get();
		if (asked == null || asked.bytes().isDone() || (answered != null && answered.isDone())) {
			return;
		}
		asked.frozeAt = System.nanoTime();
		keepMailbox();
		lua_getfield(main, LUA_REGISTRYINDEX, new HostString(PERMANENTS));
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		lua_Writer writer = (L, bytes) -> {
			if (bytes != null) {
				out.write(bytes.array(), bytes.offset(), bytes.size());
			}
			return 0;
		};
		luaL_StyxResult result = luaL_persiststate(main, lua_gettop(main), writer);
		lua_pop(main, 1);
		asked.styxNanos = System.nanoTime() - asked.frozeAt;
		if (result.status != LUA_OK) {
			com.payonel.modularcomputers.ModularComputers.LOGGER.warn("A computer can't be saved as it runs: {}", result.msg);
			asked.bytes().complete(null);
		} else {
			asked.bytes().complete(out.toByteArray());
		}
	}

	/**
	 * Computer's thread, before a save: the mailbox (out of the devices, not in the rings yet) goes
	 * into the registry, so it's saved with the state; the firmware's next drain takes it from there.
	 */
	private void keepMailbox() {
		List<Taken> items;
		synchronized (memory.push) {
			if (memory.push.mailbox.isEmpty()) {
				return;
			}
			items = new ArrayList<>(memory.push.mailbox);
			memory.push.mailbox.clear(); // (still in flight: the wait it's in is answered for them, as before the save)
		}
		lua_getfield(main, LUA_REGISTRYINDEX, new HostString(MAILBOX));
		if (lua_type(main, -1) != LUA_TTABLE) {
			lua_pop(main, 1);
			lua_createtable(main, items.size() * 3, 0);
		}
		appendItems(main, items);
		lua_setfield(main, LUA_REGISTRYINDEX, new HostString(MAILBOX));
	}

	/** Whether {@code source} compiles as Lua: null, or Lua's message. */
	public static String check(String source, String name) {
		lua_State L = luaL_newstate();
		byte[] code = source.getBytes(StandardCharsets.ISO_8859_1);
		return luaL_loadbufferx(L, new ByteView(code), new HostString("=" + name), new HostString("t")) == LUA_OK ? null : text(L, -1);
	}

	@Override
	public void serveWith(Runnable serveSoon) {
		this.serveSoon = serveSoon;
		memory.serveSoon = serveSoon;
	}

	@Override
	public boolean callLimited() {
		return false; // its calls are limited by server time
	}

	@Override
	public State state() {
		State current = state;
		if (current != State.RUNNING) {
			return current; // powered off, returned or crashed: the thread is done
		}
		return wait != null && calls.isEmpty() ? State.WAITING : State.RUNNING;
	}

	@Override
	public List<String> waitingFor() {
		Wait waiting = wait;
		return waiting == null ? List.of() : waiting.sources().stream().map(source -> String.valueOf(source.id())).toList();
	}

	@Override
	public boolean parked() {
		Wait waiting = wait;
		return state() == State.WAITING && waiting != null && waiting.sources().isEmpty() && waiting.until() == Long.MAX_VALUE;
	}

	@Override
	public long answered() {
		return answered;
	}

	@Override
	public Throwable crash() {
		return crash;
	}

	/**
	 * Server side, each tick and whenever asked: starts the thread the first time, carries out the
	 * board calls waiting (within this tick's server time), and answers a wait that's over. Returns
	 * what the program is doing.
	 */
	@Override
	public State tick(Board board, int unused, long now) {
		this.now = now;
		if (thread == null) {
			memory.cap(board.hardware().memoryTotal()); // the RAM installed: the program's memory, at power-on
			thread = Thread.ofPlatform().name("modularcomputers-cpu").daemon().priority(Thread.MIN_PRIORITY).unstarted(this::run);
			LIVE.add(this);
			thread.start();
		}
		if (now != budgetTick) {
			budgetTick = now;
			spentNanos = 0;
		}
		long start = System.nanoTime();
		Handle abandoned;
		while ((abandoned = memory.abandoned.poll()) != null) {
			abandoned.abandon(); // Lua collected it unclosed: what it holds goes back
		}
		Call call;
		while (spentNanos + (System.nanoTime() - start) < SERVER_NANOS_PER_TICK && (call = calls.poll()) != null) {
			answer(call, board);
		}
		push(board, start); // device data the rings have room for leaves the devices first
		Wait waiting = wait;
		if (waiting != null) {
			Unknown unknown = null;
			List<Woken> woke = new ArrayList<>();
			for (int i = 0; i < waiting.sources().size(); i++) {
				WaitSource source = waiting.sources().get(i);
				String name = source.unknownQueue(board);
				if (name != null) {
					unknown = new Unknown(i + 1, name); // (the program's mistake: a wait for it would never end)
					break;
				}
				WaitSource.Ready ready = source.ready(board, unread(source, waiting.held()));
				if (ready != null) {
					woke.add(new Woken(i + 1, ready.queues(), ready.missing()));
				}
			}
			if (unknown != null || !woke.isEmpty() || now >= waiting.until()) {
				// Only now is data taken from the devices: it goes straight into the answer.
				for (WaitSource source : waiting.sources()) {
					if (source.id() instanceof String id) { // named in a wait: the program reads them
						board.queues(id).map(Map::keySet).orElse(Set.of()).stream().filter(queue -> source.queues().isEmpty() || source.queues().contains(queue))
							.forEach(queue -> wanted.add(new Key(id, queue))); // (only what's there: a program may make any number of names up)
					}
				}
				List<Taken> taken = take(board, waiting.held(), start);
				wait = null;
				served++;
				waiting.answer().complete(java.util.Arrays.asList(woke, taken, unknown));
				ring();
			}
		}
		spentNanos += System.nanoTime() - start;
		memory.publish(board); // after this turn's takes and calls: current both ways
		return state();
	}

	/** Which of a source's queues the program's side holds items of: in its inbox or rings ({@code held}), or pushed and on their way there. */
	private Set<String> unread(WaitSource source, Map<Key, Integer> held) {
		Set<String> queues = new java.util.LinkedHashSet<>();
		held.forEach((key, count) -> {
			if (count > 0 && key.id().equals(source.id())) {
				queues.add(key.queue());
			}
		});
		synchronized (memory.push) {
			memory.push.inFlight.keySet().stream().filter(key -> key.id().equals(source.id())).forEach(key -> queues.add(key.queue()));
		}
		return queues;
	}

	@Override
	public void interruptsRaised(Board board) {
		memory.publish(board);
	}

	/**
	 * Server side: takes device data into the mailbox for the rings the firmware has room in (see
	 * {@link Push}), a packet a slot, while the program's memory has room and within the tick's
	 * server time. What isn't taken stays in the device.
	 */
	private void push(Board board, long start) {
		Push push = memory.push;
		boolean took = false;
		synchronized (push) {
			for (Map.Entry<Key, Integer> entry : push.credit.entrySet()) {
				Key key = entry.getKey();
				int credit = entry.getValue();
				while (credit > 0 && memory.roomFor(push.bytes + PUSH_PACKET_BYTES + PUSH_PACKET_OVERHEAD)
					&& spentNanos + (System.nanoTime() - start) < SERVER_NANOS_PER_TICK) {
					Result result = board.read(key.id(), key.queue(), PUSH_PACKET_BYTES);
					if (result.failed() || result.first() == null) {
						break;
					}
					mail(key, result.first());
					credit--;
					took = true;
				}
				entry.setValue(credit);
			}
		}
		if (took) {
			served++; // handed over: a snapshot asked for before this would miss it
			ring();
		}
	}

	/** An item out of its device, on its way to its ring. */
	private void mail(Key key, Object value) {
		memory.push.mailbox.add(new Taken(key.id(), key.queue(), value));
		memory.push.bytes += cost(value);
		memory.push.inFlight.merge(key, 1, Integer::sum);
	}

	/** One taken for a ring just as its program asks for its next wait (tests: the race a save can fall in). */
	void mail(String id, String queue, Object value) {
		synchronized (memory.push) {
			mail(new Key(id, queue), value);
		}
	}

	/** How many queues it knows its program reads (tests). */
	int wantedCount() {
		return wanted.size();
	}

	@Override
	public void devicesLeft(java.util.Collection<String> names) {
		Push push = memory.push;
		synchronized (push) {
			push.mailbox.removeIf(item -> names.contains(item.id())); // what a device that's gone sent is voided with it
			push.inFlight.keySet().removeIf(key -> names.contains(key.id()));
			push.bytes = push.mailbox.stream().mapToLong(item -> cost(item.value())).sum();
		}
		wanted.removeIf(key -> names.contains(key.id())); // (its program asks for it again, if it's back)
	}

	/**
	 * Server side, as a wait is answered: takes device data for the firmware's inbox (machine.lua's
	 * cache, in the VM; user design, 2026-10-13), from each queue with data the program asked for
	 * ({@link #wanted}), as much as the inbox has
	 * room for that queue: {@link Board#inboxSize} (from the RAM: each has its own room, so a
	 * full one never crowds out another) less what it {@code held}s, within the tick's server time and
	 * the program's memory.
	 * Handshake: a device keeps what there's no room for, so nothing is dropped.
	 */
	private List<Taken> take(Board board, Map<Key, Integer> held, long start) {
		List<Taken> taken = new ArrayList<>();
		int size = board.inboxSize();
		long bytes = 0; // (what's taken now, not in its memory yet)
		Set<Key> from = new java.util.LinkedHashSet<>(wanted);
		from.addAll(held.keySet());
		for (Key key : from) {
			synchronized (memory.push) {
				if (memory.push.credit.containsKey(key)) {
					continue; // it has a ring: its data is pushed there, not cached here
				}
			}
			int room = size - held.getOrDefault(key, 0);
			while (room > 0 && memory.roomFor(bytes + PREFETCH_ROOM) && spentNanos + (System.nanoTime() - start) < SERVER_NANOS_PER_TICK) {
				Result result = board.read(key.id(), key.queue(), PREFETCH_ROOM);
				if (result.failed() || result.first() == null) {
					break;
				}
				taken.add(new Taken(key.id(), key.queue(), result.first()));
				bytes += cost(result.first());
				room--;
			}
		}
		return taken;
	}

	/**
	 * How much of the program's memory must be free for an item to be taken ahead for its inbox: more
	 * than any item is (a network frame, the largest, is 8 KiB), and the most of a queue of bytes one
	 * take holds. With less, the device keeps it, and the program's own read brings one at a time.
	 */
	private static final int PREFETCH_ROOM = 12 << 10;
	/** The most bytes a read brings to a program whose memory is full: well within the firmware's reserve ({@link Memory#RESERVE}). */
	private static final int READ_WHEN_FULL = 8 << 10;
	/** About what a value costs the program's memory beyond a string's bytes: its slot and its header. */
	private static final int VALUE_COST = 40;

	/** About what a value will cost the program's memory. */
	private static long cost(Object value) {
		return switch (value) {
			case String text -> VALUE_COST + text.length();
			case List<?> list -> list.stream().mapToLong(LuaRunner::cost).sum() + VALUE_COST;
			case Map<?, ?> map -> map.entrySet().stream().mapToLong(entry -> cost(entry.getKey()) + cost(entry.getValue())).sum() + VALUE_COST;
			case null, default -> VALUE_COST;
		};
	}

	/** What a board call that failed outside any device names, as an internal error's part. */
	private static final String BOARD = "board";

	/** Server side: makes a board call and hands back its answer. */
	private void answer(Call call, Board board) {
		Object answer;
		try {
			answer = call.call().apply(board);
		} catch (RuntimeException e) {
			answer = Result.fail(Failure.internalError(BOARD, e)); // a device never stops the machine
		}
		answered++;
		served++;
		call.answer().complete(answer);
		ring();
	}

	@Override
	public void stop() {
		stopping = true;
		if (state == State.RUNNING) {
			state = State.STOPPED;
		}
		if (thread != null) {
			thread.interrupt(); // out of a wait for an answer; a running slice sees 'stopping' at its next yield
		}
		// The VM is left to the collector: closing it would run the program's finalizers.
	}

	@Override
	public long memoryUsed() {
		return memory.used();
	}

	@Override
	public MemoryAccount memoryAccount() {
		return memory;
	}

	/** The program's memory: what it holds, and its cap. */
	public Memory memory() {
		return memory;
	}

	/** Whether the computer's thread is still going (tests: it ends when stopped). */
	public boolean alive() {
		return thread != null && thread.isAlive();
	}

	/**
	 * The computer's thread: runs the firmware, serving its requests, until its program ends or is stopped.
	 */
	private void run() {
		try {
			List<Object> reply = image != null ? List.of() : null; // (restored: its request is on its stack)
			while (true) {
				if (stopping) {
					return;
				}
				int asked;
				if (reply != null) {
					luaL_checkstack(firmwareCo, reply.size() + 1, new HostString("too many results"));
					for (Object value : reply) {
						push(firmwareCo, value);
					}
					// Lua runs on one of the host's cores, held to its next request (CpuCores). Waiting for
					// one isn't a safe point (its reply is on the stack, its request gone): a save waits for
					// the next, a round of slices away at most.
					CpuCores.acquire(this::notStopped);
					lua_ResumeResult result;
					PEAK_IN_LUA.accumulateAndGet(IN_LUA.incrementAndGet(), Math::max);
					resumes++;
					try {
						result = lua_resume(firmwareCo, null, reply.size());
					} finally {
						IN_LUA.decrementAndGet();
						CpuCores.release();
					}
					if (result.status != LUA_YIELD) {
						end(result);
						return;
					}
					asked = result.nres;
				} else {
					asked = lua_gettop(firmwareCo);
				}
				// The request stays on the firmware coroutine's stack until it's answered: a save now keeps it.
				List<Object> said = new ArrayList<>();
				int top = lua_gettop(firmwareCo);
				for (int i = top - asked + 1; i <= top; i++) {
					said.add(toJava(firmwareCo, i, 0));
				}
				Object what = said.isEmpty() ? null : said.getFirst();
				switch (String.valueOf(what)) {
					case "slice" -> {
						honour();
						lua_settop(firmwareCo, top - asked);
						reply = List.of();
					}
					case "call" -> {
						honour();
						Object answer = awaitCall(serve(said));
						lua_settop(firmwareCo, top - asked);
						reply = values(answer);
					}
					case "wait" -> {
						honour();
						reply = awaitWait(waitFor(said)); // the sources ready, and the device data taken
						lua_settop(firmwareCo, top - asked);
					}
					case "baseline" -> {
						// The firmware's built its sandbox: what's held now (after a full collection) is
						// the baseline the program's RAM goes on top of. Kept in the registry for saves.
						lua_settop(firmwareCo, top - asked);
						lua_gc(main, LUA_GCCOLLECT, 0, 0, 0);
						memory.measureBaseline();
						lua_pushinteger(main, memory.baseline());
						lua_setfield(main, LUA_REGISTRYINDEX, new HostString(BASELINE));
						reply = List.of();
					}
					case "clock" -> {
						// The machine's clock, in ticks (uptime): the firmware makes a wait's deadline from it.
						lua_settop(firmwareCo, top - asked);
						reply = List.of(now);
					}
					case "poweroff" -> {
						finish(State.POWERED_OFF, null);
						return;
					}
					case "reboot" -> {
						finish(State.REBOOTING, null);
						return;
					}
					default -> {
						finish(State.CRASHED, new LuaException("the firmware asked for '" + what + "'"));
						return;
					}
				}
			}
		} catch (Stopped stopped) {
			// power off, or unloaded
		} catch (RuntimeException | StackOverflowError | OutOfMemoryError e) { // (its thread's to tell: else the computer would look running for ever)
			finish(State.CRASHED, e);
		} finally {
			LIVE.remove(this);
			ended = true;
			// Ended (powered off, returned, crashed, stopped): a save asked for gets "nothing to save" at once.
			Snapshot asked = pin.get();
			if (asked != null) {
				asked.bytes().complete(null);
			}
		}
	}

	/** A board call's answer as the firmware gets it: an invoke's as pcall's ({@code true} and its values, or {@code false} and why), else its value. */
	private static List<Object> values(Object answer) {
		if (answer instanceof Result result) {
			List<Object> values = new ArrayList<>();
			if (result.failed()) {
				values.add(false);
				values.add(result.failure().table()); // (its why and its fields, the why's own shape)
			} else {
				values.add(true);
				values.addAll(result.values());
			}
			return values;
		}
		return java.util.Collections.singletonList(answer);
	}

	/** The firmware coroutine returned or failed: the EEPROM's code returned, its text didn't load, or it crashed. */
	private void end(lua_ResumeResult result) {
		if (result.status == LUA_OK) {
			int top = lua_gettop(firmwareCo);
			Object what = result.nres > 0 ? toJava(firmwareCo, top - result.nres + 1, 0) : null;
			if ("abort".equals(what)) {
				Object why = result.nres > 1 ? toJava(firmwareCo, top - result.nres + 2, 0) : "?";
				finish(State.CRASHED, new Aborted(String.valueOf(why)));
			} else {
				finish(State.RETURNED, null);
			}
		} else {
			finish(State.CRASHED, new LuaException(text(firmwareCo, -1)));
		}
	}

	/**
	 * Waits for a wait's answer, parked until there's news ({@link #ring}): the answer, a save asked
	 * for (honoured here: the firmware coroutine is at a safe point), or a stop.
	 */
	private List<Object> awaitWait(CompletableFuture<List<Object>> answer) {
		while (true) {
			if (answer.isDone()) {
				return answer.join();
			}
			if (saveAsked()) {
				honour(answer);
				continue;
			}
			park();
		}
	}

	/** Parks the computer's thread until {@link #ring} (or a stop, which interrupts it). */
	private void park() {
		java.util.concurrent.locks.LockSupport.park(this);
		notStopped();
	}

	/** Ends the computer's thread if it's been stopped (a stop interrupts it). */
	private void notStopped() {
		if (Thread.interrupted() || stopping) {
			throw new Stopped();
		}
	}

	private void finish(State end, Throwable why) {
		if (!stopping) {
			crash = why;
			state = end;
			serveSoon.run(); // the board sees it at once
		}
	}

	/** A board call, as the server thread will make it. */
	private Call serve(List<Object> said) {
		String name = String.valueOf(said.size() > 1 ? said.get(1) : "");
		List<Object> args = said.subList(Math.min(2, said.size()), said.size());
		Function<Board, Object> call = switch (name) {
			case "list" -> Board::list;
			case "status" -> Board::status;
			case "type" -> board -> board.type(arg(args, 0));
			case "methods" -> board -> board.methods(arg(args, 0));
			case "doc" -> board -> board.doc(arg(args, 0), arg(args, 1));
			case "info" -> board -> board.info(arg(args, 0));
			case "uptime" -> Board::uptime;
			case "time" -> Board::time;
			case "setLabel" -> board -> board.setLabel(arg(args, 0), arg(args, 1));
			case "power" -> Board::power;
			case "getPowerSensitivity" -> Board::getPowerSensitivity;
			case "setPowerSensitivity" -> board -> board.setPowerSensitivity(args.isEmpty() ? null : args.getFirst());
			case "lastShutdown" -> Board::lastShutdown;
			case "hardware" -> Board::hardware;
			case "invoke" -> board -> {
				Object target = args.isEmpty() ? null : args.getFirst();
				String method = arg(args, 1);
				Object[] rest = args.size() > 2 ? args.subList(2, args.size()).toArray() : new Object[0];
				return target instanceof Handle handle ? board.invoke(handle, method, rest) : board.invoke(String.valueOf(target), method, rest);
			};
			case "queues" -> board -> board.queues(id(args));
			case "read" -> board -> {
				Object id = id(args);
				String queue = arg(args, 1);
				long most = args.size() > 2 && args.get(2) instanceof Long asked ? asked : Long.MAX_VALUE;
				Result read = board.read(id, queue, Math.min(most, Math.max(READ_WHEN_FULL, memory.room())));
				if (id instanceof String named) {
					memory.known.add(named);
					if (!read.failed()) {
						wanted.add(new Key(named, queue)); // the program reads this queue: the inbox may cache it from now on
					}
				}
				return read;
			};
			default -> board -> Result.fail(com.payonel.modularcomputers.runtime.Failure.notFound("board_call", name));
		};
		Call request = new Call(call, new CompletableFuture<>());
		calls.add(request);
		serveSoon.run();
		return request;
	}

	/**
	 * Waits for a call's answer. A save pinned meanwhile, while the call isn't made yet, is honoured
	 * here: the call comes back out of the queue (the server thread, saving, isn't taking from it),
	 * the state is saved with the request still on the firmware coroutine's stack, and the call goes back in.
	 */
	private Object awaitCall(Call call) {
		while (true) {
			if (call.answer().isDone()) {
				return call.answer().join();
			}
			if (saveAsked() && calls.remove(call)) {
				honour();
				calls.add(call);
				serveSoon.run();
				continue;
			}
			park();
		}
	}

	/** How many computers are in Lua now, and the most there have been at once (tests: the cores' bound). */
	static final java.util.concurrent.atomic.AtomicInteger IN_LUA = new java.util.concurrent.atomic.AtomicInteger();
	static final java.util.concurrent.atomic.AtomicInteger PEAK_IN_LUA = new java.util.concurrent.atomic.AtomicInteger();
	/** How many times its firmware has been resumed: its turns on a core (tests). */
	private volatile long resumes;

	long resumes() {
		return resumes;
	}

	/** What the server thread handed the computer: calls' and waits' answers (tests). */
	long handedOver() {
		return served;
	}

	/** How many calls wait for the server thread (tests). */
	/** Pushed device data not handed to the firmware yet (for tests). */
	int mailboxed() {
		synchronized (memory.push) {
			return memory.push.mailbox.size();
		}
	}

	int queuedCalls() {
		return calls.size();
	}

	/** What a call names first: a handle, or an id. */
	private static Object id(List<Object> args) {
		return !args.isEmpty() && args.getFirst() instanceof Handle handle ? handle : arg(args, 0);
	}

	private static String arg(List<Object> args, int i) {
		return i < args.size() && args.get(i) != null ? String.valueOf(args.get(i)) : "";
	}

	/**
	 * {@code "wait", deadline, held, sources}: the deadline is on the machine's clock (uptime; -1
	 * for none), so a wait saved partway ends when it would have; held is how many of each queue the
	 * firmware's inbox and rings hold now, by id then queue; sources, {@code {id, queue...}} each.
	 */
	private CompletableFuture<List<Object>> waitFor(List<Object> said) {
		long deadline = said.size() > 1 && said.get(1) instanceof Long l ? l : -1;
		Map<Key, Integer> held = new java.util.HashMap<>();
		if (said.size() > 2 && said.get(2) instanceof Map<?, ?> ids) {
			ids.forEach((id, queues) -> {
				memory.known.add(String.valueOf(id));
				if (queues instanceof Map<?, ?> counts) {
					counts.forEach((queue, count) -> held.put(new Key(String.valueOf(id), String.valueOf(queue)), count instanceof Long n ? n.intValue() : 0));
				}
			});
		}
		List<WaitSource> sources = new ArrayList<>();
		if (said.size() > 3 && said.get(3) instanceof List<?> all) {
			for (Object given : all) {
				List<?> source = (List<?>) given;
				if (source.getFirst() instanceof String id) {
					memory.known.add(id);
				}
				sources.add(new WaitSource(source.getFirst(), source.stream().skip(1).map(String::valueOf).toList()));
			}
		}
		Wait request = new Wait(deadline < 0 ? Long.MAX_VALUE : deadline, sources, held, new CompletableFuture<>());
		wait = request;
		serveSoon.run(); // it may be over already
		return request.answer();
	}

	private static String string(lua_State L, int arg) {
		ByteView bytes = luaL_checklstring(L, arg);
		return new String(bytes.array(), bytes.offset(), bytes.size(), StandardCharsets.ISO_8859_1);
	}

	/** A value on the stack as text, for error messages. */
	private static String text(lua_State L, int idx) {
		ByteView bytes = lua_type(L, idx) == LUA_TSTRING || lua_type(L, idx) == LUA_TNUMBER ? lua_tolstring(L, idx) : null;
		return bytes == null ? "(error object is a " + typeName(L, idx) + " value)"
			: new String(bytes.array(), bytes.offset(), bytes.size(), StandardCharsets.UTF_8);
	}

	private static String typeName(lua_State L, int idx) {
		return switch (lua_type(L, idx)) {
			case LUA_TNIL -> "nil";
			case LUA_TBOOLEAN -> "boolean";
			case LUA_TTABLE -> "table";
			case LUA_TUSERDATA -> "userdata";
			default -> "function";
		};
	}

	/** A Lua value as the runtime's ({@link Values}): a sequence becomes a list, other tables maps. */
	private static Object toJava(lua_State L, int idx, int depth) {
		return switch (lua_type(L, idx)) {
			case LUA_TNIL -> null;
			case LUA_TBOOLEAN -> lua_toboolean(L, idx);
			case LUA_TNUMBER -> lua_isinteger(L, idx) ? (Object) lua_tointegerx(L, idx).getAsLong() : (Object) lua_tonumberx(L, idx).getAsDouble();
			case LUA_TSTRING -> {
				ByteView bytes = lua_tolstring(L, idx);
				yield new String(bytes.array(), bytes.offset(), bytes.size(), StandardCharsets.ISO_8859_1);
			}
			case LUA_TTABLE -> table(L, idx, depth);
			case LUA_TUSERDATA -> {
				if (lua_touserobject(L, idx) instanceof HandleObject h) {
					yield h.handle();
				}
				luaL_error(L, new HostString("a device can't take this userdata"));
				yield null;
			}
			default -> {
				luaL_error(L, new HostString("a device can't take a " + typeName(L, idx)));
				yield null;
			}
		};
	}

	private static Object table(lua_State L, int idx, int depth) {
		if (depth >= MAX_DEPTH) {
			luaL_error(L, new HostString("tables nest too deep for a device"));
		}
		int at = lua_absindex(L, idx);
		luaL_checkstack(L, 3, new HostString("tables nest too deep for a device"));
		Map<Object, Object> map = new LinkedHashMap<>();
		lua_pushnil(L);
		while (lua_next(L, at)) {
			map.put(toJava(L, -2, depth + 1), toJava(L, -1, depth + 1));
			lua_pop(L, 1);
		}
		for (long i = 1; i <= map.size(); i++) {
			if (!map.containsKey(i)) {
				return map;
			}
		}
		return new ArrayList<>(map.values()); // 1..n: a sequence
	}

	/** Pushes the board's answer: one value. */
	private static int push(lua_State L, Object value) {
		pushValue(L, value, 0);
		return 1;
	}

	private static void pushValue(lua_State L, Object value, int depth) {
		luaL_checkstack(L, 3, new HostString("a device's answer nests too deep"));
		switch (value) {
			case null -> lua_pushnil(L);
			case Boolean b -> lua_pushboolean(L, b);
			case Long l -> lua_pushinteger(L, l);
			case Integer i -> lua_pushinteger(L, i);
			case Double d -> lua_pushnumber(L, d);
			case Float f -> lua_pushnumber(L, f);
			case String s -> {
				byte[] bytes = s.getBytes(StandardCharsets.ISO_8859_1);
				lua_pushlstring(L, new ByteView(bytes), 0, bytes.length);
			}
			case Optional<?> optional -> pushValue(L, optional.orElse(null), depth);
			case Handle handle -> lua_newuserobject(L, new HandleObject(handle), 0, 0);
			case Enum<?> e -> pushValue(L, e.name().toLowerCase(java.util.Locale.ROOT), depth);
			case List<?> list -> {
				lua_createtable(L, list.size(), 0);
				for (int i = 0; i < list.size(); i++) {
					pushValue(L, list.get(i), depth + 1);
					lua_rawseti(L, -2, i + 1);
				}
			}
			case Map<?, ?> map -> {
				lua_createtable(L, 0, map.size());
				for (var entry : map.entrySet()) {
					pushValue(L, entry.getKey(), depth + 1);
					pushValue(L, entry.getValue(), depth + 1);
					lua_rawset(L, -3);
				}
			}
			case Record record -> pushValue(L, fields(record), depth);
			default -> pushValue(L, value.toString(), depth);
		}
	}

	/** A record's components, by name: what the board reports ({@code DeviceInfo}, {@code PowerInfo}, ...) as a table. */
	private static Map<String, Object> fields(Record record) {
		Map<String, Object> fields = new LinkedHashMap<>();
		for (RecordComponent component : record.getClass().getRecordComponents()) {
			try {
				fields.put(component.getName(), component.getAccessor().invoke(record));
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		}
		return fields;
	}
}
