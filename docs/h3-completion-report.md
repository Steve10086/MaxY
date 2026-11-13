# H3 Completion Report

Date: 2026-11-13
Branch: `h0-section-contract`
Base: H2 `e7c5e85`

## 1. Scope

H3 closes the two H1/H2 leftovers that blocked the section-first contract:

- replace the `extractInactiveSections` full-height reset sweep with a per-column
  `ColumnSectionIndex`;
- replace the dense section mask and discarded vanilla full-column serialization with a sparse
  loaded/changed section packet;
- bound sky-light recomputation to the loaded-section set and stop the unconditional
  per-flush whole-chunk `propagateLightSources`.

## 2. Per-column section index

`ColumnSectionIndex` tracks two sparse sets per column:

- `present`: generated, stored, or materialized sections;
- `materialized`: sections whose live `LevelChunkSection` is currently installed.

`SectionRuntime` seeds the index from `SectionStore.getByChunk`, generated-feature records, and
updates it on materialize/dematerialize. `extractInactiveSections` now iterates only this index;
`snapshotLoadedSections` reads the materialized subset. There is no `0..sectionsCount` or
`minSection..maxSection` loop on this path.

## 3. Sparse section network

`ClientboundLevelChunkPacketDataMixin` now:

- redirects vanilla `calculateChunkSize` / `extractChunkData` to an empty section array, so the
  constructor does not serialize the whole column before MaxY replaces the payload;
- writes sparse entries (`maxy:section_indices`, `maxy:section_flags`,
  `maxy:section_lengths`) into the packet heightmaps NBT;
- serializes only loaded + changed sections; a changed section that is no longer loaded is sent as
  an explicit empty entry;
- marks a packet with no thread-local changed set (initial chunk send) as a full loaded-section
  snapshot.

`LevelChunkMixin` consumes the sparse entries as the only MaxY section packet route; the legacy
dense-mask reader was removed. `markSectionDirty` now queues a section network update on block
changes; without this, a section materialized empty before its first block edit had no update
queued.

Block-entity packet data is still the vanilla column-level list; that remains H4/Tick-entity work.

## 4. Sky-light changes

`SectionSkyLightSources` now:

- builds its loaded-section bitset from `SectionRuntime.loadedSectionSet` instead of scanning every
  configured section index; the single-argument `fillFrom(ChunkAccess)` route does not scan the
  chunk's section array;
- iterates loaded section bitsets in `recomputeColumn` and resets the `aboveState` at gaps;
- uses the vanilla early-out in `update` and only recomputes a column when the source edge actually
  changes;
- requests a full `propagateLightSources` once for column installation (or when missing DataLayer
  detection explicitly requests it), instead of doing it unconditionally on every flush.

## 5. Verification

- `gradlew test` - BUILD SUCCESSFUL.
- `gradlew checkSectionContract` - `new=0 stale=0 tracked=17` (down from H2's 22 entries).
- `gradlew check` - BUILD SUCCESSFUL.
- `gradlew runGameTestServer` - **130/130 required tests passed** in 2.344 min. The failing
  `networkFlushDoesNotRunWithPendingSkyLightChunks` from the first H3 run was fixed by queuing a
  section update from `markSectionDirty` after a block edit, so a section materialized empty before
  its first block edit no longer loses its update.
- New JUnit coverage: `ColumnSectionIndexTest` covers present/materialized separation, sparse
  iteration, and removing materialization without dropping stored presence.

## 6. Vanilla API / mechanism changes

This is the required report of vanilla changes:

1. **`ClientboundLevelChunkPacketData` construction is changed for MaxY-managed chunks.** The
   vanilla dense `LevelChunkSection` serialization pass is redirected to an empty array and the
   packet payload is replaced with sparse section entries in the heightmaps NBT. The initial chunk
   send still uses the vanilla packet type and full light data, but its section payload is a loaded
   snapshot rather than all configured sections.
2. **MaxY's client `LevelChunk.replaceWithPacketData` now reads sparse section tags.** A section
   absent from the entries is left untouched; an entry with the loaded flag clear resets that
   section to empty. There is no legacy dense-mask read path in MaxY any more.
3. **Sky-light full propagation is no longer unconditional.** `propagateLightSources` runs on column
   installation or when missing-DataLayer detection explicitly requests it; steady-state section
   loads/unloads use the per-column `checkBlock` path.
4. **Block edits queue a section network update.** `markSectionDirty` now queues the edited section
   for the next network flush, in addition to marking the store entry dirty.
5. No vanilla registry, block, item, or serializer API was changed. H2's `ChunkSerializer`
   metadata-only behavior is unchanged.

## 7. Remaining debt

- Vanilla block-entity packet data remains column-level; section block-entity extraction/capture is
  still H4.
- On the client, `LevelChunk.replaceWithPacketData` still calls vanilla
  `ChunkAccess.initializeLightSources()`. That path uses vanilla `ChunkSkyLightSources`, not
  `SectionSkyLightSources`; the server-side MaxY full-section scan is gone, but the vanilla client
  light-source initialization remains a compatibility path until a client loaded-set source is
  introduced.
