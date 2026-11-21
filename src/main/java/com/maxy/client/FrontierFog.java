package com.maxy.client;

import com.maxy.network.ReceivedSections;
import com.maxy.network.VerticalViewPayload;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;

/**
 * The outer fog: a shape in world coordinates around what has arrived (ReceivedSections), the
 * terrain fog thickening over its last {@link #TRANSITION} blocks toward its edge (the fog
 * includes, see FogControl#setBoxUniforms). Horizontally a circle, like vanilla's chunk loading
 * (a square left fog pillars at its corners over the unloaded edges), vertically two planes. The
 * shape belongs to the loaded sections, not to the camera: it changes as sections arrive and
 * leave, and moving inside it does not move the fog.
 *
 * <p>The shape grows from the camera's section one ring of columns (or one layer of sections)
 * at a time while a ring or layer is at most {@link #MISSING_THRESHOLD} missing; single missing
 * sections inside it are the volume fog's (GapFog). A side reaching the view distance, the world's
 * edge, or one layer past the vertical view is open (no edge).</p>
 *
 * <p>A new shape does not move the fog: the shaders fade from the shown shape to the new one over
 * {@link #FADE_NANOS} (fog where only the old shape had it thins out to nothing, fog the new shape
 * adds thickens in). A shape measured during a fade waits for the fade to end; the latest wins.</p>
 */
public final class FrontierFog {
    private static final double MISSING_THRESHOLD = 0.1;
    /** Blocks inside an edge over which the fog thickens to full. */
    public static final float TRANSITION = 32.0F;
    private static final int UPDATE_TICKS = 4;
    private static final long FADE_NANOS = 600_000_000L;
    /** An open side's edge: far outside any view. */
    private static final double OPEN = 1.0e7;
    /** A chunk's points lie within this many blocks of its center horizontally (8 * sqrt 2). */
    private static final double CHUNK_HALF_DIAGONAL = 12.0;

    /** Center x, center z, radius, min y, max y (block coordinates; radius or y at OPEN = open). */
    private static final double[] OPEN_SHAPE = {0.0, 0.0, OPEN, -OPEN, OPEN};

    private static double[] latest = OPEN_SHAPE;
    private static double[] from = OPEN_SHAPE;
    private static double[] to = OPEN_SHAPE;
    private static long fadeStart;
    private static boolean fading;
    private static float blend = 1.0F;
    /** The disc and layers in sections, for the volume fog's scan; radius < 0 before the first measure. */
    private static int discX;
    private static int discZ;
    private static int discRadius = -1;
    private static int[] sectionBox;
    private static boolean active;
    private static long lastUpdate = Long.MIN_VALUE / 2;

    private FrontierFog() {
    }

    /** Whether the shape applies (connected to a MaxY server). */
    public static boolean active() {
        return active;
    }

    /** The shape the fog fades from (see the class comment): center x, center z, radius, min y, max y. */
    public static double[] from() {
        return from;
    }

    /** The shape the fog fades to. */
    public static double[] to() {
        return to;
    }

    /** How far the fade from {@link #from} to {@link #to} is, 0..1. */
    public static float blend() {
        return blend;
    }

    /** The shape's bounding box in sections (inclusive), or null. */
    static int[] sectionBox() {
        return sectionBox;
    }

    /** Whether column {@code (x, z)} lies in the shape's disc (always before the first measure). */
    static boolean inDisc(int x, int z) {
        if (discRadius < 0) {
            return true;
        }
        long dx = x - discX;
        long dz = z - discZ;
        return dx * dx + dz * dz <= (long) discRadius * discRadius;
    }

    /** Debug: the target shape relative to the camera, "-" for open sides. */
    public static String describe(Camera camera) {
        if (!active) {
            return "off";
        }
        double[] shape = to;
        return "r=" + (shape[2] >= OPEN ? "-" : String.valueOf((int) shape[2]))
                + " y-=" + (shape[3] <= -OPEN ? "-" : String.valueOf((int) (camera.getPosition().y - shape[3])))
                + " y+=" + (shape[4] >= OPEN ? "-" : String.valueOf((int) (shape[4] - camera.getPosition().y)))
                + (fading ? " fading" : "");
    }

    /** Once per frame (render thread). */
    static void frame(ClientLevel level, Camera camera, boolean levelChanged) {
        active = VerticalViewPayload.clientSections >= 0 && !FogControl.shaderPackInUse();
        long tick = level.getGameTime();
        if (levelChanged || !active) {
            latest = from = to = OPEN_SHAPE;
            fading = false;
            blend = 1.0F;
            discRadius = -1;
            sectionBox = null;
            if (!active) {
                return;
            }
        }
        if (tick - lastUpdate >= UPDATE_TICKS || tick < lastUpdate) {
            lastUpdate = tick;
            latest = measure(level, camera);
        }
        long now = System.nanoTime();
        if (!fading && !java.util.Arrays.equals(latest, to)) {
            from = to;
            to = latest;
            fadeStart = now;
            fading = true;
        }
        if (fading) {
            double progress = Mth.clamp((double) (now - fadeStart) / FADE_NANOS, 0.0, 1.0);
            blend = (float) (progress * progress * (3.0 - 2.0 * progress));
            if (progress >= 1.0) {
                fading = false;
                from = to;
                blend = 1.0F;
            }
        }
    }

