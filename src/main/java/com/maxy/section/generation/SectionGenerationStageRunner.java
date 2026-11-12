package com.maxy.section.generation;

import java.util.concurrent.CompletableFuture;

/**
 * Injectable seam between the scheduler and the actual generation pipeline.
 *
 * <p>The scheduler calls this only after all scheduled dependencies for the run are satisfied.
 * Implementations must not call back into the scheduler synchronously; completion is delivered
 * through the returned future.</p>
 */
@FunctionalInterface
public interface SectionGenerationStageRunner {
    CompletableFuture<SectionGenerationExecutor.SectionGenerationResult> run(SectionGenerationRun run);

    static SectionGenerationStageRunner unavailable() {
        return run -> CompletableFuture.failedFuture(new UnsupportedOperationException(
                "Section generation stage runner is not connected"));
    }
}
