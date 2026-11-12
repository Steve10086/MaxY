package com.maxy.section;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.maxy.section.GeneratedSectionLifecycle.Stage;

class GeneratedSectionLifecycleTest {
    private static final long POS = SectionPosKey.asLong(1, 2, 3);
    private static final long SAME_COLUMN = SectionPosKey.asLong(1, 5, 3);
    private static final long OTHER_COLUMN = SectionPosKey.asLong(9, 2, 3);

    @Test
    void advancesInExplicitOrderAfterFeatures() {
        GeneratedSectionLifecycle lifecycle = new GeneratedSectionLifecycle();

        assertEquals(Stage.FEATURES, lifecycle.begin(POS));
        assertEquals(List.of(Stage.FEATURES), lifecycle.trace(POS));
        assertEquals(0, lifecycle.metrics().fullSections());
        assertEquals(SectionStatus.FEATURES, lifecycle.stage(POS).status());

        assertEquals(Stage.INITIALIZE_LIGHT, lifecycle.complete(POS, Stage.FEATURES));
        assertEquals(Stage.LIGHT, lifecycle.complete(POS, Stage.INITIALIZE_LIGHT));
        assertTrue(lifecycle.isLightWaiting(POS));
        assertEquals(1, lifecycle.metrics().lightWaitingSections());
        assertEquals(0, lifecycle.metrics().fullSections());

        assertEquals(Stage.SPAWN, lifecycle.complete(POS, Stage.LIGHT));
        assertFalse(lifecycle.isLightWaiting(POS));
        assertEquals(Stage.FULL, lifecycle.complete(POS, Stage.SPAWN));
        assertTrue(lifecycle.isFull(POS));
        assertEquals(
                List.of(
                        Stage.FEATURES,
                        Stage.INITIALIZE_LIGHT,
                        Stage.LIGHT,
                        Stage.SPAWN,
                        Stage.FULL),
                lifecycle.trace(POS));
        assertEquals(new GeneratedSectionLifecycle.Metrics(1, 1, 0, 1L), lifecycle.metrics());
    }

    @Test
    void rejectsOutOfOrderAndTerminalCompletion() {
        GeneratedSectionLifecycle lifecycle = new GeneratedSectionLifecycle();
        lifecycle.begin(POS);

        assertThrows(IllegalStateException.class, () -> lifecycle.complete(POS, Stage.LIGHT));
        assertThrows(IllegalStateException.class, () -> lifecycle.complete(OTHER_COLUMN, Stage.FEATURES));

        lifecycle.complete(POS, Stage.FEATURES);
        lifecycle.complete(POS, Stage.INITIALIZE_LIGHT);
        lifecycle.complete(POS, Stage.LIGHT);
        assertEquals(Stage.FULL, lifecycle.complete(POS, Stage.SPAWN));
        assertEquals(Stage.FULL, lifecycle.stage(POS));
        assertThrows(IllegalStateException.class, () -> lifecycle.complete(POS, Stage.SPAWN));
        assertThrows(IllegalStateException.class, () -> lifecycle.complete(POS, Stage.FULL));
    }

    @Test
    void repeatedBeginKeepsStageAndRestartRunsTheSequenceAgain() {
        GeneratedSectionLifecycle lifecycle = new GeneratedSectionLifecycle();
        lifecycle.begin(POS);
        lifecycle.complete(POS, Stage.FEATURES);
        lifecycle.complete(POS, Stage.INITIALIZE_LIGHT);
        lifecycle.complete(POS, Stage.LIGHT);

        assertEquals(Stage.SPAWN, lifecycle.begin(POS));
        assertEquals(Stage.FEATURES, lifecycle.restart(POS));
        assertEquals(List.of(Stage.FEATURES), lifecycle.trace(POS));
        assertEquals(0, lifecycle.metrics().lightWaitingSections());
    }

    @Test
    void discardColumnRemoveAndClearResetLifecycleState() {
        GeneratedSectionLifecycle lifecycle = new GeneratedSectionLifecycle();
        lifecycle.begin(POS);
        lifecycle.begin(SAME_COLUMN);
        lifecycle.begin(OTHER_COLUMN);
        lifecycle.complete(OTHER_COLUMN, Stage.FEATURES);

        assertEquals(2, lifecycle.discardColumn(SectionPosKey.chunkKey(POS)));
        assertNull(lifecycle.stage(POS));
        assertNull(lifecycle.stage(SAME_COLUMN));
        assertEquals(Stage.INITIALIZE_LIGHT, lifecycle.stage(OTHER_COLUMN));

        assertEquals(1, lifecycle.remove(OTHER_COLUMN));
        assertEquals(0, lifecycle.remove(OTHER_COLUMN));
        assertEquals(0, lifecycle.size());

        lifecycle.begin(POS);
        lifecycle.complete(POS, Stage.FEATURES);
        lifecycle.complete(POS, Stage.INITIALIZE_LIGHT);
        lifecycle.complete(POS, Stage.LIGHT);
        lifecycle.complete(POS, Stage.SPAWN);
        assertEquals(1, lifecycle.metrics().fullSections());

        lifecycle.clear();
        assertEquals(0, lifecycle.size());
        assertEquals(new GeneratedSectionLifecycle.Metrics(0, 0, 0, 0L), lifecycle.metrics());
        assertNull(lifecycle.stage(POS));
    }
}
