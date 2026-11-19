# P3 3D Generation Design Draft

Status: P3.3 section-level STRUCTURE_STARTS -> STRUCTURE_REFERENCES -> NOISE -> SURFACE -> CARVERS -> FEATURES generation is implemented and tested, 2026-11-11. P3.1 column-stage context/snapshot scope and P3.2 terrain stages are complete. FEATURES uses the vanilla target-chunk-origin decomposition with 3x3 biome selection; it no longer replays neighbour-centre placements. Feature writes for another section are published to a deterministic cross-column deferred write bus and drained by the owning section's own FEATURES stage. FEATURES reads are strict: overlay and the in-progress target section are read first, then only actual final state; unavailable final neighbours/target-column sections defer FEATURES with CARVERS preserved and no partial writes. The P3.3 structure handoff is now explicit: unresolved in-radius neighbour structure data defers STRUCTURE_REFERENCES at STRUCTURE_STARTS, missing starts defer instead of being skipped, and incomplete structure indexes are never cached. P3.4 slice 1 adds a bounded per-level generated-section window so final-state feature reads can see already-generated section terrain before it becomes a FULL/loaded `LevelChunk`. P3.4 slice 2 adds a per-level section generation scheduler with 3D dependency planning, request/dependency deduplication, column/section pinning, bounded tick/drain work, cancellation cascades, and deferred-stage retry. P3.4 slice 3 connects the scheduler's production stage runner to the real section pipeline and adds the generated-section exposure barrier: the runner resolves only an already-loaded column, runs the pipeline to the requested status, maps structure/FEATURES deferrals back to the scheduler, and publishes CARVERS/FEATURES to the generated window. Materialization/access prefer a generated FEATURES section, never expose/materialize/network a generated section before FEATURES, and defer when no column is loaded instead of generating one. P3.4 slice 4 applies late deferred writes through a per-level listener with retained pending writes and exactly-once ordered delivery. P3.4 slice 5 turns missing-section access into a deduplicated FEATURES scheduler request that exposes only through the existing FEATURES materialization barrier; generated FEATURES reuse the existing LevelChunk light/network path, and no generated-only packet protocol is needed. P3.4 slice 6 adds the opt-in `sectionGenerationEnabled` config flag (default false) that activates P3 FEATURES requests for sections that already have usable LevelChunk terrain, plus persistent generated-FEATURES tracking that survives generated-window eviction and is cleared on column unload/level close; with the flag disabled, only missing-section access requests generation, so shipped behavior is unchanged. P3.4 slice 7 adds the explicit generated-section post-FEATURES lifecycle (`INITIALIZE_LIGHT -> LIGHT -> SPAWN -> FULL`) with light/network ordering, and slice 8 adds real-runner cancellation/source-loss stress plus complete cleanup of scheduler tasks, pins, generated-window entries, lifecycle entries, pending access/exposure queues, and late-write ledgers. P3.4 lifecycle slices 1-8 are code-complete; dedicated real `maxy_tall` runs, same-seed/load-order equivalence, and cross-column late-write determinism remain P3.5 acceptance gates. This is not a design authority; `docs/design.md` remains authoritative. No debug fill command or test-only stone path is implemented.

## 1. Scope

Implement complete section-level generation without changing the P1/P2 lifecycle contract:

- column stages run once per column: `STRUCTURE_STARTS`, `STRUCTURE_REFERENCES`, `BIOMES`;
- section stages run per section: `NOISE`, `SURFACE`, `CARVERS`, `FEATURES`, `INITIALIZE_LIGHT`, `LIGHT`, `SPAWN`, `FULL`;
- empty sections still traverse every stage;
- no whole-height scan, no whole-column generation followed by slicing;
- existing sparse source-row holder model remains the holder authority.

Sodium/Iris, P4 client work, and H3b optimization are outside P3.

### 1.1 Delivery route

Two gates, in order:

- **P3-A: vanilla-only complete implementation**
  - implement the complete section pipeline against vanilla `NoiseBasedChunkGenerator`/datapack
    worldgen only;
  - include the truncation/interception test hook, but only through the real generation stage;
  - acceptance: same-seed terrain in the original range, stage trace, determinism, empty sections,
    section-boundary behavior, 1024-height behavior, no full-height scan, and no column fallback.
  - Mod compatibility is not a P3-A gate.
- **P3-B: advanced mod validation**
  - after P3-A acceptance, validate TerraBlender / Biomes O' Plenty natively;
  - then validate the Lithostitched family (Tectonic, Terralith, Regions Unexplored) with a
    dedicated adapter/probe;
  - validate YUNG-style structures and other representative generators.
  - Any target not proven in P3-B remains unsupported; no column fallback is introduced.

P3-A must be closed before mod-specific compatibility work starts.

## 2. Core Contracts

### 2.1 SectionStep / SectionPyramid

Add `SectionStep` and `SectionPyramid` corresponding to vanilla `ChunkStep` and `ChunkPyramid`:

- `SectionStep` carries the stage action, 3D direct/accumulated dependencies, and 3D block-state write radius;
- `SectionPyramid` owns the stage ordering and dependency radii;
- `SectionGenerationTask` walks only the 3D dependency window, never the complete dimension height.

Initial radii are conservative:

- horizontal dependency radius: 1 section;
- feature vertical write radius: 1 section;
- structure placement uses the structure bounding-box intersection per section;
- radii are configuration/design values, not hard-coded assumptions.

### 2.2 Holder and dependency ownership

`SectionMap` remains the only holder table. Propagated positions do not get holder rows.

P3 needs a separate generation dependency/task index keyed by `SectionPos`:

- source holder rows own persisted status and future state;
- generation dependency entries may exist for non-source positions while a stage is in flight;
- dependency entries are not holders, tickets, or materialized sections;
- source loss during generation must cancel/demote the source row without leaking dependency entries.

The exact dependency-index shape is the first P3.0 decision.

### 2.3 Column-first prerequisites

`ColumnStore` must make structure starts/references, biomes, and required column metadata available before any section stage runs. Column stages must not require a whole materialized column.

### 2.4 Generated versus restored sections

- restored stored section: `persistedStatus = FULL`, materialize from `SectionStore`;
- new generated section: starts at `EMPTY` and advances through the section pipeline;
- a section must never be treated as `FULL` or sent as fully generated before its pipeline completes.

### 2.5 Generation context layers

P3 must separate contexts by lifetime and dependency shape:

- **Column-eager context** (computed when the column is created): biome samples, 2D climate/noise
  parameters, and other parameterized 2D data. It has a fixed 16×16 footprint and never allocates
  an array indexed by section count.
- **Deferred chunk/section work** (computed only when the relevant section or dependency window is
  requested): 3D cave/carver positions, feature positions and placements, structure-piece
  positions/bounding boxes, aquifer and 3D noise samples. These must not be precomputed for the
  whole column at column creation.
- **Section context** (built on demand): the target section's 16³ write context plus the minimal
  neighbor/column read context needed by the current `SectionStep`. It is discarded or bounded
  after the stage and must not retain a full-height materialized column.
- **Column-coordinated stages**: structure starts/references and other column-level stage inputs are
  coordinated at column scope, but their 3D piece writes and feature/carver placement remain
  deferred section work.

