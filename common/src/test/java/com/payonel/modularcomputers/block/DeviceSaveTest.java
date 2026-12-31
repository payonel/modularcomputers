package com.payonel.modularcomputers.block;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.machine.Reads;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A device's saved state goes into the block's NBT and comes back with its types: integers stay integers, floats floats. */
class DeviceSaveTest {
	@Test
	void valuesComeBackAsTheyWere() {
		Map<Object, Object> event = new LinkedHashMap<>();
		event.put("name", "motion");
		event.put("x", 1.5);
		event.put("count", 3L);
		event.put("open", true);
		event.put(2L, "an integer key");
		List<Object> values = new ArrayList<>(Arrays.asList("a", 2L, 2.0, false, event, List.of()));
		Object back = DeviceSave.value(DeviceSave.tag(values));
		assertThat(back).isEqualTo(values);
		assertThat(((List<?>) back).get(1)).isInstanceOf(Long.class);
		assertThat(((List<?>) back).get(2)).isInstanceOf(Double.class);
	}

	@Test
	void nilStaysNil() {
		assertThat(DeviceSave.value(DeviceSave.tag(Arrays.asList("a", null, "c")))).isEqualTo(Arrays.asList("a", null, "c"));
	}

	private static com.payonel.modularcomputers.runtime.Arguments args(Object... values) {
		return new com.payonel.modularcomputers.runtime.Arguments(java.util.Arrays.asList(values));
	}

	/** Saves a card and loads it into another, whose program goes on (what it holds is that program's). */
	private static <C extends com.payonel.modularcomputers.device.Card> C loaded(C card, C made) {
		DeviceSave.restore(DeviceSave.tag(card.saved()), made);
		assertThat(made.kept()).isTrue();
		made.accepting(true);
		return made;
	}

	/**
	 * A card's log is saved with it (the user's): what nobody pulled yet is there after a load, and
	 * an entry marks its block changed, or its chunk wouldn't be written.
	 */
	@Test
	void anOperatorCardsLogOutlastsASave() {
		var card = new com.payonel.modularcomputers.device.OperatorCard();
		int[] marked = {0};
		card.onChange(() -> marked[0]++);
		card.accepting(true);
		card.runWith(command -> new com.payonel.modularcomputers.device.OperatorCard.Outcome(1, 1000, "Set the time to 1000\n", "commands.time.set.absolute"));
		card.command(args("time set day"));
		card.command(args("time set night"));
		assertThat(marked[0]).as("each entry marks its block changed").isEqualTo(2);
		var after = loaded(card, new com.payonel.modularcomputers.device.OperatorCard());
		assertThat(Reads.waiting(after)).isTrue();
		assertThat(Reads.event(after)).isEqualTo(java.util.Map.of("event", "command", "command", "time set day",
			"successes", 1L, "result", 1000L, "message", "Set the time to 1000\n", "key", "commands.time.set.absolute"));
		assertThat(((java.util.Map<?, ?>) Reads.event(after)).get("command")).isEqualTo("time set night");
		assertThat(Reads.any(after)).isNull();
	}

	/** What a sound card has queued, its format and its event outlast a save (none did: a program waiting for room waited for ever, seen failing). */
	@Test
	void whatASoundCardPlaysOutlastsASave() {
		var card = new com.payonel.modularcomputers.device.SoundCard();
		card.accepting(true);
		card.setFormat(args(java.util.Map.of("rate", 44100L, "encoding", "s16le", "channels", 2L)));
		byte[] noise = new byte[44100 * 4]; // (all it holds, more than one string of NBT's can)
		new java.util.Random(1).nextBytes(noise);
		assertThat(card.write(args(new String(noise, java.nio.charset.StandardCharsets.ISO_8859_1))).first()).isEqualTo((long) noise.length);
		var played = new java.io.ByteArrayOutputStream();
		for (int tick = 0; tick < 12; tick++) {
			played.writeBytes(card.play(tick));
		}
		var after = loaded(card, new com.payonel.modularcomputers.device.SoundCard());
		assertThat(after.getFormat(args()).first()).isEqualTo(card.getFormat(args()).first());
		assertThat(((java.util.Map<?, ?>) Reads.event(after)).get("event")).as("down to half, before the save").isEqualTo("buffer");
		after.accepting(true);
		byte[] out;
		for (int tick = 500; (out = after.play(tick)) != null; tick++) {
			played.writeBytes(out);
		}
		assertThat(played.toByteArray()).as("every byte, in order").isEqualTo(noise);
		assertThat(((java.util.Map<?, ?>) Reads.event(after)).get("used")).isEqualTo(0L);
	}

	/** And a network card's traffic, beside its frames. */
	@Test
	void aNetworkCardsTrafficOutlastsASave() {
		var card = new com.payonel.modularcomputers.device.NetworkCard(com.payonel.modularcomputers.device.CardKind.NETWORK);
		int[] marked = {0};
		card.onChange(() -> marked[0]++);
		card.accepting(true);
		card.broadcast(args("hi"));
		assertThat(marked[0]).isPositive();
		var after = loaded(card, new com.payonel.modularcomputers.device.NetworkCard(com.payonel.modularcomputers.device.CardKind.NETWORK));
		assertThat(Reads.event(after)).isEqualTo(java.util.Map.of("event", "broadcast", "bytes", 2L, "took", 0L, "ok", true));
		assertThat(Reads.any(after)).isNull();
		assertThat(Reads.raw(after, "data")).as("its frames are apart").isNull();
	}

	/** And an internet card's, an entry still on its way to the log too (a request's end, before the card's next tick). */
	@Test
	@org.junit.jupiter.api.parallel.ResourceLock("InternetCard.policy")
	void anInternetCardsLogOutlastsASave() throws Exception {
		com.payonel.modularcomputers.device.InternetCard.policyFrom(() -> new com.payonel.modularcomputers.internet.InternetPolicy(true, java.util.List.of("127.0.0.1"), java.util.List.of()));
		try (var closed = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
			String url = "http://127.0.0.1:" + closed.getLocalPort() + "/";
			closed.close(); // (nobody listens: its requests fail)
			var card = new com.payonel.modularcomputers.device.InternetCard();
			card.accepting(true);
			for (int i = 1; i <= 2; i++) {
				var page = (com.payonel.modularcomputers.device.InternetCard.Request) card.request(args(url + i)).first();
				long deadline = System.currentTimeMillis() + 10_000;
				while (page.queues().stream().noneMatch(com.payonel.modularcomputers.bus.DeviceQueue::ready)) {
					assertThat(System.currentTimeMillis()).isLessThan(deadline);
					Thread.sleep(5);
				}
				if (i == 1) {
					card.tick(); // (the first in the log; the second still on its way)
				}
			}
			var after = loaded(card, new com.payonel.modularcomputers.device.InternetCard());
			for (int i = 1; i <= 2; i++) {
				var entry = (java.util.Map<?, ?>) Reads.event(after);
				assertThat(entry.get("url")).isEqualTo(url + i);
				assertThat(entry.get("why")).isEqualTo("network");
				assertThat(((java.util.Map<?, ?>) entry.get("call")).get("args")).isEqualTo(java.util.List.of(url + i));
			}
			assertThat(Reads.any(after)).isNull();
		} finally {
			com.payonel.modularcomputers.device.InternetCard.policyFrom(() -> com.payonel.modularcomputers.internet.InternetPolicy.DEFAULT);
		}
	}
}
