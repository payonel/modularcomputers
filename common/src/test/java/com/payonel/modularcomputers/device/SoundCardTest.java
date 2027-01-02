package com.payonel.modularcomputers.device;

import static org.assertj.core.api.Assertions.assertThat;

import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.machine.Reads;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The Sound Card's DAC: its formats and their decoding, its buffer's handshake, and its playing by game time. */
class SoundCardTest {
	/** Samples ADPCM takes to grow its step from the smallest to a loud sound's. */
	private static final int RAMP = 32;

	private static Arguments args(Object... values) {
		return new Arguments(List.of(values));
	}

	private static String bytes(int length) {
		return "x".repeat(length);
	}

	@Test
	void imaAdpcmDecodesWhatItEncodesCloselyAndABlockHoldsItsHeadersSampleAndTwoACodeByte() {
		short[] sine = new short[ImaAdpcm.samplesPerBlock(256, 1)];
		for (int i = 0; i < sine.length; i++) {
			sine[i] = (short) (Math.sin(i / 8.0) * 12000);
		}
		byte[] block = ImaAdpcm.encodeMono(sine);
		assertThat(block).hasSize(256);
		short[] back = ImaAdpcm.decode(block, 0, 256, 1)[0];
		assertThat(back).hasSize(505);
		assertThat(back[0]).as("the header's sample, exactly").isEqualTo(sine[0]);
		for (int i = RAMP; i < sine.length; i++) { // (its step starts at its smallest, and grows to the sound)
			assertThat(Math.abs(back[i] - sine[i])).as("sample " + i).isLessThan(1500);
		}
	}

	@Test
	void aStereoAdpcmBlockTakesFourBytesOfEachChannelInTurn() {
		short[] left = new short[17];
		short[] right = new short[17];
		for (int i = 0; i < left.length; i++) {
			left[i] = (short) (i * 300);
			right[i] = (short) (-i * 300);
		}
		byte[] l = ImaAdpcm.encodeMono(left);
		byte[] r = ImaAdpcm.encodeMono(right);
		byte[] block = new byte[2 * ImaAdpcm.HEADER + 16];
		System.arraycopy(l, 0, block, 0, ImaAdpcm.HEADER);
		System.arraycopy(r, 0, block, ImaAdpcm.HEADER, ImaAdpcm.HEADER);
		for (int group = 0; group < 2; group++) { // 8 codes (4 bytes) of the left, then of the right
			System.arraycopy(l, ImaAdpcm.HEADER + 4 * group, block, 2 * ImaAdpcm.HEADER + 8 * group, 4);
			System.arraycopy(r, ImaAdpcm.HEADER + 4 * group, block, 2 * ImaAdpcm.HEADER + 8 * group + 4, 4);
		}
		short[][] both = ImaAdpcm.decode(block, 0, block.length, 2);
		assertThat(both[0]).isEqualTo(ImaAdpcm.decode(l, 0, l.length, 1)[0]);
		assertThat(both[1]).isEqualTo(ImaAdpcm.decode(r, 0, r.length, 1)[0]);
	}

	@Test
	void itPowersOnAtItsDefaultFormatWhateverAProgramSetBefore() {
		SoundCard card = new SoundCard();
		assertThat(card.setFormat(args(Map.of("rate", 44100, "encoding", "s16le", "channels", 2))).failed()).isFalse();
		card.powerOff();
		assertThat(card.getFormat(args()).first()).isEqualTo(new SoundCard().getFormat(args()).first());
		assertThat(card.write(args(bytes(8000))).first()).as("its buffer a second of that format").isEqualTo(8000L);
		assertThat(card.write(args(bytes(1))).first()).isEqualTo(0L);
	}

	/** Its volume is a percentage, kept as its state is, until its power goes. */
	@Test
	void itsVolumeIsAPercentageKeptWithItsState() {
		SoundCard card = new SoundCard();
		assertThat(card.getVolume(args()).first()).isEqualTo(100L);
		assertThat(card.setVolume(args(40L)).first()).isEqualTo(40L);
		assertThat(card.setVolume(args(400L)).first()).as("at most").isEqualTo(100L);
		assertThat(card.setVolume(args(-1L)).first()).as("at least").isEqualTo(0L);
		card.setVolume(args(40L));
		card.reset(args());
		card.setFormat(args(Map.of("rate", 22050L)));
		SoundCard loaded = new SoundCard();
		loaded.restore(card.saved());
		assertThat(loaded.getVolume(args()).first()).as("over a reset, a new format and a save").isEqualTo(40L);
		loaded.powerOff();
		assertThat(loaded.getVolume(args()).first()).isEqualTo(100L);
	}

