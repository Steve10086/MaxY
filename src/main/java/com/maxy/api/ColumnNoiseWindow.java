package com.maxy.api;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Declares, per chunk column, the block range of a noise generator's range that determines the
 * column's column-level values. Registered per noise settings key with
 * {@link MaxYApi#registerColumnNoiseWindow}.
 *
 * <p>MaxY evaluates the generator's noise only inside the window for everything that depends on
 * the whole column: the generation heightmaps, the NOISE-stage column profile read by SURFACE and
 * by feature reads outside a section's neighbourhood, the preliminary surface, and the base height
 * used by structure placement. For those values:</p>
 * <ul>
 *   <li>above the window the column is air;</li>
 *   <li>below the window the block category at the window's bottom continues down to the bottom
 *   of the noise range (a solid window bottom reads as one unbroken solid run).</li>
 * </ul>
 * <p>Heightmaps are found inside the window. A block column with no matching block inside it
 * (for example a hole reaching below the window's bottom) gets the level's minimum build height,
 * which is what the continued air below the window gives. That value is final: a hole is not
 * surface, so generated content below the window never changes it, and features that place by
 * heightmap there see the minimum. A block a player places in a hole raises its heightmap, as in
 * vanilla.</p>
 * <p>Every section's own blocks are still the generator's real noise, evaluated when the section is
 * generated, inside or outside the window. Sections above the window run the surface rules from
 * their own top with air above them.</p>
 *
 * <p>The window is widened to whole noise cells and clipped to the noise range; it may span at
 * most {@link MaxYApi#MAX_FULL_EVALUATION_NOISE_HEIGHT} blocks. Called from any thread and
 * repeatedly for the same column: it must be deterministic in its arguments and cheap.</p>
 */
@FunctionalInterface
public interface ColumnNoiseWindow {
    Range range(ChunkPos column, RandomState randomState);

    /** Inclusive block range. */
    record Range(int minY, int maxY) {
    }
}
