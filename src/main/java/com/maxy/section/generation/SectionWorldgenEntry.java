package com.maxy.section.generation;

import java.util.Objects;

import com.maxy.Config;
import com.maxy.section.SectionRuntime;

import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;

/**
 * Worldgen entry decision for P3.
 *
 * <p>A level is P3-managed when its runtime exists and its generator is a supported vanilla
 * family. Custom generators are rejected when the runtime is created; they must not silently
 * fall back to vanilla column generation before P3-B defines a capability contract.</p>
 */
public final class SectionWorldgenEntry {
    private SectionWorldgenEntry() {
    }

    public static boolean isManaged(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        // GameTest's flat level is a test fixture, not a production managed dimension. Keeping it
        // on vanilla worldgen prevents P3 section writes from overwriting test structures; tests
        // that exercise P3 use explicit sessions.
        if (level.getServer() instanceof GameTestServer) {
            return false;
        }
        return Config.SECTION_LIFECYCLE_ENABLED.get()
                && SectionRuntime.get(level) != null
                && kind(level).supported();
    }

    public static VanillaSectionGeneratorKind kind(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        return VanillaSectionGenerationAdapter.kind(generator);
    }
}
