package com.maxy.mixin;

import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.storage.SectionStorage;

/** PoiManagerMixin reads single POI sections instead of whole columns. */
@Mixin(SectionStorage.class)
public interface SectionStorageAccessor {
    @Invoker("getOrLoad")
    Optional<Object> maxy$getOrLoad(long sectionKey);

    @Accessor("levelHeightAccessor")
    LevelHeightAccessor maxy$levelHeightAccessor();
}
