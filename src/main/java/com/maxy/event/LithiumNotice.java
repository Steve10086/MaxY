package com.maxy.event;

import java.util.List;

import net.neoforged.fml.ModList;
import net.neoforged.fml.ModLoader;
import net.neoforged.fml.ModLoadingIssue;

/**
 * Lithium's options that read {@code ChunkAccess.getSections()} are forced off by MaxY (the {@code "lithium:options"} table
 * in neoforge.mods.toml, whatever lithium.properties says): the sparse chunks of MaxY's dimensions have no section array.
 * This is fixed for the installed mod set, so it is reported once while the game loads (a mod loading warning: the screen
 * after startup on a client, the log on a server), not to players in the world.
 */
public final class LithiumNotice {
    /** The options of the {@code "lithium:options"} table in neoforge.mods.toml (keep the two in step). */
    public static final List<String> FORCED_OFF = List.of(
            "mixin.world.inline_block_access",
            "mixin.entity.collisions",
            "mixin.ai.non_poi_block_search",
            "mixin.world.explosions.block_raycast",
            "mixin.world.raycast");

    private LithiumNotice() {
    }

    /** Call from the mod constructor, when the mod list is known. */
    public static void warnIfLithium() {
        if (!ModList.get().isLoaded("lithium")) {
            return;
        }
        // The text is its own translation key: FML's loading screen only knows its own translations, and an unknown key is shown as is.
        ModLoader.addLoadingIssue(ModLoadingIssue.warning("MaxY: Lithium is installed. These Lithium options read chunk sections directly, "
                + "which chunks in MaxY dimensions do not have, so MaxY forces them off whatever lithium.properties says:\n§7"
                + String.join("\n§7", FORCED_OFF)));
    }
}
