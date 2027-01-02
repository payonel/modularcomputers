package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * A GPS card (the user's design, 2027-01-02): where it's installed (a computer, a hub, a robot) in the
 * world, and the way that faces, as the game's debug screen says them. Only data: it knows nothing of
 * a robot's robotics, whose position a program sets with it.
 */
public final class GpsCard extends Card {
	/** A block's place in the world, and a heading as the game's (0 south, 90 west, 180 north, -90 east). */
	public record Place(int x, int y, int z, double heading) {
		/** Facing {@code yaw} (any turn of it), to a tenth of a degree, over -180 to 180. */
		public static Place facing(int x, int y, int z, float yaw) {
			double heading = Math.round(net.minecraft.util.Mth.wrapDegrees(yaw) * 10) / 10.0;
			return new Place(x, y, z, heading == -180 ? 180 : heading);
		}
	}

	private Supplier<Place> place = () -> null;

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
		Map<String, Object> at = new LinkedHashMap<>();
		at.put("x", (long) now.x());
		at.put("y", (long) now.y());
		at.put("z", (long) now.z());
		at.put("heading", now.heading() == Math.rint(now.heading()) ? (Object) (long) now.heading() : now.heading());
		return Result.ok(at);
	}
}
