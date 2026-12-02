package com.maxy.world;

import java.util.function.Supplier;

import javax.annotation.Nullable;

import com.maxy.MaxYMod;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;

/**
 * Nether and End lighting by biome. In vanilla those dimensions have no sky light: a block's
 * brightness does not depend on sky exposure, only on block light and the dimension's constant
 * light (the Nether's ambient light, the End's brightened lightmap). In a tiered world type, at a
 * position whose biome is tagged {@code maxy:nether_light} or {@code maxy:end_light}:
 * <ul>
 *   <li>sky light reads 0 (both sides: mob spawning and every other light rule match vanilla's);</li>
 *   <li>on the client, block light reads at least a constant floor, the block-light level whose
 *   brightness matches vanilla's constant light there (the lightmap itself is per level).</li>
 * </ul>
 */
public final class TierLight {
    public static final TagKey<Biome> NETHER_LIGHT = TagKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "nether_light"));
    public static final TagKey<Biome> END_LIGHT = TagKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "end_light"));
    /**
     * Vanilla brightness of block light L is f(L) = (L/15) / (4 - 3L/15). The Nether's ambient
     * light 0.1 lifts every block to at least 0.1, f(5) ~ 0.11; the End's brightened lightmap
     * (+25% towards white) to about 0.25, f(8) ~ 0.23.
     */
    private static final int NETHER_FLOOR = 5;
    private static final int END_FLOOR = 8;
    /**
     * World 2's abyss biomes ({@code maxy:abyss_light}): sky light as it propagates (15 under the
     * open pit, sky light being exempt there from the dark default below y 64, see
     * {@link #OPEN_SKY}), but at least {@link #ABYSS_SKY_FLOOR} where it is covered.
     */
    public static final TagKey<Biome> ABYSS_LIGHT = TagKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "abyss_light"));
    public static final int ABYSS_SKY_FLOOR = 9;
    /**
     * Biomes exempt from the sky rules below y 64 (SectionSkyLightSources#defaultSkyLight, the
     * client's cave sky): unloaded sections over them count as open sky, and the camera in them
     * keeps the biome's own sky.
     */
    public static final TagKey<Biome> OPEN_SKY = TagKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, "open_sky"));

    /** {@link #floor}: no rule here. */
    public static final int NONE = -1;
    /** {@link #floor}: the abyss rule (sky light at least {@link #ABYSS_SKY_FLOOR}). */
    public static final int ABYSS = -2;

    /** Client: the level render regions belong to (set by MaxYClientEvents). */
    @Nullable
    public static volatile Supplier<Level> clientLevel;

    private TierLight() {
    }

    /**
     * The light rule at {@code pos}: a constant block-light floor (Nether, End: no sky light),
     * {@link #ABYSS}, or {@link #NONE} where light applies as usual.
     */
    public static int floor(BlockAndTintGetter getter, BlockPos pos) {
        Level level = getter instanceof Level direct ? direct
                : isRenderRegion(getter) && clientLevel != null ? clientLevel.get() : null;
        if (level == null || !(level.dimensionTypeRegistration().is(MaxYWorldTypes.LAYERED_TYPE)
                || level.dimensionTypeRegistration().unwrapKey().map(key -> MaxYWorldTypes.isAbyssTypeId(key.location())).orElse(false))) {
            return NONE;
        }
        Holder<Biome> biome = level.getNoiseBiome(QuartPos.fromBlock(pos.getX()), QuartPos.fromBlock(pos.getY()), QuartPos.fromBlock(pos.getZ()));
        return biome.is(END_LIGHT) ? END_FLOOR : biome.is(NETHER_LIGHT) ? NETHER_FLOOR : biome.is(ABYSS_LIGHT) ? ABYSS : NONE;
    }

    public static int brightness(BlockAndTintGetter getter, LightLayer layer, BlockPos pos, int value, int floor) {
        if (floor == ABYSS) {
            return layer == LightLayer.SKY ? Math.max(value, ABYSS_SKY_FLOOR) : value;
        }
        if (layer == LightLayer.SKY) {
            return 0;
        }
        return isClient(getter) ? Math.max(value, floor) : value;
    }

    /** {@code getRawBrightness} under rule {@code floor}: {@code max(sky - amount, block)} with the rule's light. */
    public static int rawBrightness(BlockAndTintGetter getter, BlockPos pos, int amount, int floor) {
        int block = getter.getBrightness(LightLayer.BLOCK, pos);
        return floor == ABYSS ? Math.max(getter.getBrightness(LightLayer.SKY, pos) - amount, block) : block;
    }

    public static boolean isClient(BlockAndTintGetter getter) {
        return getter instanceof Level level ? level.isClientSide() : isRenderRegion(getter);
    }

    /**
     * A client render region (chunk meshing: vanilla's, or Sodium's level slice). Server-side
     * regions (world generation) are never client.
     */
    private static boolean isRenderRegion(BlockAndTintGetter getter) {
        String name = getter.getClass().getName();
        return name.startsWith("net.minecraft.client.") || name.startsWith("net.caffeinemc.mods.sodium.client.");
    }
}
