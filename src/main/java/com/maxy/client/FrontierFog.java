package com.maxy.client;

import com.maxy.network.ReceivedSections;
import com.maxy.network.VerticalViewPayload;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;

/**
 * The outer fog: a box in world coordinates around what has arrived (ReceivedSections), the
 * terrain fog thickening over its last {@link #TRANSITION} blocks toward its faces (the fog
 * includes, see FogControl#setBoxUniforms). The box belongs to the loaded sections, not to the
 * camera: it grows as sections arrive and shrinks as they leave, and moving inside it does not move
 * the fog. With the whole view loaded its faces lie past the view distance (horizontally) or at the
 * vertical view's edges, where the distance fog was anyway.
 *
 * <p>The box grows from the camera's section one layer of sections at a time on each side while a
 * layer is at most {@link #MISSING_THRESHOLD} missing; single missing sections inside it are the
 * volume fog's (GapFog). A side reaching the view distance, the world's edge, or one layer past the
 * vertical view is open (no face). Faces reach each new box in a fixed time (ANIMATION_NANOS).
 */
public final class FrontierFog {
    private static final double MISSING_THRESHOLD = 0.1;
    /** Blocks inside a face over which the fog thickens to full. */
    public static final float TRANSITION = 32.0F;
    private static final int UPDATE_TICKS = 4;
    /**
     * Each new box is reached in exactly this time, however far its faces moved (a teleport, a
     * fast flight): the measurement interval, so a face is in place when the next box arrives.
     */
    private static final long ANIMATION_NANOS = UPDATE_TICKS * 50_000_000L;
    /** An open side's face: far outside any view. */
    private static final double OPEN = 1.0e7;

    /** Target and shown faces in block coordinates: min x, max x, min y, max y, min z, max z. */
    private static final double[] target = open();
    private static final double[] faces = open();
    /** The shown faces when the current target arrived: the animation runs from them. */
    private static final double[] from = open();
    private static long animationStart;
    /** The box in sections (inclusive), for the volume fog's scan; null before the first measure. */
    private static int[] sectionBox;
    private static boolean active;
    private static long lastUpdate = Long.MIN_VALUE / 2;

    private FrontierFog() {
    }

    private static double[] open() {
        return new double[] {-OPEN, OPEN, -OPEN, OPEN, -OPEN, OPEN};
    }

    /** Whether the box applies (connected to a MaxY server). */
    public static boolean active() {
        return active;
    }

    /** The shown faces (block coordinates; ±1e7 = open): min x, max x, min y, max y, min z, max z. */
    public static double[] faces() {
        return faces;
    }

    /** The box in sections (inclusive), or null. */
    static int[] sectionBox() {
        return sectionBox;
    }

    /** Debug: the shown faces relative to the camera, "-" for open sides. */
    public static String describe(Camera camera) {
        if (!active) {
            return "off";
        }
        double[] origin = {camera.getPosition().x, camera.getPosition().y, camera.getPosition().z};
        StringBuilder text = new StringBuilder();
        String[] names = {"x-", "x+", "y-", "y+", "z-", "z+"};
        for (int i = 0; i < 6; i++) {
            double distance = Math.abs(faces[i] - origin[i / 2]);
            text.append(i == 0 ? "" : " ").append(names[i]).append('=')
                    .append(Math.abs(faces[i]) >= OPEN ? "-" : String.valueOf((int) distance));
        }
        return text.toString();
    }

