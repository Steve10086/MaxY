package com.maxy.client;

/**
 * The gap fog's field, without the game (GapFog uploads it): per section around the gaps, the
 * distance from its centre to the nearest gap of each kind. Pure logic.
 *
 * <p>A gap is a visible section that has not arrived. What the camera sees through it decides its
 * fog ({@link #terrainBehind}): with arrived terrain behind, a fog body fills it; with only
 * unloaded sections behind, the blocks around it fade into fog instead.</p>
 */
final class GapField {
    /** Distances are stored up to this many blocks (0..255 in a byte); farther is "no gap near". */
    static final float CAP = 96.0F;
    /** Sections of margin around the gaps' box: past it every distance is at the cap. */
    static final int MARGIN = 6;
    /** Blocks between the samples of a line of sight behind a gap. */
    private static final double SIGHT_STEP = 4.0;

    private GapField() {
    }

    /**
     * Whether the line of sight from the camera (block coordinates) through the centre of gap
     * (gx, gy, gz) meets an arrived section with blocks behind it within {@code reach} blocks;
     * missing and air sections let it pass, the level's top or bottom ends it.
     */
    static boolean terrainBehind(FogMeasure.View view, double cameraX, double cameraY, double cameraZ,
            int gx, int gy, int gz, double reach, int minSection, int maxSection) {
        double toX = gx * 16.0 + 8.0 - cameraX;
        double toY = gy * 16.0 + 8.0 - cameraY;
        double toZ = gz * 16.0 + 8.0 - cameraZ;
        double length = Math.sqrt(toX * toX + toY * toY + toZ * toZ);
        if (length < 1.0e-6) {
            return false;
        }
        double dirX = toX / length;
        double dirY = toY / length;
        double dirZ = toZ / length;
        int lastX = gx;
        int lastY = gy;
        int lastZ = gz;
        for (double t = length + SIGHT_STEP; t <= length + reach; t += SIGHT_STEP) {
            int x = Math.floorDiv((int) Math.floor(cameraX + dirX * t), 16);
            int y = Math.floorDiv((int) Math.floor(cameraY + dirY * t), 16);
            int z = Math.floorDiv((int) Math.floor(cameraZ + dirZ * t), 16);
            if (y < minSection || y > maxSection) {
                return false;
            }
            if (x == lastX && y == lastY && z == lastZ) {
                continue;
            }
            lastX = x;
            lastY = y;
            lastZ = z;
            if (view.sight(x, y, z) == FogGrowth.Sight.ARRIVED) {
                return true;
            }
        }
        return false;
    }

