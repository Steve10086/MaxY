package com.maxy.client;

import com.maxy.mixin.LightEngineAccessor;
import com.maxy.section.ColumnSections;
import com.maxy.section.SectionLightStorageAccess;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * Client chunks of MaxY's dimension types are sparse like the server's (ColumnSections): the sections the server
 * sent, by Y. Vanilla's client code that walks the whole column (light enabling and removal, the vanilla chunk packet)
 * is replaced here by the same work over the sections the chunk holds, so nothing on the client follows the
 * dimension's height. Client thread only.
 */
public final class ClientSparse {
    /** The sections each forgotten chunk held when its forget packet arrived (the light removal runs later). */
    private static final Long2ObjectOpenHashMap<int[]> FORGOTTEN = new Long2ObjectOpenHashMap<>();

    private ClientSparse() {
    }

    /** Vanilla's enableChunkLight for a sparse chunk: the held sections only. */
    public static void enableChunkLight(ClientLevel level, LevelChunk chunk, int x, int z) {
        LevelLightEngine engine = level.getChunkSource().getLightEngine();
        ChunkPos pos = chunk.getPos();
        ColumnSections.forEach(chunk, (sectionY, section) -> {
            SectionPos sectionPos = SectionPos.of(pos, sectionY);
            engine.updateSectionStatus(sectionPos, section.hasOnlyAir());
            keepSentSkyData(engine, sectionPos, section.hasOnlyAir());
            level.setSectionDirtyWithNeighbors(x, sectionY, z);
        });
    }

    /**
     * After vanilla's {@code updateSectionStatus}: an air section the server sent sky data for is enabled like on
     * the server, otherwise it would read the unloaded default (0 below y 64).
     */
    public static void keepSentSkyData(LevelLightEngine engine, SectionPos pos, boolean isEmpty) {
        if (isEmpty && engine.getLayerListener(LightLayer.SKY) instanceof LightEngineAccessor accessor
                && accessor.maxy$getStorage() instanceof SectionLightStorageAccess storage
                && storage.maxy$hasQueuedData(pos.asLong())) {
            storage.maxy$enableSection(pos.asLong());
        }
    }

    /** A section the chunk no longer holds: the renderer must mesh it again (as air). */
    public static void sectionReleased(LevelChunk chunk, int sectionY) {
        if (chunk.getLevel() instanceof ClientLevel level) {
            level.setSectionDirtyWithNeighbors(chunk.getPos().x, sectionY, chunk.getPos().z);
        }
    }

    /** The forget packet arrives before the chunk is dropped: note which sections it held. */
    public static void noteForgotten(ClientLevel level, ChunkPos pos) {
        // As in a drop: a chunk the cache still holds outside its range counts (ClientChunkDropMixin).
        ClientChunkDrop.dropping = pos;
        LevelChunk chunk;
        try {
            chunk = level.getChunkSource().getChunk(pos.x, pos.z, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
        } finally {
            ClientChunkDrop.dropping = null;
        }
        if (chunk != null && ColumnSections.isSparse(chunk)) {
            FORGOTTEN.put(pos.toLong(), ColumnSections.table(chunk).ys());
        }
    }

    /**
     * Vanilla's queueLightRemoval loops every light section of the dimension; for a sparse chunk only the light
     * sections around the held ones can have data. Returns false for a chunk that was not sparse (vanilla runs).
     */
    public static boolean queueLightRemoval(ClientLevel level, ChunkPos pos) {
        int[] held = FORGOTTEN.remove(pos.toLong());
        if (held == null) {
            return false;
        }
        level.queueLightUpdate(() -> {
            LevelLightEngine engine = level.getLightEngine();
            engine.setLightEnabled(pos, false);
            IntOpenHashSet lightSections = new IntOpenHashSet();
            for (int sectionY : held) {
                lightSections.add(sectionY - 1);
                lightSections.add(sectionY);
                lightSections.add(sectionY + 1);
            }
            for (int sectionY : lightSections) {
                if (sectionY < engine.getMinLightSection() || sectionY >= engine.getMaxLightSection()) {
                    continue;
                }
                SectionPos sectionPos = SectionPos.of(pos, sectionY);
                engine.queueSectionData(LightLayer.BLOCK, sectionPos, null);
                engine.queueSectionData(LightLayer.SKY, sectionPos, null);
            }
            for (int sectionY : held) {
                engine.updateSectionStatus(SectionPos.of(pos, sectionY), true);
            }
        });
        return true;
    }

    /**
     * A vanilla chunk packet (no MaxY section entries) for a sparse chunk: its buffer holds every section of the
     * column in order. Sections with blocks are kept, air sections are not held.
     */
    public static void readVanillaSections(LevelChunk chunk, FriendlyByteBuf buffer) {
        int minSection = chunk.getMinSection();
        for (int index = 0; index < chunk.getSectionsCount(); index++) {
            LevelChunkSection section = ColumnSections.newSection(chunk);
            section.read(buffer);
            if (section.hasOnlyAir()) {
                ColumnSections.release(chunk, minSection + index);
            } else {
                ColumnSections.install(chunk, minSection + index, section);
            }
        }
    }
}
