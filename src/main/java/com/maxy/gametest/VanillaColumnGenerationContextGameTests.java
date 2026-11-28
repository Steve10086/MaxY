package com.maxy.gametest;

import com.maxy.Config;
import com.maxy.MaxYMod;
import com.maxy.section.SectionRuntime;
import com.maxy.section.generation.ColumnMetadata;
import com.maxy.section.generation.ColumnMetadataStorage;
import com.maxy.section.generation.ColumnMetadataUnavailableException;
import com.maxy.section.generation.VanillaColumnGenerationContext;
import com.maxy.section.generation.VanillaColumnStageSnapshot;
import com.maxy.section.generation.VanillaNoiseSectionSampler;
import com.maxy.section.generation.VanillaSectionGenerationAdapter;
import com.maxy.section.store.ColumnStore;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class VanillaColumnGenerationContextGameTests {
    private VanillaColumnGenerationContextGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void columnContextCachesOnlyTwoDimensionalData(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            helper.succeed();
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = reserveTestChunk(level, origin, 4700);
        try {
            ColumnStore column = runtime.getColumnStore(chunkPos.toLong());
            if (column == null) {
                helper.fail("Expected a loaded ColumnStore for " + chunkPos);
                return;
            }

            VanillaColumnGenerationContext context = runtime.getGenerationColumn(chunkPos.toLong());
            helper.assertTrue(context != null, "Expected the runtime to expose the column generation context");
            ColumnMetadata metadata = runtime.getColumnMetadata(chunkPos.toLong());
            helper.assertTrue(metadata != null, "Expected column metadata at chunk load");
            helper.assertTrue(
                    metadata.columnKey() == chunkPos.toLong(),
                    "Expected column metadata to be keyed by the loaded column");
            helper.assertTrue(
                    metadata.minSection() == column.getMinSection()
                            && metadata.maxSection() == column.getMaxSection(),
                    "Expected column metadata to preserve the section range");
            helper.assertTrue(
                    context.metadata() == metadata,
                    "Expected the generation context to read the immutable column metadata");
            helper.assertTrue(
                    context.column() == column,
                    "Expected the runtime context to wrap the same ColumnStore");
            int height = context.surfaceHeight(4, 5);
            helper.assertTrue(
                    height == metadata.surfaceHeight(4, 5),
                    "Expected the context surface height to come from column metadata");
            helper.assertTrue(context.surfaceBiome(4, 5) != null, "Expected a surface biome");
            helper.assertTrue(context.surfaceBiome(4, 5) != null, "Expected the biome cache to be reusable");
            helper.assertTrue(context.cachedEntryCount() == 2, "Expected exactly height and biome caches");
            VanillaColumnStageSnapshot snapshot = VanillaSectionGenerationAdapter.snapshot(column);
            helper.assertTrue(snapshot.surfaceHeight(4, 5) == height, "Expected snapshot height to match the column");
            helper.assertTrue(snapshot.surfaceBiome(4, 5) != null, "Expected snapshot biome");
            helper.assertTrue(snapshot.twoDimensionalValueCount() == 512, "Expected only 2D snapshot values");
            helper.assertTrue(
                    VanillaSectionGenerationAdapter.columnStageStatuses().size() == 3,
                    "Expected three column generation stages");
        } finally {
            releaseTestChunk(level, chunkPos);
        }

        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void columnMetadataDoesNotRequireLoadedColumn(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + 4900,
                SectionPos.blockToSectionCoord(origin.getZ()) + 4900);
        helper.assertTrue(
                runtime.getColumnStore(chunkPos.toLong()) == null,
                "Expected the metadata fixture column to be unloaded");

        ColumnMetadata metadata = runtime.initializeColumnMetadataSyncForTests(chunkPos.toLong());
        helper.assertTrue(metadata != null, "Column initialization must not require a loaded column");
        helper.assertTrue(metadata.columnKey() == chunkPos.toLong(), "Expected fresh metadata key");
        helper.assertTrue(metadata.surfaceValueCount() == 512, "Expected only 2D metadata values");
        helper.assertTrue(
                runtime.getColumnStore(chunkPos.toLong()) == null,
                "Metadata generation must not load the column");
        VanillaColumnGenerationContext context = runtime.getGenerationColumn(chunkPos.toLong());
        helper.assertTrue(context != null, "Expected a generation context without a loaded column");
        helper.assertTrue(context.column() == null, "Fresh context must not invent a live column");
        helper.assertTrue(
                context.surfaceHeight(0, 0) == metadata.surfaceHeight(0, 0),
                "Fresh context must read the generated metadata");
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void columnMetadataIsPersistedAndReloaded(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            helper.fail("SectionRuntime is not registered for the game test level");
            return;
        }

        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + 4950,
                SectionPos.blockToSectionCoord(origin.getZ()) + 4950);
        helper.assertTrue(
                runtime.getColumnStore(chunkPos.toLong()) == null,
                "Metadata persistence fixture must not be a loaded column");

        ColumnMetadata generated = runtime.initializeColumnMetadataSyncForTests(chunkPos.toLong());
        var storage = new ColumnMetadataStorage(
                level.getServer().getWorldPath(LevelResource.ROOT),
                level.dimension(),
                level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME));
        ColumnMetadata loaded = storage.load(chunkPos.toLong()).orElse(null);
        helper.assertTrue(loaded != null, "Column metadata must be persisted by column initialization");
        for (int z = 0; z < ColumnMetadata.COLUMN_WIDTH; z++) {
            for (int x = 0; x < ColumnMetadata.COLUMN_WIDTH; x++) {
                helper.assertTrue(
                        loaded.surfaceHeight(x, z) == generated.surfaceHeight(x, z),
                        "Persisted surface height must match at " + x + "," + z);
                helper.assertTrue(
                        loaded.surfaceBiome(x, z) != null && generated.surfaceBiome(x, z) != null,
                        "Persisted surface biome must be present at " + x + "," + z);
            }
        }

        ChunkPos uninitialized = new ChunkPos(chunkPos.x + 1, chunkPos.z);
        try {
            runtime.getColumnMetadata(uninitialized.toLong());
            helper.fail("Section consumers must not create missing column metadata on demand");
        } catch (ColumnMetadataUnavailableException expected) {
            // Fail-closed is the contract: missing column metadata means column init failed.
        }
        helper.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void vanillaNoiseSamplerUsesOnlyTargetSectionWindow(GameTestHelper helper) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState[] column = new BlockState[16];
        for (int index = 0; index < column.length; index++) {
            column[index] = stone;
        }

        LevelChunkSection sampled = VanillaNoiseSectionSampler.sample(
                helper.getLevel().registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME),
                SectionPos.asLong(2, 3, -1),
                (blockX, blockZ) -> new NoiseColumn(48, column));

        helper.assertFalse(sampled.hasOnlyAir(), "Expected the sampled section to contain blocks");
        helper.assertTrue(sampled.getBlockState(0, 0, 0).is(Blocks.STONE), "Expected the target section write window");
        helper.assertTrue(sampled.getBlockState(15, 15, 15).is(Blocks.STONE), "Expected the full target section");
        helper.succeed();
    }

    private static ChunkPos reserveTestChunk(ServerLevel level, BlockPos origin, int chunkOffset) {
        ChunkPos chunkPos = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + chunkOffset,
                SectionPos.blockToSectionCoord(origin.getZ()) + chunkOffset);
        level.getChunkSource().addRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
        level.getChunk(chunkPos.x, chunkPos.z);
        return chunkPos;
    }

    private static void releaseTestChunk(ServerLevel level, ChunkPos chunkPos) {
        level.getChunkSource().removeRegionTicket(TicketType.START, chunkPos, 0, Unit.INSTANCE);
    }
}
