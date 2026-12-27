package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import javax.annotation.Nullable;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * Immutable snapshot of the column-eager structure starts and references for one column.
 *
 * <p>P3.3 reads this index in {@code STRUCTURE_STARTS} / {@code STRUCTURE_REFERENCES} and in the
 * feature stage. This class never generates structures and never materializes neighbour chunks.
 * Starts referenced by the supplied column but originating in a neighbour column are resolved
 * from column-scoped structure data. A start that is present in the supplied column is referenced
 * by its own chunk so section-scoped feature placement can find it even when the caller only has a
 * detached prototype column.</p>
 *
 * <p>In-radius references are explicitly accounted for. A referenced chunk whose column source has
 * no data is tracked as {@link #waitingColumns()}; an available chunk without a valid start that
 * intersects the target column is tracked as {@link #missingStartColumns()}. Both prevent
 * {@link #resolutionComplete()}. Missing starts defer instead of being silently skipped because a
 * referenced structure that is not applied would place an incomplete structure. Out-of-radius
 * references are preserved for vanilla compatibility but are never treated as waitable
 * dependencies. Resolution never loads or generates a neighbour chunk.</p>
 */
public final class VanillaSectionStructureIndex {
    public static final int STRUCTURE_REFERENCE_RADIUS = ChunkPyramid.GENERATION_PYRAMID
            .getStepTo(ChunkStatus.STRUCTURE_REFERENCES)
            .getAccumulatedRadiusOf(ChunkStatus.STRUCTURE_STARTS);

    private static final long NO_STRUCTURE_IN_REGION = Long.MIN_VALUE;
    private static final int REGION_CACHE_CAPACITY = 65_536;
    private static final Map<net.minecraft.world.level.chunk.ChunkGeneratorStructureState,
            Map<net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement,
                    java.util.concurrent.ConcurrentHashMap<Long, Long>>> REGION_CACHE =
            Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * False when no structure set can place a start within the structure-reference radius of the column. The placement
     * checks are deterministic and load nothing; a true answer only means a start is possible. Random-spread sets are asked
     * once per spacing-sized region (its one potential chunk) and cached across columns sharing the same region, avoiding
     * repeated LegacyRandomSource / ChunkPos allocations across adjacent columns.
     */
    public static boolean mayHaveStarts(net.minecraft.world.level.chunk.ChunkGeneratorStructureState state, ChunkPos columnPos) {
        int radius = STRUCTURE_REFERENCE_RADIUS;
        Map<net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement,
                java.util.concurrent.ConcurrentHashMap<Long, Long>> byPlacement = null;
        for (net.minecraft.core.Holder<net.minecraft.world.level.levelgen.structure.StructureSet> set : state.possibleStructureSets()) {
            net.minecraft.world.level.levelgen.structure.placement.StructurePlacement placement = set.value().placement();
            if (placement instanceof net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement spread) {
                if (byPlacement == null) {
                    byPlacement = REGION_CACHE.computeIfAbsent(state, ignored -> new java.util.concurrent.ConcurrentHashMap<>());
                }
                java.util.concurrent.ConcurrentHashMap<Long, Long> regionMap =
                        byPlacement.computeIfAbsent(spread, ignored -> new java.util.concurrent.ConcurrentHashMap<>());
                int spacing = spread.spacing();
                int minRx = Math.floorDiv(columnPos.x - radius, spacing);
                int maxRx = Math.floorDiv(columnPos.x + radius, spacing);
                int minRz = Math.floorDiv(columnPos.z - radius, spacing);
                int maxRz = Math.floorDiv(columnPos.z + radius, spacing);
                for (int regionX = minRx; regionX <= maxRx; regionX++) {
                    for (int regionZ = minRz; regionZ <= maxRz; regionZ++) {
                        long regionKey = ChunkPos.asLong(regionX, regionZ);
                        Long cached = regionMap.get(regionKey);
                        long packed;
                        if (cached != null) {
                            packed = cached;
                        } else {
                            ChunkPos potential = spread.getPotentialStructureChunk(state.getLevelSeed(), regionX * spacing, regionZ * spacing);
                            packed = placement.isStructureChunk(state, potential.x, potential.z)
                                    ? potential.toLong()
                                    : NO_STRUCTURE_IN_REGION;
                            if (regionMap.size() >= REGION_CACHE_CAPACITY) {
                                regionMap.clear();
                            }
                            regionMap.put(regionKey, packed);
                        }
                        if (packed != NO_STRUCTURE_IN_REGION
                                && Math.abs(ChunkPos.getX(packed) - columnPos.x) <= radius
                                && Math.abs(ChunkPos.getZ(packed) - columnPos.z) <= radius) {
                            return true;
                        }
                    }
                }
                continue;
            }
            if (mayHaveStartsInBox(state, placement, columnPos, radius)) {
                return true;
            }
        }
        return false;
    }

    /** The same answer chunk by chunk (the reference the region version is tested against). */
    public static boolean mayHaveStartsBruteForce(net.minecraft.world.level.chunk.ChunkGeneratorStructureState state, ChunkPos columnPos) {
        for (net.minecraft.core.Holder<net.minecraft.world.level.levelgen.structure.StructureSet> set : state.possibleStructureSets()) {
            if (mayHaveStartsInBox(state, set.value().placement(), columnPos, STRUCTURE_REFERENCE_RADIUS)) {
                return true;
            }
        }
        return false;
    }

    private static boolean mayHaveStartsInBox(net.minecraft.world.level.chunk.ChunkGeneratorStructureState state,
            net.minecraft.world.level.levelgen.structure.placement.StructurePlacement placement, ChunkPos columnPos, int radius) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (placement.isStructureChunk(state, columnPos.x + dx, columnPos.z + dz)) {
                    return true;
                }
            }
        }
        return false;
    }


    private final Map<Structure, List<StructureStart>> startsByStructure;
    private final Map<Structure, LongSet> referencesByStructure;
    private final int startCount;
    private final int referenceCount;
    private final int resolvedReferenceCount;
    private final List<ChunkPos> waitingColumns;
    private final List<ChunkPos> missingStartColumns;

    @FunctionalInterface
    public interface ColumnStructureSource {
        @Nullable
        ColumnStructureData columnAt(ChunkPos chunkPos);

        static ColumnStructureSource none() {
            return chunkPos -> null;
        }
    }

    public record ColumnStructureData(
            Map<Structure, StructureStart> starts,
            Map<Structure, LongSet> references) {
        public ColumnStructureData {
            starts = Collections.unmodifiableMap(new LinkedHashMap<>(starts));
            Map<Structure, LongSet> copiedReferences = new LinkedHashMap<>();
            references.forEach((structure, set) -> copiedReferences.put(structure, new LongOpenHashSet(set)));
            references = Collections.unmodifiableMap(copiedReferences);
        }

        public static ColumnStructureData from(ChunkAccess chunk) {
            Objects.requireNonNull(chunk, "chunk");
            return new ColumnStructureData(chunk.getAllStarts(), chunk.getAllReferences());
        }
    }

    private VanillaSectionStructureIndex(
            Map<Structure, List<StructureStart>> startsByStructure,
            Map<Structure, LongSet> referencesByStructure,
            int startCount,
            int referenceCount,
            int resolvedReferenceCount,
            List<ChunkPos> waitingColumns,
            List<ChunkPos> missingStartColumns) {
        this.startsByStructure = startsByStructure;
        this.referencesByStructure = referencesByStructure;
        this.startCount = startCount;
        this.referenceCount = referenceCount;
        this.resolvedReferenceCount = resolvedReferenceCount;
        this.waitingColumns = waitingColumns;
        this.missingStartColumns = missingStartColumns;
    }

    public static VanillaSectionStructureIndex from(ChunkAccess chunk) {
        return from(chunk, ColumnStructureSource.none());
    }

    public static VanillaSectionStructureIndex from(
            ChunkAccess chunk,
            ColumnStructureSource neighbourSource) {
        Objects.requireNonNull(chunk, "chunk");
        return from(chunk.getPos(), chunk.getAllStarts(), chunk.getAllReferences(), neighbourSource);
    }

    /**
     * For a column that is not loaded (a fresh session's blank chunk carries no structures): its
     * own starts and references come from {@code source} too, which brings the column to
     * STRUCTURE_REFERENCES; until then the index waits for it.
     */
    public static VanillaSectionStructureIndex fromColumn(ChunkPos target, ColumnStructureSource source) {
        Objects.requireNonNull(target, "target");
        ColumnStructureData own = source.columnAt(target);
        if (own == null) {
            return new VanillaSectionStructureIndex(Map.of(), Map.of(), 0, 0, 0, List.of(target), List.of());
        }
        return from(target, own.starts(), own.references(), source);
    }

    private static VanillaSectionStructureIndex from(
            ChunkPos targetPos,
            Map<Structure, StructureStart> ownStarts,
            Map<Structure, LongSet> ownReferences,
            ColumnStructureSource neighbourSource) {
        Objects.requireNonNull(neighbourSource, "neighbourSource");
        Map<Structure, LinkedHashMap<Long, StructureStart>> starts = new LinkedHashMap<>();
        for (Map.Entry<Structure, StructureStart> entry : ownStarts.entrySet()) {
            addStart(starts, entry.getKey(), entry.getValue());
        }

        Map<Structure, LongSet> references = new LinkedHashMap<>();
        for (Map.Entry<Structure, LongSet> entry : ownReferences.entrySet()) {
            references.put(entry.getKey(), new LongOpenHashSet(entry.getValue()));
        }

        long ownChunk = targetPos.toLong();
        for (Structure structure : starts.keySet()) {
            references.computeIfAbsent(structure, key -> new LongOpenHashSet()).add(ownChunk);
        }

        int resolvedReferenceCount = 0;
        Set<Long> waitingColumns = new LinkedHashSet<>();
        Set<Long> missingStartColumns = new LinkedHashSet<>();
        for (Map.Entry<Structure, LongSet> entry : references.entrySet()) {
            Structure structure = entry.getKey();
            long[] referencedChunks = entry.getValue().toLongArray();
            Arrays.sort(referencedChunks);
            for (long reference : referencedChunks) {
                ChunkPos referencedPos = new ChunkPos(reference);
                if (referencedPos.equals(targetPos)
                        || Math.abs(referencedPos.x - targetPos.x) > STRUCTURE_REFERENCE_RADIUS
                        || Math.abs(referencedPos.z - targetPos.z) > STRUCTURE_REFERENCE_RADIUS) {
                    continue;
                }

                ColumnStructureData neighbour = neighbourSource.columnAt(referencedPos);
                if (neighbour == null) {
                    waitingColumns.add(reference);
                    continue;
                }

                StructureStart start = neighbour.starts().get(structure);
                if (start == null
                        || !start.isValid()
                        || !start.getChunkPos().equals(referencedPos)
                        || !start.getBoundingBox().intersects(
                                targetPos.getMinBlockX(),
                                targetPos.getMinBlockZ(),
                                targetPos.getMaxBlockX(),
                                targetPos.getMaxBlockZ())) {
                    missingStartColumns.add(reference);
                    continue;
                }

                addStart(starts, structure, start);
                resolvedReferenceCount++;
            }
        }

        Map<Structure, List<StructureStart>> immutableStarts = new LinkedHashMap<>();
        int startCount = 0;
        for (Map.Entry<Structure, LinkedHashMap<Long, StructureStart>> entry : starts.entrySet()) {
            List<StructureStart> list = List.copyOf(entry.getValue().values());
            immutableStarts.put(entry.getKey(), list);
            startCount += list.size();
        }

        int referenceCount = references.values().stream().mapToInt(LongSet::size).sum();
        return new VanillaSectionStructureIndex(
                Collections.unmodifiableMap(immutableStarts),
                Collections.unmodifiableMap(references),
                startCount,
                referenceCount,
                resolvedReferenceCount,
                toChunkPositions(waitingColumns),
                toChunkPositions(missingStartColumns));
    }

    private static List<ChunkPos> toChunkPositions(Set<Long> positions) {
        List<ChunkPos> result = new ArrayList<>(positions.size());
        for (long position : positions) {
            result.add(new ChunkPos(position));
        }
        return List.copyOf(result);
    }

    private static void addStart(
            Map<Structure, LinkedHashMap<Long, StructureStart>> starts,
            Structure structure,
            @Nullable StructureStart start) {
        if (start == null || !start.isValid()) {
            return;
        }

        starts.computeIfAbsent(structure, key -> new LinkedHashMap<>())
                .putIfAbsent(start.getChunkPos().toLong(), start);
    }

    public int startCount() {
        return this.startCount;
    }

    public int referenceCount() {
        return this.referenceCount;
    }

    /**
     * Number of in-radius neighbour references that resolved to a valid intersecting start.
     * Out-of-radius and own-column references are not counted here.
     */
    public int resolvedReferenceCount() {
        return this.resolvedReferenceCount;
    }

    /**
     * In-radius referenced columns for which the column source currently has no structure data.
     * These are waitable dependencies; none of them is loaded or generated by this index.
     */
    public List<ChunkPos> waitingColumns() {
        return this.waitingColumns;
    }

    public int waitingColumnCount() {
        return this.waitingColumns.size();
    }

    /**
     * In-radius referenced columns that are available but have no valid start intersecting the
     * target column. These are reported separately from waiting columns and also defer resolution.
     */
    public List<ChunkPos> missingStartColumns() {
        return this.missingStartColumns;
    }

    public int missingStartCount() {
        return this.missingStartColumns.size();
    }

    public int missingDependencyCount() {
        return this.waitingColumns.size() + this.missingStartColumns.size();
    }

    /**
     * True when every in-radius reference resolved to a valid intersecting start. Out-of-radius
     * references do not affect completeness.
     */
    public boolean resolutionComplete() {
        return this.waitingColumns.isEmpty() && this.missingStartColumns.isEmpty();
    }

    public String deferralReason() {
        if (resolutionComplete()) {
            return "structure references are fully resolved";
        }

        StringBuilder reason = new StringBuilder("Cannot run STRUCTURE_REFERENCES: ");
        if (!this.waitingColumns.isEmpty()) {
            reason.append("waiting for structure data in ")
                    .append(this.waitingColumns.size())
                    .append(" referenced neighbour column(s)");
        }
        if (!this.missingStartColumns.isEmpty()) {
            if (!this.waitingColumns.isEmpty()) {
                reason.append(" and ");
            }
            reason.append("missing a valid intersecting structure start in ")
                    .append(this.missingStartColumns.size())
                    .append(" referenced column(s)");
        }
        return reason.toString();
    }

    public Set<Structure> structures() {
        return this.startsByStructure.keySet();
    }

    public List<StructureStart> startsForStructure(Structure structure) {
        return this.startsByStructure.getOrDefault(structure, List.of());
    }

    public LongSet referencesForStructure(Structure structure) {
        return this.referencesByStructure.getOrDefault(structure, LongSet.of());
    }

    public boolean isEmpty() {
        return this.startsByStructure.isEmpty();
    }
}
