# D4 Unified Section Holder Implementation Record

> Scope: D4/P1-P2 holder and level lifecycle. No P3 generation work was added.
> Branch: `d4-unified-holder`. Base: `1aea640 Archive: D3 masked chunk sync`.

## 1. Result

The implementation now uses the sparse source-row model:

- `SectionMap` is the only holder table.
- `SectionDistanceManager` keeps a compact `levels` table for propagated level
  entries; BFS stops at `FULL_SECTION_LEVEL`.
- Holder rows are created only for source tickets at data levels; propagated
  positions never get holder rows, so levels 34..44 have no empty rows.
- Holder rows carry ticket level, persisted status, reference count, and lazily
  allocated futures.
- Source rows are demoted to `MAX_LEVEL + 1` and made pending once their last
  source ticket disappears; ineligible pending rows are rechecked every tick.
- Real players add a strict-view gate: out-of-view access cannot create a new
  ACCESS/holder/materialization; vanilla forced chunks remain a valid source.
- ACCESS is a 100-tick bounded lease refreshed by real block/fluid/BE/biome/write
  access.
- Tick processing is driven by `SectionMap.changed`; the tick path does not call
  `getAllSections()`, `getSourceLevels()`, or rebuild caches from all holders.

## 2. Changed Files

### 2.1 `src/main/java/com/maxy/section/SectionHolder.java`

Reasons:

- Futures are now lazily allocated on the first `setFuture` call. Unallocated
  holders return `null` from `getFuture`, report no generation future, and expose
  no section access.
- Added the D4 row predicates `isInLevelGraph()` (`level <= MAX_LEVEL`) and
  `isDataLevel()` (`level <= FULL_SECTION_LEVEL`).
- Added `hasGenerationFuture()`, which only inspects allocated futures.
- `getFullStatus()` and `isFullStatusAtLeast()` remain derived from `ticketLevel`.

### 2.2 `src/main/java/com/maxy/section/SectionMap.java`

Reasons:

- Replaced the three `LinkedHashMap` holder indexes with:
  - `Long2ObjectOpenHashMap<SectionHolder> holders`
  - `LongLinkedOpenHashSet pendingUnloads`
  - `LongLinkedOpenHashSet changed`
- Added `getOrCreate`, `getSection`, `getLevel`, `setLevel`, `remove`,
  `markPendingUnload`, `isPendingUnload`, `processUnloads`, `getChanged`, and
  `clearChanged`.
- `getLevel(pos)` returns `MAX_LEVEL + 1` when no row exists.
- `setLevel` updates the existing row in place, marks it changed, and wakes it
  from pending unload.
- `processUnloads` re-checks eligibility at unload time and keeps rows that have
  references or generation futures.
- Removed `promote`, `scheduleUnload(pos, holder)`, `markToDrop`, the
  updating/visible snapshots, and the global modified/promote state.
- `getAllSections()` remains for explicit verification/debug calls only. The tick
  path does not call it.

### 2.3 `src/main/java/com/maxy/section/SectionDistanceManager.java`

Reasons:

- Constructor now requires the single `SectionMap` table:
  `SectionDistanceManager(SectionMap holders)`.
- Keeps the compact `Map<Long, Integer> levels` for propagated level entries;
  it is not a second holder table.
- `getLevel` returns the propagated level map entry, or `MAX_LEVEL + 1` when the
  position is absent.
- `runAllUpdates` performs the 26-neighborhood BFS when ticket sources are dirty,
  stopping at `FULL_SECTION_LEVEL`.
- Source positions at data levels create/update holder rows; propagated entries
  remain level-only.
- Existing holders without a source ticket (or with a computed level above FULL)
  are demoted to `MAX_LEVEL + 1` and added to changed for pending unload.
- Ticket add/remove/expiry only mutate ticket sources and the dirty set.
- `getSourceLevels()` remains for close/debug use only.
- `computedPositions` is a positions-only set used to find orphaned holders after
  shrinking dirty updates; it does not store levels and is not on idle ticks.

### 2.4 `src/main/java/com/maxy/section/SectionRuntime.java`

Reasons:

- Constructor creates `SectionMap` first and passes it to `SectionDistanceManager`.
- `tick` now:
  1. syncs forced views and player views,
  2. purges expired tickets before level application,
  3. runs dirty BFS updates,
  4. applies only `SectionMap.changed` rows,
  5. schedules pending unloads for changed out-of-graph rows,
  6. processes unloads within the existing time budget,
  7. ticks light/sky work,
  8. flushes incremental visibility changes.
- Removed `ensureSourceHolders`, `applyHolderStates`, `rebuildActiveCaches`, and
  `syncChangedHolderTicketLevels`.
- `applyChangedLevel` dematerializes above level 33 and materializes at or below
  level 33. It updates active/block-ticking caches for that row only and clears
  the stored `FULL` future when data leaves the data band.
