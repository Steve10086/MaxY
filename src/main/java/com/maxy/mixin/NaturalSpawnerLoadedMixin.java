package com.maxy.mixin;

import com.maxy.section.SectionRuntime;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.ChunkAccess;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vanilla picks each spawn attempt's Y uniformly between the bottom of the world and the surface, so in a tall world nearly
 * every attempt lands in a section that is not loaded, where the world reads as air and nothing can spawn. Such an attempt
 * used to be cheap (the section existed, empty); now an unloaded section answers its biome from the biome source, a
 * multi-noise search per query, so the work of an attempt would follow the dimension's height. An attempt in a section that
 * is not loaded is dropped before it asks anything.
 */
@Mixin(NaturalSpawner.class)
public abstract class NaturalSpawnerLoadedMixin {
    @Inject(
            method = "spawnCategoryForPosition(Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/NaturalSpawner$SpawnPredicate;Lnet/minecraft/world/level/NaturalSpawner$AfterSpawnCallback;)V",
            at = @At("HEAD"),
            cancellable = true)
    private static void maxy$skipUnloadedSection(MobCategory category, ServerLevel level, ChunkAccess chunk, BlockPos pos,
            NaturalSpawner.SpawnPredicate predicate, NaturalSpawner.AfterSpawnCallback callback, CallbackInfo callbackInfo) {
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime != null && com.maxy.Config.p3Enabled() && !runtime.isSectionLoaded(SectionPos.asLong(pos))) {
            callbackInfo.cancel();
        }
    }
}
