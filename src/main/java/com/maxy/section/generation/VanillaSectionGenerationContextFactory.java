package com.maxy.section.generation;

import java.util.Objects;

import com.maxy.section.SectionAccess;

public final class VanillaSectionGenerationContextFactory implements SectionGenerationContextFactory {
    private final VanillaSectionGenerationSession session;

    public VanillaSectionGenerationContextFactory(VanillaSectionGenerationSession session) {
        this.session = Objects.requireNonNull(session, "session");
    }

    @Override
    public SectionGenerationContext create(SectionStep step, long sectionPos, SectionAccess access) {
        if (sectionPos != this.session.sectionPos()) {
            throw new IllegalArgumentException(
                    "Session targets section " + this.session.sectionPos() + " but context requested " + sectionPos);
        }
        return new VanillaSectionGenerationContext(this.session, step);
    }
}
