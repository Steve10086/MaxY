package com.maxy.gametest;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import com.maxy.MaxYMod;
import com.maxy.section.SectionStatus;
import com.maxy.section.generation.ColumnMetadata;
import com.maxy.section.generation.SectionGenerationTask;
import com.maxy.section.generation.VanillaSectionFinalStateSource;
import com.maxy.section.generation.VanillaSectionGenerationAdapter;
import com.maxy.section.generation.VanillaSectionGenerationPipeline;
import com.maxy.section.generation.VanillaSectionGenerationSession;
import com.maxy.section.generation.VanillaSectionGeneratorKind;
import com.maxy.section.generation.VanillaSectionGenerationPipeline.VanillaSectionGenerationResult;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class VanillaSectionGenerationGameTests {
    private static final List<SectionStatus> EXPECTED_STAGES = List.of(
            SectionStatus.STRUCTURE_STARTS,
            SectionStatus.STRUCTURE_REFERENCES,
            SectionStatus.NOISE,
            SectionStatus.SURFACE,
            SectionStatus.CARVERS,
            SectionStatus.FEATURES);

    private VanillaSectionGenerationGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void freshColumnSectionGeneratesWithoutLoadedChunk(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + 20000,
                SectionPos.blockToSectionCoord(origin.getZ()) + 20000);
        helper.assertTrue(
                level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z) == null,
                "The fresh-column fixture must not have a loaded LevelChunk");

        int sectionY = level.getMinSection();
        VanillaSectionGenerationSession session =
                VanillaSectionGenerationSession.createFresh(level, chunkPos, sectionY);
        VanillaSectionGenerationResult result = new VanillaSectionGenerationPipeline().generate(
                session,
                SectionStatus.EMPTY,
                SectionStatus.NOISE);

        helper.assertTrue(
                result.completedStatuses().contains(SectionStatus.NOISE),
                "Fresh-column NOISE must complete without a loaded column, got "
                        + result.completedStatuses());
        helper.assertTrue(
                !result.section().hasOnlyAir(),
                "Fresh-column NOISE must write terrain into the target section");
        helper.assertTrue(
                session.targetChunk().getSectionsCount() == 1,
                "Fresh-column generation must allocate only the target section, got "
                        + session.targetChunk().getSectionsCount());
        helper.assertTrue(
                level.getChunkSource().getChunkNow(chunkPos.x, chunkPos.z) == null,
                "Fresh-column generation must not force-load the source column");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void stagesRunOnceInOrderAndWriteOnlyTheTargetSection(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1600, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = terrainSection(generator, randomState, column);

        VanillaSectionGenerationResult result =
                generateWithFinalState(level, column, sectionY, generator, randomState);

        helper.assertTrue(
                result.completedStatuses().equals(EXPECTED_STAGES),
                "Expected completed statuses " + EXPECTED_STAGES + ", got " + result.completedStatuses());
        helper.assertTrue(
                result.stageTrace().equals(EXPECTED_STAGES),
                "Expected each stage exactly once in order, got " + result.stageTrace());
        helper.assertTrue(result.status() == SectionStatus.FEATURES, "Expected the section to reach FEATURES");
        helper.assertTrue(
                result.session().targetWriteCount() > 0,
                "Expected the target section to receive stage writes");
        helper.assertFalse(
                result.section().hasOnlyAir(),
                "Expected the terrain section to contain generated blocks");
        helper.assertTrue(
                result.session().targetChunk().getSectionsCount() == 1,
                "The section facade must allocate exactly one section, got "
                        + result.session().targetChunk().getSectionsCount());
        helper.assertTrue(
                result.session().targetChunk().getSections().length == 1,
                "The section facade must not materialize a full-column section array");
        helper.assertTrue(
                VanillaSectionGenerationPipeline.stageOrder().equals(EXPECTED_STAGES),
                "Expected the section pyramid stage order " + EXPECTED_STAGES
                        + ", got " + VanillaSectionGenerationPipeline.stageOrder());
        SectionGenerationTask.GenerationPlan plan = new SectionGenerationTask(
                VanillaSectionGenerationPipeline.pyramid())
                .plan(result.session().sectionPos(), SectionStatus.FEATURES);
        helper.assertTrue(
                plan.dependencyCount() == 27,
                "Expected the FEATURES dependency window to be a 3x3x3 section window, got "
                        + plan.dependencyCount());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void emptySectionsStillTraverseEveryStage(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1601, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = level.getMaxSection() - 1;

        VanillaSectionGenerationResult result =
                generateWithFinalState(level, column, sectionY, generator, randomState);

        helper.assertTrue(
                result.completedStatuses().equals(EXPECTED_STAGES),
                "Empty sections must complete " + EXPECTED_STAGES + ", got " + result.completedStatuses());
        helper.assertTrue(
                result.stageTrace().equals(EXPECTED_STAGES),
                "Empty sections must traverse every stage exactly once, got " + result.stageTrace());
        helper.assertTrue(result.section().hasOnlyAir(), "Expected the empty section to stay empty");
        helper.assertTrue(
                result.session().targetWriteCount() == 0,
                "Empty sections must not apply writes to the target section");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void stageOutputIsDeterministicForTheSameTargetAndSeed(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1602, 1600);
        ProtoChunk sampleColumn =
                newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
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

        helper.assertTrue(
                first.stageTrace().equals(second.stageTrace()),
                "Expected identical stage traces for the same seed and target");
        int differences = 0;
        LevelChunkSection firstSection = first.section();
        LevelChunkSection secondSection = second.section();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (firstSection.getBlockState(x, y, z) != secondSection.getBlockState(x, y, z)) {
                        differences++;
                    }
                }
            }
        }
        helper.assertTrue(
                differences == 0,
                "Expected deterministic stage output, found " + differences + " differing block states");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void surfaceSectionContainsSurfaceMaterial(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1605, 1600);
        int surface = generator.getBaseHeight(
                chunkPos.getMiddleBlockX(),
                chunkPos.getMiddleBlockZ(),
                Heightmap.Types.WORLD_SURFACE_WG,
                level,
                randomState);
        int sectionY = SectionPos.blockToSectionCoord(surface);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionGenerationResult result =
                generateWithFinalState(level, column, sectionY, generator, randomState);
        LevelChunkSection section = result.section();
        int localSurfaceY = surface - SectionPos.sectionToBlockCoord(sectionY) - 1;
        int surfaceMaterials = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState state = section.getBlockState(x, y, z);
                    if (state.is(Blocks.GRASS_BLOCK)
                            || state.is(Blocks.DIRT)
                            || state.is(Blocks.SAND)
                            || state.is(Blocks.GRAVEL)
                            || state.is(Blocks.WATER)
                            || state.is(Blocks.LAVA)) {
                        surfaceMaterials++;
                    }
                }
            }
        }
        helper.assertTrue(
                surfaceMaterials > 0,
                "Expected surface material in section " + sectionY + " for surface y=" + surface
                        + ", got none (surface block="
                        + section.getBlockState(8, localSurfaceY, 8)
                        + ", surfaceWrites=" + result.session().surfaceWriteCount() + ")");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void deepSectionDoesNotReceiveSurfaceMaterial(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1605, 1600);
        int surface = generator.getBaseHeight(
                chunkPos.getMiddleBlockX(),
                chunkPos.getMiddleBlockZ(),
                Heightmap.Types.WORLD_SURFACE_WG,
                level,
                randomState);
        int sectionY = SectionPos.blockToSectionCoord(surface) - 3;
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionGenerationResult result =
                generateWithFinalState(level, column, sectionY, generator, randomState);
        LevelChunkSection section = result.section();
        int surfaceMaterials = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState state = section.getBlockState(x, y, z);
                    if (state.is(Blocks.GRASS_BLOCK)) {
                        surfaceMaterials++;
                    }
                }
            }
        }
        helper.assertTrue(
                surfaceMaterials == 0,
                "Deep section " + sectionY + " below surface " + surface
                        + " must not receive surface material, got " + surfaceMaterials);
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void columnMetadataHeightmapsMatchGeneratorHeights(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1604, 1600);
        ColumnMetadata metadata = ColumnMetadata.generate(level, chunkPos, generator, randomState);
        Heightmap.Types[] types = {
                Heightmap.Types.WORLD_SURFACE_WG,
                Heightmap.Types.OCEAN_FLOOR_WG,
                Heightmap.Types.MOTION_BLOCKING
        };
        for (Heightmap.Types type : types) {
            for (int z = 0; z < ColumnMetadata.COLUMN_WIDTH; z += 5) {
                for (int x = 0; x < ColumnMetadata.COLUMN_WIDTH; x += 5) {
                    int expected = generator.getBaseHeight(
                            chunkPos.getMinBlockX() + x,
                            chunkPos.getMinBlockZ() + z,
                            type,
                            level,
                            randomState);
                    int actual = metadata.height(type, x, z);
                    helper.assertTrue(
                            expected == actual,
                            "Column heightmap mismatch for " + type + " at " + x + "," + z
                                    + ": expected " + expected + ", got " + actual);
                }
            }
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void tallHeightSectionsUseOneSectionWindow(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        NoiseBasedChunkGenerator generator = noiseGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1603, 1600);
        ProtoChunk column = newColumn(level, chunkPos, -64, 1024);
        int terrainSectionY = 4;
        int emptySectionY = 50;

        VanillaSectionGenerationResult terrain =
                generateWithFinalState(level, column, terrainSectionY, generator, randomState);
        VanillaSectionGenerationResult empty =
                generateWithFinalState(level, column, emptySectionY, generator, randomState);
        helper.assertTrue(
                terrain.completedStatuses().equals(EXPECTED_STAGES),
                "Expected the 1024-height terrain section to traverse " + EXPECTED_STAGES
                        + ", got " + terrain.completedStatuses());
        helper.assertTrue(
                terrain.session().targetChunk().getSectionsCount() == 1,
                "Expected a one-section facade at 1024 height, got "
                        + terrain.session().targetChunk().getSectionsCount());
        helper.assertTrue(
                terrain.session().targetChunk().getSections().length == 1,
                "The 1024-height facade must not materialize a full-column section array");

        helper.assertTrue(
                empty.completedStatuses().equals(EXPECTED_STAGES),
                "Expected the empty 1024-height section to traverse " + EXPECTED_STAGES
                        + ", got " + empty.completedStatuses());
        helper.assertTrue(empty.section().hasOnlyAir(), "Expected the high 1024-height section to stay empty");
        helper.assertTrue(
                empty.session().targetWriteCount() == 0,
                "The high 1024-height section must not receive stage writes");
        helper.assertTrue(
                empty.session().targetChunk().getSectionsCount() == 1,
                "The high section facade must also allocate exactly one section");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void surfaceStageCallsExistingGeneratorOverride(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        CountingGenerator generator = countingGenerator(level);
        RandomState randomState = randomState(level, generator);
        ChunkPos chunkPos = new ChunkPos(1605, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        int sectionY = terrainSection(generator, randomState, column);

        VanillaSectionGenerationResult result =
                generateWithFinalState(level, column, sectionY, generator, randomState);

        helper.assertTrue(
                generator.surfaceCalls == 1,
                "SURFACE must call the existing generator override once, got "
                        + generator.surfaceCalls);
        helper.assertTrue(
                result.status() == SectionStatus.FEATURES,
                "Expected FEATURES after the generator-backed surface stage, got " + result.status());
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void unsupportedGeneratorsAreRejectedWithoutFallback(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ChunkGenerator unsupported = new UnsupportedGenerator(
                level.getChunkSource().getGenerator().getBiomeSource());

        helper.assertFalse(
                VanillaSectionGenerationAdapter.supports(unsupported),
                "The unsupported generator must not be classified as section-compatible");
        try {
            VanillaSectionGenerationAdapter.requireSupported(unsupported);
            helper.fail("Expected the unsupported generator to be rejected");
        } catch (VanillaSectionGenerationAdapter.UnsupportedSectionGeneratorException exception) {
            helper.assertTrue(
                    exception.getMessage().contains(UnsupportedGenerator.class.getName()),
                    "Expected the diagnostic to name the unsupported generator, got " + exception.getMessage());
        }

        ChunkPos chunkPos = new ChunkPos(1604, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        helper.assertTrue(
                VanillaSectionGenerationAdapter.supports(level.getChunkSource().getGenerator()),
                "The vanilla flat generator must be section-compatible");
        VanillaSectionGenerationSession flatSession =
                VanillaSectionGenerationSession.create(level, column, 0);
        helper.assertTrue(
                flatSession.generatorKind() == VanillaSectionGeneratorKind.FLAT,
                "Expected the flat generator to be classified as FLAT");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void featureOverrideSubclassesAreRejectedUntilP3B(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ChunkGenerator generator = featureOverrideGenerator(level);
        helper.assertFalse(
                VanillaSectionGenerationAdapter.supports(generator),
                "A generator that overrides applyBiomeDecoration must not use the P3 feature clone");
        try {
            VanillaSectionGenerationAdapter.requireSupported(generator);
            helper.fail("Expected the feature-override generator to be rejected");
        } catch (VanillaSectionGenerationAdapter.UnsupportedSectionGeneratorException exception) {
            helper.assertTrue(
                    exception.getMessage().contains(FeatureOverrideGenerator.class.getName()),
                    "Expected the diagnostic to name the feature-override generator, got "
                            + exception.getMessage());
            helper.assertTrue(
                    exception.getMessage().contains("applyBiomeDecoration"),
                    "Expected the diagnostic to name the feature ownership boundary, got "
                            + exception.getMessage());
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void flatGeneratorFillsOnlyTargetSection(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ChunkPos chunkPos = new ChunkPos(1600, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        VanillaSectionGenerationSession session =
                VanillaSectionGenerationSession.create(level, column, level.getMinSection());
        helper.assertTrue(
                session.generatorKind() == VanillaSectionGeneratorKind.FLAT,
                "Expected the GameTest level to use the vanilla flat generator");
        VanillaSectionGenerationPipeline.VanillaSectionGenerationResult result =
                new VanillaSectionGenerationPipeline().generate(
                        session,
                        SectionStatus.EMPTY,
                        SectionStatus.NOISE);
        helper.assertTrue(
                result.completedStatuses().contains(SectionStatus.NOISE),
                "Flat NOISE must complete from the layer list");
        helper.assertFalse(
                result.section().hasOnlyAir(),
                "Flat NOISE must fill the target section from the world layer index; worldMin="
                        + level.getMinBuildHeight()
                        + " layers="
                        + ((net.minecraft.world.level.levelgen.FlatLevelSource) level.getChunkSource().getGenerator())
                                .settings()
                                .getLayers()
                                .size()
                        + " state0="
                        + result.section().getBlockState(0, 0, 0));
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void debugGeneratorWritesOnlyItsSectionBand(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        ChunkPos chunkPos = new ChunkPos(1601, 1600);
        ProtoChunk column = newColumn(level, chunkPos, level.getMinBuildHeight(), level.getHeight());
        DebugLevelSource generator = new DebugLevelSource(
                level.registryAccess().registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.PLAINS));
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level,
                column,
                3,
                generator,
                level.getChunkSource().randomState());
        helper.assertTrue(
                session.generatorKind() == VanillaSectionGeneratorKind.DEBUG,
                "Expected the debug generator to be classified as DEBUG");
        session.stageInvoker().applyBiomeDecoration(session.targetChunk());
        helper.assertTrue(
                session.targetSection().getBlockState(0, 12, 0).is(Blocks.BARRIER),
                "Debug FEATURES must write its fixed Y=60 barrier into the owning section");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void vanillaGenerationApiSignaturesRemainUnchanged(GameTestHelper helper) {
        try {
            ChunkGenerator.class.getMethod(
                    "fillFromNoise",
                    Blender.class,
                    RandomState.class,
                    StructureManager.class,
                    ChunkAccess.class);
            ChunkGenerator.class.getMethod(
                    "buildSurface",
                    WorldGenRegion.class,
                    StructureManager.class,
                    RandomState.class,
                    ChunkAccess.class);
            ChunkGenerator.class.getMethod(
                    "applyCarvers",
                    WorldGenRegion.class,
                    long.class,
                    RandomState.class,
                    BiomeManager.class,
                    StructureManager.class,
                    ChunkAccess.class,
                    GenerationStep.Carving.class);
            ChunkGenerator.class.getMethod(
                    "applyBiomeDecoration",
                    net.minecraft.world.level.WorldGenLevel.class,
                    ChunkAccess.class,
                    StructureManager.class);
            ChunkGenerator.class.getMethod(
                    "createStructures",
                    net.minecraft.core.RegistryAccess.class,
                    net.minecraft.world.level.chunk.ChunkGeneratorStructureState.class,
                    StructureManager.class,
                    ChunkAccess.class,
                    net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager.class);
            ChunkGenerator.class.getMethod(
                    "createReferences",
                    net.minecraft.world.level.WorldGenLevel.class,
                    StructureManager.class,
                    ChunkAccess.class);
            NoiseBasedChunkGenerator.class.getMethod(
                    "buildSurface",
                    ChunkAccess.class,
                    net.minecraft.world.level.levelgen.WorldGenerationContext.class,
                    RandomState.class,
                    StructureManager.class,
                    BiomeManager.class,
                    net.minecraft.core.Registry.class,
                    Blender.class);
            ChunkStep.class.getMethod("blockStateWriteRadius");
            ChunkStep.class.getMethod("accumulatedDependencies");
            ChunkPyramid.class.getMethod("getStepTo", ChunkStatus.class);
        } catch (NoSuchMethodException exception) {
            helper.fail("Vanilla generation API signature changed: " + exception.getMessage());
            return;
        }

        helper.assertTrue(ChunkStatus.NOISE.getIndex() == 4, "ChunkStatus.NOISE index changed");
        helper.assertTrue(ChunkStatus.SURFACE.getIndex() == 5, "ChunkStatus.SURFACE index changed");
        helper.assertTrue(ChunkStatus.CARVERS.getIndex() == 6, "ChunkStatus.CARVERS index changed");
        helper.assertTrue(ChunkStatus.FEATURES.getIndex() == 7, "ChunkStatus.FEATURES index changed");
        helper.assertTrue(
                ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.NOISE).targetStatus() == ChunkStatus.NOISE,
                "Vanilla generation pyramid NOISE step changed");
        helper.assertTrue(
                ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.SURFACE).targetStatus() == ChunkStatus.SURFACE,
                "Vanilla generation pyramid SURFACE step changed");
        helper.assertTrue(
                ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.CARVERS).targetStatus() == ChunkStatus.CARVERS,
                "Vanilla generation pyramid CARVERS step changed");
        helper.assertTrue(
                ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES).targetStatus() == ChunkStatus.FEATURES,
                "Vanilla generation pyramid FEATURES step changed");
        helper.succeed();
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

    private static CountingGenerator countingGenerator(ServerLevel level) {
        var registries = level.registryAccess();
        Holder<NoiseGeneratorSettings> settings = registries
                .lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        Holder<MultiNoiseBiomeSourceParameterList> preset = registries
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
        return new CountingGenerator(MultiNoiseBiomeSource.createFromPreset(preset), settings);
    }

    private static FeatureOverrideGenerator featureOverrideGenerator(ServerLevel level) {
        var registries = level.registryAccess();
        Holder<NoiseGeneratorSettings> settings = registries
                .lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        Holder<MultiNoiseBiomeSourceParameterList> preset = registries
                .lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST)
                .getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
        return new FeatureOverrideGenerator(MultiNoiseBiomeSource.createFromPreset(preset), settings);
    }

    private static final class CountingGenerator extends NoiseBasedChunkGenerator {
        private int surfaceCalls;

        private CountingGenerator(
                BiomeSource biomeSource,
                Holder<NoiseGeneratorSettings> settings) {
            super(biomeSource, settings);
        }

        @Override
        public void buildSurface(
                WorldGenRegion level,
                StructureManager structureManager,
                RandomState random,
                ChunkAccess chunk) {
            this.surfaceCalls++;
            super.buildSurface(level, structureManager, random, chunk);
        }
    }

    private static final class FeatureOverrideGenerator extends NoiseBasedChunkGenerator {
        private FeatureOverrideGenerator(
                BiomeSource biomeSource,
                Holder<NoiseGeneratorSettings> settings) {
            super(biomeSource, settings);
        }

        @Override
        public void applyBiomeDecoration(
                WorldGenLevel level,
                ChunkAccess chunk,
                StructureManager structureManager) {
            super.applyBiomeDecoration(level, chunk, structureManager);
        }
    }

    private static RandomState randomState(ServerLevel level, NoiseBasedChunkGenerator generator) {
        return RandomState.create(
                generator.generatorSettings().value(),
                level.registryAccess().lookupOrThrow(Registries.NOISE),
                level.getSeed());
    }

    private static final class UnsupportedGenerator extends ChunkGenerator {
        private UnsupportedGenerator(BiomeSource biomeSource) {
            super(biomeSource);
        }

        @Override
        protected MapCodec<? extends ChunkGenerator> codec() {
            return null;
        }

        @Override
        public int getBaseHeight(
                int x,
                int z,
                Heightmap.Types type,
                LevelHeightAccessor level,
                RandomState random) {
            return 0;
        }

        @Override
        public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor height, RandomState random) {
            return null;
        }

        @Override
        public void buildSurface(
                WorldGenRegion level,
                StructureManager structureManager,
                RandomState random,
                ChunkAccess chunk) {
        }

        @Override
        public void applyCarvers(
                WorldGenRegion level,
                long seed,
                RandomState random,
                BiomeManager biomeManager,
                StructureManager structureManager,
                ChunkAccess chunk,
                GenerationStep.Carving step) {
        }

        @Override
        public CompletableFuture<ChunkAccess> fillFromNoise(
                Blender blender,
                RandomState randomState,
                StructureManager structureManager,
                ChunkAccess chunk) {
            return CompletableFuture.completedFuture(chunk);
        }

        @Override
        public void spawnOriginalMobs(WorldGenRegion level) {
        }

        @Override
        public int getGenDepth() {
            return 0;
        }

        @Override
        public int getSeaLevel() {
            return 0;
        }

        @Override
        public int getMinY() {
            return 0;
        }

        @Override
        public void addDebugScreenInfo(List<String> info, RandomState random, BlockPos pos) {
        }
    }
}
