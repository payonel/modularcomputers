package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.device.RoboticsDevice;
import com.payonel.modularcomputers.machine.GolemLayout;
import com.payonel.modularcomputers.machine.Motherboard;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The robotics device's manual programs (docs/examples/robotics-*.lua), on a computer whose robotics
 * device drives a stand-in body: it does what it's asked a tick later (as a golem's legs report),
 * arriving, or blocked where a wall is.
 */
class RoboticsExamplesTest extends McosHarness {
	private final RoboticsDevice robotics = new RoboticsDevice();
	/** What the body was asked, in order. */
	private final List<String> asked = new ArrayList<>();
	/** How many blocks it breaks before one won't break (-1: all do). */
	private int bedrockAfter = -1;

	/** What the stand-in sees round it: stone ahead, a chest to its right, the floor below, air elsewhere. */
	private static java.util.List<Object> space(String face) {
		return java.util.List.of(switch (face) {
			case "front", "down" -> java.util.Map.of("kind", "block", "name", "minecraft:stone", "id", "", "container", 0);
			case "right" -> java.util.Map.of("kind", "block", "name", "minecraft:chest", "id", "", "container", 27);
			default -> java.util.Map.of("kind", "air", "name", "minecraft:air", "id", "");
		});
	}

	/** Where the stand-in is from its origin: forward, right (its walks move it). */
	private long[] at = {0, 0};

	/** How many walks it makes before one is blocked (-1: none is). */
	private int wallAfter = -1;

	RoboticsExamplesTest() {
		robotics.moveWith(new RoboticsDevice.Body() {
			@Override
			public String walk(double forward, double right, double up) {
				asked.add("walk " + (long) forward + " " + (long) right + " " + (long) up);
				at = new long[] {at[0] + (long) forward, at[1] + (long) right};
				boolean wall = wallAfter == 0;
				wallAfter--;
				server.add(wall ? () -> robotics.blocked("minecraft:stone", "front") : robotics::arrived);
				return null;
			}

			@Override
			public String turn(double degrees) {
				asked.add("turn " + (long) degrees);
				server.add(robotics::turned);
				return null;
			}

			@Override
			public void stop() {
			}

			@Override
			public Result scan(String face) {
				java.util.Map<String, Object> around = new java.util.LinkedHashMap<>();
				for (String each : com.payonel.modularcomputers.device.Face.NAMES) {
					around.put(each, space(each));
				}
				return Result.ok(face == null ? around : around.get(face));
			}

			@Override
			public String fly(double forward, double right, double up) {
				asked.add("fly " + (long) forward + " " + (long) right + " " + (long) up);
				server.add(robotics::arrived);
				return null;
			}

			@Override
			public String walkTo(double x, double y, double z) {
				asked.add("walkTo " + (long) x + " " + (long) y + " " + (long) z);
				at = new long[] {(long) z, (long) -x};
				server.add(robotics::arrived);
				return null;
			}

			@Override
			public String setPosition(long x, long y, long z, int heading) {
				asked.add("setPosition " + x + " " + y + " " + z + " " + heading);
				return null;
			}

			@Override
			public Result position() {
				return Result.ok(java.util.Map.of("x", -at[1], "y", 0L, "z", at[0], "heading", 0L));
			}

			@Override
			public String land(boolean force) {
				asked.add("land");
				server.add(robotics::landed);
				return null;
			}

			@Override
			public Result held(boolean off) {
				return Result.ok(java.util.Map.of("name", "minecraft:iron_pickaxe", "count", 1));
			}

			@Override
			public Result swing(String face) {
				asked.add("swing " + face);
				boolean stuck = bedrockAfter == 0;
				bedrockAfter--;
				server.add(stuck ? () -> robotics.unbreakable("minecraft:bedrock", "", RoboticsDevice.toward(face)) : () -> robotics.broke("minecraft:stone", 1, 0));
				return Result.ok(RoboticsDevice.BREAKING);
			}
		});
		devices.put(Motherboard.exp(GolemLayout.ROBOTICS_LANE), robotics); // (soldered, a golem's)
	}

	/** A shove, as its body says one: a block to its left, turned a quarter. */
	private void shoved() {
		robotics.drifted(java.util.Map.of("x", 1.0, "y", 0.0, "z", 0.0, "heading", 90L));
	}

