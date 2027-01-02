package com.payonel.modularcomputers.entity;

import com.payonel.modularcomputers.block.BoardHolder;
import com.payonel.modularcomputers.block.PowerLight;
import com.payonel.modularcomputers.board.BoardAssembly;
import com.payonel.modularcomputers.board.BoardHost;
import com.payonel.modularcomputers.device.RoboticsDevice;
import com.payonel.modularcomputers.device.Terminal;
import com.payonel.modularcomputers.device.TerminalTier;
import com.payonel.modularcomputers.item.ModComponents;
import com.payonel.modularcomputers.item.ModItems;
import com.payonel.modularcomputers.machine.GolemLayout;
import com.payonel.modularcomputers.machine.Machine;
import com.payonel.modularcomputers.machine.Motherboard;
import com.payonel.modularcomputers.menu.CaseMenu;
import com.payonel.modularcomputers.menu.ModMenus;
import com.payonel.modularcomputers.network.HostRef;
import com.payonel.modularcomputers.network.ModNetwork;
import com.payonel.modularcomputers.network.OpenDisplayPayload;
import com.payonel.modularcomputers.network.ScreenRowsPayload;
import com.payonel.modularcomputers.platform.Platform;
import com.payonel.modularcomputers.runtime.Result;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

/**
 * The bot golem (user design, 2026-10-24): a robot a block in size, an iron golem's look, walking
 * as fast as a player walks. It holds a computer's board ({@link BoardAssembly}, as a case does: its
 * parts not soldered, in {@link GolemLayout}'s slots), its face the tier 1 screen in its gold slot,
 * and its robotics device soldered on: the only way it moves. It never acts on its own (no goals:
 * it doesn't wander, look about or flee). A player's hit picks it up: it drops as its item, with its
 * parts; nothing else harms it.
 */
public final class BotGolem extends PathfinderMob implements BoardHolder, MenuProvider {
	/** A player's movement speed (its attribute's base), and how hard its walking key pushes (the game's 0.98). */
	private static final double PLAYER_SPEED = 0.1;
	private static final double PLAYER_INPUT = 0.98;
	/**
	 * Its movement speed, for a player's walking pace: a mob's speed is both its push and its speed
	 * (Mob.setSpeed sets its forward input to it too), so it moves as a player at its square.
	 */
	public static final double WALKING_SPEED = Math.sqrt(PLAYER_SPEED * PLAYER_INPUT);
	/** How far its parts view reaches, in blocks (a container's). */
	private static final double PARTS_REACH = 4.0;

	private static final EntityDataAccessor<Boolean> READY = SynchedEntityData.defineId(BotGolem.class, EntityDataSerializers.BOOLEAN);
	private static final EntityDataAccessor<Boolean> POWERED = SynchedEntityData.defineId(BotGolem.class, EntityDataSerializers.BOOLEAN);
	private static final EntityDataAccessor<Boolean> ABORTED = SynchedEntityData.defineId(BotGolem.class, EntityDataSerializers.BOOLEAN);
	private static final EntityDataAccessor<Boolean> SCREEN = SynchedEntityData.defineId(BotGolem.class, EntityDataSerializers.BOOLEAN);
	/** It stands on its legs (else it's its torso alone: flying on its thrusters, held in a field, or fallen). */
	private static final EntityDataAccessor<Boolean> LEGS = SynchedEntityData.defineId(BotGolem.class, EntityDataSerializers.BOOLEAN);
	/** Its thrusters fire (flying, hovering or landing): beams from its leg sockets, a roar. */
	private static final EntityDataAccessor<Boolean> THRUSTING = SynchedEntityData.defineId(BotGolem.class, EntityDataSerializers.BOOLEAN);
	/** How fast its thrusters fly it, in blocks a tick: 25 a second (clearly faster than its field's 10; a player sprints 5.6). */
	public static final double THRUST_SPEED = 1.25;
	/**
	 * How far above where it lands (its legs, or the ground) a landing slows, in blocks: above it, it
	 * comes down at its flight's speed ({@link #THRUST_SPEED}); within it, at {@link #LANDING_SPEED}.
	 * As a drone's autopilot lands (ArduPilot's LAND_ALT_LOW, PX4's MPC_LAND_ALT1: fast down to a
	 * few metres, then slowly), its few metres a block-high robot's few blocks.
	 */
	public static final double LANDING_SLOWING = 3;
	/** How fast it comes down for its last blocks ({@link #LANDING_SLOWING}), in blocks a tick. */
	public static final double LANDING_SPEED = 0.25;
	/** How far from where it lands it eases down further, in blocks, and its slowest then (a share of its landing speed). */
	public static final double LANDING_EASE = 1;
	public static final double LANDING_SLOWEST = 0.1;
	/** How near a flight's point counts as there, in blocks. */
	private static final double FLOWN = 0.05;
	/** A tick's flight that makes less than this share of its step is blocked (something in the way). */
	private static final double BLOCKED_SHARE = 0.1;
	/** How much of a shove's speed it keeps each tick, hovering: it drifts, and stops. */
	private static final double HOVER_DRAG = 0.6;
	/** A drift slower than this, in blocks a tick, is still. */
	private static final double DRIFT = 0.005;
	/** Its leg sockets, each this far to its side of its middle, in blocks: where its legs' tops are (BotGolemModel's, 2 pixels), and its beams come from. */
	public static final float SOCKET_SIDE = 2 / 16f;
	/** What a tier 1 golem says to a flight on thrusters: it has none (it walks; a field can still carry it). */
	public static final String NO_THRUSTERS = RoboticsDevice.NO_THRUSTERS;
	/** Its beams: red, as its sockets' redstone (scripts/art/bot_golem_textures.py's clamps), and how many motes a socket a tick. */
	private static final int BEAM_COLOR = 0xE8281E;
	private static final float BEAM_SIZE = 0.9f;
	private static final int BEAM_MOTES = 3;
	/** How far under its sockets its sparks start, in blocks (round the beam's middle). */
	private static final double BEAM_SPARKS_DOWN = 0.15;
	private static final String HOVERING_SAVED = "hovering";
	private static final String PATHFINDING_SAVED = "pathfinding";
	/** The sides its extended arms are out on. */
	private static final String ARMS_SAVED = "arms";
	/** Where a field took hold of it, while one holds it (or it's still coming down): a save isn't a let-go. */
	private static final String FROZEN_AT_SAVED = "frozen_at";
	/** Whether it holds its plan in the air (off after a way back it couldn't make). */
	private static final String ORIGINS_SAVED = "origins";
	private static final com.mojang.serialization.Codec<Origin> ORIGIN_CODEC = com.mojang.serialization.codecs.RecordCodecBuilder.create(origin -> origin.group(
		Vec3.CODEC.fieldOf("at").forGetter(Origin::at),
		com.mojang.serialization.Codec.FLOAT.fieldOf("yaw").forGetter(Origin::yaw),
		Vec3.CODEC.optionalFieldOf("plan", Vec3.ZERO).forGetter(Origin::plan),
		com.mojang.serialization.Codec.FLOAT.optionalFieldOf("heading", 0f).forGetter(Origin::heading)
	).apply(origin, Origin::new));
	private static final com.mojang.serialization.Codec<Map<String, Origin>> ORIGINS_CODEC = com.mojang.serialization.Codec.unboundedMap(com.mojang.serialization.Codec.STRING, ORIGIN_CODEC);
	/** Its legs' height, in blocks: three pixels (its model's); without them it's that much shorter. */
	public static final float LEG_HEIGHT = 3 / 16f;
	/** How far from its legs it can attach them, in blocks (their middles). */
	public static final double LEGS_REACH = 3;
	/** How near its legs counts as on them, in blocks. */
	private static final double ON_LEGS = 0.05;
	private static final String LEGS_SAVED = "legs";

	private final BoardAssembly board;
	private final RoboticsDevice robotics = new RoboticsDevice();
	/** Its senses and its hand, in the world. */
	private final GolemHands hands = new GolemHands(this);
	/** Its piston cards' arms, out of the space it stands in; the space and the way it faces are where they came out. */
	private final com.payonel.modularcomputers.block.PistonArms arms = new com.payonel.modularcomputers.block.PistonArms(this::level, this::armsAt, () -> {
	}, this::pulled);
	private BlockPos armsAt;
	private Direction armsFacing;
	/** What its redstone cards put out, in the world where it is. */
	private final GolemRedstone redstone = new GolemRedstone(this);
	/** A walk under way, stepped across the world (null: none, or a pathfinding walk searching): a straight line between each of its points. */
	private GolemStride stride;
	/** Where a walk is going (null: none): its target block's middle. */
	private Vec3 walkTo;
	/**
	 * A walk with pathfinding's line (the user's, 2026-11-14: Bug2's), from where its command started
	 * to its target, drawn once a walk (a detour or a shove doesn't draw it again; a field's carry moves
	 * it): what it walks, and comes back onto past what's in its way (null: none, a walk without pathfinding).
	 */
	private Vec3 lineFrom;
	/** A pathfinding walk's search due (NaN: none): for a way back onto its line farther along it than this, in blocks. */
	private double searchPast = Double.NaN;
	/** Where the way a pathfinding walk's search found ends, as its stride's point (back on its line; 0: no way found, on its line from the start). */
	private int wayEnds;
	/** How far it's walked since it last paid for a block walked, in blocks (less than one). */
	private double walkedOwed;
	/** The elevation its walk is to end at (the block its feet are in). */
	private int goal;
	/** Its heading as its move began: given back as it ends (a pathfinder turns it as it goes). */
	private float heading = Float.NaN;
	/** A flight with pathfinding: its way's points still to fly to, after {@link #flyTo} (null: none). */
	private java.util.ArrayDeque<Vec3> flightPath;
	/** Whether its moves find their way round things (the game's pathfinder) or go straight: off by default, lost when it's picked up. */
	private boolean pathfinding;
	/**
	 * Its origins, a dimension's each (by its id): where its position is measured from there, and the
	 * way it believes south is. Kept through reboots and shoves; lost when it's picked up (an item keeps none).
	 */
	private final Map<String, Origin> origins = new HashMap<>();

	/**
	 * An origin: a block's middle, and its frame, the game's axes as it believes them (x east, y up, z
	 * south; {@code yaw}: the real yaw, a right angle, of what it believes is heading 0, south); and its
	 * plan there, where its last command left it, in that frame ({@code plan}, {@code heading}: a yaw as
	 * it believes it): what its commands are measured from. Its belief is the world's own after a
	 * setPosition with the world's numbers.
	 */
	record Origin(Vec3 at, float yaw, Vec3 plan, float heading) {
		Origin(Vec3 at, float yaw) {
			this(at, yaw, Vec3.ZERO, 0);
		}

