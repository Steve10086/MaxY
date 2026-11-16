package com.maxy.mixin;

import com.maxy.debug.ServerTickProfiler;

import net.minecraft.Util;
import net.minecraft.server.MinecraftServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Samples the same full-tick interval as the vanilla F3+2 TPS chart.
 *
 * <p>{@code logFullTickTime} runs after the tick work and after the wait until the next tick, so
 * {@code now - lastTickNanos} includes both the tick body and any stall between ticks. This is
 * deliberately separate from {@code ServerTickEvent.Pre -> Post}, which cannot produce a sample
 * while the server thread is still blocked inside a tick.</p>
 */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerTickIntervalMixin {
    @Shadow
    private long lastTickNanos;

    @Inject(method = "logFullTickTime", at = @At("HEAD"))
    private void maxy$recordFullTickInterval(CallbackInfo callback) {
        if (this.lastTickNanos == 0L) {
            return;
        }
        ServerTickProfiler.recordFullTickInterval(Util.getNanos() - this.lastTickNanos);
    }
}
