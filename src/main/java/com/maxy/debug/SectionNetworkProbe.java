package com.maxy.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.maxy.MaxYMod;

import net.minecraft.world.level.chunk.LevelChunk;

public final class SectionNetworkProbe {
    public static volatile boolean enabled;

    private static final List<Capture> CAPTURES = new ArrayList<>();

    private SectionNetworkProbe() {
    }

    public static void record(LevelChunk chunk, Set<Long> changedSections) {
        if (!enabled) {
            return;
        }

        Capture capture = new Capture(
                chunk.getPos().toLong(),
                Set.copyOf(changedSections == null ? Set.of() : changedSections));
        CAPTURES.add(capture);
        MaxYMod.LOGGER.info(
                "[SectionNetworkProbe] send chunk={} changed={}",
                capture.chunkKey(),
                capture.changedSections());
    }

    public static List<Capture> captures() {
        return List.copyOf(CAPTURES);
    }

    public static void reset() {
        CAPTURES.clear();
    }

    public record Capture(long chunkKey, Set<Long> changedSections) {
    }
}
