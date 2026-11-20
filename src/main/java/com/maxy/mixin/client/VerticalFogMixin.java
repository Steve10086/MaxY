package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.client.FogControl;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.resources.ResourceLocation;

import org.joml.Matrix4f;

/** Vertical fog (FogControl#encodeShape): the scale in the fog shape uniform, decoded by MaxY's fog includes. */
public final class VerticalFogMixin {
    private VerticalFogMixin() {
    }

    /** Every reader of the fog shape (vanilla's shader uniforms, Sodium's chunk shaders) gets the encoded shape. */
    @Mixin(FogShape.class)
    public abstract static class Shape {
        @Inject(method = "getIndex", at = @At("RETURN"), cancellable = true)
        private void maxy$verticalScale(CallbackInfoReturnable<Integer> cir) {
            cir.setReturnValue(FogControl.encodeShape(cir.getReturnValueI()));
        }
    }

    /** Clouds keep vanilla's fog. */
    @Mixin(LevelRenderer.class)
    public abstract static class Clouds {
        @WrapMethod(method = "renderClouds")
        private void maxy$noVerticalFog(PoseStack poseStack, Matrix4f frustumMatrix, Matrix4f projectionMatrix, float partialTick,
                double camX, double camY, double camZ, Operation<Void> original) {
            FogControl.clouds(true);
            try {
                original.call(poseStack, frustumMatrix, projectionMatrix, partialTick, camX, camY, camZ);
            } finally {
                FogControl.clouds(false);
            }
        }
    }

    /**
     * Vanilla's fog include, patched as it is read (a resource override would count as a resource
     * pack modifying shader includes, which Sodium reports): fog_distance decodes the vertical scale.
     */
    @Mixin(targets = "net.minecraft.client.renderer.ShaderInstance$1")
    public abstract static class VanillaFog {
        private static final String FUNCTION = "float fog_distance(vec3 pos, int shape) {";
        private static final String REPLACEMENT = FUNCTION + """

                    // MaxY: the fog shape carries a vertical distance scale (shape | round(scale * 256) << 1).
                    float maxyVerticalScale = shape >= 2 ? float(shape >> 1) / 256.0 : 1.0;
                    vec3 maxyPos = vec3(pos.x, pos.y * maxyVerticalScale, pos.z);
                    if ((shape & 1) == 0) {
                        return length(maxyPos);
                    }
                    return max(length(maxyPos.xz), abs(maxyPos.y));
                }
                """;

        @Inject(method = "applyImport", at = @At("RETURN"), cancellable = true)
        private void maxy$verticalFog(boolean useFullPath, String directory, CallbackInfoReturnable<String> cir) {
            cir.setReturnValue(FogControl.replaceFunction(cir.getReturnValue(), FUNCTION, REPLACEMENT));
        }
    }

    /**
     * Sodium reads its shader sources from its own jar, not from resource packs: its fog distance
     * function is replaced with one that decodes the vertical scale. Skipped without Sodium.
     */
    @Pseudo
    @Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.shader.ShaderLoader", remap = false)
    public abstract static class SodiumFog {
        private static final String FUNCTION = "float getFragDistance(int fogShape, vec3 position) {";
        private static final String REPLACEMENT = FUNCTION + """

                    // MaxY: the fog shape carries a vertical distance scale (shape | round(scale * 256) << 1).
                    float maxyVerticalScale = fogShape >= 2 ? float(fogShape >> 1) / 256.0 : 1.0;
                    vec3 maxyPosition = vec3(position.x, position.y * maxyVerticalScale, position.z);
                    if ((fogShape & 1) == FOG_SHAPE_CYLINDRICAL) {
                        return max(length(maxyPosition.xz), abs(maxyPosition.y));
                    }
                    return length(maxyPosition);
                }
                """;

        @Inject(method = "getShaderSource", at = @At("RETURN"), cancellable = true)
        private static void maxy$verticalFog(ResourceLocation name, CallbackInfoReturnable<String> cir) {
            cir.setReturnValue(FogControl.replaceFunction(cir.getReturnValue(), FUNCTION, REPLACEMENT));
        }
    }
}
