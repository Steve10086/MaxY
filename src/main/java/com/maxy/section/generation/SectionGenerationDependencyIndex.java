package com.maxy.section.generation;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.maxy.section.SectionAccess;
import com.maxy.section.SectionStatus;

public final class SectionGenerationDependencyIndex {
    private final Map<Long, SourceNode> sources = new HashMap<>();
    private final Map<Long, DependencyNode> dependencies = new HashMap<>();

    public SourceEntry addSource(
            long sectionPos,
            SectionStatus status,
            CompletableFuture<SectionAccess> future) {
        if (this.sources.containsKey(sectionPos)) {
            throw new IllegalStateException("Source generation entry already exists at " + sectionPos);
        }
        if (this.dependencies.containsKey(sectionPos)) {
            throw new IllegalStateException("Position is already a generation dependency at " + sectionPos);
        }

        this.sources.put(sectionPos, new SourceNode(sectionPos, status, future));
        return this.snapshot(sectionPos);
    }

    /**
     * Adds a scheduler task source keyed by a synthetic identity. Unlike {@link #addSource(long,
     * SectionStatus, CompletableFuture)} this does not reserve a section position, so a task
     * identity may coincide with a dependency key without merging the two roles.
     */
    public SourceEntry addTaskSource(
            long sourceKey,
            SectionStatus status,
            CompletableFuture<SectionAccess> future) {
        if (this.sources.containsKey(sourceKey)) {
            throw new IllegalStateException("Source generation entry already exists at " + sourceKey);
        }

        this.sources.put(sourceKey, new SourceNode(sourceKey, status, future));
        return this.snapshot(sourceKey);
    }

    public void addDependency(
            long sourcePos,
            long dependencyPos,
            SectionStatus status,
            CompletableFuture<SectionAccess> future) {
        SourceNode source = this.sources.get(sourcePos);
        if (source == null) {
            throw new IllegalStateException("No source generation entry at " + sourcePos);
        }
        if (sourcePos == dependencyPos) {
            throw new IllegalArgumentException("A source cannot depend on itself");
        }
        if (this.sources.containsKey(dependencyPos)) {
            throw new IllegalStateException("Dependency position is already a source row at " + dependencyPos);
        }

        DependencyNode dependency = this.dependencies.get(dependencyPos);
        if (dependency == null) {
            dependency = new DependencyNode(dependencyPos, status, future);
            this.dependencies.put(dependencyPos, dependency);
        }
        dependency.owners.add(sourcePos);
        source.dependencies.add(dependencyPos);
    }

    /**
     * Adds or upgrades a dependency edge for scheduler-owned source keys.
     *
     * <p>Source keys used by {@link SectionGenerationScheduler} are synthetic task identities rather
     * than section positions, so a dependency position may also be another task's source key. When
     * an existing dependency entry is reused at a higher status its future is replaced in place;
     * owners that were already satisfied are unaffected.</p>
     */
    public void addOrUpdateDependency(
            long sourcePos,
            long dependencyPos,
            SectionStatus status,
            CompletableFuture<SectionAccess> future) {
        SourceNode source = this.sources.get(sourcePos);
        if (source == null) {
            throw new IllegalStateException("No source generation entry at " + sourcePos);
        }
        if (sourcePos == dependencyPos) {
            throw new IllegalArgumentException("A source cannot depend on itself");
        }

        DependencyNode dependency = this.dependencies.get(dependencyPos);
        if (dependency == null) {
            dependency = new DependencyNode(dependencyPos, status, future);
            this.dependencies.put(dependencyPos, dependency);
        } else if (status.isAfter(dependency.status)) {
            dependency.status = status;
            dependency.future = future;
        }
        dependency.owners.add(sourcePos);
        source.dependencies.add(dependencyPos);
    }

    public int cancelSource(long sourcePos) {
        SourceNode source = this.sources.remove(sourcePos);
        if (source == null) {
            return 0;
        }

        source.future.cancel(false);
        int removed = 1;
        for (long dependencyPos : source.dependencies) {
            DependencyNode dependency = this.dependencies.get(dependencyPos);
            if (dependency == null) {
                continue;
            }

            dependency.owners.remove(sourcePos);
            if (dependency.owners.isEmpty()) {
                dependency.future.cancel(false);
                this.dependencies.remove(dependencyPos);
                removed++;
            }
        }
        return removed;
    }

    public SourceEntry source(long sectionPos) {
        return this.sources.containsKey(sectionPos) ? this.snapshot(sectionPos) : null;
    }

    public DependencyEntry dependency(long sectionPos) {
        DependencyNode dependency = this.dependencies.get(sectionPos);
        if (dependency == null) {
            return null;
        }
        return new DependencyEntry(
                dependency.sectionPos,
                dependency.status,
                dependency.future,
                dependency.owners.size());
    }

    public boolean hasSource(long sectionPos) {
        return this.sources.containsKey(sectionPos);
    }

    public int sourceCount() {
        return this.sources.size();
    }

    public int dependencyCount() {
        return this.dependencies.size();
    }

    public void clear() {
        for (SourceNode source : this.sources.values()) {
            source.future.cancel(false);
        }
        for (DependencyNode dependency : this.dependencies.values()) {
            dependency.future.cancel(false);
        }
        this.sources.clear();
        this.dependencies.clear();
    }

    private SourceEntry snapshot(long sectionPos) {
        SourceNode source = this.sources.get(sectionPos);
        return new SourceEntry(
                source.sectionPos,
                source.status,
                source.future,
                List.copyOf(source.dependencies));
    }

    public record SourceEntry(
            long sectionPos,
            SectionStatus status,
            CompletableFuture<SectionAccess> future,
            List<Long> dependencyPositions) {
    }

    public record DependencyEntry(
            long sectionPos,
            SectionStatus status,
            CompletableFuture<SectionAccess> future,
            int ownerCount) {
    }

    private static final class SourceNode {
        private final long sectionPos;
        private final SectionStatus status;
        private final CompletableFuture<SectionAccess> future;
        private final Set<Long> dependencies = new LinkedHashSet<>();

        private SourceNode(
                long sectionPos,
                SectionStatus status,
                CompletableFuture<SectionAccess> future) {
            this.sectionPos = sectionPos;
            this.status = status;
            this.future = future;
        }
    }

    private static final class DependencyNode {
        private final long sectionPos;
        private SectionStatus status;
        private CompletableFuture<SectionAccess> future;
        private final Set<Long> owners = new LinkedHashSet<>();

        private DependencyNode(
                long sectionPos,
                SectionStatus status,
                CompletableFuture<SectionAccess> future) {
            this.sectionPos = sectionPos;
            this.status = status;
            this.future = future;
        }
    }
}
