package com.maxy.client;

import com.maxy.MaxYMod;
import com.maxy.world.DeepWorlds;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * Dev (-PmaxyCreateWorldProbe): from the title screen opens the create-world screen, moves the depth slider through every step and
 * logs the overworld each step makes, then picks another world type to see the slider go inactive, and quits.
 */
@EventBusSubscriber(modid = MaxYMod.MODID, value = Dist.CLIENT)
public final class CreateWorldProbe {
    private static final boolean ENABLED = Boolean.getBoolean("maxy.createWorldProbe");
    private static int ticks;
    private static int phase;

    private CreateWorldProbe() {
    }

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (!ENABLED) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ticks++;
        if (phase == 0 && mc.screen instanceof TitleScreen && ticks > 100) {
            phase = 1;
            CreateWorldScreen.openFresh(mc, mc.screen);
        } else if (phase == 1 && mc.screen instanceof CreateWorldScreen screen && DepthSlider.current != null && ticks > 400) {
            phase = 2;
            WorldCreationUiState state = ((com.maxy.mixin.client.CreateWorldScreenAccessor) screen).maxy$uiState();
            DepthSlider slider = DepthSlider.current;
            log("start", state, slider);
            for (int step = 1; step <= DeepWorlds.DEPTHS.length; step++) {
                slider.select(step);
                log("step " + step, state, slider);
            }
            slider.select(0);
            log("back to vanilla", state, slider);
            slider.select(3);
            // A world type that is not vanilla's overworld: the slider goes inactive.
            var flat = state.getNormalPresetList().stream()
                    .filter(entry -> entry.preset() != null && entry.preset().is(net.minecraft.world.level.levelgen.presets.WorldPresets.FLAT))
                    .findFirst();
            flat.ifPresent(entry -> {
                state.setWorldType(entry);
                log("flat", state, slider);
            });
            state.getNormalPresetList().stream().findFirst().ifPresent(first -> {
                state.setWorldType(first);
                log("default again (depth step 3 is put back)", state, slider);
            });
            MaxYMod.LOGGER.info("CREATEWORLD probe done");
            mc.stop();
        }
    }

    private static void log(String when, WorldCreationUiState state, DepthSlider slider) {
        LevelStem stem = state.getSettings().selectedDimensions().dimensions().get(LevelStem.OVERWORLD);
        String settings = stem != null && stem.generator() instanceof NoiseBasedChunkGenerator noise
                ? noise.generatorSettings().unwrapKey().map(key -> key.location().toString()).orElse("inline") : "not noise";
        String type = stem == null ? "none" : stem.type().unwrapKey().map(key -> key.location().toString()).orElse("inline");
        MaxYMod.LOGGER.info("CREATEWORLD {}: step={} slider active={} text='{}' overworld type={} settings={}",
                when, slider.step(), slider.active, slider.getMessage().getString(), type, settings);
    }
}