    /**
     * Whether a section shows: arrived, or above its column's terrain, as the column's heightmap
     * (sent with the chunk) gives it. Unarrived sky or abyss air hides nothing, so fogging it
     * only drew fog against the open background. Heightmap maxima are cached per pass.
     */
    static final class KnownAir {
        /** Blocks above the highest surface before a section counts as air. */
        private static final int MARGIN = 8;
        private final ClientLevel level;
        private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap surface =
                new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

        KnownAir(ClientLevel level) {
            this.level = level;
        }

        boolean shown(int x, int z, int sectionY) {
            if (ReceivedSections.received(x, z, sectionY - this.level.getMinSection())) {
                return true;
            }
            long key = net.minecraft.world.level.ChunkPos.asLong(x, z);
            int top = this.surface.containsKey(key) ? this.surface.get(key) : this.highestSurface(key, x, z);
            return top != Integer.MAX_VALUE && SectionPos.sectionToBlockCoord(sectionY) >= top + MARGIN;
        }

        private int highestSurface(long key, int x, int z) {
            int top = Integer.MAX_VALUE;
            if (ReceivedSections.hasColumn(x, z)
                    && this.level.getChunkSource().getChunk(x, z, false) instanceof net.minecraft.world.level.chunk.LevelChunk chunk) {
                top = Integer.MIN_VALUE;
                for (int localX = 0; localX < 16; localX++) {
                    for (int localZ = 0; localZ < 16; localZ++) {
                        top = Math.max(top, chunk.getHeight(
                                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, localX, localZ));
                    }
                }
            }
            this.surface.put(key, top);
            return top;
        }
    }

    /** Grows the shape from the camera's section; see the class comment. */
    private static double[] measure(ClientLevel level, Camera camera) {
        KnownAir air = new KnownAir(level);
        int viewRadius = Minecraft.getInstance().options.getEffectiveRenderDistance();
        int verticalRadius = VerticalViewPayload.clientSections;
        int centerX = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().x));
        int centerY = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().y));
        int centerZ = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().z));
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection() - 1;
        // Radius in columns (rings by center distance), lowest and highest section.
        int radius = 0;
        int low = centerY;
        int high = centerY;
        boolean[] stopped = new boolean[3];
        boolean[] opened = new boolean[3];
        boolean growing = true;
        while (growing) {
            growing = false;
            for (int side = 0; side < 3; side++) {
                if (stopped[side]) {
                    continue;
                }
                if (side == 0) {
                    int next = radius + 1;
                    if (next > viewRadius) {
                        stopped[0] = opened[0] = true;
                        continue;
                    }
                    // The camera's neighbours never close the shape: their gaps are the volume fog's.
                    if (next > 1 && !ringShown(air, centerX, centerZ, next, low, high)) {
                        stopped[0] = true;
                        continue;
                    }
                    radius = next;
                } else {
                    int next = side == 1 ? low - 1 : high + 1;
                    int distance = Math.abs(next - centerY);
                    if (next < minSection || next > maxSection || distance > verticalRadius + 1) {
                        stopped[side] = opened[side] = true;
                        continue;
                    }
                    if (distance > 1 && !layerShown(air, centerX, centerZ, radius, next)) {
                        stopped[side] = true;
                        continue;
                    }
                    if (side == 1) {
                        low = next;
                    } else {
                        high = next;
                    }
                }
                growing = true;
            }
        }
        discX = centerX;
        discZ = centerZ;
        discRadius = radius;
        sectionBox = new int[] {centerX - radius, centerX + radius, low, high, centerZ - radius, centerZ + radius};
        return new double[] {
                SectionPos.sectionToBlockCoord(centerX) + 8.0,
                SectionPos.sectionToBlockCoord(centerZ) + 8.0,
                // Every point within this distance lies in a column of the disc.
                opened[0] ? OPEN : Math.max(8.0, radius * 16.0 - CHUNK_HALF_DIAGONAL),
                opened[1] ? -OPEN : SectionPos.sectionToBlockCoord(low),
                opened[2] ? OPEN : SectionPos.sectionToBlockCoord(high + 1)};
    }

    /** Whether the columns at center distance ({@code ring - 1}, {@code ring}], sections low..high, are mostly shown. */
    private static boolean ringShown(KnownAir air, int centerX, int centerZ, int ring, int low, int high) {
        int total = 0;
        int missing = 0;
        long inner = (long) (ring - 1) * (ring - 1);
        long outer = (long) ring * ring;
        for (int dz = -ring; dz <= ring; dz++) {
            for (int dx = -ring; dx <= ring; dx++) {
                long distance = (long) dx * dx + (long) dz * dz;
                if (distance <= inner || distance > outer) {
                    continue;
                }
                for (int y = low; y <= high; y++) {
                    total++;
                    if (!air.shown(centerX + dx, centerZ + dz, y)) {
                        missing++;
                    }
                }
            }
        }
        return missing <= total * MISSING_THRESHOLD;
    }

    /** Whether the disc's columns at section {@code y} are mostly shown. */
    private static boolean layerShown(KnownAir air, int centerX, int centerZ, int radius, int y) {
        int total = 0;
        int missing = 0;
        long outer = (long) radius * radius;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                if ((long) dx * dx + (long) dz * dz > outer) {
                    continue;
                }
                total++;
                if (!air.shown(centerX + dx, centerZ + dz, y)) {
                    missing++;
                }
            }
        }
        return missing <= total * MISSING_THRESHOLD;
    }
}