	/** The manual's sample of evtest at a robot (docs/mcos/dev.md): results and notices, in order, beside the shell that moves it. */
	@Test
	void evtestSaysARobotsResultsAndItsShoves() {
		wallAfter = 1;
		boot();
		type("evtest robotics0 | head -n 7 > /out &\r");
		untilIdle();
		type("R=/sys/class/robotics/robotics0/methods; echo 3 > $R/walk; echo left > $R/turn; echo 5 > $R/walk\r");
		settle(() -> asked.size() == 3);
		untilIdle();
		server.add(this::shoved);
		settle(() -> Files.exists(root().resolve("out")) && !read(root().resolve("out")).isEmpty());
		assertThat(read(root().resolve("out")).lines().skip(1).toList()).containsExactly(
			"Queues: actions (lossless), events (lossy)",
			"Testing ... (interrupt to exit)",
			"2 actions event=walk action=1 ok=true",
			"4 actions event=turn action=3 ok=true",
			"6 actions event=walk action=5 call.args.1=5 call.progress.1=0 call.progress.2=0 call.progress.3=0 face=front name=minecraft:stone ok=false why=blocked",
			"7 events event=notice drift.heading=90 drift.x=1.0 drift.y=0.0 drift.z=0.0 why=shove");
	}

	@Test
	void theWatchProgramSaysWhatTheRobotDoesAndWhatHappensToIt() {
		wallAfter = 1;
		boot();
		file("watch.lua", example("robotics-watch"));
		type("clear; lua /watch.lua &\r");
		untilIdle();
		type("R=/sys/class/robotics/robotics0/methods; echo 3 > $R/walk; echo left > $R/turn; echo 5 > $R/walk\r");
		settle(() -> asked.size() == 3);
		untilIdle();
		server.add(this::shoved);
		settle(() -> screen().contains("turned 90"));
		assertThat(screen()).containsSubsequence("walk: done", "turn: done", "walk: blocked by minecraft:stone at its front", "notice: shove", "  by 1.0 0.0 0.0, turned 90");
	}

