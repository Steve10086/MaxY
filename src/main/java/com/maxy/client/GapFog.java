package com.maxy.client;

import java.nio.ByteBuffer;
import java.util.Arrays;

import it.unimi.dsi.fastutil.booleans.BooleanArrayList;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

/**
 * The gap fog: fog at each gap the camera can see (FrontierFog.visibleGaps), inside the outer fog's
 * shape (outside it the outer fog covers them) and next to arrived blocks ({@link GapField#nextToTerrain}).
 * It is no geometry of its own: the terrain fog applies
 * it (FogControl.BOX_GLSL), in the world's three dimensions, from a field of per-section distances to
 * the gaps ({@link GapField}) uploaded as a 3D texture on texture unit {@link #UNIT}.
 *
 * <ul>
 *   <li>A gap with arrived terrain behind it holds a fog body: opaque where the section is missing,
 *       thinning over a transition whose width flows through the world (median 1.5 sections). Each
 *       vertex takes the fog the line of sight from the camera crosses, so blocks behind the body
 *       are hidden and blocks around it come out of the fog with their distance from it.</li>
 *   <li>A gap with only unloaded sections behind it holds no body: the blocks around it fade into
 *       fog with their nearness to it, fully at its edge.</li>
 * </ul>
 *
 * <p>FROZEN (docs/roadmap-1.0.0.md, "方块雾气规则"): the fog moves from what it is to what the next measure says it
 * should be over exactly {@link #FADE_TICKS} ticks, cosine-eased, every frame, with no delay: a cell of the field goes from
 * its current value to its new one (never down to nothing and up again), so the fog of a gap that arrives and the fog
 * of the gaps it uncovers change together. Other problems are never fixed by changing this. Not under shader packs
 * (FrontierFog.active).</p>
 */
public final class GapFog {
    /** Texture unit of the field: past the units vanilla's state tracking knows. */
    public static final int UNIT = 15;
    /** The fog moves to a new target over this many ticks (500 ms; wall clock, so it also runs while paused). */
    private static final int FADE_TICKS = 10;
    private static final long FADE_NANOS = FADE_TICKS * 50_000_000L;
    private static final int UPDATE_TICKS = 4;

    /** The gaps the fog is for (SectionPos.asLong) and whether terrain lies behind each (a fog body) or not (a fade around). */
    private record Target(long[] positions, boolean[] behind) {
    }

    /** A frame of the field: its lowest corner and size (sections), two distance bytes per cell; no data: no fog at all. */
    private record Built(int generation, int gaps, int lowX, int lowY, int lowZ, int nx, int ny, int nz, ByteBuffer data,
            boolean animating) {
    }

    /** Whether the line of sight through a gap meets arrived terrain; cleared when the camera changes section. */
    private static final Long2BooleanOpenHashMap TERRAIN_BEHIND = new Long2BooleanOpenHashMap();
    private static long cameraSection = Long.MIN_VALUE;
    private static long lastUpdate = Long.MIN_VALUE / 2;
    private static final long START = System.nanoTime();

    /** The target handed on last, and one not yet handed to the builder. */
    private static Target target = new Target(new long[0], new boolean[0]);
    private static Target pending;
    private static boolean animating;
    private static int uploadedGaps;
    private static int texture;
    private static boolean hasField;
    /** The field's lowest corner (block coordinates) and size in sections. */
    private static int minX;
    private static int minY;
    private static int minZ;
    private static int sizeX;
    private static int sizeY;
    private static int sizeZ;

