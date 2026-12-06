package com.maxy.client;

import java.util.ArrayList;
import java.util.List;

import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkAccessAccessor;
import com.maxy.mixin.LightEngineAccessor;
import com.maxy.network.SectionBatchPayload;
import com.maxy.section.SectionLightStorageAccess;

import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * Applies a {@link SectionBatchPayload}: replaces the sent sections of columns the client has,
 * queues their light layers and re-meshes only them and their neighbours (a chunk packet re-meshes
 * every section of the column). Columns the client does not have yet are skipped: their chunk
 * packet, built when it is sent, already holds the current sections.
 */
public final class SectionBatchClient {
    private record SectionUpdate(int sectionY, LevelChunkSection section, byte flags, byte[] sky, byte[] block) {
    }

    private SectionBatchClient() {
    }

    // TEMP client diagnostics (far-ring flicker / stuck sections): how often a section the client holds is told
    // "unloaded" again, and the updates dropped because the client has no such column yet. Render thread only.
    private static ClientLevel trackedLevel;
    private static final it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap LAST = new it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap();
    private static final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap UNLOADS = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private static final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap RESENDS = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private static long nullSkyLoaded;
    private static long skippedColumns;
    private static long skippedLoaded;
    private static long lastReport;

    private static void track(ClientLevel level, int chunkX, int sectionY, int chunkZ, boolean loaded) {
        if (trackedLevel != level) {
            trackedLevel = level;
            LAST.clear();
            UNLOADS.clear();
            RESENDS.clear();
            nullSkyLoaded = 0;
            skippedColumns = 0;
            skippedLoaded = 0;
        }
        long pos = SectionPos.asLong(chunkX, sectionY, chunkZ);
        byte last = LAST.getOrDefault(pos, (byte) -1);
        byte now = (byte) (loaded ? 1 : 0);
        LAST.put(pos, now);
        if (last == 1 && now == 1) {
            int count = RESENDS.addTo(pos, 1) + 1;
            if (count == 3 || count == 6 || count == 12) {
                MaxYMod.LOGGER.info("CLIENTRESEND section {},{},{} sent loaded again (#{})", chunkX, sectionY, chunkZ, count);
            }
        }
        if (last == 1 && now == 0) {
            int count = UNLOADS.addTo(pos, 1) + 1;
            if (count >= 2) {
                MaxYMod.LOGGER.info("CLIENTFLIP section {},{},{} unloaded again (unload #{})", chunkX, sectionY, chunkZ, count);
            }
        }
    }

    private static void report(ClientLevel level) {
        long now = System.currentTimeMillis();
        if (now - lastReport < 10_000 || (skippedColumns == 0 && UNLOADS.isEmpty() && RESENDS.isEmpty())) {
            return;
        }
        lastReport = now;
        int twice = 0;
        int max = 0;
        for (int count : UNLOADS.values()) {
            if (count >= 2) {
                twice++;
            }
            max = Math.max(max, count);
        }
        int resent = 0;
        int resendMax = 0;
        for (int count : RESENDS.values()) {
            resent++;
            resendMax = Math.max(resendMax, count);
        }
        MaxYMod.LOGGER.info("CLIENTNET sections={} unloadedAfterLoaded={} >=2:{} max={} resentLoaded={} resendMax={} loadedWithoutSky={} skippedColumnUpdates={} (loaded sections in them: {})",
                LAST.size(), UNLOADS.size(), twice, max, resent, resendMax, nullSkyLoaded, skippedColumns, skippedLoaded);
        MaxYMod.LOGGER.info("CLIENTCOLUMNS {}", com.maxy.network.ReceivedSections.stats());
    }

    public static void apply(byte[] data) {
        if (!com.maxy.network.NetStats.ENABLED) {
            applyBatch(data);
            return;
        }
        long start = System.nanoTime();
        applyBatch(data);
        com.maxy.MaxYMod.LOGGER.info("MaxY netstat client: batch {} KB applied in {} ms",
                data.length / 1024, String.format("%.2f", (System.nanoTime() - start) / 1e6));
    }

