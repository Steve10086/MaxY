package com.maxy.client;

import org.lwjgl.glfw.GLFW;

import com.maxy.MaxYMod;

import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import com.mojang.blaze3d.platform.InputConstants;

@EventBusSubscriber(modid = MaxYMod.MODID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class MaxYKeyMappings {
    public static final KeyMapping FREECAM = new KeyMapping(
            "key.maxy.freecam",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F6,
            "key.categories.misc");
    public static final KeyMapping FOG = new KeyMapping(
            "key.maxy.fog",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F7,
            "key.categories.misc");

    private MaxYKeyMappings() {
    }

    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent event) {
        event.register(FREECAM);
        event.register(FOG);
    }
}
