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
        switch (session.generatorKind()) {
            case NOISE -> {
                if (session.hasNoiseCoverage()) {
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
                && session.hasNoiseCoverage()) {
            session.stageInvoker().buildSurface(session.targetChunk());
        }
        return CompletableFuture.completedFuture(session.access());
    }

    public static CompletableFuture<SectionAccess> carvers(
            SectionGenerationContext context,
            SectionAccess access) {
        VanillaSectionGenerationSession session = session(context, SectionStatus.CARVERS);
        if (session.generatorKind() == VanillaSectionGeneratorKind.NOISE
                && session.hasNoiseCoverage()) {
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
        VanillaSectionFeatureRegion region = session.featureRegion();
        try {
            region.preflight();
        } catch (VanillaSectionFeatureDependencyException exception) {
            session.deferFeatures(exception);
            return CompletableFuture.completedFuture(session.access());
        }

        try {
            region.beginPlacement();
            VanillaSectionStructureIndex structures = session.structureIndex();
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
            region.commitPlacement();
        } catch (VanillaSectionFeatureDependencyException exception) {
            region.rollbackPlacement();
            session.deferFeatures(exception);
        } catch (RuntimeException | Error exception) {
            region.rollbackPlacement();
            throw exception;
        }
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