    /**
     * The field is built and moved off the render thread (the distance transform costs milliseconds and the
     * fade changes the field every frame); the render thread uploads the latest frame.
     */
    private static final java.util.concurrent.ExecutorService BUILDER = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "MaxY gap field");
        thread.setDaemon(true);
        return thread;
    });
    private static final java.util.concurrent.atomic.AtomicBoolean BUILDING = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicReference<Built> READY = new java.util.concurrent.atomic.AtomicReference<>();
    private static final Animator ANIMATOR = new Animator();
    /** Bumped by {@link #clear}: a frame built before it is dropped. */
    private static volatile int generation;

    private GapFog() {
    }

    /** Debug HUD: gaps in the field. */
    public static int fieldGaps() {
        return uploadedGaps;
    }

    /** Debug HUD: gaps the fog is for. */
    public static int trackedGaps() {
        return target.positions().length;
    }

    /**
     * The shader's uniforms, camera-relative: origin (the field's lowest corner; w: blocks a stored
     * 1.0 stands for, 0 without a field), size (blocks; w: seconds, the flow), camera (modulo 4096).
     */
    static float[] uniforms(Vec3 camera) {
        if (!hasField) {
            return new float[12];
        }
        return new float[] {
                (float) (minX - camera.x), (float) (minY - camera.y), (float) (minZ - camera.z), GapField.CAP,
                sizeX * 16.0F, sizeY * 16.0F, sizeZ * 16.0F, (float) ((System.nanoTime() - START) / 1.0e9 % 3600.0),
                (float) (camera.x % 4096.0), (float) (camera.y % 4096.0), (float) (camera.z % 4096.0), 0.0F};
    }

    /** No fog (MaxY fog off, shader pack, other level). */
    static void clear() {
        TERRAIN_BEHIND.clear();
        target = new Target(new long[0], new boolean[0]);
        pending = null;
        animating = false;
        uploadedGaps = 0;
        generation++;
        READY.set(null);
        hasField = false;
    }

    /** Once per frame while the outer fog is active (render thread), after its measure. */
    static void frame(ClientLevel level, Camera camera) {
        long tick = level.getGameTime();
        if (tick - lastUpdate >= UPDATE_TICKS || tick < lastUpdate) {
            lastUpdate = tick;
            refresh(level, camera);
        }
        Built built = READY.getAndSet(null);
        if (built != null && built.generation() == generation) {
            install(built);
            animating = built.animating();
        }
        if ((pending != null || animating) && BUILDING.compareAndSet(false, true)) {
            Target next = pending;
            pending = null;
            int forGeneration = generation;
            long now = System.nanoTime();
            BUILDER.execute(() -> {
                try {
                    READY.set(ANIMATOR.step(forGeneration, next, now));
                } finally {
                    BUILDING.set(false);
                }
            });
        }
    }

    /** Every {@link #UPDATE_TICKS}: which gaps the fog is for now; a changed set is the fog's new target. */
    private static void refresh(ClientLevel level, Camera camera) {
        Vec3 position = camera.getPosition();
        long section = SectionPos.asLong(SectionPos.blockToSectionCoord(Mth.floor(position.x)),
                SectionPos.blockToSectionCoord(Mth.floor(position.y)), SectionPos.blockToSectionCoord(Mth.floor(position.z)));
        if (section != cameraSection) {
            cameraSection = section;
            TERRAIN_BEHIND.clear();
        }
        FogVisibility view = new FogVisibility(level);
        double reach = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0;
        int minSection = level.getMinSection();
        int maxSection = level.getMaxSection() - 1;
        LongArrayList positions = new LongArrayList();
        BooleanArrayList behind = new BooleanArrayList();
        for (long pos : FrontierFog.visibleGaps()) {
            int x = SectionPos.x(pos);
            int y = SectionPos.y(pos);
            int z = SectionPos.z(pos);
            if (!FrontierFog.inShape(x, y, z) || !GapField.nextToTerrain(view, x, y, z)) {
                continue;
            }
            positions.add(pos);
            behind.add(TERRAIN_BEHIND.computeIfAbsent(pos, key -> GapField.terrainBehind(view,
                    position.x, position.y, position.z, x, y, z, reach, minSection, maxSection)));
        }
        TERRAIN_BEHIND.keySet().retainAll(positions);
        Target latest = new Target(positions.toLongArray(), behind.toBooleanArray());
        if (!Arrays.equals(latest.positions(), target.positions()) || !Arrays.equals(latest.behind(), target.behind())) {
            target = latest;
            pending = latest;
        }
    }

    /** Uploads a built frame (render thread). */
    private static void install(Built built) {
        uploadedGaps = built.gaps();
        if (built.data() == null) {
            hasField = false;
            return;
        }
        upload(built.data(), built.nx(), built.ny(), built.nz());
        minX = built.lowX() * 16;
        minY = built.lowY() * 16;
        minZ = built.lowZ() * 16;
        sizeX = built.nx();
        sizeY = built.ny();
        sizeZ = built.nz();
        hasField = true;
    }

    /**
     * The builder thread's state: the field on a grid of sections as two scales of fog ({@link GapField#virtualOf}) per
     * cell, the one it moves from and the one it moves to. A new target starts from what is shown now, on a grid that
     * holds both, and moves to the chamfer of the new gaps.
     */
    private static final class Animator {
        private static final float[] NO_CELLS = new float[0];

        private int generation = -1;
        private int lowX;
        private int lowY;
        private int lowZ;
        private int nx;
        private int ny;
        private int nz;
        private float[] bodyFrom = NO_CELLS;
        private float[] bodyTo = NO_CELLS;
        private float[] aroundFrom = NO_CELLS;
        private float[] aroundTo = NO_CELLS;
        private long start;
        private int gaps;
        private ByteBuffer buffer;

        Built step(int forGeneration, Target next, long now) {
            if (forGeneration != generation) {
                generation = forGeneration;
                nx = 0;
                gaps = 0;
            }
            if (next != null) {
                retarget(next, now);
            }
            float progress = Mth.clamp((float) (now - start) / FADE_NANOS, 0.0F, 1.0F);
            boolean moving = progress < 1.0F;
            if (nx == 0) {
                return new Built(forGeneration, gaps, 0, 0, 0, 0, 0, 0, null, false);
            }
            float eased = GapField.ease(progress);
            int cells = nx * ny * nz;
            if (buffer == null || buffer.capacity() < cells * 2) {
                buffer = ByteBuffer.allocateDirect(cells * 2);
            }
            buffer.clear().limit(cells * 2);
            boolean any = false;
            for (int index = 0; index < cells; index++) {
                float body = bodyFrom[index] + (bodyTo[index] - bodyFrom[index]) * eased;
                float around = aroundFrom[index] + (aroundTo[index] - aroundFrom[index]) * eased;
                buffer.put(index * 2, GapField.byteOf(body, true));
                buffer.put(index * 2 + 1, GapField.byteOf(around, false));
                any |= body > SHOWN || around > SHOWN;
            }
            if (!moving && !any) {
                nx = 0;
                return new Built(forGeneration, gaps, 0, 0, 0, 0, 0, 0, null, false);
            }
            return new Built(forGeneration, gaps, lowX, lowY, lowZ, nx, ny, nz, buffer, moving);
        }

        /** The fog counts as shown from this value of the scale. */
        private static final float SHOWN = 0.003F;

        private void retarget(Target next, long now) {
            // What is shown now.
            float eased = GapField.ease(Mth.clamp((float) (now - start) / FADE_NANOS, 0.0F, 1.0F));
            int oldCells = nx * ny * nz;
            float[] shownBody = new float[oldCells];
            float[] shownAround = new float[oldCells];
            int fromX = Integer.MAX_VALUE;
            int fromY = Integer.MAX_VALUE;
            int fromZ = Integer.MAX_VALUE;
            int toX = Integer.MIN_VALUE;
            int toY = Integer.MIN_VALUE;
            int toZ = Integer.MIN_VALUE;
            for (int index = 0; index < oldCells; index++) {
                shownBody[index] = bodyFrom[index] + (bodyTo[index] - bodyFrom[index]) * eased;
                shownAround[index] = aroundFrom[index] + (aroundTo[index] - aroundFrom[index]) * eased;
                if (shownBody[index] > SHOWN || shownAround[index] > SHOWN) {
                    int x = lowX + index % nx;
                    int y = lowY + index / nx % ny;
                    int z = lowZ + index / (nx * ny);
                    fromX = Math.min(fromX, x);
                    fromY = Math.min(fromY, y);
                    fromZ = Math.min(fromZ, z);
                    toX = Math.max(toX, x);
                    toY = Math.max(toY, y);
                    toZ = Math.max(toZ, z);
                }
            }
            // The grid: what is shown, and the new gaps with their margin.
            for (long pos : next.positions()) {
                fromX = Math.min(fromX, SectionPos.x(pos) - GapField.MARGIN);
                fromY = Math.min(fromY, SectionPos.y(pos) - GapField.MARGIN);
                fromZ = Math.min(fromZ, SectionPos.z(pos) - GapField.MARGIN);
                toX = Math.max(toX, SectionPos.x(pos) + GapField.MARGIN);
                toY = Math.max(toY, SectionPos.y(pos) + GapField.MARGIN);
                toZ = Math.max(toZ, SectionPos.z(pos) + GapField.MARGIN);
            }
            start = now;
            gaps = next.positions().length;
            if (fromX > toX) {
                nx = 0;
                return;
            }
            int newNx = toX - fromX + 1;
            int newNy = toY - fromY + 1;
            int newNz = toZ - fromZ + 1;
            int cells = newNx * newNy * newNz;
            float[] body = new float[cells];
            float[] around = new float[cells];
            float[] bodyDistance = new float[cells];
            float[] aroundDistance = new float[cells];
            Arrays.fill(bodyDistance, GapField.NONE);
            Arrays.fill(aroundDistance, GapField.NONE);
            for (int index = 0; index < oldCells; index++) {
                int x = lowX + index % nx - fromX;
                int y = lowY + index / nx % ny - fromY;
                int z = lowZ + index / (nx * ny) - fromZ;
                if (x >= 0 && y >= 0 && z >= 0 && x < newNx && y < newNy && z < newNz) {
                    int cell = x + newNx * (y + newNy * z);
                    body[cell] = shownBody[index];
                    around[cell] = shownAround[index];
                }
            }
            for (int index = 0; index < next.positions().length; index++) {
                long pos = next.positions()[index];
                int cell = SectionPos.x(pos) - fromX + newNx * (SectionPos.y(pos) - fromY + newNy * (SectionPos.z(pos) - fromZ));
                (next.behind()[index] ? bodyDistance : aroundDistance)[cell] = 0.0F;
            }
            GapField.chamfer(bodyDistance, newNx, newNy, newNz);
            GapField.chamfer(aroundDistance, newNx, newNy, newNz);
            for (int cell = 0; cell < cells; cell++) {
                bodyDistance[cell] = GapField.virtualOf(bodyDistance[cell], true);
                aroundDistance[cell] = GapField.virtualOf(aroundDistance[cell], false);
            }
            lowX = fromX;
            lowY = fromY;
            lowZ = fromZ;
            nx = newNx;
            ny = newNy;
            nz = newNz;
            bodyFrom = body;
            aroundFrom = around;
            bodyTo = bodyDistance;
            aroundTo = aroundDistance;
        }
    }

    private static void upload(ByteBuffer data, int nx, int ny, int nz) {
        int previousUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + UNIT);
        if (texture == 0) {
            texture = GL11.glGenTextures();
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, texture);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            // Outside the field: every distance at the cap (no gap near).
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_S, GL13.GL_CLAMP_TO_BORDER);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_T, GL13.GL_CLAMP_TO_BORDER);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_WRAP_R, GL13.GL_CLAMP_TO_BORDER);
            GL11.glTexParameterfv(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_BORDER_COLOR, new float[] {1.0F, 1.0F, 1.0F, 1.0F});
        } else {
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, texture);
        }
        // Tightly packed rows; vanilla's image uploads leave row length and skips set.
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_IMAGE_HEIGHT, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, 0);
        GL12.glTexImage3D(GL12.GL_TEXTURE_3D, 0, GL30.GL_RG8, nx, ny, nz, 0, GL30.GL_RG, GL11.GL_UNSIGNED_BYTE, data);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL13.glActiveTexture(previousUnit);
    }
}
