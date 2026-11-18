package com.maxy.section.generation;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;

/**
 * Single production entrypoint for scheduled section generation.
 *
 * <p>The driver owns the scheduler and validates the level's existing generator before any stage
 * runs. It never replaces or wraps the generator instance: the generator, its subclass overrides
 * and its codec remain the same objects the level registered. Unsupported generators fail
 * explicitly; there is no vanilla whole-column generation fallback.</p>
 */
public final class SectionGenerationDriver {
    private final ServerLevel level;
    private final SectionGenerationStageRunner stageRunner;
    private final SectionGenerationScheduler scheduler;

    public SectionGenerationDriver(
            ServerLevel level,
            SectionPyramid pyramid,
            SectionGenerationStageRunner stageRunner,
            SectionGenerationPinListener pins) {
        this.level = Objects.requireNonNull(level, "level");
        this.stageRunner = Objects.requireNonNull(stageRunner, "stageRunner");
        this.scheduler = new SectionGenerationScheduler(
                Objects.requireNonNull(pyramid, "pyramid"),
                this::runStage,
                Objects.requireNonNull(pins, "pins"));
    }

    public SectionGenerationScheduler scheduler() {
        return this.scheduler;
    }

    public boolean supportsCurrentGenerator() {
        return VanillaSectionGenerationAdapter.supports(this.generator());
    }

    public void requireSupportedGenerator() {
        VanillaSectionGenerationAdapter.requireSupported(this.generator());
    }

    public CompletableFuture<SectionGenerationScheduler.RequestResult> request(
            long sectionPos,
            com.maxy.section.SectionStatus targetStatus) {
        return this.scheduler.request(sectionPos, targetStatus);
    }

    public CompletableFuture<SectionGenerationScheduler.RequestResult> request(
            long sectionPos,
            com.maxy.section.SectionStatus targetStatus,
            boolean urgent) {
        return this.scheduler.request(sectionPos, targetStatus, urgent);
    }

    public int tick(int maxWork) {
        return this.scheduler.tick(maxWork);
    }

    public int cancel(long sectionPos) {
        return this.scheduler.cancel(sectionPos);
    }

    public int cancelColumn(long chunkKey) {
        return this.scheduler.cancelColumn(chunkKey);
    }

    public void cancelAll() {
        this.scheduler.cancelAll();
    }

    public void notifyColumnAvailable(long chunkKey) {
        this.scheduler.notifyColumnAvailable(chunkKey);
    }

    private CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> runStage(
            SectionGenerationRun run) {
        return this.stageRunner.run(run);
    }

    private ChunkGenerator generator() {
        return this.level.getChunkSource().getGenerator();
    }
}