- Active/block-ticking caches are updated incrementally from changed rows.
  `getActiveSections` is derived from `activeByChunk`; `getActiveSectionCount`
  uses `activeCounts`.
- `ensureSection` adds/refreshes an ACCESS ticket, runs level updates
  immediately, reads the holder from the source row, rejects `INACCESSIBLE`, and
  materializes only when the row is at level <= 33. With real players online it
  refuses out-of-view creation unless the chunk is vanilla-forced.
- `touchSectionAccess` refreshes an existing lease or creates one and runs level
  updates when the lease is new; it uses the same strict-view/forced gate.
- `onChunkLoad` walks only that column's section Y range. Existing data-level
  rows get an ACCESS ticket restored, then are materialized/attached; it does
  not create new holders.
- `onChunkUnload` saves sections, clears the column/store, releases chunk-owned
  ACCESS tickets for that column, deactivates caches for that column, and clears
  FULL futures. PLAYER/FORCED ticket sources are not removed.
- `hasSectionHolder` is now a direct row lookup.
- `markSectionDirty` marks an existing `SectionData` for the normal chunk-save
  dirty flush; block writes call it after the ensure step.
- `verify` still performs explicit full checks (command/test only) and checks
  out-of-graph rows, materialized rows above FULL, and data-level holders with
  no source ticket.
- `snapshot().visibleHolders()` now reports the single table size because the
  visible/updating split no longer exists.

### 2.5 `src/main/java/com/maxy/section/SectionTicketType.java`

Reasons:

- `ACCESS` timeout changed from `2L` to `100L`.

### 2.6 `src/main/java/com/maxy/mixin/ChunkAccessMixin.java`

Reasons:

- Loaded-section biome reads call `touchSectionAccess`; unloaded sections still go
  through `ensureSection`.
- This refreshes the ACCESS lease without bypassing the materialization guard.

### 2.7 `src/main/java/com/maxy/mixin/LevelChunkBlockAccessMixin.java`

Reasons:

- Loaded-section block state, fluid state, block entity, and write paths call
  `touchSectionAccess`.
- Unloaded sections still go through `ensureSection`; the existing block entity
  materialization guard is preserved.

### 2.8 `src/main/java/com/maxy/event/SectionEvents.java`

Reasons:

- When an entity enters an inactive section, it now schedules entity extraction
  for that section in addition to queuing visibility. Under D4 a level 32/33 row
  can stay materialized while inactive; without this schedule, entities in those
  data-level but non-entity-ticking sections would not be extracted.

### 2.9 `build.gradle`

Reasons:

- Added `testImplementation 'it.unimi.dsi:fastutil:8.5.12'`. `SectionMap` uses
  fastutil long collections and unit tests instantiate it; fastutil was not on the
  unit-test runtime classpath.

### 2.10 Tests

`src/test/java/com/maxy/section/SectionHolderTest.java`

- Added lazy-future and level/data boundary tests.

`src/test/java/com/maxy/section/SectionMapTest.java`

- Rewritten for the single-table contract:
  one source row per position, in-place level changes, `MAX_LEVEL + 1` for
  missing rows, changed-set tracking, pending unload eligibility/budget,
  wake-up behavior, and immutable debug snapshots.

`src/test/java/com/maxy/section/SectionMapLevelRowTest.java`

- Rewritten to verify sparse source-row creation/update semantics through
  `getOrCreate`/`setLevel` and pending recycling.

`src/test/java/com/maxy/section/SectionDistanceManagerTest.java`

- Updated to the new constructor and missing-row level (`MAX_LEVEL + 1`).
- Updated ACCESS expiry tests to the 100-tick contract.
- Added integration tests for single-table writes, source-row level changes,
  propagated level-only entries, and removal through pending unload.
- Updated source-loss cases so a demoted holder is reported changed even when it
  was already out-of-graph.

`src/main/java/com/maxy/gametest/*`

- Updated tests that asserted the old 2-tick ACCESS unload timing to wait for the
  documented 100-tick lease.
- Updated light tests: removing a source view dematerializes its source row even
  when a neighbor view remains; light must stop until the source is rematerialized.
- Random-tick tests assert exactly the one active source section and verify every
  returned section comes from a block-ticking source row.
- Added `sourceOnlyRowsDoNotPropagateAboveFull` and
  `dataDematerializesWhenSourceRowIsReleased` to
  `SectionEnsureSectionGameTests`; the latter uses a distance-2 neighbor so the
  removed source would otherwise be at propagated level 33.
- `playerViewClampsToLevelHeight` asserts no holder, materialization, or store
  entry outside the level height.
- Nested entity/scheduled-tick persistence tests use `ensureSection` as the
  load-on-access source before direct materialization.

## 3. Alternatives Considered And Rejected

- Keeping the three updating/visible/pending holder maps: rejected because it
  recreates the dual holder index the D4 contract removes.
