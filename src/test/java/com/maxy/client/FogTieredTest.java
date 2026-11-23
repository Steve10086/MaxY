package com.maxy.client;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.maxy.section.SectionPosKey;
import com.maxy.section.VisibilityOrder;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;

/**
 * Tiered loading against the outer fog's shape, on a modelled terrain. The server's holdings are
 * modelled as MaxY holds them (the inner box, the outer sections the visibility search reaches, the far
 * sections of each chunk's worldgen surface range), the client sees those and the rest as FogVisibility
 * does, and the shape is measured with FogMeasure. Prints, per scenario and air margin: how many visible
 * arrived sections the fog covers, and how many of the client's visible gaps lie inside the shape (the
 * block fog's boxes).
 */
class FogTieredTest {
    private static final int INNER = 3;
    private static final int OUTER = 18;
    private static final int FAR = 24;
    private static final int VIEW = 24;
    private static final int MIN_SECTION = -4;
    /** Inclusive, as FogMeasure takes it. */
    private static final int MAX_SECTION = 19;
    private static final int ALL = VisibilityOrder.ALL_FACES;

    /** A terrain: the worldgen surface (ground) and the highest non-air block (canopy above ground). */
    private interface Terrain {
        int ground(int bx, int bz);

        int top(int bx, int bz);
    }

    private static double triangle(double t) {
        double f = t - Math.floor(t);
        return f < 0.5 ? 4 * f - 1 : 3 - 4 * f;
    }

    private static Terrain flat(boolean canopy) {
        return new Terrain() {
            @Override
            public int ground(int bx, int bz) {
                return 64;
            }

            @Override
            public int top(int bx, int bz) {
                return canopy && ((bx * 7 + bz * 13) & 31) == 0 ? 70 : 64;
            }
        };
    }

    private static Terrain hills(boolean canopy) {
        return new Terrain() {
            @Override
            public int ground(int bx, int bz) {
                return 64 + (int) Math.round(6 * triangle(bx / 24.0) + 4 * triangle(bz / 20.0));
            }

            @Override
            public int top(int bx, int bz) {
                return canopy && ((bx * 7 + bz * 13) & 31) == 0 ? ground(bx, bz) + 6 : ground(bx, bz);
            }
        };
    }

    /** The model's truth: section faces and heights, and which sections have blocks. */
    private static final class Model {
        final Terrain terrain;
        /** Caves everywhere: every section passes sight through every face, as cave air on its faces does. */
        final boolean caves;
        final Long2IntOpenHashMap faces = new Long2IntOpenHashMap();
        final Long2IntOpenHashMap chunkTops = new Long2IntOpenHashMap();

        Model(Terrain terrain, boolean caves) {
            this.terrain = terrain;
            this.caves = caves;
            this.faces.defaultReturnValue(-1);
            this.chunkTops.defaultReturnValue(-1);
        }

        /** Open faces of a section (bit per face: down, up, north, south, west, east). */
        int faces(int sx, int sy, int sz) {
            if (this.caves) {
                return ALL;
            }
            long key = SectionPosKey.asLong(sx, sy, sz);
            int known = this.faces.get(key);
            if (known >= 0) {
                return known;
            }
            int bx = 16 * sx;
            int bz = 16 * sz;
            int by = 16 * sy;
            int top = by + 15;
            boolean down = false;
            boolean up = false;
            boolean north = false;
            boolean south = false;
            boolean west = false;
            boolean east = false;
            for (int i = 0; i < 16; i++) {
                for (int j = 0; j < 16; j++) {
                    int g = this.terrain.ground(bx + i, bz + j);
                    down |= g < by;
                    up |= g < top;
                }
                north |= this.terrain.ground(bx + i, bz) < top;
                south |= this.terrain.ground(bx + i, bz + 15) < top;
                west |= this.terrain.ground(bx, bz + i) < top;
                east |= this.terrain.ground(bx + 15, bz + i) < top;
            }
            int faceBits = (down ? 1 : 0) | (up ? 2 : 0) | (north ? 4 : 0) | (south ? 8 : 0)
                    | (west ? 16 : 0) | (east ? 32 : 0);
            this.faces.put(key, faceBits);
            return faceBits;
        }

        /** The column's surface top as the client's heightmap gives it: the first air block over the chunk. */
        int chunkTop(int sx, int sz) {
            long key = SectionPosKey.asLong(sx, 0, sz);
            int known = this.chunkTops.get(key);
            if (known >= 0) {
                return known;
            }
            int top = Integer.MIN_VALUE;
            for (int i = 0; i < 16; i++) {
                for (int j = 0; j < 16; j++) {
                    top = Math.max(top, this.terrain.top(16 * sx + i, 16 * sz + j));
                }
            }
            this.chunkTops.put(key, top + 1);
            return top + 1;
        }

