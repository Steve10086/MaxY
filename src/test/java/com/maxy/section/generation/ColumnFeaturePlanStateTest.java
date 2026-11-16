package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ColumnFeaturePlanStateTest {
    @Test
    void onlyOneSectionCanBuildTheColumnPlan() {
        ColumnFeaturePlanState state = new ColumnFeaturePlanState();

        assertTrue(state.tryStart(), "first section should claim the plan");
        assertFalse(state.tryStart(), "a second section must not replay the plan");
        assertFalse(state.isComplete(), "the plan is not complete while placement is running");

        state.complete();

        assertTrue(state.isComplete());
        assertFalse(state.tryStart(), "a completed plan must stay single-owner");
    }

    @Test
    void aFailedPlanCanBeRetriedByAnotherSection() {
        ColumnFeaturePlanState state = new ColumnFeaturePlanState();

        assertTrue(state.tryStart());
        state.release();

        assertFalse(state.isComplete(), "a deferred plan must not be marked complete");
        assertTrue(state.tryStart(), "a later section may retry after a deferral");
        state.complete();
        assertTrue(state.isComplete());
    }

    @Test
    void resetInvalidatesACompletedPlanForSectionRebuild() {
        ColumnFeaturePlanState state = new ColumnFeaturePlanState();
        assertTrue(state.tryStart());
        state.complete();
        assertTrue(state.isComplete());

        state.reset();

        assertFalse(state.isComplete(), "a rebuild must make the old column plan reusable");
        assertTrue(state.tryStart(), "the rebuilt section must be able to build a fresh plan");
    }
}
