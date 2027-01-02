package com.payonel.modularcomputers.block;

import com.payonel.modularcomputers.device.AudioSensorCard;
import com.payonel.modularcomputers.device.Card;
import com.payonel.modularcomputers.device.MotionSensorCard;
import com.payonel.modularcomputers.device.NetworkCard;
import com.payonel.modularcomputers.device.RedstoneCard;
import com.payonel.modularcomputers.device.SoundCard;
import com.payonel.modularcomputers.device.WeatherCard;
import com.payonel.modularcomputers.entity.FieldProjector.Frame;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What cards see of the world where they're installed (a computer, a hub): the glue between the
 * world and the plain-Java card devices. The block holding a card calls {@link #tick} each server
 * tick.
 */
public final class CardWorld {
	/** A motion sensor's event: a creature moved, {event = "motion", name, at}. */
	public static final String MOTION = "motion";
	/** An audio sensor's event: a sound heard, {event = "sound", name, at}. */
	public static final String SOUND = "sound";

	/** Motion sensors at work: where each is, and what it saw last. */
	private static final Map<MotionSensorCard, Watch> WATCHING = new WeakHashMap<>();
	/** How far from a Sound Card players are sent what it plays, in blocks: past where they can hear it ({@code sound_card}'s attenuation, 32). */
	private static final double SOUND_SEND_RANGE = 40;
	/** Audio sensors at work: where each is, and when it last was (a sensor not ticked lately has stopped). */
	private static final Map<AudioSensorCard, Watch> LISTENING = new WeakHashMap<>();
	/** How often a wired network card's cables are walked again, though none changed (chunks load and unload), in ticks. */
	private static final int REACH_TICKS = 20;
	/** The cable changes ({@link Cabling#changes}) each wired network card's reach was last worked out at. */
	private static final Map<NetworkCard, Long> REACHED = new WeakHashMap<>();

	private CardWorld() {
	}

	/** Where a motion sensor is (and its computer's frame), and the mobs it saw last, where. */
	private static final class Watch {
		ServerLevel level;
		BlockPos pos;
		Frame frame;
		long seen;
		final Map<UUID, double[]> entities = new HashMap<>();
	}

	/**
	 * Each server tick, for each card in the block at {@code pos}, its computer's {@code frame} (a
	 * robot's own, else its block's: where its sensors say things are). A card works while a running
	 * computer powers it.
	 */
	public static void tick(Card card, ServerLevel level, BlockPos pos, Frame frame, long now) {
		if (card instanceof NetworkCard network) {
			network(network, level, pos, now); // (on or off: one listening for a wake hears while its computer's off)
		}
		if (card instanceof com.payonel.modularcomputers.device.FieldCard field) {
			field.tick(card.power() != null && card.power().powered()); // (powered or not: without power it lets go)
		}
		if (card.power() == null || !card.power().powered()) {
			return;
		}
		switch (card) {
			case RedstoneCard redstone -> {
				Runnable sense = () -> {
					for (int face = 0; face < RedstoneCard.SIDES.size(); face++) {
						Direction side = frame.side(RedstoneCard.SIDES.get(face));
						int signal = level.getSignal(pos.relative(side), side);
						if (side == Direction.DOWN) {
							// What its holder stands on is under it too: the dust in a robot's own space (the user's, 2027-01-02).
							signal = Math.max(signal, level.getBlockState(pos).getOwnSignal(level, pos));
						}
						redstone.sense(face, signal);
					}
				};
				sense.run();
				redstone.tick(sense); // (a set waiting is applied: a change a tick; what the world answers is its)
			}
			case WeatherCard weather -> {
				if (now % 20 == 0) {
					weather.sense(weatherAt(level, pos));
				}
			}
			case com.payonel.modularcomputers.device.InternetCard internet -> internet.tick();
			case com.payonel.modularcomputers.device.GpsCard gps -> gps.tick();
			case com.payonel.modularcomputers.device.CraftingCard crafting -> crafting.tick();
			case com.payonel.modularcomputers.device.PistonCard piston -> piston.tick();
			case SoundCard sound -> {
				byte[] played = sound.play(now);
				if (played != null && sound.volume() > 0) {
					sendSound(sound, level, pos, frame, played);
					if (sound.begins()) {
						// It starts: audio sensors hear it as players' subtitles show it, once a start.
						heard(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, com.payonel.modularcomputers.sound.ModSounds.SOUND_CARD, 2);
					}
				}
			}
			case AudioSensorCard audio -> {
				Watch watch = LISTENING.computeIfAbsent(audio, a -> new Watch());
				watch.level = level;
				watch.pos = pos;
				watch.frame = frame;
				watch.seen = now;
			}
			case MotionSensorCard motion -> {
				Watch watch = WATCHING.computeIfAbsent(motion, m -> new Watch());
				watch.level = level;
				watch.pos = pos;
				watch.frame = frame;
				watch.seen = now;
				if (MotionSensorCard.looks(now, com.payonel.modularcomputers.config.ModConfig.motionSensorInterval())) {
					entities(motion, watch);
				}
			}
			default -> {
			}
		}
	}

	/** What a Sound Card played this tick, to the players near it, with where its left speaker is. */
	private static void sendSound(SoundCard sound, ServerLevel level, BlockPos pos, Frame frame, byte[] played) {
		// Its left speaker on the left of a listener facing its holder's front, as a pair of speakers is: the holder's own right.
		int left = frame.side(com.payonel.modularcomputers.device.Face.RIGHT).ordinal();
		UUID card = sound.id() != null ? sound.id() : new UUID(pos.asLong(), 0); // (a card without a serial: by its block)
		var payload = new com.payonel.modularcomputers.network.SoundCardPayload(card, pos.immutable(), left, sound.format(), (float) sound.volume(), played);
		for (var player : level.players()) {
			if (player.distanceToSqr(net.minecraft.world.phys.Vec3.atCenterOf(pos)) <= SOUND_SEND_RANGE * SOUND_SEND_RANGE) {
				com.payonel.modularcomputers.network.ModNetwork.send(player, payload);
			}
		}
	}

	/** A network card says where it is; a wired one, where its cables reach, when they changed (or now and then). */
	private static void network(NetworkCard card, ServerLevel level, BlockPos pos, long now) {
		card.place(level, pos, now);
		if (card.wireless()) {
			return;
		}
		Long seen = REACHED.get(card);
		if (seen == null || seen != Cabling.changes() || now % REACH_TICKS == 0) {
			REACHED.put(card, Cabling.changes());
			Map<BlockPos, Integer> reach = new HashMap<>();
			for (var found : Cabling.walk(level, pos)) {
				reach.put(found.pos(), found.meters());
			}
			card.reach(reach);
		}
	}

	/**
	 * The signal the redstone cards in a holder put out toward a neighbour: the strongest. {@code frame} is the
	 * holder's; {@code direction} is from the neighbour to the holder.
	 */
	public static int redstone(Iterable<? extends Card> cards, Frame frame, Direction direction) {
		for (int side = 0; side < RedstoneCard.SIDES.size(); side++) {
			if (frame.side(RedstoneCard.SIDES.get(side)) == direction.getOpposite()) { // (the holder's face toward that neighbour)
				return redstone(cards, side);
			}
		}
		return 0;
	}

	/** The strongest signal the redstone cards in a holder put out on one of its faces (as {@link RedstoneCard#SIDES}). */
	public static int redstone(Iterable<? extends Card> cards, int side) {
		int strongest = 0;
		for (Card card : cards) {
			if (card instanceof RedstoneCard redstone) {
				strongest = Math.max(strongest, redstone.output(side));
			}
		}
		return strongest;
	}

	/** The weather where the block is, whether or not it sees the sky: clear, rain, snow or thunder. */
	static String weatherAt(ServerLevel level, BlockPos pos) {
		return weather(level.isRaining(), level.isThundering(), level.getBiome(pos).value().getPrecipitationAt(pos, level.getSeaLevel()));
	}

	/** The weather a card reports, from the world's and its biome's: clear, rain, snow or thunder. */
	public static String weather(boolean raining, boolean thundering, Biome.Precipitation precipitation) {
		if (!raining) {
			return "clear";
		}
		return switch (precipitation) {
			case NONE -> "clear"; // a desert's
			case SNOW -> "snow";
			case RAIN -> thundering ? "thunder" : "rain";
		};
	}

	private static void entities(MotionSensorCard motion, Watch watch) {
		int range = MotionSensorCard.RANGE;
		AABB box = new AABB(watch.pos).inflate(range);
		Map<UUID, double[]> now = new HashMap<>();
		double threshold = com.payonel.modularcomputers.config.ModConfig.motionSensorThreshold();
		// Living things, but its own computer (a golem: what holds the frame's middle), where they are by
		// their middles (as the field card's scan says). Only what's in sight, and never an invisible one (the user's, 2027-01-01).
		for (Entity entity : watch.level.getEntities((Entity) null, box, entity -> entity.isAlive() && entity instanceof LivingEntity
			&& !entity.getBoundingBox().contains(watch.frame.origin()) && !entity.isInvisible() && inSight(watch, entity))) {
			net.minecraft.world.phys.Vec3 middle = entity.getBoundingBox().getCenter();
			double[] at = {middle.x, middle.y, middle.z};
			now.put(entity.getUUID(), at);
			double[] was = watch.entities.get(entity.getUUID());
			if (!MotionSensorCard.moved(was, at, threshold)) {
				continue;
			}
			Map<String, Object> event = new LinkedHashMap<>();
			event.put("event", MOTION);
			event.put("name", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
			event.put("at", watch.frame.local(new net.minecraft.world.phys.Vec3(at[0], at[1], at[2])));
			motion.sense(event);
		}
		watch.entities.clear();
		watch.entities.putAll(now);
	}

	/** Whether a sensor sees a creature: nothing in the way to its middle, or to its eyes. */
	private static boolean inSight(Watch watch, Entity entity) {
		return clear(watch, entity.getBoundingBox().getCenter()) || clear(watch, entity.getEyePosition());
	}

	/**
	 * Whether a straight line from a sensor's computer to {@code to} meets no block a player can't see
	 * through (glass is clear), its own block left out: it looks out of that one. What isn't loaded is nothing.
	 */
	private static boolean clear(Watch watch, net.minecraft.world.phys.Vec3 to) {
		net.minecraft.world.phys.Vec3 from = watch.frame.origin();
		return net.minecraft.world.level.BlockGetter.traverseBlocks(from, to, watch, (w, pos) -> {
			if (pos.equals(w.pos) || !w.level.isLoaded(pos)) {
				return null; // (on along the line)
			}
			var shape = ClipContext.Block.VISUAL.get(w.level.getBlockState(pos), w.level, pos, CollisionContext.empty());
			return shape.clip(from, to, pos) == null ? null : false;
		}, w -> true);
	}

	/**
	 * A sound the world played at {@code x, y, z}: each audio sensor at work in that world that a
	 * player standing at its block would hear it from (the sound's own range, the game's) hears it:
	 * the sound the game plays, by its id.
	 */
	public static void heard(ServerLevel level, double x, double y, double z, SoundEvent sound, float volume) {
		if (LISTENING.isEmpty()) {
			return;
		}
		double range = sound.getRange(volume);
		long now = level.getGameTime();
		for (var entry : LISTENING.entrySet()) {
			Watch watch = entry.getValue();
			// (one not ticked this tick or the last is out, or its computer stopped powering it)
			if (watch.level != level || now - watch.seen > 1 || !entry.getKey().power().powered()
				|| watch.pos.distToCenterSqr(x, y, z) > range * range) {
				continue;
			}
			Map<String, Object> event = new LinkedHashMap<>();
			event.put("event", SOUND);
			event.put("name", sound.location().toString());
			event.put("at", watch.frame.local(new net.minecraft.world.phys.Vec3(x, y, z)));
			entry.getKey().hear(event);
		}
	}

	/** A level event: the sound players make of it, if it has one ({@link LevelSounds}), heard where it happened. */
	public static void levelEvent(ServerLevel level, int type, BlockPos pos, int data) {
		if (LISTENING.isEmpty()) {
			return;
		}
		double x = pos.getX() + 0.5;
		double y = pos.getY() + 0.5;
		double z = pos.getZ() + 0.5;
		if (type == LevelEvent.PARTICLES_AND_SOUND_DESTROY_BLOCK) {
			BlockState state = Block.stateById(data);
			if (!state.isAir()) {
				SoundType sounds = state.getSoundType();
				heard(level, x, y, z, sounds.getBreakSound(), (sounds.getVolume() + 1) / 2); // (the client's volume)
			}
			return;
		}
		SoundEvent sound = LevelSounds.BY_EVENT.get(type);
		if (sound != null) {
			heard(level, x, y, z, sound, 1);
		}
	}

}
