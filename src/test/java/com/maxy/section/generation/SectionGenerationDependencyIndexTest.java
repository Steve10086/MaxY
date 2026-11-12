package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

class SectionGenerationDependencyIndexTest {
    @Test
    void sharedDependencySurvivesUntilLastSourceIsCancelled() {
        SectionGenerationDependencyIndex index = new SectionGenerationDependencyIndex();
        CompletableFuture<SectionAccess> first = new CompletableFuture<>();
        CompletableFuture<SectionAccess> second = new CompletableFuture<>();
        CompletableFuture<SectionAccess> dependencyFuture = new CompletableFuture<>();

        index.addSource(1L, SectionStatus.NOISE, first);
        index.addSource(2L, SectionStatus.NOISE, second);
        index.addDependency(1L, 10L, SectionStatus.NOISE, dependencyFuture);
        index.addDependency(2L, 10L, SectionStatus.NOISE, dependencyFuture);

        assertEquals(2, index.sourceCount());
        assertEquals(1, index.dependencyCount());
        assertEquals(2, index.dependency(10L).ownerCount());

        assertEquals(1, index.cancelSource(1L));
        assertTrue(first.isCancelled());
        assertTrue(second.isDone() == false);
        assertEquals(1, index.dependency(10L).ownerCount());
        assertFalse(dependencyFuture.isCancelled());

        assertEquals(2, index.cancelSource(2L));
        assertTrue(second.isCancelled());
        assertTrue(dependencyFuture.isCancelled());
        assertEquals(0, index.sourceCount());
        assertEquals(0, index.dependencyCount());
        assertNull(index.dependency(10L));
    }

    @Test
    void dependencyIsNotAHolderOrSource() {
        SectionGenerationDependencyIndex index = new SectionGenerationDependencyIndex();
        index.addSource(1L, SectionStatus.NOISE, new CompletableFuture<>());
        index.addDependency(1L, 10L, SectionStatus.NOISE, new CompletableFuture<>());

        assertFalse(index.hasSource(10L));
        assertNull(index.source(10L));
        assertTrue(index.dependency(10L) != null);
    }

    @Test
    void duplicateSourceAndSelfDependencyAreRejected() {
        SectionGenerationDependencyIndex index = new SectionGenerationDependencyIndex();
        index.addSource(1L, SectionStatus.NOISE, new CompletableFuture<>());

        assertThrows(IllegalStateException.class,
                () -> index.addSource(1L, SectionStatus.SURFACE, new CompletableFuture<>()));
        assertThrows(IllegalArgumentException.class,
                () -> index.addDependency(1L, 1L, SectionStatus.NOISE, new CompletableFuture<>()));
        assertThrows(IllegalStateException.class,
                () -> index.addDependency(99L, 10L, SectionStatus.NOISE, new CompletableFuture<>()));
    }

    @Test
    void clearCancelsAllPendingFutures() {
        SectionGenerationDependencyIndex index = new SectionGenerationDependencyIndex();
        CompletableFuture<SectionAccess> source = new CompletableFuture<>();
        CompletableFuture<SectionAccess> dependency = new CompletableFuture<>();
        index.addSource(1L, SectionStatus.NOISE, source);
        index.addDependency(1L, 10L, SectionStatus.NOISE, dependency);

        index.clear();

        assertTrue(source.isCancelled());
        assertTrue(dependency.isCancelled());
        assertEquals(0, index.sourceCount());
        assertEquals(0, index.dependencyCount());
    }
}