		/** A way in its frame, as the world's (its yaw a right angle: exact however far). */
		Vec3 inWorld(Vec3 own) {
			double sin = Math.rint(Math.sin(Math.toRadians(yaw)));
			double cos = Math.rint(Math.cos(Math.toRadians(yaw)));
			return new Vec3(own.x * cos - own.z * sin, own.y, own.x * sin + own.z * cos);
		}

		/** One of the world's, in its frame. */
		Vec3 inOwn(Vec3 world) {
			double sin = Math.rint(Math.sin(Math.toRadians(yaw)));
			double cos = Math.rint(Math.cos(Math.toRadians(yaw)));
			return new Vec3(world.x * cos + world.z * sin, world.y, world.z * cos - world.x * sin);
		}

		Origin planned(Vec3 plan, float heading) {
			return new Origin(at, yaw, plan, heading);
		}

		/** Moved by {@code by} (a field carried it: its frame went with it), its plan with it. */
		Origin carried(Vec3 by) {
			return new Origin(at.add(by), yaw, plan, heading);
		}
	}

	/** The heading a turn is going to, in degrees (NaN: none). */
	private float turnTo = Float.NaN;
	/** Its board has been set up in its world (at its first tick there: the plain game has no hook for an entity's arrival). */
	private boolean placed;
	/** The legs it's landing on (null: none). */
	private GolemLegs landing;
	/** Where it's coming down to without its legs (land with force, none there), or null. */
	private Vec3 groundLanding;
	/** A landing with force begun over nothing, down to the world's bottom: its end, blocked by the air below, at its next tick. */
	private boolean groundless;
	/** Where a flight is going (null: none). */
	private Vec3 flyTo;
	/** Its thrusters hold it up (flying, or still: hovering), until it lands or they're let go. */
	private boolean hovering;
	/** Something held it up last tick (its thrusters, a field): when nothing does, legless, it falls and powers off. */
	private boolean airborne;
	/** Where it was, and the way it faced, when its last shove was said (null: none since its last command or stop): a shove is said once, till it's moved or turned again. */
	private Stance shovedTo;
	/** A field holds it, or let it go and it's still coming down onto its feet: its robotics frozen. */
	private boolean frozen;
	/** Where a field took hold of it: what the field's carry moved it by is from here. */
	private Vec3 frozenAt;
	/** How far off its plan counts as off it, in blocks (a shove's, a stop's), and in degrees. */
	private static final double OFF_PLAN = 0.05;
	private static final double OFF_HEADING = 1;
	/** Its thrusters' roar, in a client's world (the client's hook: client.sound.ThrusterRoar). */
	public static java.util.function.Consumer<BotGolem> clientRoar = golem -> {
	};

	/** Its tier: its board's slots, and whether it has thrusters. */
	private final GolemLayout tier;

	public BotGolem(EntityType<? extends PathfinderMob> type, Level level, GolemLayout tier) {
		super(type, level);
		this.tier = tier;
		board = new BoardAssembly(new GolemHost(), tier, TerminalTier.TIER_1);
		robotics.moveWith(new Legs());
		robotics.labelIn(ModComponents.labelIn(this::getCustomName, this::setCustomName)); // (its name: a name tag's, and its item's)
		board.solder(Motherboard.exp(GolemLayout.ROBOTICS_LANE), robotics);
		setPersistenceRequired();
		// Water passes, every other fluid and fire bar it (the user's, 2026-11-14): its flights' way (the
		// game's for fliers) goes through water as through air, never into lava or fire, and beside them
		// as anywhere (what bars it is blocked to its search too: GolemWayfinder.flights).
		for (var open : new net.minecraft.world.level.pathfinder.PathType[] {net.minecraft.world.level.pathfinder.PathType.WATER,
			net.minecraft.world.level.pathfinder.PathType.WATER_BORDER, net.minecraft.world.level.pathfinder.PathType.FIRE_IN_NEIGHBOR}) {
			setPathfindingMalus(open, 0);
		}
		for (var barred : new net.minecraft.world.level.pathfinder.PathType[] {net.minecraft.world.level.pathfinder.PathType.LAVA,
			net.minecraft.world.level.pathfinder.PathType.FIRE}) {
			setPathfindingMalus(barred, -1);
		}
	}

	/** Its tier: its board's slots, and whether it flies on thrusters (tier 2). */
	public GolemLayout tier() {
		return tier;
	}

	/** Why it can't fly on thrusters (a tier 1 has none), or null. */
	private String noThrusters() {
		return tier.thrusters() ? null : NO_THRUSTERS;
	}

	/** Its attributes: a player's walking speed, a pathfinding range for its flights (the game's pathfinder's). */
	public static AttributeSupplier attributes() {
		return PathfinderMob.createMobAttributes()
			.add(Attributes.MOVEMENT_SPEED, WALKING_SPEED)
			.add(Attributes.FOLLOW_RANGE, GolemWayfinder.range()) // (as loaded; each golem's is set again as it searches)
			.build();
	}

	@Override
	protected void defineSynchedData(SynchedEntityData.Builder builder) {
		super.defineSynchedData(builder);
		builder.define(READY, false).define(POWERED, false).define(ABORTED, false).define(SCREEN, false).define(LEGS, true).define(THRUSTING, false);
	}

	/** What the board needs from the golem: where it is, which way it faces, and its entity data. */
	private final class GolemHost implements BoardHost {
		@Override
		public Level level() {
			return BotGolem.this.level();
		}

		@Override
		public BlockPos pos() {
			return blockPosition();
		}

		@Override
		public Direction front() {
			return getDirection();
		}

		/** (An entity is saved with its chunk, whatever changed.) */
		@Override
		public void markChanged() {
		}

		@Override
		public void setChanged() {
		}

		/** Its board's state, to the players who have it near (its parts view's bus panel, its screen). */
		@Override
		public void syncToClients() {
			if (level() instanceof ServerLevel server) {
				var payload = com.payonel.modularcomputers.network.BoardStatePayload.of(HostRef.of(BotGolem.this), board, server.registryAccess());
				for (ServerPlayer player : server.getChunkSource().chunkMap.getPlayers(ChunkPos.containing(blockPosition()), false)) {
					ModNetwork.send(player, payload);
				}
			}
		}

		@Override
		public boolean showPowerState(boolean ready, boolean powered, boolean aborted, boolean screen) {
			if (level().isClientSide()) {
				return false;
			}
			boolean changed = entityData.get(READY) != ready || entityData.get(POWERED) != powered
				|| entityData.get(ABORTED) != aborted || entityData.get(SCREEN) != screen;
			entityData.set(READY, ready);
			entityData.set(POWERED, powered);
			entityData.set(ABORTED, aborted);
			entityData.set(SCREEN, screen);
			if (changed) {
				syncToClients(); // (its board's state with it, as a case's block update carries its block entity)
			}
			return changed;
		}

		/** Its screen's changed rows, to the players who have it near. */
		@Override
		public void syncDisplay(Terminal display) {
			if (level() instanceof ServerLevel server) {
				ScreenRowsPayload payload = ScreenRowsPayload.changes(HostRef.of(BotGolem.this), display);
				if (payload != null) {
					for (ServerPlayer player : server.getChunkSource().chunkMap.getPlayers(ChunkPos.containing(blockPosition()), false)) {
						ModNetwork.send(player, payload);
					}
				}
			}
		}

		@Override
		public void redstoneChanged() {
			redstone.update();
		}

		@Override
		public void bluetoothChanged() {
		}

		@Override
		public boolean stillValid(Player player) {
			return isAlive() && player.isWithinEntityInteractionRange(BotGolem.this, PARTS_REACH);
		}

		@Override
		public BotGolem robot() {
			return BotGolem.this;
		}

		@Override
		public String describe() {
			return "bot golem " + board.boardId() + " at " + blockPosition().toShortString() + " in " + level().dimension().identifier();
		}
	}

	/**
	 * Its legs, as its robotics device drives them: a walk is a path to the point, in its own frame
	 * (forward its heading, right to its right), at a player's walking speed; a turn, its heading
	 * changed a step a tick.
	 */
	private final class Legs implements RoboticsDevice.Body {
		@Override
		public String walk(double forward, double right, double up) {
			if (!legs()) {
				return RoboticsDevice.NO_LEGS;
			}
			if (EnergyField.held(BotGolem.this)) {
				return RoboticsDevice.HELD;
			}
			begin();
			Vec3 plan = planPoint();
			Vec3 start = new Vec3(plan.x, getY(), plan.z); // (from its plan: where it is, even after a stop)
			goal = GolemSteps.elevation(plan.y) + (int) up;
			// Direct (the user's, 2026-11-14): on the line from where its last command left it to its
			// target, without turning; from somewhere else (a shove's, a load's mid-walk), as below.
			walkTo = start.add(inFrame(forward, right, 0));
			Vec3 here = BotGolem.this.position();
			boolean onLine = GolemWayfinder.fromLine(start, walkTo, here) <= OFF_PLAN;
			if (pathfinding) {
				lineFrom = start; // (its line, once: off it, it searches its way back onto it, past where it is)
				if (onLine) {
					wayEnds = 0; // (no way found: its line, all of it)
					stride = new GolemStride(new GolemGround(BotGolem.this, true), List.of(here, walkTo), getY(), goal, true);
				} else {
					searchPast = GolemWayfinder.along(start, walkTo, here);
				}
			} else {
				// (off it, back to where its last command left it first: then its line)
				stride = new GolemStride(new GolemGround(BotGolem.this, true), onLine ? List.of(here, walkTo) : List.of(here, start, walkTo), getY(), goal, false);
			}
			setNoGravity(true); // (it moves itself, step by step)
			return null;
		}

		@Override
		public String walkTo(double x, double y, double z) {
			if (!legs()) {
				return RoboticsDevice.NO_LEGS; // (refused before it turns)
			}
			Vec3 to = fromOrigin(new Vec3(x, y, z));
			Vec3 plan = planPoint();
			face(planYaw()); // (its frame's: its plan's heading)
			Vec3 d = to.subtract(plan);
			double ahead = Math.rint(d.dot(inFrame(1, 0, 0)) * FRAME_GRAIN) / FRAME_GRAIN; // (from where it is: after a stop, between blocks)
			double aside = Math.rint(d.dot(inFrame(0, 1, 0)) * FRAME_GRAIN) / FRAME_GRAIN;
			double rise = GolemSteps.elevation(to.y) - GolemSteps.elevation(plan.y);
			return walk(ahead, aside, rise);
		}

		@Override
		public double toward(int heading) {
			return Mth.wrapDegrees(heading - origin().heading()); // (by its own heading, the user's: a belief)
		}

		@Override
		public String turn(double degrees) {
			hands.stopBreaking();
			endStride();
			turnTo = Mth.wrapDegrees(planYaw() + (float) degrees); // (from its plan's heading)
			return null;
		}

