package com.maxy.mixin;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The level's structure placement state (protected in ChunkMap), for placement checks that load nothing. */
@Mixin(ChunkMap.class)
public interface ChunkMapGeneratorStateAccessor {
    @Invoker("generatorState")
    ChunkGeneratorStructureState maxy$generatorState();
}
