package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

import com.maxy.world.DeepBands;
import com.maxy.world.FeatureContexts;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.CountPlacement;
import net.minecraft.world.level.levelgen.placement.FixedPlacement;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.HeightmapPlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.NoiseBasedCountPlacement;
import net.minecraft.world.level.levelgen.placement.NoiseThresholdCountPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.placement.RandomOffsetPlacement;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import net.minecraft.world.level.levelgen.placement.SurfaceRelativeThresholdFilter;
import net.minecraft.world.level.levelgen.placement.SurfaceWaterDepthFilter;

/**
 * The column half of a column's FEATURES: every placed feature's placement modifiers that do not
 * read blocks, run once per column in vanilla's order with vanilla's feature random. What they
 * produce are candidates: a position and the rest of the modifier chain, which reads blocks and so
 * runs in the section that owns the candidate, on that section's CARVERS-stage neighbourhood,
 * followed by the placement itself (see VanillaSectionFeatureDecoration).
 *
 * <p>Nothing here grows with the column's height: candidates come from vanilla's per-chunk counts,
 * World 2's deep-band copies are one record per vanilla-band position (each section derives its own
 * band's copy), and the modifiers read heightmaps at single positions. Heightmaps are
 * the column metadata's, so the plan does not depend on which section builds it.</p>
 *
 * <ul>
 *   <li>Anchored candidates (a modifier set their height) belong to the section holding them.</li>
 *   <li>Unanchored ones (the chain reads blocks before choosing a height, such as
 *   {@code count_on_every_layer}, or never chooses one, such as snow) run in every section,
 *   which keeps only its own band's results.</li>
 *   <li>Deep seeds: a World 2 height-range position in vanilla's deep band; band {@code k} below
 *   has one copy of it, which runs the chain after the height range in that band's section.</li>
 * </ul>
 */
public final class ColumnFeaturePlan {
    /** One plan per column, in the column's generation context. */
    static final long CACHE_KEY = Long.MIN_VALUE + 7L;

    /**
     * Modifiers the column runs: their positions depend only on the random, the position and
     * heightmaps. Exact classes, so a subclass that reads blocks is never one of them. The biome
     * filter runs in the section, which has its own biomes at hand: sampling the biome source for
     * every candidate of every feature made the plan the column's most expensive step.
     */
    private static final java.util.Set<Class<?>> COLUMN_MODIFIERS = java.util.Set.of(
            CountPlacement.class, InSquarePlacement.class, HeightRangePlacement.class, RarityFilter.class,
            RandomOffsetPlacement.class, NoiseThresholdCountPlacement.class, NoiseBasedCountPlacement.class,
            FixedPlacement.class, HeightmapPlacement.class, SurfaceWaterDepthFilter.class,
            SurfaceRelativeThresholdFilter.class);
    private static final java.util.Set<Class<?>> HEIGHT_MODIFIERS = java.util.Set.of(
            HeightRangePlacement.class, HeightmapPlacement.class, FixedPlacement.class);

    /**
     * {@code index}: the candidate's number within its feature, the key of its own random. {@code
     * rest}: the first modifier the owning section still runs.
     */
    public record Candidate(int step, int feature, int index, PlacedFeature placed, BlockPos pos, int rest) {
    }

    private final Int2ObjectOpenHashMap<List<Candidate>> anchored = new Int2ObjectOpenHashMap<>();
    private final List<Candidate> unanchored = new ArrayList<>();
    private final List<Candidate> deep = new ArrayList<>();
    private int candidates;

    private ColumnFeaturePlan() {
    }

    /** Candidates whose height lies in section {@code sectionY}. */
    public List<Candidate> anchored(int sectionY) {
        return this.anchored.getOrDefault(sectionY, List.of());
    }

    public List<Candidate> unanchored() {
        return this.unanchored;
    }

    /** Deep seeds: {@code pos} is the vanilla-band position, {@code rest} the modifier after the height range. */
    public List<Candidate> deep() {
        return this.deep;
    }

    /** The column's plan if it is built already, else null. */
    @javax.annotation.Nullable
    public static ColumnFeaturePlan cached(ColumnGenerationContext column) {
        java.util.concurrent.CompletableFuture<ColumnFeaturePlan> plan = column.computeIfAbsent(CACHE_KEY, () -> null);
        return plan == null ? null : plan.getNow(null);
    }

    /**
     * The column's plan, started on the background executor by the first section that asks (at
     * NOISE, long before any of the column's sections decorates), so no section waits for another
     * to build it.
     */
    static java.util.concurrent.CompletableFuture<ColumnFeaturePlan> request(net.minecraft.server.level.ServerLevel level,
            ColumnGenerationContext column, ChunkGenerator generator, long seed, ChunkPos chunk,
            java.util.function.Supplier<List<FeatureSorter.StepFeatureData>> featuresPerStep) {
        return column.computeIfAbsent(CACHE_KEY, () -> java.util.concurrent.CompletableFuture.supplyAsync(
                () -> build(planLevel(level, column), generator, seed, chunk, featuresPerStep.get()),
                net.minecraft.Util.backgroundExecutor()));
    }

