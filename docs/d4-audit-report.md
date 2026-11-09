# D4 Independent Audit Report

Date: 2026-11-07 (sparse source-row re-audit)
Repository: `F:\Projects\maxY`
Branch: `d4-unified-holder` (HEAD `1aea640 Archive: D3 masked chunk sync`, working tree uncommitted)
Auditor: independent audit thread, no implementation edits.

## Verdict

**PASS WITH RISKS**

The functional D4/P1-P2 sparse source-row contract is satisfied and independently
reproduced:

- The no-source holder leak is fixed. Holders with no source ticket are demoted
  to `MAX_LEVEL + 1`, dematerialized, and made pending regardless of propagated
  level or reference/future state.
- Source rows are the only holder rows. Propagated positions remain level-only;
  no rows exist for levels 34..44.
- `onChunkLoad` restores ACCESS only for already-existing data-level source rows;
  it does not create holders. Chunk unload/load/reextraction keeps the B1 source
  row materialized.
- `verify()` reports data-level holders without source tickets; the client
  autotest reports `verifyProblems=0`.
- Freecam is client-only. Strict-view creation is blocked when real players are
  online, with vanilla forced chunks allowed. All out-of-view autotest samples
  are absent and all in-view samples are loaded/active.
- The `ChunkMapMixin` save ordering is correct: vanilla save first, dirty-only
  MaxY flush second; unload/close retain forced saves. Block writes now dirty
  mark existing section data.
- GameTests have been corrected to sparse source-row semantics rather than
  preserving the old propagated data band.

## Evidence

- Unit tests: 115/115, 0 failures/errors/skips.
- GameTest: `All 66 required tests passed`.
- Client autotest (`viewDistance=3`): `PASS_WITH_WARNINGS`, failures=0,
  warnings=1 (existing rendered-section churn warning), `verifyProblems=0`,
  `restoreDrift=0`.
- Freecam strict assertion: all samples at offsets -4/+4/+6/+8/+12 have no
  server holder/ticket/materialization; offsets -3..+3 are loaded/active.
- Rested source state: `holders=343`, `storeSections=343`, `pendingUnloads=0`.
- Idle `viewDistance=3` windows after settling:
  `p50 2.781–3.002ms`, `p95 4.153–4.992ms`, `p99 4.945–6.168ms`; earlier
  windows with the same protocol were `p50 2.53–2.82ms`, `p99 4.24–6.28ms`.
  Earlier vanilla-like comparison in the same scenario: `p50 5.4–7.3ms`,
  `p99 7.9–11.5ms`.

## Findings

### Fixed

1. **Source-loss holder leak.** `SectionDistanceManager.runAllUpdates` now
   demotes unsourced or above-FULL existing holders and reports the change;
   `scheduleUnloads` marks those rows pending; `processUnloads` rechecks
   ineligible rows every tick. Covered by the source-release test with a
   distance-2 neighbor (propagated level 33) and by the light lifecycle tests.
2. **Changed tests codifying the leak.** Light tests now expect source
   dematerialization when only a neighbor view remains; random-tick tests again
   assert exactly one source section; `ensureSection` holder count is exactly +1;
   `playerViewClampsToLevelHeight` asserts no holder outside level height.
3. **Freecam assertion loopholes.** The autotest now fails on missing
   integrated-server samples and checks every out-of-view server sample, not just
   the last. It also fails when no samples are recorded.
4. **Clean section persistence.** Block writes dirty mark existing section data,
   so normal block changes are flushed after the vanilla save.

### Residual Risks

1. `onChunkLoad` now restores ACCESS for existing data-level rows only when no
   players are online or the row is within a player/forced view. Same-tick chunk
   churn remains a narrow lifecycle risk, but it cannot re-source out-of-view
   rows when real players are online.
2. `logStaticServerSample` still drops samples when the dimension/runtime is
   unavailable; the assertion fails only if the integrated server itself is
   missing or all samples are empty.
3. Performance is measured only at `viewDistance=3` idle. View movement, larger
   view distances, pinned-row linear pending scans, and write-heavy dirty marking
   remain unbenchmarked.
4. Block-entity/inventory mutations and writes to dematerialized shells do not
   reliably update stored section data. Backups taken mid-save remain a narrow
   risk.
5. P3/P4, Sodium/Iris runtime validation, and `/maxy selftest` after D4 remain
   outside this scope. GameTest setup still logs occasional `Can't keep up!`
   warnings.

## Documentation Status

- `docs/design.md` 4.3/4.4 and `docs/d4-section-holder-table.md` now document the
  sparse source-row contract.
- `docs/d4-implementation-record.md` records the source demotion, strict-view
  gate, dirty-write marking, final test counts, and measured performance.
- Derived status documents now carry a dated sparse source-row addendum and
  current evidence; older full-ring/PASS WITH RISKS sections are explicitly
  historical. They remain non-authoritative next to `docs/design.md`.

## Post-Audit Addendum (2026-11-08)

This addendum supersedes only the stale verification counts and the view-distance performance scope above; the functional D4/P1-P2 verdict remains PASS WITH RISKS.
- simulationDistance layered view behavior is now implemented (VIEW=33, entity simulation 31, block simulation 32); current suites are 115/115 unit tests and 70/70 GameTests.
- Client autotest now reports PASS_WITH_WARNINGS, failures=0, verifyProblems=0, restoreDrift=0; warnings are rendered-section churn.
- H3 evidence is no longer limited to viewDistance=3 idle: H3a view18 static and H3b view18 movement are measured in docs/h3-performance-optimization-plan.md. H3a is close to vanilla; H3b vertical remains open due full-chunk network sends for one section per chunk.
- This addendum does not claim P3/P4 completion or persistence coverage beyond the body above.

## Final Closure Addendum (2026-11-08)

- D4/P1-P2 is closed for mainline integration. The functional PASS WITH RISKS verdict stands; remaining risks do not block closure.
- Verification: 115/115 unit tests, 70/70 GameTests, client autotest `PASS_WITH_WARNINGS` failures=0, `verifyProblems=0`, `restoreDrift=0`.
- Light closure: `ChunkHolderMixin` sends incremental light packets to all tracking players; target `(54,-29,46)` now reports client/server sky `0`.
- Sodium/Iris passed the user's initial in-game acceptance. This is not a claim that P4 standalone section-absent rendering is complete.
- Latest H3b movement: view18 static p50 9.320 / p95 15.567 / p99 21.590ms; horizontal p50 22.878 / p95 53.720 / p99 64.379ms; vertical p50 36.225 / p95 88.083 / p99 146.002ms. H3b vertical tail remains an accepted residual; P3/P4 remain frozen/deferred.
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