		@Override
		public void stop() {
			// At once, where it is: no centering, no turning back (the user's: forceful); its plan stays.
			hands.stopBreaking();
			endStride();
			heading = Float.NaN;
			setNoGravity(thrusting());
			setDeltaMovement(Vec3.ZERO);
			turnTo = Float.NaN;
			flyTo = null; // (flying or landing: it hovers there)
			flightPath = null;
			landing = null;
			groundLanding = null;
			groundless = false;
		}

		@Override
		public String fly(double forward, double right, double up) {
			if (noThrusters() != null) {
				return noThrusters();
			}
			if (EnergyField.held(BotGolem.this)) {
				return RoboticsDevice.HELD;
			}
			Vec3 plan = planPoint().add(0, LEG_HEIGHT, 0); // (from its plan: its torso's height over its feet's point)
			Vec3 to = plan.add(inFrame(planYaw(), forward, right, up));
			if (noWay(to)) {
				return blockedSoon(to); // (no way there: blocked at once, before it does anything, its legs left on)
			}
			begin();
			takeOff();
			return flyToward(to);
		}

		@Override
		public String flyTo(double x, double y, double z) {
			if (noThrusters() != null) {
				return noThrusters();
			}
			if (EnergyField.held(BotGolem.this)) {
				return RoboticsDevice.HELD;
			}
			Vec3 to = fromOrigin(new Vec3(x, y, z)).add(0, LEG_HEIGHT, 0); // (its torso's height, its feet there)
			if (noWay(to)) {
				return blockedSoon(to); // (no way there: blocked at once, before it does anything, its legs left on)
			}
			begin();
			takeOff();
			return flyToward(to);
		}

		@Override
		public Result position() {
			return Result.ok(BotGolem.this.positionFromOrigin());
		}

		@Override
		public Result planned() {
			return Result.ok(BotGolem.this.plannedFromOrigin());
		}

		@Override
		public Map<String, Object> drift() {
			return BotGolem.this.drift();
		}

		@Override
		public void replan() {
			BotGolem.this.replan();
		}

		@Override
		public void replanHere() {
			if (frozen) {
				return; // (a field holds it: its plan as it was, the carry moving its origin)
			}
			origins.put(dimension(), origin().planned(place(), (float) heading(rightAngle((float) believedHeading()))));
		}

		@Override
		public boolean falling() {
			return BotGolem.this.falling();
		}

		@Override
		public boolean offSpot() {
			return BotGolem.this.offSpot();
		}

		@Override
		public double breaking() {
			return hands.breaking();
		}

		@Override
		public void resumeBreaking(double progress) {
			hands.resumeBreaking(progress);
		}

		@Override
		public boolean frozen() {
			return frozen;
		}

		@Override
		public boolean held() {
			return frozen || EnergyField.held(BotGolem.this); // (the moment a field takes hold, before its tick notices)
		}

		@Override
		public String setPosition(long x, long y, long z, int heading) {
			BotGolem.this.setPosition(x, y, z, heading);
			return null;
		}

		@Override
		public boolean pathfinding() {
			return pathfinding;
		}

		@Override
		public void pathfinding(boolean on) {
			pathfinding = on;
		}

		@Override
		public String land(boolean force) {
			if (noThrusters() != null) {
				return noThrusters();
			}
			if (legs()) {
				return RoboticsDevice.ON_LEGS; // (landed already: done, the user's)
			}
			// A move, so from where its last command left it (the user's): its legs below that spot, within
			// reach to its side, however far down (a landing comes straight down: no limit; a flight's is
			// its own), and it comes to them from wherever it is.
			Vec3 spot = planPoint().add(0, LEG_HEIGHT, 0); // (its torso there, legless)
			net.minecraft.world.phys.AABB under = new net.minecraft.world.phys.AABB(spot.x - LEGS_REACH, level().getMinY(), spot.z - LEGS_REACH,
				spot.x + LEGS_REACH, spot.y + ON_LEGS + 1, spot.z + LEGS_REACH);
			GolemLegs below = level().getEntitiesOfClass(GolemLegs.class, under, GolemLegs::isAlive)
				.stream().filter(legs -> legs.getY() <= spot.y + ON_LEGS && legs.position().subtract(spot).horizontalDistance() <= LEGS_REACH)
				.min(java.util.Comparator.comparingDouble(legs -> legs.position().distanceTo(spot))).orElse(null);
			Vec3 ground = below == null && force ? groundBelow(spot) : null;
			if (below == null && !force) {
				blockedNext = "down"; // (no legs below: blocked, down, by what it found there instead, at once; it goes on hovering)
				blockedNextBlock = foundBelow(spot);
				return null;
			} else if (below == null && ground == null) {
				// (no ground within reach: its landing begins and ends at once, blocked by the air below)
				flyTo = null;
				hovering = true;
				groundless = true;
				return null;
			}
			flyTo = null;
			hovering = true; // (its thrusters bring it down)
			landing = below;
			groundLanding = ground;
			return null;
		}

		@Override
		public void release() {
			flyTo = null;
			landing = null;
			groundLanding = null;
			groundless = false;
			hovering = false;
		}

		@Override
		public boolean hovering() {
			return hovering;
		}

		@Override
		public boolean flying() {
			return BotGolem.this.flying();
		}

		@Override
		public Result scan(String face) {
			return hands.scan(face);
		}

		@Override
		public boolean legs() {
			return BotGolem.this.legs();
		}

		@Override
		public Result held(boolean off) {
			return hands.held(off);
		}

		@Override
		public Result swap() {
			return hands.swap();
		}

		@Override
		public Result use(String face) {
			return hands.use(face);
		}

		@Override
		public Result swing(String face) {
			endStride();
			turnTo = Float.NaN;
			return hands.swing(face);
		}

		@Override
		public Result contents(String face) {
			return hands.contents(face);
		}

		@Override
		public Result store(String face, int count, int to) {
			return hands.store(face, count, to);
		}

		@Override
		public Result take(String face, int slot, int count) {
			return hands.take(face, slot, count);
		}
	}

