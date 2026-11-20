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

    public static final ModConfigSpec.IntValue SECTION_TICK_BUDGET_MS = BUILDER
            .comment("Per-tick time budget in milliseconds for section lifecycle work.")
            .defineInRange("sectionTickBudgetMs", 5, 1, 50);

    public static final ModConfigSpec.IntValue SECTION_GENERATION_BUDGET_MS = BUILDER
            .comment("Per-tick time budget in milliseconds for scheduled section generation. One scheduler "
                    + "batch always runs; further batches run while work remains and the budget allows. "
                    + "0 keeps the old single fixed batch per tick.")
            .defineInRange("sectionGenerationBudgetMs", 20, 0, 45);

    public static final ModConfigSpec.BooleanValue SECTION_GENERATION_WORKERS = BUILDER
            .comment("Run the NOISE, SURFACE, CARVERS and FEATURES-placement section stages on the "
                    + "background worldgen executor (Util.backgroundExecutor), as vanilla does for chunk "
                    + "steps. Structure stages, FEATURES commit and publication stay on the server thread.")
            .define("sectionGenerationWorkers", true);

    public static final ModConfigSpec.IntValue SECTION_GENERATION_MAX_IN_FLIGHT = BUILDER
            .comment("Maximum section stages running on worker threads at once. 0 = 8 x available processors.")
            .defineInRange("sectionGenerationMaxInFlight", 0, 0, 1024);

    public static final ModConfigSpec.IntValue SECTION_GENERATION_WINDOW_CAPACITY = BUILDER
            .comment("Generated sections (CARVERS snapshots and finished FEATURES results) kept per level "
                    + "before they are installed or no longer needed. Too small for the view distance and "
                    + "neighbouring CARVERS get evicted and regenerated. Roughly 4-12 KB per entry.")
            .defineInRange("sectionGenerationWindowCapacity", 8192, 512, 131072);

    public static final ModConfigSpec.IntValue MANAGED_COLUMN_LOAD_CONCURRENCY = BUILDER
            .comment("Player chunk loads vanilla lets be pending at once in a P3-managed dimension (vanilla: 4). "
                    + "A slot is released when the chunk becomes entity-ticking; managed columns carry no "
                    + "block generation, so a higher limit keeps column loading from pacing section generation. "
                    + "Other dimensions keep vanilla's limit.")
            .defineInRange("managedColumnLoadConcurrency", 32, 4, 256);

    public static final ModConfigSpec.BooleanValue SECTION_BLOCK_MATERIALIZATION_ENABLED = BUILDER
            .comment("Demo switch: move block data of inactive sections out of LevelChunk into SectionStore, "
                    + "and materialize it back when the section becomes active.")
            .define("sectionBlockMaterializationEnabled", true);

    public static final ModConfigSpec.BooleanValue SECTION_ENTITY_MATERIALIZATION_ENABLED = BUILDER
            .comment("Demo switch: move entities of inactive sections out of the level into SectionStore, "
                    + "and restore them when the section becomes active, is saved, or is unloaded.")
            .define("sectionEntityMaterializationEnabled", true);

    public static final ModConfigSpec.BooleanValue SECTION_NETWORK_SYNC_ENABLED = BUILDER
            .comment("Whether MaxY masks vanilla level chunk packets so clients follow server section "
                    + "materialization and dematerialization instead of receiving whole-column block data.")
            .define("sectionNetworkSyncEnabled", true);

    public static final ModConfigSpec.IntValue VERTICAL_VIEW_DISTANCE = BUILDER
            .comment("Vertical view distance in sections: how many sections above and below a player are loaded. "
                    + "-1 = half the view distance (rounded up). Never more than the level's height allows.")
            .defineInRange("verticalViewDistance", -1, -1, 128);

    public static final ModConfigSpec.BooleanValue DEBUG_SECTION_BORDERS = BUILDER
            .comment("Render debug outlines around section boundaries.")
            .define("debugSectionBorders", false);

    public static final ModConfigSpec.BooleanValue DEBUG_SECTION_HUD = BUILDER
            .comment("Show section lifecycle statistics in the debug HUD.")
            .define("debugSectionHud", true);

    static final ModConfigSpec SPEC = BUILDER.build();

    /**
     * Test-only force switch for a vanilla generation baseline. It must also bypass every P3
     * packet/serializer transform, otherwise a "vanilla" run still sends sparse section packets
     * and crashes the client.
     */
    public static boolean p3Enabled() {
        return SECTION_LIFECYCLE_ENABLED.get() && !Boolean.getBoolean("maxy.forceVanilla");
    }

    private static boolean validateItemName(final Object obj) {
        return obj instanceof String itemName && BuiltInRegistries.ITEM.containsKey(ResourceLocation.parse(itemName));
    }
}
