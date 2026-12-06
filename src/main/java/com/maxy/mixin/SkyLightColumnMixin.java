package com.maxy.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.maxy.section.ColumnSections;
import com.maxy.section.SectionSkyLightSources;
import com.maxy.section.SectionTable;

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
            int topSection = SectionPos.blockToSectionCoord(top);
            int[] candidates = this.maxy$candidateSections(sectionX, sectionZ);
            if (candidates != null) {
                for (int i = candidates.length - 1; i >= 0; i--) {
                    int sectionY = candidates[i];
                    if (sectionY > topSection) {
                        continue;
                    }
                    if (!sky.maxy$hasLightDataAtOrBelow(sectionY)) {
                        break;
                    }
                    this.maxy$removeInSection(stored, x, z, sectionX, sectionY, sectionZ, top);
                }
                return;
            }
            for (int sectionY = topSection; sky.maxy$hasLightDataAtOrBelow(sectionY); sectionY--) {
                this.maxy$removeInSection(stored, x, z, sectionX, sectionY, sectionZ, top);
            }
        }

        private void maxy$removeInSection(Stored stored, int x, int z, int sectionX, int sectionY, int sectionZ, int top) {
            if (!stored.maxy$storingLightForSection(SectionPos.asLong(sectionX, sectionY, sectionZ))) {
                return;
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

        /**
         * The section Ys of a column that can hold light data: the sections its chunk and the four beside it hold, and the
         * one above and below each (the engine stores data for a section's neighbours). Ascending, without repeats; null
         * when a chunk is dense, whose sections the walks then count one by one. The walks over every Y between the
         * lowest data and the top cost a column of a height of millions a hash lookup per section: a player at the
         * bottom of such a world kept the light thread busy with the empty sections between him and the sky.
         */
        private int[] maxy$candidateSections(int sectionX, int sectionZ) {
            LightChunkGetter chunkSource = ((LightEngineAccessor) this).maxy$getChunkSource();
            int[][] lists = new int[5][];
            int total = 0;
            int slot = 0;
            for (int[] offset : new int[][] {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                LightChunk chunk = chunkSource.getChunkForLighting(sectionX + offset[0], sectionZ + offset[1]);
                if (chunk == null) {
                    lists[slot++] = new int[0];
                    continue;
                }
                SectionTable table = chunk instanceof net.minecraft.world.level.chunk.ChunkAccess access ? ColumnSections.table(access) : null;
                if (table == null) {
                    return null;
                }
                lists[slot] = table.ys();
                total += lists[slot].length * 3;
                slot++;
            }
            int[] all = new int[total];
            int count = 0;
            for (int[] list : lists) {
                for (int y : list) {
                    all[count++] = y - 1;
                    all[count++] = y;
                    all[count++] = y + 1;
                }
            }
            java.util.Arrays.sort(all, 0, count);
            int unique = 0;
            for (int i = 0; i < count; i++) {
                if (i == 0 || all[i] != all[i - 1]) {
                    all[unique++] = all[i];
                }
            }
            return java.util.Arrays.copyOf(all, unique);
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
            int fromSection = SectionPos.blockToSectionCoord(from);
            int[] candidates = this.maxy$candidateSections(sectionX, sectionZ);
            if (candidates != null) {
                for (int sectionY : candidates) {
                    if (sectionY < fromSection) {
                        continue;
                    }
                    long section = SectionPos.asLong(sectionX, sectionY, sectionZ);
                    if (sky.maxy$isAboveData(section)) {
                        break;
                    }
                    this.maxy$addInSection(stored, x, z, section, from, maxY, neighbours);
                }
                return;
            }
            for (long section = SectionPos.asLong(sectionX, fromSection, sectionZ);
                    !sky.maxy$isAboveData(section);
                    section = SectionPos.offset(section, Direction.UP)) {
                this.maxy$addInSection(stored, x, z, section, from, maxY, neighbours);
            }
        }

        private void maxy$addInSection(Stored stored, int x, int z, long section, int from, int maxY, int neighbours) {
            if (!stored.maxy$storingLightForSection(section)) {
                return;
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
