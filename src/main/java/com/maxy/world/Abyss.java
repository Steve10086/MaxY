package com.maxy.world;

import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;

/**
 * World 2's abysses: where they are and their shape, from the world seed alone (bound at server
 * start), so terrain, biomes, aquifers and column windows all read the same geometry.
 *
 * <p>One abyss per {@link #CELL}x{@link #CELL} cell, its center at least {@link #MARGIN} from the
 * cell's edges. The cell holding the origin puts it {@link #ORIGIN_MIN}..{@link #ORIGIN_MAX} from
 * the origin; with the spawn search bounded near the origin, every abyss is at least 500 blocks
 * from spawn and one is within 1500.</p>
 *
 * <p>An abyss is an open pit of {@link #TIER_RADIUS}[0] blocks from the sky down to
 * {@link #FLOOR}, narrowing in four terraces: each tier's wall tapers inward and ends on a shelf
 * where the next, narrower tier begins. Around the pit a ring of mountains rises: it is added to
 * vanilla's terrain ({@link #mountain}), not a level it replaces, so its outer edge fades into the
 * terrain instead of cutting down to the sea.</p>
 *
 * <p>Water never fills a cell with pit air beside or below it ({@link #hasPitAirBesideOrBelow}):
 * the caves in the walls keep their shape, but no water surface lies open to the pit.</p>
 */
public final class Abyss {
    public static final int CELL = 2000;
    public static final int MARGIN = 520;
    public static final int ORIGIN_MIN = 740;
    public static final int ORIGIN_MAX = 1280;
    /** Pit radius at the top of each tier. */
    public static final int[] TIER_RADIUS = {300, 230, 160, 90};
    /** Bottom (shelf level) of each tier; the last one is the floor. */
    public static final int[] TIER_BOTTOM = {-336, -736, -1136, -1600};
    public static final int FLOOR = TIER_BOTTOM[TIER_BOTTOM.length - 1];
    /** Where the first tier's taper starts (around the surface). */
    private static final int TOP = 64;
    /** How much a tier's wall narrows from its top to its bottom. */
    private static final int TAPER = 24;
    /** Wall roughness, in blocks either way. */
    public static final int WALL_NOISE = 14;
    /** The floor's bowl: how much higher the floor is at the bottom tier's wall than at the center. */
    private static final int FLOOR_BOWL = 24;
    /** Mountain ring: from the pit's rim outwards to where it fades out. */
    public static final int RING_WIDTH = 260;
    /** Height of the tallest peak above {@link #RING_BASE}. */
    private static final int RING_HEIGHT = 120;
    private static final int RING_BASE = 64;
    /** The ring fades in from here up: caves under it stay. */
    private static final int RING_FROM_Y = 30;
    /** Cell size of the jittered peaks: one peak per cell, at a random spot in it. */
    private static final int PEAK_CELL = 96;
    /** Density gradient: blocks per unit of density at walls, floor and ring. */
    private static final double GRADIENT = 8.0;

    /**
     * How far from the origin World 2's spawn climate search looks (AbyssSpawnMixin); vanilla then
     * picks a block within 5 chunks of it. Every other abyss is at least {@code MARGIN * sqrt 2}
     * from the origin.
     */
    public static final float SPAWN_SEARCH_RADIUS = 128.0F;
    private static final ThreadLocal<Boolean> SEARCHING_SPAWN = new ThreadLocal<>();

    private static volatile Abyss current = new Abyss(0L);

    private final long seed;
    private final ImprovedNoise wall;
    private final ImprovedNoise wallDetail;
    private final ImprovedNoise ring;
    private final ImprovedNoise ringDetail;

    private Abyss(long seed) {
        this.seed = seed;
        RandomSource random = new XoroshiroRandomSource(seed ^ 0x4D41585941425953L);
        this.wall = new ImprovedNoise(random);
        this.wallDetail = new ImprovedNoise(random);
        this.ring = new ImprovedNoise(random);
        this.ringDetail = new ImprovedNoise(random);
    }

    /** Server start: the world seed. */
    public static void bind(long seed) {
        if (current.seed != seed) {
            current = new Abyss(seed);
        }
    }

    public static Abyss get() {
        return current;
    }

    /** Runs World 2's initial spawn search near the origin. */
    public static void searchingSpawn(Runnable search) {
        SEARCHING_SPAWN.set(Boolean.TRUE);
        try {
            search.run();
        } finally {
            SEARCHING_SPAWN.remove();
        }
    }

