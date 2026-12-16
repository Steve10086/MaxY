package com.maxy.client;

import com.maxy.network.VerticalViewPayload;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;

/**
 * The outer fog: a shape in world coordinates around what the camera can see, the terrain fog
 * thickening over its last {@link #TRANSITION} blocks toward its edge (the fog includes, see
 * FogControl#setBoxUniforms). Horizontally a circle, like vanilla's chunk loading (a square left fog
 * pillars at its corners over the unloaded edges), vertically two planes. The shape belongs to the
 * sections, not to the camera: it changes as sections arrive and leave, and moving inside it does not
 * move the fog.
 *
 * <p>The shape is measured over the visible sections only ({@link FogVisibility}): the sections a
 * flood fill from the camera reaches through open faces. A visible section that has not arrived is
 * missing, and it ends the fill: nothing behind it is visible. Each side grows until it reaches a
 * generation front where closing leaves at most {@link FogGrowth#BUDGET} arrived sections outside the
 * shape, all sides together ({@link FogGrowth}); missing sections inside the shape are the volume fog's (GapFog).
 * A side reaching the view distance, the world's edge, or one layer past the vertical view is open
 * (no edge).</p>
 *
 * <p>A new shape does not move the fog: the shaders fade from the shown shape to the new one over
 * {@link #FADE_NANOS} (fog where only the old shape had it thins out to nothing, fog the new shape
 * adds thickens in). A shape measured during a fade waits for the fade to end; the latest wins.</p>
 */
public final class FrontierFog {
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
    /** The visible sections that have not arrived, from the last measure (SectionPos.asLong). */
    private static LongArrayList visibleGaps = new LongArrayList();
    private static boolean active;
    private static long lastUpdate = Long.MIN_VALUE / 2;
    private static final boolean DISTANT_HORIZONS =
            net.neoforged.fml.ModList.get().isLoaded("distanthorizons");

    private FrontierFog() {
    }

    /**
     * Whether MaxY's fog applies: connected to a MaxY server, no shader pack, and the outer fog or the
     * block fog switched on (ClientConfig). With the outer fog off the shape stays open.
     */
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

    /** The visible sections that have not arrived (SectionPos.asLong), from the last measure. */
    static LongArrayList visibleGaps() {
        return visibleGaps;
    }

    /** Whether any part of section (x, y, z) lies inside the target shape (the fog does not cover it fully). */
    static boolean inShape(int x, int y, int z) {
        double[] shape = to;
        double dx = Math.max(0.0, Math.abs(SectionPos.sectionToBlockCoord(x) + 8.0 - shape[0]) - 8.0);
        double dz = Math.max(0.0, Math.abs(SectionPos.sectionToBlockCoord(z) + 8.0 - shape[1]) - 8.0);
        return dx * dx + dz * dz < shape[2] * shape[2]
                && SectionPos.sectionToBlockCoord(y + 1) > shape[3]
                && SectionPos.sectionToBlockCoord(y) < shape[4];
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
        // Distant Horizons draws on past the loaded edge: the outer fog would whiten the seam between the two.
        boolean outer = com.maxy.ClientConfig.OUTER_FOG.get() && !DISTANT_HORIZONS;
        boolean gaps = com.maxy.ClientConfig.GAP_FOG.get();
        active = VerticalViewPayload.clientSections >= 0 && !FogControl.shaderPackInUse() && (outer || gaps);
        long tick = level.getGameTime();
        if (levelChanged || !active) {
            latest = from = to = OPEN_SHAPE;
            fading = false;
            blend = 1.0F;
            visibleGaps = new LongArrayList();
            GapFog.clear();
            if (!active) {
                return;
            }
        }
        if (tick - lastUpdate >= UPDATE_TICKS || tick < lastUpdate) {
            lastUpdate = tick;
            latest = measure(level, camera);
            if (!outer) {
                latest = OPEN_SHAPE;
            }
        }
        if (gaps) {
            GapFog.frame(level, camera);
        } else {
            GapFog.clear();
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
     * Grows the shape from the camera's section over the visible sections: a flood fill from the
     * camera through open faces (VisibilityOrder over {@link FogVisibility}), so only what the camera
     * can see is counted. The visible sections that have not arrived are kept for the volume fog.
     */
    private static double[] measure(ClientLevel level, Camera camera) {
        int viewRadius = Minecraft.getInstance().options.getEffectiveRenderDistance();
        int verticalRadius = VerticalViewPayload.clientSections;
        int centerX = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().x));
        int centerY = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().y));
        int centerZ = SectionPos.blockToSectionCoord(Mth.floor(camera.getPosition().z));
        FogMeasure.Result result = FogMeasure.measure(new FogVisibility(level), centerX, centerY, centerZ,
                viewRadius, verticalRadius, level.getMinSection(), level.getMaxSection() - 1);
        visibleGaps = result.gaps();
        FogGrowth.Shape shape = result.shape();
        return new double[] {
                SectionPos.sectionToBlockCoord(centerX) + 8.0,
                SectionPos.sectionToBlockCoord(centerZ) + 8.0,
                // Every point within this distance lies in a column of the disc.
                shape.openHorizontal() ? OPEN : Math.max(8.0, shape.radius() * 16.0 - CHUNK_HALF_DIAGONAL),
                shape.openBelow() ? -OPEN : SectionPos.sectionToBlockCoord(shape.low()),
                shape.openAbove() ? OPEN : SectionPos.sectionToBlockCoord(shape.high() + 1)};
    }
}
