package com.maxy.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.maxy.Config;
import com.maxy.section.SectionRuntime;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(ChunkMap.class)
public abstract class ChunkMapMixin {
    @Shadow
    @Final
    ServerLevel level;

    @WrapMethod(method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z")
    private boolean maxy$saveWithInternalSectionsAccess(ChunkAccess chunk, Operation<Boolean> original) {
        SectionRuntime.beginInternalSectionsAccess();
        try {
            this.maxy$restoreSectionsBeforeSave(chunk);
            return original.call(chunk);
        } finally {
            SectionRuntime.endInternalSectionsAccess();
        }
    }

    private void maxy$restoreSectionsBeforeSave(ChunkAccess chunk) {
        if (!Config.SECTION_LIFECYCLE_ENABLED.get() || !Config.SECTION_BLOCK_MATERIALIZATION_ENABLED.get()) {
            return;
        }

        if (!(chunk instanceof LevelChunk)) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(this.level);
        if (runtime == null) {
            return;
        }

        runtime.restoreAllSections(chunk);
    }
}
