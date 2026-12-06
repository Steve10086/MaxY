package com.maxy.section.generation;

import java.util.List;
import java.util.Objects;

import com.maxy.section.SectionStatus;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Vanilla {@code STRUCTURE_STARTS -> STRUCTURE_REFERENCES -> NOISE -> SURFACE -> CARVERS ->
 * FEATURES} section-target pipeline.
 *
 * <p>Each step writes only the target 16x16x16 section. Structure starts/references and biome
 * samples are read from the column-eager context through {@link VanillaSectionColumnReader} and
 * {@link VanillaSectionStructureIndex}; feature placement routes writes by owning section. Feature
 * reads are strict: unavailable final state defers FEATURES with CARVERS preserved and no partial
 * writes. There is no whole-column block materialization and no column fallback.</p>
 */
public final class VanillaSectionGenerationPipeline {
    public static final SectionGenerationRadius SECTION_RADIUS = SectionGenerationRadius.NONE;
    public static final SectionGenerationRadius FEATURE_WRITE_RADIUS =
            new SectionGenerationRadius(1, 1);

    private static final List<SectionDependency> COLUMN_START_DEPENDENCIES = List.of();
    private static final List<SectionDependency> COLUMN_REFERENCE_DEPENDENCIES = List.of(
            new SectionDependency(SectionStatus.STRUCTURE_STARTS, SECTION_RADIUS));
    private static final List<SectionDependency> NOISE_DEPENDENCIES = List.of(
            new SectionDependency(SectionStatus.BIOMES, SECTION_RADIUS),
            new SectionDependency(SectionStatus.STRUCTURE_STARTS, SECTION_RADIUS));
    private static final List<SectionDependency> SURFACE_DEPENDENCIES = List.of(
            new SectionDependency(SectionStatus.NOISE, SECTION_RADIUS),
            new SectionDependency(SectionStatus.BIOMES, SECTION_RADIUS));
    private static final List<SectionDependency> CARVER_DEPENDENCIES = List.of(
            new SectionDependency(SectionStatus.SURFACE, SECTION_RADIUS),
            new SectionDependency(SectionStatus.STRUCTURE_STARTS, SECTION_RADIUS));
    private static final List<SectionDependency> FEATURE_DEPENDENCIES = List.of(
            new SectionDependency(SectionStatus.CARVERS, FEATURE_WRITE_RADIUS),
            new SectionDependency(SectionStatus.STRUCTURE_STARTS, SECTION_RADIUS));

    private static final SectionPyramid PYRAMID = new SectionPyramid(List.of(
            new SectionStep(
                    SectionStatus.STRUCTURE_STARTS,
                    COLUMN_START_DEPENDENCIES,
                    COLUMN_START_DEPENDENCIES,
                    SECTION_RADIUS,
                    VanillaSectionGenerationTasks::structureStarts),
            new SectionStep(
                    SectionStatus.STRUCTURE_REFERENCES,
                    COLUMN_REFERENCE_DEPENDENCIES,
                    COLUMN_REFERENCE_DEPENDENCIES,
                    SECTION_RADIUS,
                    VanillaSectionGenerationTasks::structureReferences),
            new SectionStep(
                    SectionStatus.NOISE,
                    NOISE_DEPENDENCIES,
                    NOISE_DEPENDENCIES,
                    SECTION_RADIUS,
                    VanillaSectionGenerationTasks::noise),
            new SectionStep(
                    SectionStatus.SURFACE,
                    SURFACE_DEPENDENCIES,
                    SURFACE_DEPENDENCIES,
                    SECTION_RADIUS,
                    VanillaSectionGenerationTasks::surface),
            new SectionStep(
                    SectionStatus.CARVERS,
                    CARVER_DEPENDENCIES,
                    CARVER_DEPENDENCIES,
                    SECTION_RADIUS,
                    VanillaSectionGenerationTasks::carvers),
            new SectionStep(
                    SectionStatus.FEATURES,
                    FEATURE_DEPENDENCIES,
                    FEATURE_DEPENDENCIES,
                    FEATURE_WRITE_RADIUS,
                    VanillaSectionGenerationTasks::features)));

    private final SectionGenerationExecutor executor = new SectionGenerationExecutor(PYRAMID);

    public static SectionPyramid pyramid() {
        return PYRAMID;
    }

    public static List<SectionStatus> stageOrder() {
        return PYRAMID.steps().stream().map(SectionStep::targetStatus).toList();
    }

    public VanillaSectionGenerationResult generate(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY) {
        return this.generate(VanillaSectionGenerationSession.create(level, chunk, sectionY));
    }

    public VanillaSectionGenerationResult generate(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator generator,
            net.minecraft.world.level.levelgen.RandomState randomState) {
        return this.generate(VanillaSectionGenerationSession.create(
                level,
                chunk,
                sectionY,
                generator,
                randomState));
    }

    public VanillaSectionGenerationResult generate(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator generator,
            net.minecraft.world.level.levelgen.RandomState randomState,
            boolean generateStructures) {
        return this.generate(VanillaSectionGenerationSession.create(
                level,
                chunk,
                sectionY,
                generator,
                randomState,
                generateStructures));
    }

    public VanillaSectionGenerationResult generate(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator generator,
            net.minecraft.world.level.levelgen.RandomState randomState,
            VanillaSectionFinalStateSource finalStateSource) {
        return this.generate(VanillaSectionGenerationSession.create(
                level,
                chunk,
                sectionY,
                generator,
                randomState,
                finalStateSource));
    }

