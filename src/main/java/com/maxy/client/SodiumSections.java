package com.maxy.client;

import com.maxy.section.ColumnSections;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * What Sodium's section reads need from a sparse client chunk (SodiumSparseMixin). Sodium reads a section as
 * {@code chunk.getSections()[level.getSectionIndexFromSectionY(y)]}; a sparse chunk has no array, so the two calls are
 * redirected to a pair: {@link #sections} answers a one-element array and {@link #index} fills it with the section of
 * the Y asked for (the held one, or read-only air) and answers 0. Sodium also creates a render section per Y of every
 * chunk it learns of; here that is the held Ys only, and the render sections of a column are recorded to remove them.
 */
public final class SodiumSections {
    private static final class Pending {
        ChunkAccess chunk;
        final LevelChunkSection[] slot = new LevelChunkSection[1];
    }

    private static final ThreadLocal<Pending> PENDING = ThreadLocal.withInitial(Pending::new);

    /** The Ys that have a render section, by chunk column (render thread only). */
    private static final Long2ObjectOpenHashMap<IntOpenHashSet> RENDERED = new Long2ObjectOpenHashMap<>();

    private SodiumSections() {
    }

    /** Stands for {@code chunk.getSections()}. */
    public static LevelChunkSection[] sections(ChunkAccess chunk) {
        if (!ColumnSections.isSparse(chunk)) {
            return chunk.getSections();
        }
        Pending pending = PENDING.get();
        pending.chunk = chunk;
        return pending.slot;
    }

    /** Stands for {@code level.getSectionIndexFromSectionY(sectionY)}, right after {@link #sections}. */
    public static int index(Level level, int sectionY) {
        Pending pending = PENDING.get();
        ChunkAccess chunk = pending.chunk;
        if (chunk == null) {
            return level.getSectionIndexFromSectionY(sectionY);
        }
        pending.chunk = null;
        pending.slot[0] = ColumnSections.readOnlySection(chunk, level.getSectionIndexFromSectionY(sectionY));
        return 0;
    }

    // TEMP diagnostics: render sections the mixin creates/removes after a chunk was added (scheduleRebuild path), per section.
    private static final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap LATE_ADDS = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private static final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap LATE_REMOVES = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private static long lastNote;

    public static void noteLate(int x, int y, int z, boolean added) {
        long pos = net.minecraft.core.SectionPos.asLong(x, y, z);
        int count = (added ? LATE_ADDS : LATE_REMOVES).addTo(pos, 1) + 1;
        if (count == 2 || count == 4 || count == 8) {
            com.maxy.MaxYMod.LOGGER.info("SODIUMFLIP section {},{},{} render section {} #{}", x, y, z, added ? "created late" : "removed late", count);
        }
        long now = System.currentTimeMillis();
        if (now - lastNote > 10_000) {
            lastNote = now;
            com.maxy.MaxYMod.LOGGER.info("SODIUMLATE createdLate={} removedLate={}", LATE_ADDS.size(), LATE_REMOVES.size());
        }
    }

    public static void rendered(int chunkX, int chunkZ, int sectionY) {
        RENDERED.computeIfAbsent(net.minecraft.world.level.ChunkPos.asLong(chunkX, chunkZ), key -> new IntOpenHashSet()).add(sectionY);
    }

    public static void unrendered(int chunkX, int chunkZ, int sectionY) {
        long key = net.minecraft.world.level.ChunkPos.asLong(chunkX, chunkZ);
        IntOpenHashSet column = RENDERED.get(key);
        if (column != null && column.remove(sectionY) && column.isEmpty()) {
            RENDERED.remove(key);
        }
    }

    /** TEMP: Sodium's RenderSectionManager (last one that got a section) and its isSectionVisible. */
    public static volatile Object manager;
    private static java.lang.reflect.Method isVisible;

    /** TEMP: Sodium's own distances: its render distance (blocks), search distance (blocks), and vanilla's fog end. */
    public static String distances() {
        Object m = manager;
        if (m == null) {
            return "no manager";
        }
        try {
            var render = m.getClass().getDeclaredMethod("getRenderDistance");
            render.setAccessible(true);
            var search = m.getClass().getDeclaredMethod("getSearchDistance");
            search.setAccessible(true);
            var field = m.getClass().getDeclaredField("renderDistance");
            field.setAccessible(true);
            return "sodiumRenderDistanceChunks=" + field.get(m) + " renderBlocks=" + render.invoke(m) + " searchBlocks="
                    + search.invoke(m) + " fogEnd=" + com.mojang.blaze3d.systems.RenderSystem.getShaderFogEnd()
                    + " effective=" + net.minecraft.client.Minecraft.getInstance().options.getEffectiveRenderDistance();
        } catch (ReflectiveOperationException exception) {
            return "reflection failed " + exception;
        }
    }

    public static boolean visible(int x, int y, int z) {
        Object m = manager;
        if (m == null) {
            return false;
        }
        try {
            if (isVisible == null) {
                isVisible = m.getClass().getMethod("isSectionVisible", int.class, int.class, int.class);
            }
            return (Boolean) isVisible.invoke(m, x, y, z);
        } catch (ReflectiveOperationException exception) {
            return false;
        }
    }

    /** The Ys that have a render section in the column, or null if none was recorded. */
    public static int[] renderedSections(int chunkX, int chunkZ) {
        IntOpenHashSet column = RENDERED.get(net.minecraft.world.level.ChunkPos.asLong(chunkX, chunkZ));
        return column == null ? null : column.toIntArray();
    }

    private static java.lang.invoke.MethodHandle getFrame;
    private static java.lang.invoke.MethodHandle setFrame;
    private static java.lang.invoke.MethodHandle visit;
    private static java.lang.invoke.MethodHandle inView;
    private static boolean handlesFailed;

    private static boolean handles(Object section, Object visitor) {
        if (handlesFailed) {
            return false;
        }
        if (getFrame != null) {
            return true;
        }
        try {
            var lookup = java.lang.invoke.MethodHandles.lookup();
            Class<?> sectionClass = section.getClass();
            Class<?> viewportClass = Class.forName("net.caffeinemc.mods.sodium.client.render.viewport.Viewport");
            Class<?> cullerClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.occlusion.OcclusionCuller");
            Class<?> visitorClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.occlusion.OcclusionCuller$Visitor");
            var generic = java.lang.invoke.MethodType.methodType(int.class, Object.class);
            getFrame = lookup.findVirtual(sectionClass, "getLastVisibleFrame", java.lang.invoke.MethodType.methodType(int.class))
                    .asType(generic);
            setFrame = lookup.findVirtual(sectionClass, "setLastVisibleFrame",
                    java.lang.invoke.MethodType.methodType(void.class, int.class))
                    .asType(java.lang.invoke.MethodType.methodType(void.class, Object.class, int.class));
            visit = lookup.findVirtual(visitorClass, "visit", java.lang.invoke.MethodType.methodType(void.class, sectionClass))
                    .asType(java.lang.invoke.MethodType.methodType(void.class, Object.class, Object.class));
            inView = java.lang.invoke.MethodHandles.privateLookupIn(cullerClass, lookup)
                    .findStatic(cullerClass, "isSectionVisible",
                            java.lang.invoke.MethodType.methodType(boolean.class, sectionClass, viewportClass, float.class))
                    .asType(java.lang.invoke.MethodType.methodType(boolean.class, Object.class, Object.class, float.class));
            return true;
        } catch (ReflectiveOperationException | ClassCastException exception) {
            handlesFailed = true;
            com.maxy.MaxYMod.LOGGER.warn("MaxY: could not hook Sodium's visibility walk", exception);
            return false;
        }
    }

    /** After Sodium's walk: the held sections beyond the full rings that it did not reach, in the frustum and range. */
    public static void visitUnreached(it.unimi.dsi.fastutil.longs.Long2ReferenceMap<?> sections, Object visitor, Object viewport,
            float searchDistance, int frame) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.level == null || RENDERED.isEmpty() || Boolean.getBoolean("maxy.noVisitUnreached")) {
            return;
        }
        if (!Boolean.getBoolean("maxy.visitAllHeld")) {
            SparseVisibility.continueWalk(sections, RENDERED, visitor, viewport, searchDistance, frame);
            return;
        }
        net.minecraft.core.BlockPos camera = mc.gameRenderer.getMainCamera().getBlockPosition();
        int cameraX = camera.getX() >> 4;
        int cameraZ = camera.getZ() >> 4;
        int full = Math.max(mc.options.renderDistance().get(), ViewRingSettings.outer());
        try {
            for (var entry : RENDERED.long2ObjectEntrySet()) {
                long key = entry.getLongKey();
                int x = net.minecraft.world.level.ChunkPos.getX(key);
                int z = net.minecraft.world.level.ChunkPos.getZ(key);
                if (Math.max(Math.abs(x - cameraX), Math.abs(z - cameraZ)) <= full) {
                    continue;
                }
                var iterator = entry.getValue().iterator();
                while (iterator.hasNext()) {
                    int y = iterator.nextInt();
                    Object section = sections.get(net.minecraft.core.SectionPos.asLong(x, y, z));
                    if (section == null || !handles(section, visitor)) {
                        continue;
                    }
                    if ((int) getFrame.invokeExact(section) == frame) {
                        continue;
                    }
                    if (!(boolean) inView.invokeExact(section, viewport, searchDistance)) {
                        continue;
                    }
                    setFrame.invokeExact(section, frame);
                    visit.invokeExact(visitor, section);
                }
            }
        } catch (Throwable throwable) {
            handlesFailed = true;
            com.maxy.MaxYMod.LOGGER.warn("MaxY: Sodium's visibility walk hook failed", throwable);
        }
    }
}