    public static boolean searchingSpawn() {
        return SEARCHING_SPAWN.get() != null;
    }

    /** An abyss center. */
    public record Center(int x, int z) {
        public double distance(double x, double z) {
            return Math.sqrt(Mth.square(x - this.x) + Mth.square(z - this.z));
        }
    }

    /** The abyss of cell (cellX, cellZ). */
    public Center center(int cellX, int cellZ) {
        long hash = this.hash(cellX, cellZ);
        if (cellX == 0 && cellZ == 0) {
            // Near the spawn: ORIGIN_MIN..ORIGIN_MAX from the origin, inside the cell's margins.
            for (int attempt = 0; attempt < 64; attempt++) {
                int x = MARGIN + (int) (unit(hash, 2 * attempt) * (CELL - 2 * MARGIN));
                int z = MARGIN + (int) (unit(hash, 2 * attempt + 1) * (CELL - 2 * MARGIN));
                double distance = Math.sqrt((double) x * x + (double) z * z);
                if (distance >= ORIGIN_MIN && distance <= ORIGIN_MAX) {
                    return new Center(x, z);
                }
            }
            return new Center(800, 800);
        }
        return new Center(
                cellX * CELL + MARGIN + (int) (unit(hash, 0) * (CELL - 2 * MARGIN)),
                cellZ * CELL + MARGIN + (int) (unit(hash, 1) * (CELL - 2 * MARGIN)));
    }

