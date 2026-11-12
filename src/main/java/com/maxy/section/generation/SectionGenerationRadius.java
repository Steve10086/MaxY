package com.maxy.section.generation;

public record SectionGenerationRadius(int horizontal, int vertical) {
    public static final SectionGenerationRadius NONE = new SectionGenerationRadius(0, 0);

    public SectionGenerationRadius {
        if (horizontal < 0 || vertical < 0) {
            throw new IllegalArgumentException("Section generation radii must be non-negative");
        }
    }

    public int horizontalSpan() {
        return this.horizontal * 2 + 1;
    }

    public int verticalSpan() {
        return this.vertical * 2 + 1;
    }

    public int volume() {
        return this.horizontalSpan() * this.verticalSpan() * this.horizontalSpan();
    }
}
