package com.maxy;

import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

// An example config class. This is not required, but it's a good idea to have one to keep your config organized.
// Demonstrates how to use Neo's config APIs
@EventBusSubscriber(modid = MaxYMod.MODID)
public class Config {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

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

    public static final ModConfigSpec.BooleanValue SQUARE_CHUNK_VIEW = BUILDER
            .comment("Vanilla sends the chunks within a disc of the view distance; MaxY's rings are squares, so the "
                    + "corners of a square far ring were loaded and held but never sent (the client showed gaps there). "
                    + "true: the chunk view is the square, so every column of a ring reaches the client.")
            .define("squareChunkView", true);

    public static final ModConfigSpec.IntValue FAR_RING_SHELL = BUILDER
            .comment("Thickness in sections of the surface the far ring loads. 0: only the sections the surface "
                    + "passes through; 1: those and every section around them (3x3x3), so the air in front of the "
                    + "surface arrives with it instead of showing as a gap. Each step loads several times more "
                    + "sections in the far ring.")
            .defineInRange("farRingShell", 0, 0, 3);

    public static final ModConfigSpec.BooleanValue FAR_RING_ADAPTIVE_SHELL = BUILDER
            .comment("Adaptive shell: the far ring holds each column from the surface as the loaded chunk really has it "
                    + "(trees, structures and edits included) instead of the generation-time surface of the column "
                    + "metadata, so what stands above that height is held too. Off: the metadata's surface only. "
                    + "Holds more sections in the far ring.")
            .define("farRingAdaptiveShell", false);

    public static final ModConfigSpec.BooleanValue DEBUG_SECTION_BORDERS = BUILDER
            .comment("Render debug outlines around section boundaries.")
            .define("debugSectionBorders", false);

    public static final ModConfigSpec.BooleanValue DEBUG_SECTION_HUD = BUILDER
            .comment("Show section lifecycle statistics in the debug HUD.")
            .define("debugSectionHud", true);

    static final ModConfigSpec SPEC = BUILDER.build();

    private static final boolean FORCE_VANILLA = Boolean.getBoolean("maxy.forceVanilla");
    private static volatile boolean cachedLifecycleEnabled = true;
    private static volatile boolean cachedBlockMaterializationEnabled = true;
    private static volatile boolean cachedEntityMaterializationEnabled = true;
    private static volatile boolean cachedNetworkSyncEnabled = true;

    @SubscribeEvent
    static void onLoad(ModConfigEvent.Loading event) {
        if (event.getConfig().getSpec() == SPEC) {
            refreshCache();
        }
    }

    @SubscribeEvent
    static void onReload(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() == SPEC) {
            refreshCache();
        }
    }

    private static void refreshCache() {
        cachedLifecycleEnabled = SECTION_LIFECYCLE_ENABLED.get();
        cachedBlockMaterializationEnabled = SECTION_BLOCK_MATERIALIZATION_ENABLED.get();
        cachedEntityMaterializationEnabled = SECTION_ENTITY_MATERIALIZATION_ENABLED.get();
        cachedNetworkSyncEnabled = SECTION_NETWORK_SYNC_ENABLED.get();
    }

    public static boolean sectionLifecycleEnabled() {
        return cachedLifecycleEnabled;
    }

    public static boolean blockMaterializationEnabled() {
        return cachedBlockMaterializationEnabled;
    }

    public static boolean entityMaterializationEnabled() {
        return cachedEntityMaterializationEnabled;
    }

    public static boolean networkSyncEnabled() {
        return cachedNetworkSyncEnabled;
    }

    /**
     * Test-only force switch for a vanilla generation baseline. It must also bypass every P3
     * packet/serializer transform, otherwise a "vanilla" run still sends sparse section packets
     * and crashes the client.
     */
    public static boolean p3Enabled() {
        return !FORCE_VANILLA && cachedLifecycleEnabled;
    }
}
