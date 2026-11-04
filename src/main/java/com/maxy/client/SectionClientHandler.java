package com.maxy.client;

import java.util.ArrayList;
import java.util.List;

import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.network.SectionUpdatePayload;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

public final class SectionClientHandler {
    private SectionClientHandler() {
    }

    public static void handle(SectionUpdatePayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return;
        }

        long sectionPos = payload.sectionPos();
        int sectionX = SectionPos.x(sectionPos);
        int sectionY = SectionPos.y(sectionPos);
        int sectionZ = SectionPos.z(sectionPos);
        if (sectionY < level.getMinSection() || sectionY >= level.getMaxSection()) {
            return;
        }

        LevelChunk chunk = level.getChunkSource().getChunk(sectionX, sectionZ, false);
        if (chunk == null) {
            return;
        }

        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        int index = chunk.getSectionIndexFromSectionY(sectionY);
        if (index < 0 || index >= sections.length) {
            return;
        }

        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        LevelChunkSection section = payload.sectionData().length == 0
                ? new LevelChunkSection(biomes)
                : SectionUpdatePayload.decodeSection(payload.sectionData(), biomes);
        sections[index] = section;

        removeBlockEntities(chunk, sectionPos);

        for (CompoundTag tag : payload.blockEntities()) {
            BlockPos blockPos = readBlockPos(tag);
            if (blockPos == null || SectionPos.asLong(blockPos) != sectionPos) {
                continue;
            }

            BlockState state = section.getBlockState(
                    SectionPos.sectionRelative(blockPos.getX()),
                    SectionPos.sectionRelative(blockPos.getY()),
                    SectionPos.sectionRelative(blockPos.getZ()));
            if (!state.hasBlockEntity()) {
                continue;
            }

            BlockEntity blockEntity = BlockEntity.loadStatic(blockPos, state, tag, level.registryAccess());
            if (blockEntity != null) {
                chunk.addAndRegisterBlockEntity(blockEntity);
            }
        }

        SectionPos pos = SectionPos.of(sectionPos);
        applyLight(level, LightLayer.BLOCK, pos, payload.blockLight());
        applyLight(level, LightLayer.SKY, pos, payload.skyLight());
        level.getLightEngine().updateSectionStatus(pos, section.hasOnlyAir());
        level.setSectionDirtyWithNeighbors(sectionX, sectionY, sectionZ);
    }

    private static void applyLight(ClientLevel level, LightLayer layer, SectionPos pos, byte[] data) {
        if (data.length == DataLayer.SIZE) {
            level.getLightEngine().queueSectionData(layer, pos, new DataLayer(data));
        } else {
            level.getLightEngine().queueSectionData(layer, pos, null);
        }
    }

    private static void removeBlockEntities(LevelChunk chunk, long sectionPos) {
        List<BlockPos> positions = new ArrayList<>();
        for (BlockPos blockPos : chunk.getBlockEntities().keySet()) {
            if (SectionPos.asLong(blockPos) == sectionPos) {
                positions.add(blockPos);
            }
        }

        for (BlockPos blockPos : positions) {
            chunk.removeBlockEntity(blockPos);
        }
    }

    private static BlockPos readBlockPos(CompoundTag tag) {
        if (!tag.contains("x", Tag.TAG_INT) || !tag.contains("y", Tag.TAG_INT) || !tag.contains("z", Tag.TAG_INT)) {
            return null;
        }

        return new BlockPos(tag.getInt("x"), tag.getInt("y"), tag.getInt("z"));
    }
}