    public VanillaSectionGenerationResult generate(
            ServerLevel level,
            ChunkAccess chunk,
            int sectionY,
            net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator generator,
            net.minecraft.world.level.levelgen.RandomState randomState,
            boolean generateStructures,
            VanillaSectionStructureIndex.ColumnStructureSource structureColumnSource) {
        return this.generate(VanillaSectionGenerationSession.create(
                level,
                chunk,
                sectionY,
                generator,
                randomState,
                generateStructures,
                structureColumnSource));
    }

    public VanillaSectionGenerationResult generate(VanillaSectionGenerationSession session) {
        Objects.requireNonNull(session, "session");
        return this.generate(session, session.status(), SectionStatus.FEATURES);
    }

    /**
     * Runs the section pipeline from an explicit status to the requested target status. The
     * scheduler uses this overload so a resumed task does not replay already-completed stages.
     */
    public VanillaSectionGenerationResult generate(
            VanillaSectionGenerationSession session,
            SectionStatus fromStatus,
            SectionStatus targetStatus) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(fromStatus, "fromStatus");
        Objects.requireNonNull(targetStatus, "targetStatus");
        if (targetStatus.isBefore(fromStatus)) {
            throw new IllegalArgumentException("Target status " + targetStatus
                    + " is before from status " + fromStatus);
        }
        if (targetStatus.isOrAfter(SectionStatus.FULL)) {
            throw new IllegalArgumentException(
                    "The section pipeline does not implement status " + targetStatus);
        }

        SectionGenerationExecutor.SectionGenerationResult result = this.executor.execute(
                session.sectionPos(),
                fromStatus,
                targetStatus,
                session.access(),
                new VanillaSectionGenerationContextFactory(session));
        if (targetStatus == SectionStatus.FEATURES
                && !session.featuresDeferred()
                && !session.featureCommitPending()
                && result.completedStatuses().contains(SectionStatus.FEATURES)) {
            session.deferredWriteBus().markCompleted(
                    net.minecraft.core.SectionPos.of(session.chunk().getPos(), session.sectionY()),
                    session.targetSection().hasOnlyAir());
        }
        return new VanillaSectionGenerationResult(session, result);
    }

    public record VanillaSectionGenerationResult(
            VanillaSectionGenerationSession session,
            SectionGenerationExecutor.SectionGenerationResult execution) {
        public LevelChunkSection section() {
            return this.session.targetSection();
        }

        public List<SectionStatus> completedStatuses() {
            if (!this.session.featuresDeferred()) {
                return this.execution.completedStatuses();
            }
            return this.execution.completedStatuses().stream()
                    .filter(status -> status != SectionStatus.FEATURES)
                    .toList();
        }

        public boolean completedTarget() {
            return this.execution.completedTarget()
                    && !this.session.structureDeferred()
                    && !this.session.featuresDeferred();
        }

        public boolean structureDeferred() {
            return this.session.structureDeferred();
        }

        public String structureDeferralReason() {
            return this.session.structureDeferralReason();
        }

        public int structureMissingDependencyCount() {
            return this.session.structureMissingDependencyCount();
        }

        public int structureWaitingColumnCount() {
            return this.session.structureWaitingColumnCount();
        }

        public int structureMissingStartCount() {
            return this.session.structureMissingStartCount();
        }

        public boolean featuresDeferred() {
            return this.session.featuresDeferred();
        }

        public String featureDeferralReason() {
            return this.session.featureDeferralReason();
        }

        public int featureMissingDependencyCount() {
            return this.session.featureMissingDependencyCount();
        }

        public List<SectionStatus> stageTrace() {
            return this.session.stageTrace();
        }

        public SectionStatus status() {
            return this.session.status();
        }

        public int targetWriteCount() {
            return this.session.targetWriteCount();
        }

        public int discardedWriteCount() {
            return this.session.discardedWriteCount();
        }

        public int structureStartCount() {
            return this.session.structureStartCount();
        }

        public int structureReferenceCount() {
            return this.session.structureReferenceCount();
        }

        public int structurePlacementCount() {
            return this.session.structurePlacementCount();
        }

        public int structureIntersectionCount() {
            return this.session.structureIntersectionCount();
        }

        public int featurePlacementCount() {
            return this.session.featurePlacementCount();
        }

        public int featureTargetWriteCount() {
            return this.session.featureTargetWriteCount();
        }

        public int featureDeferredWriteCount() {
            return this.session.featureDeferredWriteCount();
        }

        public int featureDrainedWriteCount() {
            return this.session.featureDrainedWriteCount();
        }

        public int featureBusPendingWriteCount() {
            return this.session.featureBusPendingWriteCount();
        }

        public int featureBusDeferredWriteCount() {
            return this.session.featureBusDeferredWriteCount();
        }

        public int featureBusDrainedWriteCount() {
            return this.session.featureBusDrainedWriteCount();
        }

        public int featureBusOverwrittenWriteCount() {
            return this.session.featureBusOverwrittenWriteCount();
        }

        public int featureBusLateWriteCount() {
            return this.session.featureBusLateWriteCount();
        }

        public int featureRejectedWriteCount() {
            return this.session.featureRejectedWriteCount();
        }

        public int featureDuplicateWriteCount() {
            return this.session.featureDuplicateWriteCount();
        }

        public int finalStateReadCount() {
            return this.session.finalStateReadCount();
        }

        public int baseNoiseFallbackReadCount() {
            return this.session.baseNoiseFallbackReadCount();
        }

        public java.util.Map<Long, Integer> featureDeferredWritesBySection() {
            return this.session.featureDeferredWritesBySection();
        }

        public java.util.Map<Long, Integer> featureBusPendingWritesBySection() {
            return this.session.featureBusPendingWritesBySection();
        }

        public java.util.Map<Long, Integer> featureBusLateWritesBySection() {
            return this.session.featureBusLateWritesBySection();
        }
    }
}