- Creating a holder for every propagated level (full holder ring): archived as
  `ac3ed20`; rejected for P1/P2 because it retains rows 34..44 and adds idle
  holder/memory cost without materializing data.
- Creating a section/column mixed holder or a separate column holder: rejected by
  design 4.3/4.4.
- Adding P3 generation tickets now: rejected; P3 remains frozen and source rows
  can be extended later if generation needs dependency rows.
- Keeping a source holder materialized after its last source ticket disappears:
  rejected; it creates zero-ticket block-ticking/lighting rows outside the
  current source set.
- Treating the old 2-tick ACCESS expiry as still valid: rejected; the documented
  D4 lease is 100 ticks.
- Exposing invalid-holder rows through a full holder-table scan in the tick:
  rejected; changed rows and pending unload drive tick work. The only additional
  bookkeeping is `computedPositions`, which contains no levels and is used only
  after a shrinking dirty recompute.
- Returning fastutil `LongSet` from `SectionMap.getChanged()`: kept the public
  return type as `Set<Long>` to avoid exposing the implementation collection type
  to callers/tests. The internal storage remains `LongLinkedOpenHashSet`.

## 4. Invariant Mapping To `docs/design.md` 4.4

| Design 4.4 invariant | Implementation |
| --- | --- |
| One row per source ticket position, row carries status/future | `SectionMap.holders`; source rows are created/updated by `runAllUpdates` |
| Compact `levels` table for propagated entries | Retained in `SectionDistanceManager`; BFS writes propagated levels only |
| No updating/visible/pending holder indexes | Removed from `SectionMap`; only one holder map plus pending/changed position sets |
| No holder rows above FULL | Source rows only; source loss/full-level exit demotes to `MAX_LEVEL + 1` |
| Row existence != materialized section | `isSectionLoaded` checks `isDataLevel()` plus live `VanillaSectionAccess`; source rows may be shells |
| Source loss dematerializes/recycles | `runAllUpdates` demotes no-source rows; `applyChangedLevel` dematerializes; `scheduleUnloads` marks pending |
| P3 can extend the same source-row model later | Row keeps `persistedStatus` and lazy per-status futures; no P3 tickets or generation implementation added |
| Tick only processes changed rows; no full level/holder scan | Tick uses `SectionMap.changed`; caches update per changed row; `getAllSections`/`getSourceLevels` are not on the tick path |
| ACCESS is a bounded lease, refreshed by real access | `SectionTicketType.ACCESS.timeout() == 100`; `ensureSection`/`touchSectionAccess` refresh; mixins call touch on real access |
| Public players use strict view | Out-of-view `ensureSection`/`touchSectionAccess` create nothing; forced chunks are allowed |

## 5. Tests And Commands

Baseline before implementation:

```text
.\gradlew.bat test compileJava compileTestJava --console=plain
BUILD SUCCESSFUL
106 unit tests (existing report count)
```

Final unit test command (audit follow-up):

```text
.\gradlew.bat test --console=plain --rerun-tasks
BUILD SUCCESSFUL
115 tests, 0 failures, 0 errors, 0 skipped
```

Final GameTest command (audit follow-up):

```text
.\gradlew.bat runGameTestServer --console=plain
========= 66 GAME TESTS COMPLETE ======================
All 66 required tests passed :)
BUILD SUCCESSFUL
```

Per-class unit results:

```text
FullSectionStatusTest            5
SectionDistanceManagerTest      30
SectionHolderTest               10
SectionLevelTest                 7
SectionMapLevelRowTest             4
SectionMapTest                  12
SectionPosKeyTest                7
SectionResultTest                8
SectionStatusTest                6
SectionStoreTest                11
SectionTrackingViewTest         12
```

The post-audit counts add one GameTest for the B1 reextraction regression,
one unit test locking `ACCESS.timeout() == 100`, and one unit test for the
changed-set drain/reentrancy behavior.

Intermediate GameTest failures that were investigated and fixed before the final
green run:

- Entity restoration after a level 32 -> 31 transition required materializing an
  already-live section to restore extracted entities.
- Inactive data-level sections needed an entity extraction trigger on entering
  the section and on active-to-inactive transitions.
- `FULL` access futures had to be cleared when data leaves level 33, otherwise
  pending unload could not recycle the row.
- Tests that assumed adjacent views keep a level-32 holder materialized were
  corrected: under the sparse source-row contract a removed source has no holder
  even when a neighbor view remains.


Observed non-fatal log during the GameTest run:

```text
Failed to load MaxY section ... Not in GZIP format
```

This came from the existing corrupt-section persistence fixture path; the
GameTest suite still passed all required tests.

## 6. Known Risks / Unfinished Work

- Performance is measured only at `viewDistance=3` idle (`p50≈2.8ms`,
  `p95≈4.0ms`, `p99≈4.2–6.3ms`); BFS recomputation on view movement, larger
  view distances, and write-heavy block dirty marking remain unbenchmarked.
