package com.maxy.mixin;

import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChunkAccess.class)
public interface ChunkAccessAccessor {
    @Accessor("sections")
    LevelChunkSection[] maxy$getSectionsArray();

    @Accessor("pendingBlockEntities")
    Map<BlockPos, CompoundTag> maxy$getPendingBlockEntities();
}
