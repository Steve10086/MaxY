package com.maxy.api;

import java.util.Map;

import com.maxy.section.generation.ColumnNoiseProfile;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Generator API, batch 1: a column's NOISE-stage data.
 *
 * <p>MaxY derives this data from a full evaluation of the generator's noise over its noise range,
 * with vanilla {@code NoiseBasedChunkGenerator.doFill} semantics (interpolated final density,
 * aquifers, ore veins, the structure Beardifier). That cost follows the noise range, so MaxY refuses
 * noise ranges above {@link MaxYApi#MAX_FULL_EVALUATION_NOISE_HEIGHT} blocks. A generator that can
 * produce the same values another way (a closed form, a bounded window, a cache) registers a
 * provider for its noise settings with {@link MaxYApi#registerColumnNoiseProvider}; MaxY then calls
 * it instead of the full evaluation and the limit does not apply.</p>
 *
 * <p>Declared values, and only these:</p>
 * <ul>
 *   <li>{@link Data#heights()}: for every {@link Heightmap.Types}, 256 values (index
 *       {@code localZ * 16 + localX}): the first free Y above the topmost NOISE-stage block that
 *       matches the type's predicate, or the level's min build height when none does.
 *       {@code WORLD_SURFACE_WG} and {@code OCEAN_FLOOR_WG} must equal what vanilla {@code doFill}
 *       records; section SURFACE, {@code steep} rules, heightmap placements and the runtime
 *       heightmaps of the column all read them.</li>
 *   <li>{@link Data#profile()}: the NOISE-stage block category of every block of the noise range
 *       ({@link ColumnNoiseProfile}); section SURFACE replays vanilla's surface state machine from it
 *       and FEATURES reads beyond its window from it.</li>
 * </ul>
 *
 * <p>Values that differ from the full evaluation generate different terrain. Called on
 * {@code Util.backgroundExecutor()} threads, concurrently for different columns; the request's
 * structure manager is region scoped, as in vanilla's {@code doFill}.</p>
 */
@FunctionalInterface
public interface ColumnNoiseProvider {
    Data sample(Request request);

    /**
     * @param noiseRange the generator's noise settings clamped to the level (the range a full
     *        evaluation covers)
     */
    record Request(
            ServerLevel level,
            ChunkPos column,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            StructureManager structures,
            NoiseSettings noiseRange) {
    }

    record Data(Map<Heightmap.Types, int[]> heights, ColumnNoiseProfile profile) {
    }
}
