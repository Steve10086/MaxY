package com.maxy.mixin;

import com.maxy.Config;
import com.maxy.section.SectionRuntime;
import com.maxy.section.generation.SectionWorldgenEntry;
import com.mojang.logging.LogUtils;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.ChunkProgressListener;
import net.minecraft.world.level.GameRules;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public class MinecraftServerMixin {
    @Unique
    private long maxy$spawn3dPrepMs;
    @Unique
    private int maxy$spawnLoaded;
    @Unique
    private int maxy$spawnTotal;

    @Inject(method = "runServer()V", at = @At("HEAD"))
    private void maxy$logMixinsActive(CallbackInfo ci) {
        LogUtils.getLogger().info("MaxY mixins active");
    }

    /** Before vanilla's wait for every chunk to finish (see SectionRuntime.beginShutdown). */
    @Inject(method = "stopServer()V", at = @At("HEAD"))
    private void maxy$beginShutdown(CallbackInfo ci) {
        SectionRuntime.beginShutdown();
    }

    @Inject(method = "prepareLevels(Lnet/minecraft/server/level/progress/ChunkProgressListener;)V", at = @At("HEAD"))
    private void maxy$prepareLevelsStart(ChunkProgressListener listener, CallbackInfo ci) {
        this.maxy$spawn3dPrepMs = 0L;
        this.maxy$spawnLoaded = 0;
        this.maxy$spawnTotal = 0;
        MinecraftServer self = (MinecraftServer) (Object) this;
        ServerLevel overworld = self.overworld();
        if (overworld != null) {
            maxy$invokeBenchHook("onPrepareLevelsStart",
                    new Class<?>[] {MinecraftServer.class, ServerLevel.class},
                    self, overworld);
        }
    }

    /**
     * Aligns vanilla's spawn pre-generation in 3D: after vanilla's 2D spawn columns are ready,
     * pre-generates/loads the 3D spawn box of radius {@code spawnChunkRadius} before opening the world.
     */
    @Inject(
            method = "prepareLevels(Lnet/minecraft/server/level/progress/ChunkProgressListener;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/progress/ChunkProgressListener;stop()V"))
    private void maxy$prepareSpawnSections3D(ChunkProgressListener listener, CallbackInfo ci) {
        MinecraftServer self = (MinecraftServer) (Object) this;
        ServerLevel overworld = self.overworld();
        if (overworld == null || !Config.p3Enabled() || SectionWorldgenEntry.isTestFixture(overworld)) {
            return;
        }
        SectionRuntime runtime = SectionRuntime.get(overworld);
        if (runtime == null) {
            return;
        }
        int radius = self.getGameRules().getInt(GameRules.RULE_SPAWN_CHUNK_RADIUS);
        long start = System.nanoTime();
        SectionRuntime.SpawnViewProgress progress =
                runtime.prepareSpawnSections(self, overworld.getSharedSpawnPos(), radius);
        this.maxy$spawn3dPrepMs = (System.nanoTime() - start) / 1_000_000L;
        this.maxy$spawnLoaded = progress.loaded();
        this.maxy$spawnTotal = progress.total();
    }

    @Inject(method = "prepareLevels(Lnet/minecraft/server/level/progress/ChunkProgressListener;)V", at = @At("RETURN"))
    private void maxy$prepareLevelsEnd(ChunkProgressListener listener, CallbackInfo ci) {
        MinecraftServer self = (MinecraftServer) (Object) this;
        ServerLevel overworld = self.overworld();
        if (overworld != null) {
            maxy$invokeBenchHook("onPrepareLevelsEnd",
                    new Class<?>[] {MinecraftServer.class, ServerLevel.class, int.class, int.class, long.class},
                    self, overworld, this.maxy$spawnLoaded, this.maxy$spawnTotal, this.maxy$spawn3dPrepMs);
        }
    }

    @Unique
    private static void maxy$invokeBenchHook(String method, Class<?>[] types, Object... args) {
        try {
            Class.forName("com.maxy.selftest.bench.ServerBenchProfiler")
                    .getMethod(method, types)
                    .invoke(null, args);
        } catch (ClassNotFoundException ignored) {
            // Release jar: selftest package absent.
        } catch (ReflectiveOperationException exception) {
            LogUtils.getLogger().debug("MaxY bench hook {} unavailable: {}", method, exception.toString());
        }
    }
}
