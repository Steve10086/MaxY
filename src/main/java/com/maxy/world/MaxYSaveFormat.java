package com.maxy.world;

import com.maxy.MaxYMod;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

/**
 * What MaxY records in level.dat so later versions can read a save: the format version and the id of the BlockPos packing
 * its longs were written with (X/Y/Z bit widths). 1.0 writes 21/22/21 and never adds a persisted packed coordinate; 2.0
 * keeps this layout as its short form, so a 1.0 save reads without conversion.
 */
public final class MaxYSaveFormat {
    public static final String TAG = "maxy_format";
    public static final int VERSION = 1;

    private MaxYSaveFormat() {
    }

    /** The packing in use, e.g. {@code x21y22z21}. */
    public static String packLayout() {
        // X and Z take what Y leaves, half each (PACKED_X_LENGTH is private).
        int horizontal = (64 - BlockPos.PACKED_Y_LENGTH) / 2;
        return "x" + horizontal + "y" + BlockPos.PACKED_Y_LENGTH + "z" + horizontal;
    }

    /** Adds the format entry to the level data tag. */
    public static void write(CompoundTag data) {
        CompoundTag format = new CompoundTag();
        format.putInt("version", VERSION);
        format.putString("pack_layout", packLayout());
        data.put(TAG, format);
    }

    /**
     * Why a save cannot be read, or null when it can. A save without the entry (made before it was written) is read as the
     * current format; the next save adds it.
     */
    public static String problem(CompoundTag data) {
        if (!data.contains(TAG, 10)) {
            MaxYMod.LOGGER.warn("MaxY: level.dat has no {} entry, reading it as format {} ({})", TAG, VERSION, packLayout());
            return null;
        }
        CompoundTag format = data.getCompound(TAG);
        int version = format.getInt("version");
        String layout = format.getString("pack_layout");
        if (version > VERSION) {
            return "this world was saved by a newer MaxY (save format " + version + ", this version reads up to " + VERSION + ")";
        }
        if (!layout.equals(packLayout())) {
            return "this world's coordinates are packed as " + layout + ", this version packs " + packLayout();
        }
        return null;
    }
}
