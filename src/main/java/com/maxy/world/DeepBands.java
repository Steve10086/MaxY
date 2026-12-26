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
 * world's bottom), and the deep layer is filled like this:
 * <ul>
 *   <li>features placed by height range (ores, geodes, dungeons, cave decoration): vanilla's own
 *   heights down to -64, and below that every level has the density vanilla has at -64
 *   ({@link #bottomDensity}), each copy at its own random spot ({@link #copy});</li>
 *   <li>ore veins ({@link #foldVeins}), each band at its own height and horizontal offset;</li>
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

    private static final java.util.Map<net.minecraft.world.level.levelgen.placement.HeightRangePlacement, Double> DENSITY =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final int DENSITY_SAMPLES = 1 << 18;

    /**
     * The share of a height range's attempts that vanilla puts at one level of its bottom, y {@link #VANILLA_BOTTOM}
     * (how often its provider answers that height). Below vanilla's depth every level has this density, whatever the
     * world's depth: a feature that thins out at vanilla's bottom is not placed deeper, one that is densest there stays
     * as dense. Measured from the provider (the range's anchors are resolved against vanilla's bounds by the
     * generation context in force), once per placement.
     */
    public static double bottomDensity(net.minecraft.world.level.levelgen.placement.HeightRangePlacement placement,
            net.minecraft.world.level.levelgen.placement.PlacementContext context) {
        synchronized (DENSITY) {
            Double known = DENSITY.get(placement);
            if (known != null) {
                return known;
            }
        }
        net.minecraft.world.level.levelgen.heightproviders.HeightProvider provider =
                ((com.maxy.mixin.HeightRangeAccessor) placement).maxy$height();
        RandomSource random = new net.minecraft.world.level.levelgen.XoroshiroRandomSource(0x4D617859L);
        int hits = 0;
        for (int i = 0; i < DENSITY_SAMPLES; i++) {
            if (provider.sample(random, context) == VANILLA_BOTTOM) {
                hits++;
            }
        }
        double density = (double) hits / DENSITY_SAMPLES;
        DENSITY.put(placement, density);
        return density;
    }

    /** Band {@code k} (0 = vanilla's [-64, 0), 1 = the one right below) starts at this height. */
    public static int bandBottom(int k) {
        return VANILLA_BOTTOM - k * BAND;
    }

    /**
     * How many copies of one attempt fall in a deep band: the band's {@link #BAND} levels at {@code density} each,
     * the fraction decided by {@code hash} (a hash of the attempt and the band, so every section that asks agrees).
     */
    public static int bandCopies(double density, long hash) {
        double expected = BAND * density;
        int whole = (int) expected;
        double unit = (hash >>> 11) * 0x1.0p-53;
        return whole + (unit < expected - whole ? 1 : 0);
    }

    /** A copy of an attempt in band {@code k}: a random level of the band, a random spot of the attempt's chunk. */
    public static BlockPos copy(BlockPos attempt, int k, RandomSource random) {
        return new BlockPos((attempt.getX() & ~15) + random.nextInt(16), bandBottom(k) + random.nextInt(BAND),
                (attempt.getZ() & ~15) + random.nextInt(16));
    }

    /** {@code pos} and its copies in every band down to {@code minY}, all bands drawn from {@code random} in order. */
    public static Stream<BlockPos> withCopies(BlockPos pos, double density, RandomSource random, int minY) {
        List<BlockPos> copies = new ArrayList<>();
        copies.add(pos);
        for (int k = 1; bandBottom(k) + BAND > minY; k++) {
            int count = bandCopies(density, random.nextLong());
            for (int i = 0; i < count; i++) {
                BlockPos copy = copy(pos, k, random);
                if (copy.getY() >= minY) {
                    copies.add(copy);
                }
            }
        }
        return copies.stream();
    }

    /** Vanilla's iron vein window, y -60 to -8: the part of a deep band that carries a vein pattern. */
    private static final int VEIN_WINDOW = 52;
    private static final int VEIN_WINDOW_BOTTOM = -60;
    /** The window sits this far (0 to this) above its band's bottom, per band; the rest of the band has no veins. */
    private static final int VEIN_JITTER = BAND - VEIN_WINDOW;

    /**
     * Ore veins below vanilla's band: each deep band carries one copy of vanilla's vein window, placed at a random
     * height within the band and sampled at a random horizontal offset of its own, so the bands neither share their
     * vein-free gaps and thin edges at the same heights nor their shapes. (The vein noise repeats every 8192 blocks
     * horizontally: offsets that are multiples of 4096 made every second band an exact copy.) Veins are not a feature:
     * the noise router's vein functions decide them, so the feature copies of {@link #copy} do not apply.
     */
    public static NoiseChunk.BlockStateFiller foldVeins(NoiseChunk.BlockStateFiller veins) {
        return context -> {
            int y = context.blockY();
            if (y >= VANILLA_BOTTOM) {
                return veins.calculate(context);
            }
            int band = Math.floorDiv(y, BAND);
            int inWindow = y - (band * BAND + (int) Math.floorMod(hash(band, 0), VEIN_JITTER + 1L));
            if (inWindow < 0 || inWindow >= VEIN_WINDOW) {
                return null;
            }
            // Far beyond the noise's period in both directions, a different one per band.
            int offsetX = (int) (hash(band, 1) >>> 40);
            int offsetZ = (int) (hash(band, 2) >>> 40);
            return veins.calculate(new DensityFunction.SinglePointContext(
                    context.blockX() + offsetX, VEIN_WINDOW_BOTTOM + inWindow, context.blockZ() + offsetZ));
        };
    }

    private static long hash(int a, int b) {
        long h = a * 0x9E3779B97F4A7C15L ^ b * 0xC2B2AE3D27D4EB4FL ^ 0x4D617859L;
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        h *= 0xC4CEB9FE1A85EC53L;
        return h ^ (h >>> 33);
    }

    // The world's bottom is the noise range's minimum (World 2: -1664, a deep world: its depth): the bottom band's lava is the
    // only lava of the deep layer ({@link #fluid}).

    /**
     * Vanilla's fluid picker (sea; lava below -54) with the lava repeated at the bottom of every
     * band, but only in the world's bottom band: the lava of every other band is cancelled (sea
     * instead), so the deepened layers above the bottom carry no lava lakes.
     */
    public static Aquifer.FluidPicker fluid(int seaLevel, Aquifer.FluidStatus sea, int worldBottom) {
        Aquifer.FluidStatus bottomLava = new Aquifer.FluidStatus(worldBottom + LAVA, Blocks.LAVA.defaultBlockState());
        return (x, y, z) -> {
            if (y < 0 && y < seaLevel) {
                int bandBottom = Math.floorDiv(y, BAND) * BAND;
                if (bandBottom == worldBottom && y < bandBottom + LAVA) {
                    return bottomLava;
                }
            }
            return sea;
        };
    }
}
