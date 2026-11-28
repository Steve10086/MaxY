package com.maxy.mixin;

import com.mojang.logging.LogUtils;

import net.minecraft.server.MinecraftServer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public class MinecraftServerMixin {
    @Inject(method = "runServer()V", at = @At("HEAD"))
    private void maxy$logMixinsActive(CallbackInfo ci) {
        LogUtils.getLogger().info("MaxY mixins active");
    }

    /** Before vanilla's wait for every chunk to finish (see SectionRuntime.beginShutdown). */
    @Inject(method = "stopServer()V", at = @At("HEAD"))
    private void maxy$beginShutdown(CallbackInfo ci) {
        com.maxy.section.SectionRuntime.beginShutdown();
    }
}
