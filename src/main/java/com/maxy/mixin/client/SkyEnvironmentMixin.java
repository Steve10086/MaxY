package com.maxy.mixin.client;

import org.joml.Vector2i;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.maxy.client.FogControl;
import com.maxy.client.SkyEnvironment;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelTimeAccess;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;

/** The camera's sky and its fades ({@link SkyEnvironment}). */
public final class SkyEnvironmentMixin {
    private SkyEnvironmentMixin() {
    }

    @Mixin(ClientLevel.class)
    public abstract static class Effects {
        @Inject(method = "effects", at = @At("RETURN"), cancellable = true)
        private void maxy$cameraSky(CallbackInfoReturnable<DimensionSpecialEffects> cir) {
            cir.setReturnValue(SkyEnvironment.effects((ClientLevel) (Object) this, cir.getReturnValue()));
        }

        @Inject(method = "getSkyColor", at = @At("RETURN"), cancellable = true)
        private void maxy$darkSky(Vec3 pos, float partialTick, CallbackInfoReturnable<Vec3> cir) {
            cir.setReturnValue(SkyEnvironment.darken(cir.getReturnValue()));
        }

        @Inject(method = "getCloudColor", at = @At("RETURN"), cancellable = true)
        private void maxy$darkClouds(float partialTick, CallbackInfoReturnable<Vec3> cir) {
            cir.setReturnValue(SkyEnvironment.darken(cir.getReturnValue()));
        }
    }

    @Mixin(LevelTimeAccess.class)
    public interface Time {
        @Inject(method = "getTimeOfDay", at = @At("RETURN"), cancellable = true)
        private void maxy$cameraTime(float partialTick, CallbackInfoReturnable<Float> cir) {
            if ((Object) this instanceof ClientLevel level) {
                cir.setReturnValue(SkyEnvironment.timeOfDay(level, cir.getReturnValueF()));
            }
        }
    }

    @Mixin(FogRenderer.class)
    public abstract static class Fog {
        @Inject(method = "setupColor", at = @At("HEAD"))
        private static void maxy$frame(Camera camera, float partialTicks, ClientLevel level, int renderDistanceChunks,
                float bossColorModifier, CallbackInfo ci) {
            SkyEnvironment.frame(level, camera);
        }

        /** Environment fog distances from FogControl (fluids, blindness and darkness keep vanilla's). */
        @WrapOperation(method = "setupFog", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;setShaderFogStart(F)V"))
        private static void maxy$fogStart(float start, Operation<Void> original, @Local(argsOnly = true) Camera camera,
                @Local(argsOnly = true) FogRenderer.FogMode mode, @Local(argsOnly = true, ordinal = 0) float farPlaneDistance) {
            original.call(FogControl.controls(camera) ? FogControl.start(mode, farPlaneDistance) : start);
        }

        @WrapOperation(method = "setupFog", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;setShaderFogEnd(F)V"))
        private static void maxy$fogEnd(float end, Operation<Void> original, @Local(argsOnly = true) Camera camera,
                @Local(argsOnly = true) FogRenderer.FogMode mode, @Local(argsOnly = true, ordinal = 0) float farPlaneDistance) {
            original.call(FogControl.controls(camera) ? FogControl.end(mode, farPlaneDistance) : end);
        }

        @WrapOperation(method = "setupFog", at = @At(value = "INVOKE",
                target = "Lcom/mojang/blaze3d/systems/RenderSystem;setShaderFogShape(Lcom/mojang/blaze3d/shaders/FogShape;)V"))
        private static void maxy$fogShape(FogShape shape, Operation<Void> original, @Local(argsOnly = true) Camera camera,
                @Local(argsOnly = true) FogRenderer.FogMode mode) {
            FogControl.mode(mode);
            original.call(FogControl.controls(camera) ? FogControl.shape() : shape);
        }

        /** The final fog (and clear) color, after every other mod's: darkened, except inside a fluid. */
        @WrapOperation(method = "setupColor", at = @At(value = "INVOKE",
                target = "Lnet/neoforged/neoforge/client/ClientHooks;getFogColor(Lnet/minecraft/client/Camera;FLnet/minecraft/client/multiplayer/ClientLevel;IFFFF)Lorg/joml/Vector3f;"))
        private static Vector3f maxy$darkFog(Camera camera, float partialTicks, ClientLevel level, int renderDistance,
                float bossColorModifier, float red, float green, float blue, Operation<Vector3f> original) {
            Vector3f color = original.call(camera, partialTicks, level, renderDistance, bossColorModifier, red, green, blue);
            return camera.getFluidInCamera() == FogType.NONE ? SkyEnvironment.darken(color) : color;
        }
    }

    @Mixin(LevelRenderer.class)
    public abstract static class Sky {
        @WrapOperation(method = "renderSky", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/ClientLevel;getRainLevel(F)F"))
        private float maxy$fadeCelestial(ClientLevel level, float partialTick, Operation<Float> original) {
            return SkyEnvironment.skyRain(original.call(level, partialTick));
        }

        @WrapOperation(method = "renderEndSky", at = @At(value = "INVOKE",
                target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;setColor(I)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
        private VertexConsumer maxy$darkEndSky(VertexConsumer consumer, int color, Operation<VertexConsumer> original) {
            return original.call(consumer, SkyEnvironment.darken(color));
        }
    }

    /** A fully dark sky has nothing to draw: no sky geometry, no clouds (shader packs' sky passes included). */
    @Mixin(LevelRenderer.class)
    public abstract static class DarkSky {
        @Inject(method = "renderSky", at = @At("HEAD"), cancellable = true)
        private void maxy$skipSky(CallbackInfo ci) {
            if (SkyEnvironment.darkness() >= 1.0F) {
                ci.cancel();
            }
        }

        @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
        private void maxy$skipClouds(CallbackInfo ci) {
            if (SkyEnvironment.darkness() >= 1.0F) {
                ci.cancel();
            }
        }
    }

    /**
     * Shader packs tell open sky from caves by the sky part of {@code eyeBrightness} (and its
     * smoothed {@code eyeBrightnessSmooth}): it fades with the darkness, so in a MaxY cave a pack
     * renders its own cave sky and fog. Skipped when Iris is not installed.
     */
    @Pseudo
    @Mixin(targets = "net.irisshaders.iris.uniforms.CommonUniforms", remap = false)
    public abstract static class IrisEyeBrightness {
        @Inject(method = "getEyeBrightness", at = @At("RETURN"), cancellable = true)
        private static void maxy$caveEye(CallbackInfoReturnable<Vector2i> cir) {
            float keep = 1.0F - SkyEnvironment.darkness();
            if (keep < 1.0F) {
                Vector2i eye = cir.getReturnValue();
                cir.setReturnValue(new Vector2i(eye.x, (int) (eye.y * keep)));
            }
        }
    }

    /**
     * Iris picks a shader pack's program set (world-1, world1, ...) by the client level's
     * dimension: the shown tier's vanilla dimension instead. Skipped when Iris is not installed.
     */
    @Pseudo
    @Mixin(targets = "net.irisshaders.iris.Iris", remap = false)
    public abstract static class IrisDimension {
        @WrapOperation(method = "getCurrentDimension", at = @At(value = "INVOKE",
                target = "Lnet/minecraft/client/multiplayer/ClientLevel;dimension()Lnet/minecraft/resources/ResourceKey;"))
        private static ResourceKey<Level> maxy$tierDimension(ClientLevel level, Operation<ResourceKey<Level>> original) {
            return SkyEnvironment.shaderDimension(level, original.call(level));
        }
    }
}
