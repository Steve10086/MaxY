# P3-A3 Progress Report

## Status

A3 is not complete. This report records the implemented slices: fresh-column metadata and a
fresh-column section session that does not require a loaded `LevelChunk` or `ColumnStore`.

## Implemented

### Fresh column metadata

- `ColumnMetadataStore.computeIfAbsent` generates and caches metadata by column key.
- `SectionRuntime.getColumnMetadata(long)` now derives the `ChunkPos` from the packed
  column key and asks the generator for base heights and surface biomes directly. It no
  longer returns `null` just because the column is not loaded.
- `SectionRuntime.getGenerationColumn(long)` can create a generation context from
  metadata alone. The live `ColumnStore` is optional and is only attached when present.
- `VanillaColumnGenerationContext` supports a metadata-only constructor; `column()` is
  nullable for fresh columns.

The new GameTest `columnMetadataDoesNotRequireLoadedColumn` verifies:

- the fixture column has no `ColumnStore`;
- metadata is still generated;
- generating metadata does not load the column;
- the generation context has no live column and reads generated metadata.

### Generator ownership fix

Feature decoration now uses only cached metadata for columns that are actually loaded.
Unloaded neighbour columns are regenerated with the active session's generator/random
state, so an explicit test generator cannot accidentally receive metadata produced by
the GameTest level's flat generator.

### Fresh-column section session

`VanillaSectionGenerationSession.createFresh(level, chunkPos, sectionY)` creates a synthetic
`ProtoChunk` whose height accessor is exactly the target section's 16 blocks. It does not
allocate or enumerate the configured column height and does not require a loaded
`LevelChunk`/`ColumnStore`.

The new GameTest `freshColumnSectionGeneratesWithoutLoadedChunk` verifies:

- the far chunk has no loaded `LevelChunk` before and after generation;
- NOISE completes and writes non-air terrain into the target section;
- the target facade allocates exactly one section;
- generation does not force-load the source column.

The production scheduler runner now uses this fresh session when a section request has no
loaded `ColumnStore` and no explicit test generator/final-state override. It publishes generated
CARVERS/FEATURES into the bounded generated window without force-loading the column.
`missingColumnGeneratesFreshSectionWithoutLoadingColumn` and
`ensureSectionAccessRequestsFreshGenerationOnceWithoutLoadingColumn` cover the CARVERS and
access-request paths, and both discard their generated window entries in cleanup.

### Single generation trigger accounting

Access-time and active-view generation now enter the same `SectionGenerationDriver` through
`GenerationTrigger.ACCESS` / `GenerationTrigger.ACTIVE_VIEW`. Repeated access before a request
settles is counted as a deduplicated request rather than creating a second task.

`generationTriggerCounts()` exposes access requests, active-view requests and deduplicated
requests. The existing ensureSectionAccess GameTest now verifies the first access creates one
driver request and the second is deduplicated.

### Section rebuild command

`/maxy sections rebuild [<sectionX> <sectionY> <sectionZ>]` rebuilds exactly one section for
in-game validation. Without coordinates it targets the executing player's current section. It
cancels that section's generation request, drops its generated window/lifecycle/store state,
replaces only that section's live chunk slot with an empty section, and requests a fresh FEATURES
run through the normal access/driver path. Neighbouring sections and the rest of the column are not
touched.

Rebuild also invalidates the column feature plan and the target section's deferred-write ledger.
Without those resets the new FEATURES run sees an already-complete column plan and only drains an
empty bucket, leaving the section at noise/carver content or empty. The deferred-write bus scopes
the rebuild to its own column and drops writes aimed at neighbouring sections, so a replay cannot
overwrite adjacent player edits.

The rebuild path deletes the target section's persisted `maxy_sections` entry, not just its
in-memory `SectionData`. A memory-only removal let the next load read the old air snapshot back
from disk, which made the command appear to succeed while the section stayed empty.

`/maxy sections force [<sectionX> <sectionY> <sectionZ>]` likewise defaults to the player's current
section when coordinates are omitted.

These are the intended manual probes for generation-range spillover, repeated-rebuild consistency
and cross-section seams. They are debug commands under permission level 2. The rebuild response
reports the synchronous invalidation cost only; the following FEATURES run is asynchronous.
The GameTest `rebuildSectionInvalidatesOnlyTheTargetSection` covers the runtime path: the target
marker is cleared, the column plan and deferred-write markers are reset, a fresh request is
pending, and a marker in the neighbouring section is preserved.

Final-state reads for CARVERS/FEATURES now consult both the generated window and the authoritative
`SectionStore` sections. A loaded-but-placeholder chunk is no longer treated as final; a
dematerialized section with stored CARVERS-or-later content is.

## In-game lag observation

The 2026-11-16 client log shows rebuild at 12:39:04-12:39:36, then a 63.4 s tick gap at
12:39:49 that coincides with `Saving and pausing game...`. No exception or MaxY generation error
accompanies it. A later screenshot showed `Integrated server @ 3516.3/50.0 ms` while the matching
log had no `Can't keep up` after the rebuild; that is consistent with a paused/unfocused integrated
server showing a stale average. The log does not establish that rebuild itself causes a sustained
TPS collapse; the command now reports its synchronous invalidation cost so the next run can
separate command work from save/light backlog. If low TPS persists while F3+2 TPS is live (not
paused), capture a Spark profile rather than attributing it from the tick-gap message alone.

## Verification

- `gradlew test`: passed.
- `gradlew check`: passed.
- `checkSectionContract`: `new=0 stale=0 tracked=11`.
- GameTest: **138/138 required tests passed** in 5.281 min.
- The generated-window replacement test now asserts a relative window size, so it verifies
  "replacement does not grow the window" without depending on unrelated entries in the shared
  runtime.
- The three previous timing-sensitive tests were fixed by waiting on real server ticks and
  target-section state:
  - `fullChunkPacketDoesNotDropPendingMaterialization`
  - `generatedFeaturesProgressInOrderAndGateReadinessAndNetwork`
  - `generatedSubFeaturesSectionDoesNotEnterLightOrNetworkPath`
- The server still reports thousands of ticks behind during GameTest setup; this is test-harness
  load, not a gameplay performance result.

## Not closed in A3

- Access and active-view are still two entry points, although both are explicit triggers into the
  same driver. The active-view origin has no direct managed-level GameTest yet.
- Stage execution is still synchronous on the server thread.
- Real managed `maxy_tall` acceptance has not been run; the rebuild command is now available for
  the in-game ensemble, but its output has not been exercised here.
