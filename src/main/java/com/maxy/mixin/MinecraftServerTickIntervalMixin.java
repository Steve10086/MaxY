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

    @Shadow
    private long idleTimeNanos;

    @Inject(method = "logFullTickTime", at = @At("HEAD"))
    private void maxy$recordFullTickInterval(CallbackInfo callback) {
        if (this.lastTickNanos == 0L) {
            return;
        }
        long interval = Util.getNanos() - this.lastTickNanos;
        ServerTickProfiler.recordFullTickInterval(interval, interval - this.idleTimeNanos);
    }

    // TEMP measurement: this tick's deadline (the time the tick may use up to), read when the tick starts.
    @Shadow
    private long nextTickTimeNanos;

    @Shadow
    private long delayedTasksMaxNextTickTimeNanos;

    @Shadow
    private boolean mayHaveDelayedTasks;

    // TEMP measurement: absolute time of the tick body (tickServer) and of the wait that follows it (waitUntilNextTick,
    // which runs every queued task and then waits). Remove after the measurement.
    private long maxy$tickServerStart;
    private long maxy$waitStart;

    @Inject(method = "tickServer", at = @At("HEAD"))
    private void maxy$tickServerStart(CallbackInfo callback) {
        if (!com.maxy.section.MaxYMeasure.ENABLED) {
            return;
        }
        this.maxy$tickServerStart = System.nanoTime();
        // The deadline haveTime() uses: the delayed-task deadline when one may be pending, else the tick's own.
        com.maxy.section.MaxYMeasure.TICK_DEADLINE_NANOS.set(
                this.mayHaveDelayedTasks ? this.delayedTasksMaxNextTickTimeNanos : this.nextTickTimeNanos);
    }

    @Inject(method = "tickServer", at = @At("RETURN"))
    private void maxy$tickServerEnd(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.TICK_SERVER_NANOS.addAndGet(System.nanoTime() - this.maxy$tickServerStart);
        }
    }

    @Inject(method = "waitUntilNextTick", at = @At("HEAD"))
    private void maxy$waitStart(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            this.maxy$waitStart = System.nanoTime();
        }
    }

    @Inject(method = "waitUntilNextTick", at = @At("RETURN"))
    private void maxy$waitEnd(CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.WAIT_NANOS.addAndGet(System.nanoTime() - this.maxy$waitStart);
        }
    }
}
