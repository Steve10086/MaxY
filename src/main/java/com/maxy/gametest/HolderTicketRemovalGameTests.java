package com.maxy.gametest;

import java.util.Comparator;

import com.maxy.MaxYMod;
import com.maxy.mixin.ChunkMapDistanceManagerAccessor;
import com.maxy.section.FarShell;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Probes whether vanilla's ticket tracker lowers a column's level when a ticket is removed, with the same kind of
 * ticket MaxY's far shell uses (a custom type keyed by ChunkPos, added at a level and removed at that level).
 * The tracker's level at the column and at a neighbour is read by reflection (TEMP measurement, see 12.42).
 */
@GameTestHolder(MaxYMod.MODID)
@PrefixGameTestTemplate(false)
public final class HolderTicketRemovalGameTests {
    private static final TicketType<ChunkPos> PROBE =
            TicketType.create("maxy_test_probe", Comparator.comparingLong(ChunkPos::toLong));
    private static final int PROBE_LEVEL = 36;

    private HolderTicketRemovalGameTests() {
    }

    /** The level vanilla's ticket tracker holds for a column (45 and above when it holds none). */
    private static int trackedLevel(DistanceManager distance, ChunkPos pos) throws ReflectiveOperationException {
        java.lang.reflect.Field field = DistanceManager.class.getDeclaredField("ticketTracker");
        field.setAccessible(true);
        Object tracker = field.get(distance);
        java.lang.reflect.Method getLevel = tracker.getClass().getDeclaredMethod("getLevel", long.class);
        getLevel.setAccessible(true);
        return (int) getLevel.invoke(tracker, pos.toLong());
    }

