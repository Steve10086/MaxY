package com.maxy.api;

import it.unimi.dsi.fastutil.ints.IntSet;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Declares, per chunk column of a noise generator's world, what lies beyond the view distance: the
 * sections the far ring loads, and the sections that are open air. Registered per noise settings key
 * with {@link MaxYApi#registerFarSections}.
 *
 * <p>MaxY passes in its own answer: {@code surface} is the surface layer (the sections from the
 * column's lowest to its highest surface block), {@code air} every section above it. The generator
 * changes either set, such as a cliff face carved back under the surface (the face into
 * {@code surface}, the space in front of it into {@code air}).</p>
 *
 * <p>The client reads what it does not hold from these sets and nothing else: a section in either one
 * is seen through, a section in neither is solid and hides what is behind it. Only {@code surface} is
 * loaded, within the far distance of the player and the level's height; {@code air} costs nothing.</p>
 *
 * <p>With Distant Horizons installed the same sets shape its distant terrain, with no further code: {@code surface}
 * holds the column's noise terrain, {@code air} is air and the rest is solid.</p>
 *
 * <p>{@code air} may name most of a very tall level without listing it: use {@code contains}, {@code add} and
 * {@code remove}. Iterating it costs time in proportion to the level's height.</p>
 *
 * <p>Called from any thread: on the server thread for the far ring and for each chunk packet (the far ring's result
 * is cached), and on Distant Horizons' generation threads. It must be deterministic in its arguments, thread safe and
 * cheap.</p>
 */
@FunctionalInterface
public interface FarSections {
    /** Both sets hold section Y values and MaxY's own answer on entry. */
    void collect(ChunkPos column, RandomState randomState, IntSet surface, IntSet air);
}
