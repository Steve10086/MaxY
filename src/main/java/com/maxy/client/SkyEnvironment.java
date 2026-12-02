package com.maxy.client;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.maxy.section.SectionSkyLightSources;
import com.maxy.world.TierRules;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;

/**
 * The sky the camera sees, chosen by the camera's height:
 * <ul>
 *   <li>in a tiered world type, the Nether and End tiers show their vanilla dimension's sky (sky
 *   type, fog, clouds, fixed time of day), from the dimension type {@link TierRules#at} gives;</li>
 *   <li>a normal sky in a section whose default sky light is 0 ({@link
 *   SectionSkyLightSources#defaultSkyLight}, below y 64) is a cave: the sky goes black.</li>
 * </ul>
 * Changes fade: a {@link #darkness} (0 = the sky as is, 1 = black sky, fog and clouds) eases
 * towards the cave state, and a change of sky fades to black, swaps at full darkness and fades
 * back in. Only the sky changes: the lightmap ({@code forceBrightLightmap}) and block shading
 * ({@code constantAmbientLight}) stay the level's, since chunk meshes must not depend on the camera.
 */
public final class SkyEnvironment {
    // ponytail: one fixed fade time; make it a client config if players want to tune it.
    private static final float FADE_SECONDS = 1.5F;
    private static final long MAX_FRAME_NANOS = 100_000_000L;

    /** The sky shown: its dimension type, and its effects (null: the level's own). */
    private record Shown(ClientLevel level, DimensionType type, @Nullable DimensionSpecialEffects sky) {
    }

    private record Key(DimensionSpecialEffects base, DimensionSpecialEffects sky) {
    }

    private record Cache(DimensionSpecialEffects base, @Nullable DimensionSpecialEffects sky, DimensionSpecialEffects mixed) {
    }

    private static final Map<Key, DimensionSpecialEffects> MIXED = new ConcurrentHashMap<>();
    @Nullable
    private static volatile Shown shown;
    @Nullable
    private static volatile Cache cache;
    /** Sky darkness: sky dome, sun, moon, stars and clouds fade (into the fog) and stop being drawn. */
    private static volatile float darkness;
    /** Fog darkness: the fog (and the background) turns black. */
    private static volatile float fogDarkness;
    /** Whether the camera is in a maxy:open_sky biome (kept while its section has not arrived). */
    private static boolean openSkyCamera;
    private static long lastFrameNanos;

    private SkyEnvironment() {
    }

    /** Once per frame, before the fog color (render thread): advances the fade towards the camera's sky. */
    public static void frame(ClientLevel level, Camera camera) {
        long now = System.nanoTime();
        float seconds = Math.min(now - lastFrameNanos, MAX_FRAME_NANOS) / 1.0e9F;
        float step = seconds / FADE_SECONDS;
        lastFrameNanos = now;

        int y = Mth.floor(camera.getPosition().y);
        DimensionType type = TierRules.at(level, y);
        Shown current = shown;
        FogControl.frame(level, camera, seconds, current == null || current.level() != level);
        FrontierFog.frame(level, camera, current == null || current.level() != level);
        // The camera's biome, only from a section that has arrived: a section still on its way is
        // an empty placeholder (plains), which would flip the abyss's look back and forth in flight.
        net.minecraft.core.BlockPos cameraPos = net.minecraft.core.BlockPos.containing(camera.getPosition());
        if (com.maxy.network.ReceivedSections.received(SectionPos.blockToSectionCoord(cameraPos.getX()),
                SectionPos.blockToSectionCoord(cameraPos.getZ()), level.getSectionIndex(cameraPos.getY()))) {
            openSkyCamera = level.getBiome(cameraPos).is(com.maxy.world.TierLight.OPEN_SKY);
        }
        // In the world's cave layers (SkyLayers, below y 64 by default) the sky is a cave's. Biomes tagged maxy:open_sky (World 2's abysses) are a cave
        // environment too, but keep the surface's fog color, unless the abyssBackground setting
        // asks for the cave's black there as well.
        boolean cave = type == level.dimensionType() && level.dimensionType().hasSkyLight()
                && SectionSkyLightSources.defaultSkyLight(level, SectionPos.blockToSectionCoord(y)) == 0;
        boolean blackFog = cave && !(openSkyCamera
                && com.maxy.ClientConfig.ABYSS_BACKGROUND.get() == com.maxy.ClientConfig.AbyssBackground.SURFACE);
        if (current == null || current.level() != level) {
            shown = shown(level, type);
            darkness = cave ? 1.0F : 0.0F;
            fogDarkness = blackFog ? 1.0F : 0.0F;
        } else if (current.type() != type) {
            darkness = Math.min(1.0F, darkness + step);
            fogDarkness = Math.min(1.0F, fogDarkness + step);
            if (darkness >= 1.0F) {
                shown = shown(level, type);
            }
        } else {
            boolean normalSky = current.sky() == null || current.sky().skyType() == DimensionSpecialEffects.SkyType.NORMAL;
            darkness = cave && normalSky ? Math.min(1.0F, darkness + step) : Math.max(0.0F, darkness - step);
            fogDarkness = blackFog && normalSky ? Math.min(1.0F, fogDarkness + step) : Math.max(0.0F, fogDarkness - step);
        }
    }