- The orphan-row detection in `SectionDistanceManager` uses a positions-only
  `computedPositions` set after shrinking dirty updates. It is not a levels map,
  but it is an additional bookkeeping structure; if review requires the distance
  manager to avoid propagated bookkeeping, this needs a different incremental
  orphan strategy.
- Direct `materializeSection` now requires an existing holder row at a data
  level. No-holder materialization is no longer possible. Tests and selftests
  that intentionally exercise direct materialization create the row through
  `touchSectionAccess` or `ensureSection` first.
- Ineligible pending-unload rows now stay in `pendingUnloads` and are rechecked
  every tick. A row held by a long-lived reference/future remains pending but
  is not unloaded until it becomes eligible.
- The tick drains `SectionMap.changed` before applying it. Changes added during
  materialization are intentionally retained for the next tick rather than
  applied recursively in the same tick.
- `SectionStats.visibleHolders()` now equals the single holder row count; the
  old visible/updating distinction no longer exists.
- Client-side Sodium/Iris runtime validation was not rerun during the earlier
  audit pass. GameTests cover server lifecycle behavior; the later user in-game
  acceptance and final closure are recorded in section 14.
- The GameTest suite's corrupt-section log is expected fixture noise but remains
  visible in logs.

## 7. Working Tree Notes

- `docs/design.md`, `docs/readme.txt`, `docs/d4-section-holder-table.md`,
  `docs/d4-docs-alignment-record.md`, and `docs/d4-audit-report.md` were not
  edited by this implementation.
- Pre-existing working-tree modifications to other docs were left untouched.
- No commit was created.

## 8. Audit Follow-up

The independent audit's B2 documentation-status work is owned by the docs
thread and is not changed here.

### B1 - `extractInactiveSections` must not dematerialize the data band

Change:

- `SectionRuntime.extractInactiveSections` now looks up the holder row for each
  section. A row at `level <= FULL_SECTION_LEVEL` is materialized; only rows
  above FULL or positions with no row are dematerialized.
- Regression GameTest
  `SectionEnsureSectionGameTests.reextractionKeepsDataLevelSectionsMaterialized`
  loads a chunk with a post-processing marker, materializes a level-32 target,
  runs `onChunkUnload`/`onChunkLoad` plus the reextraction tick, and asserts the
  target stays materialized, keeps its stone block, is block-ticking, and is
  returned by random ticks as the live non-empty section.
- Random-tick assertions in `MaxYGameTests` and
  `SectionBlockTickingGameTests` now require each returned section to be
  materialized (`isSectionLoaded`) and to be the live `LevelChunkSection`
  instance; the target tests also assert real blocks.

Alternatives rejected:

- Reapplying all holder states after reextraction: rejected because it would
  reintroduce the full holder scan D4 removed.
- Keeping the old entity-active-only check: rejected because D4 data extends
  through level 33, not only entity-ticking level 31.

### R1 - pending unload rescheduling

Change:

- `SectionMap.processUnloads` no longer drops an ineligible pending position.
  Rows with `level <= MAX`, references, or a generation future stay pending and
  are rechecked on later ticks. No explicit `markPendingUnload` call is needed
  after `releaseReference()` or `setFuture(..., null)`.
- `SectionMapTest.pendingUnloadsRecycleOnlyUnreferencedRowsWithoutFutures` now
  asserts the skipped rows remain pending and automatically unload after release
  without re-marking them.

Alternatives rejected:

- Callback/notification from `SectionHolder` release/future changes into
  `SectionMap`: rejected for D4 scope because it adds holder-to-map coupling;
  periodic rechecking is sufficient and keeps the row state single-sourced.

### R2 - changed-set reentrancy

Change:

- Added `SectionMap.drainChanged()`, which copies the changed positions and
  clears the live set before iteration.
- `SectionRuntime.tick` processes the drained snapshot. Any `SectionMap` changes
  produced during materialization/access refresh remain in the live set for the
  next tick.
- Added `SectionMapTest.drainChangedKeepsReentrantChangesForTheNextTick`.

Alternatives rejected:

- Iterating the live set and clearing afterwards: rejected because reentrant
  `getOrCreate`/`setLevel` changes would be discarded.
- Applying newly changed rows recursively inside the same tick: rejected to
  avoid unbounded reentrancy and to keep one level-application pass per tick.

### R3 - direct materialization guard

Change:

- `SectionRuntime.materializeSection` now returns unless an existing holder row
  is at a data level (`level <= FULL_SECTION_LEVEL`).
- Affected GameTests use `materializeDataLevelSection`, which creates/refreshes
  the row through `touchSectionAccess` before calling direct materialization.
- `MaxYSelfTest` uses `touchSectionAccess` before direct materialization;
  `MaxYEntityLoadTest` cleanup uses `ensureSection`.

Alternatives rejected:

