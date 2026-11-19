package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.section.SectionRuntime;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.ServerLevelData;

/** World-creation spawn search reads real blocks: sections it reads are generated first. */
@Mixin(MinecraftServer.class)
public abstract class InitialSpawnMixin {
    @WrapMethod(method = "setInitialSpawn")
    private static void maxy$generatingInitialSpawn(
            ServerLevel level, ServerLevelData data, boolean bonusChest, boolean debug, Operation<Void> original) {
        SectionRuntime.generatingReads(Integer.MIN_VALUE, Integer.MAX_VALUE, () -> original.call(level, data, bonusChest, debug));
    }
}
