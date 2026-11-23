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
 * the Nether tier. Both ends are vanilla's cylindrical or spherical fog; terrain fog also closes
 * in on the faces of the loaded sections' box (FrontierFog), the vertical view's edges included.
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
     * The loaded-sections fog box (FrontierFog): terrain fog also thickens toward the box's faces.
     * Flagged by bit 1 of the fog shape uniform, read by MaxY's fog includes (vanilla's fog.glsl,
     * Sodium's getFragDistance), with the box itself in extra uniforms ({@link #setBoxUniforms}).
     * Not for the sky or clouds, nor under a shader pack (its own shaders read the uniform).
     */
    public static int encodeShape(int index) {
        if (clouds || mode != FogRenderer.FogMode.FOG_TERRAIN || !FrontierFog.active()) {
            return index;
        }
        return index | 2;
    }

    /**
     * GLSL for the fog includes: the shape uniforms and the fog distance with the shape applied.
     * Two shapes (FrontierFog's from and to), each a horizontal circle between two heights; the
     * distances are clamped to the fog range, where the fog is linear in them, and mixed by the
     * fade, so the fog itself fades from one shape to the other.
     */
    public static final String BOX_GLSL = """
            // MaxY: the loaded-sections fog shapes (com.maxy.client.FogControl), camera-relative.
            // xy: circle center (x, z), z: radius.
            uniform vec3 MaxYFogFrom;
            uniform vec3 MaxYFogTo;
            // xy: from min y, max y; zw: to min y, max y.
            uniform vec4 MaxYFogHeights;
            // x: fog start, y: fog end, z: fog distance per block inside an edge (0: no shape), w: fade.
            uniform vec4 MaxYFogEdge;

            float maxyShapeDistance(vec3 pos, vec3 circle, vec2 heights, float fogDistance) {
                float inside = min(circle.z - length(pos.xz - circle.xy), min(pos.y - heights.x, heights.y - pos.y));
                return clamp(max(fogDistance, MaxYFogEdge.y - inside * MaxYFogEdge.z), MaxYFogEdge.x, MaxYFogEdge.y);
            }

            // MaxY: the gap fog (com.maxy.client.GapFog), from a field of per-section distances to the gaps:
            // r to gaps with terrain behind (fog bodies), g to gaps with nothing loaded behind.
            uniform sampler3D MaxYGapField;
            // xyz: the field's lowest corner, camera-relative; w: blocks a stored 1.0 stands for (0: no field).
            uniform vec4 MaxYGapOrigin;
            // xyz: the field's size in blocks; w: seconds, for the flow.
            uniform vec4 MaxYGapSize;
            // The camera's position modulo 4096: the noise stays put in the world.
            uniform vec3 MaxYGapCamera;

            // Blocks from pos to the nearest gap of each kind. Stored per section centre and interpolated
            // linearly: 4 on a gap's face (really 0), 8 at its neighbour's centre (really 8).
            vec2 maxyGapDistance(vec3 pos) {
                vec2 raw = texture(MaxYGapField, (pos - MaxYGapOrigin.xyz) / MaxYGapSize.xyz).rg * MaxYGapOrigin.w;
                return mix(max(2.0 * (raw - 4.0), vec2(0.0)), raw, step(vec2(8.0), raw));
            }

            float maxyHash(vec3 cell) {
                return fract(sin(dot(cell, vec3(127.1, 311.7, 74.7))) * 43758.5453);
            }

            float maxyNoise(vec3 p) {
                vec3 cell = floor(p);
                vec3 f = fract(p);
                f = f * f * (3.0 - 2.0 * f);
                return mix(mix(mix(maxyHash(cell), maxyHash(cell + vec3(1.0, 0.0, 0.0)), f.x),
                               mix(maxyHash(cell + vec3(0.0, 1.0, 0.0)), maxyHash(cell + vec3(1.0, 1.0, 0.0)), f.x), f.y),
                           mix(mix(maxyHash(cell + vec3(0.0, 0.0, 1.0)), maxyHash(cell + vec3(1.0, 0.0, 1.0)), f.x),
                               mix(maxyHash(cell + vec3(0.0, 1.0, 1.0)), maxyHash(cell + vec3(1.0, 1.0, 1.0)), f.x), f.y), f.z);
            }

            // Fog at pos, distance blocks from a gap: full at the gap, none past a transition whose width
            // flows through the world (12 to 36 blocks, median 24: 1.5 sections), continuous in between.
            float maxyGapFade(vec3 pos, float gapDistance) {
                if (gapDistance >= 36.0) {
                    return 0.0;
                }
                vec3 world = pos + MaxYGapCamera;
                float flow = MaxYGapSize.w;
                float n = 0.65 * maxyNoise(world / 20.0 + vec3(0.11, 0.04, 0.07) * flow)
                        + 0.35 * maxyNoise(world / 7.0 - vec3(0.05, 0.13, 0.09) * flow);
                return 1.0 - smoothstep(0.0, 24.0 * (0.5 + n), gapDistance);
            }

            // How much gap fog lies over pos: the fog bodies the line of sight from the camera crosses
            // (opaque where a section is missing), and the fade of the blocks around a blank region.
            float maxyGapOpacity(vec3 pos) {
                if (MaxYGapOrigin.w <= 0.0) {
                    return 0.0;
                }
                float around = maxyGapFade(pos, maxyGapDistance(pos).y);
                float len = length(pos);
                vec3 dir = pos / max(len, 0.001);
                // The line of sight clipped to the field's box: outside it no gap is near.
                vec3 inv = 1.0 / mix(vec3(1.0e-6), dir, greaterThan(abs(dir), vec3(1.0e-6)));
                vec3 t0 = MaxYGapOrigin.xyz * inv;
                vec3 t1 = (MaxYGapOrigin.xyz + MaxYGapSize.xyz) * inv;
                vec3 tNear = min(t0, t1);
                vec3 tFar = max(t0, t1);
                float t = max(max(tNear.x, tNear.y), max(tNear.z, 0.0));
                float end = min(min(tFar.x, tFar.y), min(tFar.z, len));
                float depth = 0.0;
                for (int i = 0; i < 64 && t < end && depth < 8.0; i++) {
                    float d = maxyGapDistance(dir * t).x;
                    if (d >= 44.0) {
                        // Past the widest transition: skip toward the nearest body.
                        t += d - 40.0;
                        continue;
                    }
                    float a = maxyGapFade(dir * t, d);
                    // Half a unit of optical depth per block in the body: a missing section is opaque.
                    depth += a * a * a * 0.5 * min(2.0, end - t);
                    t += 2.0;
                }
                float body = 1.0 - exp(-depth);
                return 1.0 - (1.0 - body) * (1.0 - around);
            }

            float maxyBoxDistance(vec3 pos, float fogDistance, int shape) {
                if ((shape & 2) == 0 || MaxYFogEdge.z <= 0.0) {
                    return fogDistance;
                }
                float shaped = mix(maxyShapeDistance(pos, MaxYFogFrom, MaxYFogHeights.xy, fogDistance),
                        maxyShapeDistance(pos, MaxYFogTo, MaxYFogHeights.zw, fogDistance), MaxYFogEdge.w);
                float gap = maxyGapOpacity(pos);
                if (gap > 0.0) {
                    // The fog is a smoothstep from its start to its end: its inverse gives the distance with that much fog.
                    float x = 0.5 - sin(asin(1.0 - 2.0 * clamp(gap, 0.0, 1.0)) / 3.0);
                    shaped = max(shaped, mix(MaxYFogEdge.x, MaxYFogEdge.y, x));
                }
                return shaped;
            }

            """;

    private static final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<int[]> LOCATIONS =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>();

    /**
     * Sets the box uniforms of the bound program {@code program} (render thread), relative to the
     * camera; programs without them (not using MaxY's fog includes) are skipped. Locations are
     * cached per program when {@code cache} (the program's deletion calls {@link #forgetProgram}).
     */
    public static void setBoxUniforms(int program, boolean cache) {
        int[] locations = cache ? LOCATIONS.computeIfAbsent(program, FogControl::locations) : locations(program);
        if (locations[3] < 0) {
            return;
        }
        float fogStart = com.mojang.blaze3d.systems.RenderSystem.getShaderFogStart();
        float fogEnd = com.mojang.blaze3d.systems.RenderSystem.getShaderFogEnd();
        if (!FrontierFog.active() || !(fogEnd > fogStart)) {
            org.lwjgl.opengl.GL20.glUniform4f(locations[3], 0.0F, 0.0F, 0.0F, 0.0F);
            return;
        }
        net.minecraft.world.phys.Vec3 camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        double[] from = FrontierFog.from();
        double[] to = FrontierFog.to();
        if (locations[0] >= 0) {
            org.lwjgl.opengl.GL20.glUniform3f(locations[0], (float) (from[0] - camera.x), (float) (from[1] - camera.z), (float) from[2]);
        }
        if (locations[1] >= 0) {
            org.lwjgl.opengl.GL20.glUniform3f(locations[1], (float) (to[0] - camera.x), (float) (to[1] - camera.z), (float) to[2]);
        }
        if (locations[2] >= 0) {
            org.lwjgl.opengl.GL20.glUniform4f(locations[2], (float) (from[3] - camera.y), (float) (from[4] - camera.y),
                    (float) (to[3] - camera.y), (float) (to[4] - camera.y));
        }
        // Full fog at an edge, none TRANSITION blocks inside it, through the same fog curve.
        org.lwjgl.opengl.GL20.glUniform4f(locations[3], fogStart, fogEnd, (fogEnd - fogStart) / FrontierFog.TRANSITION,
                FrontierFog.blend());
        float[] gap = GapFog.uniforms(camera);
        if (locations[4] >= 0) {
            org.lwjgl.opengl.GL20.glUniform1i(locations[4], GapFog.UNIT);
        }
        if (locations[5] >= 0) {
            org.lwjgl.opengl.GL20.glUniform4f(locations[5], gap[0], gap[1], gap[2], gap[3]);
        }
        if (locations[6] >= 0) {
            org.lwjgl.opengl.GL20.glUniform4f(locations[6], gap[4], gap[5], gap[6], gap[7]);
        }
        if (locations[7] >= 0) {
            org.lwjgl.opengl.GL20.glUniform3f(locations[7], gap[8], gap[9], gap[10]);
        }
    }

    private static int[] locations(int program) {
        return new int[] {
                org.lwjgl.opengl.GL20.glGetUniformLocation(program, "MaxYFogFrom"),
                org.lwjgl.opengl.GL20.glGetUniformLocation(program, "MaxYFogTo"),
                org.lwjgl.opengl.GL20.glGetUniformLocation(program, "MaxYFogHeights"),
                org.lwjgl.opengl.GL20.glGetUniformLocation(program, "MaxYFogEdge"),
                org.lwjgl.opengl.GL20.glGetUniformLocation(program, "MaxYGapField"),
                org.lwjgl.opengl.GL20.glGetUniformLocation(program, "MaxYGapOrigin"),
                org.lwjgl.opengl.GL20.glGetUniformLocation(program, "MaxYGapSize"),
                org.lwjgl.opengl.GL20.glGetUniformLocation(program, "MaxYGapCamera")};
    }

    /** A deleted program: its id may be reused by another. */
    public static void forgetProgram(int program) {
        LOCATIONS.remove(program);
    }

    /** {@code source} with the function starting at {@code header} (to its closing brace at a line start) replaced. */
    public static String replaceFunction(String source, String header, String replacement) {
        int start = source == null ? -1 : source.indexOf(header);
        int end = start < 0 ? -1 : source.indexOf("\n}", start);
        return end < 0 ? source : source.substring(0, start) + replacement + source.substring(end + 2);
    }

    /** Whether an Iris shader pack renders the world (its own shaders: MaxY's fog extras stand aside). */
    public static boolean shaderPackInUse() {
        return IrisShaders.inUse();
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

    public static float end(FogRenderer.FogMode mode, float farPlaneDistance) {
        return Mth.lerp(thickness, farPlaneDistance, Math.min(farPlaneDistance, 192.0F) * 0.5F);
    }

    public static FogShape shape() {
        return thickness >= 0.5F ? FogShape.SPHERE : FogShape.CYLINDER;
    }
}
