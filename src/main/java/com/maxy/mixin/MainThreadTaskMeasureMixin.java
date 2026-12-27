package com.maxy.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.MaxYMeasure;

import org.spongepowered.asm.mixin.Mixin;

/**
 * TEMP measurement: the real time of each outermost task the chunk main-thread executor runs (a task that runs
 * other tasks while it waits is counted at its own level only). Remove after the measurement.
 */
@Mixin(targets = "net.minecraft.server.level.ServerChunkCache$MainThreadExecutor")
public abstract class MainThreadTaskMeasureMixin {
    private static final ThreadLocal<int[]> MAXY_TASK_DEPTH = ThreadLocal.withInitial(() -> new int[1]);
    private static final ThreadLocal<long[]> MAXY_POLL_START = ThreadLocal.withInitial(() -> new long[1]);

    // TEMP measurement: every poll of the executor, and the time its distance-manager update took.
    @org.spongepowered.asm.mixin.injection.Inject(method = "pollTask", at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
    private void maxy$pollStart(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> callbackInfo) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        long now = System.nanoTime();
        MAXY_POLL_START.get()[0] = now;
        long last = com.maxy.section.MaxYMeasure.POLL_LAST_END;
        if (last != 0L && "Server thread".equals(Thread.currentThread().getName())) {
            com.maxy.section.MaxYMeasure.recordPollGap(now - last);
        }
    }

    @org.spongepowered.asm.mixin.injection.Inject(method = "pollTask", at = @org.spongepowered.asm.mixin.injection.At("RETURN"))
    private void maxy$pollEnd(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> callbackInfo) {
        if (!MaxYMeasure.ENABLED) {
            return;
        }
        long start = MAXY_POLL_START.get()[0];
        if (start != 0L) {
            long end = System.nanoTime();
            com.maxy.section.MaxYMeasure.recordPoll(Boolean.TRUE.equals(callbackInfo.getReturnValue()), end - start);
            com.maxy.section.MaxYMeasure.POLL_LAST_END = end;
            MAXY_POLL_START.get()[0] = 0L;
        }
    }

    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(
            method = "pollTask",
            at = @org.spongepowered.asm.mixin.injection.At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerChunkCache;runDistanceManagerUpdates()Z"))
    private boolean maxy$timeDistanceUpdate(net.minecraft.server.level.ServerChunkCache cache,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<Boolean> original) {
        if (!MaxYMeasure.ENABLED) {
            return original.call(cache);
        }
        long start = System.nanoTime();
        boolean ran = original.call(cache);
        com.maxy.section.MaxYMeasure.recordDistance(ran, System.nanoTime() - start);
        return ran;
    }

    @WrapMethod(method = "doRunTask")
    private void maxy$timeTask(Runnable task, Operation<Void> original) {
        if (!MaxYMeasure.ENABLED) {
            original.call(task);
            return;
        }
        int[] depth = MAXY_TASK_DEPTH.get();
        boolean outermost = depth[0] == 0;
        depth[0]++;
        long start = System.nanoTime();
        try {
            original.call(task);
        } finally {
            depth[0]--;
            if (outermost) {
                String name = task.getClass().getName();
                int lambda = name.indexOf("$$Lambda");
                if (lambda >= 0) {
                    name = name.substring(0, lambda);
                }
                MaxYMeasure.recordTask(name, System.nanoTime() - start);
            }
        }
    }
}
