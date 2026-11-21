package com.maxy.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.maxy.section.SectionSkyLightSources;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.SkyLightEngine;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;

/**
 * Sky light sources of MaxY columns, over the whole column. Vanilla moves a column's sources with
 * two shortcuts: adding them walks up from the new lowest source and stops at the first level
 * that is already a source (everything above is assumed to be one), removing them walks down and
 * stops at the first level that is not (nothing below is assumed to be one). A vanilla column's
 * light data is created at once, so that holds. A MaxY column's sections get their data at
 * different times, some at the dark default and some copying the layer above, so a column can
 * hold full light under dark sections or dark sections over full light; the shortcuts then leave
 * the pit of an abyss dark under its open sky, or stale full light in a cave under rock. For
 * columns with MaxY's sources, both walks cover every section with data.
 */
public final class SkyLightColumnMixin {
    private SkyLightColumnMixin() {
    }

    @Mixin(SkyLightEngine.class)
    public abstract static class Engine {
        @Shadow
        @Final
        private static long REMOVE_TOP_SKY_SOURCE_ENTRY;
        @Shadow
        @Final
        private static long REMOVE_SKY_SOURCE_ENTRY;
        @Shadow
        @Final
        private static long ADD_SKY_SOURCE_ENTRY;

        @Shadow
        private int getLowestSourceY(int x, int z, int defaultReturnValue) {
            throw new AssertionError();
        }

        private boolean maxy$isMaxYColumn(int x, int z) {
            LightChunkGetter chunkSource = ((LightEngineAccessor) this).maxy$getChunkSource();
            LightChunk chunk = chunkSource.getChunkForLighting(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
            return chunk != null && chunk.getSkyLightSources() instanceof SectionSkyLightSources;
        }

        @Inject(method = "removeSourcesBelow", at = @At("HEAD"), cancellable = true)
        private void maxy$removeWholeColumn(int x, int z, int minY, int bottomSectionY, CallbackInfo ci) {
            if (!this.maxy$isMaxYColumn(x, z)) {
                return;
            }
            ci.cancel();
            if (minY <= bottomSectionY) {
                return;
            }
            LayerLightSectionStorage<?> storage = ((LightEngineAccessor) this).maxy$getStorage();
            Stored stored = (Stored) storage;
            Sky sky = (Sky) storage;
            int sectionX = SectionPos.blockToSectionCoord(x);
            int sectionZ = SectionPos.blockToSectionCoord(z);
            int top = minY - 1;
            for (int sectionY = SectionPos.blockToSectionCoord(top); sky.maxy$hasLightDataAtOrBelow(sectionY); sectionY--) {
                if (!stored.maxy$storingLightForSection(SectionPos.asLong(sectionX, sectionY, sectionZ))) {
                    continue;
                }
                int bottom = SectionPos.sectionToBlockCoord(sectionY);
                for (int y = Math.min(bottom + 15, top); y >= bottom; y--) {
                    long pos = BlockPos.asLong(x, y, z);
                    if (stored.maxy$getStoredLevel(pos) == 15) {
                        stored.maxy$setStoredLevel(pos, 0);
                        ((LightEngineAccessor) this).maxy$enqueueDecrease(pos, y == top ? REMOVE_TOP_SKY_SOURCE_ENTRY : REMOVE_SKY_SOURCE_ENTRY);
                    }
                }
            }
        }

        @Inject(method = "addSourcesAbove", at = @At("HEAD"), cancellable = true)
        private void maxy$addWholeColumn(int x, int z, int maxY, int bottomSectionY, CallbackInfo ci) {
            if (!this.maxy$isMaxYColumn(x, z)) {
                return;
            }
            ci.cancel();
            LayerLightSectionStorage<?> storage = ((LightEngineAccessor) this).maxy$getStorage();
            Stored stored = (Stored) storage;
            Sky sky = (Sky) storage;
            int sectionX = SectionPos.blockToSectionCoord(x);
            int sectionZ = SectionPos.blockToSectionCoord(z);
            int neighbours = Math.max(
                    Math.max(this.getLowestSourceY(x - 1, z, Integer.MIN_VALUE), this.getLowestSourceY(x + 1, z, Integer.MIN_VALUE)),
                    Math.max(this.getLowestSourceY(x, z - 1, Integer.MIN_VALUE), this.getLowestSourceY(x, z + 1, Integer.MIN_VALUE)));
            int from = Math.max(maxY, bottomSectionY);
            for (long section = SectionPos.asLong(sectionX, SectionPos.blockToSectionCoord(from), sectionZ);
                    !sky.maxy$isAboveData(section);
                    section = SectionPos.offset(section, Direction.UP)) {
                if (!stored.maxy$storingLightForSection(section)) {
                    continue;
                }
                int bottom = SectionPos.sectionToBlockCoord(SectionPos.y(section));
                for (int y = Math.max(bottom, from); y <= bottom + 15; y++) {
                    long pos = BlockPos.asLong(x, y, z);
                    if (stored.maxy$getStoredLevel(pos) != 15) {
                        stored.maxy$setStoredLevel(pos, 15);
                    }
                    if (y < neighbours || y == maxY) {
                        ((LightEngineAccessor) this).maxy$enqueueIncrease(pos, ADD_SKY_SOURCE_ENTRY);
                    }
                }
            }
        }
    }

    @Mixin(LayerLightSectionStorage.class)
    public interface Stored {
        @Invoker("getStoredLevel")
        int maxy$getStoredLevel(long levelPos);

        @Invoker("setStoredLevel")
        void maxy$setStoredLevel(long levelPos, int lightLevel);

        @Invoker("storingLightForSection")
        boolean maxy$storingLightForSection(long sectionPos);

        @org.spongepowered.asm.mixin.gen.Accessor("chunkSource")
        net.minecraft.world.level.chunk.LightChunkGetter maxy$getChunkSource();
    }

    @Mixin(SkyLightSectionStorage.class)
    public interface Sky {
        @Invoker("hasLightDataAtOrBelow")
        boolean maxy$hasLightDataAtOrBelow(int y);

        @Invoker("isAboveData")
        boolean maxy$isAboveData(long sectionPos);
    }
}
