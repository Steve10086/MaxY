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

        @org.spongepowered.asm.mixin.Unique
        private static final int[] MAXY_EMPTY_YS = new int[0];
        @org.spongepowered.asm.mixin.Unique
        private int maxy$cachedSectionX = Integer.MIN_VALUE;
        @org.spongepowered.asm.mixin.Unique
        private int maxy$cachedSectionZ = Integer.MIN_VALUE;
        @org.spongepowered.asm.mixin.Unique
        private int[] maxy$cachedY0;
        @org.spongepowered.asm.mixin.Unique
        private int[] maxy$cachedY1;
        @org.spongepowered.asm.mixin.Unique
        private int[] maxy$cachedY2;
        @org.spongepowered.asm.mixin.Unique
        private int[] maxy$cachedY3;
        @org.spongepowered.asm.mixin.Unique
        private int[] maxy$cachedY4;
        @org.spongepowered.asm.mixin.Unique
        private int[] maxy$cachedCandidates = new int[64];
        @org.spongepowered.asm.mixin.Unique
        private int maxy$cachedCandidateCount;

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
            int candidateCount = this.maxy$candidateSections(sectionX, sectionZ);
            if (candidateCount >= 0) {
                int[] candidates = this.maxy$cachedCandidates;
                for (int i = candidateCount - 1; i >= 0; i--) {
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
            net.minecraft.world.level.chunk.DataLayer layer =
                    stored.maxy$getDataLayer(SectionPos.asLong(sectionX, sectionY, sectionZ), true);
            if (layer == null || layer.isEmpty()) {
                return;
            }
            int localX = x & 15;
            int localZ = z & 15;
            int bottom = SectionPos.sectionToBlockCoord(sectionY);
            for (int y = Math.min(bottom + 15, top); y >= bottom; y--) {
                if (layer.get(localX, y & 15, localZ) == 15) {
                    long pos = BlockPos.asLong(x, y, z);
                    stored.maxy$setStoredLevel(pos, 0);
                    ((LightEngineAccessor) this).maxy$enqueueDecrease(pos, y == top ? REMOVE_TOP_SKY_SOURCE_ENTRY : REMOVE_SKY_SOURCE_ENTRY);
                }
            }
        }

        /**
         * The section Ys of a column that can hold light data: the sections its chunk and the four beside it hold, and the
         * one above and below each (the engine stores data for a section's neighbours). Ascending, without repeats; stored
         * in {@link #maxy$cachedCandidates} and returns the count, or -1 when a chunk is dense, whose sections the walks
         * then count one by one. Cached per (sectionX, sectionZ) and validated by the 5 immutable snapshot array references.
         */
        private int maxy$candidateSections(int sectionX, int sectionZ) {
            LightChunkGetter chunkSource = ((LightEngineAccessor) this).maxy$getChunkSource();
            int[] y0 = maxy$chunkRawYs(chunkSource, sectionX, sectionZ);
            if (y0 == null) {
                return -1;
            }
            int[] y1 = maxy$chunkRawYs(chunkSource, sectionX + 1, sectionZ);
            if (y1 == null) {
                return -1;
            }
            int[] y2 = maxy$chunkRawYs(chunkSource, sectionX - 1, sectionZ);
            if (y2 == null) {
                return -1;
            }
            int[] y3 = maxy$chunkRawYs(chunkSource, sectionX, sectionZ + 1);
            if (y3 == null) {
                return -1;
            }
            int[] y4 = maxy$chunkRawYs(chunkSource, sectionX, sectionZ - 1);
            if (y4 == null) {
                return -1;
            }
            if (sectionX == this.maxy$cachedSectionX
                    && sectionZ == this.maxy$cachedSectionZ
                    && y0 == this.maxy$cachedY0
                    && y1 == this.maxy$cachedY1
                    && y2 == this.maxy$cachedY2
                    && y3 == this.maxy$cachedY3
                    && y4 == this.maxy$cachedY4) {
                return this.maxy$cachedCandidateCount;
            }
            int total = (y0.length + y1.length + y2.length + y3.length + y4.length) * 3;
            int[] all = this.maxy$cachedCandidates;
            if (all.length < total) {
                all = new int[Math.max(total, all.length * 2)];
                this.maxy$cachedCandidates = all;
            }
            int count = 0;
            count = maxy$appendExpanded(all, count, y0);
            count = maxy$appendExpanded(all, count, y1);
            count = maxy$appendExpanded(all, count, y2);
            count = maxy$appendExpanded(all, count, y3);
            count = maxy$appendExpanded(all, count, y4);
            java.util.Arrays.sort(all, 0, count);
            int unique = 0;
            for (int i = 0; i < count; i++) {
                if (i == 0 || all[i] != all[i - 1]) {
                    all[unique++] = all[i];
                }
            }
            this.maxy$cachedSectionX = sectionX;
            this.maxy$cachedSectionZ = sectionZ;
            this.maxy$cachedY0 = y0;
            this.maxy$cachedY1 = y1;
            this.maxy$cachedY2 = y2;
            this.maxy$cachedY3 = y3;
            this.maxy$cachedY4 = y4;
            this.maxy$cachedCandidateCount = unique;
            return unique;
        }

        private static int[] maxy$chunkRawYs(LightChunkGetter chunkSource, int sectionX, int sectionZ) {
            LightChunk chunk = chunkSource.getChunkForLighting(sectionX, sectionZ);
            if (chunk == null) {
                return MAXY_EMPTY_YS;
            }
            SectionTable table = chunk instanceof net.minecraft.world.level.chunk.ChunkAccess access ? ColumnSections.table(access) : null;
            return table == null ? null : table.rawYs();
        }

        private static int maxy$appendExpanded(int[] dst, int count, int[] ys) {
            for (int i = 0; i < ys.length; i++) {
                int y = ys[i];
                dst[count++] = y - 1;
                dst[count++] = y;
                dst[count++] = y + 1;
            }
            return count;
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
            int candidateCount = this.maxy$candidateSections(sectionX, sectionZ);
            if (candidateCount >= 0) {
                int[] candidates = this.maxy$cachedCandidates;
                for (int i = 0; i < candidateCount; i++) {
                    int sectionY = candidates[i];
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
            net.minecraft.world.level.chunk.DataLayer layer = stored.maxy$getDataLayer(section, true);
            if (layer == null) {
                return;
            }
            int localX = x & 15;
            int localZ = z & 15;
            int bottom = SectionPos.sectionToBlockCoord(SectionPos.y(section));
            for (int y = Math.max(bottom, from); y <= bottom + 15; y++) {
                long pos = BlockPos.asLong(x, y, z);
                if (layer.get(localX, y & 15, localZ) != 15) {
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
        @Invoker("getDataLayer")
        @javax.annotation.Nullable
        net.minecraft.world.level.chunk.DataLayer maxy$getDataLayer(long sectionPos, boolean cached);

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