This layering is required to keep memory and work independent of total section count: 2D
parameterized data may be eager, while any positions/arrays whose size depends on the number of
sections are lazy.

## 3. Execution Plan

### P3.0 Contract and test scaffolding

- `SectionStep`, `SectionDependency`, `SectionGenerationRadius`, `SectionPyramid`,
  `SectionGenerationTask`, `SectionGenerationExecutor`, and `SectionGenerationDependencyIndex`
  contracts are now implemented under `com.maxy.section.generation`.
- `ColumnGenerationContext` and `SectionGenerationContext` establish eager-2D versus deferred-3D
  context ownership.
- Define the generation dependency index and cancellation rules.
- Added stage-order, dependency-radius, context-caching, and empty-status unit tests.
- Add context-lifetime tests: column creation computes only 2D eager data; requesting one section must
  not compute unrelated feature/carver/3D positions; dependency-window requests are bounded.
- Add objective generation tests:
  - view radius 1 vs radius 3 must request different generation load;
  - temporary truncation mode plus `stonefill` command must fill ungenerated sections and be visible in game.

Behavioral test contracts (to implement only after the P3 generation path exists):

- **Generation load scales with view distance**: instrument the actual `SectionGenerationTask`/stage request path; view radius 3 must execute more generation work than radius 1. Do not substitute a view-only section counter for generation work.
- **Truncation replaces the generation stage, not the command**: a temporary command sets a generation mode/truncation flag. When the normal generation task runs, it must either execute the normal stage or the stone fallback based on that flag. The command itself must not directly fill blocks. The test must assert:
  - normal mode does not produce the stone fallback;
  - truncated mode runs the same generation entry point and produces stone;
  - the resulting section is visible through the normal section/network path.

### P3.1 Column stages

P3.1 column-stage context/snapshot scope is complete:

- structure starts/references and biome metadata through `ColumnStore`;
- `VanillaColumnGenerationContext` exposes cached 2D surface height/biome data and does not compute
  3D section/carver/feature positions;
- `VanillaColumnStageSnapshot` captures the fixed 16×16 height/biome data and structure counts;
- `SectionRuntime` owns one generation column context per loaded chunk and removes it on unload;
- `VanillaSectionGenerationAdapter` provides `NoiseBasedChunkGenerator` support detection, explicit
  unsupported-generator rejection, and column-stage status ordering;
- GameTests verify runtime context binding, 2D-only caches, snapshot height/biome agreement, and
  `maxy_tall` generator classification.

### P3.2 Terrain stages

P3.2 is implemented with section-target stage adapters:

- `NOISE`: `VanillaNoiseSectionSampler` samples only the target 16³ window from vanilla
  `ChunkGenerator.getBaseColumn` and fills a `LevelChunkSection`; it does not materialize a whole
  column.
- `SURFACE`: `VanillaSectionGenerationTasks.surface` runs vanilla
  `SurfaceSystem.buildSurface` against `VanillaSectionTargetChunkAccess`, a one-section
  `ChunkAccess` facade. Reads outside the target section go through
  `VanillaSectionColumnReader`, which uses final loaded state, populated in-progress sections, or
  a transient vanilla noise column in that order. The facade's generation height accessor is
  bounded to the target section, so surface writes cannot spill into another section; discarded
  write attempts are counted.
- `CARVERS`: `VanillaSectionGenerationTasks.carvers` replays vanilla's 17×17 carver-start scan
  using the vanilla biome generation settings, `CarvingContext`, `ConfiguredWorldCarver`, and a
  section-bounded `VanillaSectionCarvingMask`. Vanilla carver writes that cross the section
  boundary are discarded by the facade rather than materialized into neighbours.
- `VanillaSectionGenerationPipeline` owns the `NOISE -> SURFACE -> CARVERS` `SectionPyramid` and
  executes it through the existing `SectionGenerationExecutor`. Each step has zero section write
  radius, and a session allocates exactly one output `LevelChunkSection` regardless of level
  height.
- `VanillaSectionGenerationSession` records the executed stage trace, target/discarded write
  counts, and read-context statistics for tests and future lifecycle integration.
- Unsupported generators still fail through
  `VanillaSectionGenerationAdapter.UnsupportedSectionGeneratorException`; there is no column
  fallback.

P3.2 GameTests cover stage order and exactly-once execution, empty-section traversal,
target-only section allocation, deterministic output for the same target/seed, 1024-height
sections, unsupported-generator rejection, and unchanged vanilla `ChunkGenerator` /
`ChunkStatus` / `ChunkStep` / `ChunkPyramid` signatures.

P3.2 writes only the target section, but surface rules still read vanilla's column context
through the reader and carver geometry may attempt writes across a section boundary; those
attempts are discarded and must be produced by the neighbouring section's own stage. Exact
cross-section vanilla equivalence and full lifecycle installation remain P3.4/P3.5 gates.

The GameTest level itself uses `FlatLevelSource`; `maxy_tall` is not loaded by the GameTest
server. The 1024-height validation therefore constructs a vanilla `NoiseBasedChunkGenerator` from
the overworld noise settings and biome preset used by `maxy:maxy_tall`, with an explicit
1024-height `ChunkAccess`. A dedicated server/client run is still required to validate the actual
dimension lifecycle.

### P3.3 Features and structures

P3.3 is implemented as section-target stages on top of P3.2:

- `STRUCTURE_STARTS` and `STRUCTURE_REFERENCES` read the column-eager
  `VanillaSectionStructureIndex`. They never generate structures again and never load neighbour
  chunks; starts present in the supplied column are discoverable by their own chunk reference.
- The index resolves starts referenced by the target column but owned by a neighbour column from
  column-scoped structure data. Resolution is limited to the vanilla structure reference radius
  (the `STRUCTURE_REFERENCES` -> `STRUCTURE_STARTS` dependency radius, currently 8 chunks), checks
  only structure starts/references and bounding boxes, and never scans column height or
  materializes section block data. Resolved starts and references are deduplicated by structure
  and origin chunk.
- Reference resolution has explicit accounting. `resolvedReferenceCount` counts in-radius
  references that produced a valid intersecting start. `waitingColumns` lists referenced columns
  whose source has no data; `missingStartColumns` lists available columns with no valid start that
  intersects the target column. Both sets expose their column positions and counts, and
  `resolutionComplete()` is true only when both are empty. Out-of-radius references stay in the
  preserved reference sets but never become waitable dependencies.
- A missing start defers instead of being silently skipped. Skipping would place an incomplete
  structure, so the safer policy is to report `missingStart` distinctly and defer until the
  referenced column exposes a valid start.
- The structure index is cached only when resolution is complete. An incomplete index is returned
  for the current stage but is not stored in the session or column context, so a later
  `structureIndex()` call rebuilds from the read-only column source after data may have changed.
  Complete indexes keep their deterministic ordering and deduplication.
- `STRUCTURE_REFERENCES` uses the generic `SectionGenerationDeferralException` path when the index
  is incomplete. `SectionGenerationExecutor` stops the plan without marking the stage completed and
  without running later stages; `STRUCTURE_STARTS` remains the session status and stage trace.
  The session and pipeline result expose `structureDeferred`, the deferral reason, the missing
  dependency count, the waiting column count, and the missing-start count. No neighbour chunk is
  loaded or generated by this handoff.
