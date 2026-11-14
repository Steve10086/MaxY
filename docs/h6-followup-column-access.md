# H6 Follow-up: Column Access Review

Date: 2026-11-14
Base: H6 `1a8d776`
Scope: post-H6 review of the remaining column-level access baseline

## 1. Sparse generated-section cleanup

`discardPartialGeneratedSections` no longer iterates `minSection..maxSection`.

- Added `VanillaSectionGeneratedWindow.discardColumnBefore(ChunkPos, SectionStatus)`.
- It walks the generated window (bounded, sparse) and only removes entries of the target
  column whose status is before `FEATURES`.
- `SectionRuntime.discardPartialGeneratedSections` now delegates to that method.

The existing `cancelGeneratedColumn` test is still useful: it covers cancellation,
pin release and partial generated-window cleanup. The test now exercises a sparse cleanup
instead of a full-height loop. It was not deleted.

Static baseline: the `SectionRuntime|min-max-loop` entry is gone; tracked count 16 -> 15.

## 2. Block-entity map

No code change was needed.

Vanilla `LevelChunk.getBlockEntities()` returns the live `ChunkAccess.blockEntities` map
field directly; it does not scan sections. With the H2 serializer, column `block_entities`
is not loaded from vanilla NBT, and `SectionRuntime` restores block entities only when the
owning section is materialized. The map therefore contains loaded block entities, not one
entry per configured section.

`captureBlockEntitiesColumn` iterates that loaded map once and buckets the target sections.
This is a loaded-BE scan, not an O(height) column scan. The `all-block-entities` baseline
entry is a conservative pattern hit, not evidence of a full-height loop.

## 3. Sparse sky-light propagation: attempted, then reverted

Removing the `propagateLightSources(chunk.getPos())` call and replacing it with
`maxy$enableSection` for materialized sections was tested. It is not safe as a direct
replacement:

- `fullChunkPacketDoesNotDropPendingMaterialization` failed with
  `pendingSkyLight=true` and the network packet still gated;
- `generatedFeaturesProgressInOrderAndGateReadinessAndNetwork` exposed the same
  pending-light/network coupling;
- the light engine needs a column-level fill to establish DataLayers before the target
  column can become network-ready.

The attempt was reverted. `SectionRuntime` still calls `propagateLightSources` when a
loaded refresh is requested. The correct next implementation is a dedicated sparse
`SkyLightEngine` fill that:

- iterates only the materialized section positions;
- writes/fills only those DataLayers;
- preserves the neighbor source-edge propagation;
- keeps the existing per-column `checkBlock` path.

Simply deleting the full call is rejected: it leaves `pendingSkyLightChunks` set and blocks
network delivery.

## 4. Why the remaining baseline entries exist

The scanner is a shrink-only pattern allowlist, not a list of confirmed full-height loops.
It intentionally counts conservative textual patterns. Current 12 entries fall into:

| Category | Entries |
|---|---|
| Actual remaining column-level work | P3 generation window/reader; `captureBlockEntitiesColumn` loaded-BE scan; `propagateLightSources` column light init |
| Bounds / metrics / formula | `SectionRuntime` `sections-count` (view radius, load proof, forced-view clamp, index bound); `SectionNetwork` changed-index bound; `ColumnStore` / `ColumnFacade` count accessors |
| Method-name / facade hits | `snapshotLoadedSections` (now backed by `ColumnSectionIndex`); `SectionSkyLightSources` section-index bounds |
| Vanilla compatibility | dense sections-array redirects in `ServerLevelMixin` |

These are kept in the baseline so the allowlist can only shrink. They should not be read as
"12 live O(height) loops".

## 5. Verification

- `gradlew test`: BUILD SUCCESSFUL.
- `gradlew runGameTestServer`: **132/132 required tests passed**.
- `checkSectionContract`: `new=0 stale=0 tracked=12`.
- Test hygiene: the generated-lifecycle test no longer asserts through the process-global
  `SectionNetworkProbe`, whose captures are reset by other tests. Network queue/readiness is
  still covered by `SectionNetworkQueueGameTests`; no production behavior changed.
- No `docs/design.md`, README, serializer or registry change in this follow-up.
- Vanilla behavior changes in this follow-up are limited to the guard and the two section-array
  adapters described in section 8:
  `ChunkAccess.getSections()` rejection for managed columns,
  `ThreadedLevelLightEngine.initializeLight` loaded-section iteration, and
  `ClientboundChunksBiomesPacket` loaded-section biome extraction.

## 6. Manual sparse-section test command

`/maxy sections force <sectionX> <sectionY> <sectionZ>` creates a temporary
`SectionRuntime` view for exactly one section. It does not use vanilla forced chunks, which
would load the whole column.

