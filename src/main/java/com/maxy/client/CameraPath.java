package com.maxy.client;

import java.util.Arrays;

/**
 * A camera path through poses {@code (x, y, z, yaw, pitch[, speed])}: a cubic Hermite curve through the waypoints
 * (continuous direction, so corners are rounded). Two poses give a straight line. Knots follow the chord length, which
 * keeps the curve from overshooting between waypoints of uneven spacing. The optional sixth value is a relative speed
 * (default 1), eased linearly along the path from one waypoint to the next: equal speeds walk it at constant speed.
 */
final class CameraPath {
    private static final int SAMPLES_PER_LEG = 32;
    private static final int CHANNELS = 5;

    private final double[] knot;
    private final double[][] value;
    private final double[][] slope;
    /** Curve parameter, position arc length and time (in units of the speeds) at evenly spaced parameters. */
    private final double[] sampleU;
    private final double[] sampleLength;
    private final double[] sampleTime;

    CameraPath(double[][] poses) {
        int n = poses.length;
        if (n < 2) {
            throw new IllegalArgumentException("a path needs two poses");
        }
        this.knot = new double[n];
        this.value = new double[n][];
        for (int i = 0; i < n; i++) {
            this.value[i] = Arrays.copyOf(poses[i], CHANNELS);
            if (i > 0) {
                // Yaw takes the short way round from one waypoint to the next.
                this.value[i][3] = this.value[i - 1][3] + wrap(poses[i][3] - this.value[i - 1][3]);
                this.knot[i] = this.knot[i - 1] + Math.max(1, distance(this.value[i - 1], this.value[i]));
            }
        }
        this.slope = new double[n][CHANNELS];
        for (int i = 0; i < n; i++) {
            int before = Math.max(0, i - 1);
            int after = Math.min(n - 1, i + 1);
            for (int c = 0; c < CHANNELS; c++) {
                this.slope[i][c] = (this.value[after][c] - this.value[before][c]) / (this.knot[after] - this.knot[before]);
            }
        }
        int samples = SAMPLES_PER_LEG * (n - 1) + 1;
        this.sampleU = new double[samples];
        this.sampleLength = new double[samples];
        double[] previous = this.curve(0);
        for (int j = 1; j < samples; j++) {
            this.sampleU[j] = this.knot[n - 1] * j / (samples - 1);
            double[] next = this.curve(this.sampleU[j]);
            this.sampleLength[j] = this.sampleLength[j - 1] + distance(previous, next);
            previous = next;
        }
        this.sampleTime = new double[samples];
        for (int j = 1; j < samples; j++) {
            double ds = this.sampleLength[j] - this.sampleLength[j - 1];
            this.sampleTime[j] = this.sampleTime[j - 1] + ds / ((speed(poses, j - 1) + speed(poses, j)) / 2);
        }
    }

    /** The speed at sample {@code j}: eased by distance from the waypoint before it to the one after it. */
    private double speed(double[][] poses, int j) {
        int leg = Math.min(poses.length - 2, j / SAMPLES_PER_LEG);
        double start = this.sampleLength[leg * SAMPLES_PER_LEG];
        double span = this.sampleLength[(leg + 1) * SAMPLES_PER_LEG] - start;
        double w = span <= 0 ? 0 : (this.sampleLength[j] - start) / span;
        return speedOf(poses[leg]) + w * (speedOf(poses[leg + 1]) - speedOf(poses[leg]));
    }

    private static double speedOf(double[] pose) {
        return pose.length > CHANNELS ? Math.max(1e-3, pose[CHANNELS]) : 1;
    }

    /** Length of the position path in blocks. */
    double length() {
        return this.sampleLength[this.sampleLength.length - 1];
    }

    /** The pose after {@code fraction} (0..1) of the path's time; with equal speeds, of its length. */
    double[] at(double fraction) {
        double f = Math.max(0, Math.min(1, fraction));
        double total = this.length();
        if (total < 1e-6) {
            return this.curve(f * this.knot[this.knot.length - 1]);
        }
        double target = f * this.sampleTime[this.sampleTime.length - 1];
        int j = Arrays.binarySearch(this.sampleTime, target);
        if (j < 0) {
            j = -j - 2;
        }
        j = Math.max(0, Math.min(this.sampleTime.length - 2, j));
        double span = this.sampleTime[j + 1] - this.sampleTime[j];
        double w = span <= 0 ? 0 : (target - this.sampleTime[j]) / span;
        return this.curve(this.sampleU[j] + w * (this.sampleU[j + 1] - this.sampleU[j]));
    }

    private double[] curve(double u) {
        int i = 0;
        while (i < this.knot.length - 2 && u > this.knot[i + 1]) {
            i++;
        }
        double h = this.knot[i + 1] - this.knot[i];
        double s = Math.max(0, Math.min(1, (u - this.knot[i]) / h));
        double s2 = s * s;
        double s3 = s2 * s;
        double[] out = new double[CHANNELS];
        for (int c = 0; c < CHANNELS; c++) {
            out[c] = (2 * s3 - 3 * s2 + 1) * this.value[i][c]
                    + (s3 - 2 * s2 + s) * h * this.slope[i][c]
                    + (-2 * s3 + 3 * s2) * this.value[i + 1][c]
                    + (s3 - s2) * h * this.slope[i + 1][c];
        }
        return out;
    }

    private static double distance(double[] a, double[] b) {
        return Math.sqrt(Math.pow(a[0] - b[0], 2) + Math.pow(a[1] - b[1], 2) + Math.pow(a[2] - b[2], 2));
    }

    private static double wrap(double degrees) {
        return degrees - 360 * Math.floor((degrees + 180) / 360);
    }
}
