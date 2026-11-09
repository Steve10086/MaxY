# H3 Performance Optimization Plan

Status: fixed single-task plan, 2026-11-08; updated with the completed `simulationDistance` prerequisite, final D4 performance run, and D4 closure note. H3 remains open because the H3b vertical tail is an accepted D4 residual but not an H3 validation result. This document defines one optimization task; it is not a general roadmap.

## 1. Scope

### In scope

- H3a: MaxY-only overhead at `viewDistance=18`, static and view movement.
- H3b: section-load jerk caused by moving the server player view.
- Preserve existing SectionHolder/SectionDistanceManager/SectionStore structure and behavior.
- Preserve H1 (`ensureSection` access safety, unload SectionStore capture) and H2 (no writes to unmaterialized shells).
- Preserve strict freecam behavior: freecam remains client-only and must not create server section state.
- Preserve the closed light design and existing packet payload semantics.

### Out of scope

- Additional `simulationDistance` behavior changes beyond the landed layered view/simulation correction. The prerequisite fix (view `33`, entity `31`, block `32`; `SD > VD` intersection) is implemented and covered by the current tests; performance work resumes from that baseline.
- P3/P4, Sodium/Iris runtime acceptance, and unrelated lifecycle changes.

## 2. Fixed Baseline

### Root causes already confirmed

- H3a: `SectionRuntime.touchSectionAccess` and `ensureSectionAccess` trigger `SectionDistanceManager.runAllUpdates` when ACCESS is added. NaturalSpawner biome reads call `ChunkAccess.getNoiseBiome` for many loaded sections, producing repeated full BFS work.
- H3b: section materialize/dematerialize each sends a whole `ClientboundLevelChunkWithLightPacket`; view18 movement also triggers full BFS and section network traffic.
- The previous SectionStore save fix is not the H3a main cause. In the view18 JFR, `saveSections`/`SectionStore` are a small fraction; `runAllUpdates` dominates.

### Reference measurements

True vanilla 1.21.1 dedicated server, raw per-tick samples:

| Scenario | p50 | p90 | p95 | p99 | p99.9 | max |
|---|---:|---:|---:|---:|---:|---:|
| vanilla view18 idle | 4.41 | 6.49 | 9.83 | 22.56 | 129.21 | 378.22 |
| vanilla view18 vertical movement | 4.23 | 5.23 | 5.93 | 7.99 | 54.60 | 54.60 |
| vanilla view18 horizontal new-chunk movement | 6.82 | 13.61 | 20.34 | 23.42 | 30.71 | 30.71 |

MaxY H3b harness:

| Scenario | p50 | p90 | p95 | p99 | p99.9 | max |
|---|---:|---:|---:|---:|---:|---:|
| MaxY view18 static | 40.3 | 68.9 | 76.2 | 89.5 | 90.9 | 90.9 |
| MaxY view18 vertical | 61.0 | 365.3 | 401.4 | 558.9 | 661.2 | 661.2 |
| MaxY view18 horizontal | 37.3 | 123.6 | 142.3 | 250.0 | 287.8 | 287.8 |
| MaxY view3 vertical | 2.6 | 18.2 | 39.6 | 71.1 | 96.5 | 96.5 |
| MaxY view5 vertical | 5.4 | 23.9 | 27.1 | 44.6 | 52.4 | 52.4 |

Every phase must compare p50/p90/p95/p99/p99.9/max and window wall time, not p50 alone. `Can't keep up` must also be recorded.

## 3. Five Phases

### Phase 1: Freeze benchmark evidence

Deliverables:

- Keep the H3a/H3b harness and vanilla comparison reproducible.
- Record holder/ticket/active/store/pending counts, materialize/dematerialize, network sends, BFS calls/time, chunk load/unload, and `Can't keep up`.
- Run view3/view5/view18 static/horizontal/vertical.
- Freeze the five-phase plan in this document.

Gate:

- Measurement commands, raw CSV/percentile output, and world/config setup are documented.
- No production behavior change in this phase.

### Phase 2: ACCESS/BFS fast path

Goal: remove BFS work that cannot change levels.

Changes:

- In `SectionRuntime.touchSectionAccess`, add/refresh ACCESS without running `runAllUpdates` when the holder already exists at a data level and the ticket addition cannot change its level.
- Apply the same guard in `ensureSectionAccess`: run BFS only when holder is absent or holder level is above FULL, or when the source ticket actually changes the level graph.
- Keep ACCESS lease semantics and all tickets unchanged.
- Keep `getNoiseBiome`/NaturalSpawner reads behavior-identical for loaded sections.

Do not:

- change simulation distance semantics;
- change holder/materialization rules;
- change unload/store behavior.

Gate:

- H3a view18 static drops materially from the 40–55ms range.
- No regression in H3b vertical/horizontal or view3/view5.
- H1/H2, freecam, strict view, and existing tests stay green.

### Phase 3: Coalesce section network updates

Goal: stop sending one whole chunk-with-light packet per section per tick.

Changes:

- Add a tick-local pending network map keyed by chunk, holding changed section positions.
- `materializeSectionInternal`/`dematerializeSection` enqueue changed positions instead of immediately calling `SectionNetwork.sendChunk`.
- Flush one `SectionNetwork.sendChunk` per chunk per tick (or at the existing visibility flush boundary).
- Preserve the existing packet payload and light semantics; only reduce packet count and defer within the tick.
- Handle unload/close by flushing or dropping pending entries explicitly.

Gate:

- H3b view18 vertical/horizontal p90/p95/p99/p99.9 improve materially.
- No client-visible section/light state change.
- No freecam server state and no H1/H2 regression.

### Phase 4: Optimize BFS internals only if still required

Enter only if H3a/H3b remain materially above vanilla after phases 2–3.

Changes, in order of risk:

- Replace boxed `HashMap<Long,Integer>`, `PriorityQueue<QueueEntry>`, and `Long` key churn with primitive long/int work buffers.
- Reuse BFS queues/maps across calls and avoid per-call allocation.
- Narrow recomputation to dirty source regions where this can be proven equivalent.
- Incremental level propagation is a separate, higher-risk step and requires its own review.

Do not:

- alter ticket/BFS semantics;
- add full holder scans;
- change view/simulation behavior.

Gate:

- BFS time and allocation samples fall in JFR.
- Movement percentiles improve without changing section state.
- Existing tests and phase 2/3 behavior remain unchanged.

### Phase 5: Residual store/unload work and final gate

Enter only if measured residuals justify it.

- H3b view3/view5 drain still shows significant `storeSave` time, but absolute values are below 101ms.
- H3b view18 and view18 movement show SectionStore save is not the main cost.
- If touched, preserve H1 live-section capture and save-failure retention; do not reintroduce forced clean-section rewrites in the normal `ChunkMap.save` path.

Final gate:

- Run unit tests, GameTest, H3a/H3b harness, and vanilla comparison.
- Report p50/p90/p95/p99/p99.9/max and `Can't keep up`.
- Confirm freecam, H1/H2, strict view, section storage, light, and existing GameTests remain green.
- H3 can close only when the agreed comparison target is met without changing unrelated behavior. The `simulationDistance` layered correction is now landed; only the H3 performance target remains open.

## 4. Execution Status (2026-11-08)

Prerequisite completed:

- Real-player view/simulation layering implemented: `VIEW=33`, `ENTITY_SIMULATION=31`, `BLOCK_SIMULATION=32`; vertical simulation follows the same `SD/SD+1` rule.
- Existing GameTests migrated to layered ticket expectations; two layered regression tests added. Current suite: 115 unit tests, 70 GameTests.
- Client autotest passes at view18/simulation5 with `verifyProblems=0`.

H3 Phase 2/3/4 and equivalent fast paths completed:

- ACCESS refresh no longer triggers BFS when the holder is already data-level.
- Loaded view sections no longer allocate ACCESS tickets on biome reads.
- Materialize/dematerialize network sends are queued per chunk per tick.
- Network updates are suppressed for empty materialize/dematerialize sections that have no blocks, block entities, ticks, light, entities, or attachments.
- `runAllUpdates` uses primitive long/int BFS storage, level buckets, cached source levels, reusable queues, and precomputed 26-neighbor offsets. BFS results are unchanged.
- `SectionData` collections are lazy; empty sections no longer allocate block-entity/entity/tick/post-processing collections.
- Empty tick restoration is skipped before chunk-level tick access.
- `SectionStore` tracks persisted data so dematerializing a never-persisted empty section does not issue a filesystem delete.
- `SectionStorage` caches chunk directory paths and the stored section-Y set per chunk, reducing repeated path construction and `Files.isRegularFile` checks; save/delete update the set.
- H3a view18 static (latest, final D4 run): p50 `9.320ms`, p90 `12.391ms`, p95 `15.567ms`, p99 `21.590ms`, max `25.877ms`; over-100ms `0`. Vanilla reference: p50 `4.41`, p95 `9.83`, p99 `22.56`.
- H3b view18 horizontal (latest, final D4 run): p50 `22.878ms`, p90 `44.986ms`, p95 `53.720ms`, p99 `64.379ms`, max `68.738ms`; over-50ms ticks `7/121`, over-100ms `0`. Horizontal drain p95 is `19.069ms`. Previous run before the equivalent fast paths was p95 `69.147` / p99 `94.829`; original baseline was p95 `142.3` / p99 `250.0`.
- H3b view18 vertical (latest, final D4 run): p50 `36.225ms`, p90 `73.251ms`, p95 `88.083ms`, p99 `146.002ms`, max `245.967ms`; over-100ms `7/161`. The remaining vertical cost is still dominated by full-chunk network sends (`send_chunk_other`) and store save.

H3b remains open:

- Empty-section materialization cannot simply be skipped: sky-light and section-load lifecycle tests require empty sections to remain loaded and participate in source updates.
- Phase 3 coalescing cannot reduce the one-changed-section-per-chunk vertical case. Closing H3b vertical requires a section-level network path (or an explicit deferred-update policy), which is beyond the current phase 3 contract and the user's packet constraint.
- Horizontal is now within roughly 2.7x of vanilla at p95; its residual is BFS rebuild, section materialize/dematerialize, light lifecycle, and chunk loading rather than packet traffic.
- view3/view5 drain remains store-save-heavy; it is a separate residual optimization target.

H3 cannot be marked closed yet. H3b vertical/network-protocol work is required before claiming the H3b gate.

D4 closure (2026-11-08) does not imply H3 closure: D4 was accepted with the H3b vertical tail as a documented residual. P3/P4 remain frozen/deferred. This plan remains open for any future section-level network/deferred-update work.

## 5. Test/Measurement Ownership

- Test-only benchmark code and scripts may be added.
- Benchmark code must be disabled by default and must not alter production lifecycle semantics.
- Existing H3a/H3b movement harness, raw tick sampling, and vanilla comparison setup are the evidence source.
- No phase may use `sectionLifecycleEnabled=false` as a substitute for a true vanilla server.
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