- `FEATURES` is a section-scoped equivalent of vanilla `applyBiomeDecoration`. It uses vanilla
  `FeatureSorter.buildFeaturesPerStep` and `PlacedFeature.placeWithBiomeCheck`, and places
  structure starts through `StructureStart.placeInChunk` with a bounding box clipped to the target
  section.
- Feature placement runs once with the target chunk as origin, exactly like vanilla
  `applyBiomeDecoration`. There is no loop over the 3x3 centre chunks and therefore no 5x5 final
  read requirement; the target centre needs only its 3x3 final biome/column neighbourhood.
- The `FEATURES` step declares a `(1,1)` 3D write radius: one chunk horizontally and one section
  vertically. Writes for the target section are applied immediately; writes for other sections are
  routed to an explicit deferred-write ledger keyed by owning section and published to the
  cross-column bus when the stage commits. Writes outside the radius are rejected and counted.
  Nothing is silently discarded.
- `VanillaSectionDeferredWriteBus` is the cross-column delivery seam. Each owning section has an
  insertion-ordered, block-position-deduplicated ledger with last-write-wins state. Draining is
  destructive and exactly-once; the owning target stage drains its ledger before placement, so
  neighbour-origin writes become part of that section's FEATURES output. Publishing is
  deterministic, and a repeated block position keeps its original ordering slot while replacing
  the state. Production buses are per-level through `SectionRuntime`; sessions accept an injected
  shared bus for tests and future lifecycle coordination. There is no static mutable bus storage.
- A section's successful FEATURES completion marks it on the bus. A later publish for that section
  is recorded in a late-write ledger with per-section reporting instead of being applied by the
  writing stage. P3.4 slice 4 applies those writes through the owning section's lifecycle in
  deterministic order, retains them while the owning section is unavailable, and reports
  applied/pending metrics. Stage rollback republishes writes that were drained and discards writes
  staged for publication, preserving the no-partial-output contract.
- `VanillaSectionFeatureRegion` supplies routing `LevelChunkSection` views to vanilla features that
  write through `BulkSectionAccess` (for example ore features), so those writes cannot bypass the
  section ledger or deadlock on vanilla's palette locks.
- The feature stage is deterministic for the same seed and target: decoration/feature seeds are
  derived exactly as vanilla does, feature indexes are sorted per step, biome iteration uses a
  deterministic insertion-ordered set, and deferred delivery uses insertion order.
- FEATURES biome selection matches vanilla `applyBiomeDecoration` scope: all sections of the target
  chunk plus its 1-chunk-radius neighbourhood are sampled, clamped to the chunk's min/max section,
  rather than only the target section's Y band. The resulting set is cached in the column
  generation context and reused by later section stages of the same column.
- `VanillaSectionFinalStateSource` is the read-only final-state seam for already-generated
  sections and already-loaded columns. Production consults the P3.4 generated-section window for
  the requested block's section first, then only `SectionRuntime`/`ColumnStore` or
  `ServerChunkCache.getChunkNow`; it never requests chunk generation, loading, or tickets. It also
  exposes final column/section capability queries used by the feature preflight. Tests can inject
  the source through the session factory overload without changing existing signatures.
- FEATURES reads are strict. The feature region reads the overlay first, then the in-progress
  target section for target-section blocks, then the final-state source. A read outside the target
  section that cannot be satisfied by actual final state throws
  `VanillaSectionFeatureDependencyException` carrying the missing block/section. The feature path
  never consults a `NoiseColumn` and never falls back to base noise; the column reader keeps its
  transient noise model only for SURFACE/CARVERS.
- Before any feature or structure placement, the feature region preflights all eight neighbour
  columns in the 3x3 feature radius and every target-column section outside the in-progress target
  section. A failed preflight performs no writes. If a strict read fails unexpectedly after
  placement starts, the region rolls back the target-section states, overlay, deferred-write ledger,
  block entities, post-processing marks, and write counters, then defers the stage.
- A deferred FEATURES stage preserves the previous `CARVERS` status: the session removes FEATURES
  from its stage trace, the executor result does not report FEATURES as completed, and the session
  and pipeline result expose `featuresDeferred`, the deferral reason, and the missing-dependency
  count. Dependency failures are converted into deferral; unrelated runtime failures still roll
  back and propagate as programming errors.
- Final-state hits for feature reads are counted separately and exposed as
  `finalStateReadCount` (plus per-column and per-feature getters) on the session and pipeline result.
  `baseNoiseFallbackReadCount` now counts only the SURFACE/CARVERS column reader; feature counts are
  never included.

P3.3 GameTests cover stage execution, structure starts/references and bounding-box splitting across
section boundaries, neighbour-structure resolution within the vanilla reference radius, duplicate
start/reference suppression, cross-section neighbour bbox placement, feature vertical-radius
routing/rejection and duplicate accounting, full-column 3x3 biome collection with a constructed
source, single-target-origin placement counts, a 3x3-only final-state region that completes without
deferral, neighbour-origin deferred delivery drained exactly once by the owning target stage,
deterministic bus ordering/deduplication, late-write reporting after FEATURES completion, strict
final neighbour reads that never use base noise, unavailable-final-state deferral that preserves
CARVERS and leaves the target section unchanged, rollback of a strict-read failure after placement
starts, target-section/overlay precedence over neighbour final state, transient noise reads
remaining available to SURFACE/CARVERS, deterministic output, empty-section traversal, no
full-column array materialization, and unchanged vanilla generation API signatures. Structure
handoff tests additionally cover deferral at STRUCTURE_STARTS for an unloaded neighbour, retry
resolution after source data arrives without reusing the unresolved snapshot, distinct
missing-start deferral for an available column without a valid start, and preserved out-of-radius
references that never query the column source. Feature tests inject a complete synthetic final
region through the final-state source; they do not weaken the strict-read assertions.

Remaining P3.3 limitations:

- the structure handoff itself is closed and the P3.4 slice-3 production runner retries a deferred
  STRUCTURE_REFERENCES task when the scheduler is notified about the referenced column. Missing
  section access requests FEATURES through the scheduler by default, P3.4 slice 6 extends that to
  existing usable sections only when `sectionGenerationEnabled` is opted in, and any deferred stage
  is retried by the scheduler; broader chunk-lifecycle requests beyond section access are still not
  wired, and no chunk is force-loaded to close the gap;
- FEATURES now has a production runner and missing-section access requests FEATURES. The production
  final-state source only observes already-loaded columns and generated-window entries, so a fresh
  column whose neighbours and non-target sections are not final defers instead of generating with
  incomplete state; broader dependency driving beyond access is still a P3.4/P3.5 gate;
- the cross-column bus delivers pending writes when the owning section's FEATURES stage runs, and
  P3.4 slice 4 applies late writes after FEATURES completion through the owning section's lifecycle.
  Writes for an unavailable owning section stay in the late ledger until the section becomes
  available instead of being dropped;
- exact feature/structure equivalence for unavailable neighbours is not claimed and remains a
  P3.5 acceptance gate. No chunk is force-loaded to close this gap;
