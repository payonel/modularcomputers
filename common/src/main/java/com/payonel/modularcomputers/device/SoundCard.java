package com.payonel.modularcomputers.device;

import com.payonel.modularcomputers.bus.BusPower;
import com.payonel.modularcomputers.bus.InterruptLine;
import com.payonel.modularcomputers.runtime.Arguments;
import com.payonel.modularcomputers.runtime.Method;
import com.payonel.modularcomputers.runtime.Result;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A sound card (user design, 2026-10-24: a DAC): programs write samples to its buffer
 * and it plays them at its format's rate, as a real card's DAC plays what DMA hands it. It decodes
 * IMA ADPCM itself (a Sound Blaster did). Its buffer holds {@link #BUFFER_SECONDS}; a write takes
 * what fits and says how much (a handshake: nothing dropped). It says how full its buffer is as it plays
 * down to half, and as it runs out (the user's, 2026-12-31), as a Sound Blaster interrupts at the half and
 * the end of its buffer: an event, of which only the last waits, so whoever was refused a write or waits
 * for the end tries again. It plays by game time: each tick it releases what's due
 * ({@link #play}), which its block sends to the players near it; mono comes from its block, stereo
 * from two speakers, its left and right. Its volume is a real card's mixer's.
 */
public final class SoundCard extends Card {
	/** What its buffer holds, in seconds of the format. */
	public static final double BUFFER_SECONDS = 1.0;
	/** Its loudest, in percent: its samples as written, as it powers on. */
	public static final int LOUDEST = 100;
	/** Game ticks a second. */
	private static final int TICKS_PER_SECOND = 20;
	/** Its event: how full its buffer is, as it's played down to half and as it runs out. */
	public static final String BUFFER = "buffer";
	/** The most characters of what's queued a saved string holds: NBT's take 65535 bytes, and a character up to two. */
	private static final int SAVED_PIECE = 16 << 10;
	private final InterruptLine line = new InterruptLine();
	private final DeviceQueues queues = new DeviceQueues(com.payonel.modularcomputers.bus.DeviceType.SOUND, line, this::changed, this::isAccepting)
		.withLatest("how full its buffer is, as it's played down to half and as it runs out: {seq, event = \"buffer\", used, capacity}, in bytes; only the last waits");
	private final BusPower power = new BusPower(() -> com.payonel.modularcomputers.config.ModConfig.draws().soundCard());
	private SoundFormat format = SoundFormat.DEFAULT;
	private byte[] buffer = new byte[capacity(format)];
	private int start;
	private int buffered;
	/** The game time it's played up to, or -1: not playing. */
	private long playedTo = -1;
	/** How loud it plays, 0 to {@link #LOUDEST}. */
	private int volume = LOUDEST;
	/** Whether it can be heard (playing, its volume up), and whether that began as it last played. */
	private boolean sounding;
	private boolean begins;
	/** Bytes due but not yet a whole unit. */
	private double due;

	public SoundCard() {
		super(CardKind.SOUND);
	}

	private static int capacity(SoundFormat format) {
		int units = Math.max(2, (int) (format.bytesPerSecond() * BUFFER_SECONDS / format.unit()));
		return units * format.unit();
	}

	public SoundFormat format() {
		return format;
	}

	/** It's playing: what it released has gone on without a gap. */
	public boolean playing() {
		return playedTo >= 0;
	}

	/** How loud it plays, 0 to 1: its samples' part. */
	public double volume() {
		return volume / (double) LOUDEST;
	}

	/** What it played last is where it begins to be heard: after a silence, or its volume up from none. */
	public boolean begins() {
		return begins;
	}

	private int room() {
		return buffer.length - buffered;
	}

	/** What's due by game time {@code now}, whole units, out of its buffer: what players hear next; null for nothing. */
	public byte[] play(long now) {
		begins = false;
		if (buffered < format.unit()) {
			sounding = false;
			playedTo = -1;
			due = 0;
			return null;
		}
		long elapsed = playedTo < 0 ? 1 : now - playedTo;
		playedTo = now;
		due += elapsed * format.bytesPerSecond() / TICKS_PER_SECOND;
		int units = (int) Math.min(due / format.unit(), buffered / format.unit());
		if (units == 0) {
			return null;
		}
		byte[] out = new byte[units * format.unit()];
		for (int i = 0; i < out.length; i++) {
			out[i] = buffer[(start + i) % buffer.length];
		}
		begins = !sounding && volume > 0;
		sounding = volume > 0;
		int before = buffered;
		start = (start + out.length) % buffer.length;
		buffered -= out.length;
		due = buffered < format.unit() ? 0 : due - out.length;
		int half = buffer.length / 2;
		if (before > half && buffered <= half || buffered < format.unit()) { // (it had a unit, or nothing was due: it ran out now)
			say();
		}
		changed(); // (what's queued is saved)
		return out;
	}

	/** Says how full its buffer is now. */
	private void say() {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("event", BUFFER);
		event.put("used", (long) buffered);
		event.put("capacity", (long) buffer.length);
		queues.state(event);
	}

	@Method(doc = "setFormat({rate, encoding, channels, block}): what it plays (any left out stay): rate 8000, 11025, 22050 or 44100; encoding \"u8\", \"s16le\" or \"ima_adpcm\"; channels 1 or 2; block, an ADPCM block's bytes (WAV's block align). What's buffered goes")
	public Result setFormat(Arguments args) {
		Map<?, ?> table = args.checkTable(0);
		SoundFormat next = new SoundFormat(
			table.get("rate") instanceof Number rate ? rate.intValue() : format.rate(),
			table.get("encoding") instanceof String encoding ? encoding : format.encoding(),
			table.get("channels") instanceof Number channels ? channels.intValue() : format.channels(),
			table.get("block") instanceof Number block ? block.intValue()
				: (table.get("encoding") instanceof String encoding && encoding.equals(SoundFormat.IMA_ADPCM) && format.block() == 0
					? SoundFormat.DEFAULT_BLOCK * (table.get("channels") instanceof Number channels ? channels.intValue() : format.channels()) : format.block()));
		if (!next.encoding().equals(SoundFormat.IMA_ADPCM)) {
			next = new SoundFormat(next.rate(), next.encoding(), next.channels(), 0);
		}
		com.payonel.modularcomputers.runtime.Failure invalid = next.invalid();
		if (invalid != null) {
			return Result.fail(invalid);
		} else if (next.equals(format)) {
			return Result.ok(); // (the same: what's queued plays on)
		}
		format = next;
		buffer = new byte[capacity(format)];
		drop();
		return Result.ok();
	}

	@Method(doc = "getFormat(): {rate, encoding, channels, block}")
	public Result getFormat(Arguments args) {
		return Result.ok(table(format));
	}

	private static Map<String, Object> table(SoundFormat format) {
		Map<String, Object> table = new LinkedHashMap<>();
		table.put("rate", (long) format.rate());
		table.put("encoding", format.encoding());
		table.put("channels", (long) format.channels());
		table.put("block", (long) format.block());
		return table;
	}

	@Method(doc = "setVolume(percent): how loud it plays, 0 (silent) to 100 (its samples as written, as it powers on), what's queued too; returns what it's set to")
	public Result setVolume(Arguments args) {
		volume = (int) Math.clamp(args.checkInteger(0), 0, LOUDEST);
		changed(); // (it's kept with the card's state)
		return Result.ok((long) volume);
	}

	@Method(doc = "getVolume(): how loud it plays, in percent")
	public Result getVolume(Arguments args) {
		return Result.ok((long) volume);
	}

	@Method(doc = "write(data): queues bytes to play; returns how many it took (fewer, or 0, when its buffer is full: its events say when it's played down to half)")
	public Result write(Arguments args) {
		String data = args.checkString(0);
		int count = Math.min(data.length(), room());
		for (int i = 0; i < count; i++) {
			buffer[(start + buffered + i) % buffer.length] = (byte) data.charAt(i);
		}
		buffered += count;
		changed();
		return Result.ok((long) count);
	}

	@Method(doc = "getDelay(): the bytes queued, not yet played (OSS's SNDCTL_DSP_GETODELAY)")
	public Result getDelay(Arguments args) {
		return Result.ok((long) buffered);
	}

	@Method(doc = "sync(): whether everything queued has played: true, nothing's left; false, it's still playing, and its events say when it runs out (OSS's SNDCTL_DSP_SYNC)")
	public Result sync(Arguments args) {
		return Result.ok(buffered < format.unit());
	}

	@Method(doc = "reset(): what's queued is dropped, at once (OSS's SNDCTL_DSP_RESET)")
	public Result reset(Arguments args) {
		drop();
		return Result.ok();
	}

	private void drop() {
		boolean had = buffered > 0;
		start = 0;
		buffered = 0;
		playedTo = -1;
		sounding = false;
		due = 0;
		if (had) {
			say(); // (it ran out: a writer waiting may go on, and nothing's left for one syncing)
		}
		changed();
	}

	@Override
	public BusPower power() {
		return power;
	}

	@Override
	public java.util.List<com.payonel.modularcomputers.bus.DeviceQueue> queues() {
		return queues.list();
	}

	/** Its format, its volume, what's queued and its event waiting: a save isn't a power cut, so it plays on after a load. */
	@Override
	public Map<String, Object> saved() {
		Map<String, Object> saved = new LinkedHashMap<>();
		saved.put("format", table(format));
		saved.put("volume", (long) volume);
		StringBuilder queued = new StringBuilder(buffered);
		for (int i = 0; i < buffered; i++) {
			queued.append((char) (buffer[(start + i) % buffer.length] & 0xFF));
		}
		java.util.List<Object> pieces = new java.util.ArrayList<>();
		for (int at = 0; at < buffered; at += SAVED_PIECE) {
			pieces.add(queued.substring(at, Math.min(buffered, at + SAVED_PIECE)));
		}
		saved.put("queued", pieces);
		queues.save(saved);
		return saved;
	}

	@Override
	public void restore(Map<String, Object> saved) {
		if (saved.get("format") instanceof Map<?, ?> was && was.get("rate") instanceof Long rate && was.get("encoding") instanceof String encoding
			&& was.get("channels") instanceof Long channels && was.get("block") instanceof Long block) {
			SoundFormat kept = new SoundFormat(rate.intValue(), encoding, channels.intValue(), block.intValue());
			if (kept.invalid() == null) {
				format = kept;
			}
		}
		volume = saved.get("volume") instanceof Long kept ? (int) Math.clamp(kept, 0, LOUDEST) : LOUDEST;
		buffer = new byte[capacity(format)];
		start = 0;
		buffered = 0;
		playedTo = -1;
		due = 0;
		if (saved.get("queued") instanceof java.util.List<?> pieces) {
			for (Object piece : pieces) {
				String bytes = String.valueOf(piece);
				for (int i = 0; i < bytes.length() && buffered < buffer.length; i++) {
					buffer[buffered++] = (byte) bytes.charAt(i);
				}
			}
		}
		queues.restore(saved);
	}

	@Override
	public void suspend() {
		super.suspend();
		queues.suspend(); // (what's queued plays on, while its block is loaded, and it says so)
	}

	@Override
	public boolean kept() {
		return queues.kept();
	}

	@Override
	public com.payonel.modularcomputers.bus.LastBus lastBus() {
		return queues.lastBus();
	}

	@Override
	public InterruptLine interruptLine() {
		return line;
	}

	@Override
	protected void dropData() {
		drop();
		queues.clear();
	}

	/** Power's gone: it powers on at its defaults, nothing queued. */
	@Override
	public void powerOff() {
		format = SoundFormat.DEFAULT;
		volume = LOUDEST;
		buffer = new byte[capacity(format)];
		drop();
	}
}