    /** The step to the neighbour across each face, in VisibilityOrder's face order (down, up, north, south, west, east). */
    private static final int[][] FACES = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};

    /**
     * Whether a block touches gap (x, y, z): one of its six neighbours arrived with a block on the
     * face it shares with the gap. A gap with none (the unloaded air in the middle of an abyss, in
     * front of terrain that does not reach it, the inside of a large front) has nothing at it to
     * hide: it gets no fog.
     */
    static boolean nextToTerrain(FogMeasure.View view, int x, int y, int z) {
        for (int face = 0; face < FACES.length; face++) {
            // The neighbour's face toward the gap is the opposite one (face ^ 1).
            if ((view.blockFaces(x + FACES[face][0], y + FACES[face][1], z + FACES[face][2]) & 1 << (face ^ 1)) != 0) {
                return true;
            }
        }
        return false;
    }

    /** Neighbour offsets before a cell in x-fastest order (half of the 26), for the forward chamfer pass. */
    private static final int[][] BEFORE = before();
    private static final float[] BEFORE_WEIGHT = weights(BEFORE);

    private static int[][] before() {
        int[][] offsets = new int[13][];
        int count = 0;
        for (int oz = -1; oz <= 1; oz++) {
            for (int oy = -1; oy <= 1; oy++) {
                for (int ox = -1; ox <= 1; ox++) {
                    if (oz < 0 || oz == 0 && oy < 0 || oz == 0 && oy == 0 && ox < 0) {
                        offsets[count++] = new int[] {ox, oy, oz};
                    }
                }
            }
        }
        return offsets;
    }

    private static float[] weights(int[][] offsets) {
        float[] weights = new float[offsets.length];
        for (int index = 0; index < offsets.length; index++) {
            int[] o = offsets[index];
            weights[index] = (float) (16.0 * Math.sqrt(o[0] * o[0] + o[1] * o[1] + o[2] * o[2]));
        }
        return weights;
    }

    /** Centre-to-centre distance of a cell with no gap near (the field's fill). */
    static final float NONE = CAP + 8.0F;
    /** Distance up to which the shader's fog is full, centre to centre (its 4 blocks of the box, and 8 of half a section). */
    static final float FULL_FOG = 12.0F;
    /** Distance from which the shader's fog is gone at its median transition width (24 blocks past the box, and 8). */
    static final float NO_FOG = 32.0F;
    /** The share of the fog's own scale (see {@link #virtualOf}) where the opacity ramp starts: below it, the distances where no fog shows yet. */
    static final float LEAD = 0.1F;
    /** The share where the opacity ramp ends: above it, the full-fog distances. */
    static final float RAMP = 0.8F;
    private static final int TABLE = 1024;
    private static final float[][] SEEDS = new float[2][TABLE + 1];
    private static final byte[][] BYTES = new byte[2][TABLE + 1];

    static {
        for (int kind = 0; kind < 2; kind++) {
            for (int index = 0; index <= TABLE; index++) {
                float low = 0.0F;
                float high = NONE;
                for (int step = 0; step < 30; step++) {
                    float middle = (low + high) / 2.0F;
                    if (virtualOf(middle, kind == 1) > index / (float) TABLE) {
                        low = middle;
                    } else {
                        high = middle;
                    }
                }
                SEEDS[kind][index] = (low + high) / 2.0F;
                BYTES[kind][index] = encode(SEEDS[kind][index]);
            }
        }
    }

    /**
     * A cell's fog on a scale where a steady change is a steady change of the fog the eye sees, 0 (none) to 1 (full
     * fog and a full halo), for the distance (centre to centre) the chamfer gave it. The shader's fog is not linear in
     * the distance: full up to 12 blocks, gone at 32 (median width), and a fog body (opaque where a section is missing)
     * is only partly clear over 16 to 26. A fade that moves a cell's distance in a straight line spends most of its
     * time where nothing shows. So the fade moves this value instead: {@link #LEAD} is the distances past the fog
     * (104 to 32), up to {@link #RAMP} the fog's opacity itself (32 to 12), then the halo of full fog growing (12 to 0).
     */
    static float virtualOf(float seed, boolean body) {
        if (seed >= NO_FOG) {
            return LEAD * Math.max(0.0F, 1.0F - (seed - NO_FOG) / (NONE - NO_FOG));
        }
        if (seed > FULL_FOG) {
            return LEAD + (RAMP - LEAD) * opacity(seed, body);
        }
        return RAMP + (1.0F - RAMP) * (1.0F - seed / FULL_FOG);
    }

    /** The distance for a value of {@link #virtualOf} (a table; the two are inverse). */
    static float seedOf(float value, boolean body) {
        float position = Math.max(0.0F, Math.min(1.0F, value)) * TABLE;
        int index = Math.min(TABLE - 1, (int) position);
        float[] seeds = SEEDS[body ? 1 : 0];
        return seeds[index] + (seeds[index + 1] - seeds[index]) * (position - index);
    }

    /** The stored byte for a value of {@link #virtualOf}. */
    static byte byteOf(float value, boolean body) {
        return BYTES[body ? 1 : 0][Math.round(Math.max(0.0F, Math.min(1.0F, value)) * TABLE)];
    }

    /** The eased fade: 0 to 1 as the progress goes 0 to 1, slowly at both ends ({@code (1 - cos(pi * progress)) / 2}). */
    static float ease(float progress) {
        return (1.0F - (float) Math.cos(Math.PI * progress)) / 2.0F;
    }

    /** The distance a gap's own section is seeded at for an eased level 0..1 of its fog (see {@link #virtualOf}). */
    static float seed(float level, boolean body) {
        return seedOf(ease(level), body);
    }

    /**
     * The shader's fog at a gap's own section for a seed distance, at its median transition width (24 blocks): the
     * fade of the blocks around a blank region ({@code body} false), or the fog body's (half a unit of optical depth
     * per block, 16 blocks of it, cubed fade).
     */
    static float opacity(float seed, boolean body) {
        float raw = Math.max(0.0F, seed - 8.0F);
        float distance = raw < 8.0F ? Math.max(2.0F * (raw - 4.0F), 0.0F) : raw;
        float x = Math.min(1.0F, distance / 24.0F);
        float fade = 1.0F - x * x * (3.0F - 2.0F * x);
        return body ? 1.0F - (float) Math.exp(-8.0F * fade * fade * fade) : fade;
    }

    /**
     * Centre-to-centre distances in blocks over an nx*ny*nz grid of sections (index x + nx*(y + ny*z)),
     * in place: each cell starts at its seed (0 at a gap, more for a gap still fading in, the cap
     * elsewhere) and ends at the least seed plus distance (a 3x3x3 chamfer, two passes).
     */
    static void chamfer(float[] distance, int nx, int ny, int nz) {
        for (int z = 0; z < nz; z++) {
            for (int y = 0; y < ny; y++) {
                for (int x = 0; x < nx; x++) {
                    relax(distance, nx, ny, nz, x, y, z, 1);
                }
            }
        }
        for (int z = nz - 1; z >= 0; z--) {
            for (int y = ny - 1; y >= 0; y--) {
                for (int x = nx - 1; x >= 0; x--) {
                    relax(distance, nx, ny, nz, x, y, z, -1);
                }
            }
        }
    }

    private static void relax(float[] distance, int nx, int ny, int nz, int x, int y, int z, int sign) {
        int index = x + nx * (y + ny * z);
        float best = distance[index];
        for (int n = 0; n < BEFORE.length; n++) {
            int ox = x + sign * BEFORE[n][0];
            int oy = y + sign * BEFORE[n][1];
            int oz = z + sign * BEFORE[n][2];
            if (ox < 0 || oy < 0 || oz < 0 || ox >= nx || oy >= ny || oz >= nz) {
                continue;
            }
            best = Math.min(best, distance[ox + nx * (oy + ny * oz)] + BEFORE_WEIGHT[n]);
        }
        distance[index] = best;
    }

    /**
     * The stored byte for a centre-to-centre distance: from the section's centre to the gap's box
     * (half a section nearer), 0..{@link #CAP} blocks as 0..255.
     */
    static byte encode(float centreDistance) {
        float toBox = Math.max(0.0F, Math.min(CAP, centreDistance - 8.0F));
        return (byte) Math.round(toBox / CAP * 255.0F);
    }
}