- target-origin placement now matches vanilla `applyBiomeDecoration` origin semantics, but exact
  equivalence for all cross-column write orders is still a P3.5 acceptance gate.

### P3.4 Lifecycle integration

P3.4 is split into slices. Slice 1 (generated-section window), slice 2 (generation scheduler and
dependency holds), slice 3 (production runner and exposure barrier), slice 4 (late-write delivery),
slice 5 (automatic access generation and generated-only exposure status), slice 6 (opt-in
activation and generated-section tracking), slice 7 (explicit post-FEATURES generated-section
lifecycle), and slice 8 (real-runner cancellation/source-loss stress and cleanup) are implemented.
Real-dimension validation remains pending.

#### P3.4 slice 1: generated-section window (implemented)

- `VanillaSectionGeneratedWindow` is a bounded per-level map keyed by `SectionPos.asLong()`. Each
  entry stores a generated `LevelChunkSection` and its current `SectionStatus` (CARVERS, FEATURES,
  or an earlier stage; FULL publication is rejected).
- `SectionRuntime` owns one window per level and exposes publish/replace, status-gated read,
  retain/release pinning, column discard, and metrics APIs. The window is capped at 4096 entries:
  publication evicts the oldest unpinned entries, and a publication is rejected when every entry
  is pinned.
- Pinning protects an entry from eviction and from column discard while a feature dependency is
  being read. A discarded entry with live pins is marked discard-pending and removed when its last
  pin is released. `onChunkUnload` discards the column's entries and level close clears the window.
- `VanillaSectionFinalStateSource.LoadedColumns` reads the generated window first for the requested
  block's section (minimum status CARVERS), then falls back to `ColumnStore`/`getChunkNow`.
  `hasFinalSection` also accepts a generated entry at or after CARVERS. The source still never
  creates, loads, generates, or tickets a chunk.
- Generated window entries are non-exposed: publishing or reading never creates a holder, marks a
  section FULL, materializes `LevelChunk` state, or queues network traffic.
- GameTests cover final-state reads from a generated CARVERS section that is not a `LevelChunk`,
  status gating and replacement, pin/discard/release lifecycle, column unload and level clear, no
  forced loading, bounded eviction, and metrics. Publishing and reading remain non-exposed:
  FEATURES placement semantics and P3.3 strict/defer behavior are unchanged.

#### P3.4 slice 2: generation scheduler and dependency holds (implemented)

- `SectionGenerationScheduler` is a per-level scheduler driven by `SectionGenerationTask` plans and
  `SectionGenerationDependencyIndex` ownership. It exposes `request(sectionPos, targetStatus)`,
  `cancel(sectionPos)`, `cancelColumn(chunkKey)`, `cancelAll()`, bounded `tick(workBudget)` /
  `drain()`, and dependency notifications for deferred work.
- The scheduler is connected to `SectionRuntime` request/cancel/tick lifecycle: `SectionRuntime`
  owns one scheduler, ticks it within the level tick budget, cancels the column on chunk unload,
  notifies deferred tasks when a column arrives, and clears all tasks and pins on level close.
  `SectionRuntime` also exposes scheduler access, request, cancel, and column-cancel entry points.
  Slice 2 deliberately left the production stage runner disabled; slice 3 connects it to the real
  section pipeline without changing any `ChunkGenerator` API.
- A target request plans its full 3D dependency window through `SectionGenerationTask`. Each
  required `(position, status)` is scheduled as its own task; tasks at the same position form an
  ordered chain when a later request needs a higher status. A shared dependency is represented by
  one task and one dependency-index entry with multiple owners, so concurrent requests cannot
  duplicate its work or future.
- A task runs only after every planned dependency has reached the required status and its
  predecessor chain is complete. Dependency edges are directed toward earlier statuses, and
  scheduler edge insertion rejects cycles. Planning, completion, and stage starts are queued and
  driven by `tick`/`drain`, so a synchronously completed stage cannot recurse, deadlock, or exceed
  the work budget.
- Column pins are acquired when a task is created and section pins when a task completes. Completed
  dependency tasks and generated sections remain pinned until every dependent has completed or
  been cancelled. All pins are released on retirement, cancellation, column unload, or level close.
- Cancelling a source request or unloading its column cancels the request, cascades to dependent
  tasks, cancels or retires orphaned dependencies, and releases their pins. Shared dependencies
  survive while any owner remains.
- A deferred stage result keeps the last completed status, does not complete the request, and is
  retried after a delayed tick or an explicit dependency/column notification. Retries are bounded
  per tick and never spin; `STRUCTURE_REFERENCES` can therefore be retried when referenced column
  data becomes available without force-loading a chunk.
- The scheduler also bounds the number of dependencies per task and exposes counters for tasks,
  dependencies, deferrals, retries, completions, cancellations, failures, and queued work.

Unit tests cover dependency ordering and shared-dependency deduplication, target waiting for an
unavailable dependency, deferred retry after dependency notification, cancellation/column-unload
cascade with pin release, bounded non-recursive ticks, and rejection of an oversized dependency
window.

#### P3.4 slice 3: production runner and exposure barrier (implemented)

- `SectionRuntime` now supplies the scheduler's instance stage runner
  (`runScheduledGenerationStage`). The runner resolves the target `ColumnStore` strictly from the
  runtime's already-loaded column map. A missing column returns a deferred executor result with a
  reason and dependency count; it never calls `getChunk`, requests generation, adds a ticket, or
  creates a `ColumnStore`.
- The production runner constructs a `VanillaSectionGenerationSession` from the loaded column
  chunk, the level's `ChunkGenerator`/`RandomState`, the runtime column context, the runtime
  structure column source, the loaded-column final-state source, and the runtime deferred-write
  bus. Unsupported generators still fail through the existing section adapter; there is no column
  fallback.
- The pipeline now accepts an explicit `fromStatus`/`targetStatus`; the runner passes the
  scheduler's statuses and caps the target at FEATURES. A resumed task seeds the target section
  from the generated window and resumes session status so skipped stages are not replayed and
  deferred-stage start status is preserved. If a resume seed is unavailable, the runner replays
  from EMPTY instead of building on an absent section.
- After a run, the runner publishes the target `LevelChunkSection` into the generated window at
  the achieved CARVERS or FEATURES status. FULL publication is never attempted. Structure and
  FEATURES deferrals are mapped into the executor result's deferred status/reason/count, and a
  deferred FEATURES stage is removed from completed statuses, so the existing scheduler deferral
  and retry path drives both cases. Pins and release remain scheduler-owned.
- Exposure barrier: `materializeSectionInternal` and `attachAccess` prefer a generated section at
  FEATURES over the LevelChunk section and install that exact section for block access. Generated
  entries below FEATURES remain internal feature-read state only: they are not attached as
  materialized access, not marked FULL, not exposed through holders, and not queued for network.
  A section without a generated FEATURES entry keeps the existing LevelChunk-backed behavior.
  `ensureSectionAccess` therefore continues to return `NO_COLUMN`/`MATERIALIZE_FAILED` for a
  missing column instead of generating a full column. Network delivery remains the existing
  materialized-LevelChunk path; no generated-section network protocol is added in this slice, and
  generated sections are only network-eligible after the FEATURES materialization barrier.