	/** Silent, it plays on unheard; turned up, it begins to be heard there. */
	@Test
	void itBeginsToBeHeardAsItStartsOrIsTurnedUp() {
		SoundCard card = new SoundCard();
		card.accepting(true);
		card.setVolume(args(0L));
		card.write(args(bytes(4000)));
		assertThat(card.play(1)).as("it plays all the same, by game time").isNotNull();
		assertThat(card.begins()).isFalse();
		card.setVolume(args(10L));
		card.play(2);
		assertThat(card.begins()).isTrue();
		card.play(3);
		assertThat(card.begins()).as("once").isFalse();
	}

	@Test
	void pcmDecodesToSixteenBitsAChannel() {
		assertThat(new SoundFormat(8000, SoundFormat.U8, 1, 0).decode(new byte[] {(byte) 128, (byte) 255, 0})[0])
			.containsExactly(0, 127 << 8, -128 << 8);
		short[][] stereo = new SoundFormat(8000, SoundFormat.S16LE, 2, 0).decode(new byte[] {1, 0, (byte) 0xFF, (byte) 0xFF});
		assertThat(stereo[0]).containsExactly(1);
		assertThat(stereo[1]).containsExactly(-1);
	}

	@Test
	void itStartsAtOssDefaultsAndRefusesWhatItCantPlay() {
		SoundCard card = new SoundCard();
		assertThat(card.format()).isEqualTo(SoundFormat.DEFAULT);
		assertThat(card.setFormat(args(Map.of("rate", 12345L))).failure().table()).isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", 12345L, "expected", "rate"));
		assertThat(card.setFormat(args(Map.of("encoding", "mp3"))).failure().table()).isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", "mp3", "expected", "encoding"));
		assertThat(card.setFormat(args(Map.of("channels", 3L))).failure().table()).isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", 3L, "expected", "channels"));
		assertThat(card.setFormat(args(Map.of("encoding", SoundFormat.IMA_ADPCM, "block", 3L))).failure().table()).isEqualTo(java.util.Map.of("why", "bad_argument", "argument", 1L, "value", 3L, "expected", "block"));
		assertThat(card.setFormat(args(Map.of("encoding", SoundFormat.IMA_ADPCM))).failed()).isFalse();
		assertThat(card.format().block()).as("a block size if none is said").isEqualTo(SoundFormat.DEFAULT_BLOCK);
	}

	/** A card a program runs on. */
	private static SoundCard running() {
		SoundCard card = new SoundCard();
		card.accepting(true);
		return card;
	}

	/** Its next event as {used, capacity} (null: none); it says {@code buffer}. */
	private static List<Long> said(SoundCard card) {
		if (!(Reads.event(card) instanceof Map<?, ?> event)) {
			return null;
		}
		assertThat(event.get("event")).isEqualTo("buffer");
		return List.of((Long) event.get("used"), (Long) event.get("capacity"));
	}

	/** The user's, 2026-12-31: said as it's played down to half and as it runs out, whoever asked for what. */
	@Test
	void itSaysHowFullItsBufferIsAsItsPlayedDownToHalfAndAsItRunsOut() {
		SoundCard card = running(); // 8000 bytes a second: its buffer holds a second
		assertThat(card.write(args(bytes(6000))).first()).isEqualTo(6000L);
		assertThat(card.write(args(bytes(6000))).first()).as("what fits").isEqualTo(2000L);
		assertThat(card.play(0)).as("a tick's worth").hasSize(400);
		card.play(9);
		assertThat(said(card)).as("4000 left of 8000 is half").isEqualTo(List.of(4000L, 8000L));
		card.play(10);
		card.play(18);
		assertThat(Reads.waiting(card)).as("said once, not each tick below half").isFalse();
		card.play(19);
		assertThat(said(card)).as("it ran out").isEqualTo(List.of(0L, 8000L));
		card.play(20);
		assertThat(Reads.waiting(card)).as("nothing to play, nothing to say").isFalse();
	}

