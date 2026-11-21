package com.maxy.gametest;

import java.util.ArrayList;
import java.util.List;

import com.maxy.section.SectionStatus;
import com.maxy.section.generation.VanillaSectionFinalStateSource;
import com.maxy.section.generation.VanillaSectionGenerationPipeline;
import com.maxy.section.generation.VanillaSectionGenerationSession;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * Dev probe for P3-B ({@code /maxy compat}): for a grid of columns of the live level, MaxY's
 * section pipeline (EMPTY to SURFACE, every section) against the generator's own whole-chunk
 * calls ({@code createBiomes}, {@code fillFromNoise}, {@code buildSurface}) on a fresh ProtoChunk,
 * with whatever mods are loaded. Blocks and quart biomes must be identical.
 */
public final class CompatProbe {
    private CompatProbe() {
    }

    public static List<String> run(ServerLevel level, int chunkX, int chunkZ, int grid, int spacing) {
        if (!(level.getChunkSource().getGenerator() instanceof NoiseBasedChunkGenerator generator)) {
            return List.of("not a noise-based generator: " + level.getChunkSource().getGenerator().getClass().getName());
        }
        RandomState randomState = level.getChunkSource().randomState();
        List<String> lines = new ArrayList<>();
        int columns = 0;
        int sections = 0;
        long blockMismatches = 0;
        long biomeMismatches = 0;
        int firstReports = 0;
        java.util.Map<String, Integer> biomeNamespaces = new java.util.TreeMap<>();
        long maxyNanos = 0;
        long vanillaNanos = 0;
        for (int i = 0; i < grid; i++) {
            for (int j = 0; j < grid; j++) {
                ChunkPos pos = new ChunkPos(chunkX + i * spacing, chunkZ + j * spacing);
                // Structure starts for the column (the Beardifier reads them on both sides).
                level.getChunk(pos.x, pos.z);
                columns++;
                long start = System.nanoTime();
                List<LevelChunkSection> maxy = new ArrayList<>();
                for (int sectionY = level.getMinSection(); sectionY < level.getMaxSection(); sectionY++) {
                    maxy.add(maxySection(level, generator, randomState, pos, sectionY));
                }
                maxyNanos += System.nanoTime() - start;
                start = System.nanoTime();
                ProtoChunk vanilla = vanillaColumn(level, generator, randomState, pos);
                vanillaNanos += System.nanoTime() - start;
                for (int index = 0; index < maxy.size(); index++) {
                    LevelChunkSection a = maxy.get(index);
                    LevelChunkSection b = vanilla.getSection(index);
                    int sectionY = level.getMinSection() + index;
                    if (a == null) {
                        if (!b.hasOnlyAir()) {
                            blockMismatches++;
                            if (firstReports++ < 8) {
                                lines.add(pos + " section " + sectionY + ": MaxY has no noise coverage, vanilla is not air");
                            }
                        }
                        continue;
                    }
                    sections++;
                    for (int k = 0; k < 4096; k++) {
                        int x = k & 15;
                        int y = (k >> 8) & 15;
                        int z = (k >> 4) & 15;
                        BlockState sa = a.getBlockState(x, y, z);
                        BlockState sb = b.getBlockState(x, y, z);
                        if (sa != sb) {
                            blockMismatches++;
                            if (firstReports++ < 8) {
                                lines.add(String.format("%s block %d,%d,%d: MaxY %s vs vanilla %s", pos,
                                        pos.getMinBlockX() + x, SectionPos.sectionToBlockCoord(sectionY) + y, pos.getMinBlockZ() + z, sa, sb));
                            }
                        }
                    }
                    for (int k = 0; k < 64; k++) {
                        Holder<Biome> ba = a.getNoiseBiome(k & 3, (k >> 4) & 3, (k >> 2) & 3);
                        Holder<Biome> bb = b.getNoiseBiome(k & 3, (k >> 4) & 3, (k >> 2) & 3);
                        biomeNamespaces.merge(name(bb).split(":")[0], 1, Integer::sum);
                        if (!ba.equals(bb)) {
                            biomeMismatches++;
                            if (firstReports++ < 8) {
                                lines.add(String.format("%s quart %d,%d,%d: MaxY %s vs vanilla %s", pos,
                                        QuartPos.fromSection(pos.x) + (k & 3), QuartPos.fromSection(sectionY) + ((k >> 4) & 3),
                                        QuartPos.fromSection(pos.z) + ((k >> 2) & 3), name(ba), name(bb)));
                            }
                        }
                    }
                }
            }
        }
        lines.add(0, String.format("MaxY compat %s: %d columns, %d sections, %d block and %d biome mismatches;"
                        + " MaxY %.1f ms/column, vanilla %.1f ms/column",
                level.dimension().location(), columns, sections, blockMismatches, biomeMismatches,
                maxyNanos / 1e6 / columns, vanillaNanos / 1e6 / columns));
        lines.add(1, "  quart biomes by namespace: " + biomeNamespaces);
        return lines;
    }

    /** Waits running server tasks: the generator's worker reads structures through the server thread. */
    private static <T> T join(ServerLevel level, java.util.concurrent.CompletableFuture<T> future) {
        level.getServer().managedBlock(future::isDone);
        return future.join();
    }

    private static String name(Holder<Biome> biome) {
        return biome.unwrapKey().map(key -> key.location().toString()).orElse("?");
    }

    private static LevelChunkSection maxySection(ServerLevel level, NoiseBasedChunkGenerator generator,
            RandomState randomState, ChunkPos pos, int sectionY) {
        ProtoChunk column = new ProtoChunk(pos, UpgradeData.EMPTY,
                LevelHeightAccessor.create(level.getMinBuildHeight(), level.getHeight()),
                level.registryAccess().registryOrThrow(Registries.BIOME), null);
        VanillaSectionFinalStateSource finalState = VanillaSectionFinalStateFixtures.completeRegion(
                pos, column.getMinSection(), column.getMaxSection(), sectionY);
        VanillaSectionGenerationSession session = VanillaSectionGenerationSession.create(
                level, column, sectionY, generator, randomState, finalState);
        if (!session.hasNoiseCoverage()) {
            return null;
        }
        new VanillaSectionGenerationPipeline().generate(session, SectionStatus.EMPTY, SectionStatus.SURFACE);
        return session.targetSection();
    }

    private static ProtoChunk vanillaColumn(ServerLevel level, NoiseBasedChunkGenerator generator,
            RandomState randomState, ChunkPos pos) {
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level,
                level.registryAccess().registryOrThrow(Registries.BIOME), null);
        join(level, generator.createBiomes(randomState, Blender.empty(), level.structureManager(), chunk));
        chunk.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES);
        join(level, generator.fillFromNoise(Blender.empty(), randomState, level.structureManager(), chunk));
        // WorldGenRegion's biome manager: this chunk's biomes, the biome source elsewhere.
        BiomeManager biomes = new BiomeManager((quartX, quartY, quartZ) ->
                QuartPos.toSection(quartX) == pos.x && QuartPos.toSection(quartZ) == pos.z
                        ? chunk.getNoiseBiome(quartX, quartY, quartZ)
                        : generator.getBiomeSource().getNoiseBiome(quartX, quartY, quartZ, randomState.sampler()),
                BiomeManager.obfuscateSeed(level.getSeed()));
        generator.buildSurface(chunk, new WorldGenerationContext(generator, level), randomState, level.structureManager(),
                biomes, level.registryAccess().registryOrThrow(Registries.BIOME), Blender.empty());
        return chunk;
    }
}
