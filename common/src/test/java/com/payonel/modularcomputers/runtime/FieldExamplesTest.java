package com.payonel.modularcomputers.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.device.FieldCard;
import com.payonel.modularcomputers.machine.Motherboard;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The energy field card's manual programs (docs/examples/field-*.lua), on a computer whose card
 * works a stand-in projector: a pig and a player near, each move arriving a tick later, or blocked
 * where a ceiling is.
 */
class FieldExamplesTest extends McosHarness {
	private final FieldCard card = new FieldCard();
	/** What the projector was asked, in order. */
	private final List<String> asked = new ArrayList<>();
	private List<Object> near = List.of(Map.of("kind", "entity", "id", "a", "name", "minecraft:pig", "at", Map.of("forward", 1.0, "right", 0.0, "up", 0.0)),
		Map.of("kind", "entity", "id", "b", "name", "minecraft:player", "at", Map.of("forward", 2.0, "right", 1.0, "up", 0.5)));
	private boolean ceiling;
	/** What it holds (null: nothing). */
	private Map<String, Object> held;

	FieldExamplesTest() {
		card.projectorIn(new FieldCard.Projector() {
			@Override
			public Result scan(double range) {
				return Result.ok(near);
			}

			@Override
			public Result capture(String id, double[] at) {
				asked.add("capture " + id);
				held = Map.of("name", "minecraft:player", "id", "b", "at", Map.of("forward", 2.0, "right", 1.0, "up", 0.5));
				return Result.ok(id.equals("a") ? "minecraft:pig" : "minecraft:player");
			}

			@Override
			public Result move(double forward, double right, double up) {
				asked.add("move " + (long) forward + " " + (long) right + " " + (long) up);
				boolean stopped = ceiling;
				server.add(stopped ? () -> card.blocked("minecraft:stone", "up") : card::arrived);
				return Result.ok(true);
			}

			@Override
			public void stop() {
			}

			@Override
			public void release() {
				asked.add("release");
			}

			@Override
			public Map<String, Object> where() {
				return held;
			}

			@Override
			public String check() {
				return null;
			}
		});
		devices.put(Motherboard.exp(1), card);
	}

	/** Its files in /sys say what it holds and where, - when it holds nothing; its get the same, a place in at as scan's things (the user's). */
	@Test
	void itsFilesInSysAndItsGetSayWhatItHoldsAndWhere() {
		file("get.lua", """
			local field = assert(require("devices").open("field0"))
			local function put(name, now)
			  local out = io.open(name, "w")
			  out:write(table.concat({now.state, tostring(now.name), tostring(now.id), now.at and now.at.forward .. " " .. now.at.right .. " " .. now.at.up or "nil"}, ","))
			  out:close()
			end
			put("/idle", field.get())
			assert(field.capture("b"))
			put("/held", field.get())
			""");
		boot();
		type("cd /sys/class/field/field0; cat state held/name held/id held/at > /one; lua /get.lua 2> /err; cat state held/name held/id held/at > /two; touch /done\r");
		untilFile(root().resolve("done"), "");
		assertThat(read(root().resolve("err"))).isEmpty();
		assertThat(read(root().resolve("idle"))).isEqualTo("idle,nil,nil,nil");
		assertThat(read(root().resolve("held"))).isEqualTo("holding,minecraft:player,b,2.0 1.0 0.5");
		assertThat(read(root().resolve("one"))).isEqualTo("idle\n-\n-\n-\n");
		assertThat(read(root().resolve("two"))).isEqualTo("holding\nminecraft:player\nb\n2.0 1.0 0.5\n");
	}

	@Test
	void theLiftProgramCarriesThePlayerUpAndOver() {
		boot();
		file("lift.lua", example("field-lift"));
		type("lua /lift.lua 2 > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "0\n");
		assertThat(asked).containsExactly("capture b", "move 0 0 8", "move 2 0 0", "release");
		assertThat(read(root().resolve("out"))).isEqualTo("lifted minecraft:player 2 floor(s)\n");
	}

	@Test
	void theLiftProgramLetsGoWhenStopped() {
		ceiling = true;
		boot();
		file("lift.lua", example("field-lift"));
		type("lua /lift.lua > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "1\n");
		assertThat(asked).containsExactly("capture b", "move 0 0 4", "release");
		assertThat(read(root().resolve("out"))).isEqualTo("blocked minecraft:stone up\n");
	}

	@Test
	void theLiftProgramSaysWhenNoOnesNear() {
		near = List.of();
		boot();
		file("lift.lua", example("field-lift"));
		type("lua /lift.lua > /out; echo $? > /status\r");
		untilFile(root().resolve("status"), "1\n");
		assertThat(read(root().resolve("out"))).isEqualTo("no one near\n");
	}
}
