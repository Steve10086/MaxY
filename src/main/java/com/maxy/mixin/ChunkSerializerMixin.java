package com.maxy.mixin;

import java.util.Set;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.maxy.Config;
import com.maxy.section.contract.VanillaCompat;

import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkType;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.lighting.LevelLightEngine;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Keeps vanilla column NBT for column metadata only.
 *
 * <p>Section payloads (block states, biomes, block entities, ticks, post-processing, light and
 * the light-correct flag) are owned by {@code SectionStore}. The vanilla column file still carries
 * Status, heightmaps, structures, attachments and other column-scoped metadata.</p>
 *
 * <p>Only {@code LEVELCHUNK} saves/loads are changed; {@code PROTOCHUNK} serialization keeps the
 * vanilla behavior used by generation.</p>
 */
@VanillaCompat
@Mixin(ChunkSerializer.class)
public abstract class ChunkSerializerMixin {
    @Unique
    private static final ThreadLocal<Boolean> MAXY_SUPPRESS_SECTION_PAYLOAD =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Unique
    private static final LevelChunkSection[] MAXY_EMPTY_SECTIONS = new LevelChunkSection[0];

    /**
     * The section Ys of the sparse chunk being written, ascending (null: not a sparse write). A sparse chunk is written
     * from the sections it holds only: vanilla's writer takes every section of the dimension and encodes each one's
     * block and biome containers, so a save would cost the dimension's height.
     */
    @Unique
    private static final ThreadLocal<int[]> MAXY_HELD = new ThreadLocal<>();

    @Unique
    private static final Set<BlockPos> MAXY_EMPTY_BLOCK_ENTITIES = Set.of();

    @Unique
    private static final ShortList[] MAXY_EMPTY_POST_PROCESSING = new ShortList[0];

    @Unique
    private static boolean maxy$isLevelChunk(ChunkAccess chunk) {
        return chunk.getPersistedStatus().getChunkType() == ChunkType.LEVELCHUNK;
    }

    @Unique
    private static boolean maxy$suppressing() {
        return MAXY_SUPPRESS_SECTION_PAYLOAD.get();
    }

    @Unique
    private static boolean maxy$sectionStorageEnabled() {
        return Config.p3Enabled()
                && Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get();
    }

    @WrapMethod(method = "write")
    private static CompoundTag maxy$writeColumnMetadataOnly(
            ServerLevel level,
            ChunkAccess chunk,
            Operation<CompoundTag> original) {
        MAXY_HELD.remove();
        try {
            return maxy$writeInner(level, chunk, original);
        } finally {
            MAXY_HELD.remove();
        }
    }

    @Unique
    private static CompoundTag maxy$writeInner(ServerLevel level, ChunkAccess chunk, Operation<CompoundTag> original) {
        if (!maxy$isLevelChunk(chunk) || !maxy$sectionStorageEnabled()) {
            return original.call(level, chunk);
        }

        MAXY_SUPPRESS_SECTION_PAYLOAD.set(Boolean.TRUE);
        try {
            CompoundTag tag = original.call(level, chunk);
            maxy$stripSectionPayload(tag);
            return tag;
        } finally {
            MAXY_SUPPRESS_SECTION_PAYLOAD.remove();
        }
    }

    @WrapMethod(method = "read")
    private static ProtoChunk maxy$readColumnMetadataOnly(
            ServerLevel level,
            PoiManager poiManager,
            RegionStorageInfo regionStorageInfo,
            ChunkPos pos,
            CompoundTag tag,
            Operation<ProtoChunk> original) {
        if (ChunkSerializer.getChunkTypeFromTag(tag) != ChunkType.LEVELCHUNK
                || !maxy$sectionStorageEnabled()) {
            return original.call(level, poiManager, regionStorageInfo, pos, tag);
        }

        maxy$stripSectionPayload(tag);
        ProtoChunk result = original.call(level, poiManager, regionStorageInfo, pos, tag);
        // Section light for persisted LEVELCHUNKs is owned by SectionStore/SectionRuntime; mark
        // light correct so vanilla's LOADING_PYRAMID does not flood sky light through an empty
        // 8k/1M column before SectionRuntime restores the section layers.
        result.setLightCorrect(true);
        // Prefetch column metadata and raw carver snapshot NBT in parallel on this chunk-load
        // worker thread so SectionRuntime.onChunkLoad hits RAM on the server thread.
        com.maxy.section.SectionRuntime.prefetchColumnOnRead(level, pos);
        return result;
    }

