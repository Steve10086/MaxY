# P3-A2 Progress Report

Status: A2 feature-scope slice implemented. The remaining A2 work is the full-height biome sampling path and real managed-dimension acceptance.

## What changed

### Explicit final-section semantics

`VanillaSectionFinalStateSource.LoadedColumns.hasFinalSection` no longer treats any section inside a loaded `LevelChunk` as final. A section is final only when `SectionRuntime.hasGeneratedSection(..., CARVERS)` reports it as generated. A loaded empty placeholder therefore cannot satisfy a feature dependency; the read defers instead of silently returning air.

`hasFinalColumn` is retained for column-level compatibility, but it is no longer used by a full-column FEATURES preflight.

### Removed full-column FEATURES preflight

`VanillaSectionFeatureRegion.preflight()` was removed. The feature stage now relies on the existing strict read path: if placement reads an unavailable final block, it throws `VanillaSectionFeatureDependencyException`, the placement snapshot is rolled back, and the section defers. There is no `minSection..maxSection` loop and no 3x3-column preflight scan.

### Column-level feature plan

Added `ColumnFeaturePlanState` and attached it to `ColumnGenerationContext`:

- exactly one section claims the column feature plan;
- that section runs `VanillaSectionFeatureDecoration` once with a full-column vertical write range;
- the target section receives its writes immediately;
- every other touched section receives its writes through the existing deferred-write bus;
- later sections do not replay the feature algorithm; they drain their own bucket and commit;
- a failed/deferred plan releases its claim so a later section can retry.

The shared `ColumnGenerationContext` from `SectionRuntime` is the plan carrier, so a column's sections share the state.

### Structure placement scope

`VanillaSectionFeatureRegion.targetSectionBox()` now covers the column's build height for the planning region. Structure placement is performed once by the plan owner and routed by owning section, instead of being repeated per section.

### Block-entity snapshot scope

`PlacementSnapshot` no longer calls `getBlockEntitiesPos()` over the whole column. The region records the original block entity only at positions it actually writes to, and rollback restores/removes exactly those captured positions. The 16³ target-state snapshot is unchanged.

## Verification

- `gradlew test`: BUILD SUCCESSFUL; new `ColumnFeaturePlanStateTest` covers single-claim, completed, and retry semantics.
- `gradlew check`: BUILD SUCCESSFUL.
- `checkSectionContract`: `new=0 stale=0 tracked=11` (was 12).
- `gradlew runGameTestServer`: **135/135 required tests passed**.
- The removed baseline entry is `VanillaSectionFeatureRegion|min-max-loop`; the remaining `VanillaSectionFeatureRegion|sections-count` hit is the `RoutedSection.getSectionsCount() == 1` facade, not a column loop.

## Remaining A2 work

1. **Biome sampling still uses the full column Y range.** `VanillaSectionFeatureDecoration.sampleDecorationBiomes` walks the 3x3 columns and all configured sections through `VanillaFeatureBiomeSampling`. It is cached per column, but it is still a 3D column read. A2 should replace it with 2D surface metadata plus actual feature-section biome reads, with an explicit defer/fallback policy if the exact biome set cannot be derived.
2. **Unavailable final state now defers more often.** This is the correct behavior for section-first generation, but tests that relied on loaded LevelChunk placeholders being “final” must use an explicit final-state source; the production failure mode is visible instead of masked.
3. **Real managed `maxy_tall` acceptance remains pending** the in-game ensemble test; GameTest still uses synthetic columns and a non-managed flat fixture.
4. **P3-B feature override** remains fail-closed as recorded by A1.

## Vanilla behavior touched

No new mixin, serializer, packet, registry, or vanilla API change in this slice. The behavior change is confined to MaxY's model of final sections and its own feature planning/rollback bookkeeping.
