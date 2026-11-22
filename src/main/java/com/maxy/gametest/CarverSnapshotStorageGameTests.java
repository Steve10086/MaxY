package com.maxy.gametest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import com.maxy.MaxYMod;
import com.maxy.section.store.CarverSnapshotStorage;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** CarverSnapshotStorage: a column's record survives a reopen, and a rewrite or delete replaces it. */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class CarverSnapshotStorageGameTests {
    private CarverSnapshotStorageGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 200)
    public static void snapshotsSurviveReopenPerColumnAndDeleteCleanly(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Registry<Biome> biomes = level.registryAccess().registryOrThrow(Registries.BIOME);
        Path root;
        try {
            root = Files.createTempDirectory("maxy-carver-snapshots");
        } catch (IOException exception) {
            helper.fail("Could not create a temporary directory: " + exception.getMessage());
            return;
        }
        try {
            ChunkPos column = new ChunkPos(1700, 1700);
            ChunkPos neighbour = new ChunkPos(1701, 1700);
            LevelChunkSection stone = section(biomes, Blocks.STONE.defaultBlockState());
            LevelChunkSection deepslate = section(biomes, Blocks.DEEPSLATE.defaultBlockState());

            CarverSnapshotStorage first = new CarverSnapshotStorage(root, level.dimension(), biomes);
            first.save(column, CarverSnapshotStorage.encode(Map.of(-4, stone, 3, deepslate)));
            first.save(neighbour, CarverSnapshotStorage.encode(Map.of(0, stone)));
            helper.assertTrue(first.flush(), "Expected every carver record to reach the disk");
            first.close();

            CarverSnapshotStorage reopened = new CarverSnapshotStorage(root, level.dimension(), biomes);
            Map<Integer, LevelChunkSection> loaded = reopened.load(column);
            helper.assertTrue(loaded.keySet().equals(Set.of(-4, 3)),
                    "Expected the column's sections -4 and 3 after a reopen, got " + loaded.keySet());
            helper.assertTrue(sameBlocks(loaded.get(-4), stone) && sameBlocks(loaded.get(3), deepslate),
                    "Expected the reloaded snapshots to hold the saved block states");
            helper.assertTrue(reopened.load(neighbour).keySet().equals(Set.of(0)),
                    "Expected the neighbouring column's record to be stored separately");

            reopened.save(column, null);
            helper.assertTrue(reopened.flush(), "Expected the delete to reach the disk");
            helper.assertTrue(reopened.load(column).isEmpty(), "Expected a deleted column record to be empty");
            helper.assertTrue(reopened.load(neighbour).size() == 1,
                    "Expected deleting one column to leave the neighbouring record intact");
            reopened.close();
            helper.succeed();
        } finally {
            deleteTree(root);
        }
    }

    private static LevelChunkSection section(Registry<Biome> biomes, BlockState state) {
        LevelChunkSection section = new LevelChunkSection(biomes);
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    section.setBlockState(x, y, z, state);
                }
            }
        }
        return section;
    }

    private static boolean sameBlocks(LevelChunkSection actual, LevelChunkSection expected) {
        if (actual == null) {
            return false;
        }
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (actual.getBlockState(x, y, z) != expected.getBlockState(x, y, z)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static void deleteTree(Path root) {
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (IOException ignored) {
            // A leftover temporary directory does not fail the test.
        }
    }
}
