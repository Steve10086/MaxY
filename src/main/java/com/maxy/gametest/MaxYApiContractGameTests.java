package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.api.ColumnNoiseWindow;
import com.maxy.api.FarSections;
import com.maxy.api.MaxYApi;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Runtime contract tests for {@link MaxYApi}, {@link ColumnNoiseWindow}, and {@link FarSections}
 * (1.1 requirement #6: public API behavior must remain unchanged across optimizations).
 */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class MaxYApiContractGameTests {
    private MaxYApiContractGameTests() {
    }

    private static ResourceKey<NoiseGeneratorSettings> key(String path) {
        return ResourceKey.create(Registries.NOISE_SETTINGS, ResourceLocation.fromNamespaceAndPath(MaxYMod.MODID, path));
    }

    @GameTest(template = "empty", batch = "maxyApiContract", timeoutTicks = 200)
    public static void apiRegistrationsPreserveSemantics(GameTestHelper helper) {
        ResourceKey<NoiseGeneratorSettings> windowKey = key("api_contract_window");
        ResourceKey<NoiseGeneratorSettings> farKey = key("api_contract_far");
        ColumnNoiseWindow w1 = (pos, rs) -> new ColumnNoiseWindow.Range(-64, 320);
        ColumnNoiseWindow w2 = (pos, rs) -> new ColumnNoiseWindow.Range(-128, 256);
        FarSections f1 = (pos, rs, s, a) -> s.add(1);
        FarSections f2 = (pos, rs, s, a) -> {
            s.add(2);
            a.remove(2);
        };
        try {
            helper.assertTrue(MaxYApi.MAX_FULL_EVALUATION_NOISE_HEIGHT == 2048, "MAX_FULL_EVALUATION_NOISE_HEIGHT changed");
            helper.assertTrue(MaxYApi.registerColumnNoiseWindow(windowKey, w1) == null, "first window register must return null");
            helper.assertTrue(MaxYApi.registerColumnNoiseWindow(windowKey, w2) == w1, "replace window must return previous");
            helper.assertTrue(MaxYApi.registerColumnNoiseWindow(windowKey, null) == w2, "remove window must return previous");
            helper.assertTrue(MaxYApi.registerColumnNoiseWindow(windowKey, null) == null, "double remove must return null");

            helper.assertTrue(MaxYApi.registerFarSections(farKey, f1) == null, "first far register must return null");
            helper.assertTrue(MaxYApi.registerFarSections(farKey, f2) == f1, "replace far must return previous");
            IntOpenHashSet surface = new IntOpenHashSet();
            IntOpenHashSet air = new IntOpenHashSet(new int[] {2, 3});
            f2.collect(null, null, surface, air);
            helper.assertTrue(surface.contains(2) && !air.contains(2) && air.contains(3), "FarSections.collect contract broken");
            helper.assertTrue(MaxYApi.registerFarSections(farKey, null) == f2, "remove far must return previous");

            boolean nullRejected = false;
            try {
                MaxYApi.registerColumnNoiseWindow(null, null);
            } catch (NullPointerException expected) {
                nullRejected = true;
            }
            helper.assertTrue(nullRejected, "registerColumnNoiseWindow(null, ...) must throw NPE");
            helper.succeed();
        } finally {
            MaxYApi.registerColumnNoiseWindow(windowKey, null);
            MaxYApi.registerFarSections(farKey, null);
        }
    }
}
