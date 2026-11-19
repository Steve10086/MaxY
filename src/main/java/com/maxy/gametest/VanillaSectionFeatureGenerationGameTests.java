package com.maxy.gametest;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import it.unimi.dsi.fastutil.ints.IntArraySet;
import it.unimi.dsi.fastutil.ints.IntSet;

import com.maxy.MaxYMod;
import com.maxy.section.SectionStatus;
import javax.annotation.Nullable;
import com.maxy.section.generation.SectionGenerationExecutor;
import com.maxy.section.generation.VanillaSectionDeferredWriteBus;
import com.maxy.section.generation.VanillaSectionFeatureDecoration;
import com.maxy.section.generation.VanillaSectionFeatureDependencyException;
import com.maxy.section.generation.VanillaSectionFeatureRegion;
import com.maxy.section.generation.VanillaSectionFinalStateSource;
import com.maxy.section.generation.VanillaSectionGenerationContextFactory;
import com.maxy.section.generation.VanillaSectionGenerationPipeline;
import com.maxy.section.generation.VanillaSectionGenerationPipeline.VanillaSectionGenerationResult;
import com.maxy.section.generation.VanillaSectionGenerationSession;
import com.maxy.section.generation.VanillaSectionStructureIndex;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.FeatureSorter;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class VanillaSectionFeatureGenerationGameTests {
    private static final List<SectionStatus> EXPECTED_STAGES = List.of(
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_REFERENCES,
            SectionStatus.NOISE,
            SectionStatus.SURFACE,
            SectionStatus.CARVERS,
            SectionStatus.FEATURES);

    private VanillaSectionFeatureGenerationGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void featuresStageRunsOncePerTargetSectionAndWritesOnlyItsWindow(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1610, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = terrainSection(generator, randomState, column);

        VanillaSectionGenerationResult result =
                generateWithFinalState(level, column, sectionY, generator, randomState);

        helper.assertTrue(
                result.stageTrace().equals(EXPECTED_STAGES),
                "Expected FEATURES to execute exactly once in order, got " + result.stageTrace());
        helper.assertTrue(result.status() == SectionStatus.FEATURES, "Expected the section to reach FEATURES");
        helper.assertTrue(
                result.featurePlacementCount() > 0,
                "Expected vanilla feature placement to run for a terrain section");
        helper.assertTrue(
                result.featureTargetWriteCount() == result.session().stageTargetWrites(),
                "Expected every FEATURES-stage target write to be counted by the feature region, got "
                        + result.featureTargetWriteCount() + " region writes and "
                        + result.session().stageTargetWrites() + " stage writes");
        helper.assertTrue(
                result.session().targetChunk().getSections().length == 1,
                "The feature stage must not materialize a full-column section array");
        long targetSectionKey = result.session().sectionPos();
        helper.assertFalse(
                result.featureDeferredWritesBySection().containsKey(targetSectionKey),
                "Deferred feature writes must never be keyed to the target section itself");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void featureBiomesCoverNoiseRangeOfThreeByThreeNeighbourhood(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var biomeRegistry = level.registryAccess().registryOrThrow(Registries.BIOME);
        Holder<Biome> lowBiome = biomeRegistry.getHolderOrThrow(Biomes.THE_VOID);
        Holder<Biome> highBiome = biomeRegistry.getHolderOrThrow(Biomes.PLAINS);
        ChunkPos chunkPos = new ChunkPos(1630, 1600);
        int targetSectionY = 16;
        int highMinQuartX = QuartPos.fromBlock(new ChunkPos(chunkPos.x + 1, chunkPos.z).getMinBlockX());
        int highMaxQuartX = highMinQuartX + 4;
        int highMinQuartY = 64;
        VerticalBandBiomeSource source = new VerticalBandBiomeSource(
                lowBiome, highBiome, highMinQuartX, highMaxQuartX, highMinQuartY);
        Holder<NoiseGeneratorSettings> settings = level.registryAccess()
                .lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        NoiseBasedChunkGenerator generator = new NoiseBasedChunkGenerator(source, settings);
        RandomState randomState = randomState(level, generator);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level, column, targetSectionY, generator, randomState);
        VanillaSectionFeatureDecoration decoration = new VanillaSectionFeatureDecoration(
                session, session.structureIndex(), session.featureRegion(), false);

        int samplesBefore = source.sampleCount();
        Set<Holder<Biome>> biomes = decoration.decorationBiomes();
        helper.assertTrue(biomes.contains(lowBiome), "Expected the target band biome in the decoration set");
        // Section-band placement: every placed origin lies in this section and passes vanilla's
        // biome filter there, so the set covers the band (+1 quart for the biome zoom) across the
        // 3x3 chunks. The high band starts at this section's band in the +x neighbour.
        helper.assertTrue(biomes.contains(highBiome), "Expected the band biome of the 3x3 neighbourhood");
        int bandSamples = source.sampleCount() - samplesBefore;
        helper.assertTrue(bandSamples <= 12 * 12 * 6,
                "Expected at most the band's 12x12x6 quarts, got " + bandSamples + " samples");

        int samplesAfterFirstScan = source.sampleCount();
        decoration.decorationBiomes();
        helper.assertTrue(source.sampleCount() == samplesAfterFirstScan,
                "Expected the shared quart cache to serve a repeat, got "
                        + (source.sampleCount() - samplesAfterFirstScan) + " extra samples");

        VanillaSectionGenerationSession deep = VanillaSectionGenerationSession.create(
                level, newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight()), 0, generator, randomState);
        Set<Holder<Biome>> deepBiomes = new VanillaSectionFeatureDecoration(
                deep, deep.structureIndex(), deep.featureRegion(), false).decorationBiomes();
        helper.assertFalse(deepBiomes.contains(highBiome),
                "A section far below the high band can place none of its features and must not iterate them");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void structureStartsReferencesAndBoundingBoxSplitAcrossSections(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1611, 1600);
        int sectionY = 8;
        int pieceMinY = SectionPos.sectionToBlockCoord(sectionY) - 16;
        int pieceMaxY = SectionPos.sectionToBlockCoord(sectionY) + 31;
        VanillaSectionGenerationPipeline pipeline = new VanillaSectionGenerationPipeline();

        VanillaSectionGenerationResult middle = generateWithStructure(
                level, chunkPos, sectionY, pieceMinY, pieceMaxY, generator, randomState);
        helper.assertTrue(
                middle.stageTrace().equals(EXPECTED_STAGES),
                "Expected structure and feature stages, got " + middle.stageTrace());
        helper.assertTrue(
                middle.structureStartCount() == 1,
                "Expected one column-eager structure start, got " + middle.structureStartCount());
        helper.assertTrue(
                middle.structureReferenceCount() >= 1,
                "Expected the structure start to be referenced, got " + middle.structureReferenceCount());
        helper.assertTrue(
                middle.structureIntersectionCount() >= 1,
                "Expected the structure bounding box to intersect the target section");
        helper.assertTrue(
                middle.structurePlacementCount() >= 1,
                "Expected the structure piece to be placed in the target section");
        helper.assertTrue(
                countBlocks(middle.section(), Blocks.GOLD_BLOCK) == 4 * 4 * 16,
                "Expected only the target-section slice of the structure, got "
                        + countBlocks(middle.section(), Blocks.GOLD_BLOCK));

        VanillaSectionGenerationResult lower = generateWithStructure(
                level, chunkPos, sectionY - 1, pieceMinY, pieceMaxY, generator, randomState);
        VanillaSectionGenerationResult upper = generateWithStructure(
                level, chunkPos, sectionY + 1, pieceMinY, pieceMaxY, generator, randomState);
        helper.assertTrue(
                countBlocks(lower.section(), Blocks.GOLD_BLOCK) == 4 * 4 * 16,
                "Expected the lower section to own its structure slice, got "
                        + countBlocks(lower.section(), Blocks.GOLD_BLOCK));
        helper.assertTrue(
                countBlocks(upper.section(), Blocks.GOLD_BLOCK) == 4 * 4 * 16,
                "Expected the upper section to own its structure slice, got "
                        + countBlocks(upper.section(), Blocks.GOLD_BLOCK));

        int materializedSections = 0;
        for (LevelChunkSection section : middle.session().chunk().getSections()) {
            if (section != null && !section.hasOnlyAir()) {
                materializedSections++;
            }
        }
        helper.assertTrue(
                materializedSections == 0,
                "Structure placement must not materialize neighbouring column sections, found "
                        + materializedSections);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void neighbourStructureStartResolvesAcrossSectionsWithoutDuplicates(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos targetPos = new ChunkPos(1620, 1600);
        ChunkPos neighbourPos = new ChunkPos(targetPos.x - 1, targetPos.z);
        int sectionY = 8;
        int pieceMinY = SectionPos.sectionToBlockCoord(sectionY) - 16;
        int pieceMaxY = SectionPos.sectionToBlockCoord(sectionY) + 31;
        BoundingBox box = new BoundingBox(
                targetPos.getMinBlockX() - 8,
                pieceMinY,
                targetPos.getMinBlockZ(),
                targetPos.getMinBlockX() + 3,
                pieceMaxY,
                targetPos.getMinBlockZ() + 3);
        Structure structure = structure(level);
        ProtoChunk neighbourColumn = newColumn(
                level, neighbourPos, level.getMinBuildHeight(), level.getHeight());
        neighbourColumn.setStartForStructure(
                structure, structureStart(structure, neighbourPos, box));
        VanillaSectionStructureIndex.ColumnStructureSource source = chunkPos ->
                chunkPos.equals(neighbourPos)
                        ? VanillaSectionStructureIndex.ColumnStructureData.from(neighbourColumn)
                        : null;

        ProtoChunk targetColumn = newColumn(
                level, targetPos, level.getMinBuildHeight(), level.getHeight());
        targetColumn.addReferenceForStructure(structure, neighbourPos.toLong());
        targetColumn.addReferenceForStructure(structure, neighbourPos.toLong());

        VanillaSectionStructureIndex targetOnly = VanillaSectionStructureIndex.from(targetColumn);
        helper.assertTrue(
                targetOnly.startCount() == 0,
                "Expected the target-only index to omit the neighbour structure start");
        VanillaSectionStructureIndex resolved = VanillaSectionStructureIndex.from(targetColumn, source);
        helper.assertTrue(
                resolved.startCount() == 1,
                "Expected one resolved neighbour structure start, got " + resolved.startCount());
        helper.assertTrue(
                resolved.referenceCount() == 1,
                "Expected one deduplicated structure reference, got " + resolved.referenceCount());
        helper.assertTrue(
                resolved.startsForStructure(structure).size() == 1,
                "Expected the neighbour start exactly once, got "
                        + resolved.startsForStructure(structure).size());
        helper.assertTrue(
                resolved.referencesForStructure(structure).contains(neighbourPos.toLong()),
                "Expected the neighbour origin chunk to remain referenced");

        VanillaSectionGenerationResult middle = generateWithNeighbourStructure(
                level, targetPos, neighbourPos, sectionY, generator, randomState, source);
        helper.assertTrue(
                middle.stageTrace().equals(EXPECTED_STAGES),
                "Expected structure and feature stages, got " + middle.stageTrace());
        helper.assertTrue(
                middle.structureStartCount() == 1,
                "Expected the resolved neighbour start in the feature index, got "
                        + middle.structureStartCount());
        helper.assertTrue(
                middle.structureReferenceCount() == 1,
                "Expected one neighbour reference, got " + middle.structureReferenceCount());
        helper.assertTrue(
                middle.structureIntersectionCount() == 1,
                "Expected exactly one neighbour structure intersection, got "
                        + middle.structureIntersectionCount());
        helper.assertTrue(
                middle.structurePlacementCount() == 1,
                "Expected exactly one neighbour structure placement, got "
                        + middle.structurePlacementCount());
        helper.assertTrue(
                countBlocks(middle.section(), Blocks.GOLD_BLOCK) == 4 * 4 * 16,
                "Expected only the target-section slice of the neighbour structure, got "
                        + countBlocks(middle.section(), Blocks.GOLD_BLOCK));

        VanillaSectionGenerationResult lower = generateWithNeighbourStructure(
                level, targetPos, neighbourPos, sectionY - 1, generator, randomState, source);
        VanillaSectionGenerationResult upper = generateWithNeighbourStructure(
                level, targetPos, neighbourPos, sectionY + 1, generator, randomState, source);
        helper.assertTrue(
                countBlocks(lower.section(), Blocks.GOLD_BLOCK) == 4 * 4 * 16,
                "Expected the lower section to own its neighbour structure slice, got "
                        + countBlocks(lower.section(), Blocks.GOLD_BLOCK));
        helper.assertTrue(
                countBlocks(upper.section(), Blocks.GOLD_BLOCK) == 4 * 4 * 16,
                "Expected the upper section to own its neighbour structure slice, got "
                        + countBlocks(upper.section(), Blocks.GOLD_BLOCK));
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void neighbourStructureResolutionIsBoundedByVanillaReferenceRadius(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ChunkPos targetPos = new ChunkPos(1621, 1600);
        int radius = VanillaSectionStructureIndex.STRUCTURE_REFERENCE_RADIUS;
        helper.assertTrue(radius == 8, "Expected the vanilla structure reference radius, got " + radius);
        ChunkPos outsidePos = new ChunkPos(targetPos.x + radius + 1, targetPos.z);
        BoundingBox box = new BoundingBox(
                targetPos.getMinBlockX(),
                0,
                targetPos.getMinBlockZ(),
                targetPos.getMinBlockX() + 3,
                15,
                targetPos.getMinBlockZ() + 3);
        Structure structure = structure(level);
        ProtoChunk outsideColumn = newColumn(
                level, outsidePos, level.getMinBuildHeight(), level.getHeight());
        outsideColumn.setStartForStructure(
                structure, structureStart(structure, outsidePos, box));
        VanillaSectionStructureIndex.ColumnStructureSource source = chunkPos ->
                chunkPos.equals(outsidePos)
                        ? VanillaSectionStructureIndex.ColumnStructureData.from(outsideColumn)
                        : null;

        ProtoChunk targetColumn = newColumn(
                level, targetPos, level.getMinBuildHeight(), level.getHeight());
        targetColumn.addReferenceForStructure(structure, outsidePos.toLong());

        VanillaSectionStructureIndex index = VanillaSectionStructureIndex.from(targetColumn, source);
        helper.assertTrue(
                index.startCount() == 0,
                "Expected the out-of-radius neighbour start to stay unresolved, got "
                        + index.startCount());
        helper.assertTrue(
                index.startsForStructure(structure).isEmpty(),
                "Expected no out-of-radius structure start");
        helper.assertTrue(
                index.referenceCount() == 1,
                "Expected the original reference to remain, got " + index.referenceCount());
        helper.assertTrue(
                index.referencesForStructure(structure).contains(outsidePos.toLong()),
                "Expected the out-of-radius chunk reference to be preserved");
        helper.succeed();
    }

    /**
     * Route B determinism: a section's FEATURES result depends only on its own CARVERS state and
     * its 3x3x3 neighbours' CARVERS snapshots. Changing every block outside that window (what a
     * different generation order or a different set of loaded sections would show) and running
     * again must give the identical section, block for block.
     */
    @GameTest(template = "empty", timeoutTicks = 1200)
    public static void sectionFeaturesAreDeterministicAndIgnoreBlocksOutsideTheWindow(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1650, 1600);
        int surfaceY = generator.getBaseHeight(
                chunkPos.getMiddleBlockX(), chunkPos.getMiddleBlockZ(),
                Heightmap.Types.WORLD_SURFACE_WG, level, randomState);
        int[] sections = {Math.max(level.getMinSection() + 1, 0), SectionPos.blockToSectionCoord(surfaceY)};
        String failure = null;
        for (int sectionY : sections) {
            LevelChunkSection first = generateFeatures(level, generator, randomState, chunkPos, sectionY, false);
            LevelChunkSection again = generateFeatures(level, generator, randomState, chunkPos, sectionY, false);
            LevelChunkSection altered = generateFeatures(level, generator, randomState, chunkPos, sectionY, true);
            failure = firstDifference(first, again, "repeat run, section " + sectionY);
            if (failure == null) {
                failure = firstDifference(first, altered, "outside-window change, section " + sectionY);
            }
            if (failure != null) {
                break;
            }
        }
        helper.assertTrue(failure == null, "Non-deterministic FEATURES: " + failure);
        helper.succeed();
    }

    private static LevelChunkSection generateFeatures(
            ServerLevel level,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            ChunkPos chunkPos,
            int sectionY,
            boolean alterOutsideWindow) {
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionFinalStateFixtures.CompleteRegion finalState = VanillaSectionFinalStateFixtures.completeRegion(
                chunkPos, column.getMinSection(), column.getMaxSection(), sectionY);
        if (alterOutsideWindow) {
            for (int dy : new int[] {-2, 2}) {
                int alteredY = SectionPos.sectionToBlockCoord(sectionY + dy);
                if (alteredY < level.getMinBuildHeight() || alteredY >= level.getMaxBuildHeight()) {
                    continue;
                }
                for (int y = alteredY; y < alteredY + 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            finalState.withBlock(
                                    new BlockPos(chunkPos.getMinBlockX() + x, y, chunkPos.getMinBlockZ() + z),
                                    ((x + y + z) & 1) == 0 ? Blocks.AIR.defaultBlockState() : Blocks.OBSIDIAN.defaultBlockState());
                        }
                    }
                }
            }
        }
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level, column, sectionY, generator, randomState, finalState);
        new VanillaSectionGenerationPipeline().generate(session, SectionStatus.EMPTY, SectionStatus.FEATURES);
        if (session.featuresDeferred()) {
            throw new IllegalStateException("FEATURES deferred for section " + sectionY + ": "
                    + session.featureDeferralReason());
        }
        return session.targetSection();
    }

    /**
     * Snow is placed by the section holding the surface, on the surface its blocks show (after
     * carvers), not by the bottom section on the NOISE-stage heightmap: the surface section of a
     * snowy column gets snow, every snow layer rests on a block, and grass under snow is snowy.
     */
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void snowIsPlacedOnTheSectionsCarvedSurface(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = null;
        int sectionY = 0;
        for (int i = 0; i < 2000 && chunkPos == null; i++) {
            ChunkPos candidate = new ChunkPos(1600 + (i % 40) * 24, 1600 + (i / 40) * 24);
            ProtoChunk column = newColumn(level, candidate, level.getMinBuildHeight(), level.getHeight());
            int surface = generator.getBaseHeight(candidate.getMiddleBlockX(), candidate.getMiddleBlockZ(),
                    Heightmap.Types.WORLD_SURFACE_WG, column, randomState);
            if (generator.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(candidate.getMiddleBlockX()),
                    QuartPos.fromBlock(surface), QuartPos.fromBlock(candidate.getMiddleBlockZ()),
                    randomState.sampler()).value().coldEnoughToSnow(
                            new BlockPos(candidate.getMiddleBlockX(), surface, candidate.getMiddleBlockZ()))) {
                chunkPos = candidate;
                sectionY = terrainSection(generator, randomState, column);
            }
        }
        helper.assertTrue(chunkPos != null, "No snowy column found");

        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionFinalStateFixtures.CompleteRegion finalState = VanillaSectionFinalStateFixtures.completeRegion(
                chunkPos, column.getMinSection(), column.getMaxSection(), sectionY);
        int above = SectionPos.sectionToBlockCoord(sectionY + 1);
        for (int y = above; y < above + 16; y++) {
            for (int x = chunkPos.getMinBlockX() - 16; x < chunkPos.getMaxBlockX() + 17; x++) {
                for (int z = chunkPos.getMinBlockZ() - 16; z < chunkPos.getMaxBlockZ() + 17; z++) {
                    finalState.withBlock(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState());
                }
            }
        }
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level, column, sectionY, generator, randomState, finalState);
        new VanillaSectionGenerationPipeline().generate(session, SectionStatus.EMPTY, SectionStatus.FEATURES);
        helper.assertTrue(!session.featuresDeferred(), "FEATURES deferred: " + session.featureDeferralReason());

        LevelChunkSection section = session.targetSection();
        int snow = 0;
        for (int i = 0; i < 4096; i++) {
            int x = i & 15;
            int y = (i >> 8) & 15;
            int z = (i >> 4) & 15;
            if (!section.getBlockState(x, y, z).is(Blocks.SNOW)) {
                continue;
            }
            snow++;
            if (y == 0) {
                continue;
            }
            BlockState ground = section.getBlockState(x, y - 1, z);
            helper.assertTrue(!ground.isAir(), "Floating snow at local " + x + "," + y + "," + z + " in " + chunkPos);
            helper.assertTrue(!ground.hasProperty(net.minecraft.world.level.block.SnowyDirtBlock.SNOWY)
                            || ground.getValue(net.minecraft.world.level.block.SnowyDirtBlock.SNOWY),
                    "Grass under snow is not snowy at local " + x + "," + (y - 1) + "," + z + " in " + chunkPos);
        }
        helper.assertTrue(snow > 0, "The surface section " + sectionY + " of snowy " + chunkPos + " got no snow");
        helper.succeed();
    }

    @Nullable
    private static String firstDifference(LevelChunkSection expected, LevelChunkSection actual, String label) {
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState a = expected.getBlockState(x, y, z);
                    BlockState b = actual.getBlockState(x, y, z);
                    if (a != b) {
                        return label + " at local " + x + "," + y + "," + z + ": " + a + " vs " + b;
                    }
                }
            }
        }
        return null;
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void featureVerticalRadiusRoutesAndRejectsCrossSectionWrites(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1612, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = 8;
        VanillaSectionGenerationSession session =
                VanillaSectionGenerationSession.create(level, column, sectionY, generator, randomState);
        VanillaSectionFeatureRegion region = new VanillaSectionFeatureRegion(session, 1, 1);

        int minX = chunkPos.getMinBlockX();
        int minZ = chunkPos.getMinBlockZ();
        int minY = SectionPos.sectionToBlockCoord(sectionY);
        int maxY = minY + 16;
        BlockState diamond = Blocks.DIAMOND_BLOCK.defaultBlockState();

        helper.assertTrue(
                region.setBlock(new BlockPos(minX, minY + 1, minZ), diamond, 2),
                "Expected a target-section feature write to be accepted");
        helper.assertTrue(
                region.setBlock(new BlockPos(minX, minY + 1, minZ), diamond, 2),
                "Expected a duplicate target-section write to be protected");
        region.setBlock(new BlockPos(minX, maxY, minZ), Blocks.EMERALD_BLOCK.defaultBlockState(), 2);
        region.setBlock(new BlockPos(minX, minY - 1, minZ), Blocks.EMERALD_BLOCK.defaultBlockState(), 2);
        region.setBlock(new BlockPos(minX + 16, minY + 1, minZ), Blocks.EMERALD_BLOCK.defaultBlockState(), 2);
        region.setBlock(new BlockPos(minX, minY + 32, minZ), Blocks.EMERALD_BLOCK.defaultBlockState(), 2);
        region.setBlock(new BlockPos(minX + 32, minY + 1, minZ), Blocks.EMERALD_BLOCK.defaultBlockState(), 2);

        helper.assertTrue(region.targetWrites() == 1, "Expected one applied target write, got " + region.targetWrites());
        helper.assertTrue(region.duplicateWrites() == 1, "Expected one duplicate write, got " + region.duplicateWrites());
        // Two sections up is routed (tall features); two columns away is rejected (3x3 limit).
        helper.assertTrue(region.deferredWrites() == 4, "Expected four deferred writes, got " + region.deferredWrites());
        helper.assertTrue(region.rejectedWrites() == 1, "Expected one rejected write, got " + region.rejectedWrites());
        helper.assertTrue(
                region.deferredWritesBySection().size() == 4,
                "Expected deferred writes for four owning sections, got "
                        + region.deferredWritesBySection().size());
        helper.assertTrue(
                session.targetSection().getBlockState(0, 1, 0).is(Blocks.DIAMOND_BLOCK),
                "Expected the target section to contain the applied feature write");
        helper.assertTrue(
                VanillaSectionGenerationPipeline.pyramid()
                        .getStepTo(SectionStatus.FEATURES)
                        .writeRadius()
                        .equals(VanillaSectionGenerationPipeline.FEATURE_WRITE_RADIUS),
                "Expected the configured one-section feature vertical write radius");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void featureReadsPreferOverlayTargetAndFinalNeighbourState(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1614, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = 8;
        BlockState diamond = Blocks.DIAMOND_BLOCK.defaultBlockState();
        int minX = chunkPos.getMinBlockX();
        int minZ = chunkPos.getMinBlockZ();
        int minY = SectionPos.sectionToBlockCoord(sectionY);
        BlockPos neighbour = new BlockPos(minX + 16, minY + 2, minZ);
        BlockPos targetAbove = new BlockPos(minX, minY + 16, minZ);
        VanillaSectionFinalStateFixtures.CompleteRegion finalState =
                VanillaSectionFinalStateFixtures.completeRegion(
                                chunkPos,
                                column.getMinSection(),
                                column.getMaxSection(),
                                sectionY)
                        .withBlock(neighbour, diamond)
                        .withBlock(targetAbove, diamond);
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level,
                column,
                sectionY,
                generator,
                randomState,
                finalState);
        VanillaSectionFeatureRegion region = session.featureRegion();

        helper.assertTrue(
                region.getBlockState(neighbour).is(Blocks.DIAMOND_BLOCK),
                "Expected the final neighbour state instead of the base noise column");
        helper.assertTrue(
                region.finalStateReads() == 1,
                "Expected one final neighbour read, got " + region.finalStateReads());
        helper.assertTrue(
                finalState.blockReads() == 1,
                "Expected the neighbour read to come from the final source, got "
                        + finalState.blockReads() + " source reads");

        session.targetSection().setBlockState(0, 1, 0, Blocks.GOLD_BLOCK.defaultBlockState());
        BlockPos target = new BlockPos(minX, minY + 1, minZ);
        helper.assertTrue(
                region.getBlockState(target).is(Blocks.GOLD_BLOCK),
                "Expected the in-progress target section to win over final neighbour state");

        BlockPos overlay = new BlockPos(minX + 16, minY + 3, minZ);
        region.setBlock(overlay, Blocks.EMERALD_BLOCK.defaultBlockState(), 2);
        helper.assertTrue(
                region.getBlockState(overlay).is(Blocks.EMERALD_BLOCK),
                "Expected the feature overlay to win over final neighbour state");

        helper.assertTrue(
                region.getBlockState(targetAbove).is(Blocks.DIAMOND_BLOCK),
                "Expected final state for a target-column read outside the target section");
        helper.assertTrue(
                finalState.blockReads() == 2,
                "Expected the target-column read to come from the final source, got "
                        + finalState.blockReads() + " source reads");
        helper.assertTrue(
                session.reader().finalStateReads() == 0,
                "Strict feature reads must not delegate outside-section reads to the column reader");
        helper.assertTrue(
                session.reader().baseNoiseFallbackReads() == 0,
                "Expected no column base noise fallback when final state exists");
        helper.assertTrue(
                region.finalStateReads() == 2,
                "Expected both neighbour and target-column reads to hit final state, got "
                        + region.finalStateReads());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void strictFeatureReadThrowsWhenFinalNeighbourStateIsUnavailable(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1615, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = 8;
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level,
                column,
                sectionY,
                generator,
                randomState,
                VanillaSectionFinalStateSource.unavailable());
        VanillaSectionFeatureRegion region = session.featureRegion();
        BlockPos neighbour = new BlockPos(
                chunkPos.getMinBlockX() + 16,
                SectionPos.sectionToBlockCoord(sectionY) + 2,
                chunkPos.getMinBlockZ());

        try {
            region.getBlockState(neighbour);
            helper.fail("Expected the strict feature read to reject unavailable final state");
        } catch (VanillaSectionFeatureDependencyException exception) {
            helper.assertTrue(
                    neighbour.equals(exception.firstMissingBlock()),
                    "Expected the exception to carry the missing neighbour block, got "
                            + exception.firstMissingBlock());
            helper.assertTrue(
                    exception.missingDependencyCount() == 1,
                    "Expected one missing dependency, got " + exception.missingDependencyCount());
        }
        helper.assertTrue(
                session.reader().baseNoiseFallbackReads() == 0,
                "A strict feature read must not fall back to base noise");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void unavailableFinalStateDefersFeaturesWithoutPartialWrites(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1618, 1600);
        ProtoChunk sampleColumn = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = terrainSection(generator, randomState, sampleColumn);

        ProtoChunk baselineColumn = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionGenerationSession baseline = VanillaSectionGenerationSession.create(
                level,
                baselineColumn,
                sectionY,
                generator,
                randomState,
                VanillaSectionFinalStateSource.unavailable());
        new SectionGenerationExecutor(VanillaSectionGenerationPipeline.pyramid()).execute(
                baseline.sectionPos(),
                baseline.status(),
                SectionStatus.CARVERS,
                baseline.access(),
                new VanillaSectionGenerationContextFactory(baseline));

        ProtoChunk deferredColumn = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level,
                deferredColumn,
                sectionY,
                generator,
                randomState,
                VanillaSectionFinalStateSource.unavailable());
        VanillaSectionGenerationResult result =
                new VanillaSectionGenerationPipeline().generate(session);

        helper.assertTrue(
                result.status() == SectionStatus.CARVERS,
                "Expected FEATURES to defer and preserve CARVERS, got " + result.status());
        helper.assertTrue(
                result.completedStatuses().equals(EXPECTED_STAGES.subList(0, 5)),
                "Expected completed stages through CARVERS, got " + result.completedStatuses());
        helper.assertTrue(
                result.stageTrace().equals(EXPECTED_STAGES.subList(0, 5)),
                "Expected FEATURES to be removed from the stage trace, got " + result.stageTrace());
        helper.assertTrue(result.featuresDeferred(), "Expected the feature stage to report deferral");
        helper.assertTrue(
                result.featureDeferralReason() != null
                        && result.featureDeferralReason().contains("final"),
                "Expected a final-state deferral reason, got " + result.featureDeferralReason());
        helper.assertTrue(
                result.featureMissingDependencyCount() > 0,
                "Expected missing final-state dependencies to be counted");
        helper.assertTrue(
                result.featurePlacementCount() == 0,
                "Deferred FEATURES must not run feature placement");
        helper.assertTrue(
                result.featureTargetWriteCount() == 0,
                "Deferred FEATURES must not write the target section");
        helper.assertTrue(
                result.session().targetWriteCount() == baseline.targetWriteCount(),
                "Expected the deferred section to keep exactly the CARVERS write count, got "
                        + result.session().targetWriteCount() + " versus "
                        + baseline.targetWriteCount());

        LevelChunkSection expected = baseline.targetSection();
        LevelChunkSection actual = result.section();
        int differences = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (expected.getBlockState(x, y, z) != actual.getBlockState(x, y, z)) {
                        differences++;
                    }
                }
            }
        }
        helper.assertTrue(
                differences == 0,
                "Deferred FEATURES must leave the target section unchanged, found "
                        + differences + " differences");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void featureDependencyFailureAfterPlacementRollsBackAndDefers(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1619, 1600);
        ProtoChunk sampleColumn = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = terrainSection(generator, randomState, sampleColumn);
        int minX = chunkPos.getMinBlockX();
        int minZ = chunkPos.getMinBlockZ();
        int minY = SectionPos.sectionToBlockCoord(sectionY);
        BlockPos writePos = new BlockPos(minX + 1, minY + 2, minZ + 1);
        BlockPos missingReadPos = new BlockPos(minX + 16, minY + 2, minZ + 1);
        VanillaSectionFinalStateFixtures.CompleteRegion finalState =
                VanillaSectionFinalStateFixtures.completeRegion(
                                chunkPos,
                                sampleColumn.getMinSection(),
                                sampleColumn.getMaxSection(),
                                sectionY)
                        .withoutBlock(missingReadPos);

        VanillaSectionGenerationResult result = generateWithFailingStructure(
                level,
                chunkPos,
                sectionY,
                generator,
                randomState,
                writePos,
                missingReadPos,
                finalState);

        helper.assertTrue(
                result.status() == SectionStatus.CARVERS,
                "Expected the post-placement dependency failure to defer FEATURES, got "
                        + result.status());
        helper.assertTrue(result.featuresDeferred(), "Expected the feature stage to report deferral");
        helper.assertTrue(
                result.featureDeferralReason() != null
                        && result.featureDeferralReason().contains("neighbour"),
                "Expected a neighbour final-state deferral reason, got "
                        + result.featureDeferralReason());
        helper.assertTrue(
                result.featureTargetWriteCount() == 0,
                "Rolled-back FEATURES must not report target writes, got "
                        + result.featureTargetWriteCount());
        helper.assertTrue(
                countBlocks(result.section(), Blocks.GOLD_BLOCK) == 0,
                "Expected all partial feature writes to be rolled back, found "
                        + countBlocks(result.section(), Blocks.GOLD_BLOCK) + " gold blocks");
        helper.assertTrue(
                result.completedStatuses().equals(EXPECTED_STAGES.subList(0, 5)),
                "Expected completed stages through CARVERS after rollback, got "
                        + result.completedStatuses());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void columnReaderKeepsTransientNoiseReadsForSurfaceAndCarvers(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1617, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = 8;
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level,
                column,
                sectionY,
                generator,
                randomState,
                VanillaSectionFinalStateSource.unavailable());
        BlockPos outsideTarget = new BlockPos(
                chunkPos.getMinBlockX(),
                SectionPos.sectionToBlockCoord(sectionY) + 16,
                chunkPos.getMinBlockZ());

        BlockState state = session.reader().getBlockState(outsideTarget);

        helper.assertTrue(
                state != null,
                "Expected the shared column reader to keep its transient noise read model");
        helper.assertTrue(
                session.reader().baseNoiseFallbackReads() == 1,
                "Expected one transient base-noise read outside the target section, got "
                        + session.reader().baseNoiseFallbackReads());
        helper.assertTrue(
                session.reader().finalStateReads() == 0,
                "Expected no final-state read without an available source");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void featuresRemainDeterministicForSameSeedAndTarget(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1613, 1600);
        ProtoChunk sampleColumn = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = terrainSection(generator, randomState, sampleColumn);

        VanillaSectionGenerationResult first = generateWithFinalState(
                level,
                newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight()),
                sectionY,
                generator,
                randomState);
        VanillaSectionGenerationResult second = generateWithFinalState(
                level,
                newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight()),
                sectionY,
                generator,
                randomState);

        int differences = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (first.section().getBlockState(x, y, z) != second.section().getBlockState(x, y, z)) {
                        differences++;
                    }
                }
            }
        }
        helper.assertTrue(differences == 0, "Expected deterministic FEATURES output, found " + differences + " differences");
        helper.assertTrue(
                first.featurePlacementCount() == second.featurePlacementCount(),
                "Expected deterministic feature placement counts");
        helper.assertTrue(
                first.featureDeferredWriteCount() == second.featureDeferredWriteCount(),
                "Expected deterministic cross-section write accounting");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void featurePlacementCountMatchesSingleTargetOrigin(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1640, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = terrainSection(generator, randomState, column);
        VanillaSectionFinalStateSource finalState = VanillaSectionFinalStateFixtures.completeRegion(
                chunkPos,
                column.getMinSection(),
                column.getMaxSection(),
                sectionY);
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level, column, sectionY, generator, randomState, finalState);
        VanillaSectionGenerationResult result = new VanillaSectionGenerationPipeline().generate(session);
        VanillaSectionFeatureDecoration decoration = new VanillaSectionFeatureDecoration(
                session, session.structureIndex(), session.featureRegion(), false);
        Set<Holder<Biome>> biomes = decoration.decorationBiomes();
        int expectedPlacements = expectedFeaturePlacements(generator, biomes);

        helper.assertTrue(
                expectedPlacements > 0,
                "Expected the target chunk biome neighbourhood to contribute at least one feature");
        helper.assertTrue(
                result.featurePlacementCount() == expectedPlacements,
                "Expected placements for exactly one target-chunk origin, got "
                        + result.featurePlacementCount() + " placements and expected "
                        + expectedPlacements);
        helper.assertTrue(
                result.status() == SectionStatus.FEATURES && !result.featuresDeferred(),
                "Expected the single-origin feature stage to complete, got " + result.status());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void targetFeatureStageNeedsOnlyThreeByThreeFinalState(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1641, 1600);
        ProtoChunk sampleColumn = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = terrainSection(generator, randomState, sampleColumn);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionFinalStateSource finalState = VanillaSectionFinalStateFixtures.completeRegion(
                chunkPos,
                column.getMinSection(),
                column.getMaxSection(),
                sectionY,
                1);

        VanillaSectionGenerationResult result = new VanillaSectionGenerationPipeline().generate(
                VanillaSectionGenerationSession.create(
                        level, column, sectionY, generator, randomState, finalState));

        helper.assertTrue(
                !result.featuresDeferred(),
                "Expected a 3x3 final-state neighbourhood to satisfy target-origin FEATURES, got deferral: "
                        + result.featureDeferralReason());
        helper.assertTrue(
                result.completedStatuses().equals(EXPECTED_STAGES),
                "Expected all stages to complete with a 3x3 final region, got "
                        + result.completedStatuses());
        helper.assertTrue(
                result.featureTargetWriteCount() >= 0,
                "Expected the target section write accounting to remain valid");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 600)
    public static void neighbourDeferredWriteIsDrainedOnceByOwningTargetStage(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos targetPos = new ChunkPos(1642, 1600);
        ChunkPos neighbourPos = new ChunkPos(targetPos.x - 1, targetPos.z);
        int sectionY = level.getMaxSection() - 1;
        int minY = SectionPos.sectionToBlockCoord(sectionY);
        BlockPos targetBlock = new BlockPos(
                targetPos.getMinBlockX() + 5,
                minY + 4,
                targetPos.getMinBlockZ() + 6);
        SectionPos targetSection = SectionPos.of(targetPos, sectionY);
        VanillaSectionDeferredWriteBus bus = new VanillaSectionDeferredWriteBus();

        ProtoChunk neighbourColumn = newColumn(
                level, neighbourPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionGenerationSession neighbourSession = VanillaSectionGenerationSession.create(
                level,
                neighbourColumn,
                sectionY,
                generator,
                randomState,
                true,
                VanillaSectionStructureIndex.ColumnStructureSource.none(),
                VanillaSectionFinalStateFixtures.completeRegion(
                        neighbourPos,
                        neighbourColumn.getMinSection(),
                        neighbourColumn.getMaxSection(),
                        sectionY),
                bus);
        VanillaSectionFeatureRegion neighbourRegion = neighbourSession.featureRegion();
        helper.assertTrue(
                neighbourRegion.setBlock(targetBlock, Blocks.DIAMOND_BLOCK.defaultBlockState(), 2),
                "Expected the neighbour-origin write to be accepted as deferred");
        neighbourRegion.beginPlacement();
        neighbourRegion.commitPlacement();
        helper.assertTrue(
                neighbourRegion.deferredWrites() == 1,
                "Expected one deferred write in the neighbour region, got "
                        + neighbourRegion.deferredWrites());
        helper.assertTrue(
                bus.pendingWriteCount(targetSection) == 1,
                "Expected the neighbour write to be pending for the owning target section, got "
                        + bus.pendingWriteCount(targetSection));

        ProtoChunk targetColumn = newColumn(
                level, targetPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionGenerationSession targetSession = VanillaSectionGenerationSession.create(
                level,
                targetColumn,
                sectionY,
                generator,
                randomState,
                true,
                VanillaSectionStructureIndex.ColumnStructureSource.none(),
                VanillaSectionFinalStateFixtures.completeRegion(
                        targetPos,
                        targetColumn.getMinSection(),
                        targetColumn.getMaxSection(),
                        sectionY),
                bus);
        VanillaSectionGenerationResult result = new VanillaSectionGenerationPipeline().generate(targetSession);

        helper.assertTrue(
                result.status() == SectionStatus.FEATURES && !result.featuresDeferred(),
                "Expected the owning target stage to complete, got " + result.status());
        helper.assertTrue(
                result.featureDrainedWriteCount() == 1,
                "Expected the target stage to drain one deferred write, got "
                        + result.featureDrainedWriteCount());
        helper.assertTrue(
                result.featureBusDrainedWriteCount() == 1,
                "Expected the bus to report exactly one drained write, got "
                        + result.featureBusDrainedWriteCount());
        helper.assertTrue(
                bus.pendingWriteCount(targetSection) == 0,
                "Expected no remaining pending writes for the target section");
        helper.assertTrue(
                bus.drain(targetSection).isEmpty(),
                "Expected the target section drain to be exactly-once");
        helper.assertTrue(
                targetSession.targetSection().getBlockState(
                        SectionPos.sectionRelative(targetBlock.getX()),
                        SectionPos.sectionRelative(targetBlock.getY()),
                        SectionPos.sectionRelative(targetBlock.getZ())).is(Blocks.DIAMOND_BLOCK),
                "Expected the deferred neighbour write to be applied to the owning target section");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void deferredWriteBusIsDeterministicDeduplicatedAndReportsLateWrites(GameTestHelper helper) {
        VanillaSectionDeferredWriteBus bus = new VanillaSectionDeferredWriteBus();
        SectionPos section = SectionPos.of(new ChunkPos(1643, 1600), 4);
        BlockPos first = new BlockPos(10517, 65, 25604);
        BlockPos second = new BlockPos(10518, 66, 25605);

        bus.publish(section, first, Blocks.STONE.defaultBlockState());
        bus.publish(section, second, Blocks.DIRT.defaultBlockState());
        bus.publish(section, first, Blocks.GOLD_BLOCK.defaultBlockState());

        helper.assertTrue(
                bus.pendingWriteCount() == 2,
                "Expected position deduplication to leave two pending writes, got "
                        + bus.pendingWriteCount());
        helper.assertTrue(
                bus.deferredWriteCount() == 3,
                "Expected three accepted publishes, got " + bus.deferredWriteCount());
        helper.assertTrue(
                bus.overwrittenWriteCount() == 1,
                "Expected one deduplicated overwrite, got " + bus.overwrittenWriteCount());

        List<VanillaSectionDeferredWriteBus.DeferredWrite> drained = bus.drain(section);
        helper.assertTrue(drained.size() == 2, "Expected two drained writes, got " + drained.size());
        helper.assertTrue(
                drained.get(0).pos().equals(first) && drained.get(0).state().is(Blocks.GOLD_BLOCK),
                "Expected the first position to retain insertion order and the last written state");
        helper.assertTrue(
                drained.get(1).pos().equals(second) && drained.get(1).state().is(Blocks.DIRT),
                "Expected the second position to preserve deterministic publish order");
        helper.assertTrue(
                bus.drainedWriteCount() == 2 && bus.pendingWriteCount() == 0,
                "Expected two drained writes and no pending writes, got "
                        + bus.drainedWriteCount() + " drained and "
                        + bus.pendingWriteCount() + " pending");
        helper.assertTrue(bus.drain(section).isEmpty(), "Expected a second drain to be empty");

        List<BlockPos> lateNotifications = new java.util.ArrayList<>();
        bus.setLateWriteListener((sectionPos, write) -> lateNotifications.add(write.pos()));

        bus.markCompleted(section);
        bus.publish(section, first, Blocks.EMERALD_BLOCK.defaultBlockState());
        helper.assertTrue(
                bus.lateWriteCount() == 1,
                "Expected one late write after FEATURES completion, got " + bus.lateWriteCount());
        helper.assertTrue(
                bus.pendingWriteCount() == 0,
                "Late writes must not re-enter the pending ledger");
        helper.assertTrue(
                bus.lateWritesBySection().getOrDefault(Long.valueOf(section.asLong()), 0) == 1,
                "Expected the late write to be reported for the owning section");
        helper.assertTrue(
                bus.latePendingWriteCount(section) == 1,
                "Expected one late write to remain pending until explicitly drained");
        helper.assertTrue(
                bus.lateAppliedWriteCount() == 0,
                "The bus must not report an unapplied late write as applied");
        helper.assertTrue(
                lateNotifications.size() == 1 && lateNotifications.get(0).equals(first),
                "Expected the late-write listener to observe the published position");
        helper.assertTrue(
                bus.drain(section).isEmpty(),
                "Late writes must not be silently drained into an already-completed stage");

        List<VanillaSectionDeferredWriteBus.DeferredWrite> late = bus.lateWrites(section);
        helper.assertTrue(
                late.size() == 1
                        && late.get(0).pos().equals(first)
                        && late.get(0).state().is(Blocks.EMERALD_BLOCK),
                "Expected the read API to expose the pending late write without draining it");
        List<VanillaSectionDeferredWriteBus.DeferredWrite> drainedLate = bus.drainLate(section);
        helper.assertTrue(
                drainedLate.size() == 1 && drainedLate.get(0).equals(late.get(0)),
                "Expected the late drain API to return the pending write once");
        helper.assertTrue(
                bus.latePendingWriteCount(section) == 0 && bus.drainLate(section).isEmpty(),
                "Expected the late ledger to be exactly-once");
        bus.recordLateApplied(drainedLate.size());
        helper.assertTrue(
                bus.lateAppliedWriteCount() == 1,
                "Expected the applied-late metric to record the drained write");
        helper.succeed();
    }

    private static int expectedFeaturePlacements(
            NoiseBasedChunkGenerator generator,
            Set<Holder<Biome>> biomes) {
        List<FeatureSorter.StepFeatureData> featuresPerStep = FeatureSorter.buildFeaturesPerStep(
                List.copyOf(generator.getBiomeSource().possibleBiomes()),
                biome -> generator.getBiomeGenerationSettings(biome).features(),
                true);
        int placements = 0;
        for (int step = 0; step < featuresPerStep.size(); step++) {
            FeatureSorter.StepFeatureData stepData = featuresPerStep.get(step);
            IntSet indexes = new IntArraySet();
            for (Holder<Biome> biome : biomes) {
                List<HolderSet<PlacedFeature>> featureSets =
                        generator.getBiomeGenerationSettings(biome).features();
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
            placements += indexes.size();
        }
        return placements;
    }

    private static VanillaSectionGenerationResult generateWithFinalState(
            ServerLevel level,
            ProtoChunk column,
            int sectionY,
            NoiseBasedChunkGenerator generator,
            RandomState randomState) {
        VanillaSectionFinalStateSource finalState = VanillaSectionFinalStateFixtures.completeRegion(
                column.getPos(),
                column.getMinSection(),
                column.getMaxSection(),
                sectionY);
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level,
                column,
                sectionY,
                generator,
                randomState,
                finalState);
        return new VanillaSectionGenerationPipeline().generate(session);
    }

    private static VanillaSectionGenerationResult generateWithStructure(
            ServerLevel level,
            ChunkPos chunkPos,
            int sectionY,
            int pieceMinY,
            int pieceMaxY,
            NoiseBasedChunkGenerator generator,
            RandomState randomState) {
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        seedStructure(level, column, chunkPos, pieceMinY, pieceMaxY);
        VanillaSectionFinalStateSource finalState = VanillaSectionFinalStateFixtures.completeRegion(
                chunkPos,
                column.getMinSection(),
                column.getMaxSection(),
                sectionY);
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level,
                column,
                sectionY,
                generator,
                randomState,
                true,
                VanillaSectionStructureIndex.ColumnStructureSource.none(),
                finalState);
        return new VanillaSectionGenerationPipeline().generate(session);
    }

    private static VanillaSectionGenerationResult generateWithNeighbourStructure(
            ServerLevel level,
            ChunkPos targetPos,
            ChunkPos neighbourPos,
            int sectionY,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            VanillaSectionStructureIndex.ColumnStructureSource source) {
        Structure structure = structure(level);
        ProtoChunk column = newColumn(level, targetPos, level.getMinBuildHeight(), level.getHeight());
        column.addReferenceForStructure(structure, neighbourPos.toLong());
        VanillaSectionFinalStateSource finalState = VanillaSectionFinalStateFixtures.completeRegion(
                targetPos,
                column.getMinSection(),
                column.getMaxSection(),
                sectionY);
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level,
                column,
                sectionY,
                generator,
                randomState,
                true,
                source,
                finalState);
        return new VanillaSectionGenerationPipeline().generate(session);
    }

    private static VanillaSectionGenerationResult generateWithFailingStructure(
            ServerLevel level,
            ChunkPos chunkPos,
            int sectionY,
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            BlockPos writePos,
            BlockPos readPos,
            VanillaSectionFinalStateSource finalState) {
        Structure structure = structure(level);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        BoundingBox box = new BoundingBox(
                writePos.getX(),
                writePos.getY(),
                writePos.getZ(),
                writePos.getX() + 1,
                writePos.getY() + 1,
                writePos.getZ() + 1);
        StructurePiece piece = new WriteThenReadMissingPiece(box, writePos, readPos);
        column.setStartForStructure(
                structure,
                new StructureStart(
                        structure,
                        chunkPos,
                        0,
                        new PiecesContainer(List.of(piece))));
        column.addReferenceForStructure(structure, chunkPos.toLong());
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level,
                column,
                sectionY,
                generator,
                randomState,
                true,
                VanillaSectionStructureIndex.ColumnStructureSource.none(),
                finalState);
        return new VanillaSectionGenerationPipeline().generate(session);
    }

    private static void seedStructure(
            ServerLevel level,
            ProtoChunk column,
            ChunkPos chunkPos,
            int pieceMinY,
            int pieceMaxY) {
        Structure structure = structure(level);
        BoundingBox box = new BoundingBox(
                chunkPos.getMinBlockX(),
                pieceMinY,
                chunkPos.getMinBlockZ(),
                chunkPos.getMinBlockX() + 3,
                pieceMaxY,
                chunkPos.getMinBlockZ() + 3);
        column.setStartForStructure(structure, structureStart(structure, chunkPos, box));
        column.addReferenceForStructure(structure, chunkPos.toLong());
    }

    private static Structure structure(ServerLevel level) {
        return level.registryAccess()
                .registryOrThrow(Registries.STRUCTURE)
                .getOrThrow(BuiltinStructures.DESERT_PYRAMID);
    }

    private static StructureStart structureStart(Structure structure, ChunkPos chunkPos, BoundingBox box) {
        StructurePiece piece = new GoldBlockPiece(box);
        return new StructureStart(
                structure,
                chunkPos,
                0,
                new PiecesContainer(List.of(piece)));
    }

    private static int countBlocks(LevelChunkSection section, net.minecraft.world.level.block.Block block) {
        int count = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (section.getBlockState(x, y, z).is(block)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static ProtoChunk newColumn(
            ServerLevel level,
            ChunkPos chunkPos,
            int minBuildHeight,
            int height) {
        return new ProtoChunk(
                chunkPos,
                UpgradeData.EMPTY,
                LevelHeightAccessor.create(minBuildHeight, height),
                level.registryAccess().registryOrThrow(Registries.BIOME),
                null);
    }

    private static int terrainSection(
            NoiseBasedChunkGenerator generator,
            RandomState randomState,
            ProtoChunk column) {
        ChunkPos chunkPos = column.getPos();
        int surface = generator.getBaseHeight(
                chunkPos.getMiddleBlockX(),
                chunkPos.getMiddleBlockZ(),
                Heightmap.Types.WORLD_SURFACE_WG,
                column,
                randomState);
        int sectionY = SectionPos.blockToSectionCoord(surface - 1);
        return Math.max(column.getMinSection(), Math.min(column.getMaxSection() - 1, sectionY));
    }

    private static NoiseBasedChunkGenerator noiseGenerator(ServerLevel level) {
        var registries = level.registryAccess();
        Holder<NoiseGeneratorSettings> settings = registries
                .lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        Holder<MultiNoiseBiomeSourceParameterList> preset = registries
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
        return new NoiseBasedChunkGenerator(MultiNoiseBiomeSource.createFromPreset(preset), settings);
    }

    private static RandomState randomState(ServerLevel level, NoiseBasedChunkGenerator generator) {
        return RandomState.create(
                generator.generatorSettings().value(),
                level.registryAccess().lookupOrThrow(Registries.NOISE),
                level.getSeed());
    }

    private static final class VerticalBandBiomeSource extends BiomeSource {
        private final Holder<Biome> lowBiome;
        private final Holder<Biome> highBiome;
        private final int highMinQuartX;
        private final int highMaxQuartX;
        private final int highMinQuartY;
        private int sampleCount;

        private VerticalBandBiomeSource(
                Holder<Biome> lowBiome,
                Holder<Biome> highBiome,
                int highMinQuartX,
                int highMaxQuartX,
                int highMinQuartY) {
            this.lowBiome = lowBiome;
            this.highBiome = highBiome;
            this.highMinQuartX = highMinQuartX;
            this.highMaxQuartX = highMaxQuartX;
            this.highMinQuartY = highMinQuartY;
        }

        @Override
        protected MapCodec<? extends BiomeSource> codec() {
            return MapCodec.unit(this);
        }

        @Override
        protected Stream<Holder<Biome>> collectPossibleBiomes() {
            return Stream.of(this.lowBiome, this.highBiome);
        }

        @Override
        public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ, Climate.Sampler sampler) {
            this.sampleCount++;
            boolean inHighColumn = quartX >= this.highMinQuartX && quartX < this.highMaxQuartX;
            return inHighColumn && quartY >= this.highMinQuartY ? this.highBiome : this.lowBiome;
        }

        private int sampleCount() {
            return this.sampleCount;
        }
    }

    private static final class GoldBlockPiece extends StructurePiece {
        private GoldBlockPiece(BoundingBox box) {
            super(StructurePieceType.SWAMPLAND_HUT, 0, box);
        }

        @Override
        public void postProcess(
                WorldGenLevel level,
                StructureManager structureManager,
                ChunkGenerator generator,
                RandomSource random,
                BoundingBox box,
                ChunkPos chunkPos,
                BlockPos pos) {
            BoundingBox bounds = this.getBoundingBox();
            for (int y = bounds.minY(); y <= bounds.maxY(); y++) {
                for (int z = bounds.minZ(); z <= bounds.maxZ(); z++) {
                    for (int x = bounds.minX(); x <= bounds.maxX(); x++) {
                        level.setBlock(new BlockPos(x, y, z), Blocks.GOLD_BLOCK.defaultBlockState(), 2);
                    }
                }
            }
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        }
    }

    private static final class WriteThenReadMissingPiece extends StructurePiece {
        private final BlockPos writePos;
        private final BlockPos readPos;

        private WriteThenReadMissingPiece(BoundingBox box, BlockPos writePos, BlockPos readPos) {
            super(StructurePieceType.SWAMPLAND_HUT, 0, box);
            this.writePos = writePos;
            this.readPos = readPos;
        }

        @Override
        public void postProcess(
                WorldGenLevel level,
                StructureManager structureManager,
                ChunkGenerator generator,
                RandomSource random,
                BoundingBox box,
                ChunkPos chunkPos,
                BlockPos pos) {
            level.setBlock(this.writePos, Blocks.GOLD_BLOCK.defaultBlockState(), 2);
            level.getBlockState(this.readPos);
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        }
    }
}
