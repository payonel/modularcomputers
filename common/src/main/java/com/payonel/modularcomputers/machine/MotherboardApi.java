package com.payonel.modularcomputers.machine;

import com.payonel.modularcomputers.bus.Bus;
import com.payonel.modularcomputers.bus.BusStatus;
import com.payonel.modularcomputers.bus.Device;
import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.bus.VirtualBus;
import com.payonel.modularcomputers.console.ConsoleSplitter;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Board;
import com.payonel.modularcomputers.runtime.DeviceMethods;
import com.payonel.modularcomputers.runtime.Result;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * The motherboard API as the host carries it out, on the server thread: programs reach it
 * through their runner, which hands each call over.
 */
final class MotherboardApi implements Board {
	/** A device's info field with nothing to say (the field dictionary's: every field always there): no label, no id (a virtual device's). */
	private static final String NONE = "";
	private final Motherboard board;
	private final LongSupplier uptime;
	/** What the program holds of the memory (its runtime counts it). */
	private final LongSupplier memoryUsed;
	/** The program's memory, which devices charge what they hold for it to. */
	private final java.util.function.Supplier<com.payonel.modularcomputers.runtime.MemoryAccount> account;

	MotherboardApi(Motherboard board, LongSupplier uptime, LongSupplier memoryUsed,
		java.util.function.Supplier<com.payonel.modularcomputers.runtime.MemoryAccount> account,
		java.util.function.Supplier<Shutdown> shutdown) {
		this.board = board;
		this.shutdown = shutdown;
		this.uptime = uptime;
		this.memoryUsed = memoryUsed;
		this.account = account;
	}

	/** A device by address: on the physical bus, or a virtual one by name. */
	private Optional<Object> device(String address) {
		Bus bus = board.bus();
		Optional<Object> physical = bus.device(address).map(Object.class::cast);
		return physical.isPresent() ? physical : board.virtualBus().device(address);
	}

	@Override
	public List<DeviceInfo> list() {
		Bus bus = board.bus();
		return bus.addresses().stream()
			.map(address -> new DeviceInfo(address, bus.id(address), type(address).orElseThrow()))
			.toList();
	}

	@Override
	public PowerInfo power() {
		return board.chassis().power();
	}

	/** Why it last stopped: the machine's record. */
	private final java.util.function.Supplier<Shutdown> shutdown;

	@Override
	public Map<String, Object> lastShutdown() {
		Shutdown last = shutdown.get();
		Map<String, Object> answer = new java.util.LinkedHashMap<>();
		answer.put("cause", last.cause().word());
		answer.put("message", last.message());
		answer.put("time", last.time());
		return answer;
	}

	@Override
	public HardwareInfo hardware() {
		Chassis chassis = board.chassis();
		CpuInfo cpu = board.cpu().map(Cpu::tier).map(tier -> new CpuInfo(tier.number(), board.busCapacity())).orElse(null);
		List<MemoryInfo> memory = chassis.memory();
		long total = memory.stream().mapToLong(MemoryInfo::capacity).sum();
		return new HardwareInfo(chassis.tier(), cpu, memory, total, memoryUsed.getAsLong());
	}

	@Override
	public Optional<Map<String, Object>> info(String address) {
		return device(address).map(device -> {
			Map<String, Object> info = new LinkedHashMap<>();
			Bus bus = board.bus();
			if (device instanceof Device real) {
				String at = bus.address(address).orElse(address);
				info.put("address", at);
				info.put("id", bus.id(at) != null ? bus.id(at) : NONE);
				info.put("type", real.type().name().toLowerCase(Locale.ROOT));
				info.put("label", real.label() != null ? com.payonel.modularcomputers.runtime.ProgramText.bytes(real.label()) : NONE);
				info.putAll(real.info());
			} else {
				info.put("address", address); // a virtual device: its name is all it has
				info.put("id", NONE);
				info.put("type", address);
				info.put("label", NONE);
			}
			return info;
		});
	}

