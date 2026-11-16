# P3-A3 Progress Report

## Status

A3 is not complete. This report records the implemented slices: fresh-column metadata and a
fresh-column section session that does not require a loaded `LevelChunk` or `ColumnStore`.

Column metadata is now created and persisted by the column lifecycle, not by section stages. See
[`p3-column-metadata-lifecycle.md`](p3-column-metadata-lifecycle.md) for the authority, persistence
and fail-closed rules.

## Implemented

### Fresh column metadata

Column metadata is now column data with a single owner:

- `ColumnMetadata` is an immutable 16x16 heightmap/biome snapshot. It holds no level, generator
  or random state.
- `SectionRuntime.initializeColumnMetadata(long)` creates and persists metadata at the column
  generation boundary; `ChunkStatusTasksMixin` calls it before vanilla column block generation is
  cancelled.
- `ColumnMetadataStorage` writes `maxy_columns/<dimension>/<x>/<z>.nbt`. `onChunkLoad` only reads
  that record. A managed chunk without it fails closed; section stages never recreate it.
- `ColumnMetadataStore` is only the in-memory column-lifetime view. Unload drops the memory entry,
  not the file.
- `getColumnMetadata(long)` never generates metadata. It loads an existing record or throws
  `ColumnMetadataUnavailableException`.
- `VanillaSectionColumnReader` no longer owns a generator/random state; height reads resolve
  through `ColumnGenerationContext` and persisted neighbour metadata.

The new GameTest `columnMetadataDoesNotRequireLoadedColumn` verifies that column initialization
does not require a `ColumnStore`, and `columnMetadataIsPersistedAndReloaded` verifies the persisted
heightmap/biome record and the fail-closed missing-metadata path.

### Generator ownership fix

Feature decoration resolves neighbour column metadata through
`ColumnGenerationContext.height`: the target column uses its persisted snapshot and a neighbour
must have its own snapshot. Production never regenerates a neighbour from a section stage.
GameTest's non-managed explicit-generator fixtures are the only path that builds in-memory
metadata from their test generator.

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

## Idle lag root cause: sky-light retry loop

The F3+2 graph in the 2026-11-16 client screenshot shows a real server-tick problem independent of
rebuild: 586 ms average, 7538 ms maximum, with long idle gaps while the player stood still. This is
not explained by the rebuild command's 0-1 ms synchronous cost and must not be attributed to the
operator pausing the game.

The runtime had a self-sustaining sky-light retry loop:

- `ThreadedLevelLightEngine.maxy$enableSection` only enabled the **BLOCK** light storage, while
  `hasMissingSkyLightData` checks the **SKY** layer.
- When a loaded, non-air section had no SKY `DataLayer`, `flushSkyLightChunk` re-added the chunk to
  `pendingSkyLightChunks` and requested `markAllColumnsDirty` + `propagateLightSources` again on the
  next tick.
- Each retry therefore performed 256 column `checkBlock` calls and a full-column propagation, then
  found the same missing SKY layer and repeated the work forever. No player action was required.

The fix:

- section light enable/disable now applies to both BLOCK and SKY storages;
- missing sky sections are re-enabled individually instead of marking every column dirty;
- retry is bounded by a 20-tick cooldown and no longer requests full propagation on every retry;
- full propagation only runs for an explicit `consumeFullPropagationRequest`, never from the
  per-tick self-report.

This is a correctness fix, not a benchmark workaround: the same loop could also permanently block
network light readiness and keep the column in `pendingSkyLightChunks`.

### Out-of-column generation dependency loop

A second, larger cause was reproduced while sampling server ticks in the real `maxy_tall` world at
`393.214/-34.115/-190.211`. The player was at the bottom of the dimension, and section generation
planned a FEATURES write-neighbour at `sectionY=-5` for a column whose `minSection` is `-4`.

The production runner rejected that dependency by throwing:

```text
Section (25, -5, -13) is outside column [25, -13]
```

The scheduler treated it as a failed task, retried it, and logged a full stack trace on every
attempt. Because the player was standing still, the active view did not cancel those tasks; moving
cancels/replaces enough of them to make the load lower, which matches the observed "idle is worse
than moving" behavior. This was not a rebuild-command cost.

The fix treats a section outside its loaded column as an empty, completed dependency instead of a
failure. It no longer logs, throws, or retries that dependency.

Server-tick percentile samples from the same scene with the 100-tick window:

| Sample | p50 | p90 | p95 | p99 | max |
|---|---:|---:|---:|---:|---:|
| Before fix (startup window) | 28.474 ms | 61.762 ms | 163.714 ms | 1078.686 ms | 1349.696 ms |
| After fix (next window) | 25.808 ms | 51.989 ms | 55.802 ms | 79.226 ms | 82.702 ms |

