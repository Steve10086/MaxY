# H6 Completion Report

Date: 2026-11-14
Branch: `h0-section-contract`
Base: H4 `e8e9c1a`

## 1. Scope

H6 is the final contract/scaling gate, not another runtime optimization pass:

- replace the weak single-view `maxPerColumn < sectionsCount` assertions with exact window checks;
- add a cross-height unit test for the vertical-window formula;
- add a multi-view test that records the real column-capacity state instead of claiming a cap;
- remove the hard-coded `columnGuardHits` field and every assertion based on it;
- keep the static contract gate at `new=0`, `stale=0`, non-increasing baseline;
- rerun the complete UnitTest + GameTest gate.

No P3, H1, H3, H4 or H5 behavior was implemented in this stage. No old-save compatibility
or column fallback was added. `docs/design.md` and `docs/readme.txt` were not modified.

## 2. Exact window assertions

`MaxYGameTests` no longer treats `maxPerColumn < sectionsCount` as proof of a bounded view.
That inequality is implied by the same clamp that computes the vertical radius, so it can
never fail for a single view at any height.

The tests now assert:

- radius 2 activates exactly 5 sections;
- radius 3 activates exactly 7 sections;
- those counts are asserted both through `LoadProof.maxActiveSectionsPerColumn()` and through
  a direct scan of the target column's `isActive` state;
- `columnsAtCapacity()` is 0 for those partial windows;
- the forced-chunk and moved-view tests assert the target column's exact window rather than a
  global "less than the configured height" inequality.

The moved-view test now drains pending unload work before checking the window. The previous
one-tick check was exposing a transient old section, not a second permanent window.

## 3. Cross-height formula test

Added `SectionVerticalWindow`, a pure helper with no Minecraft dependency:

- `maxVerticalRadius(sectionsCount)`;
- `radiusY(sectionsCount, requestedRadius)`.

`SectionRuntime.maxVerticalRadius` delegates to it, so the production formula and the test
cannot diverge.

Added `SectionWindowScalingTest`:

- for section counts 24, 32, 64, 128 and 254, a requested radius of 10 produces the same
  21-layer vertical window;
- the window leaves at least one section outside the active set;
- short columns clamp the requested radius correctly (16 -> 7, 24 -> 11, 64 -> 31);
- window size is always `width^2 * height`.

This is a code-level scaling test, not a timing benchmark.

## 4. Multi-view capacity

Added `multiViewColumnCapacityIsReported`:

- one radius-0 view is created for each section Y in a reserved column;
- `maxPerColumn == sectionsCount` and `columnsAtCapacity == 1` are required;
- removing half the views must leave exactly the remaining count active and drop
  `columnsAtCapacity` to 0.

This documents the real behavior: there is no active-section cap that forcibly prevents a
multi-view column from covering every section. `columnsAtCapacity` is a reporting metric, not
a hidden guard.

## 5. Removal of the fake guard metric

`SectionRuntime.LoadProof.columnGuardHits` was hard-coded to `0L` and `activeByChunk` had no
cap. Every `guardHits() == 0` assertion was therefore vacuous, while commands and docs claimed
that a non-zero value indicated real protection.

H6 removes the field and all uses:

- `SectionRuntime.LoadProof`;
- `/maxy sections status`;
- `/maxy benchmark` summary and selftest log/check;
- loadtest formatting;
- GameTest assertions;
- current gate documentation in `docs/acceptance-checklist.md` and
  `docs/ensemble-test-plan.md`.

The replacement is the honest pair:

- single view: exact `2 * radiusY + 1`;
- multi-view: `maxPerColumn == sectionsCount` with `columnsAtCapacity == 1`.

No production behavior changed by removing the field; only an internal diagnostic contract
that always returned a constant was deleted.

## 6. Network wait in the generated lifecycle test

`generatedFeaturesProgressInOrderAndGateReadinessAndNetwork` previously asserted that a
network capture existed immediately after the generated lifecycle reached FULL. That is a
timing assumption, not the contract. Under a larger preceding test workload the target
column's light-aware network flush could legitimately complete on a later tick.

The test now:

- asserts no packet for the target chunk before FULL;
- asserts that reaching FULL either queues the section update or has already sent it;
- waits for the eventual capture after FULL, with the timeout as the failure bound;
- keeps the existing "must be sent only after FULL" invariant.

This is a test correction only; no runtime network gating was changed in H6.

## 7. Verification

- `gradlew test --rerun-tasks` - BUILD SUCCESSFUL, 167 tests, 0 failures, 0 errors.
- `gradlew check` - BUILD SUCCESSFUL.
- `checkSectionContract` - `new=0 stale=0 tracked=16`; baseline did not increase.
- `gradlew runGameTestServer` - **132/132 required tests passed** in 1.415 min.
- A post-gate H3b view18 movement smoke was run twice on the real client; see
  [h6-performance-smoke.md](h6-performance-smoke.md). It is a trend check, not a PASS gate and
  not the 384/1024/2048 scaling smoke. The static scanner and exact-window tests remain the
  scaling gate.

## 8. Vanilla API / mechanism changes

**H6 did not modify any vanilla API or mechanism.**

- No mixin, access transformer, packet, serializer or registry change.
- No block, entity, light or tick behavior change.
- `SectionVerticalWindow` is a new mod-internal pure helper; `SectionRuntime` keeps its old
  public static method as a delegate.
- Removing `LoadProof.columnGuardHits` changes only a mod-internal Java record used by commands,
  selftests and tests.

## 9. Remaining debt

H6 does not close the items that were explicitly deferred in H4:

- a single-section dematerialization still performs one scan of the column's tick containers;
  a per-section tick index was evaluated and deliberately postponed because it would change
  `LevelChunkTicks` maintenance and tick-order semantics;
- the block-entity packet still includes all loaded sections' block entities, not only changed
  sections; this is O(loaded block entities), not O(configured height);
- client `LevelChunk.replaceWithPacketData` still uses vanilla `initializeLightSources` in the
  `@VanillaCompat` client path;
- the static baseline still tracks 16 known non-vanilla-compat occurrences. H6 proves it did
  not grow; it does not claim those debts are gone.

The runtime-scale gate is therefore:

1. no new static violations;
2. exact single-view window and honest multi-view capacity;
3. `LoadedSectionSet` / `SectionView` fail-closed tests remain green;
4. full UnitTest and GameTest gates green.
