package com.maxy.client;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import com.maxy.MaxYMod;
import com.maxy.section.ColumnSections;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Sodium's visibility walk for sparse columns. Sodium steps from a render section to the next through the faces the section's
 * visibility data connects; a sparse column has render sections only for the sections it holds, and Sodium takes a neighbour
 * without one as fully occluding, so past the full rings the walk ends where the held sections end. This continues it by the same
 * rules from the sections the walk reached ({@link #continueWalk}), with one change: a neighbour that does not exist is read from
 * the column's surface map: below the column's surface it is solid (the walk stops), above it is open air (it passes). Nothing
 * else differs from Sodium's walk, so a hill still hides what is behind it by its sections' own visibility data.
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
    private static MethodHandle getVisibility;
    private static MethodHandle getIncoming;
    private static MethodHandle setIncoming;
    private static MethodHandle addIncoming;
    private static MethodHandle getConnections;
    /** Visibility data of open air: every face connected to every face. */
    private static long allOpen;
    private static long upDownOccluded;
    private static long northSouthOccluded;
    private static long westEastOccluded;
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
    private static long statVirtual;
    private static long statNanos;

    /** The walk's totals since the last call, as one line (dev: ClientSparseCommand). */
    public static synchronized String statistics() {
        String text = statFrames == 0 ? "walk=none" : String.format(java.util.Locale.ROOT,
                "walkFrames=%d cells/frame=%.0f visited/frame=%.0f withGeometry/frame=%.0f virtual/frame=%.0f ms/frame=%.3f",
                statFrames, statCells / (double) statFrames, statVisited / (double) statFrames, statGeometry / (double) statFrames,
                statVirtual / (double) statFrames, statNanos / 1e6 / statFrames);
        statFrames = statCells = statVisited = statGeometry = statVirtual = statNanos = 0;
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
            getVisibility = lookup.findVirtual(sectionClass, "getVisibilityData", MethodType.methodType(long.class))
                    .asType(MethodType.methodType(long.class, Object.class));
            getIncoming = lookup.findVirtual(sectionClass, "getIncomingDirections", MethodType.methodType(int.class))
                    .asType(MethodType.methodType(int.class, Object.class));
            setIncoming = lookup.findVirtual(sectionClass, "setIncomingDirections", MethodType.methodType(void.class, int.class))
                    .asType(MethodType.methodType(void.class, Object.class, int.class));
            addIncoming = lookup.findVirtual(sectionClass, "addIncomingDirections", MethodType.methodType(void.class, int.class))
                    .asType(MethodType.methodType(void.class, Object.class, int.class));
            Class<?> encoding = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.occlusion.VisibilityEncoding");
            getConnections = lookup.findStatic(encoding, "getConnections", MethodType.methodType(int.class, long.class, int.class));
            MethodHandle bit = lookup.findStatic(encoding, "bit", MethodType.methodType(int.class, int.class, int.class));
            long open = 0L;
            for (int from = 0; from < 6; from++) {
                for (int to = 0; to < 6; to++) {
                    open |= 1L << (int) bit.invokeExact(from, to);
                }
            }
            allOpen = open;
            upDownOccluded = 1L << (int) bit.invokeExact(0, 1) | 1L << (int) bit.invokeExact(1, 0);
            northSouthOccluded = 1L << (int) bit.invokeExact(2, 3) | 1L << (int) bit.invokeExact(3, 2);
            westEastOccluded = 1L << (int) bit.invokeExact(4, 5) | 1L << (int) bit.invokeExact(5, 4);
            visit = lookup.findVirtual(visitorClass, "visit", MethodType.methodType(void.class, sectionClass))
                    .asType(MethodType.methodType(void.class, Object.class, Object.class));
            boxVisible = lookup.findVirtual(viewport.getClass(), "isBoxVisible",
                    MethodType.methodType(boolean.class, int.class, int.class, int.class, float.class, float.class, float.class))
                    .asType(MethodType.methodType(boolean.class, Object.class, int.class, int.class, int.class, float.class,
                            float.class, float.class));
            return true;
        } catch (Throwable exception) {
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

    /** The server's rings are cubes: their distance counts Y, so a section far below is as sparse as one far away. */
    private static int distance(int dx, int dy, int dz) {
        return Math.max(Math.abs(dy), Math.max(Math.abs(dx), Math.abs(dz)));
    }

    /** A column's heightmaps arrived anew: read its surface again. */
    public static void forgetSurface(int chunkX, int chunkZ) {
        SURFACES.remove(ChunkPos.asLong(chunkX, chunkZ));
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
     * After Sodium's walk: continue it past the full rings, by Sodium's own rules. A section the walk reached at the edge sends
     * the walk on through the faces its visibility data connects (from the faces it was entered by, away from the camera, within
     * the angle mask), exactly as {@code OcclusionCuller.processQueue} does; the one difference is a neighbour that has no render
     * section. Sodium takes it as fully occluding; here it is solid when below its column's surface (the walk stops) and open
     * air above it (connected through all faces, a virtual cell that has no section object, its entered faces kept here). Held
     * sections the walk then reaches are visited and walked on with their own data. The queue goes layer by layer, so a cell's
     * entered faces are all known before it is processed, as in Sodium.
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
        net.minecraft.world.phys.Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        int cameraChunkX = SectionPos.blockToSectionCoord(camera.x);
        int cameraChunkY = SectionPos.blockToSectionCoord(camera.y);
        int cameraChunkZ = SectionPos.blockToSectionCoord(camera.z);
        int full = Math.max(mc.options.renderDistance().get(), ViewRingSettings.outer());
        int minSection = mc.level.getMinSection();
        int maxSection = mc.level.getMaxSection();
        LongArrayList current = new LongArrayList();
        LongArrayList next = new LongArrayList();
        Long2IntOpenHashMap virtualIncoming = new Long2IntOpenHashMap();
        virtualIncoming.defaultReturnValue(-1);
        long cells = 0;
        long visited = 0;
        long geometry = 0;
        long virtualCells = 0;
        try {
            // Layer 0: the sections Sodium's walk reached at the edge of the full rings or beyond. They are already visited; only their
            // neighbours without a render section are new.
            for (var entry : renderedColumns.long2ObjectEntrySet()) {
                long columnKey = entry.getLongKey();
                int x = ChunkPos.getX(columnKey);
                int z = ChunkPos.getZ(columnKey);
                var iterator = entry.getValue().iterator();
                while (iterator.hasNext()) {
                    int y = iterator.nextInt();
                    if (distance(x - cameraChunkX, y - cameraChunkY, z - cameraChunkZ) < full - 1) {
                        continue;
                    }
                    Object section = sections.get(SectionPos.asLong(x, y, z));
                    if (section == null || !init(section, visitor, viewport)) {
                        continue;
                    }
                    if ((int) getFrame.invokeExact(section) == frame) {
                        cells++;
                        int connections = connections(camera, cameraChunkX, cameraChunkY, cameraChunkZ, x, y, z,
                                (long) getVisibility.invokeExact(section), (int) getIncoming.invokeExact(section));
                        expand(mc, sections, frame, full, minSection, maxSection, cameraChunkX, cameraChunkY, cameraChunkZ, x, y, z, connections, true, next, virtualIncoming);
                    }
                }
            }
            while (!next.isEmpty() && cells < CELL_LIMIT) {
                LongArrayList swap = current;
                current = next;
                next = swap;
                next.clear();
                for (int i = 0; i < current.size() && cells < CELL_LIMIT; i++) {
                    long pos = current.getLong(i);
                    int x = SectionPos.x(pos);
                    int y = SectionPos.y(pos);
                    int z = SectionPos.z(pos);
                    if (!inRange(x, y, z, camera.x, camera.y, camera.z, searchDistance) || !inFrustum(viewport, x, y, z)) {
                        continue;
                    }
                    cells++;
                    Object section = sections.get(pos);
                    long visibility;
                    int incoming;
                    if (section != null) {
                        visit.invokeExact(visitor, section);
                        visited++;
                        if ((int) getFlags.invokeExact(section) != 0) {
                            geometry++;
                        }
                        visibility = (long) getVisibility.invokeExact(section);
                        incoming = (int) getIncoming.invokeExact(section);
                    } else {
                        virtualCells++;
                        visibility = allOpen;
                        incoming = virtualIncoming.get(pos);
                    }
                    int connections = connections(camera, cameraChunkX, cameraChunkY, cameraChunkZ, x, y, z, visibility, incoming);
                    expand(mc, sections, frame, full, minSection, maxSection, cameraChunkX, cameraChunkY, cameraChunkZ, x, y, z, connections, false, next, virtualIncoming);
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
            statVirtual += virtualCells;
            statNanos += System.nanoTime() - startNanos;
        }
    }

    /** The faces a cell sends the walk through: its visibility data from the faces it was entered by, in the angle mask, away from the camera. */
    private static int connections(net.minecraft.world.phys.Vec3 camera, int cameraChunkX, int cameraChunkY, int cameraChunkZ, int x, int y, int z,
            long visibility, int incoming) throws Throwable {
        double dx = Math.abs(camera.x - (x * 16 + 8));
        double dy = Math.abs(camera.y - (y * 16 + 8));
        double dz = Math.abs(camera.z - (z * 16 + 8));
        long occluded = 0L;
        if (dx > dy || dz > dy) {
            occluded |= upDownOccluded;
        }
        if (dx > dz || dy > dz) {
            occluded |= northSouthOccluded;
        }
        if (dy > dx || dz > dx) {
            occluded |= westEastOccluded;
        }
        int connections = (int) getConnections.invokeExact(visibility & ~occluded, incoming);
        int outward = 0;
        outward |= y <= cameraChunkY ? 1 : 0;
        outward |= y >= cameraChunkY ? 2 : 0;
        outward |= z <= cameraChunkZ ? 4 : 0;
        outward |= z >= cameraChunkZ ? 8 : 0;
        outward |= x <= cameraChunkX ? 16 : 0;
        outward |= x >= cameraChunkX ? 32 : 0;
        return connections & outward;
    }

    /**
     * Sends the walk from a cell through its connected faces. A neighbour with a render section is entered the way Sodium's
     * {@code visitNode} does (a seed's held neighbours were Sodium's own to enter); one without is entered as open air above its
     * column's surface and not at all below it.
     */
    private static void expand(Minecraft mc, Long2ReferenceMap<?> sections, int frame, int full, int minSection, int maxSection, int cameraChunkX, int cameraChunkY, int cameraChunkZ,
            int x, int y, int z, int connections, boolean seed, LongArrayList next, Long2IntOpenHashMap virtualIncoming) throws Throwable {
        for (int face = 0; face < 6; face++) {
            if ((connections & (1 << face)) == 0) {
                continue;
            }
            int nx = x + DIRECTIONS[face][0];
            int ny = y + DIRECTIONS[face][1];
            int nz = z + DIRECTIONS[face][2];
            if (ny < minSection || ny >= maxSection) {
                continue;
            }
            int entered = 1 << (face ^ 1);
            long npos = SectionPos.asLong(nx, ny, nz);
            Object neighbour = sections.get(npos);
            if (neighbour != null) {
                if (!seed) {
                    if ((int) getFrame.invokeExact(neighbour) != frame) {
                        setFrame.invokeExact(neighbour, frame);
                        setIncoming.invokeExact(neighbour, 0);
                        next.add(npos);
                    }
                    addIncoming.invokeExact(neighbour, entered);
                }
                continue;
            }
            if (distance(nx - cameraChunkX, ny - cameraChunkY, nz - cameraChunkZ) < full) {
                continue;
            }
            Surface surface = surface(mc, nx, nz);
            if (surface == null || ny * 16 + 15 < surface.min()) {
                continue;
            }
            int known = virtualIncoming.get(npos);
            if (known < 0) {
                next.add(npos);
                known = 0;
            }
            virtualIncoming.put(npos, known | entered);
        }
    }
}
