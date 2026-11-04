package com.maxy.network;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.jetbrains.annotations.Nullable;

public final class SectionNetwork {
    private SectionNetwork() {
    }

    public static void broadcast(
            ServerLevel level,
            long sectionPos,
            LevelChunkSection section,
            List<CompoundTag> blockEntities) {
        broadcast(level, sectionPos, section, blockEntities, null, null);
    }

    private static void broadcast(
            ServerLevel level,
            long sectionPos,
            LevelChunkSection section,
            List<CompoundTag> blockEntities,
            @Nullable byte[] storedBlockLight,
            @Nullable byte[] storedSkyLight) {
        if (!Config.SECTION_NETWORK_SYNC_ENABLED.get()) {
            return;
        }

        try {
            SectionPos pos = SectionPos.of(sectionPos);
            byte[] sectionData;
            byte[] blockLight;
            byte[] skyLight;
            List<CompoundTag> tags;
            if (section == null || section.hasOnlyAir()) {
                sectionData = new byte[0];
                blockLight = new byte[0];
                skyLight = new byte[0];
                tags = List.of();
            } else {
                sectionData = SectionUpdatePayload.encodeSection(section);
                blockLight = normalizeLight(storedBlockLight, level, LightLayer.BLOCK, pos);
                skyLight = normalizeLight(storedSkyLight, level, LightLayer.SKY, pos);
                tags = blockEntities == null ? List.of() : List.copyOf(blockEntities);
            }

            SectionUpdatePayload payload =
                    new SectionUpdatePayload(sectionPos, sectionData, blockLight, skyLight, tags);
            ChunkPos chunkPos = new ChunkPos(SectionPos.x(sectionPos), SectionPos.z(sectionPos));
            for (ServerPlayer player : level.getChunkSource().chunkMap.getPlayers(chunkPos, false)) {
                player.connection.send(payload);
            }
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.warn("Failed to broadcast section update at {}", formatPos(sectionPos), exception);
        }
    }

    public static void sendLightUpdate(ServerLevel level, ChunkPos chunkPos) {
        if (!level.dimensionType().hasSkyLight()) {
            return;
        }

        try {
            List<ServerPlayer> players = List.copyOf(
                    level.getChunkSource().chunkMap.getPlayers(chunkPos, false));
            if (players.isEmpty()) {
                return;
            }

            ClientboundLightUpdatePacket packet = new ClientboundLightUpdatePacket(
                    chunkPos,
                    level.getLightEngine(),
                    null,
                    new BitSet());
            for (ServerPlayer player : players) {
                player.connection.send(packet);
            }
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.warn("Failed to send light update at {}", chunkPos, exception);
        }
    }

    public static void sendSection(ServerLevel level, long sectionPos) {
        sendSection(level, sectionPos, null, null);
    }

    public static void sendSection(
            ServerLevel level,
            long sectionPos,
            @Nullable byte[] storedBlockLight,
            @Nullable byte[] storedSkyLight) {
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

            broadcast(level, sectionPos, sections[index], blockEntities, storedBlockLight, storedSkyLight);
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.warn("Failed to send section update at {}", formatPos(sectionPos), exception);
        }
    }

    private static byte[] normalizeLight(
            @Nullable byte[] storedLight,
            ServerLevel level,
            LightLayer layer,
            SectionPos pos) {
        if (storedLight != null) {
            return storedLight.length == DataLayer.SIZE ? storedLight.clone() : new byte[0];
        }

        return copyLightData(level, layer, pos);
    }

    private static byte[] copyLightData(ServerLevel level, LightLayer layer, SectionPos pos) {
        DataLayer data = level.getLightEngine().getLayerListener(layer).getDataLayerData(pos);
        if (data == null) {
            return new byte[0];
        }

        byte[] bytes = data.getData();
        return bytes.length == DataLayer.SIZE ? bytes.clone() : new byte[0];
    }

    private static String formatPos(long pos) {
        return "(" + SectionPos.x(pos) + ", " + SectionPos.y(pos) + ", " + SectionPos.z(pos) + ")";
    }
}
