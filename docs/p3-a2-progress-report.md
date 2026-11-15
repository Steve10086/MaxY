# P3-A2 Progress Report

Status: A2 code scope implemented. The only remaining acceptance is the real managed `maxy_tall` in-game ensemble test, which is outside the automated GameTest fixture.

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

### Section-scoped biome sampling

`VanillaFeatureBiomeSampling` was removed. `VanillaSectionFeatureDecoration` now builds the decoration biome set from:

- the 16×16 surface biomes of the 3×3 column neighbourhood, read from `ColumnMetadata` (generated from the session's generator when the runtime cache has no entry);
- one 16×16 biome sample at the target section's Y in the same 3×3 neighbourhood.

This removes the full configured-height biome loop. The test `featureBiomesIncludeSurfaceAndTargetSectionOfThreeByThreeNeighbourhood` now asserts the bounded sample count (4608 = 3×3×16×16×2), not full-column sampling.

## Verification

- `gradlew test`: BUILD SUCCESSFUL; `ColumnFeaturePlanStateTest` covers single-claim, completed, and retry semantics.
- `gradlew check`: BUILD SUCCESSFUL.
- `checkSectionContract`: `new=0 stale=0 tracked=11` (was 12).
- `gradlew runGameTestServer`: **135/135 required tests passed**.
- The removed baseline entry is `VanillaSectionFeatureRegion|min-max-loop`; the remaining `VanillaSectionFeatureRegion|sections-count` hit is the `RoutedSection.getSectionsCount() == 1` facade, not a column loop.

## Remaining A2 work

1. **Real managed `maxy_tall` acceptance remains pending** the in-game ensemble test; GameTest still uses synthetic columns and a non-managed flat fixture.
2. **P3-B feature override** remains fail-closed as recorded by A1.
3. **Behavioral note:** feature biome selection now uses surface metadata plus the target section. Cave/underground feature biomes outside the target section are not part of this column plan; this follows the section-first policy and does not reproduce vanilla's full-column biome union. P3 does not require same-seed vanilla equivalence, but the in-game acceptance should confirm cave feature distribution.

## Vanilla behavior touched

No new mixin, serializer, packet, registry, or vanilla API change in this slice. The behavior change is confined to MaxY's model of final sections and its own feature planning/rollback bookkeeping.
