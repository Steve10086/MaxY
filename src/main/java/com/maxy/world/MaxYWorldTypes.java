package com.maxy.world;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;

import com.maxy.MaxYMod;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * MaxY's world types. Their noise settings are data (data/maxy/worldgen); what data cannot say
 * lives here, keyed by the settings instance bound from the server's registries at start.
 */
public final class MaxYWorldTypes {
    public static final ResourceKey<NoiseGeneratorSettings> LAYERED =
            ResourceKey.create(Registries.NOISE_SETTINGS, ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "layered"));

    public static final ResourceKey<net.minecraft.world.level.dimension.DimensionType> LAYERED_TYPE = ResourceKey.create(
            Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "layered"));

    /** World 2: the deep world with its abysses. */
    public static final ResourceKey<NoiseGeneratorSettings> ABYSS =
            ResourceKey.create(Registries.NOISE_SETTINGS, ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "abyss"));

    public static final ResourceKey<net.minecraft.world.level.dimension.DimensionType> ABYSS_TYPE = ResourceKey.create(
            Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "abyss"));

    public enum Tier {
        NETHER,
        OVERWORLD,
        END
    }

    /**
     * World 1's tiers: Nether [netherBottom, netherTop), Overworld [netherTop, endBottom), End
     * [endBottom, endTop). The Nether tier is vanilla's 128-block Nether stretched x2, its lava
     * sea at {@code netherLavaLevel}; the End tier is vanilla's End shifted up by {@code endShift}.
     */
    public record Tiers(int netherBottom, int netherTop, int endBottom, int endTop, int netherLavaLevel, int endShift) {
        public Tier tierAt(int y) {
            return y < this.netherTop ? Tier.NETHER : y >= this.endBottom ? Tier.END : Tier.OVERWORLD;
        }

        /** World range [min, max) of a tier. */
        public int tierMin(Tier tier) {
            return switch (tier) {
                case NETHER -> this.netherBottom;
                case OVERWORLD -> this.netherTop;
                case END -> this.endBottom;
            };
        }

        public int tierMax(Tier tier) {
            return switch (tier) {
                case NETHER -> this.netherTop;
                case OVERWORLD -> this.endBottom;
                case END -> this.endTop;
            };
        }

        /** The nether tier's Y at the same relative height as overworld-tier Y {@code y} (clamped to the tier). */
        public int overworldToNether(int y) {
            int overworld = Math.max(this.netherTop, Math.min(this.endBottom - 1, y));
            return this.netherBottom + (int) ((long) (overworld - this.netherTop) * (this.netherTop - this.netherBottom)
                    / (this.endBottom - this.netherTop));
        }

        public int netherToOverworld(int y) {
            int nether = Math.max(this.netherBottom, Math.min(this.netherTop - 1, y));
            return this.netherTop + (int) ((long) (nether - this.netherBottom) * (this.endBottom - this.netherTop)
                    / (this.netherTop - this.netherBottom));
        }
    }

    public static final Tiers LAYERED_TIERS = new Tiers(-320, -64, 320, 704, -256, 448);

    private static final DeferredRegister<MapCodec<? extends BiomeSource>> BIOME_SOURCES =
            DeferredRegister.create(Registries.BIOME_SOURCE, MaxYMod.MODID);
    private static final DeferredRegister<MapCodec<? extends DensityFunction>> DENSITY_FUNCTION_TYPES =
            DeferredRegister.create(Registries.DENSITY_FUNCTION_TYPE, MaxYMod.MODID);

    /**
     * Identity-keyed snapshot of the bound settings instances: {@link NoiseGeneratorSettings} is a
     * record containing the entire {@code NoiseRouter} and {@code SurfaceRules} trees, so structural
     * {@code hashCode()} in a normal {@code HashMap}/{@code ConcurrentHashMap} recursively hashes
     * thousands of AST nodes on every lookup. Rebuilt once at server start in {@link #bind}.
     */
    private record SettingsBindings(
            IdentityHashMap<NoiseGeneratorSettings, Tiers> tiersBySettings,
            Set<NoiseGeneratorSettings> abyssSettings,
            Set<NoiseGeneratorSettings> deepSettings) {
        static final SettingsBindings EMPTY = new SettingsBindings(
                new IdentityHashMap<>(),
                Collections.newSetFromMap(new IdentityHashMap<>()),
                Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private static volatile SettingsBindings bindings = SettingsBindings.EMPTY;

    static {
        BIOME_SOURCES.register("tiered", () -> TieredBiomeSource.CODEC);
        BIOME_SOURCES.register("abyss", () -> AbyssBiomeSource.CODEC);
        DENSITY_FUNCTION_TYPES.register("abyss", () -> AbyssDensity.DATA_CODEC);
    }

    private MaxYWorldTypes() {
    }

    public static void register(IEventBus modEventBus) {
        BIOME_SOURCES.register(modEventBus);
        DENSITY_FUNCTION_TYPES.register(modEventBus);
    }

    /**
     * Server start: binds the settings instances of this server's registries, World 2's abysses to
     * the world seed, and World 2's column window.
     */
    public static void bind(RegistryAccess registries, long seed) {
        IdentityHashMap<NoiseGeneratorSettings, Tiers> bySettings = new IdentityHashMap<>();
        Set<NoiseGeneratorSettings> abyssSettings = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<NoiseGeneratorSettings> deepSettings = Collections.newSetFromMap(new IdentityHashMap<>());
        var noiseSettings = registries.registryOrThrow(Registries.NOISE_SETTINGS);
        noiseSettings.getOptional(LAYERED).ifPresent(settings -> bySettings.put(settings, LAYERED_TIERS));
        noiseSettings.getOptional(ABYSS).ifPresent(settings -> {
            abyssSettings.add(settings);
            deepSettings.add(settings);
            com.maxy.api.MaxYApi.registerColumnNoiseWindow(ABYSS, abyssWindow(settings));
            com.maxy.api.MaxYApi.registerFarSections(ABYSS, MaxYWorldTypes::abyssFarSections);
        });
        // The deep worlds: vanilla's overworld router moved down to their depth, no abysses. Their column window is vanilla's.
        for (var entry : noiseSettings.entrySet()) {
            ResourceLocation id = entry.getKey().location();
            if (MaxYMod.MODID.equals(id.getNamespace()) && id.getPath().startsWith(DEEP_PREFIX)) {
                deepSettings.add(entry.getValue());
                com.maxy.api.MaxYApi.registerColumnNoiseWindow(entry.getKey(),
                        com.maxy.section.generation.VanillaColumnWindows.overworldLike(entry.getValue()));
            }
        }
        bindings = new SettingsBindings(bySettings, abyssSettings, deepSettings);
        Abyss.bind(seed);
    }

    /** Id prefix of the deep worlds' dimension types and noise settings ({@code maxy:deep_<depth>}). */
    public static final String DEEP_PREFIX = "deep_";

    /** Whether {@code settings} are World 2's (its abysses apply). */
    public static boolean isAbyss(NoiseGeneratorSettings settings) {
        return settings != null && bindings.abyssSettings().contains(settings);
    }

    /** Whether {@code settings} generate the deep bands below vanilla's minimum (World 2, or a deep world). */
    public static boolean isDeep(NoiseGeneratorSettings settings) {
        return settings != null && bindings.deepSettings().contains(settings);
    }

    /** Whether {@code level} is World 2, by its dimension type id (both sides, any LevelReader). */
    public static boolean isAbyssWorld(net.minecraft.world.level.LevelReader level) {
        ResourceLocation id = level.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE).getKey(level.dimensionType());
        return isAbyssTypeId(id);
    }

    /**
     * Whether a dimension type id is World 2's: {@code maxy:abyss}, or a variant of it that differs only in height
     * ({@code maxy:abyss_*}, the height-curve test worlds' datapack types: same generator, taller dimension).
     */
    public static boolean isAbyssTypeId(@Nullable ResourceLocation id) {
        return id != null && MaxYMod.MODID.equals(id.getNamespace())
                && (id.getPath().equals("abyss") || id.getPath().startsWith("abyss_"));
    }

    /** Whether {@code level} is one of MaxY's world types (both sides). */
    public static boolean isMaxYWorld(net.minecraft.world.level.LevelReader level) {
        return tiersOf(level) != null || isAbyssWorld(level);
    }

    /** Margin of World 2's abyss windows around the terraces they must contain. */
    private static final int ABYSS_WINDOW_MARGIN = 16;

    /**
     * World 2's column window:
     * <ul>
     *   <li>a chunk wholly inside an abyss's pit: only its terraces, from the deepest one the pit
     *   opens to up to the shallowest (above it the column is the pit's open air, which the window
     *   contract gives for free);</li>
     *   <li>a chunk on a pit's wall: vanilla's overworld window reaching down to the deepest
     *   terrace;</li>
     *   <li>elsewhere: vanilla's overworld window.</li>
     * </ul>
     */
    private static com.maxy.api.ColumnNoiseWindow abyssWindow(NoiseGeneratorSettings settings) {
        com.maxy.api.ColumnNoiseWindow surface = com.maxy.section.generation.VanillaColumnWindows.overworldLike(settings);
        return (column, randomState) -> {
            Abyss abyss = Abyss.get();
            int deepest = abyss.deepestOpening(column.x, column.z);
            if (deepest == Integer.MAX_VALUE) {
                return surface.range(column, randomState);
            }
            int open = abyss.openAbove(column.x, column.z);
            if (open != Integer.MAX_VALUE) {
                return new com.maxy.api.ColumnNoiseWindow.Range(deepest - ABYSS_WINDOW_MARGIN, open + ABYSS_WINDOW_MARGIN);
            }
            com.maxy.api.ColumnNoiseWindow.Range range = surface.range(column, randomState);
            return range == null ? null
                    : new com.maxy.api.ColumnNoiseWindow.Range(Math.min(range.minY(), deepest - ABYSS_WINDOW_MARGIN), range.maxY());
        };
    }

    /**
     * World 2's far sections: a pit's walls face it below the heightmap's surface. A chunk the pit (its own or
     * a neighbour's, whose air may lie right past the border) can open to down to some depth declares every
     * section from that depth up to its surface: the faces, not solid ground behind the pit's air.
     */
    static void abyssFarSections(net.minecraft.world.level.ChunkPos column,
            net.minecraft.world.level.levelgen.RandomState randomState,
            it.unimi.dsi.fastutil.ints.IntSet surface, it.unimi.dsi.fastutil.ints.IntSet air) {
        Abyss abyss = Abyss.get();
        com.maxy.section.FarRingSections.declareFaces(column.x, column.z, abyss::deepestOpening, ABYSS_WINDOW_MARGIN, surface, air);
    }

    /**
     * World 2's aquifers: none inside an abyss's pit (its open air is not a cave to flood), no water
     * beside or below the pit's air, no lava in an abyss's biome region (stone instead, walling it
     * off), vanilla's elsewhere.
     */
    public static Aquifer abyssAquifer(Aquifer aquifer) {
        return new Aquifer() {
            private boolean scheduleUpdate;

            @Override
            @Nullable
            public BlockState computeSubstance(DensityFunction.FunctionContext context, double substance) {
                if (substance <= 0.0) {
                    int x = context.blockX();
                    int z = context.blockZ();
                    if (Abyss.get().carve(x, context.blockY(), z, AbyssDensity.distance(x, z)) <= 0.0) {
                        this.scheduleUpdate = false;
                        return Blocks.AIR.defaultBlockState();
                    }
                }
                BlockState state = aquifer.computeSubstance(context, substance);
                this.scheduleUpdate = aquifer.shouldScheduleFluidUpdate();
                if (state != null && state.is(Blocks.WATER)
                        && Abyss.hasPitAirBesideOrBelow(context.blockX(), context.blockY(), context.blockZ())) {
                    this.scheduleUpdate = false;
                    return Abyss.rockAt(context.blockX(), context.blockY(), context.blockZ());
                }
                if (state != null && state.is(Blocks.LAVA)
                        && Abyss.inBiomeRegion(context.blockY(), AbyssDensity.distance(context.blockX(), context.blockZ()))) {
                    // Stone, not air: where a lake is cut in half, the cut is a wall.
                    this.scheduleUpdate = false;
                    return Blocks.STONE.defaultBlockState();
                }
                return state;
            }

            @Override
            public boolean shouldScheduleFluidUpdate() {
                return this.scheduleUpdate;
            }
        };
    }

    @Nullable
    public static Tiers tiers(NoiseGeneratorSettings settings) {
        return settings == null ? null : bindings.tiersBySettings().get(settings);
    }

    /**
     * The tiers of a level (or a generation region of it) by its dimension type id: works on both
     * sides and in any LevelReader. Null outside tiered world types.
     */
    @Nullable
    public static Tiers tiersOf(net.minecraft.world.level.LevelReader level) {
        ResourceLocation id = level.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE).getKey(level.dimensionType());
        return LAYERED_TYPE.location().equals(id) ? LAYERED_TIERS : null;
    }

    /** The tiers of {@code level}'s generator, or null when it is not a tiered world type. */
    @Nullable
    public static Tiers tiers(net.minecraft.world.level.Level level) {
        return level instanceof net.minecraft.server.level.ServerLevel serverLevel
                && serverLevel.getChunkSource().getGenerator() instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator noise
                ? tiers(noise.generatorSettings().value())
                : null;
    }

    private static final int[] NO_BANDS = new int[0];

    /** Height band tops (see HeightBand) of tiered settings: the Overworld and Nether tier tops. */
    public static int[] heightBands(NoiseGeneratorSettings settings) {
        Tiers tiers = tiers(settings);
        return tiers == null ? NO_BANDS : new int[] {tiers.endBottom(), tiers.netherTop()};
    }

    /** The height band a tier's features see, or null for the whole column (the top tier). */
    @Nullable
    public static Integer bandTop(Tiers tiers, Tier tier) {
        return switch (tier) {
            case NETHER -> tiers.netherTop();
            case OVERWORLD -> tiers.endBottom();
            case END -> null;
        };
    }

    /**
     * The global fluid picker for tiered settings, or null for any other settings: the Nether
     * tier's lava sea and open caverns, the Overworld tier's vanilla lava (below -54) and sea,
     * air in the End tier.
     */
    @Nullable
    public static Aquifer.FluidPicker fluidPicker(NoiseGeneratorSettings settings) {
        if (isDeep(settings)) {
            return DeepBands.fluid(settings.seaLevel(), new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid()),
                    settings.noiseSettings().minY());
        }
        Tiers tiers = tiers(settings);
        if (tiers == null) {
            return null;
        }
        Aquifer.FluidStatus netherLava = new Aquifer.FluidStatus(tiers.netherLavaLevel(), Blocks.LAVA.defaultBlockState());
        Aquifer.FluidStatus air = new Aquifer.FluidStatus(DimensionType.WAY_BELOW_MIN_Y, Blocks.AIR.defaultBlockState());
        Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        Aquifer.FluidStatus sea = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        return (x, y, z) -> {
            if (y < tiers.netherTop()) {
                return y < tiers.netherLavaLevel() ? netherLava : air;
            }
            if (y >= tiers.endBottom()) {
                return air;
            }
            return y < Math.min(-54, settings.seaLevel()) ? lava : sea;
        };
    }

    /**
     * Overworld aquifers only in the Overworld tier; elsewhere the plain fluid picker, as vanilla's
     * Nether and End (aquifers disabled).
     */
    public static Aquifer tiered(Aquifer overworld, Aquifer.FluidPicker picker, Tiers tiers) {
        return new Aquifer() {
            private boolean scheduleUpdate;

            @Override
            @Nullable
            public BlockState computeSubstance(DensityFunction.FunctionContext context, double substance) {
                int y = context.blockY();
                if (tiers.tierAt(y) == Tier.OVERWORLD) {
                    BlockState state = overworld.computeSubstance(context, substance);
                    this.scheduleUpdate = overworld.shouldScheduleFluidUpdate();
                    return state;
                }
                this.scheduleUpdate = false;
                return substance > 0.0 ? null : picker.computeFluid(context.blockX(), y, context.blockZ()).at(y);
            }

            @Override
            public boolean shouldScheduleFluidUpdate() {
                return this.scheduleUpdate;
            }
        };
    }
}