        /** Whether the section holds any non-air block. */
        boolean hasBlocks(int sx, int sy, int sz) {
            int by = 16 * sy;
            for (int i = 0; i < 16; i++) {
                for (int j = 0; j < 16; j++) {
                    if (this.terrain.top(16 * sx + i, 16 * sz + j) >= by) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    private static final class Outcome {
        int arrived;
        int foggedInner;
        int foggedOuter;
        int foggedFar;
        int missing;
        int gaps;
        FogGrowth.Shape shape;
    }

    private static Outcome run(Model model, int centerY, int margin, int genRadius) {
        long center = SectionPosKey.asLong(0, centerY, 0);
        VisibilityOrder.World truth = new VisibilityOrder.World() {
            @Override
            public boolean unknown(long pos) {
                return false;
            }

            @Override
            public int openFaces(long pos) {
                return model.faces(SectionPosKey.x(pos), SectionPosKey.y(pos), SectionPosKey.z(pos));
            }
        };
        Long2IntOpenHashMap serverOuter = VisibilityOrder.depths(center, OUTER, OUTER, truth);
        Long2IntOpenHashMap visible = VisibilityOrder.depths(center, VIEW, VIEW + 1, truth);

        // The server's holdings: inner box, outer visible sections, far worldgen surface range per chunk.
        LongOpenHashSet arrived = new LongOpenHashSet();
        for (int sx = -FAR; sx <= FAR; sx++) {
            for (int sz = -FAR; sz <= FAR; sz++) {
                // Vanilla chunk tracking is a circle: columns beyond it have no chunk on the client.
                if ((long) sx * sx + (long) sz * sz > (long) VIEW * VIEW) {
                    continue;
                }
                int lowest = Integer.MAX_VALUE;
                int highest = Integer.MIN_VALUE;
                for (int i = 0; i < 16; i++) {
                    for (int j = 0; j < 16; j++) {
                        int g = model.terrain.ground(16 * sx + i, 16 * sz + j);
                        lowest = Math.min(lowest, g);
                        highest = Math.max(highest, g);
                    }
                }
                // The worldgen heightmap value is the first air block; the ground is the block below it.
                int farLow = Math.max(MIN_SECTION, Math.floorDiv(lowest, 16));
                int farHigh = Math.min(MAX_SECTION, Math.floorDiv(highest, 16));
                for (int sy = MIN_SECTION; sy <= MAX_SECTION; sy++) {
                    int distance = Math.max(Math.abs(sx), Math.max(Math.abs(sy - centerY), Math.abs(sz)));
                    long pos = SectionPosKey.asLong(sx, sy, sz);
                    // Outer sections arrive as the generation front reaches them: every visible one when generated
                    // (genRadius >= OUTER), else those nearest the camera (the server generates nearest first).
                    boolean generated = genRadius >= OUTER
                            || (long) sx * sx + (long) (sy - centerY) * (sy - centerY) + (long) sz * sz
                                    <= (long) genRadius * genRadius;
                    if (distance <= INNER
                            || serverOuter.containsKey(pos) && generated
                            || distance > OUTER && distance <= FAR && sy >= farLow && sy <= farHigh) {
                        arrived.add(pos);
                    }
                }
            }
        }

        FogMeasure.View view = new FogMeasure.View() {
            @Override
            public FogGrowth.Sight sight(int x, int y, int z) {
                if (arrived.contains(SectionPosKey.asLong(x, y, z))) {
                    return model.hasBlocks(x, y, z) ? FogGrowth.Sight.ARRIVED : FogGrowth.Sight.AIR;
                }
                return FogMeasure.airAbove(16 * y, clientTop(x, z), margin)
                        ? FogGrowth.Sight.AIR
                        : FogGrowth.Sight.MISSING;
            }

            /** The client's heightmap: primed from the worldgen ground, raised by the canopy once its section arrived. */
            private int clientTop(int x, int z) {
                int top = Integer.MIN_VALUE;
                for (int i = 0; i < 16; i++) {
                    for (int j = 0; j < 16; j++) {
                        int bx = 16 * x + i;
                        int bz = 16 * z + j;
                        int block = model.terrain.top(bx, bz);
                        if (!arrived.contains(SectionPosKey.asLong(x, Math.floorDiv(block, 16), z))) {
                            block = model.terrain.ground(bx, bz);
                        }
                        top = Math.max(top, block + 1);
                    }
                }
                return top;
            }

            @Override
            public int openFaces(int x, int y, int z) {
                return arrived.contains(SectionPosKey.asLong(x, y, z)) ? model.faces(x, y, z) : ALL;
            }
        };
        FogMeasure.Result result = FogMeasure.measure(view, 0, centerY, 0, VIEW, VIEW, MIN_SECTION, MAX_SECTION);
        FogGrowth.Shape shape = result.shape();

        Outcome outcome = new Outcome();
        outcome.shape = shape;
        for (long pos : visible.keySet()) {
            int x = SectionPosKey.x(pos);
            int y = SectionPosKey.y(pos);
            int z = SectionPosKey.z(pos);
            // Beyond the view circle the fog and the render distance end: nothing there is seen.
            if ((long) x * x + (long) z * z > (long) VIEW * VIEW || y < MIN_SECTION || y > MAX_SECTION) {
                continue;
            }
            int distance = Math.max(Math.abs(x), Math.max(Math.abs(y - centerY), Math.abs(z)));
            boolean inside = inside(shape, x, y, z);
            if (arrived.contains(pos)) {
                outcome.arrived++;
                if (!inside) {
                    if (distance <= INNER) {
                        outcome.foggedInner++;
                    } else if (distance <= OUTER) {
                        outcome.foggedOuter++;
                    } else {
                        outcome.foggedFar++;
                    }
                }
            } else if (view.sight(x, y, z) == FogGrowth.Sight.MISSING) {
                outcome.missing++;
            }
        }
        // The block fog's gaps: the missing sections the camera sees first (the client's gaps) inside the shape.
        for (long pos : result.gaps()) {
            if (inside(shape, SectionPosKey.x(pos), SectionPosKey.y(pos), SectionPosKey.z(pos))) {
                outcome.gaps++;
            }
        }
        return outcome;
    }

    private static boolean inside(FogGrowth.Shape shape, int x, int y, int z) {
        boolean horizontal = shape.openHorizontal()
                || FogGrowth.ringOf(x, z) <= shape.radius();
        boolean vertical = (shape.openBelow() || y >= shape.low()) && (shape.openAbove() || y <= shape.high());
        return horizontal && vertical;
    }

    private record Case(String name, Terrain terrain, boolean caves, int cameraBlockY) {
    }

    private static final List<Case> GROUND = List.of(
            new Case("flat ground", flat(false), false, 66),
            new Case("hills ground", hills(false), false, 66),
            new Case("flat canopy", flat(true), false, 66),
            new Case("hills canopy", hills(true), false, 66),
            // The far ring holds only the surface: the sections under it never arrive, and caves show them.
            new Case("hills caves", hills(true), true, 66));

    private static Outcome outcome(Case testCase, int genRadius, int margin) {
        Outcome outcome = run(new Model(testCase.terrain(), testCase.caves()), Math.floorDiv(testCase.cameraBlockY(), 16), margin, genRadius);
        FogGrowth.Shape shape = outcome.shape;
        System.out.println("FOGTIER " + testCase.name() + " gen=" + genRadius + " margin=" + margin
                + " arrivedVisible=" + outcome.arrived
                + " foggedInner=" + outcome.foggedInner + " foggedOuter=" + outcome.foggedOuter
                + " foggedFar=" + outcome.foggedFar + " missingVisible=" + outcome.missing
                + " gapsInside=" + outcome.gaps + " shape r=" + shape.radius() + " low=" + shape.low()
                + " high=" + shape.high() + " openH=" + shape.openHorizontal());
        return outcome;
    }

    /** Every visible outer section arrived: the shape covers at most the budget of arrived sections. */
    @Test
    void aCompleteTieredViewIsNotCovered() {
        for (Case testCase : GROUND) {
            Outcome outcome = outcome(testCase, OUTER, 0);
            assertTrue(outcome.foggedInner + outcome.foggedOuter + outcome.foggedFar <= FogGrowth.BUDGET,
                    testCase.name() + ": arrived sections covered");
        }
    }

    /** A generation front inside the outer ring: the shape covers at most the budget of arrived sections. */
    @Test
    void aGenerationFrontCoversAtMostTheBudget() {
        for (Case testCase : GROUND) {
            Outcome outcome = outcome(testCase, 12, 0);
            assertTrue(outcome.foggedInner + outcome.foggedOuter + outcome.foggedFar <= FogGrowth.BUDGET,
                    testCase.name() + ": arrived sections covered");
        }
    }
}