- Keeping a no-holder debug bypass: rejected because it violates the D4 level
  guard and hides lifecycle mistakes.
- Adding a separate test-only materialization API: rejected to avoid a second
  materialization path outside the documented level model.

### R5 - test strength

Change:

- Added `SectionDistanceManagerTest.accessTimeoutIsOneHundredTicks`, which
  asserts the literal `100L` ACCESS timeout rather than only using the constant.
- Random-tick tests now assert materialization and live section identity.
- Pending-unload tests now prove automatic rescheduling instead of manually
  re-marking rows.

Remaining risks after the audit follow-up:

- Quantified idle performance is recorded in 11.4/11.7; view-movement, larger
  render distances, and write-heavy load remain unbenchmarked. GameTest batches
  still log `Can't keep up!` during heavy setup.
- `computedPositions` remains additional positions-only bookkeeping for orphan
  detection, with the same review caveat recorded above.
- Client Sodium/Iris runtime validation remained outside that earlier audit-follow-up task; the later user in-game acceptance and D4 closure are recorded in section 14.
- The expected corrupt-section fixture log remains visible during GameTests.

## 9. Freecam rollback (2026-11-07)

Freecam is client-only again. The temporary server-side freecam payload/view was
removed because it changed section load state independently of the player.

Invariant:

- Freecam must not add a server view, ticket, holder, active section, or
  materialization.
- Server section state must be derived only from the player's existing view,
  forced views, access leases, and section data lifecycle.
- The visual freecam camera may move, but SectionRuntime must receive no
  freecam position/radius.

Removed:

- src/main/java/com/maxy/network/FreeCameraPayload.java
- src/main/java/com/maxy/network/MaxYNetwork.java
- SectionRuntime.updateFreeCameraView
- SectionRuntime.freeCameraViewIds
- client freecam payload sync in MaxYClientEvents

Regression rule: with freecam active, server holder/ticket/active counts must
match the same player position with freecam inactive.

## 10. Freecam load invariant verification (2026-11-07)

The freecam regression is now asserted in the client autotest:

- Baseline player section must be server-loaded and active.
- With freecam active and camera moved outside the player's effective view
  distance, the server camera section must have no holder, no ticket, no
  materialization, and no active state.
- The assertion failed at offset -4 on section 3/0/3 because the out-of-view
  BFS/source path created a BLOCK_TICKING holder. The root fix was applied in
  SectionDistanceManager/SectionRuntime:
  * holders are created only for positions with a source ticket;
  * when real players are online, `ensureSection`/`touchSectionAccess` refuse
    to create ACCESS/holder/materialization outside all player/forced views;
    with no players (GameTestServer), explicit load-on-access remains available;
  * propagated level entries remain level-only.
- Re-run at view distance 3: offsets -4, +4, +6, +8, +12 are absent on the
  server while offsets -3 through +3 remain loaded/active. The autotest now
  reports FAIL if freecam allocates out-of-view section state.

Freecam is also registered as a normal F6 KeyMapping instead of relying only on
the raw key event; the camera remains client-only and the player view is the
only server section source.

## 11. Idle server tick gap diagnosis and fix (2026-11-07)

### 11.1 Symptom

With `viewDistance=3` in `maxy:maxy_tall`, `sectionLifecycleEnabled=true`,
`activeSections=343`, `holders=343`, `tickets=343`, `pendingUnloads=0`, and
`SectionRuntime.tick` around 0.02-0.04 ms, the integrated server tick was still
about 6-9x slower than the same world with `sectionLifecycleEnabled=false`.

Baseline measured in this task (same world, `viewDistance=3`, idle window
`ticks=1000..1200`):

```text
[MaxYBenchmark] serverTick ticks=1200 window=200 sectionLifecycle=true
  p50Ms=58.428 p95Ms=63.830 p99Ms=66.960 maxMs=164.948
```

The user-reported baseline was p50 ~42 ms, p95 ~65-70 ms, p99 ~67-70 ms; the
vanilla-like lifecycle-off baseline was p50 ~5.4-7.3 ms, p99 ~8-11 ms.

### 11.2 Instrumentation and evidence

The retained `ServerTickProfiler` benchmark logger measured block-hook call
counts, ticket operations, chunk load/unload and materialization counts, BFS
counts, per-tick wall and server-thread CPU time, and a JFR recording
(`settings=profile`) of a complete autotest run.

Key evidence:

- Block-access hook volume is not the cause. Idle windows had roughly
  26k-28k `getBlockState`/`getFluidState`/write hook calls and ~18k
  `isSectionLoaded` calls per tick. Removing Long boxing from `SectionStore`,
  `columns`, `RUNTIMES`, and the active/block-ticking maps, plus avoiding
  redundant `hasTicket` scans in `touchSectionAccess`, left p50 at ~58.9 ms.
  `SectionRuntime.tick` stayed at 0.02-0.04 ms.
