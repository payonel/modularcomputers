package com.payonel.modularcomputers.bus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The physical bus: the real devices wired to a computer, in bus order, each at a stable
 * address: a case slot's path ({@code "sata:0"}, {@code "edp"}), or an external device's id
 * ({@code "id:<uuid>"}), however it's connected. A device with an id in a case slot answers to
 * both, like Linux's {@code by-path} and {@code by-id} names for one disk. Walking the bus means
 * going through this list. The CPU and memory aren't on it: they're the machine
 * itself, as on a real PC. The order is set by {@link BusOrder}.
 */
public final class Bus {
	private Map<String, Device> devices = Map.of();
	/** Other names for devices on the bus (a card's id), each to its address. */
	private Map<String, String> aliases = Map.of();
	private BusStatus status = BusStatus.EMPTY;
	/**
	 * What its program knows is on it, by address: a change from it is news ({@code joined}, {@code
	 * left}). Saved with the computer ({@link #saved}), so what came and went while it wasn't loaded is
	 * told too.
	 */
	private Map<String, Known> known = Map.of();
	/** Whether a program runs on its board, to be told. */
	private boolean accepting;
	private Runnable changed = () -> {
	};
	/** The bus's own news, as a device's: {@code board.read("bus", "events")}. */
	private final com.payonel.modularcomputers.device.DeviceQueues queues = new com.payonel.modularcomputers.device.DeviceQueues(null, new InterruptLine(),
		() -> this.changed.run(), () -> this.accepting)
		.withEvents("devices that came onto the bus and left it: {seq, event = \"joined\" or \"left\", id (its slot when it has none), type}");

	/** A device as its program knows it; {@code again}: it has started over since ({@link #startedOver}). */
	private record Known(String id, String type, boolean again) {
	}

	/** An empty bus: its motherboard puts the devices on it ({@code Motherboard.layout}), as a case's parts and cables give them. */
	public Bus() {
	}

	public List<Device> devices() {
		return List.copyOf(devices.values());
	}

	/** Each device with its address, in bus order, with no copy made (the interrupt check runs every turn). */
	public void forEach(java.util.function.BiConsumer<String, Device> action) {
		devices.forEach(action);
	}

	/** Addresses, in bus order. */
	public List<String> addresses() {
		return List.copyOf(devices.keySet());
	}

	/** The device at an address, or at another name for one (a card's id). */
	public Optional<Device> device(String address) {
		return Optional.ofNullable(devices.get(aliases.getOrDefault(address, address)));
	}

	/** The id ({@code id:<uuid>}) of the device at {@code address}, or null if it has none. */
	public String id(String address) {
		if (address.startsWith("id:")) {
			return address;
		}
		return aliases.entrySet().stream().filter(alias -> alias.getValue().equals(address))
			.map(Map.Entry::getKey).findFirst().orElse(null);
	}

	/** Where a device is on the bus (its address), if it's on it. */
	public Optional<String> addressOf(Object device) {
		return devices.entrySet().stream().filter(entry -> entry.getValue() == device).map(Map.Entry::getKey).findFirst();
	}

	/** The address of the device at an address or another name for one, if it's on the bus. */
	public Optional<String> address(String name) {
		String address = aliases.getOrDefault(name, name);
		return devices.containsKey(address) ? Optional.of(address) : Optional.empty();
	}

	/** Its queues: its events (hot-plug). */
	public List<DeviceQueue> queues() {
		return queues.list();
	}

	/** Who to tell when what it saves changes. */
	public void onChange(Runnable changed) {
		this.changed = changed;
	}

	/** A program starts afresh on its board: it finds the bus as it is, nothing to tell. */
	public void start() {
		accepting = false;
		queues.clear();
		known = now();
		accepting = true;
	}

	/** The saved program goes on: it's told what came and went meanwhile. */
	public void resume() {
		accepting = true;
		tell();
	}

	/** No program runs on its board. */
	public void stop() {
		accepting = false;
	}

	private Map<String, Known> now() {
		Map<String, Known> now = new LinkedHashMap<>();
		devices.forEach((address, device) -> now.put(address,
			new Known(java.util.Objects.requireNonNullElse(id(address), address), device.type().name().toLowerCase(java.util.Locale.ROOT), false)));
		return now;
	}

	/**
	 * The device coming to {@code address} was on another board's bus since this one last had it: its
	 * program hears it leave and join, though it was there before and is now, as nothing of it is as
	 * it was (its counter began again).
	 */
	public void startedOver(String address) {
		Known was = known.get(address);
		if (was != null) {
			known.put(address, new Known(was.id(), was.type(), true));
			changed.run();
		}
	}

	/** Tells its program what came and went since it was last told: those that left first (a part swapped in its slot). */
	private void tell() {
		Map<String, Known> now = now();
		Map<String, Known> was = known;
		known = now;
		was.forEach((address, device) -> {
			if (!device.equals(now.get(address))) {
				tell("left", device);
			}
		});
		now.forEach((address, device) -> {
			if (!device.equals(was.get(address))) {
				tell("joined", device);
			}
		});
	}

	private void tell(String event, Known device) {
		Map<String, Object> said = new LinkedHashMap<>();
		said.put("event", event);
		said.put("id", device.id());
		said.put("type", device.type());
		queues.add(said);
	}

	/** Its news waiting, and what its program knows is on it. */
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		Map<String, Object> devices = new LinkedHashMap<>();
		known.forEach((address, device) -> devices.put(address, List.of(device.id(), device.type(), device.again())));
		saved.put("known", devices);
		return saved;
	}

	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
		Map<String, Known> were = new LinkedHashMap<>();
		if (saved.get("known") instanceof Map<?, ?> devices) {
			devices.forEach((address, device) -> {
				if (device instanceof List<?> said && said.size() == 3) {
					were.put(String.valueOf(address), new Known(String.valueOf(said.get(0)), String.valueOf(said.get(1)), Boolean.TRUE.equals(said.get(2))));
				}
			});
		}
		known = were;
	}

	/** How full the bus is, and whether devices are waiting for room. */
	public BusStatus status() {
		return status;
	}

	public void setStatus(BusStatus status) {
		this.status = status;
	}

	/**
	 * Replaces the devices, by address, in bus order (a part went in or out, a cable was plugged, a
	 * reorder), with other names for some of them: {@code aliases} maps each to an address.
	 */
	public void setDevices(Map<String, Device> devices, Map<String, String> aliases) {
		this.aliases = Map.copyOf(aliases);
		this.devices = new LinkedHashMap<>(devices);
		if (accepting) {
			tell();
		}
	}
}
