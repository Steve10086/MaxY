package com.maxy.section.generation;

import java.util.concurrent.CompletableFuture;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

public final class VanillaSectionGenerationTasks {
    private VanillaSectionGenerationTasks() {
    }

    public static CompletableFuture<SectionAccess> structureStarts(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.STRUCTURE_STARTS);
        session.structureIndex();
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> structureReferences(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.STRUCTURE_REFERENCES);
        VanillaSectionStructureIndex structures = session.structureIndex();
        if (!structures.resolutionComplete()) {
            session.deferStructures(structures);
            throw new SectionGenerationDeferralException(
                    SectionStatus.STRUCTURE_REFERENCES,
                    structures.deferralReason(),
                    structures.missingDependencyCount());
        }
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> noise(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.NOISE);
        if (session.knownEmpty()) {
            // Air before and nothing waits to be written into it: only the biomes are filled.
            session.deferredWriteBus().recordEmptySkip();
            session.fillTargetSectionBiomes();
            return CompletableFuture.completedFuture(session.access());
        }
        if (session.generatorKind() == VanillaSectionGeneratorKind.NOISE) {
            // Start the column's feature plan now: it is ready when the column's sections decorate.
            VanillaSectionFeatureDecoration.requestPlan(session);
        }
        session.fillTargetSectionBiomes();
        switch (session.generatorKind()) {
            case NOISE -> {
                if (session.hasNoiseCoverage() && !session.fillNoiseFromColumnBlocks()) {
                    NoiseSectionTargetChunkAccess target = session.prepareNoiseTargetChunk();
                    session.stageInvoker().fillFromNoise(target).join();
                }
            }
            case FLAT -> session.fillFlatSection();
            case DEBUG, UNSUPPORTED -> {
                // DebugLevelSource has no noise stage; unsupported generators never reach here.
            }
        }
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> surface(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.SURFACE);
        if (session.generatorKind() == VanillaSectionGeneratorKind.NOISE
                && session.hasNoiseCoverage()
                && !session.knownEmpty()) {
            // With the raw NOISE profile every noise-covered section runs the surface rules, as
            // vanilla does for the whole column: deepslate (absolute 0..8), bedrock_floor,
            // badlands bands and sea floors far below the column's surface are all surface-rule
            // output. The old "intersects the surface" gate is only a fallback for metadata
            // without a profile, where out-of-section reads are air and would repaint every
            // section top.
            ColumnNoiseProfile profile = session.surfaceNoiseProfile();
            if (profile != null || session.surfaceIntersectsTargetSection()) {
                int before = session.targetWriteCount();
                session.stageInvoker().buildSurface(session.targetChunk(), profile);
                session.recordSurfaceWrites(session.targetWriteCount() - before);
            }
        }
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> carvers(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.CARVERS);
        if (session.generatorKind() == VanillaSectionGeneratorKind.NOISE
                && session.hasNoiseCoverage()
                && !session.knownEmpty()) {
            VanillaSectionTargetChunkAccess target = session.prepareCarverTarget();
            session.stageInvoker().applyCarvers(target);
        }
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> features(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.FEATURES);
        if (session.generatorKind() == VanillaSectionGeneratorKind.DEBUG) {
            session.stageInvoker().applyBiomeDecoration(session.targetChunk());
            return CompletableFuture.completedFuture(session.access());
        }
        if (session.knownEmpty()
                || session.generatorKind() == VanillaSectionGeneratorKind.NOISE && !session.hasNoiseCoverage()) {
            return CompletableFuture.completedFuture(session.access());
        }
        // Every section decorates itself from the column's feature plan (ColumnFeaturePlan), placing
        // the candidates it owns; no section places another section's candidates.
        VanillaSectionStructureIndex structures = session.placementStructureIndex();
        if (!structures.resolutionComplete()) {
            // A fresh session's column has not reached STRUCTURE_REFERENCES yet (requested).
            session.deferFeatures(VanillaSectionFeatureDependencyException.forDependencies(
                    structures.deferralReason(),
                    java.util.stream.Stream.concat(structures.waitingColumns().stream(),
                            structures.missingStartColumns().stream()).toList(),
                    java.util.List.of()));
            return CompletableFuture.completedFuture(session.access());
        }
        long taskStart = GenerationTimings.start();
        VanillaSectionFeatureRegion region = session.featureRegion();
        try {
            region.beginPlacement();
            VanillaSectionFeatureDecoration decoration = new VanillaSectionFeatureDecoration(
                    session,
                    structures,
                    region,
                    session.generateStructures());
            decoration.decorate();
            session.recordFeaturePlacements(decoration.featurePlacements());
            session.recordStructurePlacements(
                    decoration.structureIntersections(),
                    decoration.structurePlacements());
            if (!session.deferFeatureCommit()) {
                region.commitPlacement();
            }
        } catch (VanillaSectionFeatureDependencyException exception) {
            region.rollbackPlacement();
            session.deferFeatures(exception);
            return CompletableFuture.completedFuture(session.access());
        } catch (RuntimeException | Error exception) {
            region.rollbackPlacement();
            throw exception;
        }
        if (session.deferFeatureCommit()) {
            // Worker placement: pre-group cross-section writes here so the server thread commits
            // (session.commitFeatures()) with one lookup per target section.
            region.prepareCommitOnWorker();
            session.markFeatureCommitPending();
        } else {
            region.applyRoutedWrites();
        }
        GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.FEATURE_TASK, taskStart);
        return CompletableFuture.completedFuture(session.access());
    }

    private static VanillaSectionGenerationSession session(
            SectionGenerationContext context,
            SectionStatus expectedStatus) {
        if (!(context instanceof VanillaSectionGenerationContext vanillaContext)) {
            throw new IllegalArgumentException(
                    "Vanilla section stage requires VanillaSectionGenerationContext, got "
                            + context.getClass().getName());
        }
        if (vanillaContext.step().targetStatus() != expectedStatus) {
            throw new IllegalArgumentException(
                    "Expected section step " + expectedStatus + ", got "
                            + vanillaContext.step().targetStatus());
        }
        VanillaSectionGenerationSession session = vanillaContext.session();
        session.beginStage(expectedStatus);
        return session;
    }
}