    /**
     * The array the stored sections are read into has the dimension's length in vanilla. A column read without stored
     * sections (every LEVELCHUNK, whose payload MaxY strips) needs none: a sparse chunk takes the sections it is given
     * into its table, and there are none. Only a read that does carry sections (a PROTOCHUNK) keeps the full-length
     * transient array.
     */
    @WrapOperation(
            method = "read",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerLevel;getSectionsCount()I"))
    private static int maxy$readArrayLength(
            ServerLevel level, Operation<Integer> original, @com.llamalad7.mixinextras.sugar.Local(argsOnly = true) CompoundTag tag) {
        if (tag.getList("sections", 10).isEmpty() && com.maxy.section.ColumnSections.sparseFor(level)) {
            return 0;
        }
        return original.call(level);
    }

    @Unique
    private static void maxy$stripSectionPayload(CompoundTag tag) {
        tag.remove("sections");
        tag.remove("block_entities");
        tag.remove("block_ticks");
        tag.remove("fluid_ticks");
        tag.remove("PostProcessing");
        tag.remove("isLightOn");
    }

    @WrapOperation(
            method = "write",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"))
    private static LevelChunkSection[] maxy$skipSectionArray(
            ChunkAccess chunk,
            Operation<LevelChunkSection[]> original) {
        if (maxy$suppressing()) {
            return MAXY_EMPTY_SECTIONS;
        }
        // A sparse chunk has no per-height array: the writer gets one built for it (empty sections where it holds none).
        com.maxy.section.SectionTable table = com.maxy.section.ColumnSections.table(chunk);
        if (table == null) {
            return original.call(chunk);
        }
        int[] ys = table.ys();
        LevelChunkSection[] held = new LevelChunkSection[ys.length];
        for (int index = 0; index < ys.length; index++) {
            held[index] = table.get(ys[index]);
        }
        MAXY_HELD.set(ys);
        return held;
    }

    /** In a sparse write the array holds only the held sections, so a section Y maps to its place among them. */
    @WrapOperation(
            method = "write",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getSectionIndexFromSectionY(I)I"))
    private static int maxy$heldIndex(ChunkAccess chunk, int sectionY, Operation<Integer> original) {
        int[] held = MAXY_HELD.get();
        if (held == null) {
            return original.call(chunk, sectionY);
        }
        int slot = java.util.Arrays.binarySearch(held, sectionY);
        return slot >= 0 ? slot : -1;
    }

    @WrapOperation(
            method = "write",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getBlockEntitiesPos()Ljava/util/Set;"))
    private static Set<BlockPos> maxy$skipBlockEntities(
            ChunkAccess chunk,
            Operation<Set<BlockPos>> original) {
        return maxy$suppressing() ? MAXY_EMPTY_BLOCK_ENTITIES : original.call(chunk);
    }

    @WrapOperation(
            method = "write",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getPostProcessing()[Lit/unimi/dsi/fastutil/shorts/ShortList;"))
    private static ShortList[] maxy$skipPostProcessing(
            ChunkAccess chunk,
            Operation<ShortList[]> original) {
        if (maxy$suppressing()) {
            return MAXY_EMPTY_POST_PROCESSING;
        }
        if (!com.maxy.section.ColumnSections.isSparse(chunk)) {
            return original.call(chunk);
        }
        // No marks (nearly always): none are written, instead of one empty list for every section of the dimension.
        return com.maxy.section.ColumnSections.hasPostProcessing(chunk)
                ? com.maxy.section.ColumnSections.denseSnapshotPostProcessing(chunk)
                : MAXY_EMPTY_POST_PROCESSING;
    }

    @WrapOperation(
            method = "write",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/chunk/storage/ChunkSerializer;saveTicks(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/world/level/chunk/ChunkAccess$TicksToSave;)V"))
    private static void maxy$skipTicks(
            ServerLevel level,
            CompoundTag tag,
            ChunkAccess.TicksToSave ticks,
            Operation<Void> original) {
        if (!maxy$suppressing()) {
            original.call(level, tag, ticks);
        }
    }

    @WrapOperation(
            method = "write",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;getMinLightSection()I"))
    private static int maxy$skipLightStart(LevelLightEngine lightEngine, Operation<Integer> original) {
        if (maxy$suppressing()) {
            return 0;
        }
        int[] held = MAXY_HELD.get();
        return held == null ? original.call(lightEngine) : held.length == 0 ? 0 : held[0] - 1;
    }

    @WrapOperation(
            method = "write",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;getMaxLightSection()I"))
    private static int maxy$skipLightEnd(LevelLightEngine lightEngine, Operation<Integer> original) {
        if (maxy$suppressing()) {
            return 0;
        }
        int[] held = MAXY_HELD.get();
        return held == null ? original.call(lightEngine) : held.length == 0 ? 0 : held[held.length - 1] + 2;
    }
}