New GameTests use the production runner with loaded test columns and existing final-state
fixtures. They cover CARVERS publication from a loaded column, deferred FEATURES retry through the
production runner with CARVERS preserved then FEATURES published, deferred STRUCTURE_REFERENCES
retry after a neighbour column/start becomes available, no generated exposure below FEATURES and
FEATURES preference in materialization/access, and missing-column deferral with no forced chunk
load or `ColumnStore` creation.

#### P3.4 slice 4: late deferred-write delivery (implemented)

- `VanillaSectionDeferredWriteBus` now exposes per-section `lateWrites` (non-destructive snapshot)
  and `drainLate` (destructive, ordered, exactly-once) in addition to the pending ledger, plus a
  single optional `LateWriteListener` callback. The listener is invoked after a late publish is
  recorded and outside the bus monitor; there is no static listener or ledger state.
- `SectionRuntime` registers one listener per level. A late write is applied immediately when the
  owning section has a generated FEATURES section or materialized `SectionData`/LevelChunk section.
  Otherwise it stays in the late ledger; the runtime retries after generated FEATURES publication,
  materialization, or access attachment. A failed application requeues the unapplied writes in
  sequence order and logs the failure instead of dropping them.
- Application preserves publish order and last-write-wins for repeated positions. Each drained
  write is applied once; the bus reports total late publishes, pending late writes, and applied late
  writes. Applied writes mark section data dirty and, when the target is actually exposed, reuse the
  existing sky-light/block-light checks and `queueSectionNetwork` path.
- GameTests cover ordered application to generated FEATURES, repeated-position last-write-wins,
  exactly-once application across materialization, unavailable-section retention, listener
  notification, read/drain APIs, and pending/applied metrics.

#### P3.4 slice 5: automatic access generation and generated-only exposure status (implemented)

- `ensureSectionAccess`/`ensureSection` still prefer an existing generated FEATURES section or a
  usable loaded LevelChunk section. When neither exists, the runtime requests FEATURES through the
  per-level scheduler and immediately returns the new non-ready `GENERATION_REQUESTED` status.
  Requests are deduplicated per section, never call `getChunk`/force a column load, and are
  cancelled through the existing scheduler column-unload/cancel path.
- Successful requests are queued by the completion callback and flushed on the server thread after
  the scheduler tick. Only a result that reached FEATURES is materialized through the existing
  FEATURES barrier; deferred, failed, or cancelled requests enqueue no exposure. The completion
  queue is bounded by the scheduler's active requests and cleared on level close.
- Generated FEATURES materialization reuses the existing LevelChunk materialization/light/network
  path and queues the existing section packet. There is no generated-only packet protocol. Generated
  sections below FEATURES remain internal: they do not queue network sections, do not update
  light/sky sources, and are not attached as materialized access.
- GameTests cover a single deduplicated request for missing-section access, immediate non-ready
  return with no forced chunk load or `ColumnStore`, deferral on a missing column, cancellation and
  task retirement, no sub-FEATURES light/network exposure, and FEATURES materialization entering the
  existing network queue, sky-light source update, and materialized LevelChunk path.

#### P3.4 slice 6: opt-in activation (implemented)

- `Config.SECTION_GENERATION_ENABLED` (`sectionGenerationEnabled`) is the explicit opt-in flag for
  P3 section generation. It defaults to `false`, and production still requires
  `sectionLifecycleEnabled`, so shipped defaults keep the existing vanilla LevelChunk path and only
  missing-section access requests generation.
- When enabled, `ensureSectionAccess` requests FEATURES even when the current LevelChunk already has
  a usable section, unless that section is already present in the generated window at FEATURES or
  is recorded as produced/materialized by P3 generation. Requests remain deduplicated by the
  existing pending-access map and scheduler task sharing.
- Generated FEATURES publication records the section in a per-level tracking set. The record is
  independent of the bounded generated window, so window eviction or column discard of the window
  entry does not cause repeated regeneration. Materialization from a generated FEATURES section also
  records the section defensively.
- Column unload removes the column's generated-section records after discarding its window entries;
  level close clears the whole tracking set with the other level state. A missing section still
  requests FEATURES without the flag and never forces a chunk/column load or `ColumnStore`.
- GameTests cover disabled-flag LevelChunk materialization without requests, enabled-flag
  FEATURES request deduplication for an existing usable section, record survival across window
  eviction with no duplicate request, unload/close tracking cleanup, and missing-section requests
  with no forced column load.

#### P3.4 slice 7: explicit post-FEATURES generated-section lifecycle (implemented)

- `GeneratedSectionLifecycle` owns the explicit exposure sequence for generated FEATURES
  materialization: `FEATURES -> INITIALIZE_LIGHT -> LIGHT -> SPAWN -> FULL`. Entries keep their
  insertion order and stage trace, and are removed on dematerialization, column unload, and level
  close.
- `INITIALIZE_LIGHT` installs the generated section into the owning `LevelChunk`, restores its
  block entities/ticks/block light, updates the section sky-light sources, queues the chunk
  sky-light flush, and invokes the existing light lifecycle load hook.
- `LIGHT` is the only stage that can remain pending across ticks. It requires the chunk sky-light
  flush and light-engine work to be clear and the section sky `DataLayer` to exist. While pending,
  `SectionData` and holder persisted status stay at `LIGHT`, no network is queued, and
  `ensureSectionAccess` returns the new `LIGHT_PENDING` status with the materialized data/section
  but not `READY`. Tick ordering is deterministic: ticket purge/update, scheduler, sky-light
  flush, generated-lifecycle advancement in insertion order, then network flush.
- `SPAWN` is an explicit no-op barrier. Original-mob spawning remains a column/vanilla concern
  (`spawnOriginalMobs`); section materialization has no section-level spawn work. Keeping the stage
  explicit gives future section-scoped spawn hooks a stable point after light readiness and before
  `FULL`.
- `FULL` is the only transition that marks `SectionData` and the holder persisted status `FULL`,
  installs `VanillaSectionAccess`, and queues the existing section network packet. Generated
  sections are therefore never `FULL`, `READY`, or network-eligible before their post-FEATURES
  stages complete. `flushSectionNetwork` keeps its independent light-readiness check as a final
  guard.
- Normal LevelChunk-backed materialization is unchanged: it still reaches `FULL`/`READY`
  immediately and never creates a generated lifecycle entry. The explicit sequence applies only to
  generated FEATURES materialization.
- Lifecycle status and metrics are exposed for tests and diagnostics:
  `generatedSectionStage(pos)`, `generatedSectionLifecycleTrace(pos)`,
  `isGeneratedSectionFull(pos)`, `generatedSectionFullCount()`,
  `generatedSectionLightWaitCount()`, and `generatedSectionLifecycleMetrics()`.
- Unit tests cover stage ordering, out-of-order/terminal rejection, restart, column discard, and
  clear. GameTests cover the exact stage trace, `LIGHT_PENDING` data without `READY` or network,
  network delivery after `FULL`, the unchanged immediate normal LevelChunk path, column unload
  reset, and level close metric reset.

#### P3.4 slice 8: real-runner cancellation/source-loss stress and cleanup (implemented)