    private static Shown shown(ClientLevel level, DimensionType type) {
        return new Shown(level, type, type == level.dimensionType() ? null : DimensionSpecialEffects.forType(type));
    }

    @Nullable
    private static Shown shownFor(ClientLevel level) {
        Shown current = shown;
        return current != null && current.level() == level ? current : null;
    }

    /** The level's effects with the shown sky. Called on every effects read (chunk meshing too), so cached. */
    public static DimensionSpecialEffects effects(ClientLevel level, DimensionSpecialEffects base) {
        Shown current = shownFor(level);
        if (current == null) {
            return base;
        }
        DimensionSpecialEffects sky = current.sky() == null ? base : current.sky();
        Cache cached = cache;
        if (cached != null && cached.base() == base && cached.sky() == sky) {
            return cached.mixed();
        }
        DimensionSpecialEffects mixed = MIXED.computeIfAbsent(new Key(base, sky), key -> new Mixed(key.base(), key.sky()));
        cache = new Cache(base, sky, mixed);
        return mixed;
    }

    /** Time of day for the sky: the shown tier's (the Nether's and End's fixed time). */
    public static float timeOfDay(ClientLevel level, float vanilla) {
        Shown current = shownFor(level);
        return current == null || current.sky() == null ? vanilla : current.type().timeOfDay(level.dayTime());
    }

    /** The dimension shader packs (Iris) render for: the shown tier's vanilla dimension. */
    public static ResourceKey<Level> shaderDimension(ClientLevel level, ResourceKey<Level> vanilla) {
        Shown current = shownFor(level);
        if (current == null || current.sky() == null) {
            return vanilla;
        }
        var effects = current.type().effectsLocation();
        return effects.equals(BuiltinDimensionTypes.NETHER_EFFECTS) ? Level.NETHER
                : effects.equals(BuiltinDimensionTypes.END_EFFECTS) ? Level.END : vanilla;
    }

    /** 0 = the sky as is, 1 = black. */
    public static float darkness() {
        return darkness;
    }

    /** 0 = the fog as is, 1 = black. */
    public static float fogDarkness() {
        return fogDarkness;
    }

    /**
     * A sky or cloud color under the darkness: it fades into the fog's color as the sky darkens
     * (the sky dome is not drawn at all once dark), and with the fog towards black.
     */
    public static Vec3 darken(Vec3 color) {
        float d = darkness;
        float fog = fogDarkness;
        if (d <= 0.0F && fog <= 0.0F) {
            return color;
        }
        float[] fogColor = com.mojang.blaze3d.systems.RenderSystem.getShaderFogColor();
        Vec3 faded = d <= 0.0F ? color : color.lerp(new Vec3(fogColor[0], fogColor[1], fogColor[2]), d);
        return fog <= 0.0F ? faded : faded.scale(1.0F - fog);
    }

