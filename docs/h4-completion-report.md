# H4 Completion Report

Date: 2026-11-13
Branch: `h0-section-contract`
Base: H3 `1a2ebdf`

## 1. Scope

H4 removes the remaining per-section scans of column tick containers and the block-entity map:

- one column scan of block/fluid ticks, bucketed per section;
- one column scan of block entities, bucketed per section, plus a per-section block-entity index
  for single-section and network paths;
- block-entity network data restricted to loaded sections;
- entity lifecycle kept on the existing `EntitySectionStorage` section index, with no column scan.

## 2. Tick capture

`SectionTicks` now has a `captureColumn(level, chunk, sectionPositions)` API. It performs at most one
scan of `LevelChunkTicks<Block>` and one of `LevelChunkTicks<Fluid>`, removes only the requested
sections, and returns one `CapturedTicks` bucket per section. `SectionTicks.capture(section)` is a
singleton wrapper over the same path.

`SectionRuntime.extractInactiveSections` and `captureMaterializedSectionsForUnload` now collect the
target sections and call the batch API once, then apply the buckets to each `SectionData` through a
`ColumnCaptureBatch`. `captureSectionState` accepts the captured buckets instead of touching the
chunk tick containers per section.

## 3. Block entities

`SectionRuntime` maintains a per-section block-entity position index:

- `LevelChunkMixin` updates it from `setBlockEntity` and `removeBlockEntity`;
- `ChunkAccessAccessor` exposes the live `blockEntities` map when an exact lookup is needed;
- extraction and restoration use the index; the bulk unload path uses one bucketed scan.

`ClientboundLevelChunkPacketDataMixin` redirects the constructor's `LevelChunk.getBlockEntities()`
call to `SectionRuntime.blockEntitiesInLoadedSections`. A packet now carries block entities only for
materialized/loaded sections, not the whole configured column. The client still clears and reapplies
the packet's block entities, so all loaded-section block entities are included on each MaxY packet.

## 4. Network light readiness

`isNetworkLightReady` no longer waits for the global light engine's `maxy$hasPendingWork()`. A
backlog in unrelated columns could otherwise leave a section network update queued for many ticks.

The target-column light invariant is preserved:

- a chunk in `pendingSkyLightChunks` still blocks;
- a full packet now checks every loaded non-empty section for a sky DataLayer via
  `hasMissingSkyLightData`;
- an incremental packet still checks every changed section's sky DataLayer.

Thus a column can send while another column has pending light work, but it cannot send its own
loaded non-empty sections without sky DataLayer. This preserves the d4 light-work gate's target
invariant while removing cross-column starvation.

## 5. Verification

- `gradlew test` - BUILD SUCCESSFUL.
- `gradlew check` - BUILD SUCCESSFUL; `checkSectionContract` is `new=0 stale=0 tracked=16`.
- `gradlew runGameTestServer` - **130/130 required tests passed** in 2.995 min.
- The existing chest round-trip test now also asserts that
  `blockEntitiesInLoadedSections` exposes the chest only while its section is materialized.

Static baseline reductions:

- `SectionTicks|all-scheduled-ticks`: 2 -> 0;
- `SectionRuntime|all-block-entities`: 3 -> 1;
- total tracked entries: 17 -> 16.

## 6. Vanilla API / mechanism changes

1. **`LevelChunk.setBlockEntity` / `removeBlockEntity` are observed.** MaxY maintains a side index;
   the vanilla block entity map behavior is unchanged.
2. **`ClientboundLevelChunkPacketData` block-entity construction is changed for MaxY-managed
   chunks.** The constructor sees only loaded-section block entities instead of the whole column.
3. **Section network readiness no longer depends on global light-engine backlog.** It still waits
   for the owning column's pending sky-light state, all loaded non-empty sections on a full packet,
   and changed-section DataLayers on an incremental packet.
4. **Tick capture changes only the iteration strategy.** Tick NBT format, schedule/restore order and
   `SectionData` representation are unchanged.
5. No registry, block, item, serializer, or public mod API was changed.

## 7. Remaining debt

- A single-section dematerialization still performs one tick-container scan for that section. The
  multi-section paths are bucketed, but a per-section tick index would be needed to make the
  single-section path O(section ticks) without touching the container.
- The block-entity packet includes all loaded sections' block entities, not only the changed ones;
  this keeps the client's clear-and-apply behavior consistent but is O(loaded block entities).
- The client `LevelChunk.replaceWithPacketData` still calls vanilla `initializeLightSources`; this
  is the H3 client compatibility note and is not a MaxY server section scan.
