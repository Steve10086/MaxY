package com.maxy.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.client.FogControl;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.resources.ResourceLocation;

import org.joml.Matrix4f;

/** The loaded-sections fog box (FogControl#encodeShape, #setBoxUniforms) in the terrain fog's shaders. */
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

    /** Vanilla programs: the box uniforms once bound (FogControl#setBoxUniforms). */
    @Mixin(net.minecraft.client.renderer.ShaderInstance.class)
    public abstract static class VanillaBox {
        @Inject(method = "apply", at = @At("TAIL"))
        private void maxy$boxUniforms(CallbackInfo ci) {
            FogControl.setBoxUniforms(((net.minecraft.client.renderer.ShaderInstance) (Object) this).getId(), true);
        }

        @Inject(method = "close", at = @At("HEAD"))
        private void maxy$forget(CallbackInfo ci) {
            FogControl.forgetProgram(((net.minecraft.client.renderer.ShaderInstance) (Object) this).getId());
        }
    }

    /**
     * Vanilla's fog include, patched as it is read (a resource override would count as a resource
     * pack modifying shader includes, which Sodium reports): fog_distance applies the box.
     */
    @Mixin(targets = "net.minecraft.client.renderer.ShaderInstance$1")
    public abstract static class VanillaFog {
        private static final String FUNCTION = "float fog_distance(vec3 pos, int shape) {";
        private static final String REPLACEMENT = FogControl.BOX_GLSL + FUNCTION + """

                    float fogDistance = (shape & 1) == 0 ? length(pos) : max(length(pos.xz), abs(pos.y));
                    return maxyBoxDistance(pos, fogDistance, shape);
                }
                """;

        @Inject(method = "applyImport", at = @At("RETURN"), cancellable = true)
        private void maxy$boxFog(boolean useFullPath, String directory, CallbackInfoReturnable<String> cir) {
            cir.setReturnValue(FogControl.replaceFunction(cir.getReturnValue(), FUNCTION, REPLACEMENT));
        }
    }

    /**
     * Sodium reads its shader sources from its own jar, not from resource packs: its fog distance
     * function is replaced with one that applies the box. Skipped without Sodium.
     */
    @Pseudo
    @Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.shader.ShaderLoader", remap = false)
    public abstract static class SodiumFog {
        private static final String FUNCTION = "float getFragDistance(int fogShape, vec3 position) {";
        private static final String REPLACEMENT = FogControl.BOX_GLSL + FUNCTION + """

                    float fogDistance = (fogShape & 1) == FOG_SHAPE_CYLINDRICAL
                            ? max(length(position.xz), abs(position.y)) : length(position);
                    return maxyBoxDistance(position, fogDistance, fogShape);
                }
                """;

        @Inject(method = "getShaderSource", at = @At("RETURN"), cancellable = true)
        private static void maxy$boxFog(ResourceLocation name, CallbackInfoReturnable<String> cir) {
            cir.setReturnValue(FogControl.replaceFunction(cir.getReturnValue(), FUNCTION, REPLACEMENT));
        }
    }

    /** Sodium's chunk programs: the box uniforms once bound (few binds a frame: no cache). */
    @Pseudo
    @Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.shader.DefaultShaderInterface", remap = false)
    public abstract static class SodiumBox {
        @Inject(method = "setupState", at = @At("TAIL"))
        private void maxy$boxUniforms(CallbackInfo ci) {
            FogControl.setBoxUniforms(org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_CURRENT_PROGRAM), false);
        }
    }
}
