# H2 Completion Report

Date: 2026-11-13
Branch: `h0-section-contract`
Base: H1 `b0a7b40`

## 1. Scope

H2 makes the vanilla column file column-metadata-only and moves all section payload ownership to
`SectionStore`.

For `LEVELCHUNK` read/write, `ChunkSerializerMixin` suppresses:

- section block states / biomes (`sections`);
- block entities (`block_entities`);
- block/fluid ticks (`block_ticks`, `fluid_ticks`);
- post-processing (`PostProcessing`);
- section light and the `isLightOn` flag.

`PROTOCHUNK` read/write is intentionally left on the vanilla path.

## 2. Implementation

### 2.1 Write path

`ChunkSerializerMixin` wraps `ChunkSerializer.write` for `LEVELCHUNK`:

- sets a thread-local suppression flag for the duration of the vanilla call;
- redirects `getSections()` to an empty array (no block/biome encoding);
- redirects `getBlockEntitiesPos()` to an empty set;
- redirects `getPostProcessing()` to an empty array;
- redirects `saveTicks` to a no-op;
- redirects the light-section range to `0..0`;
- after the vanilla call, removes any residual section-owned tags.

Column metadata still comes from the vanilla write: status, position, inhabited time, heightmaps,
structures, attachments, blending/upgrade data, etc.

### 2.2 Read path

For `LEVELCHUNK`, `read` removes the section-owned tags before calling vanilla. Vanilla then
constructs an empty dense section array (via `ChunkAccess.replaceMissingSections`), no block
entities, no ticks, no post-processing and no section light. `SectionRuntime` materializes section
payloads from `SectionStore` on demand.

### 2.3 Compatibility boundary

The mixin is annotated `@VanillaCompat`, so the H0 static scanner treats it as an external
compatibility adapter rather than internal logic.

## 3. Verification

- `gradlew check` - BUILDS SUCCESSFUL; static gate `new=0 stale=0 tracked=22`.
- `gradlew test` - full unit suite passes.
- `gradlew runGameTestServer` - **130/130 required tests passed** (1m 50s), including the new
  `columnSerializerWritesOnlyColumnMetadata`.
- The new GameTest asserts that a written `LEVELCHUNK` tag has no `sections`, `block_entities`,
  `block_ticks`, `fluid_ticks`, `PostProcessing` or `isLightOn`, while `Heightmaps`, `structures`
  and `Status` remain.

## 4. Vanilla API / mechanism changes

This is the required report of vanilla changes:

1. **`ChunkSerializer.write` behavior is changed for `LEVELCHUNK`**: section, block-entity, tick,
   post-processing and light data are no longer serialized in the vanilla column file. Column
   metadata is unchanged.
2. **`ChunkSerializer.read` behavior is changed for `LEVELCHUNK`**: section-owned tags are stripped
   before vanilla reads them, so the resulting `LevelChunk` starts with empty sections and no
   section ticks/block entities/light. Section payload is restored from `SectionStore`.
3. **`ChunkDataEvent.Load` observes the stripped tag.** Mods that expect vanilla section NBT in
   the chunk-data event will not see it; section data is available through MaxY's store.
4. **`isLightOn` is no longer persisted for `LEVELCHUNK`.** On load, vanilla starts with light
   uncorrected and section light is rebuilt through the existing section light lifecycle.
5. **`PROTOCHUNK` serialization is not changed.** The suppression flag is only set for
   `LEVELCHUNK`, and the read strip is conditional on the tag's chunk type.

There is no old-save compatibility layer: existing section arrays in vanilla column files are
ignored on load. The column metadata (heightmaps, structures, status, attachments) still loads.

## 5. H1 leftover status

The H1 `extractInactiveSections` full sweep remains in place. H2 attempted to close it again with
the data-driven version, but the required GameTest set failed:

- `networkFlushDoesNotRunWithPendingSkyLightChunks` - GameTest-generated sections have no
  store/holder entry, and the old sweep is also what queues their full-chunk network updates;
- `chunkReloadKeepsEnclosedCaveDark` - the full sweep also resets per-section light/network state
  on manual column reload.

The column-level light reset experiment fixed the cave test but the network test still failed, so
it was reverted. Closing this item requires a `ColumnSectionIndex` that records generated,
materialized and stored section positions, plus the H3 network/light changes. It is not a
serializer-only change, and H2 does not claim it as complete.

## 6. Remaining H2-adjacent debt

- Vanilla `ChunkSerializer.read` still allocates the dense `LevelChunkSection[sectionsCount]`
  array and `ShortList[sectionsCount]`; this is the vanilla `ChunkAccess` compatibility contract.
- Save ordering is still "column first, section store second" via `ChunkMapMixin`; there is no
  atomic transaction between the two stores.
- H1 `extractInactiveSections`, tick/block-entity capture, sky-light Y-range loops, and packet dense
  mask remain in the baseline.
