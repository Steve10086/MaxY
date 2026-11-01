package com.maxy.network;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

public final class SectionNetwork {
    private SectionNetwork() {
    }

    public static void broadcast(
            ServerLevel level,
            long sectionPos,
            LevelChunkSection section,
            List<CompoundTag> blockEntities) {
        if (!Config.SECTION_NETWORK_SYNC_ENABLED.get()) {
            return;
        }

        try {
            byte[] sectionData;
            List<CompoundTag> tags;
            if (section == null || section.hasOnlyAir()) {
                sectionData = new byte[0];
                tags = List.of();
            } else {
                sectionData = SectionUpdatePayload.encodeSection(section);
                tags = blockEntities == null ? List.of() : List.copyOf(blockEntities);
            }

            SectionUpdatePayload payload = new SectionUpdatePayload(sectionPos, sectionData, tags);
            ChunkPos chunkPos = new ChunkPos(SectionPos.x(sectionPos), SectionPos.z(sectionPos));
            for (ServerPlayer player : level.getChunkSource().chunkMap.getPlayers(chunkPos, false)) {
                player.connection.send(payload);
            }
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.warn("Failed to broadcast section update at {}", formatPos(sectionPos), exception);
        }
    }

    public static void sendSection(ServerLevel level, long sectionPos) {
        if (!Config.SECTION_NETWORK_SYNC_ENABLED.get()) {
            return;
        }

        try {
            int sectionY = SectionPos.y(sectionPos);
            if (sectionY < level.getMinSection() || sectionY >= level.getMaxSection()) {
                return;
            }

            LevelChunk chunk = level.getChunk(SectionPos.x(sectionPos), SectionPos.z(sectionPos));
            LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
            int index = chunk.getSectionIndexFromSectionY(sectionY);
            if (index < 0 || index >= sections.length) {
                return;
            }

            List<CompoundTag> blockEntities = new ArrayList<>();
            for (Map.Entry<BlockPos, BlockEntity> entry : chunk.getBlockEntities().entrySet()) {
                if (SectionPos.asLong(entry.getKey()) != sectionPos) {
                    continue;
                }

                BlockEntity blockEntity = entry.getValue();
                if (blockEntity != null && !blockEntity.isRemoved()) {
                    blockEntities.add(blockEntity.saveWithFullMetadata(level.registryAccess()));
                }
            }

            broadcast(level, sectionPos, sections[index], blockEntities);
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.warn("Failed to send section update at {}", formatPos(sectionPos), exception);
        }
    }

    private static String formatPos(long pos) {
        return "(" + SectionPos.x(pos) + ", " + SectionPos.y(pos) + ", " + SectionPos.z(pos) + ")";
    }
}
