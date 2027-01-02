package com.payonel.modularcomputers.gametest;

import com.payonel.modularcomputers.device.RoboticsDevice;
import com.payonel.modularcomputers.entity.BotGolem;
import com.payonel.modularcomputers.runtime.Arguments;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.Vec3;

/**
 * A golem's walks and its position (user design, 2026-10-25): without pathfinding (the default) a walk
 * goes straight, whole blocks, onto a block's middle exactly, without turning (sideways, backwards),
 * stepping freely within its elevation, jumping a block at a time only up toward its height and
 * dropping at most three only down toward it, through fluids as through air; with pathfinding it finds its way,
 * and still ends exactly, facing as it was. Its position is from its origin (its first tick, setPosition,
 * each dimension's own), kept through reboots and shoves, lost when it's picked up.
 */
public class GolemWalkGameTest {
	/** Where the golem stands (BotGolemGameTest's start), facing east (+X: its forward). */
	private static final BlockPos AT = new BlockPos(1, 1, 1);

	private static Arguments args(Object... values) {
		return new Arguments(java.util.Arrays.asList(values));
	}

	private static void same(GameTestHelper helper, Object got, Object expected, String what) {
		helper.assertTrue(Objects.equals(got, expected), what + ": expected " + expected + ", got " + got);
	}

	/** Where it is now, as a program reads it. */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> position(BotGolem golem) {
		return (Map<String, Object>) golem.robotics().position(args()).first();
	}

	/** Where it really is (get's, live), not its plan (position's). */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> real(BotGolem golem) {
		return (Map<String, Object>) ((Map<String, Object>) golem.robotics().get(args()).first()).get("position");
	}

	/** A position {@code forward}, {@code right} and {@code up} of where it was set down: it believes it faced south there, so z is forward, and its right -x. */
	private static Map<String, Object> at(long forward, long right, Object up) {
		return Map.of("x", -right, "y", up, "z", forward, "heading", 0L);
	}

	/** Each robotics event, as it comes. */
	private static List<Object> events(GameTestHelper helper, BotGolem golem) {
		List<Object> events = new java.util.ArrayList<>();
		helper.onEachTick(() -> {
			Object event;
			while ((event = Queued.next(golem.robotics())) != null) {
				events.add(event);
			}
		});
		return events;
	}

	/** Its last event, once it has one more than {@code before}. */
	/** How many fall notices are among {@code events}. */
	private static long fallNotices(List<Object> events) {
		return events.stream().filter(e -> e instanceof Map<?, ?> m && "notice".equals(m.get("event")) && "fall".equals(m.get("why"))).count();
	}

	/** Whether {@code event} is a fall's landing (the user's: its drift the drop, {@code up} blocks (its {@code y}); the block below it something, not air). */
	private static boolean landedBy(Object event, long up) {
		return event instanceof Map<?, ?> m && "fall".equals(m.get("why")) && m.get("drift") instanceof Map<?, ?> d
			&& java.util.Objects.equals(d.get("y"), up) && !"minecraft:air".equals(m.get("below"));
	}

	private static Object last(List<Object> events) {
		return events.isEmpty() ? null : GameTests.withoutCall(events.getLast()); // (a cut-short end's call: its progress is the world's)
	}

	/** A walk's end, blocked (the user's: one shape): by what (air too), met on which of its own faces. */
	private static Map<String, Object> blocked(String block, String face) {
		return Map.of("event", "walk", "ok", false, "why", "blocked", "name", block, "face", face);
	}

	private static final Map<String, Object> ARRIVED = Map.of("event", "walk", "ok", true);
	private static final Map<String, Object> WALKED_TO = Map.of("event", "walkTo", "ok", true);
	private static final Map<String, Object> FLOWN_TO = Map.of("event", "flyTo", "ok", true);

