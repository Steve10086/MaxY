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
It intentionally counts conservative textual patterns. Current 15 entries fall into:

| Category | Entries |
|---|---|
| Actual remaining column-level work | P3 generation window/reader; `captureBlockEntitiesColumn` loaded-BE scan; `propagateLightSources` column light init |
| Bounds / metrics / formula | `SectionRuntime` `sections-count` (view radius, load proof, forced-view clamp, index bound); `SectionNetwork` changed-index bound; `ColumnStore` / `ColumnFacade` count accessors |
| Method-name / facade hits | `snapshotLoadedSections` (now backed by `ColumnSectionIndex`); `SectionSkyLightSources` section-index bounds |
| Vanilla compatibility | dense sections-array redirects in `ServerLevelMixin` and `ThreadedLevelLightEngineMixin` |

These are kept in the baseline so the allowlist can only shrink. They should not be read as
"15 live O(height) loops".

## 5. Verification

- `gradlew test`: BUILD SUCCESSFUL.
- `gradlew runGameTestServer`: **132/132 required tests passed**.
- `checkSectionContract`: `new=0 stale=0 tracked=15`.
- Test hygiene: the generated-lifecycle test no longer asserts through the process-global
  `SectionNetworkProbe`, whose captures are reset by other tests. Network queue/readiness is
  still covered by `SectionNetworkQueueGameTests`; no production behavior changed.
- No `docs/design.md`, README, serializer, packet or registry change in this follow-up.
- No vanilla API/mechanism change.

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