	/**
	 * Takes what it came by (a broken block's drops, what its hand was given: a filled bucket):
	 * into its storage first (a crafting card's), else its off hand catches it (in the background:
	 * empty, or holding the same), else it stays in the world: what didn't go (in the world).
	 */
	ItemStack catchItem(ItemStack stack) {
		ItemStack left = store(stack);
		if (left.isEmpty()) {
			return left;
		}
		ItemStack off = getOffhandItem();
		if (off.isEmpty()) {
			setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, left.split(Math.min(left.getCount(), left.getMaxStackSize())));
		} else if (ItemStack.isSameItemSameComponents(off, left)) {
			int moving = Math.min(left.getCount(), off.getMaxStackSize() - off.getCount());
			off.grow(moving);
			left.shrink(moving);
		}
		return left;
	}

	/** Takes what its hand was given, as {@link #catchItem}; what it can't hold is dropped at its feet. */
	void keep(ItemStack stack) {
		ItemStack left = catchItem(stack);
		if (!left.isEmpty() && level() instanceof ServerLevel server) {
			spawnAtLocation(server, left);
		}
	}

	/** Puts items into its storage (its crafting cards', in their order): what didn't fit. */
	ItemStack store(ItemStack stack) {
		for (com.payonel.modularcomputers.device.Card card : board.cards()) {
			if (!stack.isEmpty() && card instanceof com.payonel.modularcomputers.device.CraftingCard crafting
				&& crafting.bench() instanceof CraftingBench bench) {
				stack = bench.storeAway(stack);
			}
		}
		return stack;
	}

	/** Whether a crafting card is in it (its parts as the server sent them, on a client): a chest on its back. */
	public boolean hasCraftingCard() {
		return hasCard(com.payonel.modularcomputers.device.CardKind.CRAFTING);
	}

	private boolean hasCard(com.payonel.modularcomputers.device.CardKind kind) {
		for (int lane = 0; lane < CaseMenu.LANES; lane++) {
			if (ModItems.cardKind(board.parts().getItem(CaseMenu.EXP_SLOTS + lane)).orElse(null) == kind) {
				return true;
			}
		}
		return false;
	}

	/** Where its arms are out of: where they came out, or with none out, where it is. */
	private BlockPos armsAt() {
		if (armsAt == null || !arms.any()) {
			armsAt = blockPosition();
			armsFacing = getDirection();
		}
		return armsAt;
	}

	/** An arm coming back by itself pulled {@code blocks} blocks: a sticky piston card's work (which of several, its board pays). */
	private void pulled(int blocks) {
		board.cards().stream().filter(com.payonel.modularcomputers.device.PistonCard.class::isInstance).map(com.payonel.modularcomputers.device.PistonCard.class::cast)
			.filter(card -> com.payonel.modularcomputers.device.PistonCard.sticky(card.kind())).findFirst().ifPresent(card -> card.pulled(blocks));
	}

	/** Its piston cards' arms. */
	public com.payonel.modularcomputers.block.PistonArms arms() {
		return arms;
	}

	/**
	 * Its arms, each tick: an arm is out only while it stays where it pushed from, as a piston's is while the piston's
	 * there. So they come in as it's told to move or turn, as anything else moves it, and with its card gone.
	 */
	private void tickArms() {
		boolean card = hasCard(com.payonel.modularcomputers.device.CardKind.PISTON) || hasCard(com.payonel.modularcomputers.device.CardKind.STICKY_PISTON);
		if (arms.any() && (!card || !frozen && robotics.moving() || !armsAt().equals(blockPosition()) || armsFacing != getDirection())) {
			arms.in();
		}
		if (card) {
			arms.tick();
		}
	}

	/** An arm of its own sliding out of its space doesn't push it, on a player's game either; any other piston does. */
	@Override
	public net.minecraft.world.level.material.PushReaction getPistonPushReaction() {
		for (Direction side : Direction.values()) {
			if (com.payonel.modularcomputers.block.PistonArms.sliding(level(), blockPosition(), side)) {
				return net.minecraft.world.level.material.PushReaction.IGNORE_ENTITY;
			}
		}
		return super.getPistonPushReaction();
	}

	/** Its senses and hand. */
	GolemHands hands() {
		return hands;
	}

	/** It does nothing on its own: no goals. */
	@Override
	protected void registerGoals() {
	}

	@Override
	public boolean removeWhenFarAway(double distance) {
		return false;
	}

	/** It collides with what anything does, but the legs it's landing on: it settles onto them, through their solid shape. */
	@Override
	public boolean canCollideWith(net.minecraft.world.entity.Entity other) {
		return other != landing && super.canCollideWith(other);
	}

	/** It's solid, as a boat is: a player walks into it, not through it (the user's), and can stand on it. */
	@Override
	public boolean canBeCollidedWith(net.minecraft.world.entity.Entity other) {
		return isAlive();
	}

	/*
	 * On its legs it holds its ground (the user's): nothing shoves it, not a player walking into it,
	 * a mob, a blast's knockback; in the air it's pushed as anything is.
	 */
	/**
	 * Whether it stands, which nothing shoves (on the ground, or walking on its legs: its steps hold
	 * it up, off the game's ground; its thrusters off): hovering is flying, even resting on its own
	 * legs where it took off (they're under it, solid, so it's on the ground).
	 */
	boolean standing() {
		return (onGround() || legs() && walking()) && !thrusting();
	}

	@Override
	public boolean isPushable() {
		return !standing() && super.isPushable();
	}

	/** How hard the game's crowding pushes two bodies apart, a tick (its Entity.push's). */
	private static final double CROWDING_PUSH = 0.05;

	/**
	 * The game's crowding between it and another body: standing, nothing moves it; off its legs
	 * (flying, hovering, falling) it's moved, but never moves the other (the user's, 2026-11-18: a
	 * flying bot golem can't shove, period; only walking ones do), so the push is its own half only.
	 */
	@Override
	public void push(net.minecraft.world.entity.Entity other) {
		if (standing() || isPassengerOfSameVehicle(other) || other.noPhysics || noPhysics || isVehicle() || !isPushable()) {
			return;
		}
		double x = other.getX() - getX(), z = other.getZ() - getZ();
		double far = Mth.absMax(x, z);
		if (far >= 0.01) { // (the game's: closer, no push)
			far = Math.sqrt(far);
			double strength = Math.min(1, 1 / far) * CROWDING_PUSH / far;
			push(-x * strength, 0, -z * strength);
		}
	}

	/** Off its legs it pushes nothing of its own crowding either (the game's pushEntities: each near body's push of it). */
	@Override
	protected void doPush(net.minecraft.world.entity.Entity other) {
		if (standing()) {
			super.doPush(other);
		}
	}

	@Override
	public void push(double x, double y, double z) {
		if (!standing()) {
			super.push(x, y, z);
		}
	}

	@Override
	public void knockback(double strength, double x, double z, DamageSource source, float amount, boolean onGround) {
		if (!standing()) {
			super.knockback(strength, x, z, source, amount, onGround);
		}
	}

	@Override
	public void tick() {
		super.tick();
		if (level() instanceof ServerLevel) {
			if (!placed) {
				placed = true;
				board.placed();
			}
			origin(); // (its first tick here, or a dimension it's new to: its origin, where it is)
			stasis();
			if (blockedNext != null && !frozen) {
				String face = blockedNext;
				blockedNext = null;
				robotics.blocked(blockedNextBlock, face);
			}
			tickArms(); // (before it moves: an arm isn't in its own way)
			if (!frozen) {
				move();
			}
			thrust();
			fall();
			shovedOnItsLegs();
			if (!frozen) {
				hands.tick(); // (held, its hand pauses: a break goes on once it's let go)
			}
			redstone.update(); // (it moved, or turned: what its redstone cards put out did too)
			board.tick();
		}
	}

	/**
	 * A field holding it (any field, its own too) freezes its robotics (the user's): what it was doing
	 * pauses (a block it was breaking is left: no tools in a field), and when the field lets go and it's
	 * come down onto its feet, the field's carry moves its origin with it (its robotics never saw the
	 * carry: position reads as before), and its paused moves go on from there.
	 */
	private void stasis() {
		boolean held = EnergyField.held(this);
		if (held && !frozen) {
			frozen = true;
			frozenAt = position();
			setNoGravity(thrusting()); // (a straight walk's steps hold it up: let go, it comes down, and thaws)
			EnergyField holder = EnergyField.fieldOf(this);
			robotics.frozen(holder == null ? "" : holder.getStringUUID()); // (it says what holds it; a swing under way pauses, its break as far as it got: the user's, as a move pauses)
		} else if (!held && frozen && (!legs() || onGround() || thrusting())) {
			frozen = false;
			Vec3 by = position().subtract(frozenAt);
			origins.put(dimension(), origin().carried(by));
			carry(by);
			hands.afterHold(); // (its break goes on, at its face where it's been set down)
			if (stride != null && lineFrom != null && stride.segment() < wayEnds) {
				// (on a way its search found: that way is the world's, round blocks that didn't move, so it isn't
				// carried; it searches again from where it's been set down, back onto its line, carried; no news)
				searchPast = GolemWayfinder.along(lineFrom, walkTo, position());
				stride = null;
				wayEnds = 0;
			} else if (stride != null) {
				// (its walk goes on from where it's been set down, its line and its points carried with it)
				List<Vec3> rest = stride.rest();
				rest.set(0, position());
				wayEnds = Math.max(0, wayEnds - stride.segment()); // (its way's end, counted from where it goes on)
				stride = new GolemStride(new GolemGround(this, true), rest, getY(), goal, lineFrom != null);
			}
			if (walking()) {
				setNoGravity(true); // (its walk goes on, step by step)
			}
			robotics.thawed(); // (it says so, and a command taken while held goes now)
		}
	}

	/**
	 * Falling on its legs, nothing it was asked (a block gone from under it, a trapdoor it opened): a
	 * walk's own steps and drops aren't falls, nor a field's hold, nor one just set down on the ground
	 * settling there (it isn't {@code onGround} till it has moved: gravity's first pull goes nowhere).
	 */
	boolean falling() {
		return legs() && !onGround() && getDeltaMovement().y < -FALL_SPEED && !frozen && !thrusting() && !EnergyField.held(this)
			&& !walking() && landing == null && level().noCollision(this, getBoundingBox().move(0, -HAIR, 0));
	}

	/** Whether a walk is under way (stepping, or searching its way back onto its line). */
	private boolean walking() {
		return stride != null || !Double.isNaN(searchPast);
	}

	/** How fast it must be going down to be falling, in blocks a tick (a golem just placed, its ground not yet found, isn't). */
	private static final double FALL_SPEED = 1e-3;

	/** Its feet's height as a fall began (NaN: not falling). */
	private double fallFrom = Double.NaN;

	/**
	 * Its tick's look at a fall: it says so as the fall begins and once it's down on its legs, the
	 * news ending a wait for it (commands are busy while it falls); where its last command left it
	 * stays (a fall moves it nowhere, only a stop does).
	 */
	/**
	 * Standing idle on its legs, moved off where its last command left it by something it didn't ask
	 * for (a piston: the user's, flight's way on the ground too), it says so and stays where it was
	 * put, as a hovering one does; a fall isn't a shove (its landing's notice says it).
	 */
	private void shovedOnItsLegs() {
		Stance now = stance();
		boolean settled = now.same(stoodAt); // (a shove is judged once it's over: a piston moves it over ticks)
		stoodAt = now;
		if (!settled || !legs() || thrusting() || frozen || !standing() || falling() || !Double.isNaN(fallFrom) || robotics.busy()) {
			return;
		}
		shoved();
	}

	/**
	 * Off where its last command left it, its shove over: it says so, once a shove (the user's: no way
	 * back of its own; a program corrects it, or takes where it is with a stop).
	 */
	private void shoved() {
		Map<String, Object> off = drift();
		if (off != null && !stance().same(shovedTo)) {
			shovedTo = stance();
			robotics.drifted(off);
		}
	}

	/**
	 * Whether it's off where its last command left it, so a positional command could act otherwise
	 * (the user's): its middle out of that block's (half a block either way, up and down too, is on
	 * it: its feet's height, a hovering one's, sits on a block's floor), or facing another right angle.
	 */
	private boolean offSpot() {
		Vec3 plan = planPoint();
		BlockPos spot = BlockPos.containing(plan.x, plan.y + HALF_BLOCK, plan.z);
		BlockPos here = BlockPos.containing(getX(), feet() + HALF_BLOCK, getZ());
		return !spot.equals(here) || Mth.wrapDegrees(rightAngle(getYRot()) - rightAngle(planYaw())) != 0;
	}

	/** Half a block: a spot's middle above its feet. */
	private static final double HALF_BLOCK = 0.5;

	/** Where it stood at its last tick, on its legs, and the way it faced: a shove's over once it stays put. */
	private Stance stoodAt;

	/** A place and the way it faces there (a yaw): a shove may move it, turn it, or both. */
	private record Stance(Vec3 at, float yaw) {
		boolean same(Stance other) {
			return other != null && at.distanceTo(other.at) <= DRIFT && Math.abs(Mth.wrapDegrees(yaw - other.yaw)) <= HAIR;
		}
	}

	private Stance stance() {
		return new Stance(position(), getYRot());
	}

	private void fall() {
		if (falling()) {
			if (Double.isNaN(fallFrom)) {
				fallFrom = feet();
			}
			if (!robotics.fallSaid()) {
				robotics.fallBegins(driftNow(), blockBelow()); // (as it begins: a tier 2 can catch itself; or as a program comes to hear it)
			}
			return;
		}
		if (Double.isNaN(fallFrom) || !standing()) {
			return;
		}
		fallFrom = Double.NaN;
		shovedTo = stance(); // (where it fell to is off its spot, but a fall isn't a shove: its landing says it)
		robotics.fallEnds(driftNow(), blockBelow()); // (where its last command left it stays: a fall moves it nowhere, only a stop does, the user's)
	}

	/** How far it's off where its last command left it now, {x, y, z, heading} in its origin's frame (all 0: there). */
	private Map<String, Object> driftNow() {
		Map<String, Object> off = offPlan();
		return off != null ? off : com.payonel.modularcomputers.device.Buffered.NO_DRIFT;
	}

	/** The block under its feet, as it is (its down face's). */
	private String blockBelow() {
		return blockName(BlockPos.containing(getX(), feet() - HAIR, getZ()));
	}

	/** What its moves under way were going to is moved by {@code by} (its frame was carried). */
	private void carry(Vec3 by) {
		walkTo = walkTo == null ? null : walkTo.add(by);
		lineFrom = lineFrom == null ? null : lineFrom.add(by);
		if (stride != null) {
			stride.carry(by);
		}
		flyTo = flyTo == null ? null : flyTo.add(by);
		if (flightPath != null) {
			java.util.ArrayDeque<Vec3> moved = new java.util.ArrayDeque<>();
			flightPath.forEach(point -> moved.add(point.add(by)));
			flightPath = moved;
		}
	}

	// ---- its position and its moves' frame ---------------------------------------------------------

	/** A heading turned to the nearest right angle. */
	static float rightAngle(float yaw) {
		return Math.round(yaw / 90f) * 90f;
	}

	/** The middle of the block it stands in, at its height. */
	private Vec3 middle() {
		return new Vec3(Math.floor(getX()) + 0.5, getY(), Math.floor(getZ()) + 0.5);
	}

	/** Its feet's height: its torso alone stands its legs' height above them (it took off where they stood). */
	private double feet() {
		return getY() - (legs() ? 0 : LEG_HEIGHT);
	}

	/** This dimension's id: each has its own origin. */
	private String dimension() {
		return level().dimension().identifier().toString();
	}

	/** Its origin here, made now if it has none (its first tick, or a dimension it's new to): where it stands. */
	private Origin origin() {
		Origin origin = origins.get(dimension());
		if (origin == null) {
			setPosition(0, 0, 0, 0);
			origin = origins.get(dimension());
		}
		return origin;
	}

	/**
	 * Says where it is here (moved onto its block's middle, turned to the nearest right angle):
	 * {@code x}, {@code y}, {@code z} blocks from its origin, facing {@code heading} (a yaw, as the
	 * game's: 0 south, 90 west; a right angle), its origin moved and turned to make it so: all 0, its
	 * origin where it is, the way it faces its south.
	 */
	public void setPosition(long x, long y, long z, int heading) {
		Vec3 middle = middle();
		setPos(middle.x, getY(), middle.z);
		face(rightAngle(getYRot()));
		Vec3 at = new Vec3(x, y, z);
		float yaw = Mth.positiveModulo(getYRot() - heading, 360f);
		Origin turned = new Origin(Vec3.ZERO, yaw); // (its frame, to say how far its origin is)
		origins.put(dimension(), new Origin(new Vec3(middle.x, feet(), middle.z).subtract(turned.inWorld(at)), yaw, at, (float) heading(heading)));
	}

	/** A heading as the game's debug screen says one: over -180, to 180 (0 south, 90 west, 180 north, -90 east). */
	private static double heading(double degrees) {
		double wrapped = Mth.wrapDegrees(degrees);
		return wrapped == -180 ? 180 : wrapped;
	}

	/** The way it faces, as it believes it. */
	private double believedHeading() {
		return heading(getYRot() - origin().yaw());
	}

	/** Where it is (its feet), in its origin's frame. */
	private Vec3 place() {
		Origin origin = origin();
		return tidy(origin.inOwn(new Vec3(getX(), feet(), getZ()).subtract(origin.at())));
	}

	/** Its plan's point here (its feet's), in the world. */
	private Vec3 planPoint() {
		return fromOrigin(origin().plan());
	}

	/** Its plan's heading, as a yaw (a right angle). */
	private float planYaw() {
		Origin origin = origin();
		return Mth.wrapDegrees(origin.yaw() + origin.heading()); // (as the game keeps a yaw: -180 to 180)
	}

	/** Its plan, from its origin: {x, y, z, heading} (the robotics device's position). */
	public Map<String, Object> plannedFromOrigin() {
		return said(origin().plan(), heading(origin().heading()));
	}

	/** A place, or how far from one, as a program's told it: {x, y, z, heading}. */
	private static Map<String, Object> said(Vec3 at, double heading) {
		Map<String, Object> place = new LinkedHashMap<>();
		place.put("x", tidy(at.x));
		place.put("y", tidy(at.y));
		place.put("z", tidy(at.z));
		place.put("heading", tidy(heading));
		return place;
	}

	/** Its plan becomes where it is now: a command ended there. */
	void replan() {
		origins.put(dimension(), origin().planned(place(), (float) believedHeading()));
	}

	/** How far it's off its plan, {x, y, z, heading} in the origin's frame, or null when it's on it (or a command runs: it's on its way). */
	Map<String, Object> drift() {
		return robotics.busy() ? null : offPlan();
	}

	/** How far it's off where its last command left it, {x, y, z, heading} in the origin's frame (heading: degrees turned to the right, over -180 to 180), or null when it's there (a command running or not). */
	private Map<String, Object> offPlan() {
		Vec3 off = place().subtract(origin().plan());
		double turned = heading(getYRot() - planYaw());
		if (Math.abs(off.x) <= OFF_PLAN && Math.abs(off.y) <= OFF_PLAN && Math.abs(off.z) <= OFF_PLAN && Math.abs(turned) <= OFF_HEADING) {
			return null;
		}
		return said(off, turned);
	}

	/** Why a step can't be taken: blocked, by the block in the way (air too), met on its own face. */
	private record Stop(String block, String face) {
		void tell(RoboticsDevice robotics) {
			robotics.blocked(block, face);
		}
	}

	/** A step its walk judged: the block at {@code at} in its way, met on its face toward it (its walk's steps are along its own axes). */
	private Stop blockedBy(BlockPos at, Vec3 toward) {
		return new Stop(blockName(at), faceOf(toward));
	}

	/**
	 * A walk that got there at another elevation than asked ({@code off}: how far above it, below if
	 * less than 0): blocked going on, the user's: above, by the block under it ({@code down}); below,
	 * by the air over it it couldn't rise into ({@code up}).
	 */
	private void blockedAtHeight(int off) {
		if (off > 0) {
			robotics.blocked(blockName(BlockPos.containing(getX(), getY() - HAIR, getZ())), "down");
		} else {
			robotics.blocked(blockName(BlockPos.containing(getX(), getY() + getBbHeight() + HAIR, getZ())), "up");
		}
	}

	private String blockName(BlockPos at) {
		return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(level().getBlockState(at).getBlock()).toString();
	}

	/** A move the game's collisions cut short ({@code step}, from {@code from}): the side that met a block, in its own frame, and the block. */
	private void blockedMoving(Vec3 from, Vec3 step) {
		Obstruction met = Obstruction.of(this, step, position().subtract(from));
		robotics.blocked(met.block(), faceOf(Vec3.atLowerCornerOf(met.side().getUnitVec3i())));
	}

	/** The face of its own a direction is nearest: front, back, left, right, up or down. */
	private String faceOf(Vec3 toward) {
		float yaw = getYRot() * Mth.DEG_TO_RAD;
		double forward = toward.dot(new Vec3(-Mth.sin(yaw), 0, Mth.cos(yaw)));
		double right = toward.dot(new Vec3(-Mth.cos(yaw), 0, -Mth.sin(yaw)));
		double up = toward.y;
		if (Math.abs(up) >= Math.abs(forward) && Math.abs(up) >= Math.abs(right)) {
			return up >= 0 ? "up" : "down";
		}
		if (Math.abs(forward) >= Math.abs(right)) {
			return forward >= 0 ? "front" : "back";
		}
		return right >= 0 ? "right" : "left";
	}

	/** Where it is from its origin, in the origin's frame: {x, y, z, heading} (the robotics device's position). */
	public Map<String, Object> positionFromOrigin() {
		return said(place(), believedHeading());
	}

	/** A position's number: whole when it's within a hair of whole (rounding isn't a program's business). */
	private static Object tidy(double value) {
		double whole = Math.rint(value);
		if (Math.abs(value - whole) < HAIR) {
			return (long) whole;
		}
		return value;
	}

	private static Vec3 tidy(Vec3 at) {
		return new Vec3(((Number) tidy(at.x)).doubleValue(), ((Number) tidy(at.y)).doubleValue(), ((Number) tidy(at.z)).doubleValue());
	}

	/** How near a whole number a position's counts as it, in blocks or degrees. */
	private static final double HAIR = 1e-6;

	/** The world's point that's {@code at} in its origin's frame. */
	private Vec3 fromOrigin(Vec3 at) {
		Origin origin = origin();
		return origin.at().add(origin.inWorld(at));
	}

	/** A move begins: what it was doing stops, and it faces the nearest right angle (given back as it ends). */
	private void begin() {
		turnTo = Float.NaN;
		hands.stopBreaking();
		endStride();
		shovedTo = null; // (a command: a shove from here on is a new one)
		face(planYaw()); // (from its plan: its heading too)
		heading = getYRot();
	}

	/** Its heading back as its move began. */
	private void restoreHeading() {
		if (!Float.isNaN(heading)) {
			face(heading);
			heading = Float.NaN;
		}
	}

	/**
	 * A walk's over (arrived or blocked, set down on its floor): its heading back, gravity its own,
	 * and it stands there, on the ground at once (its steps kept it off the game's ground, gravity
	 * off: a tick or two after, it had looked to be falling, a fall said with no drop, and shoved as
	 * nothing standing is), its weight on its floor as the game's gravity puts it.
	 */
	private void endWalk() {
		endStride();
		setNoGravity(thrusting());
		restoreHeading();
		setOnGround(true);
		setDeltaMovement(0, -getGravity(), 0); // (the game's next move meets its floor: on the ground still)
	}

	/** Its walk's way forgotten: its points, its line, a search due. */
	private void endStride() {
		stride = null;
		wayEnds = 0;
		walkTo = null;
		lineFrom = null;
		searchPast = Double.NaN;
	}

	/** A point {@code forward}, {@code right} and {@code up} blocks from it, in its own frame, as a step from where it is. */
	private Vec3 inFrame(double forward, double right, double up) {
		return inFrame(getYRot(), forward, right, up);
	}

	/** As {@link #inFrame(double, double, double)}, its frame facing {@code facing} (its plan's heading, before it turns to it). */
	private Vec3 inFrame(float facing, double forward, double right, double up) {
		float yaw = facing * Mth.DEG_TO_RAD;
		// Minecraft's heading: 0 faces south (+Z), 90 west; to its right is a quarter turn more.
		double x = -Mth.sin(yaw) * forward - Mth.cos(yaw) * right;
		double z = Mth.cos(yaw) * forward - Mth.sin(yaw) * right;
		if (facing == rightAngle(facing)) { // (a right angle: its frame's steps whole, as its walks are)
			x = Math.rint(x * FRAME_GRAIN) / FRAME_GRAIN;
			z = Math.rint(z * FRAME_GRAIN) / FRAME_GRAIN;
		}
		return new Vec3(x, up, z);
	}

	/** How finely a right-angled frame's steps are kept: a sine's last bits dropped. */
	private static final double FRAME_GRAIN = 1e6;

	/** Its thrusters take over: its legs, if it stands on them, left standing where it is, its torso where it was. */
	private void takeOff() {
		hands.stopBreaking();
		endStride();
		turnTo = Float.NaN;
		landing = null;
		groundLanding = null;
		groundless = false;
		fallFrom = Double.NaN; // (caught mid-fall: no landing to say)
		robotics.caught();
		if (legs() && level() instanceof ServerLevel server) {
			GolemLegs legs = ModEntities.GOLEM_LEGS.create(server, net.minecraft.world.entity.EntitySpawnReason.TRIGGERED);
			legs.snapTo(getX(), getY(), getZ(), getYRot(), 0);
			legs(false);
			setPos(getX(), getY() + LEG_HEIGHT, getZ()); // (its torso where it was, its legs below it)
			server.addFreshEntity(legs);
		}
		hovering = true;
		thrusters(true);
	}

	/**
	 * Its thrusters, a tick of them: firing while it flies, hovers or lands (their cost, their beams),
	 * a flight's step (straight, never through blocks), a landing's, or a hover's drift (a shove dies
	 * away). Legless, with nothing holding it up (its thrusters let go, a field's gone), it falls over,
	 * and powers off.
	 */
	private void thrust() {
		boolean firing = hovering;
		thrusters(firing);
		if (firing) {
			robotics.thrusted();
			beams();
			if (frozen) {
				// (a field holds it: its flight pauses)
			} else if (landing != null) {
				landStep();
			} else if (groundLanding != null) {
				groundStep();
			} else if (groundless) {
				groundless = false;
				robotics.blocked(blockName(BlockPos.containing(getX(), getY() - HAIR, getZ())), "down");
				robotics.hovering();
			} else if (flyTo != null) {
				flyStep();
			} else {
				Vec3 drift = getDeltaMovement(); // (a shove's: the game doesn't move a mob held up so)
				if (drift.lengthSqr() > DRIFT * DRIFT) {
					move(net.minecraft.world.entity.MoverType.SELF, drift);
				}
				setDeltaMovement(drift.lengthSqr() > DRIFT * DRIFT ? drift.scale(HOVER_DRAG) : Vec3.ZERO);
				if (drift.lengthSqr() <= DRIFT * DRIFT && !robotics.busy()) {
					shoved(); // (a shove over: it says so, and stays where it was put)
				}
			}
		}
		boolean up = entityData.get(THRUSTING) || EnergyField.held(this);
		if (airborne && !up && !legs() && machine().isPowered()) {
			machine().pressPower(); // nothing holding it up: it falls over, and powers off
		}
		airborne = up;
	}

	/** Its thrusters on or off: its synced flag (its beams, its roar), gravity, and their ignition's sound. */
	private void thrusters(boolean firing) {
		if (firing == entityData.get(THRUSTING)) {
			return;
		}
		entityData.set(THRUSTING, firing);
		setNoGravity(firing);
		if (firing) {
			level().playSound(null, getX(), getY(), getZ(), com.payonel.modularcomputers.sound.ModSounds.THRUSTER_ON, net.minecraft.sounds.SoundSource.NEUTRAL, 1, 1);
		}
	}

	/** Starts flying to a point: straight, or with pathfinding by the game's way for fliers (a bee's), round what's in the way; null, or why not. */
	/** Whether a flight to {@code to} has no way there (with pathfinding: the game's for fliers finds none). */
	private boolean noWay(Vec3 to) {
		if (!pathfinding) {
			return false;
		}
		Path path = flightNavigation().createPath(BlockPos.containing(to), 0);
		return path == null || !path.canReach();
	}

	/**
	 * The game's navigation for fliers, searching as far as the pathfinding range (the setting's, as a
	 * walk's legs: its follow range), all at once: a flight's way is found whole or not at all.
	 */
	private net.minecraft.world.entity.ai.navigation.FlyingPathNavigation flightNavigation() {
		getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(GolemWayfinder.range());
		return new net.minecraft.world.entity.ai.navigation.FlyingPathNavigation(this, level()) {
			@Override
			protected net.minecraft.world.level.pathfinder.PathFinder createPathFinder(int nodes) {
				// (the game's for fliers, but what bars its moves is no way: its flight never meets one on it)
				return GolemWayfinder.flights(nodes, BotGolem.this.level(), evaluator -> nodeEvaluator = evaluator);
			}
		};
	}

	/**
	 * A move with no way there (pathfinding finds none): it starts, and at its next tick ends
	 * blocked (the user's: one word for every way a move can't go), no one block to name, met on its
	 * face toward where it was going; null, its command started.
	 */
	private String blockedSoon(Vec3 toward) {
		blockedNext = faceOf(toward.subtract(position()));
		blockedNextBlock = "";
		return null;
	}

	/** A move's end due, blocked, at its next tick: the face (null: none due), and the block (its id; "": none to name). */
	private String blockedNext;
	private String blockedNextBlock = "";

	/** What's below {@code torso} where its legs should be: the block it would land on, or air with nothing down to the world's bottom. */
	private String foundBelow(Vec3 torso) {
		Vec3 ground = groundBelow(torso);
		return ground == null ? blockName(BlockPos.containing(torso.x, torso.y - getBbHeight(), torso.z))
			: blockName(BlockPos.containing(ground.x, ground.y - HAIR, ground.z));
	}

	private String flyToward(Vec3 to) {
		flightPath = null;
		if (pathfinding) {
			Path path = flightNavigation().createPath(BlockPos.containing(to), 0);
			if (path == null || !path.canReach()) {
				return blockedSoon(to);
			}
			flightPath = new java.util.ArrayDeque<>();
			for (int i = 1; i < path.getNodeCount(); i++) {
				var node = path.getNode(i);
				flightPath.add(new Vec3(node.x + 0.5, node.y + LEG_HEIGHT, node.z + 0.5));
			}
			flightPath.add(to); // (and its point, exactly)
			flyTo = flightPath.poll();
			return null;
		}
		flyTo = to;
		return null;
	}

	/** A tick's flight toward its point: there, it hovers (arrived); held back, it hovers (blocked). */
	private void flyStep() {
		Vec3 left = flyTo.subtract(position());
		if (left.length() <= FLOWN) {
			setPos(flyTo);
			if (flightPath != null && !flightPath.isEmpty()) {
				flyTo = flightPath.poll(); // (the next of its way's points)
				return;
			}
			flyTo = null;
			flightPath = null;
			restoreHeading();
			robotics.arrived();
			robotics.hovering();
			return;
		}
		Vec3 step = left.length() > THRUST_SPEED ? left.normalize().scale(THRUST_SPEED) : left;
		Vec3 from = position();
		Barred barred = barredOn(step);
		Vec3 go = barred != null ? barred.short_() : step;
		Bumped bumped = bumpedOn(go); // (what's in its way stops it: flying, it can't shove, the user's)
		move(net.minecraft.world.entity.MoverType.SELF, bumped != null ? bumped.short_() : go);
		setDeltaMovement(Vec3.ZERO);
		if (bumped != null) {
			flyTo = null;
			flightPath = null;
			restoreHeading();
			robotics.blocked(GolemShove.name(bumped.thing()), faceOf(bumped.side())); // (a pig as a standing golem: by its type)
			robotics.hovering();
		} else if (barred != null) {
			flyTo = null;
			flightPath = null;
			restoreHeading();
			robotics.blocked(blockName(barred.block()), faceOf(step)); // (into fire, or a fluid not water: never)
			robotics.hovering();
		} else if (position().distanceTo(from) < step.length() * BLOCKED_SHARE) {
			flyTo = null;
			flightPath = null;
			restoreHeading();
			blockedMoving(from, step);
			robotics.hovering();
		}
	}

	/** A move's way barred: the block that bars it (fire, a fluid not water), and as much of the move as goes before its body meets it. */
	private record Barred(BlockPos block, Vec3 short_) {
	}

	/** How far a move's barred check goes at a time along it, in blocks: finer than its body, so no block it passes is missed. */
	private static final double BARRED_GRAIN = 0.25;

	/** A move's way into a thing on its thrusters: the thing, the side of its body that met it (a world direction), and as much of the move as goes before. */
	private record Bumped(net.minecraft.world.entity.Entity thing, Vec3 side, Vec3 short_) {
	}

	/**
	 * A move {@code step} from where it is on its thrusters (a flight's, a landing's), the space its
	 * body goes into looked at as it goes, a part at a time: the first thing there, pushable or not,
	 * or null. On its thrusters it shoves nothing (the user's, 2026-11-18: a flying bot can't shove,
	 * it needs legs; only a walk does, {@link GolemShove#clear}), so whatever's there stops it. Its
	 * own legs it's landing on aren't in its way ({@link #canCollideWith}).
	 */
	private Bumped bumpedOn(Vec3 step) {
		net.minecraft.world.phys.AABB box = getBoundingBox();
		int parts = Math.max(1, (int) Math.ceil(step.length() / BARRED_GRAIN));
		for (int part = 1; part <= parts; part++) {
			net.minecraft.world.phys.AABB moved = box.move(step.scale(part / (double) parts));
			var met = GolemShove.met(this, moved, step);
			if (met != null) {
				return new Bumped(met, GolemShove.side(moved, met), step.scale((part - 1) / (double) parts));
			}
		}
		return null;
	}

	/**
	 * Whether a move {@code step} from where it is (a flight's, a landing's) takes its body into a block
	 * that bars every move of its (the user's, 2026-11-14: fire, a fluid not water), as its walks
	 * judge one: the first such block, and how far it goes before; null, none.
	 */
	private Barred barredOn(Vec3 step) {
		net.minecraft.world.phys.AABB box = getBoundingBox();
		int parts = Math.max(1, (int) Math.ceil(step.length() / BARRED_GRAIN));
		for (int part = 1; part <= parts; part++) {
			net.minecraft.world.phys.AABB moved = box.move(step.scale(part / (double) parts)).deflate(HAIR);
			for (BlockPos at : BlockPos.betweenClosed(BlockPos.containing(moved.minX, moved.minY, moved.minZ), BlockPos.containing(moved.maxX, moved.maxY, moved.maxZ))) {
				if (!box.intersects(new net.minecraft.world.phys.AABB(at)) && level().isLoaded(at) && GolemGround.bars(level().getBlockState(at))) {
					return new Barred(at.immutable(), step.scale((part - 1) / (double) parts));
				}
			}
		}
		return null;
	}

	/** A tick's landing: down to its legs (straight onto them once close: they'd stop a collision), and on, its legs gone into it. */
	/**
	 * A tick of a landing without its legs (land with force): straight down, fast then slowing over
	 * its last blocks ({@link #landingStep}), onto what's beneath it; there its thrusters stop, and it
	 * rests on the ground, legless, still running (not a crash: nothing let go of it). A thing in its
	 * way (a creature on the ground there) stops it, blocked, and it hovers: it can't shove.
	 */
	private void groundStep() {
		Vec3 left = groundLanding.subtract(position());
		if (left.length() > ON_LEGS) {
			Vec3 step = landingStep(left);
			Vec3 from = position();
			Barred barred = barredOn(step);
			if (barred != null) {
				move(net.minecraft.world.entity.MoverType.SELF, barred.short_());
				setDeltaMovement(Vec3.ZERO);
				groundLanding = null;
				robotics.blocked(blockName(barred.block()), "down"); // (never down into fire, or a fluid not water: it goes on hovering)
				robotics.hovering();
				return;
			}
			Bumped bumped = bumpedOn(step);
			if (bumped != null) {
				move(net.minecraft.world.entity.MoverType.SELF, bumped.short_());
				setDeltaMovement(Vec3.ZERO);
				groundLanding = null;
				robotics.blocked(GolemShove.name(bumped.thing()), faceOf(bumped.side())); // (on a pig as on a standing golem: by its type; it goes on hovering)
				robotics.hovering();
				return;
			}
			move(net.minecraft.world.entity.MoverType.SELF, step);
			setDeltaMovement(Vec3.ZERO);
			if (position().distanceTo(from) >= step.length() * BLOCKED_SHARE) {
				return; // (still coming down; something under it sooner, it's down on that)
			}
		} else {
			setPos(groundLanding);
		}
		groundLanding = null;
		hovering = false;
		thrusters(false);
		airborne = false; // (down by its own landing: nothing let go of it)
		robotics.landed();
	}

	/**
	 * A tick's step of a landing, {@code left} the way to where it lands: at its flight's speed till
	 * it's {@link #LANDING_SLOWING} above it (never past that, so its last blocks are all slow), then
	 * at its landing speed, easing over its last {@link #LANDING_EASE} (the user's, as a drone lands).
	 */
	private static Vec3 landingStep(Vec3 left) {
		double length = left.length();
		double speed = length > LANDING_SLOWING ? Math.min(THRUST_SPEED, length - LANDING_SLOWING)
			: LANDING_SPEED * Math.max(LANDING_SLOWEST, Math.min(1, length / LANDING_EASE));
		return left.scale(Math.min(1, speed / length));
	}

	/** Where its torso comes down to straight below it, on what it would rest on, however far down (null: nothing, down to the world's bottom). */
	private Vec3 groundBelow(Vec3 torso) {
		BlockPos at = BlockPos.containing(torso);
		for (BlockPos pos = at; pos.getY() >= level().getMinY(); pos = pos.below()) { // (the user's: however far down; none only over a hole through the world)
			var shape = level().getBlockState(pos).getCollisionShape(level(), pos, net.minecraft.world.phys.shapes.CollisionContext.of(this));
			if (!shape.isEmpty()) {
				double top = pos.getY() + shape.max(Direction.Axis.Y);
				if (top <= torso.y + HAIR) {
					return new Vec3(torso.x, top, torso.z);
				}
			}
		}
		return null;
	}

	private void landStep() {
		if (!landing.isAlive()) {
			landing = null;
			robotics.blocked(foundBelow(position()), "down"); // (its legs went as it came down: what's there instead)
			robotics.hovering();
			return;
		}
		Vec3 left = landing.position().subtract(position());
		if (left.length() > ON_LEGS) {
			// Fast, then slowing over its last blocks, settling onto its legs (the user's), as a drone lands.
			Vec3 step = landingStep(left);
			// With the world's collisions all the way down, never through blocks (the user's): its own legs, the
			// ones it lands on, are all it passes (canCollideWith), to settle onto them.
			Vec3 from = position();
			Barred barred = barredOn(step);
			if (barred != null) {
				move(net.minecraft.world.entity.MoverType.SELF, barred.short_());
				setDeltaMovement(Vec3.ZERO);
				landing = null;
				robotics.blocked(blockName(barred.block()), "down"); // (never down into fire, or a fluid not water: it goes on hovering)
				robotics.hovering();
				return;
			}
			Bumped bumped = bumpedOn(step); // (a thing on its way down, on its legs too, stops it: it can't shove)
			if (bumped != null) {
				move(net.minecraft.world.entity.MoverType.SELF, bumped.short_());
				setDeltaMovement(Vec3.ZERO);
				landing = null;
				robotics.blocked(GolemShove.name(bumped.thing()), faceOf(bumped.side()));
				robotics.hovering();
				return;
			}
			move(net.minecraft.world.entity.MoverType.SELF, step);
			if (position().distanceTo(from) < step.length() * BLOCKED_SHARE) {
				landing = null;
				blockedMoving(from, step);
				robotics.hovering();
			}
			setDeltaMovement(Vec3.ZERO);
			return;
		}
		setPos(landing.position()); // (facing as it was: a program's frame stays where it was)
		landing.discard();
		landing = null;
		hovering = false;
		thrusters(false);
		airborne = false;
		legs(true);
		robotics.landed();
	}

	/** Its beams, a tick of them: red motes streaming down from both leg sockets. */
	private void beams() {
		if (!(level() instanceof ServerLevel server)) {
			return;
		}
		float yaw = getYRot() * Mth.DEG_TO_RAD;
		double sideX = -Mth.cos(yaw) * SOCKET_SIDE;
		double sideZ = -Mth.sin(yaw) * SOCKET_SIDE;
		var mote = new net.minecraft.core.particles.DustParticleOptions(BEAM_COLOR, BEAM_SIZE);
		for (int side = -1; side <= 1; side += 2) {
			server.sendParticles(mote, getX() + side * sideX, getY() - BEAM_SPARKS_DOWN, getZ() + side * sideZ, BEAM_MOTES, 0.02, 0.08, 0.02, 0);
		}
	}

	/** Whether its thrusters fire. */
	public boolean thrusting() {
		return entityData.get(THRUSTING);
	}

	/** Whether it's flying: on its thrusters (a field holding it isn't flying). Chickens and cows fear it then. */
	public boolean flying() {
		return thrusting();
	}

	/** Whether it stands on its legs. */
	public boolean legs() {
		return entityData.get(LEGS);
	}

	/** Puts its legs on, or takes them off (it's its torso alone then: shorter). */
	public void legs(boolean on) {
		entityData.set(LEGS, on);
		refreshDimensions();
	}

	/** Without legs it's shorter by them. */
	@Override
	protected net.minecraft.world.entity.EntityDimensions getDefaultDimensions(net.minecraft.world.entity.Pose pose) {
		var size = super.getDefaultDimensions(pose);
		return entityData.get(LEGS) ? size : size.scale(1, (size.height() - LEG_HEIGHT) / size.height());
	}

	@Override
	public void onSyncedDataUpdated(EntityDataAccessor<?> accessor) {
		super.onSyncedDataUpdated(accessor);
		if (LEGS.equals(accessor)) {
			refreshDimensions();
		}
		if (THRUSTING.equals(accessor) && level().isClientSide() && thrusting()) {
			clientRoar.accept(this); // (its roar, for as long as they fire)
		}
	}

	/** Without legs it presses no pressure plates and trips no tripwires (nothing stands on them). */
	@Override
	public boolean isIgnoringBlockTriggers() {
		return !legs();
	}

	/** Its walk or turn under way, a tick of it: what it walked paid, and how it ended told. */
	private void move() {
		if (walking()) {
			walk();
		}
		if (!Float.isNaN(turnTo)) {
			float left = Mth.wrapDegrees(turnTo - getYRot());
			float turning = (float) com.payonel.modularcomputers.config.ModConfig.turnSpeed(); // (the setting, as loaded: a reload reaches a turn under way)
			float step = Mth.clamp(left, -turning, turning);
			face(getYRot() + step);
			if (Math.abs(left) <= turning) {
				face(turnTo);
				turnTo = Float.NaN;
				robotics.turned();
			}
		}
	}

	/** How fast it steps, in blocks a tick: a player's walking pace (4.317 blocks a second). */
	private static final double STEP_SPEED = 4.317 / 20;
	/** A jump's share of a block walked (its feet rise a block in the time it walks that: it goes on once up); a drop's of its drops (three blocks down in the time it walks that). */
	private static final double JUMP_SHARE = 0.4;
	private static final double DROP_SHARE = 0.5;
	/** How fast its feet rise onto a step up, and come down a drop, in blocks a tick. */
	private static final double RISE_SPEED = STEP_SPEED / JUMP_SHARE;
	private static final double DROP_SPEED = STEP_SPEED * GolemSteps.MAX_DROP / DROP_SHARE;

	/**
	 * A walk, a tick of it: its stride stepped on (its feet rising onto a step before it goes on, and
	 * coming down a drop as it goes), and how it ended told. With pathfinding, what stops it is gone
	 * round: it searches from where it is, at once, for its way back onto its line.
	 */
	private void walk() {
		if (!Double.isNaN(searchPast) && !search()) {
			return; // (no way back onto its line: blocked)
		}
		if (stride == null) {
			return;
		}
		double support = stride.support();
		if (getY() < support - HAIR) {
			setPos(getX(), Math.min(support, getY() + RISE_SPEED), getZ()); // (up onto its step first)
			setDeltaMovement(Vec3.ZERO);
			return;
		}
		double went = stride.advance(new GolemGround(this, true), STEP_SPEED);
		double feet = getY() > stride.support() ? Math.max(stride.support(), getY() - DROP_SPEED) : getY();
		setPos(stride.x(), feet, stride.z());
		setDeltaMovement(Vec3.ZERO);
		calculateEntityAnimation(false); // (its legs swing as it goes)
		walkedOwed += went;
		if (walkedOwed >= 1) {
			robotics.walked(Math.floor(walkedOwed)); // (its cost a block walked, paid as each is)
			walkedOwed -= Math.floor(walkedOwed);
		}
		GolemStride.Stop stop = stride.stopped();
		if (stop != null) {
			Vec3 stand = stride.stand();
			if (lineFrom != null) {
				// (pathfinding: back onto its line past what stopped it, and past where it's come to)
				if (stride.segment() < wayEnds) {
					// (on the way its search found, it met what that way didn't expect: it says so, and searches again)
					robotics.blockedOnItsWay(stopName(stop), faceOf(stop.side()), positionFromOrigin());
				}
				searchPast = Math.max(GolemWayfinder.along(lineFrom, walkTo, stand), GolemWayfinder.along(lineFrom, walkTo, new Vec3(stop.x() + 0.5, 0, stop.z() + 0.5)));
				search();
				return;
			}
			String block = stopName(stop);
			setPos(stand.x, stand.y, stand.z); // (the last block's middle it reached)
			endWalk();
			robotics.blocked(block, faceOf(stop.side()));
			return;
		}
		if (stride.done() && Math.abs(getY() - stride.support()) < HAIR) {
			setPos(walkTo.x, stride.support(), walkTo.z); // (onto its block's middle, exactly)
			int off = GolemSteps.elevation(getY()) - goal;
			endWalk();
			if (off == 0) {
				robotics.arrived();
			} else {
				blockedAtHeight(off);
			}
		}
	}

	/** What stopped a walk: the thing in its way it couldn't push out of it (its type's id), else the block. */
	private String stopName(GolemStride.Stop stop) {
		return stop.thing() != null ? stop.thing() : blockName(stop.block());
	}

	/**
	 * A pathfinding walk's search, all at once, from where it stands (the last block's middle it
	 * reached) for its way back onto its line past where it must come back ({@link #searchPast}): its
	 * stride to there, then on to its target; true, or, finding none, blocked (no one block to name,
	 * its face toward its target), on the last block's middle it reached.
	 */
	private boolean search() {
		double past = searchPast;
		searchPast = Double.NaN;
		Vec3 here = position();
		Vec3 stand = stride != null ? stride.stand() : here;
		Vec3 from = new Vec3(Math.floor(stand.x) + 0.5, stride != null ? stand.y : getY(), Math.floor(stand.z) + 0.5);
		GolemWayfinder.Way way = GolemWayfinder.search(this, from, lineFrom, walkTo, past);
		if (way.points() == null) {
			setPos(stand.x, stand.y, stand.z);
			String face = faceOf(walkTo.subtract(position()).multiply(1, 0, 1)); // (across: its target's way, whatever its height)
			endWalk();
			robotics.blocked("", face);
			return false;
		}
		List<Vec3> points = new ArrayList<>();
		points.add(here);
		points.addAll(way.points());
		wayEnds = points.size() - 1; // (its way's end: back on its line; on from there to its target)
		points.add(walkTo);
		stride = new GolemStride(new GolemGround(this, true), points, getY(), goal, true);
		return true;
	}

	/** Faces {@code yaw}, all of it: its body, its head. */
	private void face(float yaw) {
		setYRot(yaw);
		yBodyRot = yaw;
		yHeadRot = yaw;
	}

	@Override
	public BoardAssembly board() {
		return board;
	}

	/** Its robotics device. */
	public RoboticsDevice robotics() {
		return robotics;
	}

	public Machine machine() {
		return board.machine();
	}

	@Override
	public Terminal terminal() {
		return board.terminal();
	}

	/** Its face shows a screen: one in its gold slot (as its entity data says, on clients too). */
	@Override
	public boolean showsScreen() {
		return entityData.get(SCREEN);
	}

	@Override
	public PowerLight powerLight() {
		return new PowerLight(entityData.get(READY), entityData.get(POWERED), entityData.get(ABORTED));
	}

	@Override
	public OpenDisplayPayload openDisplayPayload() {
		HostRef here = HostRef.of(this);
		return new OpenDisplayPayload(here, terminal().buffer().resolution(), Optional.of(here), true);
	}

	@Override
	public void openParts(ServerPlayer player) {
		Platform.INSTANCE.openMenu(player, this, HostRef.of(this));
	}

	@Override
	public Optional<Machine.PowerPress> pressPowerButton() {
		return Optional.of(board.pressPower());
	}

	@Override
	public AbstractContainerMenu createMenu(int id, Inventory inventory, Player player) {
		return new CaseMenu(ModMenus.golem(tier), id, inventory, board.parts(), board.powerData(), blockPosition(), HostRef.of(this),
			board.parts()::stillValid, tier, new HandSlot());
	}

	/** Its hands as a container of two slots, for its parts view: its main hand and its off hand, read and written there. */
	private final class HandSlot implements net.minecraft.world.Container {
		private static final net.minecraft.world.entity.EquipmentSlot[] HANDS = {net.minecraft.world.entity.EquipmentSlot.MAINHAND,
			net.minecraft.world.entity.EquipmentSlot.OFFHAND};

		@Override
		public int getContainerSize() {
			return HANDS.length;
		}

		@Override
		public boolean isEmpty() {
			return getMainHandItem().isEmpty() && getOffhandItem().isEmpty();
		}

		@Override
		public ItemStack getItem(int slot) {
			return getItemBySlot(HANDS[slot]);
		}

		@Override
		public ItemStack removeItem(int slot, int count) {
			ItemStack taken = getItem(slot).split(count);
			setChanged();
			return taken;
		}

		@Override
		public ItemStack removeItemNoUpdate(int slot) {
			ItemStack taken = getItem(slot);
			setItemSlot(HANDS[slot], ItemStack.EMPTY);
			return taken;
		}

		@Override
		public void setItem(int slot, ItemStack stack) {
			setItemSlot(HANDS[slot], stack);
		}

		@Override
		public void setChanged() {
			for (var hand : HANDS) {
				setItemSlot(hand, getItemBySlot(hand)); // (an emptied stack goes)
			}
		}

		@Override
		public boolean stillValid(Player player) {
			return board.parts().stillValid(player);
		}

		@Override
		public void clearContent() {
			setItem(0, ItemStack.EMPTY);
			setItem(1, ItemStack.EMPTY);
		}
	}

	@Override
	public Component getDisplayName() {
		return getName();
	}

	/** Right-click: its screen, when its face has one; else (or crouching) its parts. */
	@Override
	protected InteractionResult mobInteract(Player player, InteractionHand hand) {
		if (player instanceof ServerPlayer server) {
			if (!player.isSecondaryUseActive() && showsScreen()) {
				ModNetwork.send(server, openDisplayPayload());
			} else {
				openParts(server);
			}
		}
		return InteractionResult.SUCCESS;
	}

	/**
	 * No fluid moves it (the user's, 2026-11-13): it neither floats nor swims, sinking through water
	 * as through air, walking the bottom, its tools as on land; no current pushes it. (Its moves pass
	 * water and are barred by every other fluid, the user's, 2026-11-14: GolemGround.bars.)
	 */
	@Override
	public boolean isAffectedByFluids() {
		return false;
	}

	@Override
	public boolean isPushedByFluid() {
		return false;
	}

	/** It has no air to run out of under water. */
	@Override
	public boolean canBreatheUnderwater() {
		return true;
	}

	/** A player's hit picks it up (its item, its parts in it); nothing else harms it, but the world's end. */
	@Override
	public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
		if (source.getEntity() instanceof Player) {
			spawnAtLocation(level, asItem());
			discard();
			return true;
		}
		if (source.is(net.minecraft.tags.DamageTypeTags.BYPASSES_INVULNERABILITY)) {
			return super.hurtServer(level, source, amount);
		}
		return false;
	}

	/** It as its item: its parts, its board's id, its bus order and its power's sensitivity with it, as a case keeps them when broken. */
	public ItemStack asItem() {
		ItemStack item = new ItemStack(tier == GolemLayout.TIER_1 ? ModItems.TIER1_BOT_GOLEM : legs() ? ModItems.TIER2_BOT_GOLEM : ModItems.TIER2_BOT_GOLEM_TORSO);
		List<ItemStack> parts = new ArrayList<>();
		for (int slot = 0; slot < board.parts().getContainerSize(); slot++) {
			parts.add(board.parts().getItem(slot).copy());
		}
		if (parts.stream().anyMatch(stack -> !stack.isEmpty())) {
			item.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(parts));
		}
		item.set(ModComponents.SERIAL, board.boardId());
		item.set(ModComponents.BUS_ORDER, ModComponents.SavedBusOrder.of(board.busOrder()));
		if (!getMainHandItem().isEmpty() || !getOffhandItem().isEmpty()) {
			item.set(ModComponents.HANDS, ItemContainerContents.fromItems(List.of(getMainHandItem().copy(), getOffhandItem().copy())));
		}
		item.set(DataComponents.CUSTOM_NAME, getCustomName());
		if (board.machine().board().power().kept() != null) {
			item.set(ModComponents.POWER_SENSITIVITY, board.machine().board().power().kept());
		}
		return item;
	}

	/** Takes what its item kept ({@link #asItem}). */
	public void fromItem(ItemStack item) {
		java.util.UUID id = item.get(ModComponents.SERIAL);
		if (id != null) {
			board.restoreBoardId(id);
		}
		ModComponents.SavedBusOrder order = item.get(ModComponents.BUS_ORDER);
		if (order != null) {
			board.busOrder().restore(order.external(), order.disconnected());
		}
		NonNullList<ItemStack> parts = NonNullList.withSize(CaseMenu.PART_SLOTS, ItemStack.EMPTY);
		item.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).copyInto(parts);
		board.restoreParts(parts);
		NonNullList<ItemStack> hands = NonNullList.withSize(ModComponents.HAND_SLOTS, ItemStack.EMPTY);
		item.getOrDefault(ModComponents.HANDS, ItemContainerContents.EMPTY).copyInto(hands);
		setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, hands.get(ModComponents.MAIN_HAND));
		setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, hands.get(ModComponents.OFF_HAND));
		setCustomName(item.get(DataComponents.CUSTOM_NAME));
		board.machine().board().power().keep(item.get(ModComponents.POWER_SENSITIVITY));
	}

	@Override
	public void onRemoval(RemovalReason reason) {
		super.onRemoval(reason);
		if (reason.shouldDestroy()) {
			board.removed(); // picked up, or gone: a power cut (an unload only freezes it)
		}
		board.unloaded();
		if (reason != RemovalReason.UNLOADED_TO_CHUNK && reason != RemovalReason.UNLOADED_WITH_PLAYER && arms.any()) {
			arms.in();
		}
		redstone.gone(reason != RemovalReason.UNLOADED_TO_CHUNK && reason != RemovalReason.UNLOADED_WITH_PLAYER);
	}

	/** A player who starts seeing it gets its board's state and its whole screen. */
	@Override
	public void startSeenByPlayer(ServerPlayer player) {
		super.startSeenByPlayer(player);
		ModNetwork.send(player, com.payonel.modularcomputers.network.BoardStatePayload.of(HostRef.of(this), board, player.level().registryAccess()));
		ModNetwork.send(player, ScreenRowsPayload.whole(HostRef.of(this), terminal()));
	}

	@Override
	protected void addAdditionalSaveData(ValueOutput output) {
		super.addAdditionalSaveData(output);
		output.putBoolean(LEGS_SAVED, legs());
		output.putBoolean(HOVERING_SAVED, hovering); // (a save isn't a power cut: it hovers on)
		output.putBoolean(PATHFINDING_SAVED, pathfinding);
		output.store(ARMS_SAVED, com.mojang.serialization.Codec.STRING.listOf(), arms.extended());
		output.store(ORIGINS_SAVED, ORIGINS_CODEC, Map.copyOf(origins));
		if (frozen) {
			output.store(FROZEN_AT_SAVED, Vec3.CODEC, frozenAt); // (the carry so far moves its origin once it's let go, after a load too)
		}
		board.save(output, false);
	}

	@Override
	protected void readAdditionalSaveData(ValueInput input) {
		super.readAdditionalSaveData(input);
		legs(input.getBooleanOr(LEGS_SAVED, true));
		hovering = input.getBooleanOr(HOVERING_SAVED, false);
		pathfinding = input.getBooleanOr(PATHFINDING_SAVED, false);
		armsAt = null;
		arms.extended(input.read(ARMS_SAVED, com.mojang.serialization.Codec.STRING.listOf()).orElse(List.of()));
		setNoGravity(hovering); // (a walk under way at the save doesn't go on: its steps' hold on gravity neither)
		origins.clear();
		input.read(ORIGINS_SAVED, ORIGINS_CODEC).ifPresent(origins::putAll);
		frozenAt = input.read(FROZEN_AT_SAVED, Vec3.CODEC).orElse(null);
		frozen = frozenAt != null; // (held at the save: what holds it now is the field's record, let go or not)
		board.load(input);
	}
}
