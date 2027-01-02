package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.DeviceQueue;
import com.payonel.modularcomputers.bus.DeviceType;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.bus.LastBus;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A GPS card (the user's design, 2027-01-02): where it's installed (a computer, a hub, a robot) in the
 * world, and the way that faces, as the game's debug screen says them, and an event as either changes, the last
 * only. Only data: it knows nothing of a robot's robotics, whose position a program sets with it.
 */
public final class GpsCard extends Card {
	/** A block's place in the world, and a heading as the game's (0 south, 90 west, 180 north, -90 east). */
	public record Place(int x, int y, int z, double heading) {
		/** Facing {@code yaw} (any turn of it), to a tenth of a degree, over -180 to 180. */
		public static Place facing(int x, int y, int z, float yaw) {
			double heading = Math.round(net.minecraft.util.Mth.wrapDegrees(yaw) * 10) / 10.0;
			return new Place(x, y, z, heading == -180 ? 180 : heading);
		}

		/** As programs see it: {x, y, z, heading}, whole numbers where they're whole. */
		private Map<String, Object> fields() {
			Map<String, Object> at = new LinkedHashMap<>();
			at.put("x", (long) x);
			at.put("y", (long) y);
			at.put("z", (long) z);
			at.put("heading", heading == Math.rint(heading) ? (Object) (long) heading : heading);
			return at;
		}
	}

	/** Its event: its place or its heading changed, {event = "change", x, y, z, heading}. */
	public static final String CHANGE = "change";

	private final InterruptLine line = new InterruptLine();
	/** It works while a running computer has it on its bus (it draws nothing to speak of). */
	private final BusPower power = new BusPower(0);
	private final DeviceQueues queues = new DeviceQueues(DeviceType.GPS, line, this::changed, this::isAccepting)
		.withLatest("where it is, as its block or its heading changes: {seq, event = \"change\", x, y, z, heading}; only the last waits");
	private Supplier<Place> place = () -> null;
	/** The place its program knows, from which a change is news (null: none seen yet). */
	private Place told;

	public GpsCard() {
		super(CardKind.GPS);
	}

	/** Where its holder is, read when asked: it can move, and turn. */
	public void placeFrom(Supplier<Place> place) {
		this.place = place;
	}

	@Method(doc = "get(): where it is in the world, {x, y, z, heading}: its computer's block (x east, y up, z south), and the way its computer faces in degrees (0 south, 90 west, 180 north, -90 east), as the game's debug screen says them")
	public Result get(Arguments args) {
		Place now = place.get();
		if (now == null) {
			return Buffered.missing("position"); // (in no block and no robot: a test's)
		}
		return Result.ok(now.fields());
	}

	/** Each tick it's powered: elsewhere, or turned, since its program was told, it says where it is now (not at the first look). */
	public void tick() {
		Place now = place.get();
		if (now == null || queues.kept() || now.equals(told)) {
			return; // (its computer not loaded: it's told as it's back)
		}
		if (told != null) {
			Map<String, Object> event = new LinkedHashMap<>();
			event.put("event", CHANGE); // (its state changed: no method caused it)
			event.putAll(now.fields());
			queues.state(event);
		}
		told = now;
		changed();
	}

	@Override
	public BusPower power() {
		return power;
	}

	/** Its event waiting, and the place its program knows (so a load isn't a change). */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		queues.save(saved);
		if (told != null) {
			saved.put("told", told.fields());
		}
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		queues.restore(saved);
		told = saved.get("told") instanceof Map<?, ?> at && at.get("x") instanceof Number x && at.get("y") instanceof Number y
			&& at.get("z") instanceof Number z && at.get("heading") instanceof Number heading
			? new Place(x.intValue(), y.intValue(), z.intValue(), heading.doubleValue()) : null;
	}

	/** It stopped taking data: its event goes, and the next program starts from where it is then. */
	@Override
	protected void dropData() {
		queues.clear();
		told = null;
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
	public LastBus lastBus() {
		return queues.lastBus();
	}

	@Override
	public List<DeviceQueue> queues() {
		return queues.list();
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	@Override
	public void powerOff() {
		queues.clear();
	}
}
