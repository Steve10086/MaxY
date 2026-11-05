package com.maxy.network;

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
    public static final String SECTION_MASK_KEY = "maxy:section_mask";
    public static final String SECTION_LENGTHS_KEY = "maxy:section_lengths";
    public static final byte SECTION_MASK_LOADED = 1;
    public static final byte SECTION_MASK_CHANGED = 2;

    private static final ThreadLocal<Set<Integer>> CHANGED_SECTIONS = new ThreadLocal<>();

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
        if (players.isEmpty()) {
            return;
        }

        Set<Integer> changedSections = changedIndices(chunk, changedSectionPositions);
        Set<Integer> previous = CHANGED_SECTIONS.get();
        CHANGED_SECTIONS.set(changedSections);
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
        }
    }

    @Nullable
    public static Set<Integer> changedSectionIndices() {
        return CHANGED_SECTIONS.get();
    }

    public static boolean hasSectionMask(CompoundTag tag) {
        return tag.contains(SECTION_MASK_KEY, Tag.TAG_BYTE_ARRAY);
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