    /**
     * The plan's level: heightmaps from the column metadata and the level's height range, which is
     * all the column's modifiers read. Anything else is a modifier that should not be in the plan.
     */
    private static WorldGenLevel planLevel(net.minecraft.server.level.ServerLevel level, ColumnGenerationContext column) {
        return (WorldGenLevel) java.lang.reflect.Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(),
                new Class<?>[] {WorldGenLevel.class}, (proxy, method, args) -> {
                    int arity = args == null ? 0 : args.length;
                    switch (method.getName()) {
                        case "getHeight":
                            if (arity == 3) {
                                return column.height((net.minecraft.world.level.levelgen.Heightmap.Types) args[0], (int) args[1], (int) args[2]);
                            }
                            if (arity == 0) {
                                return level.getHeight();
                            }
                            break;
                        case "getMinBuildHeight":
                            return level.getMinBuildHeight();
                        case "getSeed":
                            return level.getSeed();
                        case "registryAccess":
                            return level.registryAccess();
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        case "toString":
                            return "MaxY column feature plan level";
                        default:
                            break;
                    }
                    if (method.isDefault()) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    throw new IllegalStateException("MaxY: a column-level placement modifier asked the plan's level for " + method
                            + " (ColumnFeaturePlan's modifiers read only heightmaps)");
                });
    }

    public int size() {
        return this.candidates + this.unanchored.size() + this.deep.size();
    }

    /** Builds the plan; {@code level} answers heightmaps and the height range (planLevel). */
    static ColumnFeaturePlan build(WorldGenLevel level, ChunkGenerator generator, long seed, ChunkPos chunk,
            List<FeatureSorter.StepFeatureData> featuresPerStep) {
        long started = GenerationTimings.start();
        ColumnFeaturePlan plan = new ColumnFeaturePlan();
        int levelMinY = level.getMinBuildHeight();
        BlockPos origin = new BlockPos(chunk.getMinBlockX(), levelMinY, chunk.getMinBlockZ());
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
        long decorationSeed = random.setDecorationSeed(seed, chunk.getMinBlockX(), chunk.getMinBlockZ());
        DeepBands.lazily(() -> {
            for (int step = 0; step < featuresPerStep.size(); step++) {
                List<PlacedFeature> features = featuresPerStep.get(step).features();
                for (int index = 0; index < features.size(); index++) {
                    PlacedFeature placed = features.get(index);
                    random.setFeatureSeed(decorationSeed, index, step);
                    Builder builder = new Builder(plan, step, index, placed);
                    PlacementContext context = new PlacementContext(level, generator, Optional.of(placed));
                    long featureStart = System.nanoTime();
                    FeatureContexts.run(placed, generator, levelMinY, origin, true, start -> {
                        builder.expand(context, random, start, 0, false);
                        return null;
                    });
                    FeatureCosts.record(FeatureCosts.Path.PLAN, placed, featureStart);
                }
            }
            return null;
        });
        GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.FEATURE_PLAN, started);
        return plan;
    }

    private static final class Builder {
        private final ColumnFeaturePlan plan;
        private final int step;
        private final int feature;
        private final PlacedFeature placed;
        private final List<PlacementModifier> modifiers;
        private int next;

        Builder(ColumnFeaturePlan plan, int step, int feature, PlacedFeature placed) {
            this.plan = plan;
            this.step = step;
            this.feature = feature;
            this.placed = placed;
            this.modifiers = placed.placement();
        }

        /** Depth first, as vanilla's lazily flat-mapped stream consumes the feature random. */
        void expand(PlacementContext context, WorldgenRandom random, BlockPos pos, int at, boolean anchored) {
            if (at == this.modifiers.size() || !COLUMN_MODIFIERS.contains(this.modifiers.get(at).getClass())) {
                Candidate candidate = new Candidate(this.step, this.feature, this.next++, this.placed, pos, at);
                if (anchored) {
                    this.plan.anchored.computeIfAbsent(SectionPos.blockToSectionCoord(pos.getY()), ignored -> new ArrayList<>())
                            .add(candidate);
                    this.plan.candidates++;
                } else {
                    this.plan.unanchored.add(candidate);
                }
                return;
            }
            PlacementModifier modifier = this.modifiers.get(at);
            boolean height = anchored || HEIGHT_MODIFIERS.contains(modifier.getClass());
            Iterator<BlockPos> positions = modifier.getPositions(context, random, pos).iterator();
            while (positions.hasNext()) {
                BlockPos position = positions.next();
                if (modifier.getClass() == HeightRangePlacement.class && DeepBands.active() && DeepBands.repeats(position.getY())) {
                    this.plan.deep.add(new Candidate(this.step, this.feature, this.next++, this.placed, position, at + 1));
                }
                this.expand(context, random, position, at + 1, height);
            }
        }
    }
}
