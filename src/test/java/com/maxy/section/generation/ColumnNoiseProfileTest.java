package com.maxy.section.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.Test;

class ColumnNoiseProfileTest {
    private static final int MIN_Y = -64;
    private static final int TOP = 320;

    /** solidRunBottom must equal vanilla's downward isStone scan, with air below minY. */
    @Test
    void solidRunBottomMatchesBruteForceScan() {
        Random random = new Random(42);
        for (int round = 0; round < 200; round++) {
            byte[][] raw = new byte[256][TOP - MIN_Y];
            ColumnNoiseProfile.Builder builder = new ColumnNoiseProfile.Builder(MIN_Y);
            for (int column = 0; column < 256; column++) {
                byte category = ColumnNoiseProfile.AIR;
                for (int y = TOP - 1; y >= MIN_Y; y--) {
                    if (random.nextInt(round % 2 == 0 ? 6 : 60) == 0) {
                        category = (byte) random.nextInt(5);
                    }
                    raw[column][y - MIN_Y] = category;
                    builder.accept(column & 15, column >> 4, y, category);
                }
            }
            ColumnNoiseProfile profile = builder.build();
            for (int probe = 0; probe < 500; probe++) {
                int column = random.nextInt(256);
                int y = MIN_Y - 3 + random.nextInt(TOP - MIN_Y + 6);
                int expected = y + 1;
                for (int scan = y; scan >= MIN_Y && scan < TOP && isSolid(raw[column][scan - MIN_Y]); scan--) {
                    expected = scan;
                }
                assertEquals(expected, profile.solidRunBottom(column & 15, column >> 4, y),
                        "round " + round + " column " + column + " y " + y);
            }
        }
    }

    private static boolean isSolid(byte category) {
        return category == ColumnNoiseProfile.DEFAULT_SOLID || category == ColumnNoiseProfile.OTHER_SOLID;
    }
}
