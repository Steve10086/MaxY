package com.maxy.section;

/**
 * The three view rings of one player, horizontal radii in chunks: the inner ring (the server's view
 * distance; fully generated and loaded), the outer ring (visible sections only) and the far ring
 * (surface sections and the air above them). The rings do not overlap: the outer ring is the
 * annulus from inner to outer, the far ring the annulus from outer to far. The simulation radius
 * (entity and block ticking) never passes the inner ring.
 *
 * <p>Pure logic with no Minecraft dependency. Invariant: {@code 0 <= simulation <= inner <= outer
 * <= far <= view radius}. A ring whose requested radius does not extend past the ring inside it is
 * cancelled: its radius collapses onto the inner boundary, so it covers nothing. A radius beyond the
 * player's view radius (vanilla's: the requested view distance, capped by the server's) is cut to it:
 * the rings keep their sizes, they just stop at that edge, which is where vanilla's view tickets end.</p>
 */
public record ViewRings(int simulation, int inner, int outer, int far) {
    /** Outer and far ring radii of a player whose client has not sent its rings (chunks). */
    public static final int DEFAULT_OUTER = 10;
    public static final int DEFAULT_FAR = 15;

    public ViewRings {
        if (simulation < 0 || inner < simulation || outer < inner || far < outer) {
            throw new IllegalArgumentException("View rings must satisfy 0 <= simulation <= inner <= outer <= far, got "
                    + simulation + ", " + inner + ", " + outer + ", " + far);
        }
    }

    /**
     * Rings of one player: the inner radius (the player's view distance), the requested outer and far
     * radii, all cut to the player's view radius {@code viewRadius}. An outer radius below the inner ring
     * cancels the outer ring; a far radius below the outer ring cancels the far ring. The simulation
     * request is clamped to the inner ring.
     */
    public static ViewRings of(int viewDistance, int requestedOuter, int requestedFar, int requestedSimulation,
            int viewRadius) {
        int cap = Math.max(0, viewRadius);
        int inner = Math.min(Math.max(0, viewDistance), cap);
        int outer = Math.min(Math.max(inner, requestedOuter), cap);
        int far = Math.min(Math.max(outer, requestedFar), cap);
        int simulation = Math.min(Math.max(0, requestedSimulation), inner);
        return new ViewRings(simulation, inner, outer, far);
    }

    /** The ring of a section at Chebyshev distance {@code distance} (in sections) from the player's section. */
    public Ring ringOf(int distance) {
        if (distance <= this.inner) {
            return Ring.INNER;
        }
        if (distance <= this.outer) {
            return Ring.OUTER;
        }
        return distance <= this.far ? Ring.FAR : Ring.NONE;
    }

    /** The three rings, and {@link #NONE} beyond the far ring. */
    public enum Ring {
        INNER, OUTER, FAR, NONE
    }

    /** Whether the outer ring covers anything (its radius reaches past the inner ring). */
    public boolean hasOuterRing() {
        return this.outer > this.inner;
    }

    /** Whether the far ring covers anything (its radius reaches past the outer ring). */
    public boolean hasFarRing() {
        return this.far > this.outer;
    }
}