```text
/maxy sections force <sectionX> <sectionY> <sectionZ>
/maxy sections unforce <sectionX> <sectionY> <sectionZ>
```

For a gap test, force Y=0 and Y=4 in the same column and leave Y=1..3 unloaded.
`/maxy sections status` and `/maxy sections dump` show the active sections. The view lasts
until `unforce` or server restart.

The command is a debug/test utility only; it does not change vanilla APIs or section
storage behavior.

## 7. Remaining work

1. Implement the sparse `SkyLightEngine` fill described in section 3; only then remove the
   `propagateLightSources` baseline entry.
2. P3 generation full-column reads remain for the next P3 task.
3. `captureBlockEntitiesColumn` can stay as a single loaded-BE scan; no height loop to fix.
4. The runtime guard below covers server-managed columns. The vanilla client still runs
   `ClientPacketListener.enableChunkLight` and `RenderChunk` over the client's dense section
   array; those are client compatibility paths, not server `SectionRuntime` paths.

## 8. Runtime column-access guard

The static scanner cannot prove that no indirect or helper-mediated full-column access occurs.
A runtime barrier was added to the dense array entry point:

- `ColumnAccessGuard` is called from `ChunkAccessMixin` on `ChunkAccess.getSections()`.
- It applies to `LevelChunk` instances owned by a `ServerLevel` with an active
  `SectionRuntime`.
- `@VanillaCompat` is a static scanner marker only; it does **not** grant runtime dense-array
  access. An annotated adapter that calls `getSections()` is rejected like any other caller.
- Remaining vanilla construction paths are explicitly named, not silently allowed:
  `LevelChunk.<init>` (one-time copy from the source chunk) and
  `ImposterProtoChunk.getSections` (P3 generation facade).
- A rejected call throws `SectionContractViolationException.fullColumnAccess(...)` with the
  operation and caller. It never returns an empty array or falls back to the store.

Vanilla paths that still needed a section array were converted to a materialized-only view:

- `ThreadedLevelLightEngine.initializeLight` now uses the materialized section array, its
  count, and the matching section-Y mapping from `SectionRuntime`.
- `ClientboundChunksBiomesPacket` serializes biomes from materialized sections only.
- Existing H2/H3/H4 adapters remain in place for column NBT, chunk packets, and random ticks.

Internal generation code no longer calls `getSections()`: the column reader uses
`getSection(index)`, and target-section installation writes a single slot through the chunk
accessor.

`getSectionsArrayAccessIsRejectedForManagedColumn` replaces the old test that asserted a
vanilla-sized array was returned. The test now verifies that single-section access still works
and the full-array entry point throws.

### Guard limits

- `ChunkAccess.getSectionsCount()` is not blocked by the runtime guard; a caller that combines
  a count with repeated `getSection(index)` can still construct a loop. The static scanner
  covers the known source shapes, and the remaining code uses count only for bounds/formulas.
- `ChunkAccessAccessor.maxy$getSectionsArray()` remains an internal field accessor for
  single-index reads/writes. It is not a vanilla entry point and is not a substitute for
  `getSections()`.
- The client is outside this guard, as noted in section 7.

## 9. Closing blind spots

These two are deliberately recorded as known blind spots, not as accepted design:

1. **`@VanillaCompat` still skips the whole file in the static scanner.**  
   The annotation is an external-adapter marker, and the scanner is intentionally file-based.
   The runtime guard now covers a direct `ChunkAccess.getSections()` call, so an annotated
   adapter cannot use the annotation as a runtime permission. The maintenance cost is that the
   runtime guard must stay active as long as the file-level static exception exists. Any new
   dense pattern inside an annotated file must be treated as a runtime-guard responsibility, not
   as a scanner pass.

2. **`ChunkAccessAccessor.maxy$getSectionsArray()` bypasses the guard.**  
   This accessor exists for single-slot reads/writes during materialization and generation
   installation. It is not a scanning API. Future development must not use it to obtain the
   array for iteration, copying, masking, or any full-column operation. Any such use is a
   contract violation even though neither the static scanner nor the `ChunkAccess.getSections()`
   guard would catch it.

The `getSectionsCount()` + repeated `getSection(index)` combination remains a third, smaller
gap covered by the static scanner rather than the runtime guard.

## 10. Branch closure

Status at branch close:

- H0-H6 are complete on `h0-section-contract`.
- Runtime column guard: `273592f`.
- Tightened `@VanillaCompat` runtime semantics: `311c8d6`.
- Final gate: `gradlew test`, `gradlew check`, `132/132` GameTests.
- Static baseline: `new=0 stale=0 tracked=12`.
- P3 generation is still the frozen WIP base; it is not claimed complete by this branch.
- Client dense-array rendering/light initialization remains outside the server-side guard.
