# P3 column metadata lifecycle

## Contract

Column metadata is column data, not a section-time sampler.

```text
column enters generation
  -> compute 16x16 heightmaps + surface biomes once
  -> persist as maxy_columns/<dimension>/<x>/<z>.nbt
  -> hold the immutable snapshot for the column lifetime
section stages
  -> read only
  -> missing snapshot = column initialization failure
```

The column metadata owns:

- `WORLD_SURFACE_WG`, `OCEAN_FLOOR_WG`, `MOTION_BLOCKING` and the other
  `Heightmap.Types` used by vanilla feature placement;
- the 16x16 surface biome grid;
- min/max section and column key.

It does not own a section array, live `LevelChunk`, generator, random state, cave data,
feature writes or section lifecycle state.

## Creation and persistence

`ColumnMetadata.generate(...)` computes the heightmaps and biomes eagerly. The generation entry
(`ChunkStatusTasksMixin` for a managed level) calls
`SectionRuntime.ensureColumnMetadataForGeneration(...)` before vanilla column block generation is
cancelled. That method calls `SectionRuntime.initializeColumnMetadata(...)`, which either loads an
existing persisted record or creates one and writes it through `ColumnMetadataStorage`.

`maxy_columns` is separate from `maxy_sections`. The section files never contain column metadata,
and section stages never write there.

`SectionRuntime.initializeColumnMetadata` is also called before a section request is handed to the
generation driver, so a section requested for a fresh column first initializes the column shell and
then schedules section work. The section task itself does not create or repair metadata.

## Load and unload

`onChunkLoad` only reads `maxy_columns` into memory. A managed chunk with no persisted column
metadata fails closed with `ColumnMetadataUnavailableException`; it is not repaired at load time.
Unload drops the memory entry but leaves the persisted file untouched.

`getColumnMetadata` never falls back to generation. If the snapshot was not created by the column
lifecycle and is not persisted, the call throws. `peekColumnMetadata` remains the non-throwing
diagnostic lookup.

## Section reads

`VanillaSectionColumnReader.height` delegates to `ColumnGenerationContext.height`, which resolves
the owning column's persisted metadata (including neighbouring columns for 3x3 feature reads).
There is no `generator.getBaseHeight` call in a section stage. A missing column or heightmap throws
instead of computing a fallback.

The GameTest flat world is not a managed production level. Its non-managed chunks and explicit
test generators use a fixture path that creates primary surface metadata in memory; this keeps the
test harness fast and is never used by a production managed level. Production worldgen and load
paths use the persisted `maxy_columns` record only.

## Verification

- `gradlew test`
- `gradlew check`
- `checkSectionContract`: `new=0 stale=0 tracked=11`
- GameTest: `139/139` required tests

The GameTest `columnMetadataIsPersistedAndReloaded` covers:

- metadata is created for an unloaded far column;
- `ColumnMetadataStorage` reloads identical surface heights and biomes;
- `getColumnMetadata` on a never-initialized column throws
  `ColumnMetadataUnavailableException`.
