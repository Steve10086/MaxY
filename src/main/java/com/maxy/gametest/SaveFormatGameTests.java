package com.maxy.gametest;

import com.maxy.MaxYMod;
import com.maxy.world.MaxYSaveFormat;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** level.dat's MaxY format entry: written, read back, and refused when newer or packed differently. */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class SaveFormatGameTests {
    private SaveFormatGameTests() {
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void saveFormatRoundTripsAndRefusesWhatItCannotRead(GameTestHelper helper) {
        helper.assertTrue("x21y22z21".equals(MaxYSaveFormat.packLayout()), "1.0 packs 21/22/21, got " + MaxYSaveFormat.packLayout());

        CompoundTag data = new CompoundTag();
        MaxYSaveFormat.write(data);
        helper.assertTrue(MaxYSaveFormat.problem(data) == null, "a save this version wrote reads: " + MaxYSaveFormat.problem(data));
        helper.assertTrue(MaxYSaveFormat.problem(new CompoundTag()) == null, "a save without the entry reads as the current format");

        CompoundTag newer = new CompoundTag();
        MaxYSaveFormat.write(newer);
        newer.getCompound(MaxYSaveFormat.TAG).putInt("version", MaxYSaveFormat.VERSION + 1);
        helper.assertTrue(MaxYSaveFormat.problem(newer) != null, "a newer format is refused");

        CompoundTag vanilla = new CompoundTag();
        MaxYSaveFormat.write(vanilla);
        vanilla.getCompound(MaxYSaveFormat.TAG).putString("pack_layout", "x26y12z26");
        helper.assertTrue(MaxYSaveFormat.problem(vanilla) != null, "another pack layout is refused");
        helper.succeed();
    }
}