The before window contains the repeated exception/stack-trace path; the after window has no
out-of-column failure. The benchmark also exposed a separate structural cost that is not yet
closed: at view distance 32 the section view still creates sparse holders/tickets for every section
in the 3D view (`active=847`, `holders=27380`, `ticketPositions=27380`), which is the main remaining
p50 cost. That is a section-view ticket-sparsity issue, not the exception loop above.

### Full-column surface fallback stall

A high-altitude all-air run (teleport `393.214/900/-190.211`) still stalled. `jcmd Thread.print`
caught the server thread inside:

```text
SurfaceSystem.buildSurface
  -> VanillaSectionTargetChunkAccess.getBlockState
  -> VanillaSectionColumnReader.getBlockState
  -> VanillaSectionColumnReader.column
  -> NoiseBasedChunkGenerator.getBaseColumn
  -> NoiseChunk.<init>
```

`getBlockState` fell back to `generator.getBaseColumn(x, z, chunk, randomState)` whenever a block
outside the target section had no final-state or populated-neighbour source. `SurfaceSystem` reads
many outside-target blocks per section, and each read built a **full-height NoiseColumn** for that
column. In an all-air area every such read takes the fallback, so one section surface pass creates
hundreds of full-column noise structures; the scheduler runs several sections per tick, which
produces the multi-second stall and the single `Can't keep up` with no further log because the
server thread never returns to the tick loop.

The fix removes the full-column fallback from `VanillaSectionColumnReader`: outside the target
section it uses only final state or an already populated neighbour section, otherwise returns air
and increments the fallback counter. No `getBaseColumn` is called from section generation.

After the fix, the same high-altitude static scene measured:

| Window | p50 | p90 | p95 | p99 | max |
|---|---:|---:|---:|---:|---:|
| Before fix (startup) | 12.814 ms | 50.968 ms | 61.020 ms | 132.614 ms | 146.287 ms |
| Before fix (next) | 6.956 ms | 15.440 ms | 17.767 ms | 27.207 ms | 31.212 ms |
| After fix (startup) | 4.502 ms | 21.515 ms | 38.014 ms | 171.621 ms | 256.401 ms |
| After fix (next) | 7.121 ms | 13.700 ms | 18.261 ms | 28.935 ms | 30.796 ms |

The thread-dump stall did not recur in the first 200 ticks after the fix; `p50` is in the
single-digit millisecond range. A later scenario-transition window still showed a separate
multi-second spike, so this table is not a claim that every H3b transition is clean. The remaining
`holders=30118/ticketPositions=30118` figure is the view-ticket sparsity debt, not this fallback.

### F3-equivalent full-tick probe

The earlier `serverTick` percentiles measured only `ServerTickEvent.Pre -> Post`. If the server
thread is blocked inside a tick, that Post event never fires, so the blocking tick is absent from
the sample. This is why those windows did not match the F3+2 graph.

Vanilla's F3+2 chart uses `MinecraftServer.logFullTickTime` and logs `now - lastTickNanos`, which
includes the tick body and the wait/stall after it. `MinecraftServerTickIntervalMixin` now samples
the same point and logs it separately as `[MaxYBenchmark] fullTick`. The probe is diagnostic only.

High-altitude all-air run after the lazy-metadata/cached-surface changes:

| Window | p50 | p90 | p95 | p99 | p99.9 | max |
|---|---:|---:|---:|---:|---:|---:|
| static startup | 43.928 ms | 60.063 ms | 210.047 ms | 626.681 ms | 1167.841 ms | 1167.841 ms |
| static steady | 50.058 ms | 51.184 ms | 57.953 ms | 65.518 ms | 100.463 ms | 100.463 ms |
| static transition | 50.059 ms | 50.621 ms | 51.070 ms | 51.079 ms | 3452.299 ms | 3452.299 ms |

The steady static window is clean; the transition still contains a single 3.4 s full-tick interval.
`jcmd Thread.print` caught that remaining interval in
`SurfaceSystem.buildSurface -> VanillaSectionTargetChunkAccess.getHeight -> getBaseHeight`, i.e.
surface height lookup still performs a full-column noise scan for each of the 16x16 block columns.
The next structural fix is to make surface height a bounded/cached section operation or move that
work off the server thread; the full-tick probe must stay in the gate so this cannot be hidden by
Post-only percentiles again.

`ColumnMetadata.generate` is now lazy: it allocates the 16x16 storage but does not run
`getBaseHeight` for every cell at session creation. Surface heights/biomes are computed on first
request and cached. Feature decoration no longer eagerly unions a 3x3 surface-biome grid; it samples
the target section Y-band, which removes the per-column metadata height scan from the feature path.

## Verification

- `gradlew test`: passed.
- `gradlew check`: passed.
- `checkSectionContract`: `new=0 stale=0 tracked=11`.
- GameTest: **138/138 required tests passed** in 5.900 min.
- Sky-light idle fix ran in the same gate: both layers are enabled, and missing sky sections no
  longer trigger a per-tick full propagation loop.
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