	@Override
	public BusStatus status() {
		return board.bus().status();
	}

	@Override
	public Optional<String> type(String address) {
		return device(address).map(device -> device instanceof Device real ? real.type().name().toLowerCase(Locale.ROOT) : address);
	}

	@Override
	public List<String> methods(String address) {
		return device(address).map(device -> List.copyOf(DeviceMethods.of(device).keySet())).orElse(List.of());
	}

	@Override
	public Optional<String> doc(String address, String method) {
		return device(address).flatMap(device -> DeviceMethods.doc(device, method));
	}

	@Override
	public Result invoke(String address, String method, Object... args) {
		Optional<Object> device = device(address);
		if (device.isEmpty()) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.notFound("device", address));
		}
		if (device.get() instanceof com.payonel.modularcomputers.device.Buffered buffered && !buffered.isFree(method)
			&& DeviceMethods.of(device.get()).containsKey(method)) {
			if (buffered.actions().contains(method)) {
				DeviceQueue results = queue(device.get(), DeviceQueue.ACTIONS);
				if (results.full()) { // (its results are never thrown away: with no room for another's it takes no action till they're read)
					return Result.fail(com.payonel.modularcomputers.runtime.Failure.limit(DeviceQueue.ACTIONS, results.capacity())); // (its own limit: the setting, as its queue reads it)
				}
			}
			String refused = buffered.refusal(method);
			if (refused != null) {
				// A command while another runs: nothing done (mcos waits, its thread only), and always the
				// device whose news ends the wait, by its id (its own, or another's: a card's robot), and the
				// queue that has it. One shape (the user's): false, why, the id and the queue to wait on.
				if (refused.equals(com.payonel.modularcomputers.runtime.Failure.DRIFTED)) {
					return Result.fail(com.payonel.modularcomputers.runtime.Failure.drifted(buffered.drift())); // (not a wait: no device to wait on)
				}
				Object blocker = buffered.blocker(method);
				String waitOn = board.bus().addressOf(blocker != null ? blocker : device.get())
					.map(at -> java.util.Objects.requireNonNullElse(board.bus().id(at), at)).orElse(address);
				return Result.fail(switch (refused) {
					case com.payonel.modularcomputers.runtime.Failure.BUSY -> com.payonel.modularcomputers.runtime.Failure.busy(waitOn, buffered.waitsFor());
					case com.payonel.modularcomputers.runtime.Failure.HELD -> com.payonel.modularcomputers.runtime.Failure.held(waitOn, buffered.waitsFor());
					default -> throw new IllegalStateException("a refusal with no shape: " + refused);
				});
			}
			buffered.called(method, Arrays.asList(args)); // (its arguments as given: a cut-short end's call says them)
		}
		try {
			return DeviceMethods.invoke(device.get(), method, new Arguments(Arrays.asList(args), account.get()));
		} catch (com.payonel.modularcomputers.runtime.Arguments.ArgumentError e) {
			return Result.fail(e.failure()); // an argument that isn't a value a program can hold
		}
	}

	@Override
	public Result invoke(com.payonel.modularcomputers.runtime.Handle handle, String method, Object... args) {
		if (handle == null || !handle.isOpen()) {
			return Result.fail(com.payonel.modularcomputers.device.Disk.CLOSED);
		}
		try {
			return DeviceMethods.invoke(handle, method, new Arguments(Arrays.asList(args), account.get()));
		} catch (com.payonel.modularcomputers.runtime.Arguments.ArgumentError e) {
			return Result.fail(e.failure());
		}
	}

	/** The queues of what {@code id} names (a device, the bus, the console, an open handle); null: it isn't there. */
	private List<DeviceQueue> queuesOf(Object id) {
		if (id instanceof com.payonel.modularcomputers.runtime.Handle handle) {
			return handle.isOpen() ? handle.queues() : null;
		}
		String name = String.valueOf(id);
		if (name.equals(BUS)) {
			return board.bus().queues();
		}
		return device(name).map(MotherboardApi::queuesOn).orElse(null);
	}

	private static List<DeviceQueue> queuesOn(Object device) {
		return device instanceof Device real ? real.queues() : device instanceof ConsoleSplitter console ? console.queues() : List.of();
	}

	private static DeviceQueue queue(Object device, String name) {
		return queuesOn(device).stream().filter(queue -> queue.name().equals(name)).findFirst().orElseThrow();
	}

	@Override
	public Optional<Map<String, QueueInfo>> queues(Object id) {
		return Optional.ofNullable(queuesOf(id)).map(queues -> {
			Map<String, QueueInfo> said = new LinkedHashMap<>();
			queues.forEach(queue -> said.put(queue.name(), new QueueInfo(queue.lossless(), queue.capacity(), queue.used(), queue.doc())));
			return said;
		});
	}

	@Override
	public Result read(Object id, String name, long max) {
		List<DeviceQueue> queues = queuesOf(id);
		if (queues == null) {
			return Result.fail(id instanceof com.payonel.modularcomputers.runtime.Handle ? com.payonel.modularcomputers.device.Disk.CLOSED
				: com.payonel.modularcomputers.runtime.Failure.notFound("device", id));
		}
		for (DeviceQueue queue : queues) {
			if (queue.name().equals(name)) {
				try {
					return queue.read(Math.max(1, max));
				} catch (RuntimeException e) {
					return Result.fail(com.payonel.modularcomputers.runtime.Failure.internalError(name, e)); // (a device never stops the machine)
				}
			}
		}
		return Result.fail(com.payonel.modularcomputers.runtime.Failure.notFound("queue", name));
	}

	@Override
	public Map<Object, com.payonel.modularcomputers.runtime.WaitSource.Ready> waitForInterrupt(double seconds, Object... sources) {
		throw new UnsupportedOperationException("waitForInterrupt() is handled by the program runner");
	}

	@Override
	public Optional<List<String>> ready(Object id) {
		List<DeviceQueue> queues = queuesOf(id);
		if (queues == null) {
			return Optional.empty();
		}
		List<String> ready = new ArrayList<>(queues.size() + 1);
		for (DeviceQueue queue : queues) {
			if (queue.ready()) {
				ready.add(queue.name());
			}
		}
		if (id instanceof String name && device(name).orElse(null) instanceof Device device && device.interruptPending()) {
			ready.add(com.payonel.modularcomputers.runtime.WaitSource.ITS_OWN);
		}
		return Optional.of(ready);
	}

	@Override
	public long uptime() {
		return uptime.getAsLong();
	}

	@Override
	public Result setLabel(String address, String label) {
		Optional<?> found = device(address);
		if (found.isEmpty() || !(found.get() instanceof Device device)) {
			return Result.fail(com.payonel.modularcomputers.runtime.Failure.notFound("device", address));
		}
		String text = label == null || label.isEmpty() ? null : com.payonel.modularcomputers.runtime.ProgramText.text(label); // (kept as text: shown in its item's details)
		com.payonel.modularcomputers.runtime.Failure invalid = label == null || label.isEmpty() ? null : com.payonel.modularcomputers.bus.Label.invalid(text, label, 2); // (setLabel's second)
		if (invalid != null) {
			return Result.fail(invalid);
		}
		return device.relabel(text) ? Result.ok() : Result.fail(com.payonel.modularcomputers.runtime.Failure.denied("not_labelable", address));
	}

	@Override
	public long time() {
		return board.chassis().time();
	}

	@Override
	public void poweroff() {
		throw new UnsupportedOperationException("poweroff() is handled by the program runner");
	}

	@Override
	public void reboot() {
		throw new UnsupportedOperationException("reboot() is handled by the program runner");
	}

	@Override
	public int inboxSize() {
		int size = 0;
		for (MemoryInfo stick : board.chassis().memory()) {
			size += MemoryTier.values()[stick.tier() - 1].inbox();
		}
		return size;
	}
}
