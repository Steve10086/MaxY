package com.maxy.client;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.mojang.blaze3d.shaders.FogShape;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.material.FogType;

/**
 * Unified control of the environment fog: the fog of open air, as opposed to fluids and blindness
 * or darkness, which keep vanilla's. Vanilla has two environment fogs, the clear distance fog and
 * the thick fog of foggy skies (the Nether) and boss fights, and switches between them instantly.
 * Here they are the two ends of a {@linkplain #thickness() thickness} that eases towards the
 * strongest {@link Source} request, so the Nether's fog thins out slowly when the camera leaves
 * the Nether tier. Both ends are vanilla's cylindrical or spherical fog, whose vertical reach is
 * the horizontal render distance: a vertical view distance below it (Config.VERTICAL_VIEW_DISTANCE)
 * leaves the loaded range's vertical edges before the fog.
 */
public final class FogControl {
    // ponytail: one fixed fade time; make it a client config if players want to tune it.
    private static final float FADE_SECONDS = 3.0F;

    /** A fog request: 0 = clear distance fog, 1 = vanilla's thick fog. */
    @FunctionalInterface
    public interface Source {
        float thickness(ClientLevel level, Camera camera);
    }

    private static final List<Source> SOURCES = new CopyOnWriteArrayList<>();

    static {
        // Vanilla's: a foggy sky (the shown one, see SkyEnvironment) or a boss fight's world fog.
        register((level, camera) -> level.effects().isFoggyAt(Mth.floor(camera.getPosition().x), Mth.floor(camera.getPosition().z))
                || Minecraft.getInstance().gui.getBossOverlay().shouldCreateWorldFog() ? 1.0F : 0.0F);
    }

    private static volatile float thickness;
    private static boolean initialized;

    private FogControl() {
    }

    public static void register(Source source) {
        SOURCES.add(source);
    }

    /** 0 = clear distance fog, 1 = thick fog. */
    public static float thickness() {
        return thickness;
    }

    /** Once per frame (render thread): eases the thickness towards the strongest request. */
    static void frame(ClientLevel level, Camera camera, float seconds, boolean levelChanged) {
        float target = 0.0F;
        for (Source source : SOURCES) {
            target = Math.max(target, Mth.clamp(source.thickness(level, camera), 0.0F, 1.0F));
        }
        if (levelChanged || !initialized) {
            initialized = true;
            thickness = target;
            return;
        }
        float step = seconds / FADE_SECONDS;
        float current = thickness;
        thickness = current < target ? Math.min(target, current + step) : Math.max(target, current - step);
    }

    /** The fog mode last set up (terrain fog gets the vertical scale) and whether clouds are drawing. */
    private static volatile FogRenderer.FogMode mode = FogRenderer.FogMode.FOG_TERRAIN;
    private static volatile boolean clouds;

    public static void mode(FogRenderer.FogMode fogMode) {
        mode = fogMode;
    }

    public static void clouds(boolean drawing) {
        clouds = drawing;
    }

    /**
     * Vertical fog: the loaded range reaches {@code verticalViewDistance} sections above and below
     * the player (VerticalViewPayload), often less than the render distance. Terrain fog's vertical
     * distance is scaled by {@code fogEnd / vertical reach}, so the vertical edges fade into fog like
     * the horizontal ones. The scale rides in the fog shape uniform: {@code shape | round(scale * 256)
     * << 1}, decoded by MaxY's fog includes (vanilla's fog.glsl, Sodium's getFragDistance). Not for
     * the sky or clouds, nor under a shader pack (its own shaders read the uniform).
     */
    public static int encodeShape(int index) {
        int sections = com.maxy.network.VerticalViewPayload.clientSections;
        if (sections < 0 || clouds || mode != FogRenderer.FogMode.FOG_TERRAIN || IrisShaders.inUse()) {
            return index;
        }
        float scale = com.mojang.blaze3d.systems.RenderSystem.getShaderFogEnd() / Math.max(16.0F, sections * 16.0F);
        if (!(scale > 1.0F)) {
            return index;
        }
        return index | Math.min(Math.round(scale * 256.0F), 1 << 20) << 1;
    }

    /** {@code source} with the function starting at {@code header} (to its closing brace at a line start) replaced. */
    public static String replaceFunction(String source, String header, String replacement) {
        int start = source == null ? -1 : source.indexOf(header);
        int end = start < 0 ? -1 : source.indexOf("\n}", start);
        return end < 0 ? source : source.substring(0, start) + replacement + source.substring(end + 2);
    }

    /** Iris's public API, by reflection (Iris is optional). */
    private static final class IrisShaders {
        private static final java.lang.invoke.MethodHandle IN_USE = find();

        private static java.lang.invoke.MethodHandle find() {
            try {
                Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                Object instance = api.getMethod("getInstance").invoke(null);
                return java.lang.invoke.MethodHandles.publicLookup()
                        .findVirtual(api, "isShaderPackInUse", java.lang.invoke.MethodType.methodType(boolean.class))
                        .bindTo(instance);
            } catch (ReflectiveOperationException | LinkageError absent) {
                return null;
            }
        }

        static boolean inUse() {
            try {
                return IN_USE != null && (boolean) IN_USE.invoke();
            } catch (Throwable failure) {
                return false;
            }
        }
    }

    /** Whether the fog at the camera is the environment fog (no fluid, blindness or darkness). */
    public static boolean controls(Camera camera) {
        return camera.getFluidInCamera() == FogType.NONE
                && !(camera.getEntity() instanceof LivingEntity living
                        && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS)));
    }

    public static float start(FogRenderer.FogMode mode, float farPlaneDistance) {
        float clear = mode == FogRenderer.FogMode.FOG_SKY ? 0.0F
                : farPlaneDistance - Mth.clamp(farPlaneDistance / 10.0F, 4.0F, 64.0F);
        return Mth.lerp(thickness, clear, farPlaneDistance * 0.05F);
    }

    public static float end(float farPlaneDistance) {
        return Mth.lerp(thickness, farPlaneDistance, Math.min(farPlaneDistance, 192.0F) * 0.5F);
    }

    public static FogShape shape() {
        return thickness >= 0.5F ? FogShape.SPHERE : FogShape.CYLINDER;
    }
}