    /** Once per frame (render thread). */
    static void frame(ClientLevel level, Camera camera, boolean levelChanged) {
        active = VerticalViewPayload.clientSections >= 0 && !FogControl.shaderPackInUse();
        long tick = level.getGameTime();
        if (levelChanged || !active) {
            System.arraycopy(open(), 0, target, 0, 6);
            System.arraycopy(open(), 0, faces, 0, 6);
            System.arraycopy(open(), 0, from, 0, 6);
            sectionBox = null;
            if (!active) {
                return;
            }
        }
        if (tick - lastUpdate >= UPDATE_TICKS || tick < lastUpdate) {
            lastUpdate = tick;
            measure(level, camera);
        }
        double[] origin = {camera.getPosition().x, camera.getPosition().y, camera.getPosition().z};
        // An open side is drawn just outside the view, so it animates like any face and opens at the end.
        double horizontalLimit = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0 + 2 * TRANSITION;
        double verticalLimit = (VerticalViewPayload.clientSections + 2) * 16.0 + 2 * TRANSITION;
        double progress = Mth.clamp((double) (System.nanoTime() - animationStart) / ANIMATION_NANOS, 0.0, 1.0);
        double eased = progress * progress * (3.0 - 2.0 * progress);
        for (int i = 0; i < 6; i++) {
            double limit = i / 2 == 1 ? verticalLimit : horizontalLimit;
            double sign = i % 2 == 0 ? -1.0 : 1.0;
            double end = Math.abs(target[i]) >= OPEN ? origin[i / 2] + sign * limit : target[i];
            double start = Math.abs(from[i]) >= OPEN ? origin[i / 2] + sign * limit : from[i];
            faces[i] = progress >= 1.0 && Math.abs(target[i]) >= OPEN ? target[i] : start + (end - start) * eased;
        }
    }

    /**
     * Whether a section shows: arrived, or above its column's terrain, as the column's heightmap
     * (sent with the chunk) gives it. Unarrived sky or abyss air hides nothing, so fogging it
     * only drew fog boxes against the open background. Heightmap maxima are cached per pass.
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

    /** Grows the box from the camera's section; see the class comment. */
    private static void measure(ClientLevel level, Camera camera) {
        KnownAir air = new KnownAir(level);
        int radius = Minecraft.getInstance().options.getEffectiveRenderDistance();
        int verticalRadius = VerticalViewPayload.clientSections;
        int[] center = {
                SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().x)),
                SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().y)),
                SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().z))};
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection() - 1;
        // Bounds in sections: min x, max x, min y, max y, min z, max z (inclusive).
        int[] box = {center[0], center[0], center[1], center[1], center[2], center[2]};
        boolean[] stopped = new boolean[6];
        boolean[] opened = new boolean[6];
        boolean growing = true;
        while (growing) {
            growing = false;
            for (int side = 0; side < 6; side++) {
                if (stopped[side]) {
                    continue;
                }
                int axis = side / 2;
                int next = box[side] + (side % 2 == 0 ? -1 : 1);
                int distance = Math.abs(next - center[axis]);
                boolean pastView = axis == 1
                        ? next < minSection || next > maxSection || distance > verticalRadius + 1
                        : distance > radius;
                if (pastView) {
                    stopped[side] = opened[side] = true;
                    continue;
                }
                // The camera's neighbours never close the box: their gaps are the volume fog's.
                if (distance > 1 && !layerShown(air, box, axis, next)) {
                    stopped[side] = true;
                    continue;
                }
                box[side] = next;
                growing = true;
            }
        }
        sectionBox = box.clone();
        boolean changed = false;
        for (int side = 0; side < 6; side++) {
            double next = opened[side] ? (side % 2 == 0 ? -OPEN : OPEN)
                    : SectionPos.sectionToBlockCoord(box[side] + (side % 2 == 0 ? 0 : 1));
            changed |= next != target[side];
            target[side] = next;
        }
        if (changed) {
            System.arraycopy(faces, 0, from, 0, 6);
            animationStart = System.nanoTime();
        }
    }

    /** Whether the layer at {@code coordinate} on {@code axis}, over the box's other extents, is mostly shown. */
    private static boolean layerShown(KnownAir air, int[] box, int axis, int coordinate) {
        int total = 0;
        int missing = 0;
        int[] low = {box[0], box[2], box[4]};
        int[] high = {box[1], box[3], box[5]};
        low[axis] = high[axis] = coordinate;
        for (int y = low[1]; y <= high[1]; y++) {
            for (int z = low[2]; z <= high[2]; z++) {
                for (int x = low[0]; x <= high[0]; x++) {
                    total++;
                    if (!air.shown(x, z, y)) {
                        missing++;
                    }
                }
            }
        }
        return missing <= total * MISSING_THRESHOLD;
    }
}
