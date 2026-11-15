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
import com.maxy.section.SectionRuntime;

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

        this.placeStructures(targetChunk, structuresByStep, stepCount);
        this.placeFeatures(targetChunk, featuresPerStep);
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
        BoundingBox targetBox = this.region.targetSectionBox();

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
        int minBuildHeight = this.session.chunk().getMinBuildHeight();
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
                feature.placeWithBiomeCheck(
                        this.region, this.session.generator(), random, origin);
                this.featurePlacements++;
            }
        }
    }

    public Set<Holder<Biome>> decorationBiomes() {
        return this.decorationBiomes(this.session.chunk().getPos());
    }

    private Set<Holder<Biome>> decorationBiomes(ChunkPos targetChunk) {
        ColumnGenerationContext column = this.session.column();
        if (column.columnKey() != targetChunk.toLong()) {
            return this.sampleDecorationBiomes(targetChunk);
        }

        return column.computeIfAbsent(DECORATION_BIOMES_CACHE_KEY, () -> this.sampleDecorationBiomes(targetChunk));
    }

    private Set<Holder<Biome>> sampleDecorationBiomes(ChunkPos targetChunk) {
        Set<Holder<Biome>> biomes = new ObjectArraySet<>();
        SectionRuntime runtime = SectionRuntime.get(this.session.level());
        int sectionMinY = SectionPos.sectionToBlockCoord(this.session.sectionY());
        int sectionQuartY = QuartPos.fromBlock(sectionMinY + 8);

        for (int offsetX = -1; offsetX <= 1; offsetX++) {
            for (int offsetZ = -1; offsetZ <= 1; offsetZ++) {
                ChunkPos columnPos = new ChunkPos(targetChunk.x + offsetX, targetChunk.z + offsetZ);
                ColumnMetadata metadata = runtime == null
                                || runtime.getColumnStore(columnPos.toLong()) == null
                        ? null
                        : runtime.peekColumnMetadata(columnPos.toLong());
                if (metadata == null) {
                    metadata = ColumnMetadata.generate(
                            this.session.level(),
                            columnPos,
                            this.session.generator(),
                            this.session.randomState());
                }

                for (int z = 0; z < ColumnMetadata.COLUMN_WIDTH; z++) {
                    for (int x = 0; x < ColumnMetadata.COLUMN_WIDTH; x++) {
                        Holder<Biome> surfaceBiome = metadata.surfaceBiome(x, z);
                        if (surfaceBiome != null) {
                            biomes.add(surfaceBiome);
                        }

                        int blockX = columnPos.getMinBlockX() + x;
                        int blockZ = columnPos.getMinBlockZ() + z;
                        biomes.add(this.session.generator()
                                .getBiomeSource()
                                .getNoiseBiome(
                                        QuartPos.fromBlock(blockX),
                                        sectionQuartY,
                                        QuartPos.fromBlock(blockZ),
                                        this.session.randomState().sampler()));
                    }
                }
            }
        }

        biomes.retainAll(this.session.generator().getBiomeSource().possibleBiomes());
        return Collections.unmodifiableSet(biomes);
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
