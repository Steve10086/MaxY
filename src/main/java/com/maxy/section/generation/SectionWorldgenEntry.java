package com.maxy.section.generation;

import java.util.Objects;

import com.maxy.section.SectionRuntime;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;

/**
 * Worldgen entry decision for P3.
 *
 * <p>A level is P3-managed only when its runtime exists and its generator is one of the generator
 * types P3 can drive through the section-bounded stage invoker. Unsupported generators are not
 * silently mixed into the P3 path.</p>
 */
public final class SectionWorldgenEntry {
    private SectionWorldgenEntry() {
    }

    public static boolean isManaged(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        return SectionRuntime.get(level) != null
                && generator instanceof NoiseBasedChunkGenerator;
    }
}
