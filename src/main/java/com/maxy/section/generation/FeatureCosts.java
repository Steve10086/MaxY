package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/**
 * Diagnostics: time per placed feature, for vanilla's whole-chunk decoration, the column feature
 * plan and the sections' execution, so the two pipelines compare feature by feature
 * ({@code /maxy gen timing}). Wall clock; compare with one background thread
 * ({@code -PmaxyBgThreads=1}) so neither side is slowed by the other's contention.
 */
public final class FeatureCosts {
    public enum Path {
        VANILLA,
        PLAN,
        SECTION
    }

    private static final Map<Path, Map<PlacedFeature, LongAdder>> COSTS = new EnumMap<>(Path.class);

    static {
        for (Path path : Path.values()) {
            COSTS.put(path, new ConcurrentHashMap<>());
        }
    }

    private FeatureCosts() {
    }

    public static void record(Path path, PlacedFeature feature, long startNanos) {
        COSTS.get(path).computeIfAbsent(feature, ignored -> new LongAdder()).add(System.nanoTime() - startNanos);
    }

    public static void reset() {
        COSTS.values().forEach(Map::clear);
    }

    /**
     * The {@code top} features by cost (vanilla's or the plan's and sections'): ms per column for each path, given how many
     * columns each path decorated (vanilla chunks, planned columns, column-equivalents of sections).
     */
    public static List<String> report(RegistryAccess registries, int top, double vanillaColumns, double planColumns,
            double sectionColumns) {
        var registry = registries.registryOrThrow(Registries.PLACED_FEATURE);
        Map<PlacedFeature, double[]> rows = new java.util.HashMap<>();
        double[] columns = {vanillaColumns, planColumns, sectionColumns};
        double[] totals = new double[3];
        for (Path path : Path.values()) {
            int index = path.ordinal();
            COSTS.get(path).forEach((feature, adder) -> {
                double ms = adder.sum() / 1e6 / Math.max(1.0, columns[index]);
                rows.computeIfAbsent(feature, ignored -> new double[3])[index] = ms;
                totals[index] += ms;
            });
        }
        List<String> lines = new ArrayList<>();
        lines.add(String.format("Feature cost, ms per column (vanilla %.0f chunks | plan %.0f columns | sections %.1f columns):",
                vanillaColumns, planColumns, sectionColumns));
        lines.add(String.format("  %-42s vanilla %8.3f | plan %8.3f | section %8.3f", "TOTAL", totals[0], totals[1], totals[2]));
        rows.entrySet().stream()
                .sorted((a, b) -> Double.compare(Math.max(b.getValue()[0], b.getValue()[1] + b.getValue()[2]),
                        Math.max(a.getValue()[0], a.getValue()[1] + a.getValue()[2])))
                .limit(top)
                .forEach(entry -> {
                    var key = registry.getKey(entry.getKey());
                    double[] row = entry.getValue();
                    lines.add(String.format("  %-42s vanilla %8.3f | plan %8.3f | section %8.3f",
                            key == null ? entry.getKey().toString() : key.getPath(), row[0], row[1], row[2]));
                });
        return lines;
    }
}