	@Test
	void theGotoProgramWalksThroughTheFileAndSaysItArrived() {
		boot();
		file("goto.lua", example("robotics-goto"));
		type("lua /goto.lua 3 -1 > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(asked).containsExactly("walk 3 -1 0");
		assertThat(read(root().resolve("out"))).isEqualTo("arrived\n");
	}

	@Test
	void theGotoProgramSaysWhyItWasBlocked() {
		wallAfter = 0;
		boot();
		file("goto.lua", example("robotics-goto"));
		type("lua /goto.lua 5 > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "1\n");
		assertThat(read(root().resolve("out"))).isEqualTo("blocked minecraft:stone front\n");
	}

	@Test
	void theFlyProgramFliesUpLooksRoundAndLandsBackOnItsLegs() {
		boot();
		file("fly.lua", example("robotics-fly"));
		type("lua /fly.lua 4 > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(asked).containsExactly("fly 0 0 4", "land");
		assertThat(read(root().resolve("out"))).contains("front\tblock\tminecraft:stone\n").endsWith("back on its legs\n");
	}

	@Test
	void theHomeProgramWalksOutSaysWhereAndWalksHome() {
		boot();
		file("home.lua", example("robotics-home"));
		type("lua /home.lua 3 2 > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(asked).containsExactly("walk 3 2 0", "walkTo 0 0 0");
		assertThat(read(root().resolve("out"))).isEqualTo("at 0 0 0, heading 0\nat -2 0 3, heading 0\nat 0 0 0, heading 0\n");
	}

	@Test
	void theGpsProgramTellsTheRobotWhereItIsAndWalksThere() {
		var gps = new com.payonel.modularcomputers.device.GpsCard();
		gps.placeFrom(() -> com.payonel.modularcomputers.device.GpsCard.Place.facing(120, 64, -300, -180));
		devices.put(Motherboard.exp(0), gps);
		boot();
		file("goto.lua", example("gps-goto"));
		type("lua /goto.lua 125 64 -310 > /out; cat /sys/class/gps/gps0/x /sys/class/gps/gps0/y /sys/class/gps/gps0/z /sys/class/gps/gps0/heading >> /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(asked).containsExactly("setPosition 120 64 -300 180", "walkTo 125 64 -310");
		assertThat(read(root().resolve("out"))).isEqualTo("arrived\n120\n64\n-300\n180\n");
	}

	@Test
	void theLaneProgramPushesABlockAlongWalkingAfterItTillItWontMove() {
		var card = new com.payonel.modularcomputers.device.PistonCard(com.payonel.modularcomputers.device.CardKind.PISTON);
		int[] room = {2}; // (a wall two blocks on)
		card.robotIn(() -> robotics, (face, motion) -> {
			asked.add("push " + face.id());
			return room[0]-- > 0 ? com.payonel.modularcomputers.device.RoboticPiston.Moved.DONE : com.payonel.modularcomputers.device.RoboticPiston.Moved.CANNOT_PUSH;
		}, face -> "minecraft:obsidian");
		devices.put(Motherboard.exp(0), card);
		boot();
		file("lane.lua", example("piston-card-lane"));
		type("lua /lane.lua > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(asked).containsExactly("push front", "walk 1 0 0", "push front", "walk 1 0 0", "push front");
		assertThat(read(root().resolve("out"))).isEqualTo("stopped: blocked\npushed it 2 blocks\n");
	}

	@Test
	void theSquareProgramWalksFourSidesTurningRightAfterEach() {
		boot();
		file("square.lua", example("robotics-square"));
		type("lua /square.lua 2 > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(asked).containsExactly("walk 2 0 0", "turn 90", "walk 2 0 0", "turn 90", "walk 2 0 0", "turn 90", "walk 2 0 0", "turn 90");
		assertThat(read(root().resolve("out"))).isEqualTo("back where it started\n");
	}

	@Test
	void theSquareProgramStopsAtAWall() {
		wallAfter = 2;
		boot();
		file("square.lua", example("robotics-square"));
		type("lua /square.lua > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "1\n");
		assertThat(asked).hasSize(5).last().isEqualTo("walk 4 0 0");
		assertThat(Files.exists(root().resolve("out"))).isTrue();
		assertThat(read(root().resolve("out"))).isEqualTo("side 3: blocked minecraft:stone front\n");
	}

	@Test
	void theLookProgramSaysWhatsRoundItFromOneScan() {
		boot();
		file("look.lua", example("robotics-look"));
		type("lua /look.lua > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(read(root().resolve("out"))).isEqualTo("front: block minecraft:stone\nback: air\nleft: air\n"
			+ "right: block minecraft:chest (27 slots)\nup: air\ndown: block minecraft:stone\n");
	}

	@Test
	void theDigProgramBreaksAndWalksInAgainAndAgain() {
		boot();
		file("dig.lua", example("robotics-dig"));
		type("lua /dig.lua 3 > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(asked).containsExactly("swing front", "walk 1 0 0", "swing front", "walk 1 0 0", "swing front", "walk 1 0 0");
		assertThat(read(root().resolve("out"))).isEqualTo("digging with minecraft:iron_pickaxe\ndug 3\n");
	}

	@Test
	void theDigProgramStopsAtWhatWontBreak() {
		bedrockAfter = 1;
		boot();
		file("dig.lua", example("robotics-dig"));
		type("lua /dig.lua > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "1\n");
		assertThat(read(root().resolve("out"))).isEqualTo("digging with minecraft:iron_pickaxe\nstopped after 1: unbreakable\n");
	}

	@Test
	void theThreadsProgramWalksASquareInAThreadWhileTheMainThreadGoesOn() {
		boot();
		file("threads.lua", example("threads-robot"));
		type("lua /threads.lua 1 > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(asked).containsExactly("walk 3 0 0", "turn 90", "walk 3 0 0", "turn 90", "walk 3 0 0", "turn 90", "walk 3 0 0", "turn 90");
		assertThat(read(root().resolve("out"))).as("the main thread's count, then the walker's end").containsPattern("^1s: [0-4] sides walked\n")
			.endsWith("back where it began\n");
	}

	@Test
	void theThreadsProgramSaysWhatStoppedTheWalker() {
		wallAfter = 1;
		boot();
		file("threads.lua", example("threads-robot"));
		type("lua /threads.lua > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(read(root().resolve("out"))).endsWith("stopped: blocked minecraft:stone front\n");
	}
}