    /** The fog color under the fog darkness. */
    public static Vector3f darken(Vector3f color) {
        float fog = fogDarkness;
        return fog <= 0.0F ? color : new Vector3f(color).mul(1.0F - fog);
    }

    /** An ARGB color with its RGB darkened. */
    public static int darken(int argb) {
        float d = darkness;
        if (d <= 0.0F) {
            return argb;
        }
        float keep = 1.0F - d;
        int r = (int) ((argb >> 16 & 0xFF) * keep);
        int g = (int) ((argb >> 8 & 0xFF) * keep);
        int b = (int) ((argb & 0xFF) * keep);
        return argb & 0xFF000000 | r << 16 | g << 8 | b;
    }

    /** Rain level as the sky sees it: sun, moon and stars fade out with the darkness. */
    public static float skyRain(float rain) {
        float d = darkness;
        return 1.0F - (1.0F - rain) * (1.0F - d);
    }

    /** {@code sky}'s sky, fog and clouds; {@code base}'s lightmap, shading and weather. */
    private static final class Mixed extends DimensionSpecialEffects {
        private final DimensionSpecialEffects base;
        private final DimensionSpecialEffects sky;
        private final float[] sunrise = new float[4];

        Mixed(DimensionSpecialEffects base, DimensionSpecialEffects sky) {
            super(sky.getCloudHeight(), sky.hasGround(), sky.skyType(), base.forceBrightLightmap(), base.constantAmbientLight());
            this.base = base;
            this.sky = sky;
        }

        @Override
        public Vec3 getBrightnessDependentFogColor(Vec3 fogColor, float brightness) {
            return this.sky.getBrightnessDependentFogColor(fogColor, brightness);
        }

        @Override
        public boolean isFoggyAt(int x, int y) {
            return this.sky.isFoggyAt(x, y);
        }

        @Nullable
        @Override
        public float[] getSunriseColor(float timeOfDay, float partialTicks) {
            float[] color = this.sky.getSunriseColor(timeOfDay, partialTicks);
            float d = darkness;
            if (color == null || d <= 0.0F) {
                return color;
            }
            System.arraycopy(color, 0, this.sunrise, 0, 4);
            this.sunrise[3] *= 1.0F - d;
            return this.sunrise;
        }

        @Override
        public boolean renderSky(ClientLevel level, int ticks, float partialTick, Matrix4f modelViewMatrix, Camera camera,
                Matrix4f projectionMatrix, boolean isFoggy, Runnable setupFog) {
            return this.sky.renderSky(level, ticks, partialTick, modelViewMatrix, camera, projectionMatrix, isFoggy, setupFog);
        }

        @Override
        public boolean renderClouds(ClientLevel level, int ticks, float partialTick, PoseStack poseStack, double camX,
                double camY, double camZ, Matrix4f modelViewMatrix, Matrix4f projectionMatrix) {
            return this.sky.renderClouds(level, ticks, partialTick, poseStack, camX, camY, camZ, modelViewMatrix, projectionMatrix);
        }

        @Override
        public boolean renderSnowAndRain(ClientLevel level, int ticks, float partialTick, LightTexture lightTexture,
                double camX, double camY, double camZ) {
            return this.base.renderSnowAndRain(level, ticks, partialTick, lightTexture, camX, camY, camZ);
        }

        @Override
        public boolean tickRain(ClientLevel level, int ticks, Camera camera) {
            return this.base.tickRain(level, ticks, camera);
        }

        @Override
        public void adjustLightmapColors(ClientLevel level, float partialTicks, float skyDarken, float blockLightRedFlicker,
                float skyLight, int pixelX, int pixelY, Vector3f colors) {
            this.base.adjustLightmapColors(level, partialTicks, skyDarken, blockLightRedFlicker, skyLight, pixelX, pixelY, colors);
        }
    }
}
