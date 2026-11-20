package com.maxy.client;

import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/** MaxY's settings in the mod list (Mods > MaxY > Config): NeoForge's generated config screen. */
public final class MaxYConfigScreen {
    private MaxYConfigScreen() {
    }

    public static void register(ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
    }
}
