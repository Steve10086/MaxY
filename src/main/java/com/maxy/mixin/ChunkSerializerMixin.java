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
        return original.call(level, poiManager, regionStorageInfo, pos, tag);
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
        return maxy$suppressing() ? MAXY_EMPTY_SECTIONS : original.call(chunk);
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
        return maxy$suppressing() ? MAXY_EMPTY_POST_PROCESSING : original.call(chunk);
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
        return maxy$suppressing() ? 0 : original.call(lightEngine);
    }

    @WrapOperation(
            method = "write",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;getMaxLightSection()I"))
    private static int maxy$skipLightEnd(LevelLightEngine lightEngine, Operation<Integer> original) {
        return maxy$suppressing() ? 0 : original.call(lightEngine);
    }
}
