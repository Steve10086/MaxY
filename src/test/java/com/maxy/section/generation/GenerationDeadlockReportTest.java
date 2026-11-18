package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.maxy.section.SectionPosKey;
import com.maxy.section.SectionStatus;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;


class GenerationDeadlockReportTest {
    private static final GenerationDeadlockReport.Availability NOTHING_AVAILABLE =
            new GenerationDeadlockReport.Availability() {
                @Override
                public boolean hasFinalSection(long sectionPos) {
                    return false;
                }

                @Override
                public boolean hasFinalColumn(long chunkKey) {
                    return false;
                }
            };

    @Test
    void classifiesMutualDeferralAsCycleAndUnrequestedSectionAsOrphan() {
        long a = SectionPosKey.asLong(0, 0, 0);
        long b = SectionPosKey.asLong(1, 0, 0);
        long c = SectionPosKey.asLong(5, 0, 0);
        long orphan = SectionPosKey.asLong(9, 0, 0);
        long waiting = SectionPosKey.asLong(20, 0, 0);
        long progressing = SectionPosKey.asLong(21, 0, 0);
        Long2ObjectOpenHashMap<GenerationDeadlockReport.Deferral> deferrals = new Long2ObjectOpenHashMap<>();
        deferrals.put(a, new GenerationDeadlockReport.Deferral(List.of(b), List.of()));
        deferrals.put(b, new GenerationDeadlockReport.Deferral(List.of(a), List.of()));
        deferrals.put(c, new GenerationDeadlockReport.Deferral(List.of(orphan), List.of()));
        deferrals.put(waiting, new GenerationDeadlockReport.Deferral(List.of(progressing), List.of()));

        List<String> lines = GenerationDeadlockReport.build(
                List.of(deferred(1, a), deferred(2, b), deferred(3, c), deferred(4, waiting),
                        running(5, progressing)),
                deferrals,
                new VanillaSectionGeneratedWindow.Metrics(0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                NOTHING_AVAILABLE);

        String categories = lines.get(2);
        assertTrue(categories.contains("CYCLE=2"), lines.toString());
        assertTrue(categories.contains("ORPHAN_SECTION=1"), lines.toString());
        assertTrue(categories.contains("WAITING_ON_TASK=1"), lines.toString());
    }

    private static SectionGenerationScheduler.TaskSnapshot deferred(long id, long pos) {
        return new SectionGenerationScheduler.TaskSnapshot(id, pos, SectionStatus.FEATURES,
                SectionStatus.CARVERS, "DEFERRED", SectionStatus.FEATURES, "test", false, 0,
                List.of(), List.of(), 0L);
    }

    private static SectionGenerationScheduler.TaskSnapshot running(long id, long pos) {
        return new SectionGenerationScheduler.TaskSnapshot(id, pos, SectionStatus.FEATURES,
                SectionStatus.CARVERS, "RUNNING", null, null, false, 0,
                List.of(), List.of(), 0L);
    }
}
