# P3-A3 Progress Report

## Status

A3 is not complete. This report records the first implemented slice: fresh-column
metadata that does not require a loaded `LevelChunk` or `ColumnStore`.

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

## Verification

- `gradlew test`: passed.
- `gradlew check`: passed.
- `checkSectionContract`: `new=0 stale=0 tracked=11`.
- GameTest: 136 tests registered. Three consecutive runs each had one timing-sensitive
  failure in a different light/network assertion:
  - `fullchunkpacketdoesnotdroppendingmaterialization`
  - `generatedfeaturesprogressinorderandgatereadinessandnetwork`
  - `generatedsubfeaturessectiondoesnotenterlightornetworkpath`
  The same runs reported the server 200+ seconds / thousands of ticks behind. The
  failures are not deterministic and are not on the fresh-metadata path.

## Not closed in A3

- Fresh column section generation still requires a loaded `ChunkAccess`/column facade.
- The generation trigger is still split between access and active-view requests.
- Stage execution is still synchronous on the server thread.
- Real managed `maxy_tall` acceptance has not been run.
- The timing-sensitive GameTest failures must be made deterministic before P3.5.
