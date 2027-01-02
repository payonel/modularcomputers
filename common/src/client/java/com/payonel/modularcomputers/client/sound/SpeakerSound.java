package com.payonel.modularcomputers.client.sound;

import com.payonel.modularcomputers.sound.ModSounds;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/**
 * A Sound Card's speaker in the world: a sound at a place, fading with distance as any does, whose
 * samples come from its stream, not a file. Each loader asks a sound for its stream its own way
 * (NeoForge's {@code getStream}, Fabric's {@code getAudioStream}), both answered here: neither is
 * the plain game's, so neither is marked as overriding. Its volume is its card's, as it's turned
 * up and down (the game looks each tick).
 */
final class SpeakerSound extends AbstractTickableSoundInstance {
	private final SpeakerStream stream;

	SpeakerSound(Vec3 at, SpeakerStream stream, float volume) {
		super(ModSounds.SOUND_CARD, SoundSource.RECORDS, RandomSource.create());
		this.stream = stream;
		this.x = at.x;
		this.y = at.y;
		this.z = at.z;
		this.attenuation = Attenuation.LINEAR;
		this.volume = volume;
	}

	/** Its card's volume now, 0 to 1. */
	void volume(float volume) {
		this.volume = volume;
	}

	/** It stays where it is, until its stream ends. */
	@Override
	public void tick() {
	}

	/** NeoForge's. */
	public CompletableFuture<AudioStream> getStream(SoundBufferLibrary buffers, Sound sound, boolean looping) {
		return CompletableFuture.completedFuture(stream);
	}

	/** Fabric API's. */
	public CompletableFuture<AudioStream> getAudioStream(SoundBufferLibrary buffers, Identifier id, boolean looping) {
		return CompletableFuture.completedFuture(stream);
	}
}
