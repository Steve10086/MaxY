package com.maxy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

import com.maxy.world.Abyss;

/**
 * World 2's spawn stays near the origin (Abyss): vanilla's climate spawn search looks up to 2048
 * blocks out, then refines within 512 of its best spot. While World 2's initial spawn is searched
 * (InitialSpawnMixin), the wide pass is skipped and the refining pass reaches
 * {@link Abyss#SPAWN_SEARCH_RADIUS} around the origin.
 */
@Mixin(targets = "net.minecraft.world.level.biome.Climate$SpawnFinder")
public abstract class AbyssSpawnMixin {
    @ModifyConstant(method = "<init>", constant = @Constant(floatValue = 2048.0F))
    private float maxy$noWideSearch(float radius) {
        return Abyss.searchingSpawn() ? 0.0F : radius;
    }

    @ModifyConstant(method = "<init>", constant = @Constant(floatValue = 512.0F, ordinal = 1))
    private float maxy$nearOrigin(float radius) {
        return Abyss.searchingSpawn() ? Abyss.SPAWN_SEARCH_RADIUS : radius;
    }
}
