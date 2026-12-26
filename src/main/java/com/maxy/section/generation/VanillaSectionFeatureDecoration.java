package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Optional;

import com.maxy.mixin.CountOnEveryLayerAccessor;
import com.maxy.world.DeepBands;
import com.maxy.world.FeatureContexts;

import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature;
import net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * Section-scoped equivalent of {@link ChunkGenerator#applyBiomeDecoration}.
 *
 * <p>Structures are placed through {@link StructureStart#placeInChunk} with a bounding box clipped
 * to the target section. Features are split in two: the column's placement modifiers that do not
 * read blocks run once per column ({@link ColumnFeaturePlan}); each section runs the rest of the
 * chains for the candidates it owns and places them ({@link #placeFeatures}). Each vanilla write is
 * routed by owning section, so the target section receives its own writes immediately and every
 * write for another section is published to that section's deferred ledger.</p>
 */
public final class VanillaSectionFeatureDecoration {
    private static final Map<ChunkGenerator, List<FeatureSorter.StepFeatureData>> FEATURES_PER_STEP =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Registry<Structure>, Map<Integer, List<Structure>>> STRUCTURES_BY_STEP =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<ChunkGenerator, Map<Holder<Biome>, Set<PlacedFeature>>> BIOME_FEATURES =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final int CHUNK_BIOME_CACHE_SIZE = 4096;
    private static final Map<ChunkBiomeKey, Set<Holder<Biome>>> CHUNK_BIOMES =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final VanillaSectionGenerationSession session;
    private final VanillaSectionStructureIndex structures;
    private final VanillaSectionFeatureRegion region;
    private final StructureManager structureManager;
    private final boolean generateStructures;
    private int featurePlacements;
    private int structurePlacements;
    private int structureIntersections;

    public VanillaSectionFeatureDecoration(
            VanillaSectionGenerationSession session,
            VanillaSectionStructureIndex structures,
            VanillaSectionFeatureRegion region,
            boolean generateStructures) {
        this.session = session;
        this.structures = structures;
        this.region = region;
        this.generateStructures = generateStructures;
        this.structureManager = this.createStructureManager();
    }

    public void decorate() {
        ChunkPos targetChunk = this.session.chunk().getPos();
        List<FeatureSorter.StepFeatureData> featuresPerStep = featuresPerStep(this.session.generator());
        int stepCount = Math.max(GenerationStep.Decoration.values().length, featuresPerStep.size());
        Registry<Structure> structureRegistry = this.session.level()
                .registryAccess()
                .registryOrThrow(Registries.STRUCTURE);
        Map<Integer, List<Structure>> structuresByStep = structuresByStep(structureRegistry);

        // Section-band pass: features place only positions inside this section, structures are
        // clipped to it, afterPlace runs once per column (see SectionDecorationContext).
        long decorationSeed = new WorldgenRandom(new XoroshiroRandomSource(0L)).setDecorationSeed(
                this.session.seed(), targetChunk.getMinBlockX(), targetChunk.getMinBlockZ());
        SectionDecorationContext.begin(
                SectionPos.sectionToBlockCoord(this.session.sectionY()),
                decorationSeed,
                this.region.targetSectionBox());
        long start = GenerationTimings.start();
        try {
            long structuresStart = GenerationTimings.start();
            this.placeStructures(targetChunk, structuresByStep, stepCount);
            GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.FEATURE_STRUCTURES, structuresStart);
            this.placeFeatures(targetChunk, featuresPerStep);
        } finally {
            SectionDecorationContext.end();
            GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.FEATURES, start);
        }
    }

    public int featurePlacements() {
        return this.featurePlacements;
    }

    public int structurePlacements() {
        return this.structurePlacements;
    }

    public int structureIntersections() {
        return this.structureIntersections;
    }

    private void placeStructures(
            ChunkPos targetChunk,
            Map<Integer, List<Structure>> structuresByStep,
            int stepCount) {
        if (!this.generateStructures) {
            return;
        }

        WorldgenRandom random =
                new WorldgenRandom(new XoroshiroRandomSource(net.minecraft.world.level.levelgen.RandomSupport.generateUniqueSeed()));
        long decorationSeed = random.setDecorationSeed(
                this.session.seed(), targetChunk.getMinBlockX(), targetChunk.getMinBlockZ());
        int sectionMinY = SectionPos.sectionToBlockCoord(this.session.sectionY());
        BoundingBox targetBox = new BoundingBox(
                targetChunk.getMinBlockX(), sectionMinY, targetChunk.getMinBlockZ(),
                targetChunk.getMaxBlockX(), sectionMinY + 15, targetChunk.getMaxBlockZ());
        SectionDecorationContext context = SectionDecorationContext.current();
        int minSection = this.session.level().getMinSection();
        int maxSection = this.session.level().getMaxSection() - 1;

        for (int step = 0; step < stepCount; step++) {
            List<Structure> structures = structuresByStep.getOrDefault(step, List.of());
            int structureIndex = 0;
            for (Structure structure : structures) {
                random.setFeatureSeed(decorationSeed, structureIndex, step);
                for (StructureStart start : this.structures.startsForStructure(structure)) {
                    if (!start.isValid() || !start.getBoundingBox().intersects(targetBox)) {
                        continue;
                    }

                    this.structureIntersections++;
                    if (context != null) {
                        int ownerSection = Math.max(minSection, Math.min(maxSection,
                                SectionPos.blockToSectionCoord(start.getBoundingBox().minY())));
                        context.beginStructure(ownerSection == this.session.sectionY());
                    }
                    start.placeInChunk(
                            this.region,
                            this.structureManager,
                            this.session.generator(),
                            random,
                            targetBox,
                            targetChunk);
                    this.structurePlacements++;
                }
                structureIndex++;
            }
        }
    }

    /**
     * Places this section's share of the column's features. The column plan (built once per column,
     * ColumnFeaturePlan) gives the candidates; this section runs the rest of their modifier chains
     * on its CARVERS-stage neighbourhood and places them: its own candidates, the unanchored ones
     * (kept only in its band) and its band's deep copies, in vanilla's feature order. Each candidate
     * has its own random, so no outcome depends on another candidate or on which sections exist.
     * Nothing here grows with the column's height.
     */
    private void placeFeatures(
            ChunkPos targetChunk,
            List<FeatureSorter.StepFeatureData> featuresPerStep) {
        ChunkGenerator generator = this.session.generator();
        long planStart = GenerationTimings.start();
        ColumnFeaturePlan plan;
        try {
            plan = requestPlan(this.session).join();
        } catch (java.util.concurrent.CompletionException exception) {
            throw exception.getCause() instanceof RuntimeException runtime ? runtime : exception;
        }
        GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.FEATURE_PLAN_WAIT, planStart);
        long setupStart = GenerationTimings.start();
        long decorationSeed = new WorldgenRandom(new XoroshiroRandomSource(0L)).setDecorationSeed(
                this.session.seed(), targetChunk.getMinBlockX(), targetChunk.getMinBlockZ());
        int sectionY = this.session.sectionY();
        int bandMin = SectionPos.sectionToBlockCoord(sectionY);
        int bandMax = bandMin + 15;
        int levelMinY = this.session.level().getMinBuildHeight();
        // The deep band this section lies in (1 = right below vanilla's [-64, 0)); 0 = not in one.
        int deepBand = Math.max(0, -Math.floorDiv(bandMin, DeepBands.BAND) - 1);

        // Vanilla iterates only the features of the biomes around the chunk; a candidate of a
        // feature no biome around this band lists cannot pass its biome filter here (or, without a
        // filter, is not present). Skipping those up front is most of the section's saving.
        Set<PlacedFeature> bandFeatures = this.bandFeatures();
        List<Job> jobs = new ArrayList<>();
        List<FeatureSorter.StepFeatureData> steps = plan.featuresPerStep();
        for (int step = 0; step < steps.size(); step++) {
            List<PlacedFeature> stepFeatures = steps.get(step).features();
            for (int index = 0; index < stepFeatures.size(); index++) {
                if (!bandFeatures.contains(stepFeatures.get(index))) {
                    continue;
                }
                // Expanded the first time any section of the column needs it.
                ColumnFeaturePlan.Features features = plan.feature(step, index);
                for (ColumnFeaturePlan.Candidate candidate : features.anchored(sectionY)) {
                    jobs.add(new Job(candidate, candidate.pos(), 0L, false));
                }
                for (ColumnFeaturePlan.Candidate candidate : features.unanchored()) {
                    jobs.add(new Job(candidate, candidate.pos(), 1L + sectionY, true));
                }
                if (deepBand >= 1) {
                    for (ColumnFeaturePlan.Candidate candidate : features.deep()) {
                        int copies = DeepBands.bandCopies(candidate.density(), copyHash(decorationSeed, candidate, deepBand));
                        if (copies == 0) {
                            continue;
                        }
                        RandomSource copyRandom = candidateRandom(decorationSeed, candidate, Long.MIN_VALUE + deepBand);
                        for (int copyIndex = 0; copyIndex < copies; copyIndex++) {
                            BlockPos copy = DeepBands.copy(candidate.pos(), deepBand, copyRandom);
                            if (copy.getY() >= bandMin && copy.getY() <= bandMax && copy.getY() >= levelMinY) {
                                jobs.add(new Job(candidate, copy, -1L - deepBand * 1024L - copyIndex, false));
                            }
                        }
                    }
                }
            }
        }
        jobs.sort(JOB_ORDER);
        GenerationTimings.record(GenerationTimings.Path.SECTION, GenerationTimings.Stage.FEATURE_SETUP, setupStart);

        SectionDecorationContext context = SectionDecorationContext.current();
        DeepBands.lazily(() -> {
            // One feature's jobs at a time, in its context (FeatureContexts) and with one placement context.
            for (int first = 0; first < jobs.size(); ) {
                PlacedFeature placed = jobs.get(first).candidate().placed();
                int end = first;
                while (end < jobs.size() && jobs.get(end).candidate().placed() == placed) {
                    end++;
                }
                List<Job> group = jobs.subList(first, end);
                first = end;
                long groupStart = System.nanoTime();
                ConfiguredFeature<?, ?> feature = placed.feature().value();
                boolean everySection = feature.feature() instanceof SnowAndFreezeFeature;
                PlacementContext placement = new PlacementContext(this.region, generator, Optional.of(placed));
                List<BlockPos> positions = new ArrayList<>();
                FeatureContexts.run(placed, generator, levelMinY, group.get(0).pos(), false, ignored -> {
                    for (Job job : group) {
                        RandomSource random = candidateRandom(decorationSeed, job.candidate(), job.salt());
                        positions.clear();
                        BlockPos start = job.candidate().surface() == null ? job.pos()
                                : this.region.onLiveSurface(job.candidate().surface(), job.candidate().surfaceY(), job.pos());
                        rest(placement, random, start, job.candidate().rest(), bandMin, bandMax, positions);
                        for (BlockPos position : positions) {
                            if (job.bandOnly() && !everySection && (position.getY() < bandMin || position.getY() > bandMax)) {
                                continue;
                            }
                            if (context != null) {
                                context.enterPlacement();
                            }
                            try {
                                feature.place(this.region, generator, random, position);
                            } finally {
                                if (context != null) {
                                    context.exitPlacement();
                                }
                            }
                            this.featurePlacements++;
                        }
                    }
                    return null;
                });
                FeatureCosts.record(FeatureCosts.Path.SECTION, placed, groupStart);
            }
            return null;
        });
    }

    /** The placed features of the biomes around this section's band (decorationBiomes), every step. */
    private Set<PlacedFeature> bandFeatures() {
        Set<Holder<Biome>> biomes = this.decorationBiomes(this.session.chunk().getPos());
        if (biomes.isEmpty()) {
            return Set.of();
        }
        Map<Holder<Biome>, Set<PlacedFeature>> perBiome = biomeFeatures(this.session.generator());
        if (biomes.size() == 1) {
            Holder<Biome> only = biomes.iterator().next();
            return perBiome.computeIfAbsent(only, biome -> computeBiomeFeatures(this.session.generator(), biome));
        }
        Set<PlacedFeature> features = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Holder<Biome> biome : biomes) {
            features.addAll(perBiome.computeIfAbsent(biome, b -> computeBiomeFeatures(this.session.generator(), b)));
        }
        return features;
    }

    private static Map<Holder<Biome>, Set<PlacedFeature>> biomeFeatures(ChunkGenerator generator) {
        synchronized (BIOME_FEATURES) {
            return BIOME_FEATURES.computeIfAbsent(generator, ignored -> new java.util.concurrent.ConcurrentHashMap<>());
        }
    }

    private static Set<PlacedFeature> computeBiomeFeatures(ChunkGenerator generator, Holder<Biome> biome) {
        Set<PlacedFeature> features = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var step : generator.getBiomeGenerationSettings(biome).features()) {
            for (Holder<PlacedFeature> feature : step) {
                features.add(feature.value());
            }
        }
        return features;
    }

    private static Map<Integer, List<Structure>> structuresByStep(Registry<Structure> registry) {
        synchronized (STRUCTURES_BY_STEP) {
            return STRUCTURES_BY_STEP.computeIfAbsent(
                    registry,
                    key -> key.stream().collect(Collectors.groupingBy(structure -> structure.step().ordinal())));
        }
    }

    /** The column's feature plan, started by the first section of the column that asks (see ColumnFeaturePlan#request). */
    public static java.util.concurrent.CompletableFuture<ColumnFeaturePlan> requestPlan(VanillaSectionGenerationSession session) {
        return ColumnFeaturePlan.request(session.level(), session.column(), session.generator(), session.seed(),
                session.chunk().getPos(), () -> featuresPerStep(session.generator()));
    }

    /** A candidate this section runs: its position (a deep copy's own), its random salt, whether only its band counts. */
    private record Job(ColumnFeaturePlan.Candidate candidate, BlockPos pos, long salt, boolean bandOnly) {
    }

    private static final Comparator<Job> JOB_ORDER = Comparator
            .comparingInt((Job job) -> job.candidate().step())
            .thenComparingInt(job -> job.candidate().feature())
            .thenComparingInt(job -> job.candidate().index())
            .thenComparingLong(Job::salt);

    /** How many copies a deep seed has in a band: decided by a hash of the seed and the band, the same in every section. */
    private static long copyHash(long decorationSeed, ColumnFeaturePlan.Candidate candidate, int band) {
        long seed = RandomSupport.mixStafford13(decorationSeed + candidate.step());
        seed = RandomSupport.mixStafford13(seed + candidate.feature());
        seed = RandomSupport.mixStafford13(seed + candidate.index());
        return RandomSupport.mixStafford13(seed + 0x5DEECE66DL * band);
    }

    private static RandomSource candidateRandom(long decorationSeed, ColumnFeaturePlan.Candidate candidate, long salt) {
        long seed = RandomSupport.mixStafford13(decorationSeed + candidate.step());
        seed = RandomSupport.mixStafford13(seed + candidate.feature());
        seed = RandomSupport.mixStafford13(seed + candidate.index());
        return new WorldgenRandom(new XoroshiroRandomSource(RandomSupport.mixStafford13(seed + salt)));
    }

    /** The rest of a candidate's modifier chain from {@code at}, depth first like vanilla's stream. */
    private static void rest(PlacementContext context, RandomSource random, BlockPos pos, int at, int bandMin, int bandMax,
            List<BlockPos> out) {
        List<PlacementModifier> modifiers = context.topFeature().orElseThrow().placement();
        if (at == modifiers.size()) {
            out.add(pos);
            return;
        }
        PlacementModifier modifier = modifiers.get(at);
        Iterator<BlockPos> positions = modifier.getClass() == CountOnEveryLayerPlacement.class
                ? layersInBand(context, random, pos, ((CountOnEveryLayerAccessor) modifier).maxy$count(), bandMin, bandMax).iterator()
                : modifier.getPositions(context, random, pos).iterator();
        while (positions.hasNext()) {
            rest(context, random, positions.next(), at + 1, bandMin, bandMax, out);
        }
    }

    /**
     * {@code count_on_every_layer} on this section's band: vanilla's algorithm (layer i = the i-th
     * ground under air from the top), with layers counted from the band's top instead of the
     * column's, so a section never scans the whole column.
     */
    private static List<BlockPos> layersInBand(PlacementContext context, RandomSource random, BlockPos pos, IntProvider count,
            int bandMin, int bandMax) {
        List<BlockPos> positions = new ArrayList<>();
        int bottom = Math.max(bandMin, context.getMinBuildHeight() + 1);
        int layer = 0;
        boolean found;
        do {
            found = false;
            for (int j = 0; j < count.sample(random); j++) {
                int x = random.nextInt(16) + pos.getX();
                int z = random.nextInt(16) + pos.getZ();
                int top = Math.min(context.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), bandMax + 1);
                int y = groundInBand(context, x, top, z, layer, bottom);
                if (y != Integer.MAX_VALUE) {
                    positions.add(new BlockPos(x, y, z));
                    found = true;
                }
            }
            layer++;
        } while (found);
        return positions;
    }

    private static int groundInBand(PlacementContext context, int x, int top, int z, int layer, int bottom) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, top, z);
        BlockState above = context.getBlockState(cursor);
        int seen = 0;
        for (int y = top; y >= bottom; y--) {
            cursor.setY(y - 1);
            BlockState below = context.getBlockState(cursor);
            if (!emptyForLayers(below) && emptyForLayers(above) && !below.is(Blocks.BEDROCK)) {
                if (seen == layer) {
                    return y;
                }
                seen++;
            }
            above = below;
        }
        return Integer.MAX_VALUE;
    }

    private static boolean emptyForLayers(BlockState state) {
        return state.isAir() || state.is(Blocks.WATER) || state.is(Blocks.LAVA);
    }

    public Set<Holder<Biome>> decorationBiomes() {
        return this.decorationBiomes(this.session.chunk().getPos());
    }

    /**
     * Biomes whose features this section iterates. With section-band placement every placed origin
     * lies in this section and passes vanilla's biome filter at that origin, so the biomes of the
     * band (one quart of margin for the biome zoom) across the 3x3 chunks give the same result as
     * the whole column's set, which sampled ~14k quarts per column and made parallel sections wait
     * on each other. Lookups go through the shared lock-free quart cache.
     */
    private Set<Holder<Biome>> decorationBiomes(ChunkPos targetChunk) {
        if (!(this.session.generator() instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator)) {
            return this.sampleDecorationBiomes(targetChunk);
        }
        int sectionY = this.session.sectionY();
        int bandMinQuart = (sectionY << 2) - 1;
        int bandMaxQuart = bandMinQuart + 5;
        int[] noiseRange = this.decorationQuartRange();
        int minQuartY = Math.max(bandMinQuart, noiseRange[0]);
        int maxQuartY = Math.min(bandMaxQuart, noiseRange[1]);
        Set<Holder<Biome>> biomes = new ObjectArraySet<>();
        int targetX = targetChunk.x;
        int targetZ = targetChunk.z;
        int minSectionY = minQuartY >> 2;
        int maxSectionY = maxQuartY >> 2;
        for (int sy = minSectionY; sy <= maxSectionY; sy++) {
            int qyStart = Math.max(minQuartY, sy << 2);
            int qyEnd = Math.min(maxQuartY, (sy << 2) + 3);
            boolean fullSectionY = (qyStart == (sy << 2)) && (qyEnd == (sy << 2) + 3);
            for (int dz = -1; dz <= 1; dz++) {
                int sz = targetZ + dz;
                int baseQz = sz << 2;
                for (int dx = -1; dx <= 1; dx++) {
                    int sx = targetX + dx;
                    net.minecraft.world.level.chunk.LevelChunkSection section =
                            this.region.peekBiomeSection(sx, sy, sz);
                    if (section != null) {
                        if (fullSectionY) {
                            section.getBiomes().getAll(biomes::add);
                        } else {
                            for (int qy = qyStart; qy <= qyEnd; qy++) {
                                int ly = qy & 3;
                                for (int lz = 0; lz < 4; lz++) {
                                    for (int lx = 0; lx < 4; lx++) {
                                        biomes.add(section.getNoiseBiome(lx, ly, lz));
                                    }
                                }
                            }
                        }
                    } else {
                        int baseQx = sx << 2;
                        for (int qy = qyStart; qy <= qyEnd; qy++) {
                            for (int lz = 0; lz < 4; lz++) {
                                for (int lx = 0; lx < 4; lx++) {
                                    biomes.add(this.session.biomeAtQuart(baseQx + lx, qy, baseQz + lz));
                                }
                            }
                        }
                    }
                }
            }
        }
        biomes.retainAll(this.session.generator().getBiomeSource().possibleBiomes());
        return Collections.unmodifiableSet(biomes);
    }

    /**
     * Vanilla {@code applyBiomeDecoration} decorates with every biome stored in the 3x3 chunk
     * neighbourhood across the column height ({@code getSections()[*].getBiomes().getAll}). For
     * generators without a noise range (flat, debug) this samples the vanilla quart grid over the
     * generator's range,
     * i.e. the range that holds terrain, so the cost is bounded by the noise height rather than the
     * configured level height. Per-chunk results are shared between neighbouring columns.
     */
    private Set<Holder<Biome>> sampleDecorationBiomes(ChunkPos targetChunk) {
        int[] quartRange = this.decorationQuartRange();
        Set<Holder<Biome>> biomes = new ObjectArraySet<>();
        for (int offsetX = -1; offsetX <= 1; offsetX++) {
            for (int offsetZ = -1; offsetZ <= 1; offsetZ++) {
                biomes.addAll(this.chunkBiomes(
                        new ChunkPos(targetChunk.x + offsetX, targetChunk.z + offsetZ),
                        quartRange[0],
                        quartRange[1]));
            }
        }

        biomes.retainAll(this.session.generator().getBiomeSource().possibleBiomes());
        return Collections.unmodifiableSet(biomes);
    }

    /** Inclusive quart-Y range {@code [min, max]} sampled for decoration biomes. */
    private int[] decorationQuartRange() {
        net.minecraft.server.level.ServerLevel level = this.session.level();
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight() - 1;
        if (this.session.generator() instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator noise) {
            net.minecraft.world.level.levelgen.NoiseSettings settings =
                    noise.generatorSettings().value().noiseSettings();
            minY = Math.max(minY, settings.minY());
            maxY = Math.min(maxY, settings.minY() + settings.height() - 1);
        } else {
            // Flat/debug sources have no noise range; keep the target section band.
            minY = SectionPos.sectionToBlockCoord(this.session.sectionY());
            maxY = minY + 15;
        }
        if (maxY < minY) {
            int sectionMin = SectionPos.sectionToBlockCoord(this.session.sectionY());
            minY = sectionMin;
            maxY = sectionMin + 15;
        }
        return new int[] {QuartPos.fromBlock(minY), QuartPos.fromBlock(maxY)};
    }

    private Set<Holder<Biome>> chunkBiomes(ChunkPos chunkPos, int minQuartY, int maxQuartY) {
        net.minecraft.world.level.biome.BiomeSource source = this.session.generator().getBiomeSource();
        net.minecraft.world.level.biome.Climate.Sampler sampler = this.session.randomState().sampler();
        ChunkBiomeKey key = new ChunkBiomeKey(source, sampler, chunkPos.toLong(), minQuartY, maxQuartY);
        if (CHUNK_BIOMES.size() > CHUNK_BIOME_CACHE_SIZE) {
            // ponytail: wholesale clear instead of LRU, so the cache can compute atomically.
            CHUNK_BIOMES.clear();
        }
        // Atomic: parallel workers placing features for neighbouring sections ask for the same
        // chunk at once; each used to sample all of it again.
        return CHUNK_BIOMES.computeIfAbsent(key, ignored -> this.sampleChunkBiomes(source, sampler, chunkPos, minQuartY, maxQuartY));
    }

    private static Set<Holder<Biome>> sampleChunkBiomes(
            net.minecraft.world.level.biome.BiomeSource source,
            net.minecraft.world.level.biome.Climate.Sampler sampler,
            ChunkPos chunkPos,
            int minQuartY,
            int maxQuartY) {
        Set<Holder<Biome>> biomes = new ObjectArraySet<>();
        int minQuartX = QuartPos.fromBlock(chunkPos.getMinBlockX());
        int minQuartZ = QuartPos.fromBlock(chunkPos.getMinBlockZ());
        for (int quartY = minQuartY; quartY <= maxQuartY; quartY++) {
            for (int quartZ = 0; quartZ < 4; quartZ++) {
                for (int quartX = 0; quartX < 4; quartX++) {
                    biomes.add(source.getNoiseBiome(minQuartX + quartX, quartY, minQuartZ + quartZ, sampler));
                }
            }
        }

        return Collections.unmodifiableSet(biomes);
    }

    private record ChunkBiomeKey(Object source, Object sampler, long chunkKey, int minQuartY, int maxQuartY) {
        @Override
        public boolean equals(Object other) {
            return other instanceof ChunkBiomeKey key
                    && key.source == this.source
                    && key.sampler == this.sampler
                    && key.chunkKey == this.chunkKey
                    && key.minQuartY == this.minQuartY
                    && key.maxQuartY == this.maxQuartY;
        }

        @Override
        public int hashCode() {
            int result = System.identityHashCode(this.source);
            result = 31 * result + System.identityHashCode(this.sampler);
            result = 31 * result + Long.hashCode(this.chunkKey);
            result = 31 * result + this.minQuartY;
            return 31 * result + this.maxQuartY;
        }
    }

    private StructureManager createStructureManager() {
        WorldOptions options = worldOptions(this.session.level());
        return new StructureManager(this.region, options, null) {
            @Override
            public List<StructureStart> startsForStructure(SectionPos sectionPos, Structure structure) {
                return VanillaSectionFeatureDecoration.this.structures.startsForStructure(structure);
            }

            @Override
            public List<StructureStart> startsForStructure(
                    ChunkPos chunkPos, Predicate<Structure> structurePredicate) {
                List<StructureStart> result = new ArrayList<>();
                for (Structure structure : VanillaSectionFeatureDecoration.this.structures.structures()) {
                    if (!structurePredicate.test(structure)) {
                        continue;
                    }
                    result.addAll(VanillaSectionFeatureDecoration.this.structures.startsForStructure(structure));
                }
                return result;
            }

            @Override
            public boolean shouldGenerateStructures() {
                return VanillaSectionFeatureDecoration.this.generateStructures;
            }

            @Override
            public StructureStart getStructureAt(BlockPos pos, Structure structure) {
                for (StructureStart start : VanillaSectionFeatureDecoration.this.structures.startsForStructure(structure)) {
                    if (start.getBoundingBox().isInside(pos)) {
                        return start;
                    }
                }
                return StructureStart.INVALID_START;
            }

            @Override
            public boolean hasAnyStructureAt(BlockPos pos) {
                for (Structure structure : VanillaSectionFeatureDecoration.this.structures.structures()) {
                    for (StructureStart start : VanillaSectionFeatureDecoration.this.structures.startsForStructure(structure)) {
                        if (start.getBoundingBox().isInside(pos)) {
                            return true;
                        }
                    }
                }
                return false;
            }

            @Override
            public Map<Structure, LongSet> getAllStructuresAt(BlockPos pos) {
                Map<Structure, LongSet> result = new LinkedHashMap<>();
                for (Structure structure : VanillaSectionFeatureDecoration.this.structures.structures()) {
                    for (StructureStart start : VanillaSectionFeatureDecoration.this.structures.startsForStructure(structure)) {
                        if (start.getBoundingBox().isInside(pos)) {
                            result.put(structure, VanillaSectionFeatureDecoration.this.structures.referencesForStructure(structure));
                            break;
                        }
                    }
                }
                return result;
            }
        };
    }

    private static WorldOptions worldOptions(net.minecraft.server.level.ServerLevel level) {
        MinecraftServer server = level.getServer();
        return server == null ? WorldOptions.defaultWithRandomSeed() : server.getWorldData().worldGenOptions();
    }

    private static List<FeatureSorter.StepFeatureData> featuresPerStep(ChunkGenerator generator) {
        synchronized (FEATURES_PER_STEP) {
            return FEATURES_PER_STEP.computeIfAbsent(
                    generator,
                    key -> FeatureSorter.buildFeaturesPerStep(
                            List.copyOf(key.getBiomeSource().possibleBiomes()),
                            biome -> key.getBiomeGenerationSettings(biome).features(),
                            true));
        }
    }
}
