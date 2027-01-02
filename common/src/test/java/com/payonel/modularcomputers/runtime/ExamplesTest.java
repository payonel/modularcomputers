package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.machine.Motherboard;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The manual's programs (docs/examples), each run on a computer with the devices it uses, as a
 * player would copy one: every example in the manual is run here (or, for a device only a world
 * makes, by a game test), so none can drift from what the devices do.
 */
class ExamplesTest extends McosHarness {
	@Test
	void theManualsBlinkProgramTurnsAFaceOnAndOffForever() {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		boot();
		file("blink.lua", example("redstone-blink"));
		type("lua /blink.lua &\r");
		settle(() -> card.output(0) == 15);
		settle(() -> card.output(0) == 0);
		settle(() -> card.output(0) == 15); // (and again: it never ends)
	}

	@Test
	void theManualsMirrorProgramCopiesTheWestInputToTheEastOutputAsItChanges() {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		boot();
		file("mirror.lua", example("redstone-mirror"));
		type("lua /mirror.lua &\r");
		untilIdle();
		server.add(() -> card.sense(3, 9)); // right: 9 comes in
		settle(() -> card.output(2) == 9); // left: 9 goes out
		server.add(() -> card.sense(3, 4));
		settle(() -> card.output(2) == 4);
	}

	@Test
	void theManualsMotionAlarmProgramSoundsWhenSomethingMoves() {
		com.payonel.modularcomputers.device.MotionSensorCard motion = new com.payonel.modularcomputers.device.MotionSensorCard();
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(0), motion);
		devices.put(Motherboard.exp(1), card);
		boot();
		// (a long pulse, so the alarm is still on when the test looks)
		file("alarm.lua", example("motion-alarm").replace("local PULSE = 1 ", "local PULSE = 600 "));
		type("lua /alarm.lua > /tmp/out &\r");
		untilIdle();
		assertThat(card.output(0)).as("quiet until something moves").isZero();
		server.add(() -> motion.sense(Map.of("event", "motion", "name", "minecraft:pig", "at", Map.of("forward", 1.5, "right", -3.0, "up", 0.0))));
		settle(() -> card.output(0) == 15);
	}

	/**
	 * The service tutorial's daemon: a loop forever, sleeping between lines, until rc stops it; its
	 * SIGTERM handler ends the loop at once (the sleep returns early), so its last line is its own
	 * and not rc's SIGKILL five seconds on.
	 */
	@Test
	void theTickerServiceLoopsAndSleepsUntilRcStopsItAndItsLoopEndsCleanly() {
		boot();
		file("home/ticker.lua", example("service-ticker"));
		file("etc/rc.d/ticker", example("service-ticker-rc"));
		java.nio.file.Path log = root().resolve("home/ticker.log");
		type("rc ticker start\r");
		settle(() -> java.nio.file.Files.exists(log) && read(log).contains(" tick 2\n"));
		untilIdle();
		type("rc ticker stop; rc ticker status; echo $? > /status\r");
		untilFile(root().resolve("status"), "3\n"); // (LSB's "not running")
		assertThat(read(log)).as("started, its ticks, then its own last line").containsPattern("started, a line every 2 seconds\n(.* tick \\d+\n)+.* stopped after \\d+ ticks\n$");
	}

	/**
	 * The manual's three layers, each the same job (the lever on the right follows to the lamp on the
	 * left): layer 2 through mcos's sys (a file, its poll and its ioctls), layer 3 through the devices
	 * library (layer 1, an OS of its own, is OwnOsExamplesTest's).
	 */
	@Test
	void theSysLayersLampFollowsTheLever() {
		lampFollows("layers-sys");
	}

	@Test
	void theDevicesLayersLampFollowsTheLever() {
		lampFollows("layers-devices");
	}

	private void lampFollows(String program) {
		com.payonel.modularcomputers.device.RedstoneCard card = new com.payonel.modularcomputers.device.RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		boot();
		file("lamp.lua", example(program));
		type("lua /lamp.lua > /dev/null &\r");
		untilIdle(); // (waiting on the card: a disk file shows its writes only at close, so no output to wait for)
		server.add(() -> card.sense(3, 15)); // right: the lever on
		settle(() -> card.output(2) == 15); // left: the lamp lit
		server.add(() -> card.sense(3, 0));
		settle(() -> card.output(2) == 0);
	}
}