	/** A walk from where it is, and the event it ends in, then a check. */
	private static void walks(GameTestHelper helper, Object[] walk, Map<String, Object> ending, Map<String, Object> position) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertTrue(!golem.robotics().walk(args(walk)).failed(), "it starts"))
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "its walk ended"))
			.thenExecute(() -> {
				same(helper, last(events), ending, "how it ended");
				same(helper, position(golem), position, "where");
				same(helper, golem.getYRot(), BotGolemGameTest.EAST, "facing as it was");
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void aWalkEndsExactlyOnTheBlocksMiddleFacingAsItWas(GameTestHelper helper) {
		walks(helper, new Object[] {3L}, ARRIVED, at(3, 0, 0L));
	}

	@GameTest(maxTicks = 200)
	public void itWalksSidewaysAndBackwardsWithoutTurning(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(0L, 2L)))
			.thenExecuteAfter(1, () -> same(helper, golem.getYRot(), BotGolemGameTest.EAST, "not turning as it goes"))
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "to its right"))
			.thenExecute(() -> {
				events.clear();
				golem.robotics().walk(args(-1L));
			})
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "backwards"))
			.thenExecute(() -> {
				same(helper, position(golem), at(-1, 2, 0L), "back one, two to its right");
				Vec3 rel = golem.position().subtract(helper.absoluteVec(Vec3.ZERO));
				helper.assertTrue(rel.x % 1 == 0.5 && Math.abs(rel.z % 1) == 0.5, "on a block's middle: " + rel);
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void aLevelWalkStepsOntoASlabButNotOnUpABlock(GameTestHelper helper) {
		helper.setBlock(AT.east(), Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
		helper.setBlock(AT.east(2), Blocks.STONE);
		walks(helper, new Object[] {3L}, blocked("minecraft:stone", "front") /* (the step it wasn't to climb) */, at(1, 0, 0.5));
	}

	@GameTest(maxTicks = 200)
	public void upOneJumpsABlockAndAJumpItCantMakeIsBlockedAtTheHeight(GameTestHelper helper) {
		helper.setBlock(AT.east(2), Blocks.STONE);
		helper.setBlock(AT.east(3), Blocks.STONE);
		walks(helper, new Object[] {3L, 0L, 1L}, ARRIVED, at(3, 0, 1L));
	}

	@GameTest(maxTicks = 200)
	public void upOneOnTheFlatEndsBlockedNotAtTheHeight(GameTestHelper helper) {
		walks(helper, new Object[] {2L, 0L, 1L}, blocked("minecraft:air", "up") /* (it couldn't rise: blocked by the air over it) */, at(2, 0, 0L));
	}

	@GameTest(maxTicks = 200)
	public void aLevelWalkStopsAtAnEdgeAndDownThreeDropsOffIt(GameTestHelper helper) {
		// It stands on a platform three up; the floor's below its edge.
		for (int y = 1; y <= 3; y++) {
			helper.setBlock(AT.atY(y), Blocks.STONE);
		}
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		golem.setPos(golem.getX(), golem.getY() + 3, golem.getZ());
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				golem.robotics().setPosition(args()); // (its origin up there)
				golem.robotics().walk(args(2L));
			})
			.thenWaitUntil(() -> same(helper, last(events), blocked("minecraft:air", "front") /* (the drop it wasn't to take) */, "at the edge"))
			.thenExecute(() -> {
				same(helper, position(golem), at(0, 0, 0L), "still on its platform");
				events.clear();
				golem.robotics().walk(args(2L, 0L, -3L));
			})
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "dropped"))
			.thenExecute(() -> same(helper, position(golem), at(2, 0, -3L), "three down"))
			.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void itWontDropFourAtOnce(GameTestHelper helper) {
		for (int y = 1; y <= 4; y++) {
			helper.setBlock(AT.atY(y), Blocks.STONE);
		}
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		golem.setPos(golem.getX(), golem.getY() + 4, golem.getZ());
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(1L, 0L, -4L)))
			.thenWaitUntil(() -> same(helper, last(events), blocked("minecraft:air", "front") /* (no floor within its drop) */, "four is more than a player falls unhurt"))
			.thenSucceed();
	}

	/**
	 * Water passes, any other fluid blocks (the user's, 2026-11-14): lava in its way blocks its walk,
	 * by the lava, met on its front, on the last block's middle it reached; it never burns.
	 */
	@GameTest(maxTicks = 200)
	public void lavaInItsWayBlocksItsWalk(GameTestHelper helper) {
		helper.setBlock(AT.east(2), Blocks.LAVA);
		helper.setBlock(AT.east(2).above(), Blocks.LAVA);
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.onEachTick(() -> helper.assertTrue(!golem.isOnFire(), "it never burns"));
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(3L)))
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "its walk ended"))
			.thenExecute(() -> {
				same(helper, last(events), blocked("minecraft:lava", "front"), "by the lava");
				same(helper, position(golem), at(1, 0, 0L), "short of it");
			})
			.thenSucceed();
	}

	/**
	 * A walk goes on the line to its target (the user's, 2026-11-14): walk(3, 4) crosses the
	 * diagonal, not forward then right, strafing (it never turns), and ends on the target's middle.
	 */
	@GameTest(maxTicks = 200)
	public void aWalkGoesStraightAlongItsLineNotForwardThenRight(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		Vec3 from = helper.absoluteVec(Vec3.atBottomCenterOf(AT));
		Vec3 way = new Vec3(3, 0, 4); // (forward east, right south)
		double[] off = {0};
		boolean[] walking = {false};
		helper.onEachTick(() -> {
			if (walking[0]) {
				Vec3 d = golem.position().subtract(from);
				double along = Math.max(0, Math.min(1, (d.x * way.x + d.z * way.z) / way.lengthSqr()));
				off[0] = Math.max(off[0], new Vec3(d.x - way.x * along, 0, d.z - way.z * along).horizontalDistance());
				helper.assertTrue(golem.getYRot() == BotGolemGameTest.EAST, "never turning");
			}
		});
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				walking[0] = true;
				golem.robotics().walk(args(3L, 4L));
			})
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "its walk ended"))
			.thenExecute(() -> {
				same(helper, last(events), ARRIVED, "there");
				same(helper, position(golem), at(3, 4, 0L), "on its target's middle");
				helper.assertTrue(off[0] < ON_ITS_LINE, "on its line all the way: " + off[0] + " off it at most");
			})
			.thenSucceed();
	}

	/** How far off its line a direct walk may be seen, in blocks: a hair (a tick's position, rounding). */
	private static final double ON_ITS_LINE = 0.01;

	/**
	 * A block on its line blocks it, one forward then right would miss (walk(4, 2) crosses the block
	 * at 2 forward, 1 right): blocked by it, met on its front, on the last block's middle it reached.
	 */
	@GameTest(maxTicks = 200)
	public void aBlockOnItsLineBlocksItWhereForwardThenRightWouldMissIt(GameTestHelper helper) {
		helper.setBlock(AT.east(2).south(), Blocks.STONE);
		helper.setBlock(AT.east(2).south().above(), Blocks.STONE);
		walks(helper, new Object[] {4L, 2L}, blocked("minecraft:stone", "front"), at(1, 1, 0L));
	}

	/**
	 * Its body is as wide as it is (the user's): on the diagonal between two blocks meeting at a corner
	 * it doesn't slip through, but is blocked by one of them where it stands.
	 */
	@GameTest(maxTicks = 200)
	public void itDoesntSlipBetweenTwoBlocksMeetingAtACorner(GameTestHelper helper) {
		for (BlockPos at : List.of(AT.east(), AT.south())) {
			helper.setBlock(at, Blocks.STONE);
			helper.setBlock(at.above(), Blocks.STONE);
		}
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(2L, 2L)))
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "its walk ended"))
			.thenExecute(() -> {
				Map<?, ?> end = (Map<?, ?>) last(events);
				same(helper, end.get("why"), "blocked", "blocked");
				same(helper, end.get("name"), "minecraft:stone", "by a stone");
				same(helper, position(golem), at(0, 0, 0L), "where it stood");
			})
			.thenSucceed();
	}

	/** Water over its head is air to it: it walks the bottom, and comes out the far side. */
	@GameTest(maxTicks = 200)
	public void itWalksAlongTheBottomOfDeepWater(GameTestHelper helper) {
		for (int x = 2; x <= 3; x++) {
			for (int y = 0; y < 3; y++) {
				helper.setBlock(AT.east(x).above(y), Blocks.WATER);
			}
		}
		walks(helper, new Object[] {4L}, ARRIVED, at(4, 0, 0L));
	}

	/**
	 * It sinks as it falls through air, neither floating nor slowed: one golem dropped down a column of
	 * water lands the tick another dropped beside it through air does.
	 */
	@GameTest(maxTicks = 200)
	public void itSinksThroughWaterAsItFallsThroughAir(GameTestHelper helper) {
		BotGolem dry = BotGolemGameTest.golem(helper, board -> {});
		BotGolem wet = BotGolemGameTest.golem(helper, board -> {});
		BlockPos column = AT.south(DROP_APART);
		for (int y = 0; y < DROP; y++) {
			helper.setBlock(column.above(y), Blocks.WATER);
		}
		dry.setPos(dry.getX(), dry.getY() + DROP, dry.getZ());
		wet.setPos(wet.getX(), wet.getY() + DROP, wet.getZ() + DROP_APART);
		long[] landed = {-1, -1};
		helper.onEachTick(() -> {
			if (landed[0] < 0 && dry.onGround()) {
				landed[0] = helper.getTick();
			}
			if (landed[1] < 0 && wet.onGround()) {
				landed[1] = helper.getTick();
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(landed[0] >= 0 && landed[1] >= 0, "both landed: " + landed[0] + ", " + landed[1]))
			.thenExecute(() -> same(helper, landed[1], landed[0], "the tick it lands through water, against through air"))
			.thenSucceed();
	}

	/** How far the golems drop in the sinking test, in blocks (the water's depth). */
	private static final int DROP = 4;
	/** How far apart the two golems drop, in blocks (side by side, on the test's floor). */
	private static final int DROP_APART = 3;

	/** A current doesn't push it: water flowing past where it stands leaves it on its block's middle. */
	@GameTest(maxTicks = 200)
	public void aCurrentDoesntPushIt(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		Vec3[] stood = {null};
		long[] wet = {-1};
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				stood[0] = golem.position();
				helper.setBlock(AT.west(), Blocks.WATER); // (its current flows east, past it)
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(helper.getLevel().getFluidState(helper.absolutePos(AT)).is(net.minecraft.tags.FluidTags.WATER), "the water reached it");
				wet[0] = helper.getTick();
			})
			.thenIdle(CURRENT_TICKS)
			.thenExecute(() -> {
				same(helper, golem.position(), stood[0], "where it stood");
				same(helper, events, List.of(), "no shove");
			})
			.thenSucceed();
	}

	/** How long the current runs past it in that test, in ticks: a push would carry it off its middle in a few. */
	private static final int CURRENT_TICKS = 40;

	/**
	 * With pathfinding, lava is no way (the user's, 2026-11-14: water passes, every other fluid blocks):
	 * down a walled lane whose only way on is through it, it's blocked, no one block to name, on the
	 * last middle it reached, its face toward its target.
	 */
	@GameTest(maxTicks = 400)
	public void withPathfindingALaneOnlyLavaOpensHasNoWay(GameTestHelper helper) {
		for (int x = 0; x <= LANE; x++) {
			for (int y = 0; y < 2; y++) {
				helper.setBlock(AT.east(x - 1).north().above(y), Blocks.STONE);
				helper.setBlock(AT.east(x - 1).south().above(y), Blocks.STONE);
			}
		}
		helper.setBlock(AT.west(), Blocks.STONE);
		helper.setBlock(AT.west().above(), Blocks.STONE);
		helper.setBlock(AT.east(2), Blocks.LAVA);
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				golem.robotics().setPathfinding(args(true));
				golem.robotics().walk(args(4L));
			})
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "ended"))
			.thenExecute(() -> {
				same(helper, last(events), blocked("", "front"), "no way but through the lava");
				same(helper, position(golem), at(1, 0, 0L), "short of it, on a middle");
			})
			.thenSucceed();
	}

	/** How long the lava test's walled lane is, in blocks. */
	private static final int LANE = 6;

	@GameTest(maxTicks = 300)
	public void itsPositionOutlastsARebootAndAShoveAndWalkToGoesBackToItsOrigin(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(2L, 1L)))
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "walked"))
			.thenExecute(() -> {
				golem.machine().pressPower(); // (off)
			})
			.thenExecuteAfter(2, () -> golem.machine().pressPower()) // (and on: a reboot)
			.thenExecuteAfter(3, () -> {
				same(helper, position(golem), at(2, 1, 0L), "kept through a reboot");
				golem.setPos(golem.getX() + 0.3, golem.getY(), golem.getZ()); // (shoved)
				double shoved = ((Number) real(golem).get("z")).doubleValue();
				helper.assertTrue(Math.abs(shoved - 2.3) < 1e-6, "a shove counted: " + shoved);
				same(helper, position(golem), at(2, 1, 0L), "its plan, where its walk left it");
				events.clear();
				helper.assertTrue(!golem.robotics().walkTo(args(0L, 0L)).failed(), "home");
			})
			.thenWaitUntil(() -> same(helper, last(events), WALKED_TO, "back"))
			.thenExecute(() -> same(helper, position(golem), at(0, 0, 0L), "at its origin exactly"))
			.thenSucceed();
	}

	@GameTest
	public void setPositionCentresItFacingARightAngleAndPickingItUpLosesItsOrigin(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		golem.setPos(golem.getX() + 0.2, golem.getY(), golem.getZ() - 0.3);
		golem.setYRot(BotGolemGameTest.EAST + 30);
		golem.robotics().setPosition(args());
		same(helper, golem.getYRot(), BotGolemGameTest.EAST, "a right angle");
		Vec3 rel = golem.position().subtract(helper.absoluteVec(Vec3.ZERO));
		helper.assertTrue(Math.abs(rel.x - 1.5) < 1e-9 && Math.abs(rel.z - 1.5) < 1e-9, "on its block's middle: " + rel);
		same(helper, position(golem), at(0, 0, 0L), "its origin");
		golem.setPos(golem.getX() + 2, golem.getY(), golem.getZ());
		// Picked up and set down again: an item keeps no origin; its new origin is where it's set.
		BotGolem again = com.payonel.modularcomputers.entity.ModEntities.TIER2_BOT_GOLEM.create(helper.getLevel(), net.minecraft.world.entity.EntitySpawnReason.SPAWN_ITEM_USE);
		again.fromItem(golem.asItem());
		again.snapTo(golem.getX(), golem.getY(), golem.getZ(), BotGolemGameTest.EAST, 0);
		same(helper, position(again), at(0, 0, 0L), "a new origin where it was set down");
		helper.succeed();
	}

	@GameTest(maxTicks = 200)
	public void eachDimensionHasItsOwnOrigin(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(2L)))
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "walked"))
			.thenExecute(() -> {
				var nether = helper.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
				var there = (BotGolem) golem.teleport(new net.minecraft.world.level.portal.TeleportTransition(nether, new Vec3(0.5, 100, 0.5), Vec3.ZERO,
					BotGolemGameTest.EAST, 0, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
				helper.assertTrue(there != null, "it went");
				same(helper, position(there), at(0, 0, 0L), "a new origin, there");
				var back = (BotGolem) there.teleport(new net.minecraft.world.level.portal.TeleportTransition(helper.getLevel(),
					helper.absoluteVec(Vec3.atBottomCenterOf(AT.east(2))), Vec3.ZERO, BotGolemGameTest.EAST, 0, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
				same(helper, position(back), at(2, 0, 0L), "its old one, back here");
				back.discard();
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 400)
	public void withPathfindingItGoesRoundAWallAndStillEndsExactlyFacingAsItWas(GameTestHelper helper) {
		helper.setBlock(AT.east(2), Blocks.STONE);
		helper.setBlock(AT.east(2).above(), Blocks.STONE);
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				golem.robotics().setPathfinding(args(true));
				same(helper, ((Map<?, ?>) golem.robotics().get(args()).first()).get("pathfinding"), true, "on");
				golem.robotics().walk(args(4L));
			})
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "ended"))
			.thenExecute(() -> {
				same(helper, last(events), ARRIVED, "round the wall");
				same(helper, position(golem), at(4, 0, 0L), "exactly");
				same(helper, golem.getYRot(), BotGolemGameTest.EAST, "facing as it was");
			})
			.thenSucceed();
	}

	@GameTest(maxTicks = 200)
	public void flyToGoesToAPointFromItsOrigin(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().flyTo(args(1L, 3L, 2L)))
			.thenWaitUntil(() -> same(helper, last(events), FLOWN_TO, "flown"))
			.thenExecute(() -> same(helper, position(golem), at(2, -1, 3L), "there, from its origin"))
			.thenSucceed();
	}

	/**
	 * Told the world's own place and heading (the user's: a GPS card's), its position gives exactly
	 * those, and its walks, walkTo and turns are the world's. Not whole, or not a right angle, it's
	 * refused.
	 */
	@GameTest(maxTicks = 200)
	public void toldTheWorldsPlaceAndHeadingItsPositionAndTurnsAreTheWorlds(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		net.minecraft.core.BlockPos[] stood = {null};
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(golem.robotics().setPosition(args(1.5)).failed(), "half a block refused");
				helper.assertTrue(golem.robotics().setPosition(args(0L, 0L, 0L, 45L)).failed(), "45 degrees refused");
				stood[0] = golem.blockPosition();
				helper.assertTrue(!golem.robotics().setPosition(args((long) stood[0].getX(), (long) stood[0].getY(), (long) stood[0].getZ(), -90L)).failed(), "set");
				same(helper, position(golem), world(stood[0], -90), "where it said it is");
				golem.robotics().walk(args(2L)); // (its own forward: east)
			})
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "walked"))
			.thenExecute(() -> {
				same(helper, golem.blockPosition(), stood[0].east(2), "two to the east");
				same(helper, position(golem), world(golem.blockPosition(), -90), "its position the world's");
				events.clear();
				golem.robotics().walkTo(args((long) stood[0].getX(), (long) stood[0].getY(), (long) stood[0].getZ()));
			})
			.thenWaitUntil(() -> same(helper, last(events), WALKED_TO, "back"))
			.thenExecute(() -> {
				same(helper, golem.blockPosition(), stood[0], "where it set it");
				events.clear();
				golem.robotics().turn(args("north"));
			})
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "turned"))
			.thenExecute(() -> {
				same(helper, golem.getDirection(), net.minecraft.core.Direction.NORTH, "facing the world's north");
				same(helper, position(golem), world(stood[0], 180), "north is 180");
			})
			.thenSucceed();
	}

	/** A position that is the world's own, facing {@code heading}. */
	private static Map<String, Object> world(net.minecraft.core.BlockPos at, long heading) {
		return Map.of("x", (long) at.getX(), "y", (long) at.getY(), "z", (long) at.getZ(), "heading", heading);
	}

	/** Its position and heading are what it's told, whatever the world's (the user's): told it faces west, its forward lowers x, though it really goes east. */
	@GameTest(maxTicks = 200)
	public void toldAnythingElseItGoesByThat(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(!golem.robotics().setPosition(args(12L, 0L, -3L, 450L)).failed(), "set");
				same(helper, position(golem), Map.of("x", 12L, "y", 0L, "z", -3L, "heading", 90L), "its heading as the game says one");
				golem.robotics().walk(args(2L, 1L)); // (facing west: its right north)
			})
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "walked"))
			.thenExecute(() -> {
				same(helper, position(golem), Map.of("x", 10L, "y", 0L, "z", -4L, "heading", 90L), "two west and one north, as it believes");
				events.clear();
				golem.robotics().walkTo(args(12L, 0L, -3L));
			})
			.thenWaitUntil(() -> same(helper, last(events), WALKED_TO, "back"))
			.thenExecute(() -> same(helper, position(golem), Map.of("x", 12L, "y", 0L, "z", -3L, "heading", 90L), "where it set it"))
			.thenSucceed();
	}

	/**
	 * A stop squares nothing (the user's): the next walk goes on from exactly where it stopped, and must
	 * end squared, so a whole block on from between blocks is refused, and the rest of the way ends on
	 * the block's middle the stopped walk was going to.
	 */
	@GameTest(maxTicks = 200)
	public void afterAStopTheNextWalkGoesOnFromExactlyThereAndEndsSquared(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		double[] stoppedAt = {0};
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(5L)))
			.thenExecuteAfter(12, () -> {
				golem.robotics().stop(args());
				stoppedAt[0] = ((Number) real(golem).get("z")).doubleValue();
				helper.assertTrue(stoppedAt[0] > 0 && stoppedAt[0] < 5, "stopped on the way: " + stoppedAt[0]);
				double from = ((Number) position(golem).get("z")).doubleValue();
				helper.assertTrue(Math.abs(from - stoppedAt[0]) < RoboticsDevice.SQUARED, "its next walk from exactly there: " + from);
				double between = stoppedAt[0] - Math.floor(stoppedAt[0]);
				if (between >= RoboticsDevice.SQUARED && 1 - between >= RoboticsDevice.SQUARED) {
					var refused = golem.robotics().walk(args(1L)).failure();
					helper.assertTrue(refused != null && java.util.Objects.equals(refused.table(), java.util.Map.of("why", "bad_argument", "argument", 1L, "value", 1L,
						"expected", RoboticsDevice.SQUARED_END)), "a block on from between blocks: it wouldn't end squared: " + refused);
				}
				events.clear();
				golem.robotics().walk(args(5 - stoppedAt[0])); // (the rest of the way)
			})
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "walked the rest"))
			.thenExecute(() -> {
				same(helper, position(golem), at(5, 0, 0L), "on the block's middle it was going to");
				same(helper, real(golem), at(5, 0, 0L), "really there");
			})
			.thenSucceed();
	}

	/**
	 * A piston shoves it, on its legs too (the user's): it's moved a block and says so, once the push
	 * is over, and stays where it was put (no way back of its own); the arm gone, a walk() takes it
	 * back.
	 */
	@GameTest(maxTicks = 100)
	public void aPistonShovesItOnItsLegsAndItSaysSo(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		BlockPos piston = AT.west();
		double[] from = {0};
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.setBlock(piston, com.payonel.modularcomputers.block.ModBlocks.ROBOTIC_PISTON.defaultBlockState()
					.setValue(com.payonel.modularcomputers.block.RoboticPistonBlock.FACING, net.minecraft.core.Direction.DOWN)); // (its cable below)
				from[0] = golem.getX();
				var arm = helper.getBlockEntity(piston, com.payonel.modularcomputers.block.RoboticPistonBlockEntity.class);
				helper.assertTrue(!arm.device().push(args("east")).failed(), "it pushes");
			})
			.thenWaitUntil(() -> helper.assertTrue(golem.getX() - from[0] > 0.9, "shoved a block: " + (golem.getX() - from[0])))
			.thenWaitUntil(() -> helper.assertTrue(events.stream().anyMatch(e -> e instanceof Map<?, ?> m && "notice".equals(m.get("event")) && "shove".equals(m.get("why"))),
				"it says so: " + events))
			.thenExecuteAfter(10, () -> helper.assertTrue(golem.getX() - from[0] > 0.9, "and it stays where it was put (no way back of its own)"))
			.thenExecute(() -> {
				helper.assertTrue(events.stream().noneMatch(e -> e instanceof Map<?, ?> m && m.get("drift") instanceof Map<?, ?> d && ((Number) d.get("z")).doubleValue() < 0.9),
					"said once the push was over: " + events);
				events.clear();
			})
			.thenWaitUntil(() -> helper.assertTrue(!helper.getBlockEntity(piston, com.payonel.modularcomputers.block.RoboticPistonBlockEntity.class).device().busy(), "the arm back"))
			.thenExecuteAfter(2, () -> helper.assertTrue(!golem.robotics().walk(args()).failed(), "back to where its last command left it"))
			.thenWaitUntil(() -> helper.assertTrue(events.contains(ARRIVED) && Math.abs(golem.getX() - from[0]) < 0.06, "walked back: " + (golem.getX() - from[0]) + " " + events))
			.thenSucceed();
	}

	/**
	 * Sand giving way under it (the user's: any fall, whatever took its footing): it says so as it
	 * begins, and falls past its sand (a falling block falls at half a creature's pull) to the floor,
	 * where it says how far.
	 */
	@GameTest(maxTicks = 200)
	public void sandGivingWayUnderItIsAFallItSays(GameTestHelper helper) {
		BlockPos sand = AT.east(2).above();
		helper.setBlock(AT.east(), Blocks.STONE); // (a step up, then the sand on a stone, a step higher)
		helper.setBlock(AT.east(2), Blocks.STONE);
		helper.setBlock(sand, Blocks.SAND);
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(1L, 0L, 1L)))
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "up a step"))
			.thenExecute(() -> {
				events.clear();
				golem.robotics().walk(args(1L, 0L, 1L));
			})
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "up onto the sand"))
			.thenExecute(() -> {
				events.clear();
				helper.setBlock(AT.east(2), Blocks.AIR); // (the sand's footing gone: it falls, and the golem on it)
			})
			.thenWaitUntil(() -> helper.assertTrue(fallNotices(events) >= 1, "it says it's falling: " + events))
			.thenWaitUntil(() -> helper.assertTrue(landedBy(last(events), -2), "down, past its sand: " + events))
			.thenExecute(() -> same(helper, position(golem), at(2, 0, 2L), "where its last command left it: a fall moves it nowhere"))
			.thenSucceed();
	}

	/**
	 * A fall moves nowhere where its last command left it (the user's: only a stop does): fallen
	 * from a ledge, it's off its spot, so a turn there fails, drifted; a stop takes where it is, and
	 * then it turns.
	 */
	@GameTest(maxTicks = 300)
	public void aFallLeavesWhereItsLastCommandLeftItTillAStop(GameTestHelper helper) {
		BlockPos ledge = AT.east();
		helper.setBlock(ledge, Blocks.STONE);
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(1L, 0L, 1L))) // (up onto the ledge)
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "up"))
			.thenExecute(() -> {
				same(helper, position(golem), at(1, 0, 1L), "on the ledge");
				events.clear();
				helper.setBlock(ledge, Blocks.AIR); // (gone from under it)
			})
			.thenWaitUntil(() -> helper.assertTrue(landedBy(last(events), -1), "it says it fell: " + events))
			.thenExecute(() -> {
				same(helper, position(golem), at(1, 0, 1L), "where its last command left it: still up there");
				events.clear();
				helper.assertTrue(Queued.started(golem.robotics().turn(args("right"))), "a turn: a command");
			})
			.thenWaitUntil(() -> helper.assertTrue(last(events) instanceof Map<?, ?> m && "turn".equals(m.get("event")) && "drifted".equals(m.get("why")),
				"off its spot, a block below it: drifted: " + events))
			.thenExecute(() -> {
				golem.robotics().stop(args());
				same(helper, position(golem), at(1, 0, 0L), "a stop takes where it is");
				events.clear();
				golem.robotics().turn(args("right"));
			})
			.thenWaitUntil(() -> same(helper, last(events), Map.of("event", "turn", "ok", true), "on its spot: it turns"))
			.thenSucceed();
	}

	/**
	 * Turned where it stands (an operator's /rotate), it isn't moved, but it's shoved all the same: its drift
	 * says how far to the right it's turned (the user's, 2026-12-30: it was all 0), each turn said once; a
	 * turn off its spot ends drifted with the same; and walk() squares it up again.
	 */
	@GameTest(maxTicks = 200)
	public void turnedByAShoveItsDriftSaysItsHeading(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		List<Object> events = events(helper, golem);
		float[] yaw = new float[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				yaw[0] = golem.getYRot();
				golem.setYRot(yaw[0] + 90);
			})
			.thenWaitUntil(() -> same(helper, drifts(events, "shove"), List.of(turned(90L)), "it says it was turned right"))
			.thenExecute(() -> golem.setYRot(yaw[0] - 90))
			.thenWaitUntil(() -> same(helper, drifts(events, "shove"), List.of(turned(90L), turned(-90L)), "turned again where it stands: said again, to the left"))
			.thenExecuteAfter(SETTLE, () -> {
				same(helper, drifts(events, "shove").size(), 2, "each once: " + events);
				same(helper, ((Map<?, ?>) golem.robotics().get(args()).first()).get("drift"), turned(-90L), "get's");
				golem.robotics().turn(args("right"));
			})
			.thenWaitUntil(() -> same(helper, drifts(events, "drifted"), List.of(turned(-90L)), "a turn off its spot: " + events))
			.thenExecute(() -> golem.robotics().walk(args()))
			.thenWaitUntil(() -> same(helper, last(events), ARRIVED, "back"))
			.thenExecute(() -> same(helper, ((Map<?, ?>) golem.robotics().get(args()).first()).get("drift"), turned(0L), "squared up"))
			.thenSucceed();
	}

	/** A drift of a turn alone, {@code heading} degrees to the right. */
	private static Map<String, Object> turned(long heading) {
		return Map.of("x", 0L, "y", 0L, "z", 0L, "heading", heading);
	}

	/** The drifts of the events saying {@code why}, in order. */
	private static List<Object> drifts(List<Object> events, String why) {
		return events.stream().filter(e -> e instanceof Map<?, ?> m && why.equals(m.get("why"))).map(e -> (Object) ((Map<?, ?>) e).get("drift")).toList();
	}

	/** Saved mid-walk (its steps hold it up, gravity off), it loads with gravity its own: a walk under way doesn't go on after a load. */
	@GameTest(maxTicks = 100)
	public void savedMidWalkItLoadsWithGravity(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(5L)))
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(golem.isNoGravity(), "mid-walk: its steps hold it up");
				var output = net.minecraft.world.level.storage.TagValueOutput.createWithContext(net.minecraft.util.ProblemReporter.DISCARDING,
					helper.getLevel().registryAccess());
				golem.saveWithoutId(output);
				BotGolem loaded = (BotGolem) golem.getType().create(helper.getLevel(), net.minecraft.world.entity.EntitySpawnReason.LOAD);
				loaded.load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING,
					helper.getLevel().registryAccess(), output.buildResult()));
				helper.assertTrue(!loaded.isNoGravity(), "loaded: gravity its own");
				loaded.discard();
			})
			.thenSucceed();
	}

	// ---- what's in its way (the user's, 2026-11-15: it shoves what can be pushed) ---------------

	/** Where the thing in its way stands: two blocks ahead of it, on its line. */
	private static final BlockPos AHEAD = AT.east(2);
	/** A walk's shove takes what it pushes clear of its body, aside: at least this far off its line, in blocks (its half width and a pig's, less a hair). */
	private static final double ASIDE = 0.8;

	/** How long after its walk it's watched for a drift said, in ticks: a shove's judged once it's over (a tick still). */
	private static final int SETTLE = 20;

	/** A pig that does nothing of its own, standing at {@code at} (no AI: it can't wander into the test's walls). */
	static net.minecraft.world.entity.animal.pig.Pig stillPig(GameTestHelper helper, BlockPos at) {
		var pig = helper.spawn(net.minecraft.world.entity.EntityTypes.PIG, at);
		pig.setNoAi(true);
		return pig;
	}

	/** A golem standing at {@code at} with no board running: nothing shoves it. */
	static BotGolem standingGolem(GameTestHelper helper, BlockPos at) {
		BotGolem other = com.payonel.modularcomputers.entity.ModEntities.TIER1_BOT_GOLEM.create(helper.getLevel(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
		Vec3 there = helper.absoluteVec(Vec3.atBottomCenterOf(at));
		other.snapTo(there.x, there.y, there.z, BotGolemGameTest.EAST, 0);
		helper.getLevel().addFreshEntity(other);
		return other;
	}

	/** Whether {@code entity} is in no block (its box meets no block's collision). */
	static boolean inNoBlock(GameTestHelper helper, net.minecraft.world.entity.Entity entity) {
		for (var shape : helper.getLevel().getBlockCollisions(entity, entity.getBoundingBox().deflate(1e-4))) {
			if (!shape.isEmpty()) {
				return false;
			}
		}
		return true;
	}

	/**
	 * A pig on its line is shoved aside as it comes (the user's, 2026-11-15: what the game lets be
	 * pushed, it pushes out of its way, by the game's collisions), and it walks on, ending on its
	 * target's middle; the pig is out of its way, in no block, and the shove is nothing it says (no
	 * drift: it's on its spot).
	 */
	@GameTest(maxTicks = 200)
	public void aPigInItsWayIsShovedAsideAndItWalksOn(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		var pig = stillPig(helper, AHEAD);
		List<Object> events = events(helper, golem);
		Vec3 line = helper.absoluteVec(Vec3.atBottomCenterOf(AT));
		helper.onEachTick(() -> helper.assertTrue(inNoBlock(helper, pig), "the pig in no block: " + pig.position()));
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(4L)))
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "its walk ended"))
			.thenExecute(() -> {
				same(helper, last(events), ARRIVED, "it walked on");
				same(helper, position(golem), at(4, 0, 0L), "on its target's middle");
				helper.assertTrue(pig.isAlive() && Math.abs(pig.getZ() - line.z) >= ASIDE, "the pig shoved aside: " + pig.position());
				helper.assertTrue(!pig.getBoundingBox().intersects(golem.getBoundingBox()), "the pig out of its way");
			})
			.thenExecuteAfter(SETTLE, () -> {
				same(helper, events.size(), 1, "its end alone: its shove isn't its own drift, no notice: " + events);
				same(helper, real(golem), at(4, 0, 0L), "on its spot still");
			})
			.thenSucceed();
	}

	/**
	 * What can't be pushed stops it as a block does (the user's, 2026-11-15): a standing golem (nothing
	 * shoves one) ends its walk blocked, by the golem's type, met on its front, on the last block's
	 * middle it reached.
	 */
	@GameTest(maxTicks = 200)
	public void aStandingGolemInItsWayBlocksItByItsType(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		BotGolem other = standingGolem(helper, AHEAD);
		List<Object> events = events(helper, golem);
		Vec3[] stood = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(other.onGround(), "the other golem standing"))
			.thenExecuteAfter(3, () -> {
				stood[0] = other.position();
				golem.robotics().walk(args(4L));
			})
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "its walk ended"))
			.thenExecute(() -> {
				same(helper, last(events), blocked("modularcomputers:tier1_bot_golem", "front"), "by the golem");
				same(helper, position(golem), at(1, 0, 0L), "on the last middle it reached");
				same(helper, other.position(), stood[0], "the other golem not moved");
			})
			.thenSucceed();
	}

	/**
	 * An armor stand, which the game won't push, stops it as a block does: blocked by its type, on its
	 * front.
	 */
	@GameTest(maxTicks = 200)
	public void anArmorStandInItsWayBlocksIt(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		helper.spawn(net.minecraft.world.entity.EntityTypes.ARMOR_STAND, AHEAD);
		walks(helper, new Object[] {4L}, blocked("minecraft:armor_stand", "front"), at(1, 0, 0L));
	}

	/**
	 * A shove never puts what it pushes into a block (the game's collisions): a pig in a corridor
	 * can't go aside, so it's pushed ahead, and against the corridor's end it has no room to go, and
	 * stops the walk as a block does, by the pig, met on its front; the pig never in a block.
	 */
	@GameTest(maxTicks = 200)
	public void aShoveNeverPutsWhatItPushesIntoABlock(GameTestHelper helper) {
		for (int x = AT.getX() + 1; x <= AT.getX() + 5; x++) {
			for (int y = 1; y <= 2; y++) {
				helper.setBlock(new BlockPos(x, y, AT.getZ() - 1), Blocks.STONE); // (the corridor's sides)
				helper.setBlock(new BlockPos(x, y, AT.getZ() + 1), Blocks.STONE);
			}
		}
		helper.setBlock(AT.east(5), Blocks.STONE); // (its end, too high to jump)
		helper.setBlock(AT.east(5).above(), Blocks.STONE);
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		var pig = stillPig(helper, AHEAD);
		List<Object> events = events(helper, golem);
		helper.onEachTick(() -> helper.assertTrue(inNoBlock(helper, pig), "the pig in no block: " + pig.position()));
		helper.startSequence()
			.thenExecuteAfter(3, () -> golem.robotics().walk(args(4L)))
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty(), "its walk ended"))
			.thenExecute(() -> {
				same(helper, last(events), blocked("minecraft:pig", "front"), "by the pig, with no room to go");
				same(helper, position(golem), at(3, 0, 0L), "on the last middle it reached");
				helper.assertTrue(pig.isAlive() && pig.getX() > helper.absoluteVec(Vec3.atBottomCenterOf(AHEAD)).x, "the pig pushed ahead: " + pig.position());
			})
			.thenSucceed();
	}

	/**
	 * Two golems walking into each other each hold their ground (walking, nothing shoves one): each is
	 * blocked by the other, by its type, on its front, and stays so.
	 */
	@GameTest(maxTicks = 200)
	public void twoGolemsWalkingIntoEachOtherAreBothBlocked(GameTestHelper helper) {
		BotGolem golem = GolemFlightGameTest.golem(helper, false);
		BotGolem other = GolemFlightGameTest.golem(helper, false);
		Vec3 there = helper.absoluteVec(Vec3.atBottomCenterOf(AT.east(5)));
		other.snapTo(there.x, there.y, there.z, -BotGolemGameTest.EAST, 0); // (facing west, toward it)
		other.setYBodyRot(-BotGolemGameTest.EAST);
		other.setYHeadRot(-BotGolemGameTest.EAST);
		List<Object> events = events(helper, golem);
		List<Object> others = events(helper, other);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				golem.robotics().walk(args(5L));
				other.robotics().walk(args(5L));
			})
			.thenWaitUntil(() -> helper.assertTrue(!events.isEmpty() && !others.isEmpty(), "both walks ended"))
			.thenExecute(() -> {
				same(helper, last(events), blocked("modularcomputers:tier2_bot_golem", "front"), "it, by the other");
				same(helper, last(others), blocked("modularcomputers:tier2_bot_golem", "front"), "the other, by it");
				helper.assertTrue(!golem.getBoundingBox().intersects(other.getBoundingBox()), "apart");
			})
			.thenSucceed();
	}
}
