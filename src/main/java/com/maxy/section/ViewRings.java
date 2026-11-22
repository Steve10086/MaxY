package com.maxy.section;

/**
 * The three view rings of one player, horizontal radii in chunks (like the view distance): the
 * simulation radius, the inner ring (fully generated and loaded), the outer ring (the vanilla view
 * distance, visible sections only) and the far ring (surface sections and the air above them).
 *
 * <p>Pure logic with no Minecraft dependency. Invariant: {@code 0 <= simulation <= inner <= outer
 * <= far}. A far ring equal to the outer ring is off.</p>
 */
public record ViewRings(int simulation, int inner, int outer, int far) {
    public ViewRings {
        if (simulation < 0 || inner < simulation || outer < inner || far < outer) {
            throw new IllegalArgumentException("View rings must satisfy 0 <= simulation <= inner <= outer <= far, got "
                    + simulation + ", " + inner + ", " + outer + ", " + far);
        }
    }

    /**
     * Rings from requested values. A negative request means "the default": the inner ring follows the
     * outer ring and the far ring is off. Requests are clamped into the invariant: inner to at most
     * outer, far to at least outer, simulation to at most inner.
     */
    public static ViewRings of(int outer, int requestedInner, int requestedFar, int requestedSimulation) {
        int clampedOuter = Math.max(0, outer);
        int inner = requestedInner < 0 ? clampedOuter : Math.min(requestedInner, clampedOuter);
        int far = requestedFar < 0 ? clampedOuter : Math.max(requestedFar, clampedOuter);
        int simulation = Math.min(Math.max(0, requestedSimulation), inner);
        return new ViewRings(simulation, inner, clampedOuter, far);
    }

    /** Whether the far ring reaches beyond the outer ring. */
    public boolean hasFarRing() {
        return this.far > this.outer;
    }
}
