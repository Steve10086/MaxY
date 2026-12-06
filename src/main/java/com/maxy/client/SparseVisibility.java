package com.maxy.client;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import com.maxy.MaxYMod;
import com.maxy.section.ColumnSections;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Sodium's visibility walk for sparse columns. Sodium steps from a render section to the next; a sparse column has render
 * sections only for the sections it holds, so past the full rings the walk ends where the held sections end. This continues
 * it from the sections the walk did reach, with the sections that do not exist read from the column's surface map: an
 * unheld section below the column's surface is solid (the walk stops), one above is air (it passes). A held section blocks
 * only when it is solid and has no geometry (fully enclosed); one with geometry (a surface) lets the walk through.
 * Sodium is optional and not compiled against: its classes are reached by handle.
 */
public final class SparseVisibility {
    private static final float SECTION_RADIUS = 9.125F;
    private static final int[][] DIRECTIONS = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};
    private static final int CELL_LIMIT = 600_000;

    private record Surface(LevelChunk chunk, int min, int max) {
    }

    private static final Long2ObjectOpenHashMap<Surface> SURFACES = new Long2ObjectOpenHashMap<>();
    private static MethodHandle getFrame;
    private static MethodHandle setFrame;
    private static MethodHandle getFlags;
    private static MethodHandle visit;
    private static MethodHandle boxVisible;
    private static boolean failed;

    /** Dev: -Dmaxy.noSparseWalk=true turns the continuation off (A/B of what it adds). */
    private static final boolean DISABLED = Boolean.getBoolean("maxy.noSparseWalk");

    // Dev counters (per walk, summed): see statistics().
    private static long statFrames;
    private static long statCells;
    private static long statVisited;
    private static long statGeometry;
    private static long statNanos;

    /** The walk's totals since the last call, as one line (dev: ClientSparseCommand). */
    public static synchronized String statistics() {
        String text = statFrames == 0 ? "walk=none" : String.format(java.util.Locale.ROOT,
                "walkFrames=%d cells/frame=%.0f visited/frame=%.0f withGeometry/frame=%.0f ms/frame=%.3f",
                statFrames, statCells / (double) statFrames, statVisited / (double) statFrames, statGeometry / (double) statFrames,
                statNanos / 1e6 / statFrames);
        statFrames = statCells = statVisited = statGeometry = statNanos = 0;
        return text;
    }

    private SparseVisibility() {
    }

    private static boolean init(Object section, Object visitor, Object viewport) {
        if (failed) {
            return false;
        }
        if (getFrame != null) {
            return true;
        }
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            Class<?> sectionClass = section.getClass();
            Class<?> visitorClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.occlusion.OcclusionCuller$Visitor");
            getFrame = lookup.findVirtual(sectionClass, "getLastVisibleFrame", MethodType.methodType(int.class))
                    .asType(MethodType.methodType(int.class, Object.class));
            setFrame = lookup.findVirtual(sectionClass, "setLastVisibleFrame", MethodType.methodType(void.class, int.class))
                    .asType(MethodType.methodType(void.class, Object.class, int.class));
            getFlags = lookup.findVirtual(sectionClass, "getFlags", MethodType.methodType(int.class))
                    .asType(MethodType.methodType(int.class, Object.class));
            visit = lookup.findVirtual(visitorClass, "visit", MethodType.methodType(void.class, sectionClass))
                    .asType(MethodType.methodType(void.class, Object.class, Object.class));
            boxVisible = lookup.findVirtual(viewport.getClass(), "isBoxVisible",
                    MethodType.methodType(boolean.class, int.class, int.class, int.class, float.class, float.class, float.class))
                    .asType(MethodType.methodType(boolean.class, Object.class, int.class, int.class, int.class, float.class,
                            float.class, float.class));
            return true;
        } catch (ReflectiveOperationException | ClassCastException exception) {
            failed = true;
            MaxYMod.LOGGER.warn("MaxY: could not hook Sodium's visibility walk", exception);
            return false;
        }
    }

    /** The column's lowest and highest surface block height, from the client chunk's own surface map; null if not held. */
    private static Surface surface(Minecraft mc, int x, int z) {
        LevelChunk chunk = mc.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
        if (chunk == null) {
            return null;
        }
        long key = ChunkPos.asLong(x, z);
        Surface cached = SURFACES.get(key);
        if (cached != null && cached.chunk() == chunk) {
            return cached;
        }
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int localZ = 0; localZ < 16; localZ++) {
            for (int localX = 0; localX < 16; localX++) {
                int height = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, localX, localZ);
                min = Math.min(min, height);
                max = Math.max(max, height);
            }
        }
        Surface surface = new Surface(chunk, min, max);
        if (SURFACES.size() > 20_000) {
            SURFACES.clear();
        }
        SURFACES.put(key, surface);
        return surface;
    }

    private static int nearestToZero(int a, int b) {
        int lowest = Math.min(a, b);
        int highest = Math.max(a, b);
        return lowest > 0 ? lowest : highest < 0 ? highest : 0;
    }

    private static boolean inRange(int x, int y, int z, double camX, double camY, double camZ, float distance) {
        int camIX = (int) Math.floor(camX);
        int camIY = (int) Math.floor(camY);
        int camIZ = (int) Math.floor(camZ);
        int ox = x * 16 - camIX;
        int oy = y * 16 - camIY;
        int oz = z * 16 - camIZ;
        float dx = nearestToZero(ox, ox + 16) - (float) (camX - camIX);
        float dy = nearestToZero(oy, oy + 16) - (float) (camY - camIY);
        float dz = nearestToZero(oz, oz + 16) - (float) (camZ - camIZ);
        return dx * dx + dz * dz < distance * distance && Math.abs(dy) < distance;
    }

    private static boolean inFrustum(Object viewport, int x, int y, int z) throws Throwable {
        return (boolean) boxVisible.invokeExact(viewport, x * 16 + 8, y * 16 + 8, z * 16 + 8, SECTION_RADIUS, SECTION_RADIUS,
                SECTION_RADIUS);
    }

    /**
     * After Sodium's walk: continue it past the full rings.
     *
     * @param renderedColumns the held render sections by column (chunk key to section Ys)
     */
    public static void continueWalk(Long2ReferenceMap<?> sections, Long2ObjectOpenHashMap<it.unimi.dsi.fastutil.ints.IntOpenHashSet> renderedColumns,
            Object visitor, Object viewport, float searchDistance, int frame) {
        Minecraft mc = Minecraft.getInstance();
        if (DISABLED || mc.level == null || renderedColumns.isEmpty()) {
            return;
        }
        long startNanos = System.nanoTime();
        long visited = 0;
        long geometry = 0;
        net.minecraft.world.phys.Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        int cameraChunkX = SectionPos.blockToSectionCoord(camera.x);
        int cameraChunkZ = SectionPos.blockToSectionCoord(camera.z);
        int full = Math.max(mc.options.renderDistance().get(), ViewRingSettings.outer());
        int minSection = mc.level.getMinSection();
        int maxSection = mc.level.getMaxSection();
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        LongOpenHashSet seen = new LongOpenHashSet();
        long cells = 0;
        try {
            // Seeds: the sections Sodium's walk reached at the edge of the full rings or beyond.
            for (var entry : renderedColumns.long2ObjectEntrySet()) {
                long columnKey = entry.getLongKey();
                int x = ChunkPos.getX(columnKey);
                int z = ChunkPos.getZ(columnKey);
                if (Math.max(Math.abs(x - cameraChunkX), Math.abs(z - cameraChunkZ)) < full - 1) {
                    continue;
                }
                var iterator = entry.getValue().iterator();
                while (iterator.hasNext()) {
                    int y = iterator.nextInt();
                    Object section = sections.get(SectionPos.asLong(x, y, z));
                    if (section == null || !init(section, visitor, viewport)) {
                        continue;
                    }
                    if ((int) getFrame.invokeExact(section) == frame) {
                        long pos = SectionPos.asLong(x, y, z);
                        if (seen.add(pos)) {
                            queue.enqueue(pos);
                        }
                    }
                }
            }
            while (!queue.isEmpty() && cells < CELL_LIMIT) {
                long pos = queue.dequeueLong();
                cells++;
                int x = SectionPos.x(pos);
                int y = SectionPos.y(pos);
                int z = SectionPos.z(pos);
                for (int[] direction : DIRECTIONS) {
                    int nx = x + direction[0];
                    int ny = y + direction[1];
                    int nz = z + direction[2];
                    if (ny < minSection || ny >= maxSection) {
                        continue;
                    }
                    if (Math.max(Math.abs(nx - cameraChunkX), Math.abs(nz - cameraChunkZ)) < full) {
                        continue;
                    }
                    long next = SectionPos.asLong(nx, ny, nz);
                    if (!seen.add(next)) {
                        continue;
                    }
                    if (!inRange(nx, ny, nz, camera.x, camera.y, camera.z, searchDistance) || !inFrustum(viewport, nx, ny, nz)) {
                        continue;
                    }
                    Object section = sections.get(next);
                    if (section != null) {
                        if ((int) getFrame.invokeExact(section) != frame) {
                            setFrame.invokeExact(section, frame);
                            visit.invokeExact(visitor, section);
                            visited++;
                            if ((int) getFlags.invokeExact(section) != 0) {
                                geometry++;
                            }
                        }
                        if (opaque(mc, section, nx, ny, nz)) {
                            continue;
                        }
                        queue.enqueue(next);
                        continue;
                    }
                    Surface surface = surface(mc, nx, nz);
                    if (surface == null || ny * 16 + 15 < surface.min()) {
                        continue;
                    }
                    queue.enqueue(next);
                }
            }
        } catch (Throwable throwable) {
            failed = true;
            MaxYMod.LOGGER.warn("MaxY: Sodium's visibility walk hook failed", throwable);
            return;
        }
        synchronized (SparseVisibility.class) {
            statFrames++;
            statCells += cells;
            statVisited += visited;
            statGeometry += geometry;
            statNanos += System.nanoTime() - startNanos;
        }
    }

    /** A held section the walk cannot pass: solid and without geometry (fully enclosed). */
    private static boolean opaque(Minecraft mc, Object section, int x, int y, int z) throws Throwable {
        if ((int) getFlags.invokeExact(section) != 0) {
            return false;
        }
        LevelChunk chunk = mc.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
        if (chunk == null) {
            return true;
        }
        LevelChunkSection held = ColumnSections.peek(chunk, y);
        return held != null && !held.hasOnlyAir();
    }
}
