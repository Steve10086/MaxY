# H0 Completion Report

Date: 2026-11-12
Branch: `h0-section-contract`
P3 freeze: `archive/p3-wip-2026-11-12` / tag `p3-wip-freeze-2026-11-12` / commit `e5479ad`

## 1. Scope

H0 is the code-contract foundation, not a P3 fix and not a performance pass. It implements the
first part of the agreed H plan:

- freeze the in-progress P3 worktree;
- add a loaded-only section set and a fail-closed per-section view;
- add a static scanner that prevents new column-wide section access outside `@VanillaCompat`;
- keep existing full-column debt visible as a shrinking baseline instead of silently accepting it.

No old-save compatibility work was done. No column fallback was added.

## 2. P3 freeze

The uncommitted P3.3-P3.4 worktree was committed unchanged on
`archive/p3-wip-2026-11-12`:

- 60 files, +14763 / -40;
- tag `p3-wip-freeze-2026-11-12`;
- commit `e5479ad` (`WIP: freeze in-progress P3 section generation`).

This is a freeze point, not a completion claim. `h0-section-contract` starts from it.

H0 review documents were kept out of the P3 freeze. `docs/design.md` 4.6 contains the pre-H0
code-level contract; H0 did not edit that file or `docs/readme.txt`. H0 did not edit `docs/design.md`
or `docs/readme.txt` further.

## 3. What H0 adds

### 3.1 Loaded-only contract types

`src/main/java/com/maxy/section/contract/`:

- `LoadedSectionSet` - immutable set of loaded section positions. Its only access surface is
  `size()`, `isEmpty()`, `contains(long)`, `forEach(LongConsumer)` and `filter(LongPredicate)`.
  There is no `getSectionsCount()`, no `getSections()`, and no min/max range. A column-wide loop
  cannot be written against this type.
- `SectionView` - per-section access guarded by `LoadedSectionSet`. `get(pos)` throws
  `SectionContractViolationException` if the position is not loaded, before the accessor is called.
- `SectionContractViolationException` - explicit failure for unloaded-section access and
  full-column access. This is the "no column fallback, fail loudly" runtime half.
- `VanillaCompat` - annotation for the only allowed dense/full-packet adapters. The scanner skips
  annotated files.

### 3.2 Static contract gate

`scripts/check-section-contract.ps1` scans production Java under `src/main/java/com/maxy` and
matches:

| id | forbidden shape |
|---|---|
| `sections-count` | `getSectionsCount()` |
| `sections-array` | `getSections()` |
| `min-max-loop` | `for (... getMinSection/getMaxSection/minSection/maxSection ...)` |
| `snapshot-loaded-sections` | `snapshotLoadedSections` |
| `new-section-array` | `new LevelChunkSection[...sectionsCount...]` |
| `dense-byte-mask` | `new byte[...sectionsCount/sectionCount...]` |
| `all-block-entities` | `chunk.getBlockEntities()` |
| `all-scheduled-ticks` | `blockTicks.getAll()` / `fluidTicks.getAll()` |
| `propagate-light-sources` | `propagateLightSources` |

The scanner:

- skips `@VanillaCompat` files;
- skips `gametest`, `selftest`, `client`, `command`, `debug` packages (tools/tests are not the
  production contract);
- compares counts per `path|pattern` against `scripts/section-contract-baseline.txt`;
- fails on any increase, and also fails on stale entries so the baseline must shrink with fixes.

`build.gradle` registers `checkSectionContract` and wires it into `check`.

### 3.3 Baseline

Initial baseline: **22 keys / 48 occurrences**. It is deliberately a debt inventory, not an
approval of those paths.

| area | baseline keys |
|---|---|
| `SectionRuntime` | `sections-count` 6, `min-max-loop` 5, `snapshot-loaded-sections` 3, `all-block-entities` 3, `propagate-light-sources` 1 |
| `SectionSkyLightSources` | `sections-count` 6, `min-max-loop` 2 |
| packet/level/light mixins | dense mask 1, section arrays 2+3+2, snapshot 1, sections-count 1 |
| network | `sections-count` 1 |
| generation | section-array reads 2, min/max loop 1, sections-count 2 |
| facade/store | `sections-count` 4 |

`gradlew checkSectionContract` reports `new=0 stale=0 tracked=22`. Any new violation fails `check`.

## 4. Vanilla API / mechanism changes

**None.** H0 adds only mod-local contract classes, unit tests, a source scanner, a Gradle
verification task, and a baseline file. It does not add a mixin, access transformer, packet change,
serializer change, or any runtime hook into vanilla.

The existing vanilla-facing paths remain untouched in H0. In particular, no `getSections()` guard
mixin was added, because that would change vanilla behavior and belongs to the later H stages that
replace the full-column I/O path.

## 5. Verification

- `gradlew test` - BUILD SUCCESSFUL (full unit suite).
- `gradlew test --tests "com.maxy.section.contract.*"` - BUILD SUCCESSFUL (9 new tests).
- `gradlew checkSectionContract` - `new=0 stale=0 tracked=22`, BUILD SUCCESSFUL.

New tests cover:

- `LoadedSectionSet` copies its source, filters, iterates, rejects unloaded positions, and exposes
  no column-wide method;
- `SectionView` returns a loaded section, throws before calling the accessor for an unloaded
  position, and rejects an accessor that returns the wrong position;
- exception messages identify the operation and section coordinates.

## 6. Intentionally not fixed in H0

The baseline is the H1/H2 worklist. The largest remaining items are:

1. `SectionRuntime` lifecycle loops (`onChunkLoad`, `onChunkUnload`,
   `captureMaterializedSectionsForUnload`, `releaseColumnLifecycle`, `snapshotLoadedSections`).
2. `flushSkyLightChunk` unconditional `propagateLightSources`.
3. `SectionSkyLightSources` configured-Y walk.
4. `SectionTicks.capture` / `extractBlockEntities` whole-column content scans.
5. packet dense mask / snapshot.
6. Generation `VanillaSectionColumnReader.getSections()` fallback read.
7. vanilla `ChunkSerializer` full-section read/write (not in the scanner because it is vanilla
   code; H2 must intercept it).

H0 makes these visible and prevents new ones; H1 starts replacing them with `LoadedSectionSet` and
per-chunk indexes, lowering the baseline in the same change.