    /** The abyss closest to (x, z): its own cell's or a neighbour's. */
    public Center nearest(int x, int z) {
        int cellX = Math.floorDiv(x, CELL);
        int cellZ = Math.floorDiv(z, CELL);
        Center best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Center center = this.center(cellX + dx, cellZ + dz);
                double distance = center.distance(x, z);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = center;
                }
            }
        }
        return best;
    }

    /**
     * Per thread: the 3x3 cells' centers around the last cell asked ({@link #nearestDistance}), as
     * cellX, cellZ, then x and z of the nine centers.
     */
    private final ThreadLocal<int[]> nearCenters = ThreadLocal.withInitial(() -> new int[] {Integer.MIN_VALUE, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0});

    /**
     * Distance from (x, z) to the closest abyss, as {@code nearest(x, z).distance(x, z)}, without
     * allocating: the density asks for it at nearly every sample, and the nine centers it built each
     * time were most of the world generation's garbage.
     */
    public double nearestDistance(int x, int z) {
        int cellX = Math.floorDiv(x, CELL);
        int cellZ = Math.floorDiv(z, CELL);
        int[] near = this.nearCenters.get();
        if (near[0] != cellX || near[1] != cellZ) {
            int index = 2;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Center center = this.center(cellX + dx, cellZ + dz);
                    near[index++] = center.x();
                    near[index++] = center.z();
                }
            }
            near[0] = cellX;
            near[1] = cellZ;
        }
        double best = Double.MAX_VALUE;
        for (int index = 2; index < near.length; index += 2) {
            double dx = x - near[index];
            double dz = z - near[index + 1];
            best = Math.min(best, dx * dx + dz * dz);
        }
        return Math.sqrt(best);
    }

    /** The tier at {@code y} (0 from the sky down), or -1 below the floor. */
    public static int tierAt(int y) {
        for (int tier = 0; tier < TIER_BOTTOM.length; tier++) {
            if (y >= TIER_BOTTOM[tier]) {
                return tier;
            }
        }
        return -1;
    }

    /** Pit radius at {@code y} before the wall's roughness: each tier tapers from its top to its bottom. */
    public static double radius(int y) {
        int tier = tierAt(y);
        if (tier < 0) {
            return 0.0;
        }
        int top = tier == 0 ? TOP : TIER_BOTTOM[tier - 1];
        double t = Mth.clamp((double) (top - y) / (top - TIER_BOTTOM[tier]), 0.0, 1.0);
        return TIER_RADIUS[tier] - TAPER * t;
    }

    /** How far past the walls (and below the floor) the abyss biomes reach: 3 chunks. */
    public static final int BIOME_MARGIN = 48;

    /**
     * Whether (y, r) lies in an abyss's biome region: the whole pit, from the sky to the floor,
     * widened by {@link #BIOME_MARGIN} past the walls and below the floor. No lava generates there.
     */
    public static boolean inBiomeRegion(int y, double r) {
        double radius;
        if (y >= FLOOR) {
            radius = radius(y);
        } else if (y >= FLOOR - BIOME_MARGIN) {
            radius = TIER_RADIUS[TIER_RADIUS.length - 1] - TAPER;
        } else {
            return false;
        }
        return r < radius + WALL_NOISE + BIOME_MARGIN;
    }

    /** The terrace whose biome {@code y} has (the floor's below it). */
    public static int biomeTier(int y) {
        return y >= FLOOR ? tierAt(y) : TIER_RADIUS.length - 1;
    }

    /** The floor's height at distance {@code r} from the center. */
    private static double floorAt(double r) {
        return FLOOR + FLOOR_BOWL * Mth.square(Math.min(1.0, r / TIER_RADIUS[TIER_RADIUS.length - 1]));
    }

    /**
     * The pit as a density: positive (solid) outside the pit or below its floor, negative inside.
     * {@code r} is the distance to the abyss center.
     */
    public double carve(int x, int y, int z, double r) {
        if (r > TIER_RADIUS[0] + WALL_NOISE + GRADIENT * 4) {
            return GRADIENT * 4;
        }
        double roughness = this.wall.noise(x / 48.0, y / 64.0, z / 48.0) + 0.5 * this.wallDetail.noise(x / 16.0, y / 16.0, z / 16.0);
        double wall = (r - (radius(y) + roughness * WALL_NOISE / 1.5)) / GRADIENT;
        double floor = (floorAt(r) - y) / GRADIENT;
        return Math.max(wall, floor);
    }

    /**
     * The mountain ring as a density added to vanilla's terrain (positive where it adds solid, 0
     * outside the ring). Its strength fades to zero at the ring's outer edge and fades in above
     * {@link #RING_FROM_Y}, so nothing cuts the terrain off. Inside, a column's solid runs up to
     * the ring's top at (x, z), which is a jittered peak ({@link #peak}) scaled by a 2D noise, and
     * a 3D noise makes its flanks uneven, with overhangs.
     */
    public double mountain(int x, int y, int z, double r) {
        double d = r - TIER_RADIUS[0];
        if (d <= 0.0 || d >= RING_WIDTH || y >= RING_BASE + RING_HEIGHT * 2) {
            return 0.0;
        }
        double s = 1.0 - d / RING_WIDTH;
        double fade = s * s * (3.0 - 2.0 * s);
        double low = Mth.clamp((y - RING_FROM_Y) / 16.0, 0.0, 1.0);
        double variation = 0.7 + 0.6 * (0.5 + 0.5 * this.ring.noise(x / 90.0, 0.0, z / 90.0));
        double top = RING_BASE + RING_HEIGHT * (0.15 + this.peak(x, z)) * variation;
        double detail = 1.5 * this.ringDetail.noise(x / 24.0, y / 18.0, z / 24.0);
        return fade * low * ((top - y) / GRADIENT + detail);
    }

    /** Jittered peaks: the highest of the cells' peaks around (x, z), each a cone of one cell's size, in [0, 1]. */
    private double peak(int x, int z) {
        int cellX = Math.floorDiv(x, PEAK_CELL);
        int cellZ = Math.floorDiv(z, PEAK_CELL);
        double best = 0.0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                long hash = this.hash(cellX + dx, cellZ + dz);
                double px = (cellX + dx) * (double) PEAK_CELL + unit(hash, 0) * PEAK_CELL;
                double pz = (cellZ + dz) * (double) PEAK_CELL + unit(hash, 1) * PEAK_CELL;
                double height = 0.45 + 0.55 * unit(hash, 2);
                double reach = PEAK_CELL * 1.6;
                double distance = Math.sqrt(Mth.square(x - px) + Mth.square(z - pz));
                double falloff = Math.max(0.0, 1.0 - distance / reach);
                best = Math.max(best, height * falloff * falloff);
            }
        }
        return best;
    }

    /** The rock of the terrace at {@code y}: the biome's own stone kinds, picked per block. */
    public static net.minecraft.world.level.block.state.BlockState rockAt(int x, int y, int z) {
        net.minecraft.world.level.block.Block[] rocks = ROCKS[biomeTier(y)];
        long h = (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L);
        h = (h ^ (h >>> 29)) * 0xBF58476D1CE4E5B9L;
        return rocks[(int) ((h >>> 33) % rocks.length)].defaultBlockState();
    }

    /** Each terrace's biome's rock kinds (verdant, dripstone, sculk, depths). */
    private static final net.minecraft.world.level.block.Block[][] ROCKS = {
        {net.minecraft.world.level.block.Blocks.STONE, net.minecraft.world.level.block.Blocks.ANDESITE,
            net.minecraft.world.level.block.Blocks.DIORITE, net.minecraft.world.level.block.Blocks.GRANITE,
            net.minecraft.world.level.block.Blocks.TUFF},
        {net.minecraft.world.level.block.Blocks.STONE, net.minecraft.world.level.block.Blocks.ANDESITE,
            net.minecraft.world.level.block.Blocks.CALCITE, net.minecraft.world.level.block.Blocks.TUFF},
        {net.minecraft.world.level.block.Blocks.DEEPSLATE, net.minecraft.world.level.block.Blocks.TUFF,
            net.minecraft.world.level.block.Blocks.STONE},
        {net.minecraft.world.level.block.Blocks.DEEPSLATE, net.minecraft.world.level.block.Blocks.TUFF,
            net.minecraft.world.level.block.Blocks.STONE},
    };

    /**
     * Whether a fluid at (x, y, z) would have the pit's open air beside it (the four sides) or
     * below it. Water there would show as a surface over the pit, so the cell is rock instead
     * ({@link #rockAt}), not air: air would expose the next layer of water the same way.
     * Above it is fine (a pool's surface, its air above).
     */
    public static boolean hasPitAirBesideOrBelow(int x, int y, int z) {
        Abyss abyss = get();
        return abyss.pitAir(x + 1, y, z) || abyss.pitAir(x - 1, y, z)
                || abyss.pitAir(x, y, z + 1) || abyss.pitAir(x, y, z - 1)
                || abyss.pitAir(x, y - 1, z);
    }

    private boolean pitAir(int x, int y, int z) {
        return this.carve(x, y, z, AbyssDensity.distance(x, z)) <= 0.0;
    }

    /**
     * The deepest Y the pit can open in any column of chunk (chunkX, chunkZ) (the bottom of the
     * deepest tier wide enough to reach it), or {@link Integer#MAX_VALUE} if it reaches none.
     */
    public int deepestOpening(int chunkX, int chunkZ) {
        int minX = chunkX << 4;
        int minZ = chunkZ << 4;
        Center center = this.nearest(minX + 8, minZ + 8);
        double nearestX = Mth.clamp(center.x(), minX, minX + 15);
        double nearestZ = Mth.clamp(center.z(), minZ, minZ + 15);
        double r = center.distance(nearestX, nearestZ);
        int deepest = Integer.MAX_VALUE;
        for (int tier = 0; tier < TIER_RADIUS.length; tier++) {
            if (r < TIER_RADIUS[tier] + WALL_NOISE) {
                deepest = TIER_BOTTOM[tier];
            }
        }
        return deepest;
    }

    /**
     * The Y above which every column of chunk (chunkX, chunkZ) is surely the pit's open air up to
     * the sky (the walls, their roughness included, are farther away at every height down to it),
     * or {@link Integer#MAX_VALUE} if some column may hold terrain up to the surface.
     */
    public int openAbove(int chunkX, int chunkZ) {
        int minX = chunkX << 4;
        int minZ = chunkZ << 4;
        Center center = this.nearest(minX + 8, minZ + 8);
        double farX = Math.max(Math.abs(center.x() - minX), Math.abs(center.x() - (minX + 15)));
        double farZ = Math.max(Math.abs(center.z() - minZ), Math.abs(center.z() - (minZ + 15)));
        double r = Math.sqrt(farX * farX + farZ * farZ);
        int open = Integer.MAX_VALUE;
        for (int tier = 0; tier < TIER_RADIUS.length; tier++) {
            if (r < TIER_RADIUS[tier] - TAPER - WALL_NOISE) {
                open = tier == TIER_RADIUS.length - 1 ? FLOOR + FLOOR_BOWL : TIER_BOTTOM[tier];
            }
        }
        return open;
    }

    private long hash(int cellX, int cellZ) {
        long h = this.seed ^ (cellX * 0x9E3779B97F4A7C15L) ^ (cellZ * 0xC2B2AE3D27D4EB4FL);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return h ^ (h >>> 31);
    }

    /** The {@code index}-th uniform value in [0, 1) derived from {@code hash}. */
    private static double unit(long hash, int index) {
        long h = hash + index * 0x9E3779B97F4A7C15L;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h >>> 11) * 0x1.0p-53;
    }
}