- During a 15 s idle window JFR recorded 150 `NativeMethodSample` samples on
  the server thread: 137 were inside `SectionStorage.save(...)`, 12 inside
  `SectionStorage.moveIntoPlace(...)`. Java execution samples in the same
  window showed ~13.4 ms server-thread CPU per tick while wall time was
  ~57.6 ms per tick, i.e. the server thread was off-CPU in file I/O, not
  running MaxY Java code.
- The same window reported `chunkLoads=0`, `chunkUnloads=0`, `materialize=0`,
  so this was not load/unload work.
- Vanilla `ChunkMap.processUnloads(...)` calls `saveChunkIfNeeded(...)` for up
  to 20 visible chunk holders every tick while the server has time left.
  `ChunkMap.save(ChunkAccess)` returns immediately when `!chunk.isUnsaved()`,
  but the old `ChunkMapMixin` ran the MaxY section flush **before**
  `original.call(...)` and force-saved every materialized section
  (`data.getAccess() != null`) even when the vanilla chunk save was a no-op.
  Each force save is a gzip NBT write to a temp file plus a move, repeated for
  every materialized section of every probed chunk. That produced the roughly
  40 ms of per-tick file I/O in an otherwise idle server.

### 11.3 Change

- `ChunkMapMixin` now calls `original.call(chunk)` first and then flushes only
  dirty section data (`saveDirtySectionsForChunk`). It no longer rewrites clean
  materialized sections for vanilla accessibility-probe saves.
- `SectionRuntime.saveSectionsForChunk(ChunkAccess)` keeps its forced semantics
  for chunk unload and runtime close. Added
  `saveDirtySectionsForChunk(ChunkAccess)` for the normal chunk-save path.
- Supporting allocation/ticket changes were kept because they reduce hot-path
  work without changing section semantics:
  - `SectionStore` uses fastutil long maps/sets instead of `Long`-boxed
    `LinkedHashMap`/`HashSet`; iteration order remains insertion order.
  - `SectionRuntime.columns`, `activeByChunk`, and `blockTickingByChunk` use
    fastutil long maps; `RUNTIMES` uses an identity map keyed by `ServerLevel`.
  - `SectionDistanceManager.addTicket(...)` returns whether a ticket was
    actually added. `ensureSection`/`touchSectionAccess` use that result instead
    of a separate `hasTicket(ACCESS)` scan before deciding to run BFS updates.
- `SectionRuntime.ensureSection` treats a position in a vanilla forced chunk as
  a valid source when it is outside all registered views. This fixes a
  pre-existing GameTest crash where `setChunkForced(...)` and structure-block
  placement happen in the same tick before `syncForcedViews()` runs. It does
  not create a view for freecam and does not allow freecam/out-of-view access.

The 11 stale `SectionDistanceManagerTest` cases were updated to the sparse
level contract (source tickets create holder rows; propagated entries remain
level-only; propagation stops at `FULL_SECTION_LEVEL`). Assertions were not
weakened; they now assert the sparse behavior explicitly, including that
propagated positions have no holder rows.

### 11.4 After numbers

Final code, same world, `viewDistance=3`, idle window `ticks=1000..1200`:

```text
[MaxYBenchmark] serverTick ticks=1200 window=200 sectionLifecycle=true
  p50Ms=2.781 p95Ms=4.153 p99Ms=4.945 maxMs=8.316
```

Adjacent settled windows: `p50 2.86–3.00ms`, `p95 4.24–4.99ms`,
`p99 5.72–6.17ms`. Earlier windows with the same protocol reported
`p50 2.53–2.82ms`, `p95 3.86–4.10ms`, `p99 4.24–6.28ms`. After the source-row
fix, the rested sample reported 343 holders instead of 613.
`SectionRuntime.tick` remained 0.02-0.04 ms. `verifyProblems=0` and the freecam
out-of-view assertion passed (all samples at -4, +4, +6, +8, +12 have no server
holder/ticket/materialization).

### 11.5 Tests

- `gradlew.bat compileJava`: BUILD SUCCESSFUL.
- `gradlew.bat test`: BUILD SUCCESSFUL, 115 tests, 0 failures, 0 errors,
  0 skipped.
- Client autotest (`scripts/client-autotest.ps1`, `viewDistance=3`):
  `RESULT status=PASS_WITH_WARNINGS failures=0 warnings=1`, with the existing
  rendered-section churn warning. Freecam assertion passed at offsets
  -4/+4/+6/+8/+12.
- Full GameTest suite: `All 70 required tests passed`.
- The 8 remaining stale GameTests were aligned to the sparse source-row
  contract without weakening semantics: propagated positions assert no holder,
  source-release dematerialization asserts holder recycling, persistence helpers
  use `ensureSection` as load-on-access, and the sky-light fallback asserts the
  remaining loaded source section.

### 11.6 Residual risks

