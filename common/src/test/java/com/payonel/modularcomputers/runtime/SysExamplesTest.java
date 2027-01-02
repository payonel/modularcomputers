package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.device.RedstoneCard;
import com.payonel.modularcomputers.machine.Motherboard;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** The sys guide's programs (docs/examples/sys-*), each run as a player would run it. */
class SysExamplesTest extends McosHarness {
	private RedstoneCard card() {
		RedstoneCard card = new RedstoneCard();
		devices.put(Motherboard.exp(0), card);
		return card;
	}

	/** Runs an example with these arguments, as {@code lua /program.lua ...}, its words in files. */
	private void start(String example, String arguments) {
		file("program.lua", example(example));
		type("lua /program.lua " + arguments + " > /out 2> /err; echo $? > /status\r");
	}

	private void ends(String status, String out) {
		untilFile(root().resolve("status"), status + "\n");
		assertThat(read(root().resolve("out"))).as(() -> "what it said; its errors: " + read(root().resolve("err"))).isEqualTo(out);
	}

	@Test
	void copyCopiesAFileAndSaysWhatWentWrong() {
		boot();
		String text = "0123456789".repeat(1000); // (more than a read gives)
		file("from.txt", text);
		start("sys-copy", "/from.txt /to.txt");
		ends("0", "10000 bytes\n");
		assertThat(read(root().resolve("to.txt"))).isEqualTo(text);
		type("lua /program.lua /missing /to.txt 2> /err2; echo $? > /status2\r");
		untilFile(root().resolve("status2"), "1\n");
		assertThat(read(root().resolve("err2"))).isEqualTo("sys-copy: No such file or directory (ENOENT)\n");
	}

	@Test
	void pipeCountsTheLinesACommandPrints() {
		boot();
		file("three.txt", "a\nb\nc\n");
		start("sys-pipe", "cat /three.txt");
		ends("0", "3 lines, exited 0\n");
	}

	@Test
	void eitherHearsTheLeverTheKeyboardAndTheTime() {
		RedstoneCard card = card();
		boot();
		start("sys-either", "3000");
		untilIdle();
		server.add(() -> card.sense(0, 15)); // (front: not the lever, so it goes on waiting)
		untilIdle();
		server.add(() -> card.sense(3, 15)); // right
		ends("0", "the lever\n");
		type("lua /program.lua 3000 > /out2\r");
		untilIdle();
		type("\r");
		untilFile(root().resolve("out2"), "a line\n");
		type("lua /program.lua 0.1 > /out3\r");
		untilFile(root().resolve("out3"), "nobody came\n");
	}

	@Test
	void busyWorksTillEnterIsPressed() {
		boot();
		Path out = root().resolve("out");
		start("sys-busy", "");
		settle(() -> java.nio.file.Files.exists(out)); // (made as it starts: its words come as it ends)
		type("\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(read(out)).containsPattern("^counting primes.*\n\\d+ primes up to \\d+\n$");
	}

	@Test
	void tidyPutsItsLampOutHoweverItsStopped() {
		RedstoneCard card = card();
		boot();
		start("sys-tidy", "");
		settle(() -> card.output(0) == 15);
		untilIdle();
		type("\u0003");
		ends("0", "lit: Ctrl+C puts it out\nstopped by SIGINT\n");
		assertThat(card.output(0)).isZero();
		type("lua /program.lua > /out &\r");
		settle(() -> card.output(0) == 15);
		untilIdle();
		type("kill $!\r");
		settle(() -> card.output(0) == 0);
	}
}