    /** A timed probe (like vanilla UNKNOWN tickets): it expires after 40 ticks and is purged, never removed explicitly. */
    private static final TicketType<ChunkPos> TIMED_PROBE =
            TicketType.create("maxy_test_timed_probe", Comparator.comparingLong(ChunkPos::toLong), 40);

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void expiredTimedTicketLowersTheTrackedLevelOfItsNeighbours(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        DistanceManager distance = ((ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos column = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + 9200,
                SectionPos.blockToSectionCoord(origin.getZ()) + 9200);
        ChunkPos neighbour = new ChunkPos(column.x + 1, column.z);

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> distance.addTicket(TIMED_PROBE, column, PROBE_LEVEL, column));
        sequence.thenIdle(10);
        sequence.thenExecute(() -> {
            try {
                int at = trackedLevel(distance, column);
                int beside = trackedLevel(distance, neighbour);
                helper.assertTrue(at == PROBE_LEVEL && beside == PROBE_LEVEL + 1,
                        "With the timed probe: column level " + at + ", neighbour " + beside);
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
            }
        });
        sequence.thenIdle(60);
        sequence.thenExecute(() -> {
            try {
                int at = trackedLevel(distance, column);
                int beside = trackedLevel(distance, neighbour);
                helper.assertTrue(at > 44 && beside > 44,
                        "After the timed probe expired: column level " + at + ", neighbour " + beside
                                + " (both should be above 44)");
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
            }
            helper.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 400)
    public static void removedTicketLowersTheTrackedLevelOfItsNeighbours(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        DistanceManager distance = ((ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        ChunkPos column = new ChunkPos(
                SectionPos.blockToSectionCoord(origin.getX()) + 9100,
                SectionPos.blockToSectionCoord(origin.getZ()) + 9100);
        ChunkPos neighbour = new ChunkPos(column.x + 1, column.z);

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> distance.addTicket(PROBE, column, PROBE_LEVEL, column));
        sequence.thenIdle(10);
        sequence.thenExecute(() -> {
            try {
                int at = trackedLevel(distance, column);
                int beside = trackedLevel(distance, neighbour);
                helper.assertTrue(at == PROBE_LEVEL && beside == PROBE_LEVEL + 1,
                        "With the probe ticket: column level " + at + " (expected " + PROBE_LEVEL
                                + "), neighbour " + beside + " (expected " + (PROBE_LEVEL + 1) + ")");
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
            }
        });
        sequence.thenExecute(() -> distance.removeTicket(PROBE, column, PROBE_LEVEL, column));
        sequence.thenIdle(10);
        sequence.thenExecute(() -> {
            try {
                int at = trackedLevel(distance, column);
                int beside = trackedLevel(distance, neighbour);
                helper.assertTrue(at > 44 && beside > 44,
                        "After removing the probe ticket: column level " + at + ", neighbour " + beside
                                + " (both should be above 44)");
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
            }
            helper.succeed();
        });
    }

    private static final TicketType<ChunkPos> SHELL_PROBE =
            TicketType.create("maxy_test_shell_probe", Comparator.comparingLong(ChunkPos::toLong));

    /** The far shell's own bookkeeping, moving a square of tickets: columns well outside the final square must be unheld. */
    @GameTest(template = "empty", timeoutTicks = 600)
    public static void movingFarShellLeavesNoStaleLevelOutsideItsReach(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        DistanceManager distance = ((ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int centerX = SectionPos.blockToSectionCoord(origin.getX()) + 9300;
        int centerZ = SectionPos.blockToSectionCoord(origin.getZ()) + 9300;
        FarShell shell = new FarShell(new FarShell.Tickets() {
            @Override
            public void add(long column) {
                ChunkPos pos = new ChunkPos(column);
                distance.addTicket(SHELL_PROBE, pos, 36, pos);
            }

            @Override
            public void remove(long column) {
                ChunkPos pos = new ChunkPos(column);
                distance.removeTicket(SHELL_PROBE, pos, 36, pos);
            }
        });
        java.util.UUID view = java.util.UUID.randomUUID();

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> shell.update(view, centerX, centerZ, 6));
        sequence.thenIdle(10);
        sequence.thenExecute(() -> shell.update(view, centerX + 3, centerZ, 6));
        sequence.thenIdle(10);
        sequence.thenExecute(() -> shell.update(view, centerX + 6, centerZ, 6));
        sequence.thenIdle(30);
        sequence.thenExecute(() -> {
            int stale = 0;
            int example = Integer.MIN_VALUE;
            int sampled = 0;
            try {
                // Columns 10 or more chunks west of the final square's west edge (its held columns are 7 west of centre+6).
                for (int x = centerX - 30; x <= centerX - 10; x++) {
                    for (int z = centerZ - 10; z <= centerZ + 10; z++) {
                        sampled++;
                        int tracked = trackedLevel(distance, new ChunkPos(x, z));
                        if (tracked <= 44) {
                            stale++;
                            if (example == Integer.MIN_VALUE) {
                                example = tracked;
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
                return;
            }
            helper.assertTrue(stale == 0,
                    "Columns unheld by the moved far shell but still at a level of 44 or lower: " + stale
                            + " of " + sampled + " (example level " + example + ")");
            helper.succeed();
        });
    }

    /**
     * The far shell moving one chunk per tick (the walk moves it in batches within a tick, the probe above in steps of
     * 3 with idle ticks between): columns far outside every square it held must be unheld by the tracker.
     */
    @GameTest(template = "empty", timeoutTicks = 900)
    public static void fastMovingFarShellLeavesNoStaleLevel(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        DistanceManager distance = ((ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int centerX = SectionPos.blockToSectionCoord(origin.getX()) + 9500;
        int centerZ = SectionPos.blockToSectionCoord(origin.getZ()) + 9500;
        FarShell shell = new FarShell(new FarShell.Tickets() {
            @Override
            public void add(long column) {
                ChunkPos pos = new ChunkPos(column);
                distance.addTicket(SHELL_PROBE, pos, 36, pos);
            }

            @Override
            public void remove(long column) {
                ChunkPos pos = new ChunkPos(column);
                distance.removeTicket(SHELL_PROBE, pos, 36, pos);
            }
        });
        java.util.UUID view = java.util.UUID.randomUUID();

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> shell.update(view, centerX, centerZ, 6));
        for (int step = 1; step <= 40; step++) {
            int x = centerX + step;
            sequence.thenExecute(() -> shell.update(view, x, centerZ, 6));
        }
        sequence.thenIdle(40);
        sequence.thenExecute(() -> {
            int stale = 0;
            int sampled = 0;
            int example = Integer.MIN_VALUE;
            try {
                // Westward of every square the shell held (its west-most held column was centerX - 7, with 8 more of halo).
                for (int x = centerX - 30; x <= centerX - 17; x++) {
                    for (int z = centerZ - 10; z <= centerZ + 10; z++) {
                        sampled++;
                        int tracked = trackedLevel(distance, new ChunkPos(x, z));
                        if (tracked <= 44) {
                            stale++;
                            if (example == Integer.MIN_VALUE) {
                                example = tracked;
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
                return;
            }
            helper.assertTrue(stale == 0,
                    "Columns the fast-moving far shell no longer covers but still at 44 or lower: " + stale
                            + " of " + sampled + " (example level " + example + ")");
            helper.succeed();
        });
    }

    private static final TicketType<ChunkPos> STRUCTURE_PROBE =
            TicketType.create("maxy_test_structure_probe", Comparator.comparingLong(ChunkPos::toLong));

    /**
     * The fast-moving far shell with structure-style tickets added around its leading edge each tick and removed eight
     * ticks later (as MaxY's structure requests do), at the same level: the tracker must still unhold the columns the
     * shell has left.
     */
    @GameTest(template = "empty", timeoutTicks = 900)
    public static void fastShellWithStructureTicketsLeavesNoStaleLevel(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        DistanceManager distance = ((ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int centerX = SectionPos.blockToSectionCoord(origin.getX()) + 9600;
        int centerZ = SectionPos.blockToSectionCoord(origin.getZ()) + 9600;
        FarShell shell = new FarShell(new FarShell.Tickets() {
            @Override
            public void add(long column) {
                ChunkPos pos = new ChunkPos(column);
                distance.addTicket(SHELL_PROBE, pos, 36, pos);
            }

            @Override
            public void remove(long column) {
                ChunkPos pos = new ChunkPos(column);
                distance.removeTicket(SHELL_PROBE, pos, 36, pos);
            }
        });
        java.util.UUID view = java.util.UUID.randomUUID();
        java.util.ArrayDeque<ChunkPos[]> pending = new java.util.ArrayDeque<>();

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> shell.update(view, centerX, centerZ, 6));
        for (int step = 1; step <= 40; step++) {
            int x = centerX + step;
            sequence.thenExecute(() -> {
                shell.update(view, x, centerZ, 6);
                // Four structure-style tickets just ahead of the shell's edge (where its requests land), at level 36.
                ChunkPos[] added = new ChunkPos[4];
                for (int i = 0; i < 4; i++) {
                    added[i] = new ChunkPos(x + 7, centerZ - 2 + i);
                    distance.addTicket(STRUCTURE_PROBE, added[i], 36, added[i]);
                }
                pending.addLast(added);
                if (pending.size() > 8) {
                    for (ChunkPos old : pending.pollFirst()) {
                        distance.removeTicket(STRUCTURE_PROBE, old, 36, old);
                    }
                }
            });
        }
        sequence.thenIdle(60);
        sequence.thenExecute(() -> {
            int stale = 0;
            int sampled = 0;
            int example = Integer.MIN_VALUE;
            try {
                for (int x = centerX - 30; x <= centerX - 17; x++) {
                    for (int z = centerZ - 10; z <= centerZ + 10; z++) {
                        sampled++;
                        int tracked = trackedLevel(distance, new ChunkPos(x, z));
                        if (tracked <= 44) {
                            stale++;
                            if (example == Integer.MIN_VALUE) {
                                example = tracked;
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
                return;
            }
            helper.assertTrue(stale == 0,
                    "Columns left by the far shell (with structure-style tickets) still at 44 or lower: " + stale
                            + " of " + sampled + " (example level " + example + ")");
            helper.succeed();
        });
    }

    /**
     * The case from the audit (variant): a column P is implied at 39 by a 36 ticket 3 chunks away and at 41 by one 5 chunks away.
     * Removing the nearer ticket must leave P at 41.
     */
    @GameTest(template = "empty", timeoutTicks = 400)
    public static void removingTheNearerSourceLeavesTheFartherSourcesLevel(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        DistanceManager distance = ((ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int cx = SectionPos.blockToSectionCoord(origin.getX()) + 9700;
        int cz = SectionPos.blockToSectionCoord(origin.getZ()) + 9700;
        ChunkPos column = new ChunkPos(cx, cz);
        ChunkPos nearer = new ChunkPos(cx - 3, cz);
        ChunkPos farther = new ChunkPos(cx - 5, cz);

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> {
            distance.addTicket(PROBE, nearer, PROBE_LEVEL, nearer);
            distance.addTicket(PROBE, farther, PROBE_LEVEL, farther);
        });
        sequence.thenIdle(10);
        sequence.thenExecute(() -> {
            try {
                int at = trackedLevel(distance, column);
                helper.assertTrue(at == 39, "With both sources the column should be at 39, got " + at);
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
            }
        });
        sequence.thenExecute(() -> distance.removeTicket(PROBE, nearer, PROBE_LEVEL, nearer));
        sequence.thenIdle(10);
        sequence.thenExecute(() -> {
            try {
                int at = trackedLevel(distance, column);
                helper.assertTrue(at == 41,
                        "After removing the nearer 36 ticket the column must be at 41 (from the farther one), got " + at);
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
            }
            helper.succeed();
        });
    }

    /**
     * The revive path seen in the audit's level history: a column loses its only source (dropping to 45, queued for
     * unload), then is revived by a nearer source with a farther one behind it. Removing the nearer source must leave the
     * column at the farther source's level.
     */
    @GameTest(template = "empty", timeoutTicks = 500)
    public static void reviveAfterUnloadQueueLeavesTheFartherSourcesLevel(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        DistanceManager distance = ((ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int cx = SectionPos.blockToSectionCoord(origin.getX()) + 9800;
        int cz = SectionPos.blockToSectionCoord(origin.getZ()) + 9800;
        ChunkPos column = new ChunkPos(cx, cz);
        ChunkPos nearer = new ChunkPos(cx - 3, cz);
        ChunkPos farther = new ChunkPos(cx - 5, cz);

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> distance.addTicket(PROBE, column, PROBE_LEVEL, column));
        sequence.thenIdle(10);
        sequence.thenExecute(() -> distance.removeTicket(PROBE, column, PROBE_LEVEL, column));
        sequence.thenIdle(10);
        sequence.thenExecute(() -> {
            distance.addTicket(PROBE, nearer, PROBE_LEVEL, nearer);
            distance.addTicket(PROBE, farther, PROBE_LEVEL, farther);
        });
        sequence.thenIdle(10);
        sequence.thenExecute(() -> {
            try {
                int at = trackedLevel(distance, column);
                helper.assertTrue(at == 39, "Revived by the nearer source the column must be at 39, got " + at);
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
            }
        });
        sequence.thenExecute(() -> distance.removeTicket(PROBE, nearer, PROBE_LEVEL, nearer));
        sequence.thenIdle(10);
        sequence.thenExecute(() -> {
            try {
                int at = trackedLevel(distance, column);
                helper.assertTrue(at == 41,
                        "After removing the nearer source the revived column must be at 41, got " + at);
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
            }
            helper.succeed();
        });
    }

    /**
     * The walk's first shell: a square of about 2800 tickets added in one tick, then removed in one batch when the shell
     * jumps 60 chunks away. Columns on the old square's halo, away from the new square, must end above 44.
     */
    @GameTest(template = "empty", timeoutTicks = 900)
    public static void batchRemovedSquareLeavesNoStaleLevelOnItsHalo(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        DistanceManager distance = ((ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int centerX = SectionPos.blockToSectionCoord(origin.getX()) + 9900;
        int centerZ = SectionPos.blockToSectionCoord(origin.getZ()) + 9900;
        FarShell shell = new FarShell(new FarShell.Tickets() {
            @Override
            public void add(long column) {
                ChunkPos pos = new ChunkPos(column);
                distance.addTicket(SHELL_PROBE, pos, 36, pos);
            }

            @Override
            public void remove(long column) {
                ChunkPos pos = new ChunkPos(column);
                distance.removeTicket(SHELL_PROBE, pos, 36, pos);
            }
        });
        java.util.UUID view = java.util.UUID.randomUUID();

        GameTestSequence sequence = helper.startSequence();
        sequence.thenExecute(() -> shell.update(view, centerX, centerZ, 26));
        sequence.thenIdle(20);
        sequence.thenExecute(() -> shell.update(view, centerX + 60, centerZ, 26));
        sequence.thenIdle(60);
        sequence.thenExecute(() -> {
            int stale = 0;
            int sampled = 0;
            int example = Integer.MIN_VALUE;
            try {
                // The old square's west halo: 28 chunks from the centre (its held edge is 27), up to 8 chunks outside.
                for (int x = centerX - 36; x <= centerX - 28; x++) {
                    for (int z = centerZ - 26; z <= centerZ + 26; z++) {
                        sampled++;
                        int tracked = trackedLevel(distance, new ChunkPos(x, z));
                        if (tracked <= 44) {
                            stale++;
                            if (example == Integer.MIN_VALUE) {
                                example = tracked;
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
                return;
            }
            helper.assertTrue(stale == 0,
                    "Halo columns of the batch-removed square still at 44 or lower: " + stale + " of " + sampled
                            + " (example level " + example + ")");
            helper.succeed();
        });
    }

    /**
     * Random ticket churn: level-36 tickets are added and removed at random over a 12x12 grid for 300 ticks (seeded), then
     * all of them are removed. Every column of the grid and its halo must then end above 44. A failure is a reproducer.
     */
    @GameTest(template = "empty", timeoutTicks = 900)
    public static void randomTicketChurnLeavesNoStaleLevel(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        DistanceManager distance = ((ChunkMapDistanceManagerAccessor) level.getChunkSource()).maxy$distanceManager();
        BlockPos origin = helper.absolutePos(BlockPos.ZERO);
        int centerX = SectionPos.blockToSectionCoord(origin.getX()) + 10150;
        int centerZ = SectionPos.blockToSectionCoord(origin.getZ()) + 10150;
        java.util.Random random = new java.util.Random(20261128L);
        java.util.Set<ChunkPos> held = new java.util.HashSet<>();

        GameTestSequence sequence = helper.startSequence();
        for (int step = 0; step < 300; step++) {
            sequence.thenExecute(() -> {
                int x = centerX + random.nextInt(12);
                int z = centerZ + random.nextInt(12);
                ChunkPos pos = new ChunkPos(x, z);
                if (held.contains(pos)) {
                    held.remove(pos);
                    distance.removeTicket(SHELL_PROBE, pos, 36, pos);
                } else if (held.size() < 40) {
                    held.add(pos);
                    distance.addTicket(SHELL_PROBE, pos, 36, pos);
                }
            });
        }
        sequence.thenExecute(() -> {
            for (ChunkPos pos : held) {
                distance.removeTicket(SHELL_PROBE, pos, 36, pos);
            }
            held.clear();
        });
        sequence.thenIdle(60);
        sequence.thenExecute(() -> {
            int stale = 0;
            int sampled = 0;
            int example = Integer.MIN_VALUE;
            try {
                for (int x = centerX - 9; x <= centerX + 21; x++) {
                    for (int z = centerZ - 9; z <= centerZ + 21; z++) {
                        sampled++;
                        int tracked = trackedLevel(distance, new ChunkPos(x, z));
                        if (tracked <= 44) {
                            stale++;
                            if (example == Integer.MIN_VALUE) {
                                example = tracked;
                            }
                        }
                    }
                }
            } catch (ReflectiveOperationException failure) {
                helper.fail("Could not read the ticket tracker: " + failure);
                return;
            }
            helper.assertTrue(stale == 0,
                    "Columns still at 44 or lower after the random churn was drained: " + stale + " of " + sampled
                            + " (example level " + example + ")");
            helper.succeed();
        });
    }
}