- Block writes now mark materialized section data dirty, so normal block changes
  are flushed after the vanilla save. Block-entity/inventory mutations and
  writes to dematerialized shells remain weaker; chunk unload/close still
  force-saves all sections. Backups taken mid-save are the remaining risk.
- The compact `levels` map intentionally remains as propagated-level state;
  `docs/design.md` 4.4 and `docs/d4-section-holder-table.md` now document the
  sparse source-row route instead of the archived full holder-ring route.
- The full P1/P2 gate is still open for Sodium/Iris runtime validation; P3/P4
  remain frozen/deferred.
- `computedPositions` orphan tracking remains as described in section 9.
- The autotest's existing rendered-section churn warning remains.

### 11.7 Final verification (2026-11-07)

- `gradlew.bat test`: 115/115.
- `gradlew.bat runGameTestServer --console=plain`: 70/70.
- `scripts/client-autotest.ps1`: `PASS_WITH_WARNINGS`, failures=0; freecam
  strict assertion passed; `verifyProblems=0`; `restoreDrift=0`.
- Idle `viewDistance=3` windows after settling:
  `ticks=600..800 p50 3.002/2.963ms`, `ticks=800..1000 p50 2.963/2.860ms`,
  `ticks=1000..1200 p50 2.781ms p95 4.153ms p99 4.945ms max 8.316ms`.
  Earlier vanilla-like baseline in the same scenario was p50 5.4–7.3ms and
  p99 7.9–11.5ms. Rested `holders=343`, `storeSections=345`,
  `verifyProblems=0`.

## 12. Simulation-distance layered view correction (2026-11-08)

- Real-player views now use three source layers: VIEW at FULL, ENTITY simulation at ENTITY_TICKING, and BLOCK simulation at BLOCK_TICKING.
- iewDistance controls loaded/materialized sections; simulationDistance controls entity ticking; simulationDistance + 1 controls block ticking. Vertical section state follows the same rule.
- Simulation radius is intersected with the view radius, so simulationDistance > viewDistance does not load extra sections.
- Existing UUID view tests remain valid for the all-simulation case; new layered tests cover view-only, simulation-ring, and whole-view activation.
- Current evidence: 115 unit tests, 70 GameTests, client autotest PASS_WITH_WARNINGS, verifyProblems=0.


### 12.1 Equivalent H3 horizontal fast paths (2026-11-08)

- SectionDistanceManager: primitive level maps, cached source levels, reusable BFS queues, and precomputed 26-neighbor arrays; final levels/tickets unchanged.
- SectionData: lazy block-entity/entity/tick/post-processing collections; empty sections no longer allocate those collections.
- SectionStore/SectionStorage: persisted-data delete fast path, per-chunk section-Y cache, chunk-directory path cache; save/delete maintain the cache.
- SectionTicks: empty tick restore returns before chunk tick access.
- H3b view18 horizontal latest: p50 27.838, p90 47.060, p95 54.020, p99 62.055, max 74.565ms; over-50ms 9/121. Horizontal drain p95 22.774ms.
- H3a view18 static latest: p50 9.117, p95 15.413, p99 20.966ms.
- Verification: 115/115 unit tests, 70/70 GameTests, client autotest PASS_WITH_WARNINGS with failures=0 and verifyProblems=0.


## 13. Section packet queue and sky-light readiness fixes (2026-11-08)

- Network queue is now additive at chunk level: a dematerialization mask update no longer removes pending materialized-section changes. The client keeps the existing section mask semantics: absent -> empty, loaded+unchanged -> keep, loaded+changed -> replace.
- Section packets are deferred while a chunk has pending sky-light source work, or while a changed non-empty section has no sky-light DataLayer. Pending network entries are retried on later ticks.
- Sky-light source processing now drains all pending chunks per tick. If a non-empty loaded section still has no sky-light DataLayer after source propagation, the chunk is requeued and its dirty columns are re-marked rather than losing the update. Dimensions without sky light skip the sky-layer gate.
- Regression tests: `fullChunkPacketDoesNotDropPendingMaterialization`, `networkFlushDoesNotRunWithPendingSkyLightChunks`, SectionNetworkProbe (test-only). GameTest suite: 70/70.
- Latest H3b horizontal after these fixes: p50 28.282, p90 47.356, p95 59.404, p99 68.175, max 70.256ms; drain p95 21.474ms. H3b vertical remains open.
- Client light probe at (48,66,224) changed from client sky=15 / server=0 to client 0 / server=0 after the light-work gate. The same target reports client/server structure and sky DataLayer LIGHT_AND_DATA on both sides.


### 13.1 Residual light-packet path (2026-11-08)

