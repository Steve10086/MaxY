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
            String source = cir.getReturnValue();
            int start = source == null ? -1 : source.indexOf(FUNCTION);
            if (start < 0) {
                return;
            }
            // The function ends at the first closing brace at the start of a line.
            int end = source.indexOf("\n}", start);
            if (end < 0) {
                return;
            }
            cir.setReturnValue(source.substring(0, start) + REPLACEMENT + source.substring(end + 2));
        }
    }
}
