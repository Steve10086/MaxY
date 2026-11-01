package com.maxy;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

// An example config class. This is not required, but it's a good idea to have one to keep your config organized.
// Demonstrates how to use Neo's config APIs
public class Config {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.BooleanValue LOG_DIRT_BLOCK = BUILDER
            .comment("Whether to log the dirt block on common setup")
            .define("logDirtBlock", true);

    public static final ModConfigSpec.IntValue MAGIC_NUMBER = BUILDER
            .comment("A magic number")
            .defineInRange("magicNumber", 42, 0, Integer.MAX_VALUE);

    public static final ModConfigSpec.ConfigValue<String> MAGIC_NUMBER_INTRODUCTION = BUILDER
            .comment("What you want the introduction message to be for the magic number")
            .define("magicNumberIntroduction", "The magic number is... ");

    // a list of strings that are treated as resource locations for items
    public static final ModConfigSpec.ConfigValue<List<? extends String>> ITEM_STRINGS = BUILDER
            .comment("A list of items to log on common setup.")
            .defineListAllowEmpty("items", List.of("minecraft:iron_ingot"), () -> "", Config::validateItemName);

    public static final ModConfigSpec.BooleanValue SECTION_LIFECYCLE_ENABLED = BUILDER
            .comment("Whether MaxY drives section-level load/generate/save lifecycles.")
            .define("sectionLifecycleEnabled", true);

    public static final ModConfigSpec.IntValue SECTION_ACTIVATION_RADIUS_XZ = BUILDER
            .comment("Horizontal radius in sections used to activate section lifecycles around a player.")
            .defineInRange("sectionActivationRadiusXz", 4, 1, 32);

    public static final ModConfigSpec.IntValue SECTION_ACTIVATION_RADIUS_Y = BUILDER
            .comment("Vertical radius in sections used to activate section lifecycles around a player.")
            .defineInRange("sectionActivationRadiusY", 4, 1, 32);

    public static final ModConfigSpec.IntValue SECTION_TICK_BUDGET_MS = BUILDER
            .comment("Per-tick time budget in milliseconds for section lifecycle work.")
            .defineInRange("sectionTickBudgetMs", 5, 1, 50);

    public static final ModConfigSpec.BooleanValue SECTION_BLOCK_MATERIALIZATION_ENABLED = BUILDER
            .comment("Demo switch: move block data of inactive sections out of LevelChunk into SectionStore, "
                    + "and materialize it back when the section becomes active.")
            .define("sectionBlockMaterializationEnabled", true);

    public static final ModConfigSpec.BooleanValue SECTION_ENTITY_MATERIALIZATION_ENABLED = BUILDER
            .comment("Demo switch: move entities of inactive sections out of the level into SectionStore, "
                    + "and restore them when the section becomes active, is saved, or is unloaded.")
            .define("sectionEntityMaterializationEnabled", true);

    public static final ModConfigSpec.BooleanValue SECTION_GET_SECTIONS_COMPAT_ENABLED = BUILDER
            .comment("Design 10.2 compatibility boundary: when vanilla or a mod calls LevelChunk.getSections(), "
                    + "materialize the whole column, return the full array, and stop dematerializing that column. "
                    + "This intentionally gives up height-independent cost for the affected column.")
            .define("sectionGetSectionsCompatEnabled", true);

    public static final ModConfigSpec.BooleanValue SECTION_NETWORK_SYNC_ENABLED = BUILDER
            .comment("Whether MaxY sends custom section updates so clients follow server section "
                    + "materialization and dematerialization instead of receiving whole-column block data.")
            .define("sectionNetworkSyncEnabled", true);

    public static final ModConfigSpec.BooleanValue DEBUG_SECTION_BORDERS = BUILDER
            .comment("Render debug outlines around section boundaries.")
            .define("debugSectionBorders", false);

    public static final ModConfigSpec.BooleanValue DEBUG_SECTION_HUD = BUILDER
            .comment("Show section lifecycle statistics in the debug HUD.")
            .define("debugSectionHud", true);

    static final ModConfigSpec SPEC = BUILDER.build();

    private static boolean validateItemName(final Object obj) {
        return obj instanceof String itemName && BuiltInRegistries.ITEM.containsKey(ResourceLocation.parse(itemName));
    }
}
