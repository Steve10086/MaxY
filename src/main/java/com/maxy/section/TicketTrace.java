package com.maxy.section;

import com.maxy.MaxYMod;

import net.minecraft.world.level.ChunkPos;

/**
 * TEMP (12.58): traces the tracker's propagation decisions inside a watched chunk box. Off unless MAXY_TRACE_BOX is set
 * to "x0,z0,x1,z1" (chunk coordinates). Read-only: it only logs. Remove after the investigation.
 */
public final class TicketTrace {
    private static final int[] BOX = parseBox(System.getenv("MAXY_TRACE_BOX"));
    private static final int LIMIT = 2000000;
    /** Full neighbour and edge trace; off by default (SET and ticket-source edges only). */
    public static final boolean VERBOSE = "1".equals(System.getenv("MAXY_TRACE_VERBOSE"));
    private static int lines;

    private TicketTrace() {
    }

    private static int[] parseBox(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String[] parts = text.split(",");
        if (parts.length != 4) {
            return null;
        }
        int[] box = new int[4];
        for (int i = 0; i < 4; i++) {
            box[i] = Integer.parseInt(parts[i].trim());
        }
        return box;
    }

    public static boolean inBox(long pos) {
        if (BOX == null) {
            return false;
        }
        int x = ChunkPos.getX(pos);
        int z = ChunkPos.getZ(pos);
        return x >= BOX[0] && x <= BOX[2] && z >= BOX[1] && z <= BOX[3];
    }

    public static String pos(long pos) {
        return ChunkPos.getX(pos) + "," + ChunkPos.getZ(pos);
    }

    public static synchronized void line(String text) {
        if (lines++ < LIMIT) {
            MaxYMod.LOGGER.info("TRACE {}", text);
        }
    }
}
