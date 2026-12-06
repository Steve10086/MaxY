package com.maxy.mixin;

import com.maxy.world.MaxYSaveFormat;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.storage.PrimaryLevelData;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** level.dat carries MaxY's save format version and pack layout id (MaxYSaveFormat); a save it cannot read is refused. */
@Mixin(PrimaryLevelData.class)
public abstract class PrimaryLevelDataFormatMixin {
    @Inject(method = "setTagData", at = @At("TAIL"))
    private void maxy$writeFormat(RegistryAccess registry, CompoundTag nbt, CompoundTag playerNBT, CallbackInfo callbackInfo) {
        MaxYSaveFormat.write(nbt);
    }

    @Inject(method = "parse", at = @At("HEAD"))
    private static <T> void maxy$checkFormat(Dynamic<T> tag, LevelSettings levelSettings, PrimaryLevelData.SpecialWorldProperty specialWorldProperty,
            WorldOptions worldOptions, Lifecycle worldGenSettingsLifecycle, CallbackInfoReturnable<PrimaryLevelData> cir) {
        if (!(tag.convert(NbtOps.INSTANCE).getValue() instanceof CompoundTag data)) {
            return;
        }
        String problem = MaxYSaveFormat.problem(data);
        if (problem != null) {
            throw new IllegalStateException("MaxY cannot read this world: " + problem);
        }
    }
}