- MaxY gates its own ClientboundLevelChunkWithLightPacket send on pending ThreadedLevelLightEngine/custom light work and retries section updates until the sky DataLayer exists.
- Vanilla still has a separate light path: LayerLightSectionStorage.swapSectionMap calls ServerChunkCache.onLightUpdate, which marks ChunkHolder light filters, and ChunkHolder.broadcastChanges sends ClientboundLightUpdatePacket independently.
- The MaxY section packet and that incremental light packet are not one atomic outbound update. Residual cross-section/same-section errors were therefore possible when those packet paths interleave; section 13.2 addresses the observed recipient gap. Any broader packet coalescing remains future work.


### 13.2 Incremental light recipient correction (2026-11-08)

- ChunkHolder.broadcastChanges sends ClientboundLightUpdatePacket with PlayerProvider.getPlayers(pos, true), which excludes players for whom the chunk is not on the tracking-view border.
- A player standing in the affected chunk can therefore miss a light-only update after the section packet was already sent; the server DataLayer is correct while the client remains at sky 15.
- ChunkHolderMixin redirects the broadcast light recipient lookup to getPlayers(pos, false), so all tracking players receive the incremental light update. Initial chunk sending and SectionSkyLightSources.fillFrom/onSectionLoaded/onSectionUnloaded are unchanged.
- Target (54,-29,46) changed from client sky 15 / server sky 0 to client 0 / server 0. GameTests 70/70, unit tests 115/115, client autotest PASS_WITH_WARNINGS.

## 14. D4 Closure (2026-11-08)

- D4/P1-P2 functional implementation is closed for mainline integration.
- Verification: `gradlew.bat test` 115/115; `gradlew.bat runGameTestServer` 70/70; client autotest `PASS_WITH_WARNINGS`, failures=0, `verifyProblems=0`, `restoreDrift=0`.
- Incremental light closure: `ChunkHolderMixin` sends light packets to all tracking players; target `(54,-29,46)` now reports client/server sky `0`.
- Sodium/Iris passed the user's initial in-game acceptance. This is not a claim that P4 standalone section-absent rendering is complete.
- Latest H3b movement run: view18 static p50 9.320 / p95 15.567 / p99 21.590ms; view18 horizontal p50 22.878 / p95 53.720 / p99 64.379ms; view18 vertical p50 36.225 / p95 88.083 / p99 146.002ms. This is accepted for D4 closure.
- Known residuals outside the D4 functional closure: H3b vertical remains above true vanilla at the tail; H3 itself is not closed; P3/P4 remain frozen/deferred.
- Documentation alignment for non-authoritative docs was completed before the mainline commit.

## 15. P1/P2 Test Cleanup And Behavior Evidence (2026-11-09)

Test cleanup:

- Unit tests: `115 -> 111`. Removed duplicate `SectionMapEnsureSectionTest` methods already covered by `SectionMapTest`, renamed the remaining class to `SectionMapLevelRowTest`, removed the duplicate typed 26-neighbor propagation case, and removed the duplicate holder boundary mapping already covered by `SectionLevelTest`. Added a propagated-source shrink regression (`removingAPropagatedSourceClearsItsPropagatedLevels`).
- GameTests: `70 -> 74`. Added actual random-tick block effects, actual scheduled-tick execution in BLOCK_TICKING and after unload/reload, block-entity tick/inventory persistence, and entity tick/extract/restore tests. Renamed the stale `SectionReadThroughGameTests` class to `SectionLoadOnAccessGameTests`; its methods now describe load-on-access rather than forbidden read-through. Extended the layered-view test with the `SD == VD` case.
- Current verification: 111/111 unit tests, 74/74 GameTests.

Why the first behavior tests failed:

- It was not access denial. The GameTest server has no players and no forced chunks; after `emptyTime >= 300`, vanilla `ServerLevel` skips its entity and block-entity tick sections. The behavior tests must force their test chunk while measuring real ticking.
- The first entity attempt also used a no-AI zombie and asserted position movement; the entity was ticking (`tickCount=20`) but the no-AI movement was not a valid tick probe. The retained test uses a forced chunk and an ItemEntity, and verifies tick movement plus extraction/restoration.
- End-to-end command evidence (2026-11-09):
  - `/maxy selftest`: `MaxY selftest: 26 passed, 0 failed`.
  - `/maxy persisttest setup` then `check`: setup complete and `MaxY persisttest: PASS`.
  - `/maxy loadtest 500`: `MaxY loadtest: PASS`.
  - The command runner uses `scripts/client-command.ps1` and waits 40 ticks after the result before stopping, so persistence setup is flushed before the world restart.
- Remaining P1/P2 evidence gap: 1024 vs 2048 cost comparison is still a P5 item; Sodium/Iris compatibility is intentionally outside this pass.

Production integration exposed by the new evidence:

- `ServerLevelMixin` now makes `isPositionTickingWithEntitiesLoaded` and `shouldTickBlocksAt` follow MaxY block-ticking columns; `LevelMixin` gates block-entity ticker execution by `SectionRuntime.isBlockTicking`. This keeps the vanilla block-tick/block-entity paths from bypassing section status.
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