- `SectionGenerationPinListener` now has a default `discardSection` hook. The scheduler invokes it
  only for cancellation cascades (including orphaned dependencies retired because their last owner
  was cancelled), never for normal completion retirement. A running task that becomes orphaned is
  now cancelled instead of surviving until its late completion; the late callback checks
  `retired` and cannot expose the cancelled request.
- `VanillaSectionGeneratedWindow.discard` removes one entry or marks a pinned entry
  discard-pending, so cancellation can drop partial CARVERS/earlier terrain without breaking
  feature-read pins. `SectionRuntime` uses this hook to discard only sub-FEATURES entries; completed
  FEATURES entries remain valid generated terrain.
- `SectionRuntime.cancelGeneratedSection` now clears the pending access future, every queued
  exposure, and any non-FULL post-FEATURES lifecycle entry for the section; completed FEATURES
  terrain stays in the window so a later access can restart the exposure sequence. A FULL lifecycle
  entry is terminal and is not removed by cancellation. `cancelGeneratedColumn` clears pending
  access entries and the completed-exposure queue for the column, discards partial generated-window
  entries and the column's pending/late write ledgers, and releases scheduler pins/column pins.
  `onChunkUnload`
  additionally discards all generated-window entries and post-FEATURES lifecycle entries for the
  column and clears generated FEATURES tracking. No exposure callback can run for a cancelled
  section or column.
- Per-column unload also removes late-write ledger entries, including completed-section markers, so
  a later reload cannot apply writes belonging to a lost source column. Existing `LIGHT_PENDING`
  entries are removed with their lifecycle entry; they are never promoted to FULL, network, or
  light state by unload.
- GameTests now drive the real production runner (no synthetic stage results) through:
  cancellation while 3x3x3 dependencies are pending/completed and pinned; repeated in-flight
  real-runner request/cancel cycles with a late completion callback; repeated missing-column access
  request/cancel cycles; unload during planned real generation; and unload during `LIGHT_PENDING`.
  They assert task/dependency counts, column/window pin release, window-entry cleanup, pending
  access/exposure cleanup, lifecycle cleanup, late-write cleanup, and the absence of partial
  FULL/network/light state.
- Unit tests cover cancellation discarding cancelled and orphaned dependency sections and a
  cancel-then-request-again cycle producing one fresh task chain with no stale dependency
  completions.

Remaining slice-8 gaps:

- stress coverage is single-threaded on the server thread; worker/thread handoff and cancellation
  during an actual off-thread stage execution remain P3.5 work;
- unloading a real `maxy_tall` dimension, long view-distance pressure, and cancellation races
  against real light-engine/network batching still require the P3.5 acceptance run.

P3.4 implementation status:

- The current exposure contract intentionally reuses LevelChunk materialization, the existing
  packet/light path. No generated-only packet protocol is needed while a full column holder exists;
  generated-only network delivery is explicitly gated off.
- `INITIALIZE_LIGHT`, `LIGHT`, `SPAWN`, and `FULL` now have explicit ownership for generated
  sections through `GeneratedSectionLifecycle`; they are not separate scheduler pipeline steps and
  still reuse the existing LevelChunk light/network path. Normal LevelChunk materialization is
  intentionally not routed through the generated lifecycle. `SPAWN` is an explicit no-op because
  original-mob spawning remains a column/vanilla stage.
- In-flight cancellation and source-loss behavior are now covered against the real production
  runner as well as the scheduler seam: pending/running dependency cancellation, section-access
  cancellation, repeated request/cancel cycles, column unload during planned generation, and unload
  during `LIGHT_PENDING` all clean scheduler tasks/dependencies/pins, pending access and exposure
  queues, generated-window entries/pins, lifecycle entries, and column late-write ledgers.
- The generated lifecycle light/network ordering is test-validated with the GameTest light engine;
  real `maxy_tall` light latency, long view distances, packet batching, same-seed/load-order
  equivalence, and cross-column late-write determinism remain P3.5 acceptance gates.

### P3.5 Acceptance

- same seed matches vanilla terrain in the original generated range;
- different load orders produce identical sections;
- every section stage order is complete;
- empty and structure-only sections traverse the full pipeline;
- section count increases generation work; total height does not increase per-section work;
- no full-height scans.

## 4. Open Decisions

- generation dependency index representation under the sparse source-row model;
- worker/thread ownership for section stage tasks;
- exact initial feature vertical radius and per-generator overrides;
- structure bbox clipping and feature write ordering;
- cancellation when a source view disappears during generation;
- `ChunkGenerator` opt-in adapter behavior for non-vanilla generators;
- how debug truncation mode maps to production generation-disabled behavior.

## 5. NeoForge / Terrain Mod API Compatibility

This is the **P3-B** compatibility gate. P3 must be additive and must not replace or rewrite the public `ChunkGenerator` pipeline. P3-A is vanilla-only; the API research below is a guardrail for the vanilla implementation, while mod-specific validation is deferred to P3-B.

**Stage constraint:** although `design.md` 5.3 lists a column compatibility option for generators outside the section-aware set, P3 explicitly forbids keeping a column fallback. Unsupported generators are not activated for P3; there is no silent whole-column generation fallback in this phase.

### 5.1 APIs that must remain intact

- `ChunkGenerator` instance and codec registration; no signature changes to:
  `createBiomes`, `createStructures`, `createReferences`, `fillFromNoise`, `buildSurface`, `applyCarvers`,
  `applyBiomeDecoration`, `spawnOriginalMobs`, `getBaseHeight`, `getBaseColumn`, `getSpawnHeight`, `getGenDepth`.
- Global `ChunkStatus`, `ChunkStep`, `ChunkPyramid`, and their call semantics. MaxY's
  `SectionStatus`/`SectionStep`/`SectionPyramid` remain parallel internal types.
- `WorldGenRegion`, `ChunkAccess`, `StructureManager`, `RandomState`, biome source, structure sets,
  feature sorters, and datapack worldgen codecs.
- NeoForge events such as chunk load/save/unload and `ChunkDataEvent`; section generation must
  still produce the expected column-level events and facade state.

### 5.2 Compatibility modes

| Generator case | P3 behavior |
|---|---|
| Vanilla `NoiseBasedChunkGenerator` / datapack generator | Native section adapter only if it preserves the same `ChunkGenerator` calls and stage semantics. |
| TerraBlender / Biomes O' Plenty | Native adapter is feasible because the underlying fill is still vanilla `NoiseBasedChunkGenerator`; preserve TerraBlender biome injection, `fillBiomesFromNoise`, surface rules, and `featuresPerStep`/`validate` lifecycle. | 
| Lithostitched consumers (Tectonic, Terralith, Regions Unexplored) | Dedicated adapter/opt-in only. Its `RandomState`/noise-router wrappers, `featuresPerStep`, `buildSurface`, and `NoiseChunk` hooks must be proven by probe; not generic native support. |
| Modded `ChunkGenerator` that opts into the section-aware interface | Section adapter with an explicit contract for which stages are overridden. |
| Unadapted modded generator | **P3 is not activated for that generator/dimension; report unsupported with a clear diagnostic. Column fallback is forbidden in P3.** |
| Generator with custom `ChunkStatus`/pipeline or invasive mixins | Unsupported unless its author provides an adapter; no section generation and no column fallback. |

