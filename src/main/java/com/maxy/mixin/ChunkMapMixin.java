package com.maxy.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.SectionRuntime;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {
    @Shadow
    @Final
    ServerLevel level;

    // Section files are written on an async IO worker; a flushing save (save-all flush, server
    // stop) must leave them on disk, as vanilla's own flush does for region files.
    @org.spongepowered.asm.mixin.injection.Inject(method = "saveAllChunks", at = @org.spongepowered.asm.mixin.injection.At("TAIL"))
    private void maxy$flushSectionWrites(boolean flush, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        SectionRuntime runtime = flush ? SectionRuntime.get(this.level) : null;
        if (runtime != null && !runtime.getStore().flush()) {
            com.maxy.MaxYMod.LOGGER.error("MaxY: some section writes for {} could not be flushed", this.level.dimension().location());
        }
    }

    // An unload runnable re-queues itself while a generation task still claims its holder. At server stop the time
    // supplier is always true, so vanilla's drain never ends, and the task, which needs the main thread, never gives
    // the claim back: save-and-quit hangs. One call therefore runs only what was queued when its drain began.
    @Shadow
    @Final
    private java.util.Queue<Runnable> unloadQueue;

    private int maxy$unloadBudget;

    @org.spongepowered.asm.mixin.injection.Inject(method = "processUnloads(Ljava/util/function/BooleanSupplier;)V",
            at = @org.spongepowered.asm.mixin.injection.At(value = "INVOKE", target = "Ljava/util/Queue;size()I"))
    private void maxy$snapshotUnloadQueue(org.spongepowered.asm.mixin.injection.callback.CallbackInfo callback) {
        this.maxy$unloadBudget = this.unloadQueue.size();
    }

    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "processUnloads(Ljava/util/function/BooleanSupplier;)V",
            at = @org.spongepowered.asm.mixin.injection.At(value = "INVOKE", target = "Ljava/util/Queue;poll()Ljava/lang/Object;"))
    private Object maxy$drainOnce(java.util.Queue<?> queue, Operation<Object> original) {
        return this.maxy$unloadBudget-- > 0 ? original.call(queue) : null;
    }

    // TEMP measurement: ChunkMap.tick (POI tick, unloads and autosave). Remove after.
    private long maxy$chunkMapTickStart;

    @org.spongepowered.asm.mixin.injection.Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
    private void maxy$chunkMapTickStart(org.spongepowered.asm.mixin.injection.callback.CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            this.maxy$chunkMapTickStart = System.nanoTime();
        }
    }

    @org.spongepowered.asm.mixin.injection.Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @org.spongepowered.asm.mixin.injection.At("RETURN"))
    private void maxy$chunkMapTickEnd(org.spongepowered.asm.mixin.injection.callback.CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.CHUNK_MAP_TICK_NANOS.addAndGet(System.nanoTime() - this.maxy$chunkMapTickStart);
        }
    }

    // TEMP measurement: processUnloads (all unload work of a tick) and saveChunkIfNeeded (autosave). Remove after.
    private long maxy$processUnloadsStart;
    private long maxy$saveIfNeededStart;

    @org.spongepowered.asm.mixin.injection.Inject(method = "processUnloads(Ljava/util/function/BooleanSupplier;)V", at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
    private void maxy$processUnloadsStart(org.spongepowered.asm.mixin.injection.callback.CallbackInfo callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            this.maxy$processUnloadsStart = System.nanoTime();
        }
    }

    @org.spongepowered.asm.mixin.injection.Inject(method = "processUnloads(Ljava/util/function/BooleanSupplier;)V", at = @org.spongepowered.asm.mixin.injection.At("RETURN"))
    private void maxy$processUnloadsEnd(org.spongepowered.asm.mixin.injection.callback.CallbackInfo callback) {
        if (!com.maxy.section.MaxYMeasure.ENABLED) {
            return;
        }
        long now = System.nanoTime();
        com.maxy.section.MaxYMeasure.PROCESS_UNLOADS_NANOS.addAndGet(now - this.maxy$processUnloadsStart);
        // Slack: the time left before this tick's deadline when processUnloads ends. Zero or less: the unloads used it all.
        long slack = com.maxy.section.MaxYMeasure.TICK_DEADLINE_NANOS.get() - net.minecraft.Util.getNanos();
        com.maxy.section.MaxYMeasure.SLACK_N.incrementAndGet();
        com.maxy.section.MaxYMeasure.SLACK_SUM.addAndGet(slack);
        if (slack <= 0L) {
            com.maxy.section.MaxYMeasure.NO_SLACK_N.incrementAndGet();
        }
    }

    @org.spongepowered.asm.mixin.injection.Inject(method = "saveChunkIfNeeded(Lnet/minecraft/server/level/ChunkHolder;)Z", at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
    private void maxy$saveIfNeededStart(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            this.maxy$saveIfNeededStart = System.nanoTime();
        }
    }

    @org.spongepowered.asm.mixin.injection.Inject(method = "saveChunkIfNeeded(Lnet/minecraft/server/level/ChunkHolder;)Z", at = @org.spongepowered.asm.mixin.injection.At("RETURN"))
    private void maxy$saveIfNeededEnd(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> callback) {
        if (com.maxy.section.MaxYMeasure.ENABLED) {
            com.maxy.section.MaxYMeasure.SAVE_IF_NEEDED_NANOS.addAndGet(System.nanoTime() - this.maxy$saveIfNeededStart);
        }
    }

    // TEMP measurement: every call of scheduleUnload (the unload completion re-enters it while the holder is not ready), with
    // the state of the holders that are not ready. Remove after.
    // TEMP measurement: who acquires generation references (sampled). Remove after.
    @org.spongepowered.asm.mixin.injection.Inject(method = "acquireGeneration(J)Lnet/minecraft/server/level/GenerationChunkHolder;", at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
    private void maxy$acquireSampled(long chunkKey,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.server.level.GenerationChunkHolder> callback) {
        if (!com.maxy.section.MaxYMeasure.ENABLED) {
            return;
        }
        if (com.maxy.section.MaxYMeasure.ACQUIRE_SEEN.incrementAndGet() % 40 != 0) {
            return;
        }
        String caller = StackWalker.getInstance().walk(frames -> frames
                .filter(frame -> !frame.getClassName().contains("maxy") && !frame.getClassName().contains("mixin")
                        && !frame.getMethodName().contains("maxy"))
                .limit(3)
                .map(frame -> frame.getClassName().replaceAll("^.*\\.", "") + "." + frame.getMethodName() + ":" + frame.getLineNumber())
                .collect(java.util.stream.Collectors.joining(" < ")));
        com.maxy.section.MaxYMeasure.recordAcquire(caller);
    }

    // TEMP measurement: a pending unload revived by a distance update (the holder is loaded again at newLevel). Remove after.
    @org.spongepowered.asm.mixin.injection.Inject(method = "updateChunkScheduling(JILnet/minecraft/server/level/ChunkHolder;I)Lnet/minecraft/server/level/ChunkHolder;", at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
    private void maxy$reviveSeen(long pos, int newLevel, net.minecraft.server.level.ChunkHolder holder, int oldLevel,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.server.level.ChunkHolder> callback) {
        if (!com.maxy.section.MaxYMeasure.ENABLED) {
            return;
        }
        if (holder == null && net.minecraft.server.level.ChunkLevel.isLoaded(newLevel)
                && ((com.maxy.mixin.ChunkMapStopAccessor) (Object) this).maxy$pendingUnloads().containsKey(pos)) {
            com.maxy.section.MaxYMeasure.REVIVE_TOTAL.incrementAndGet();
            com.maxy.section.MaxYMeasure.REVIVE_BY_LEVEL.incrementAndGet(Math.min(63, Math.max(0, newLevel)));
            com.maxy.section.SectionRuntime runtime = com.maxy.section.SectionRuntime.get(this.level);
            com.maxy.section.MaxYMeasure.REVIVE_RELATION.incrementAndGet(runtime == null ? 3 : runtime.maxyTicketRelation(pos));
            // TEMP measurement: which MaxY ticket type gives this level, and at what distance.
            int[] binding = runtime == null ? new int[] {-1, -1} : runtime.maxyBindingDistances(pos, newLevel);
            if (binding[0] >= 0) {
                com.maxy.section.MaxYMeasure.REVIVE_BIND_REF.incrementAndGet(Math.min(8, binding[0]));
            }
            if (binding[1] >= 0) {
                com.maxy.section.MaxYMeasure.REVIVE_BIND_START.incrementAndGet(Math.min(8, binding[1]));
            }
            // TEMP measurement: could the MaxY tickets alone give this level?
            int maxyLevel = runtime == null ? Integer.MAX_VALUE : runtime.maxyLevelAt(pos);
            if (maxyLevel == Integer.MAX_VALUE) {
                com.maxy.section.MaxYMeasure.REVIVE_MAXY.incrementAndGet(0);
            } else {
                com.maxy.section.MaxYMeasure.REVIVE_MAXY.incrementAndGet(maxyLevel == newLevel ? 1 : maxyLevel > newLevel ? 2 : 3);
                com.maxy.section.MaxYMeasure.REVIVE_MAXY_DELTA.incrementAndGet(Math.min(8, Math.max(0, maxyLevel - newLevel)));
            }
        }
    }

    @org.spongepowered.asm.mixin.injection.Inject(method = "scheduleUnload(JLnet/minecraft/server/level/ChunkHolder;)V", at = @org.spongepowered.asm.mixin.injection.At("HEAD"))
    private void maxy$scheduleUnloadSeen(long pos, net.minecraft.server.level.ChunkHolder holder,
            org.spongepowered.asm.mixin.injection.callback.CallbackInfo callback) {
        if (!com.maxy.section.MaxYMeasure.ENABLED) {
            return;
        }
        // TEMP experiment: the holder is back in the updating map, so its old unload has nothing to do: end the chain.
        if ("1".equals(System.getenv("MAXY_UNLOAD_GUARD")) // TEMP: off by default; the far shell is measured without it
                && ((com.maxy.mixin.ChunkMapStopAccessor) (Object) this).maxy$updatingChunkMap().get(pos) == holder) {
            com.maxy.section.MaxYMeasure.SUPERSEDED_CANCELLED.incrementAndGet();
            callback.cancel();
            return;
        }
        com.maxy.section.MaxYMeasure.SCHEDULE_UNLOAD_CALLS.incrementAndGet();
        if (!holder.isReadyForSaving()) {
            com.maxy.section.MaxYMeasure.NOT_READY_CALLS.incrementAndGet();
            // TEMP measurement: a holder back in the updating map was revived after its unload was scheduled.
            if (((com.maxy.mixin.ChunkMapStopAccessor) (Object) this).maxy$updatingChunkMap().get(pos) == holder) {
                com.maxy.section.MaxYMeasure.SPIN_REVIVED.incrementAndGet();
            } else {
                com.maxy.section.MaxYMeasure.SPIN_PENDING.incrementAndGet();
            }
            if (com.maxy.section.MaxYMeasure.SPIN_SAMPLES.getAndIncrement() < 8) {
                boolean inPending = ((com.maxy.mixin.ChunkMapStopAccessor) (Object) this).maxy$pendingUnloads().containsKey(pos);
                StringBuilder open = new StringBuilder();
                for (com.mojang.datafixers.util.Pair<net.minecraft.world.level.chunk.status.ChunkStatus,
                        java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<net.minecraft.world.level.chunk.ChunkAccess>>> future
                        : holder.getAllFutures()) {
                    if (future.getSecond() != null && !future.getSecond().isDone()) {
                        open.append(String.valueOf(future.getFirst())).append(' ');
                    }
                }
                com.maxy.MaxYMod.LOGGER.info("[MaxYSpin] pos={} refs={} saveDone={} inPending={} status={} ticket={} open=[{}]",
                        holder.getPos(), holder.getGenerationRefCount(), holder.getSaveSyncFuture().isDone(), inPending,
                        holder.getLatestStatus(), holder.getTicketLevel(), open.toString().trim());
                com.maxy.section.SectionRuntime runtime = com.maxy.section.SectionRuntime.get(this.level);
                if (runtime != null) {
                    com.maxy.MaxYMod.LOGGER.info("[MaxYSpinHolders] pos={} {}", holder.getPos(), runtime.tasksHolding(holder));
                }
            }
        }
    }

    // TEMP measurement: the runnables processUnloads runs from unloadQueue (their time and count). Remove after.
    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(
            method = "processUnloads(Ljava/util/function/BooleanSupplier;)V",
            at = @org.spongepowered.asm.mixin.injection.At(value = "INVOKE", target = "Ljava/lang/Runnable;run()V"))
    private void maxy$timeUnloadRunnable(Runnable runnable, com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        if (!com.maxy.section.MaxYMeasure.ENABLED) {
            original.call(runnable);
            return;
        }
        long start = System.nanoTime();
        original.call(runnable);
        com.maxy.section.MaxYMeasure.UNLOAD_RUNNABLE_NANOS.addAndGet(System.nanoTime() - start);
        com.maxy.section.MaxYMeasure.UNLOAD_RUNNABLE_COUNT.incrementAndGet();
    }

    @WrapMethod(method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z")
    private boolean maxy$saveWithSectionFlush(ChunkAccess chunk, Operation<Boolean> original) {
        if (!com.maxy.section.MaxYMeasure.ENABLED) {
            boolean saved = original.call(chunk);
            this.maxy$saveDirtySections(chunk);
            return saved;
        }
        // TEMP measurement: absolute main-thread time of each chunk save (remove after the measurement).
        long start = System.nanoTime();
        boolean saved = original.call(chunk);
        this.maxy$saveDirtySections(chunk);
        com.maxy.section.MaxYMeasure.SAVE_NANOS.addAndGet(System.nanoTime() - start);
        com.maxy.section.MaxYMeasure.SAVE_COUNT.incrementAndGet();
        return saved;
    }

    private void maxy$saveDirtySections(ChunkAccess chunk) {
        if (!(chunk instanceof LevelChunk)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(this.level);
        if (runtime == null) {
            return;
        }

        runtime.saveDirtySectionsForChunk(chunk);
    }
}
