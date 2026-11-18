package com.maxy.section.generation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import it.unimi.dsi.fastutil.ints.IntArraySet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * Section-scoped equivalent of {@link ChunkGenerator#applyBiomeDecoration}.
 *
 * <p>Structures are placed through {@link StructureStart#placeInChunk} with a bounding box clipped
 * to the target section. Features are placed through vanilla {@link PlacedFeature#placeWithBiomeCheck}
 * once for the target chunk origin, matching vanilla {@code applyBiomeDecoration}, while the biome
 * set still covers the full 3x3 chunk neighbourhood. Each vanilla write is routed by owning
 * section, so the target section receives its own writes immediately and every write for another
 * section is published to that section's deferred ledger.</p>
 */
public final class VanillaSectionFeatureDecoration {
    private static final Map<ChunkGenerator, List<FeatureSorter.StepFeatureData>> FEATURES_PER_STEP =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final long DECORATION_BIOMES_CACHE_KEY = Long.MIN_VALUE + 1L;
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
        Map<Integer, List<Structure>> structuresByStep = structureRegistry.stream()
                .collect(Collectors.groupingBy(structure -> structure.step().ordinal()));

        // Section-band pass: features place only positions inside this section, structures are
        // clipped to it, afterPlace runs once per column (see SectionDecorationContext).
        long decorationSeed = new WorldgenRandom(new XoroshiroRandomSource(0L)).setDecorationSeed(
                this.session.seed(), targetChunk.getMinBlockX(), targetChunk.getMinBlockZ());
        SectionDecorationContext.begin(
                SectionPos.sectionToBlockCoord(this.session.sectionY()),
                decorationSeed,
                this.region.targetSectionBox());
        long start = System.nanoTime();
        try {
            this.placeStructures(targetChunk, structuresByStep, stepCount);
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

    private void placeFeatures(
            ChunkPos targetChunk,
            List<FeatureSorter.StepFeatureData> featuresPerStep) {
        Set<Holder<Biome>> biomes = this.decorationBiomes(targetChunk);
        // Vanilla decorates from the level's bottom section origin. A fresh section-bounded
        // column reports the target section as its build bottom, so use the level directly.
        int minBuildHeight = this.session.level().getMinBuildHeight();
        BlockPos origin = new BlockPos(
                targetChunk.getMinBlockX(), minBuildHeight, targetChunk.getMinBlockZ());
        WorldgenRandom random = new WorldgenRandom(
                new XoroshiroRandomSource(net.minecraft.world.level.levelgen.RandomSupport.generateUniqueSeed()));
        long decorationSeed = random.setDecorationSeed(
                this.session.seed(), targetChunk.getMinBlockX(), targetChunk.getMinBlockZ());

        for (int step = 0; step < featuresPerStep.size(); step++) {
            FeatureSorter.StepFeatureData stepData = featuresPerStep.get(step);
            IntSet indexes = new IntArraySet();
            for (Holder<Biome> biome : biomes) {
                BiomeGenerationSettings settings =
                        this.session.generator().getBiomeGenerationSettings(biome);
                List<HolderSet<PlacedFeature>> featureSets = settings.features();
                if (step >= featureSets.size()) {
                    continue;
                }

                for (Holder<PlacedFeature> feature : featureSets.get(step)) {
                    int index = stepData.indexMapping().applyAsInt(feature.value());
                    if (index >= 0 && index < stepData.features().size()) {
                        indexes.add(index);
                    }
                }
            }

            int[] featureIndexes = indexes.toIntArray();
            Arrays.sort(featureIndexes);
            for (int featureIndex : featureIndexes) {
                PlacedFeature feature = stepData.features().get(featureIndex);
                random.setFeatureSeed(decorationSeed, featureIndex, step);
                SectionDecorationContext context = SectionDecorationContext.current();
                if (context != null) {
                    context.beginFeature(step, featureIndex);
                }
                feature.placeWithBiomeCheck(
                        this.region, this.session.generator(), random, origin);
                this.featurePlacements++;
            }
        }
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
        int bandMinQuart = QuartPos.fromBlock(SectionPos.sectionToBlockCoord(this.session.sectionY())) - 1;
        int bandMaxQuart = bandMinQuart + 4 + 1;
        int[] noiseRange = this.decorationQuartRange();
        int minQuartY = Math.max(bandMinQuart, noiseRange[0]);
        int maxQuartY = Math.min(bandMaxQuart, noiseRange[1]);
        Set<Holder<Biome>> biomes = new ObjectArraySet<>();
        int minQuartX = QuartPos.fromBlock(targetChunk.getMinBlockX()) - 4;
        int minQuartZ = QuartPos.fromBlock(targetChunk.getMinBlockZ()) - 4;
        for (int quartY = minQuartY; quartY <= maxQuartY; quartY++) {
            for (int quartZ = minQuartZ; quartZ < minQuartZ + 12; quartZ++) {
                for (int quartX = minQuartX; quartX < minQuartX + 12; quartX++) {
                    biomes.add(SectionGenRegion.sharedBiome(
                            this.session.generator(), this.session.randomState(), quartX, quartY, quartZ));
                }
            }
        }
        biomes.retainAll(this.session.generator().getBiomeSource().possibleBiomes());
        return Collections.unmodifiableSet(biomes);
    }

    /**
     * Vanilla {@code applyBiomeDecoration} decorates with every biome stored in the 3x3 chunk
     * neighbourhood across the column height ({@code getSections()[*].getBiomes().getAll}). The
     * column feature plan runs once per column, so sampling only the Y band of whichever section
     * happened to build the plan dropped cave biomes (lush/dripstone/deep dark: moss, dripstone,
     * sculk replacing stone) when that section was near the surface, and surface biome features
     * when it was deep. This samples the vanilla quart grid over the generator's noise range,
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