The compatibility interface should be additive and optional; it must not force existing terrain mods
to change their `ChunkGenerator` implementations. Unsupported generators must fail explicitly
rather than silently using a column-generation fallback.

A mixin-added section-aware capability interface is acceptable, but modifying `ChunkGenerator`
method bodies or signatures globally is not. TerraBlender/BOP can be native P3 targets because the
actual fill remains `NoiseBasedChunkGenerator`; Lithostitched-family support requires a dedicated
adapter because its mixins change `RandomState`, noise-router, `featuresPerStep`, `buildSurface`, and
`NoiseChunk` behavior. Until that adapter is proven, those generators are unsupported for P3, not
silently column-generated.

### 5.6 Section-band FEATURES and P3-B (2026-11-17)

FEATURES is section-local and deterministic: a section's result depends only on its own CARVERS
state and its 3x3x3 neighbours' CARVERS snapshots, never on generation order.

- **Placement**: the column's vanilla `PlacedFeature.placeWithBiomeCheck` still runs per section;
  `PlacedFeatureMixin` wraps only the `ConfiguredFeature.place` call in `placeWithContext`'s
  lambda, placing top-level positions inside the section's 16 blocks, each with its own random
  derived from (decoration seed, step, feature index, position index). Placement modifiers and other
  mods' injections into `placeWithContext` run unchanged. Nested placements are not filtered.
- **Structures**: vanilla `StructureStart.placeInChunk` with the section box; `StructureStartMixin`
  lets only the owning section (bottom of the structure box, clamped) run `Structure.afterPlace`,
  with the column box.
- **Reads**: target section working state; 3x3x3 window from the generated window's CARVERS
  snapshot (missing -> defer); outside the window, the column's NOISE profile.
- **Writes**: within +-1 section/chunk; routed writes are applied after the section's own features,
  own writes win, between neighbours a fixed source priority decides (`WriteProvenance`).
- **Preliminary surface**: `NoiseChunkMixin` widens vanilla's scan bounds instead of replacing the
  method.

P3-B validation items introduced by this:

- features whose behaviour depends on other features placed nearby (attachments to trees, etc.) do
  not see neighbouring sections' features;
- tall features rooted near a section top are clipped above +1 section;
- `Structure.afterPlace` overrides receive the column box once per column, from the owning section;
- NOISE/SURFACE/CARVERS of different sections of one column run in parallel on worker threads;
  mods caching per `ChunkPos` (not per `ChunkAccess`) in those stages must be validated;
- generators overriding `applyBiomeDecoration` need the opt-in section-aware interface; there is no
  column-plan adapter.

### 5.7 Column noise evaluation, its limit, and the generator API (2026-11-19)

A managed column's NOISE-stage data (all heightmap types and the per-block category profile) is
derived from a full evaluation of the generator's noise over its noise range, with vanilla
`doFill` semantics. This is exact for any datapack or terrain mod because it does not analyse the
density functions: `DensityFunction.compute` is opaque, mods can register new function types, and a
closed form for "where is the surface" exists only for function shapes MaxY knows. The cost follows
the generator's noise range (`noiseSettings.clampToHeightAccessor(level)`), not the build height:
`maxy:maxy_tall` is 1024 blocks high with the 384-block overworld noise and costs the same per
column as the overworld.

- Limit: without a provider, a managed dimension whose noise range exceeds
  `MaxYApi.MAX_FULL_EVALUATION_NOISE_HEIGHT` (2048) is refused. All dimensions load at server start,
  so the violation is only recorded and logged at load; entering the dimension (portal or `/tp`,
  `EntityTravelToDimensionEvent`) is cancelled, players are saved where they are, and the server
  crashes on its next tick with the MaxY report. A player saved inside such a dimension is moved to
  the overworld spawn at login first. Metadata generation requested there also triggers the crash.
- API, batch 1 (`com.maxy.api.ColumnNoiseProvider`, registered per noise settings key with
  `MaxYApi.registerColumnNoiseProvider`): a generator supplies the declared column values itself
  (every heightmap type, the NOISE-stage profile) and is exempt from the limit. Values must equal the
  full evaluation; malformed data is rejected. Later batches declare further column-level values
  (for example the preliminary surface) the same way.
- No second evaluation: the column pass also records the exact blocks `doFill` writes and its
  fluid post-processing marks (`ColumnNoiseBlocks`, run-length per block column, in memory only).
  Section NOISE decodes its 16 blocks from them instead of evaluating the noise again; it falls back
  to `fillFromNoise` when the metadata came from disk or a provider, or the generator overrides
  `fillFromNoise`. A mixin into vanilla `doFill` that changes blocks is not seen by either the column
  pass or the decode.
- SURFACE reads nothing below its section: vanilla's per-column loop stops at the section bottom,
  and the stone-run bottom below a block (`stoneDepthBelow`, CEILING conditions) comes from the
  profile when the run continues below the section, exact for any rule offset (the former 16-block
  window assumed vanilla's small CEILING thresholds).
- Vanilla BIOMES is skipped for managed columns (unless the generator overrides `createBiomes`):
  it filled every section of the column. A section fills its own biomes at section NOISE; until a
  section is loaded, `ChunkAccess.getNoiseBiome` answers from the biome source (the same values),
  so fresh, unloaded and reloaded placeholder sections no longer report plains.
- Vanilla searches that need real blocks run in a generate-on-read scope
  (`SectionRuntime.generatingReads`): a read of a section awaiting generation (or saved but not
  loaded) generates/loads and installs it first, as vanilla's blocking `getChunk` does. Initial
  spawn and player spawn searches are unbounded (they stop at the first solid block); the nether
  portal exit search is limited to the vertical view distance around the exit Y, both the new-portal
  scan and the POI lookup.
- POI queries visit only the sections of their height range: `getInRange` (all distance queries)
  skips sections farther than its distance in Y, exact; `getInSquare`/`ensureLoadedAndValid` cover
  the generate-on-read band when one is active, otherwise the build height as in vanilla.
- Snow and ice (`freeze_top_layer`, any placement of `SnowAndFreezeFeature`) are section-covered:
  every section runs the feature and handles only the block columns whose MOTION_BLOCKING surface
  lies in its band. The surface comes from the blocks the section reads (its own section as
  decorated so far, its ±1 neighbours as generated, above that the NOISE profile), so carved
  surfaces get snow on the carved ground and grass under snow is snowy. Vanilla's version (NOISE
  heightmap, run once from the level bottom) is not used in section passes. Limits: leaves placed
  into this section later by another section's trees do not get snow; a column carved down through
  more than the section above the surface reads that part from the NOISE profile (no snow below it).
- Feature heightmap queries still return the NOISE-stage heightmaps (vanilla primes them after
  carvers). Placements that need ground (trees, flowers: block-survival filters) are skipped on
  carved-away ground instead of floating.

### 5.3 High-risk API boundaries

- Passing a partial-column `ChunkAccess`/`WorldGenRegion` to a mod that expects a complete column
  can break structure placement, feature neighbor reads, height queries, and block writes.
- Calling `ChunkGenerator` methods once per section where the generator expects one call per
  column can duplicate structures/features or change random draw order.
