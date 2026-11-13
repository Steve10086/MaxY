package com.maxy.mixin;

import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChunkAccess.class)
public interface ChunkAccessAccessor {
    @Accessor("sections")
    LevelChunkSection[] maxy$getSectionsArray();

    @Accessor("pendingBlockEntities")
    Map<BlockPos, CompoundTag> maxy$getPendingBlockEntities();

    @Accessor("blockEntities")
    Map<BlockPos, BlockEntity> maxy$getBlockEntitiesMap();

    @Accessor("skyLightSources")
    ChunkSkyLightSources maxy$getSkyLightSources();

    @Accessor("skyLightSources")
    void maxy$setSkyLightSources(ChunkSkyLightSources skyLightSources);
}
