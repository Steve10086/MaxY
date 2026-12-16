package com.maxy.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CameraPathTest {
    private static double[] pose(double x, double y, double z, double yaw, double pitch) {
        return new double[] {x, y, z, yaw, pitch};
    }

    private static double step(double[] a, double[] b) {
        return Math.sqrt(Math.pow(a[0] - b[0], 2) + Math.pow(a[1] - b[1], 2) + Math.pow(a[2] - b[2], 2));
    }

    @Test
    void twoPosesAreAStraightLineTheShortWayRound() {
        CameraPath path = new CameraPath(new double[][] {pose(0, 0, 0, 350, 0), pose(100, 50, 0, 10, 30)});
        double[] middle = path.at(0.5);
        assertEquals(50, middle[0], 1e-6);
        assertEquals(25, middle[1], 1e-6);
        assertEquals(360, middle[3], 1e-6);
        assertEquals(15, middle[4], 1e-6);
    }

    @Test
    void aCornerIsRoundedAndWalkedAtConstantSpeed() {
        CameraPath path = new CameraPath(new double[][] {
                pose(0, 0, 0, 0, 0), pose(100, 0, 0, 0, 0), pose(100, 0, 100, 0, 0)});
        int steps = 2000;
        double mean = path.length() / steps;
        double nearCorner = Double.MAX_VALUE;
        double sharpest = 0;
        double[] before = path.at(0);
        double[] previousStep = null;
        for (int i = 1; i <= steps; i++) {
            double[] now = path.at((double) i / steps);
            assertEquals(mean, step(before, now), mean * 0.05, "speed at step " + i);
            nearCorner = Math.min(nearCorner, step(now, pose(100, 0, 0, 0, 0)));
            double[] dir = {now[0] - before[0], now[2] - before[2]};
            if (previousStep != null) {
                double cos = (dir[0] * previousStep[0] + dir[1] * previousStep[1])
                        / (Math.hypot(dir[0], dir[1]) * Math.hypot(previousStep[0], previousStep[1]));
                sharpest = Math.max(sharpest, Math.toDegrees(Math.acos(Math.min(1, cos))));
            }
            previousStep = dir;
            before = now;
        }
        // Passes through the waypoint, and no step turns more than a hair (a polyline would turn 90 degrees at once).
        assertTrue(nearCorner < 1, "waypoint missed by " + nearCorner);
        assertTrue(sharpest < 1, "sharpest turn per step " + sharpest);
    }

    @Test
    void poseOnlyChangesNeedNoMovement() {
        CameraPath path = new CameraPath(new double[][] {pose(5, 6, 7, 0, 0), pose(5, 6, 7, 90, 20)});
        assertEquals(0, path.length(), 1e-9);
        assertEquals(45, path.at(0.5)[3], 1e-6);
    }

    @Test
    void speedsEaseAlongThePath() {
        // Speed rises 1 -> 3 with distance: half the time covers (sqrt(3) - 1) / 2 of the way.
        CameraPath path = new CameraPath(new double[][] {{0, 0, 0, 0, 0, 1}, {100, 0, 0, 0, 0, 3}});
        assertEquals(100 * (Math.sqrt(3) - 1) / 2, path.at(0.5)[0], 0.5);
        assertEquals(100, path.at(1)[0], 1e-6);
    }
}
