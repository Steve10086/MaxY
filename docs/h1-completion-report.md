# H1 Completion Report

Date: 2026-11-12
Branch: `h0-section-contract` (H1 commits on top of H0)
Base: H0 commit `837a03b`

## 1. Scope

H1 is the first runtime refactor after the H0 contract gate. It removes the configured-height
loops from the section lifecycle and replaces them with per-chunk indexes:

- `SectionMap` holder index by chunk;
- `SectionDistanceManager` ticket index by chunk;
- `SectionRuntime` lifecycle, materialization sweep, and loaded-section snapshot driven by those
  indexes and `SectionStore.getByChunk`;
- generated-feature section tracking by chunk.

It does not change the vanilla serializer, packet format, light model, or tick/block-entity
capture yet. Those remain visible in the baseline.

## 2. Behavior-preserving changes

### 2.1 SectionMap

- Added `holdersByChunk`; updated on create, `remove`, and `processUnloads`.
- Added `getByChunk(long chunkKey)` and `chunkSize(long chunkKey)`.
- `getByChunk` returns an immutable snapshot sorted by section Y, so `onChunkLoad` keeps the
  previous bottom-to-top order.
- `getAllSections()` and the holder table remain the authority; the index is derived and updated
  on every mutation.

### 2.2 SectionDistanceManager

- Added `ticketPositionsByChunk`; maintained by `addTicket`, both `removeTicket` overloads,
  `removeAllTickets`, `purgeExpiredTickets`, and the new `removeTicketsForChunk`.
- Added `removeTicketsForChunk(chunkKey, type)`, which removes only the requested ticket type
  from one column.
- `releaseColumnLifecycle` now removes ACCESS tickets through this index. This preserves the old
  behavior for tickets whose holder was already gone, without walking the configured height.

### 2.3 SectionRuntime

- `onChunkLoad`: iterates `sectionMap.getByChunk(chunkKey)` instead of
  `chunk.getMinSection()..getMaxSection()`.
- `releaseColumnLifecycle`: clears holder futures for the chunk and removes ACCESS tickets by
  chunk index.
- `discardGeneratedFeatureSections`: removes from a per-chunk set instead of scanning Y.
- `captureMaterializedSectionsForUnload`: iterates `store.getByChunk(chunkKey)` and captures only
  entries that are actually materialized.
- `snapshotLoadedSections`: builds the bitset from `store.getByChunk(chunkKey)` instead of
  allocating/iterating `chunk.getSectionsCount()`.
- Generated-feature sections are now registered through `markGeneratedFeatureSection`, which
  maintains the per-chunk index.

`extractInactiveSections` is intentionally **not** converted in H1. A data-driven version (holders
by chunk + `store.getByChunk`) passed unit tests but failed the required GameTest
`networkFlushDoesNotRunWithPendingSkyLightChunks`: the old full sweep also resets/dematerializes
sections that have no store entry yet, and removing that changed the sky-light/network readiness
ordering for freshly loaded columns. The old method is retained until a per-column "all present
sections" index or equivalent lifecycle reset exists. This keeps one full column sweep in the
baseline and is recorded as H1 debt, not silently accepted.

No column fallback was added. Missing data still follows the existing `NO_COLUMN`/defer paths; an
H0 `SectionView` access to an unloaded section fails closed.

## 3. Contract baseline

Baseline after H1:

| metric | H0 | H1 |
|---|---:|---:|
| keys | 22 | 22 |
| occurrences | 48 | 43 |
| `SectionRuntime` `min-max-loop` | 5 | 2 |
| `SectionRuntime` `sections-count` | 6 | 5 |
| `SectionRuntime` `snapshot-loaded-sections` | 3 | 3 (name remains; body no longer scans H) |

The two remaining `min-max-loop` entries are `extractInactiveSections` (kept for the GameTest
behavior described above) and `discardPartialGeneratedSections` (no production caller; gametest
only). The remaining `sections-count` uses are the retained `extractInactiveSections`, window-clamp
math, `sectionIndex` bounds, and diagnostics, not new column iteration. They remain in the
baseline until each is classified or removed.

The static gate passes with `new=0 stale=0`.

## 4. Vanilla API / mechanism changes

**None.** H1 changes only mod-local classes (`SectionMap`, `SectionDistanceManager`,
`SectionRuntime`). It adds no mixin, access transformer, packet, serializer, or vanilla call-site
change.

## 5. Verification

- `gradlew test` - full unit suite passes.
- `gradlew test --tests "com.maxy.section.SectionMapTest" --tests "com.maxy.section.SectionDistanceManagerTest" --tests "com.maxy.section.contract.*"` - passes.
- `gradlew checkSectionContract` - `new=0 stale=0 tracked=22`.
- `gradlew runGameTestServer` - 129/129 required tests pass on the final H1 state.

## 6. GameTest result

Final H1 state: **129/129 required GameTests passed** (2m 05s run).

During H1, the data-driven `extractInactiveSections` variant was tested first and produced a
consistent failure in `networkFlushDoesNotRunWithPendingSkyLightChunks` (required test). The same
test passes at the H0 baseline and passes again after restoring the full sweep, so the change was
reverted and recorded as H1 debt.

## 7. Remaining H1-adjacent debt

- `extractInactiveSections` still performs the full column sweep; replacing it needs an
  all-present section index or an equivalent lifecycle reset that preserves the network/sky-light
  ordering covered by `networkFlushDoesNotRunWithPendingSkyLightChunks`.
- `SectionTicks.capture` and `extractBlockEntities` still scan whole-column tick/block-entity
  containers once per section.
- `SectionSkyLightSources.fillFrom`/`recomputeColumn` still walk configured Y ranges and
  `flushSkyLightChunk` still calls whole-chunk `propagateLightSources`.
- Packet dense mask/snapshot/full serialization remains.
- Vanilla `ChunkSerializer` still reads/writes all sections.
- Generation `VanillaSectionColumnReader.getSections()` fallback read remains in the frozen P3
  code.