    private static void applyBatch(byte[] data) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(data));
        try {
            int columns = buffer.readVarInt();
            for (int column = 0; column < columns; column++) {
                applyColumn(level, biomes, buffer);
            }
        } catch (RuntimeException failure) {
            MaxYMod.LOGGER.warn("MaxY: malformed section batch", failure);
        }
    }

    private static void applyColumn(ClientLevel level, Registry<Biome> biomes, FriendlyByteBuf buffer) {
        int chunkX = buffer.readVarInt();
        int chunkZ = buffer.readVarInt();

        int heightmapCount = buffer.readVarInt();
        Heightmap.Types[] heightmapTypes = new Heightmap.Types[heightmapCount];
        long[][] heightmapData = new long[heightmapCount][];
        for (int index = 0; index < heightmapCount; index++) {
            heightmapTypes[index] = Heightmap.Types.values()[buffer.readVarInt()];
            heightmapData[index] = buffer.readLongArray();
        }

        int sectionCount = buffer.readVarInt();
        List<SectionUpdate> updates = new ArrayList<>(sectionCount);
        for (int index = 0; index < sectionCount; index++) {
            int sectionY = buffer.readVarInt();
            byte flags = buffer.readByte();
            LevelChunkSection section = new LevelChunkSection(biomes);
            if ((flags & SectionBatchPayload.LOADED) != 0) {
                int length = buffer.readVarInt();
                section.read(new FriendlyByteBuf(buffer.readSlice(length)));
            }
            byte[] sky = (flags & SectionBatchPayload.SKY) != 0 ? readLayer(buffer) : null;
            byte[] block = (flags & SectionBatchPayload.BLOCK) != 0 ? readLayer(buffer) : null;
            updates.add(new SectionUpdate(sectionY, section, flags, sky, block));
        }

        int blockEntityCount = buffer.readVarInt();
        List<BlockPos> blockEntityPositions = new ArrayList<>(blockEntityCount);
        List<BlockEntityType<?>> blockEntityTypes = new ArrayList<>(blockEntityCount);
        List<CompoundTag> blockEntityTags = new ArrayList<>(blockEntityCount);
        for (int index = 0; index < blockEntityCount; index++) {
            blockEntityPositions.add(BlockPos.of(buffer.readLong()));
            blockEntityTypes.add(BuiltInRegistries.BLOCK_ENTITY_TYPE.byId(buffer.readVarInt()));
            blockEntityTags.add(buffer.readNbt());
        }

        if (!(level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false) instanceof LevelChunk chunk)) {
            skippedColumns++;
            for (SectionUpdate update : updates) {
                if ((update.flags() & SectionBatchPayload.LOADED) != 0) {
                    skippedLoaded++;
                }
            }
            report(level);
            return;
        }

        for (SectionUpdate update : updates) {
            int index = chunk.getSectionIndexFromSectionY(update.sectionY());
            if (index < 0 || index >= chunk.getSectionsCount()) {
                continue;
            }
            int minY = SectionPos.sectionToBlockCoord(update.sectionY());
            for (BlockPos pos : List.copyOf(chunk.getBlockEntities().keySet())) {
                if (pos.getY() >= minY && pos.getY() < minY + 16) {
                    chunk.removeBlockEntity(pos);
                }
            }
            if ((update.flags() & SectionBatchPayload.LOADED) == 0 && com.maxy.section.ColumnSections.isSparse(chunk)) {
                com.maxy.section.ColumnSections.release(chunk, update.sectionY());
            } else {
                com.maxy.section.ColumnSections.install(chunk, update.sectionY(), update.section());
            }
            com.maxy.network.ReceivedSections.section(chunkX, chunkZ, index, (update.flags() & SectionBatchPayload.LOADED) != 0);
            track(level, chunkX, update.sectionY(), chunkZ, (update.flags() & SectionBatchPayload.LOADED) != 0);
        }
        report(level);
        for (int index = 0; index < heightmapCount; index++) {
            chunk.setHeightmap(heightmapTypes[index], heightmapData[index]);
        }
        for (int index = 0; index < blockEntityCount; index++) {
            BlockEntity entity = chunk.getBlockEntity(blockEntityPositions.get(index), LevelChunk.EntityCreationType.IMMEDIATE);
            CompoundTag tag = blockEntityTags.get(index);
            if (entity != null && tag != null && entity.getType() == blockEntityTypes.get(index)) {
                entity.handleUpdateTag(tag, level.registryAccess());
            }
        }

        // Like vanilla's chunk packet: light (and then the re-mesh) in the light update phase.
        level.queueLightUpdate(() -> {
            LevelLightEngine lightEngine = level.getLightEngine();
            for (SectionUpdate update : updates) {
                SectionPos pos = SectionPos.of(chunkX, update.sectionY(), chunkZ);
                byte flags = update.flags();
                if ((flags & SectionBatchPayload.LOADED) == 0) {
                    lightEngine.queueSectionData(LightLayer.SKY, pos, null);
                    lightEngine.queueSectionData(LightLayer.BLOCK, pos, null);
                    storage(lightEngine, LightLayer.SKY, storage -> storage.maxy$disableSection(pos.asLong()));
                    storage(lightEngine, LightLayer.BLOCK, storage -> storage.maxy$disableSection(pos.asLong()));
                } else {
                    if (layer(update.sky(), flags, SectionBatchPayload.SKY_EMPTY) == null) {
                        nullSkyLoaded++;
                    }
                    lightEngine.queueSectionData(LightLayer.SKY, pos, layer(update.sky(), flags, SectionBatchPayload.SKY_EMPTY));
                    lightEngine.queueSectionData(LightLayer.BLOCK, pos, layer(update.block(), flags, SectionBatchPayload.BLOCK_EMPTY));
                    boolean empty = update.section().hasOnlyAir();
                    lightEngine.updateSectionStatus(pos, empty);
                    if (empty && (flags & (SectionBatchPayload.SKY | SectionBatchPayload.SKY_EMPTY)) != 0) {
                        // A loaded air section keeps its sky data (as in a chunk packet, ClientSkyDataMixin).
                        storage(lightEngine, LightLayer.SKY, storage -> storage.maxy$enableSection(pos.asLong()));
                    }
                }
                level.setSectionDirtyWithNeighbors(chunkX, update.sectionY(), chunkZ);
            }
        });
    }

    private static byte[] readLayer(FriendlyByteBuf buffer) {
        byte[] layer = new byte[DataLayer.SIZE];
        buffer.readBytes(layer);
        return layer;
    }

    private static DataLayer layer(byte[] data, byte flags, byte emptyFlag) {
        if (data != null) {
            return new DataLayer(data);
        }
        return (flags & emptyFlag) != 0 ? new DataLayer() : null;
    }

    private static void storage(LevelLightEngine engine, LightLayer layer,
            java.util.function.Consumer<SectionLightStorageAccess> action) {
        if (engine.getLayerListener(layer) instanceof LightEngineAccessor accessor
                && accessor.maxy$getStorage() instanceof SectionLightStorageAccess storage) {
            action.accept(storage);
        }
    }
}
