package com.maxy.section;

import javax.annotation.Nullable;

import com.maxy.section.store.SectionStorage;
import com.maxy.section.store.SectionData;
import com.maxy.mixin.ChunkAccessAccessor;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.ShortList;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.SectionPos;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Where a chunk column keeps its sections. A chunk of a server level with a MaxY runtime is <em>sparse</em>: it has
 * no per-height array at all, its sections sit in a {@link SectionTable} keyed by section Y (and its post-processing
 * lists in a map keyed the same way). Whatever the dimension's height and wherever the players are in it, the chunk
 * holds exactly the sections that exist. Every other chunk (the client's, a level without a runtime) is vanilla's
 * dense array, and the calls here answer for both, so a caller never needs to know which it has.
 *
 * <p>Section indexes are the vanilla ones everywhere ({@code Y - minSection}); for a sparse chunk an index is only a
 * name for a Y, never a position in an array.</p>
 */
public final class ColumnSections {
    /** A chunk that may be sparse. Implemented by ChunkAccessMixin. */
    public interface Host {
        /** The section table of a sparse chunk; null for a dense one. */
        @Nullable
        SectionTable maxy$table();

        /** The post-processing lists of a sparse chunk by section Y, created on first use; null for a dense chunk. */
        @Nullable
        Int2ObjectOpenHashMap<ShortList> maxy$postProcessing();

        /** The height accessor the chunk was built with (its level), for the biome registry of a new section. */
        LevelHeightAccessor maxy$heightAccessor();
    }

    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("maxy.sparseSections", "true"));

    private ColumnSections() {
    }

    /**
     * Whether a chunk built for {@code accessor} is sparse: a server level with a MaxY runtime, or a client level of
     * one of MaxY's dimension types (or a chunk of either).
     */
    public static boolean sparseFor(LevelHeightAccessor accessor) {
        net.minecraft.world.level.Level level = accessor instanceof net.minecraft.world.level.Level own ? own
                : accessor instanceof LevelChunk chunk ? chunk.getLevel() : null;
        if (!ENABLED || level == null || !com.maxy.Config.p3Enabled()) {
            return false;
        }
        if (level instanceof ServerLevel server) {
            return SectionRuntime.get(server) != null;
        }
        return level.isClientSide && isMaxYDimensionType(level);
    }

    /**
     * Whether a client level is of a MaxY dimension type (the namespace of the type's id; the client has no runtime).
     * A vanilla server's levels stay dense: their chunk packets carry every section.
     */
    private static boolean isMaxYDimensionType(net.minecraft.world.level.Level level) {
        return level.dimensionTypeRegistration().unwrapKey()
                .map(key -> com.maxy.MaxYMod.MODID.equals(key.location().getNamespace())).orElse(false);
    }

    /** The chunk that owns the sections: an ImposterProtoChunk answers from the chunk it wraps. */
    public static ChunkAccess owner(ChunkAccess chunk) {
        return chunk instanceof ImposterProtoChunk imposter ? imposter.getWrapped() : chunk;
    }

    public static boolean isSparse(ChunkAccess chunk) {
        return owner(chunk) instanceof Host host && host.maxy$table() != null;
    }

    @Nullable
    public static SectionTable table(ChunkAccess chunk) {
        return owner(chunk) instanceof Host host ? host.maxy$table() : null;
    }

    /**
     * Puts a column's saved sections over a freshly generated sparse chunk (a far-view generator's): what was built or
     * dug there is in them, the rest of the column is not saved and stays as generated.
     */
    private static final java.util.function.Predicate<BlockState> MAY_EMIT_LIGHT =
            state -> state.hasDynamicLightEmission()
                    || state.getLightEmission(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO) != 0;

    public static void restoreSaved(ChunkAccess chunk, SectionStorage storage) {
        SectionTable table = table(chunk);
        if (table == null) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        for (SectionStorage.RestoredSection restored
                : storage.loadColumnSections(pos.x, pos.z, chunk.getMinSection(), chunk.getMaxSection())) {
            table.put(restored.sectionY(), restored.section());
        }
    }

    private static boolean inRange(ChunkAccess chunk, int sectionY) {
        return sectionY >= chunk.getMinSection() && sectionY < chunk.getMaxSection();
    }

    /**
     * The section at {@code sectionY} if the chunk holds one, else null: never allocates. A read that finds none
     * answers as air (or from the biome source), exactly as an unloaded section does.
     */
    @Nullable
    public static LevelChunkSection peek(ChunkAccess chunk, int sectionY) {
        chunk = owner(chunk);
        if (!inRange(chunk, sectionY)) {
            return null;
        }
        SectionTable table = ((Host) chunk).maxy$table();
        if (table != null) {
            return table.get(sectionY);
        }
        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray()[chunk.getSectionIndexFromSectionY(sectionY)];
    }

    /** The section at {@code sectionY}, created empty first if a sparse chunk holds none (a write is about to land). */
    public static LevelChunkSection require(ChunkAccess chunk, int sectionY) {
        chunk = owner(chunk);
        if (!inRange(chunk, sectionY)) {
            throw new IndexOutOfBoundsException("Section " + sectionY + " outside [" + chunk.getMinSection() + ", " + chunk.getMaxSection() + ")");
        }
        SectionTable table = ((Host) chunk).maxy$table();
        if (table != null) {
            ChunkAccess owner = chunk;
            return table.getOrCreate(sectionY, y -> newSection(owner));
        }
        return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray()[chunk.getSectionIndexFromSectionY(sectionY)];
    }

    /** Puts {@code section} at {@code sectionY}, replacing whatever the chunk held there. */
    public static void install(ChunkAccess chunk, int sectionY, LevelChunkSection section) {
        chunk = owner(chunk);
        if (!inRange(chunk, sectionY)) {
            throw new IndexOutOfBoundsException("Section " + sectionY + " outside [" + chunk.getMinSection() + ", " + chunk.getMaxSection() + ")");
        }
        SectionTable table = ((Host) chunk).maxy$table();
        if (table != null) {
            table.put(sectionY, section);
        } else {
            ((ChunkAccessAccessor) chunk).maxy$getSectionsArray()[chunk.getSectionIndexFromSectionY(sectionY)] = section;
        }
    }

    /**
     * Drops the section at {@code sectionY}: a sparse chunk then holds none there, a dense one gets an empty
     * placeholder (its array cannot have holes).
     */
    public static void release(ChunkAccess chunk, int sectionY) {
        chunk = owner(chunk);
        if (!inRange(chunk, sectionY)) {
            return;
        }
        SectionTable table = ((Host) chunk).maxy$table();
        if (table != null) {
            table.remove(sectionY);
        } else {
            ((ChunkAccessAccessor) chunk).maxy$getSectionsArray()[chunk.getSectionIndexFromSectionY(sectionY)] = newSection(chunk);
        }
    }

    /** Visits the sections the chunk holds from the lowest Y up (a dense chunk: all of them). */
    public static void forEach(ChunkAccess chunk, SectionTable.SectionConsumer consumer) {
        chunk = owner(chunk);
        SectionTable table = ((Host) chunk).maxy$table();
        if (table != null) {
            table.forEach(consumer);
            return;
        }
        LevelChunkSection[] sections = ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        for (int index = 0; index < sections.length; index++) {
            if (sections[index] != null) {
                consumer.accept(chunk.getSectionYFromSectionIndex(index), sections[index]);
            }
        }
    }

    /**
     * A full-height array of the chunk's sections for a vanilla consumer that wants one (a PROTOCHUNK save, the
     * packet path with section sync off): the sections it holds, a transient empty section for every other index.
     * Built per call and never kept; the chunk itself stays sparse. The empty sections are one shared instance:
     * never write into the result.
     */
    public static LevelChunkSection[] denseSnapshot(ChunkAccess chunk) {
        chunk = owner(chunk);
        if (((Host) chunk).maxy$table() == null) {
            return ((ChunkAccessAccessor) chunk).maxy$getSectionsArray();
        }
        LevelChunkSection[] dense = new LevelChunkSection[chunk.getMaxSection() - chunk.getMinSection()];
        int minSection = chunk.getMinSection();
        ((Host) chunk).maxy$table().forEach((y, section) -> dense[y - minSection] = section);
        // One empty section stands for every index the chunk holds none at: these consumers only read it.
        LevelChunkSection empty = newSection(chunk);
        for (int index = 0; index < dense.length; index++) {
            if (dense[index] == null) {
                dense[index] = empty;
            }
        }
        return dense;
    }

    /**
     * The block Y of the bottom of a sparse chunk's lowest non-air section and of the top (exclusive) of its highest,
     * as {@code {min, max}}; a chunk with none answers its bottom section. Null for a dense chunk. Walks only the held
     * sections and allocates nothing that grows with the dimension's height.
     */
    @Nullable
    public static int[] nonAirRange(ChunkAccess chunk) {
        SectionTable table = table(chunk);
        return table == null ? null : nonAirRange(chunk, table);
    }

    /** {@link #nonAirRange(ChunkAccess)} over the given sections of the chunk. */
    public static int[] nonAirRange(ChunkAccess chunk, SectionTable table) {
        int[] sectionYs = {Integer.MAX_VALUE, Integer.MIN_VALUE};
        table.forEach((y, section) -> {
            if (!section.hasOnlyAir()) {
                sectionYs[0] = Math.min(sectionYs[0], y);
                sectionYs[1] = y;
            }
        });
        if (sectionYs[1] == Integer.MIN_VALUE) {
            return new int[] {chunk.getMinBuildHeight(), chunk.getMinBuildHeight() + 16};
        }
        return new int[] {sectionYs[0] * 16, sectionYs[1] * 16 + 16};
    }

    /** The light sources of one section of a sparse chunk; the test per block is the same as vanilla's. */
    public static void lightSources(ChunkAccess chunk, int sectionY, LevelChunkSection section,
            java.util.function.BiConsumer<BlockPos, BlockState> consumer) {
        if (section.hasOnlyAir() || !section.maybeHas(MAY_EMIT_LIGHT)) {
            return;
        }

        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int minX = chunk.getPos().getMinBlockX();
        int minY = SectionPos.sectionToBlockCoord(sectionY);
        int minZ = chunk.getPos().getMinBlockZ();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState state = section.getBlockState(x, y, z);
                    pos.set(minX + x, minY + y, minZ + z);
                    if ((state.hasDynamicLightEmission()
                            || state.getLightEmission(net.minecraft.world.level.EmptyBlockGetter.INSTANCE,
                                    BlockPos.ZERO) != 0)
                            && state.getLightEmission(chunk, pos) != 0) {
                        consumer.accept(pos, state);
                    }
                }
            }
        }
    }

    /**
     * The light sections that can hold data for a sparse chunk (the light packet asks only for these), or null for a
     * dense chunk: the ones around each held section, and the two ends of the column (the bottom sky layer, the open
     * sky above the top).
     */
    @Nullable
    public static java.util.BitSet lightCandidates(ChunkAccess chunk, net.minecraft.world.level.lighting.LevelLightEngine engine) {
        SectionTable table = table(chunk);
        if (table == null) {
            return null;
        }
        int count = engine.getLightSectionCount();
        int minLight = engine.getMinLightSection();
        java.util.BitSet candidates = new java.util.BitSet(count);
        candidates.set(0);
        candidates.set(count - 1);
        for (int sectionY : table.ys()) {
            int index = sectionY - minLight;
            for (int near = Math.max(0, index - 1); near <= Math.min(count - 1, index + 1); near++) {
                candidates.set(near);
            }
        }
        return candidates;
    }

    /** A full-height post-processing array for a vanilla consumer (a PROTOCHUNK save); the lists are the chunk's own. */
    public static ShortList[] denseSnapshotPostProcessing(ChunkAccess chunk) {
        chunk = owner(chunk);
        Int2ObjectOpenHashMap<ShortList> map = ((Host) chunk).maxy$postProcessing();
        if (map == null) {
            return chunk.getPostProcessing();
        }
        ShortList[] dense = new ShortList[chunk.getMaxSection() - chunk.getMinSection()];
        int minSection = chunk.getMinSection();
        synchronized (map) {
            map.forEach((y, list) -> dense[y - minSection] = list);
        }
        return dense;
    }

    /**
     * The section at a vanilla index for a caller that only reads it. A sparse chunk that holds none there answers
     * the shared air section, so nothing is allocated. Never write into the result.
     */
    public static LevelChunkSection readOnlySection(ChunkAccess chunk, int index) {
        ChunkAccess owner = owner(chunk);
        if (((Host) owner).maxy$table() == null) {
            return chunk.getSection(index);
        }
        LevelChunkSection held = peek(owner, owner.getSectionYFromSectionIndex(index));
        if (held != null) {
            return held;
        }
        if (sharedAir == null) {
            sharedAir = newSection(owner);
        }
        return sharedAir;
    }

    /**
     * The section at {@code sectionY} for a caller that only reads it: a sparse chunk's held section or null, a dense
     * chunk's own {@code getSection} (an overriding chunk, such as a generation facade, answers as it likes).
     */
    @Nullable
    public static LevelChunkSection read(ChunkAccess chunk, int sectionY) {
        if (isSparse(chunk)) {
            return peek(chunk, sectionY);
        }
        if (sectionY < chunk.getMinSection() || sectionY >= chunk.getMaxSection()) {
            return null;
        }
        return chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY));
    }

    /** Read-only air for readOnlySection; created once, never stored in a chunk. */
    private static LevelChunkSection sharedAir;

    /** Whether the chunk has any post-processing mark waiting. */
    public static boolean hasPostProcessing(ChunkAccess chunk) {
        chunk = owner(chunk);
        Int2ObjectOpenHashMap<ShortList> map = ((Host) chunk).maxy$postProcessing();
        if (map != null) {
            synchronized (map) {
                for (ShortList list : map.values()) {
                    if (!list.isEmpty()) {
                        return true;
                    }
                }
            }
            return false;
        }
        for (ShortList list : chunk.getPostProcessing()) {
            if (list != null && !list.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** Drops the post-processing marks of section {@code sectionY}. */
    public static void clearPostProcessing(ChunkAccess chunk, int sectionY) {
        chunk = owner(chunk);
        Int2ObjectOpenHashMap<ShortList> map = ((Host) chunk).maxy$postProcessing();
        if (map != null) {
            synchronized (map) {
                map.remove(sectionY);
            }
        } else {
            chunk.getPostProcessing()[chunk.getSectionIndexFromSectionY(sectionY)] = null;
        }
    }

    /** A new empty section whose biomes are the registry's (plains until something fills them). */
    public static LevelChunkSection newSection(ChunkAccess chunk) {
        net.minecraft.core.RegistryAccess access;
        if (chunk instanceof LevelChunk levelChunk) {
            access = levelChunk.getLevel().registryAccess();
        } else if (chunk instanceof Host host && host.maxy$heightAccessor() instanceof ServerLevel level) {
            access = level.registryAccess();
        } else if (chunk instanceof Host host && host.maxy$heightAccessor() instanceof LevelChunk wrapped) {
            access = wrapped.getLevel().registryAccess();
        } else {
            throw new IllegalStateException("No biome registry for the section of " + chunk.getPos());
        }
        return new LevelChunkSection(access.registryOrThrow(Registries.BIOME));
    }
}
