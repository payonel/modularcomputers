package com.payonel.modularcomputers.mixin;

import com.payonel.modularcomputers.entity.GolemRedstone;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.SignalGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The signal at a place is its block's, and a robot's there with a redstone card ({@link GolemRedstone}): every
 * block that looks for a signal beside it asks this.
 */
@Mixin(SignalGetter.class)
public interface EntitySignals {
	@Inject(method = "getSignal", at = @At("RETURN"), cancellable = true)
	private void modularcomputers$robots(BlockPos pos, Direction direction, CallbackInfoReturnable<Integer> info) {
		int signal = GolemRedstone.at(this, pos, direction);
		if (signal > info.getReturnValueI()) {
			info.setReturnValue(signal);
		}
	}
}