	@Test
	void onlyItsLastEventWaitsAndSaysOneWasLost() {
		SoundCard card = running();
		card.write(args(bytes(8000)));
		card.play(0);
		card.play(10);
		card.play(20);
		assertThat(card.queues().getFirst().capacity()).isEqualTo(1);
		assertThat(Reads.event(card)).isEqualTo(Map.of("event", "buffer", "used", 0L, "capacity", 8000L, "lost", 1L));
		assertThat(Reads.waiting(card)).isFalse();
		card.write(args(bytes(8000)));
		card.play(21);
		card.play(60);
		assertThat(said(card)).as("down to half and out in one tick: one event").isEqualTo(List.of(0L, 8000L));
	}

	@Test
	void aSoundShorterThanHalfSaysOnlyThatItRanOut() {
		SoundCard card = running();
		card.write(args(bytes(1000)));
		card.play(0);
		card.play(1);
		assertThat(Reads.waiting(card)).isFalse();
		card.play(2);
		assertThat(said(card)).isEqualTo(List.of(0L, 8000L));
	}

	@Test
	void aResetOrANewFormatEmptiesItAndSaysSoOnlyWhenItHadSomething() {
		SoundCard card = running();
		card.reset(args());
		assertThat(Reads.waiting(card)).as("nothing was queued").isFalse();
		card.write(args(bytes(8000)));
		card.reset(args());
		assertThat(said(card)).isEqualTo(List.of(0L, 8000L));
		card.write(args(bytes(8000)));
		card.setFormat(args(Map.of("rate", 11025L)));
		assertThat(said(card)).as("the new one's buffer").isEqualTo(List.of(0L, 11025L));
	}

	@Test
	void itPlaysByGameTimeWholeUnitsAndSyncSaysWhetherAllHasPlayed() {
		SoundCard card = running();
		card.setFormat(args(Map.of("rate", 22050L, "encoding", SoundFormat.S16LE, "channels", 2L)));
		card.write(args(bytes(4 * 2205))); // a tenth of a second
		assertThat(card.sync(args()).first()).as("still playing").isEqualTo(false);
		assertThat(card.play(100)).as("a twentieth of a second, whole frames").hasSize(4 * 1102);
		assertThat(card.playing()).isTrue();
		assertThat(card.play(101).length + 4 * 1102).as("the rest by the next tick").isEqualTo(4 * 2205);
		assertThat(said(card)).as("it ran out").isEqualTo(List.of(0L, 4L * 22050));
		assertThat(card.sync(args()).first()).as("all played").isEqualTo(true);
		assertThat(card.play(102)).isNull();
		assertThat(card.playing()).isFalse();
	}

	/** Running out is said whatever was called since: a write that fits doesn't end another's wait for the end. */
	@Test
	void aWriteAfterASyncDoesntKeepItFromSayingItRanOut() {
		SoundCard card = running();
		card.write(args(bytes(400)));
		assertThat(card.sync(args()).first()).isEqualTo(false);
		card.write(args(bytes(400)));
		card.play(0);
		card.play(1);
		assertThat(said(card)).isEqualTo(List.of(0L, 8000L));
	}

	/** Its computer's chunk unloaded, a card in a hub still loaded plays on, and its saved program hears of it. */
	@Test
	void itPlaysOutWhileItsComputerIsUnloadedAndItsProgramHearsOfIt() {
		SoundCard card = running();
		card.write(args(bytes(400)));
		card.suspend();
		card.play(0);
		assertThat(card.kept()).isTrue();
		assertThat(said(card)).isEqualTo(List.of(0L, 8000L));
		card.accepting(false);
		card.write(args(bytes(400)));
		card.play(1);
		assertThat(Reads.waiting(card)).as("no program: nothing said").isFalse();
	}

	@Test
	void theSameFormatKeepsWhatsQueuedAndANewOneDropsIt() {
		SoundCard card = new SoundCard();
		card.write(args(bytes(100)));
		card.setFormat(args(Map.of("rate", 8000L)));
		assertThat(card.getDelay(args()).first()).isEqualTo(100L);
		card.setFormat(args(Map.of("rate", 11025L)));
		assertThat(card.getDelay(args()).first()).isEqualTo(0L);
	}
}