- Replacing `ChunkStatus`/`ChunkPyramid` globally can break mods that inspect generation status.
- Skipping `ChunkEvent`/`ChunkDataEvent` can break storage and compatibility hooks.
- Mods that mixin into `ChunkGenerator` internals may not be observable by an adapter; these are
  unsupported unless explicitly validated. P3 must not silently switch to column fallback.

### 5.4 Required compatibility evidence

Before claiming P3 generation compatibility:

1. A probe `ChunkGenerator` records calls and arguments for every stage; P3 must call each
   generator method once with the expected column/section context and stage order.
2. Same-seed terrain comparison in the original height range against vanilla generation.
3. Unsupported-generator diagnostic test: a deliberately unadapted generator must not activate P3,
   must not use column fallback or silent slicing, and must report the unsupported generator clearly.
4. Datapack structure/biome/feature and a representative modded generator smoke test.
5. Event/serialization test: chunk load/save/unload, heightmaps, block entities, and entities
   survive through the section path.
6. No public `ChunkGenerator`/`ChunkStatus`/`ChunkPyramid` API changes in the final diff.

Representative compatibility targets to validate before release include TerraBlender/NoiseBased,
Tectonic/ReTerraForged-style generators, Terralith-style datapack worldgen, and YUNG-style
structure mods. A target that is not tested must be marked unsupported, not as
section-generation-compatible and not as column fallback.

### 5.5 Subthread research summary

A separate research thread checked the NeoForge 1.21.1 API and representative terrain mods.

Verified common integration points:

- datapack overrides of dimension/noise settings, density functions, biomes/features/structures;
- biome-source injection through TerraBlender/Lithostitched and NeoForge biome modifiers;
- surface rules, noise routers/density functions, and structure APIs;
- `ChunkGenerator` overrides are used by some mods, but the popular 1.21.1 terrain mods surveyed
  primarily use datapacks, `NoiseBasedChunkGenerator`, TerraBlender, or Lithostitched rather than
  replacing the whole column pipeline.

Verified API constraints:

- `ChunkStatus`/`ChunkStep`/`ChunkPyramid` are public types but there is no supported registration
  path for custom statuses/steps into the vanilla pipeline; `ChunkGenerationTask` is internal.
- NeoForge exposes `featuresPerStep` refresh behavior; TerraBlender/Lithostitched depend on its
  lifecycle and biome-modifier application.
- `ChunkEvent`/`ChunkDataEvent`, attachments, structure modifiers, and heightmap serialization are
  compatibility-sensitive.

Research sources:

- https://mappings.dev/1.21.1/net/minecraft/world/level/chunk/ChunkGenerator.html
- https://github.com/neoforged/NeoForge/blob/1.21.1/patches/net/minecraft/world/level/chunk/ChunkGenerator.java.patch
- https://github.com/Glitchfiend/TerraBlender/tree/1.21.1
- https://github.com/Apollounknowndev/tectonic/tree/stonecutter
- https://github.com/Apollounknowndev/lithostitched/tree/1.21
- https://github.com/YUNG-GANG/YUNGs-API/tree/1.21.1
- https://github.com/racoonman2/ReTerraForged/tree/1.20.2 (closest available source; 1.21.1 ports not canonical)
- https://github.com/Yucareux/Tellus/blob/main/src/main/java/com/yucareux/tellus/worldgen/EarthChunkGenerator.java
- https://github.com/Apothicon02/Hydrological/blob/1.21.1/src/main/java/com/Apothic0n/Hydrological/mixin/NoiseBasedChunkGeneratorMixin.java
- https://modrinth.com/datapack/terralith (distributed 1.21.1 artifact; source repo is not current)

Chunk-level dependency findings:

- A direct re-invocation of an existing whole-column `ChunkGenerator` method once per section is
  not valid; it would duplicate structures/features or mutate column-wide state.
- P3 may implement **section-scoped stage adapters** for `createBiomes`, `fillFromNoise`, and
  `applyCarvers`; these adapters must provide full-column read context and section-target write
  filtering. They are new adapter code, not repeated calls into the original method.
- `buildSurface` remains column-context work.
- `createStructures`, `createReferences`, `applyBiomeDecoration`, and `spawnOriginalMobs` have
  column/chunk-level semantics: structure starts/references, feature placement, and original mob
  spawning must be coordinated once per column, or replaced by an explicit section-aware feature
  planner. Calling them once per target section is not sufficient.
- `getBaseHeight`/`getBaseColumn`/`getFirstFreeHeight`/`getFirstOccupiedHeight` remain column
  queries; probes must record them but must not assert a once-per-chunk count.

Representative chunk-dependent cases found by the probe:

- **Tellus**: custom `EarthChunkGenerator extends ChunkGenerator`, full-height
  `fillFromNoise`, all sections, full `getBaseColumn`; **unsupported for no-fallback P3**.
- **Hydrological**: mixin replaces `NoiseBasedChunkGenerator.doFill` with a whole-chunk fill;
  **unsupported for no-fallback P3**.
- **TerraBlender / Biomes O' Plenty**: no custom fill, but depend on exact
  `fillBiomesFromNoise`/`featuresPerStep`/`validate` lifecycle; conditional section adapter only.
- **Lithostitched consumers (Tectonic, Terralith, Regions Unexplored)**: noise-router,
  `RandomState`, `featuresPerStep`, `buildSurface`, and `NoiseChunk` hooks; explicit adapter/opt-in
  required.
- **YUNG-style structures**: chunk-granular structure starts/references and `WorldGenRegion`
  writes; preserve the structure API and test cross-section/cross-chunk pieces.

The highest-risk assumptions are whole-chunk biome fill, column surface-rule context, NoiseChunk
vertical layout, chunk-granular structures, and `featuresPerStep` ordering. These must be covered by
the compatibility tests above; P3 does not retain a column fallback.

## 6. Relationship to Existing Evidence

P1/P2 gate closure evidence remains authoritative for lifecycle/tick/sync behavior. P3 work adds generation only; it must not regress:

- 149/149 unit tests, including generic section-stage deferral handling, the P3.4 slice-2
  scheduler dependency/dedup/wait/retry/cancellation/pin/budget tests, adjacent-target cycle
  regression coverage, and slice-7 generated lifecycle ordering/reset tests;
- 129/129 GameTests with the P3.1 column-context, P3.2 NOISE/SURFACE/CARVERS, P3.3
  feature/structure/full-column-biome/single-origin-placement/3x3-preflight/deferred-bus/
  strict-final-state/deferral/rollback/structure-handoff tests, the P3.4 slice-1 generated-window
  tests, the slice-3 production-runner/exposure-barrier tests, the slice-4/5 late-write,
  automatic-access-generation, and light/network exposure-barrier tests, the slice-6
  opt-in activation/tracking tests, the slice-7 generated post-FEATURES lifecycle tests, and the
  slice-8 real-runner cancellation/source-loss cleanup tests;
- client autotest PASS_WITH_WARNINGS;
- `/maxy selftest` 26/0;
- persisttest setup/check PASS;
- loadtest 500 PASS.

Sodium/Iris remains manual-only and is not part of the automated P3 gate.
