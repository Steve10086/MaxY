package com.maxy.section.generation;

/**
 * Pin seam used by the scheduler to keep generated sections and dependent columns alive while a
 * scheduled generation task and its dependents are in flight.
 */
public interface SectionGenerationPinListener {
    void pinColumn(long chunkKey);

    void releaseColumn(long chunkKey);

    void pinSection(long sectionPos);

    void releaseSection(long sectionPos);

    /**
     * Called after the scheduler removes a task and all of its dependents because the request was
     * cancelled (including a source/column loss cascade). Implementations may discard generated
     * state that was produced only for the cancelled task chain. Normal completion retirement does
     * not call this hook.
     */
    default void discardSection(long sectionPos) {
    }

    static SectionGenerationPinListener none() {
        return new SectionGenerationPinListener() {
            @Override
            public void pinColumn(long chunkKey) {
            }

            @Override
            public void releaseColumn(long chunkKey) {
            }

            @Override
            public void pinSection(long sectionPos) {
            }

            @Override
            public void releaseSection(long sectionPos) {
            }
        };
    }
}
