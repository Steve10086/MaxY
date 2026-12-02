package com.maxy.world;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;

/**
 * World 2's deep layer: below y 0 down to the world's bottom it repeats vanilla's deepslate band
 * [-64, 0) every {@link #BAND} blocks. Generation steps written for vanilla heights see vanilla's
 * height bounds ({@link #CONTEXT}: anchors such as "above bottom" resolve against -64, not the
 * world's bottom), and what they place in the band is repeated into every band below:
 * <ul>
 *   <li>features placed by height range (ores, geodes, dungeons, cave decoration), each copy at
 *   its own random spot in the chunk ({@link #repeat});</li>
 *   <li>ore veins ({@link #foldVeins}), each band at its own horizontal offset;</li>
 *   <li>lava: the bottom {@link #LAVA} blocks of every band are lava level ({@link #fluid}).</li>
 * </ul>
 */
public final class DeepBands {
    public static final int BAND = 64;
    public static final int VANILLA_BOTTOM = -64;
    public static final int VANILLA_HEIGHT = 384;
    /** Vanilla's deep lava: the band's bottom 10 blocks (below y -54). */
    public static final int LAVA = 10;
    /** Vanilla's height bounds, for generation steps of World 2. */
    public static final TierContext.Native CONTEXT =
            new TierContext.Native(MaxYWorldTypes.Tier.OVERWORLD, 0, VANILLA_BOTTOM, VANILLA_HEIGHT);
    /** Horizontal offset between the ore-vein patterns of two bands. */
    private static final int VEIN_OFFSET = 4096;

    private DeepBands() {
    }

    /** The same bounds for the deep worlds (no abysses): {@link #pits} is false in it. */
    public static final TierContext.Native CONTEXT_PLAIN =
            new TierContext.Native(MaxYWorldTypes.Tier.OVERWORLD, 0, VANILLA_BOTTOM, VANILLA_HEIGHT);

    /** Whether the current generation step runs with the deep bands' vanilla bounds (World 2 or a deep world). */
    public static boolean active() {
        TierContext.Native current = TierContext.current();
        return current == CONTEXT || current == CONTEXT_PLAIN;
    }

    /** Whether the current step is World 2's: the rules of its abysses (pits, their walls) apply. */
    public static boolean pits() {
        return TierContext.current() == CONTEXT;
    }

    /** The deep bands' context for {@code settings}: World 2's, or the plain one of a deep world. */
    public static TierContext.Native contextFor(net.minecraft.world.level.levelgen.NoiseGeneratorSettings settings) {
        return MaxYWorldTypes.isAbyss(settings) ? CONTEXT : CONTEXT_PLAIN;
    }

    private static final ThreadLocal<Boolean> LAZY = new ThreadLocal<>();

    /**
     * Section decoration: height-range positions are not repeated eagerly (that list grows with
     * the world's depth); the column plan keeps one record per position and each section derives
     * only its own band's copy ({@link #copy}).
     */
    public static <T> T lazily(java.util.function.Supplier<T> action) {
        Boolean outer = LAZY.get();
        LAZY.set(Boolean.TRUE);
        try {
            return action.get();
        } finally {
            if (outer == null) {
                LAZY.remove();
            } else {
                LAZY.set(outer);
            }
        }
    }

    public static boolean lazy() {
        return LAZY.get() != null;
    }

    /** Whether a height-range position of vanilla's band is repeated into the bands below. */
    public static boolean repeats(int y) {
        return y >= VANILLA_BOTTOM && y < 0;
    }

    /** Band {@code k} (1 = the band right below vanilla's) copy of {@code pos}, at a random spot of its chunk. */
    public static BlockPos copy(BlockPos pos, int k, RandomSource random) {
        return new BlockPos((pos.getX() & ~15) + random.nextInt(16), pos.getY() - k * BAND, (pos.getZ() & ~15) + random.nextInt(16));
    }

    /** {@code pos} and, if it lies in vanilla's band, a copy in every band below down to {@code minY}. */
    public static Stream<BlockPos> repeat(BlockPos pos, RandomSource random, int minY) {
        if (pos.getY() < VANILLA_BOTTOM || pos.getY() >= 0) {
            return Stream.of(pos);
        }
        List<BlockPos> copies = new ArrayList<>();
        copies.add(pos);
        int chunkX = pos.getX() & ~15;
        int chunkZ = pos.getZ() & ~15;
        for (int y = pos.getY() - BAND; y >= minY; y -= BAND) {
            copies.add(new BlockPos(chunkX + random.nextInt(16), y, chunkZ + random.nextInt(16)));
        }
        return copies.stream();
    }

    /** Ore veins: a block below vanilla's band takes the vein of its band's matching height, shifted per band. */
    public static NoiseChunk.BlockStateFiller foldVeins(NoiseChunk.BlockStateFiller veins) {
        return context -> {
            int y = context.blockY();
            int band = Math.floorDiv(y, BAND);
            if (band >= -1) {
                return veins.calculate(context);
            }
            int offset = (band + 1) * VEIN_OFFSET;
            return veins.calculate(new DensityFunction.SinglePointContext(
                    context.blockX() + offset, Math.floorMod(y, BAND) + VANILLA_BOTTOM, context.blockZ() + offset));
        };
    }

    // The world's bottom is the noise range's minimum (World 2: -1664, a deep world: its depth): the bottom band's lava is the
    // only lava of the deep layer ({@link #fluid}).

    /**
     * Vanilla's fluid picker (sea; lava below -54) with the lava repeated at the bottom of every
     * band, but only in the world's bottom band: the lava of every other band is cancelled (sea
     * instead), so the deepened layers above the bottom carry no lava lakes.
     */
    public static Aquifer.FluidPicker fluid(int seaLevel, Aquifer.FluidStatus sea, int worldBottom) {
        return (x, y, z) -> {
            if (y < 0 && y < seaLevel) {
                int bandBottom = Math.floorDiv(y, BAND) * BAND;
                if (bandBottom == worldBottom && y < bandBottom + LAVA) {
                    return new Aquifer.FluidStatus(bandBottom + LAVA, Blocks.LAVA.defaultBlockState());
                }
            }
            return sea;
        };
    }
}
