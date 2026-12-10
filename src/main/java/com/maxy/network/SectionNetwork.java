package com.maxy.network;

import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.annotation.Nullable;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

public final class SectionNetwork {
    /**
     * Sparse section update metadata. Each entry is one section index; the payload for an entry is
     * the serialized {@code LevelChunkSection} of {@code SECTION_LENGTHS_KEY[index]} bytes. An
     * entry with the loaded flag clear means "this section is now empty".
     */
    public static final String SECTION_INDICES_KEY = "maxy:section_indices";
    public static final String SECTION_FLAGS_KEY = "maxy:section_flags";
    public static final String SECTION_LENGTHS_KEY = "maxy:section_lengths";
    public static final byte SECTION_MASK_LOADED = 1;
    /** Whether the entries are the column's whole loaded set (else only changed sections). */
    public static final String FULL_SNAPSHOT_KEY = "maxy:full_snapshot";

    /**
     * What the column declares beyond the sections it holds (see {@code com.maxy.api.FarSections}): bits by
     * section index. Fixed for a column, so only chunk packets carry it.
     */
    public static final String SURFACE_SECTIONS_KEY = "maxy:surface_sections";
    public static final String AIR_SECTIONS_KEY = "maxy:air_sections";

    private static final ThreadLocal<Set<Integer>> CHANGED_SECTIONS = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> FULL_SNAPSHOT = new ThreadLocal<>();

    private SectionNetwork() {
    }

    public static void sendChunk(
            ServerLevel level,
            LevelChunk chunk,
            Set<Long> changedSectionPositions) {
        if (!Config.SECTION_NETWORK_SYNC_ENABLED.get()) {
            return;
        }

        if (SectionRuntime.get(level) == null) {
            return;
        }

        ChunkPos chunkPos = chunk.getPos();
        List<ServerPlayer> players = List.copyOf(level.getChunkSource().chunkMap.getPlayers(chunkPos, false));
        if (changedSectionPositions != null) {
            // Incremental updates: section batches for clients that take them (SectionBatchPayload).
            List<ServerPlayer> batched = players.stream().filter(SectionBatchPayload::supports).toList();
            if (!batched.isEmpty()) {
                SectionBatchPayload.queue(level, chunk, changedSectionPositions, batched);
                players = players.stream().filter(player -> !SectionBatchPayload.supports(player)).toList();
            }
        }
        if (players.isEmpty()) {
            return;
        }

        Set<Integer> changedSections = changedIndices(chunk, changedSectionPositions);
        Set<Integer> previous = CHANGED_SECTIONS.get();
        Boolean previousFull = FULL_SNAPSHOT.get();
        CHANGED_SECTIONS.set(changedSections);
        FULL_SNAPSHOT.set(changedSectionPositions == null);
        try {
            ClientboundLevelChunkWithLightPacket packet = new ClientboundLevelChunkWithLightPacket(
                    chunk,
                    level.getLightEngine(),
                    null,
                    null);

            for (ServerPlayer player : players) {
                player.connection.send(packet);
            }
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.warn("Failed to send chunk section update at {}", chunkPos, exception);
        } finally {
            if (previous == null) {
                CHANGED_SECTIONS.remove();
            } else {
                CHANGED_SECTIONS.set(previous);
            }
            if (previousFull == null) {
                FULL_SNAPSHOT.remove();
            } else {
                FULL_SNAPSHOT.set(previousFull);
            }
        }
    }

    @Nullable
    public static Set<Integer> changedSectionIndices() {
        return CHANGED_SECTIONS.get();
    }

    public static boolean isFullSnapshot() {
        return Boolean.TRUE.equals(FULL_SNAPSHOT.get());
    }

    /** Section Ys as bits by section index; Ys outside the level are dropped. */
    public static long[] sectionBits(int[] sectionYs, int minSection, int sectionCount) {
        BitSet bits = new BitSet(sectionCount);
        for (int y : sectionYs) {
            int index = y - minSection;
            if (index >= 0 && index < sectionCount) {
                bits.set(index);
            }
        }
        return bits.toLongArray();
    }

    public static boolean hasSectionEntries(CompoundTag tag) {
        return tag.contains(SECTION_INDICES_KEY, Tag.TAG_INT_ARRAY);
    }

    private static Set<Integer> changedIndices(LevelChunk chunk, Set<Long> changedSectionPositions) {
        if (changedSectionPositions == null || changedSectionPositions.isEmpty()) {
            return Set.of();
        }

        ChunkPos chunkPos = chunk.getPos();
        Set<Integer> indices = new HashSet<>();
        for (long sectionPos : changedSectionPositions) {
            if (SectionPos.x(sectionPos) != chunkPos.x || SectionPos.z(sectionPos) != chunkPos.z) {
                continue;
            }

            int sectionY = SectionPos.y(sectionPos);
            int index = chunk.getSectionIndexFromSectionY(sectionY);
            if (index >= 0 && index < chunk.getSectionsCount()) {
                indices.add(index);
            }
        }

        return indices;
    }
}
