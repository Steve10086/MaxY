package com.maxy.section.generation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.maxy.section.SectionPosKey;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * Diagnostics-only report over a scheduler snapshot: classifies every deferred task by what it
 * is blocked on and finds wait-for cycles.
 *
 * <p>Wait-for edges: a task waits on its uncompleted predecessor and planned dependencies (the
 * scheduler's own graph, which it keeps acyclic), and a deferred task additionally waits on every
 * live task at a section its last deferral reported missing. A strongly connected component with
 * more than one task, or a self edge, is a deadlock: nothing outside it can unblock it.</p>
 */
public final class GenerationDeadlockReport {
    private static final int EXAMPLES_PER_CATEGORY = 5;

    /** Concrete positions the last deferral of a section reported as missing. */
    public record Deferral(List<Long> missingSections, List<Long> missingColumns) {
    }

    /** Availability probes matching the FEATURES final-state source. */
    public interface Availability {
        boolean hasFinalSection(long sectionPos);

        boolean hasFinalColumn(long chunkKey);
    }

    /**
     * Classification of a deferred task, in priority order: the first matching category wins.
     */
    public enum Category {
        /** Part of a wait-for cycle: a true deadlock. */
        CYCLE,
        /** Deferred on its own section (the column feature plan lock). */
        SELF_LOCK,
        /** Waits on a section that is unavailable and has no live task: nobody will produce it. */
        ORPHAN_SECTION,
        /** Waits on a column that is not loaded and no section of it has a live task. */
        ORPHAN_COLUMN,
        /** Waits on live tasks that are making progress. */
        WAITING_ON_TASK,
        /** Everything it reported missing is available now: only the retry timer holds it. */
        SATISFIED_WAITING_RETRY,
        /** Deferred, but no missing positions were recorded for it. */
        UNKNOWN
    }

    private GenerationDeadlockReport() {
    }

    public static List<String> build(
            List<SectionGenerationScheduler.TaskSnapshot> tasks,
            Long2ObjectMap<Deferral> deferrals,
            VanillaSectionGeneratedWindow.Metrics window,
            Availability availability) {
        Long2ObjectOpenHashMap<SectionGenerationScheduler.TaskSnapshot> byId = new Long2ObjectOpenHashMap<>();
        Long2ObjectOpenHashMap<List<SectionGenerationScheduler.TaskSnapshot>> byPos = new Long2ObjectOpenHashMap<>();
        Long2IntOpenHashMap liveTasksByColumn = new Long2IntOpenHashMap();
        Map<String, Integer> stateCounts = new TreeMap<>();
        for (SectionGenerationScheduler.TaskSnapshot task : tasks) {
            byId.put(task.id(), task);
            byPos.computeIfAbsent(task.pos(), ignored -> new ArrayList<>()).add(task);
            liveTasksByColumn.addTo(SectionPosKey.chunkKey(task.pos()), 1);
            stateCounts.merge(task.state(), 1, Integer::sum);
        }

        // Wait-for graph over task ids.
        Long2ObjectOpenHashMap<List<Long>> edges = new Long2ObjectOpenHashMap<>();
        for (SectionGenerationScheduler.TaskSnapshot task : tasks) {
            List<Long> out = new ArrayList<>(task.pendingDependencyIds());
            Deferral deferral = deferrals.get(task.pos());
            if ("DEFERRED".equals(task.state()) && deferral != null) {
                for (long missing : deferral.missingSections()) {
                    for (SectionGenerationScheduler.TaskSnapshot other : byPos.getOrDefault(missing, List.of())) {
                        out.add(other.id());
                    }
                }
            }
            edges.put(task.id(), out);
        }
        Long2IntOpenHashMap component = stronglyConnectedComponents(tasks, edges);
        Long2IntOpenHashMap componentSize = new Long2IntOpenHashMap();
        for (int id : component.values()) {
            componentSize.addTo(id, 1);
        }

        Map<Category, List<String>> examples = new EnumMap<>(Category.class);
        Map<Category, Integer> counts = new EnumMap<>(Category.class);
        Map<String, Integer> reasonCounts = new TreeMap<>();
        int deferredPinnedNeighbours = 0;
        for (SectionGenerationScheduler.TaskSnapshot task : tasks) {
            if (!"DEFERRED".equals(task.state())) {
                continue;
            }
            reasonCounts.merge(shortReason(task.deferralReason()), 1, Integer::sum);
            for (long dependencyId : edges.get(task.id())) {
                SectionGenerationScheduler.TaskSnapshot dependency = byId.get(dependencyId);
                if (dependency != null && dependency.sectionPinned()) {
                    deferredPinnedNeighbours++;
                }
            }
            Deferral deferral = deferrals.get(task.pos());
            Category category = classify(task, deferral, edges, component, componentSize,
                    byPos, liveTasksByColumn, availability);
            counts.merge(category, 1, Integer::sum);
            List<String> list = examples.computeIfAbsent(category, ignored -> new ArrayList<>());
            if (list.size() < EXAMPLES_PER_CATEGORY) {
                list.add(describe(task, deferral, availability, byPos));
            }
        }

        // Pins held only for dependents that are all deferred: window capacity the stuck tasks hold.
        int pinnedEntries = 0;
        int pinnedForDeferredOnly = 0;
        for (SectionGenerationScheduler.TaskSnapshot task : tasks) {
            if (!task.sectionPinned()) {
                continue;
            }
            pinnedEntries++;
            boolean anyActive = task.waiters() > 0;
            for (long dependentId : task.dependentIds()) {
                SectionGenerationScheduler.TaskSnapshot dependent = byId.get(dependentId);
                if (dependent != null && !"DEFERRED".equals(dependent.state())) {
                    anyActive = true;
                    break;
                }
            }
            if (!anyActive) {
                pinnedForDeferredOnly++;
            }
        }

        List<String> lines = new ArrayList<>();
        lines.add("Generation tasks: " + tasks.size() + " " + stateCounts);
        lines.add("Window: " + window.count() + "/" + window.capacity()
                + " pinned=" + window.pinnedEntries()
                + " rejected=" + window.rejected()
                + " evicted=" + window.evicted()
                + "; pinned by completed tasks=" + pinnedEntries
                + ", of which only deferred dependents remain=" + pinnedForDeferredOnly);
        lines.add("Deferred by category: " + counts);
        lines.add("Deferred by reason: " + reasonCounts);
        lines.add("Deferred tasks -> pinned dependencies (edges): " + deferredPinnedNeighbours);
        for (Map.Entry<Category, List<String>> entry : examples.entrySet()) {
            lines.add(entry.getKey() + " examples:");
            for (String example : entry.getValue()) {
                lines.add("  " + example);
            }
        }
        return lines;
    }

    private static Category classify(
            SectionGenerationScheduler.TaskSnapshot task,
            Deferral deferral,
            Long2ObjectMap<List<Long>> edges,
            Long2IntOpenHashMap component,
            Long2IntOpenHashMap componentSize,
            Long2ObjectMap<List<SectionGenerationScheduler.TaskSnapshot>> byPos,
            Long2IntOpenHashMap liveTasksByColumn,
            Availability availability) {
        if (componentSize.get(component.get(task.id())) > 1 || edges.get(task.id()).contains(task.id())) {
            return Category.CYCLE;
        }
        if (deferral == null
                || (deferral.missingSections().isEmpty() && deferral.missingColumns().isEmpty())) {
            return Category.UNKNOWN;
        }
        if (deferral.missingSections().contains(task.pos())) {
            return Category.SELF_LOCK;
        }

        boolean waitingOnTask = false;
        for (long missing : deferral.missingSections()) {
            if (availability.hasFinalSection(missing)
                    || availability.hasFinalColumn(SectionPosKey.chunkKey(missing))) {
                continue;
            }
            if (byPos.containsKey(missing)) {
                waitingOnTask = true;
            } else {
                return Category.ORPHAN_SECTION;
            }
        }
        for (long column : deferral.missingColumns()) {
            if (availability.hasFinalColumn(column)) {
                continue;
            }
            if (liveTasksByColumn.get(column) > 0) {
                waitingOnTask = true;
            } else {
                return Category.ORPHAN_COLUMN;
            }
        }
        return waitingOnTask ? Category.WAITING_ON_TASK : Category.SATISFIED_WAITING_RETRY;
    }

    private static String describe(
            SectionGenerationScheduler.TaskSnapshot task,
            Deferral deferral,
            Availability availability,
            Long2ObjectMap<List<SectionGenerationScheduler.TaskSnapshot>> byPos) {
        StringBuilder text = new StringBuilder()
                .append(formatSection(task.pos()))
                .append(' ').append(task.currentStatus()).append("->").append(task.targetStatus())
                .append(" deferredAt=").append(task.deferredStatus())
                .append(" retryIn=").append(task.ticksUntilRetry())
                .append(" pendingDeps=").append(task.pendingDependencyIds().size());
        if (deferral != null) {
            for (long missing : deferral.missingSections()) {
                List<SectionGenerationScheduler.TaskSnapshot> others = byPos.getOrDefault(missing, List.of());
                text.append(" missing=").append(formatSection(missing))
                        .append(availability.hasFinalSection(missing) ? "[final]" : "")
                        .append(availability.hasFinalColumn(SectionPosKey.chunkKey(missing)) ? "[colLoaded]" : "")
                        .append(others.isEmpty() ? "[noTask]" : "[" + others.get(0).state() + "]");
            }
            for (long column : deferral.missingColumns()) {

                text.append(" missingColumn=(").append((int) column).append(", ").append((int) (column >>> 32)).append(')')
                        .append(availability.hasFinalColumn(column) ? "[loaded]" : "");
            }
        }
        text.append(" reason=").append(task.deferralReason());
        return text.toString();
    }

    private static String shortReason(String reason) {
        if (reason == null) {
            return "null";
        }
        // Drop coordinates so identical causes aggregate.
        int at = reason.indexOf(" at ");
        String head = at >= 0 ? reason.substring(0, at) : reason;
        return head.replaceAll("\\(missing \\d+ [^)]*\\)", "").trim();
    }

    private static String formatSection(long pos) {
        return "(" + SectionPosKey.x(pos) + ", " + SectionPosKey.y(pos) + ", " + SectionPosKey.z(pos) + ")";
    }

    /** Iterative Tarjan; returns task id -> component index. */
    private static Long2IntOpenHashMap stronglyConnectedComponents(
            List<SectionGenerationScheduler.TaskSnapshot> tasks,
            Long2ObjectMap<List<Long>> edges) {
        Long2IntOpenHashMap index = new Long2IntOpenHashMap();
        Long2IntOpenHashMap low = new Long2IntOpenHashMap();
        Long2IntOpenHashMap component = new Long2IntOpenHashMap();
        index.defaultReturnValue(-1);
        ArrayDeque<Long> stack = new ArrayDeque<>();
        Long2IntOpenHashMap onStack = new Long2IntOpenHashMap();
        int[] counter = {0};
        int components = 0;

        for (SectionGenerationScheduler.TaskSnapshot root : tasks) {
            if (index.get(root.id()) >= 0) {
                continue;
            }
            // Frame: node id + next edge position.
            ArrayDeque<long[]> frames = new ArrayDeque<>();
            frames.push(new long[] {root.id(), 0});
            index.put(root.id(), counter[0]);
            low.put(root.id(), counter[0]++);
            stack.push(root.id());
            onStack.put(root.id(), 1);
            while (!frames.isEmpty()) {
                long[] frame = frames.peek();
                long node = frame[0];
                List<Long> out = edges.getOrDefault(node, List.of());
                if (frame[1] < out.size()) {
                    long next = out.get((int) frame[1]++);
                    if (!edges.containsKey(next)) {
                        continue;
                    }
                    if (index.get(next) < 0) {
                        index.put(next, counter[0]);
                        low.put(next, counter[0]++);
                        stack.push(next);
                        onStack.put(next, 1);
                        frames.push(new long[] {next, 0});
                    } else if (onStack.get(next) == 1) {
                        low.put(node, Math.min(low.get(node), index.get(next)));
                    }
                    continue;
                }
                frames.pop();
                if (!frames.isEmpty()) {
                    long parent = frames.peek()[0];
                    low.put(parent, Math.min(low.get(parent), low.get(node)));
                }
                if (low.get(node) == index.get(node)) {
                    long member;
                    do {
                        member = stack.pop();
                        onStack.put(member, 0);
                        component.put(member, components);
                    } while (member != node);
                    components++;
                }
            }
        }
        return component;
    }
}
