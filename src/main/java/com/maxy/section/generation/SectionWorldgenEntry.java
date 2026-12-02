package com.maxy.section.generation;

import java.util.Objects;

import com.maxy.Config;
import com.maxy.section.SectionRuntime;

import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.LevelStem;

/**
 * Worldgen entry decision for P3.
 *
 * <p>A level is P3-managed when its runtime exists and its generator is a supported vanilla
 * family. Custom generators are rejected when the runtime is created; they must not silently
 * fall back to vanilla column generation before P3-B defines a capability contract.</p>
 */
public final class SectionWorldgenEntry {
    /** The MaxY dimension: the managed level of real worlds, and the one GameTest adds to its world. */
    public static final ResourceLocation TALL_ID = ResourceLocation.fromNamespaceAndPath("maxy", "maxy_tall");
    public static final ResourceKey<Level> TALL_DIMENSION = ResourceKey.create(Registries.DIMENSION, TALL_ID);
    public static final ResourceKey<LevelStem> TALL_STEM = ResourceKey.create(Registries.LEVEL_STEM, TALL_ID);

    private SectionWorldgenEntry() {
    }

    /**
     * GameTest's flat overworld is a test fixture: it keeps vanilla worldgen, so P3 section writes cannot overwrite test
     * structures, and tests that exercise P3 use explicit sessions. The tall dimension is not a fixture: tests run it as
     * a real world runs it.
     */
    public static boolean isTestFixture(ServerLevel level) {
        return level.getServer() instanceof GameTestServer && !TALL_DIMENSION.equals(level.dimension());
    }

    public static boolean isManaged(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        if (isTestFixture(level)) {
            return false;
        }
        return Config.p3Enabled()
                && SectionRuntime.get(level) != null
                && kind(level).supported();
    }

    /**
     * Managed and the generator's {@code createBiomes} is vanilla's: vanilla's whole-column
     * BIOMES step is skipped (sections fill their own biomes) and biome queries on sections that
     * are not loaded are answered from the biome source. A generator overriding
     * {@code createBiomes} keeps the vanilla step.
     */
    public static boolean ownsBiomes(ServerLevel level) {
        return isManaged(level) && !OVERRIDES_CREATE_BIOMES.get(level.getChunkSource().getGenerator().getClass());
    }

    /** {@code level}'s biome at quart {@code (x, y, z)} straight from its biome source. */
    public static net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> noiseBiome(
            ServerLevel level, int quartX, int quartY, int quartZ) {
        return level.getChunkSource().getGenerator().getBiomeSource()
                .getNoiseBiome(quartX, quartY, quartZ, level.getChunkSource().randomState().sampler());
    }

    private static final ClassValue<Boolean> OVERRIDES_CREATE_BIOMES = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("createBiomes",
                        net.minecraft.world.level.levelgen.RandomState.class,
                        net.minecraft.world.level.levelgen.blending.Blender.class,
                        net.minecraft.world.level.StructureManager.class,
                        net.minecraft.world.level.chunk.ChunkAccess.class).getDeclaringClass() != ChunkGenerator.class
                        // The noise generator's own createBiomes is vanilla's too (it only fills the sections from the
                        // biome source); a subclass overriding it again keeps the vanilla step.
                        && type.getMethod("createBiomes",
                        net.minecraft.world.level.levelgen.RandomState.class,
                        net.minecraft.world.level.levelgen.blending.Blender.class,
                        net.minecraft.world.level.StructureManager.class,
                        net.minecraft.world.level.chunk.ChunkAccess.class).getDeclaringClass()
                                != net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.class;
            } catch (NoSuchMethodException exception) {
                return true;
            }
        }
    };

    public static VanillaSectionGeneratorKind kind(ServerLevel level) {
        Objects.requireNonNull(level, "level");
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        return VanillaSectionGenerationAdapter.kind(generator);
    }
}
