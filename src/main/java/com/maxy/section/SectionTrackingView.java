package com.maxy.section;

import java.util.Objects;
import java.util.function.Consumer;

public final class SectionTrackingView {
    private final long center;
    private final int radiusXZ;
    private final int radiusY;

    private SectionTrackingView(long center, int radiusXZ, int radiusY) {
        this.center = center;
        this.radiusXZ = radiusXZ;
        this.radiusY = radiusY;
    }

    public long center() {
        return this.center;
    }

    public int radiusXZ() {
        return this.radiusXZ;
    }

    public static SectionTrackingView of(long center, int radiusXZ, int radiusY) {
        if (radiusXZ < 0) {
            throw new IllegalArgumentException("radiusXZ must be >= 0");
        }
        if (radiusY < 0) {
            throw new IllegalArgumentException("radiusY must be >= 0");
        }

        return new SectionTrackingView(center, radiusXZ, radiusY);
    }

    public boolean contains(long sectionPos) {
        return Math.abs(SectionPosKey.x(sectionPos) - SectionPosKey.x(this.center)) <= this.radiusXZ
                && Math.abs(SectionPosKey.y(sectionPos) - SectionPosKey.y(this.center)) <= this.radiusY
                && Math.abs(SectionPosKey.z(sectionPos) - SectionPosKey.z(this.center)) <= this.radiusXZ;
    }

    public void difference(SectionTrackingView oldView, Consumer<Long> added, Consumer<Long> removed) {
        Objects.requireNonNull(added, "added");
        Objects.requireNonNull(removed, "removed");

        if (oldView != null && this.equals(oldView)) {
            return;
        }

        if (oldView != null) {
            int oldCenterX = SectionPosKey.x(oldView.center);
            int oldCenterY = SectionPosKey.y(oldView.center);
            int oldCenterZ = SectionPosKey.z(oldView.center);
            int oldMinX = oldCenterX - oldView.radiusXZ;
            int oldMaxX = oldCenterX + oldView.radiusXZ;
            int oldMinY = oldCenterY - oldView.radiusY;
            int oldMaxY = oldCenterY + oldView.radiusY;
            int oldMinZ = oldCenterZ - oldView.radiusXZ;
            int oldMaxZ = oldCenterZ + oldView.radiusXZ;

            for (int x = oldMinX; x <= oldMaxX; x++) {
                for (int y = oldMinY; y <= oldMaxY; y++) {
                    for (int z = oldMinZ; z <= oldMaxZ; z++) {
                        long pos = SectionPosKey.asLong(x, y, z);
                        if (!this.contains(pos)) {
                            removed.accept(pos);
                        }
                    }
                }
            }
        }

        int centerX = SectionPosKey.x(this.center);
        int centerY = SectionPosKey.y(this.center);
        int centerZ = SectionPosKey.z(this.center);
        int minX = centerX - this.radiusXZ;
        int maxX = centerX + this.radiusXZ;
        int minY = centerY - this.radiusY;
        int maxY = centerY + this.radiusY;
        int minZ = centerZ - this.radiusXZ;
        int maxZ = centerZ + this.radiusXZ;

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    long pos = SectionPosKey.asLong(x, y, z);
                    if (oldView == null || !oldView.contains(pos)) {
                        added.accept(pos);
                    }
                }
            }
        }
    }

    public long size() {
        long width = 2L * this.radiusXZ + 1L;
        long height = 2L * this.radiusY + 1L;
        return width * width * height;
    }

    public long getCenter() {
        return this.center;
    }

    public int getRadiusXZ() {
        return this.radiusXZ;
    }

    public int getRadiusY() {
        return this.radiusY;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof SectionTrackingView view)) {
            return false;
        }

        return this.center == view.center
                && this.radiusXZ == view.radiusXZ
                && this.radiusY == view.radiusY;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.center, this.radiusXZ, this.radiusY);
    }

    @Override
    public String toString() {
        return "SectionTrackingView[center=" + this.center
                + ", radiusXZ=" + this.radiusXZ
                + ", radiusY=" + this.radiusY + "]";
    }
}
