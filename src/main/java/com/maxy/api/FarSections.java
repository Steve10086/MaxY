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
 * <p>Called on the server thread for the far ring and for each chunk packet (the far ring's result is
 * cached): it must be deterministic in its arguments and cheap.</p>
 */
@FunctionalInterface
public interface FarSections {
    /** Both sets hold section Y values and MaxY's own answer on entry. */
    void collect(ChunkPos column, RandomState randomState, IntSet surface, IntSet air);
}
