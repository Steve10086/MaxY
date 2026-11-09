# D4 Docs Alignment Record

> **Non-authoritative record.** This document records documentation alignment passes only. It is not a design authority, status authority, or acceptance record. Authority remains `docs/design.md` plus `docs/readme.txt`; D4 implementation design is `docs/d4-section-holder-table.md`.

**Status supersession (2026-11-07):** The 2026-11-06 sections below record a pre-implementation alignment. D4 is now implemented in the uncommitted `d4-unified-holder` working tree. See the 2026-11-07 post-implementation alignment and the later final-status (post-re-audit) sections at the end of this file. The final-status section supersedes earlier "audit FAIL / final audit pending" statements; they remain historical.

**Sparse source-row addendum (2026-11-07):** The Final Status section below records the earlier unified/full-ring D4 reading (holder rows through levels 34..44, no compact `levels` table, performance acceptance unmeasured) and is superseded for current-state purposes by the sparse source-row re-audit in `docs/d4-audit-report.md`: `SectionMap` is the only holder table; `SectionDistanceManager` keeps a compact propagated-level `levels` table and BFS stops at `FULL_SECTION_LEVEL`; no holder rows exist for levels 34..44; source loss demotes/dematerializes and recycles; strict-view gate applies when real players are online, with vanilla forced chunks allowed. Freecam is client-only; the strict autotest passes samples at offsets -4/+4/+6/+8/+12 with no server holder/ticket/materialization, while -3..+3 are loaded/active. Evidence: 115/115 unit tests, 66/66 GameTests, client autotest `PASS_WITH_WARNINGS` failures=0 warnings=1 (existing rendered-section churn warning), `verifyProblems=0`; idle `viewDistance=3` after settling p50 2.758ms / p95 4.102ms / p99 5.756ms, rested `holders=343`/`storeSections=343`. D4/P1-P2 remains non-final-complete: Sodium/Iris runtime, P3/P4, view-movement/larger-distance/write-heavy performance, block-entity/inventory persistence, same-tick chunk churn, and `/maxy selftest` not rerun after D4 remain open.

Date: 2026-11-06 (historical)

Branch: `d4-unified-holder`, based on `1aea640 Archive: D3 masked chunk sync`.

D4 state: design selected, implementation **not started**. The failed holder-ring candidate is archived separately at `ac3ed20 Archive: D4 failed holder-ring candidate` on branch `archive/d4-failed-candidate`.

## 1. Files inspected

Authoritative docs (read only; not edited):

- `docs/design.md`
- `docs/d4-section-holder-table.md`
- `docs/readme.txt`

Non-authoritative docs:

- `docs/acceptance-checklist.md`
- `docs/documentation-audit.md`
- `docs/ensemble-test-plan.md`
- `docs/handover.md`
- `docs/implementation-plan.md`
- `docs/iris-sodium-compatibility.md`
- `docs/p0-p2-completion-plan.md`
- `docs/requirements-log.md`
- `docs/section-storage-format.md`
- `docs/technical-report-section-unload.md`
- `docs/ensembleTestP0-P3/log.txt` (raw historical log; not a status document)
- `docs/ensembleTestP0-P3/review.txt` (historical player review)

Code/test artifacts inspected for current-state claims:

- `src/main/java/com/maxy/section/SectionHolder.java`
- `src/main/java/com/maxy/section/SectionMap.java`
- `src/main/java/com/maxy/section/SectionDistanceManager.java`
- `src/main/java/com/maxy/section/SectionTicketType.java`
- `src/main/java/com/maxy/section/SectionLevel.java`
- `src/main/java/com/maxy/section/FullSectionStatus.java`
- `build/test-results/test/*.xml` (current unit-test result totals)
- `run/logs/gametest-final.log` (recorded GameTest result)
- git branch/commit/status metadata

## 2. Files changed

| File | Reason |
|---|---|
| `docs/acceptance-checklist.md` | Replaced stale `9f27064` test counts (77/40/26) with the D3 baseline counts and explicit "not rerun after D3/D4" wording. Added D4 design/not-started/archive state, design 4.4 references, and P3-frozen wording. |
| `docs/documentation-audit.md` | Kept the document as a historical audit snapshot. Added a 2026-11-06 superseding note (D3/D4 archive state, design 4.3/4.4, current test counts) and updated the "current authority" note so old "4.3 undecided" text is clearly historical. |
| `docs/ensemble-test-plan.md` | Updated baseline/branch, D4 not-started/archive state, test counts (106 unit / 63 GameTest), and the D4 test gate. Marked old R1-R4 model-comparison wording as superseded by design 4.4. |
| `docs/handover.md` | Updated branch/base commit, D3 archive and failed-D4 archive state, and explicit "D4 implementation not started" status. Separated the D3-baseline code description from the D4 target, added holder/level and ACCESS details, updated test records, and replaced stale R1-R4 model-decision guidance with D4 follow-up references. |
| `docs/implementation-plan.md` | Replaced "design 4.3 undecided" with selected Plan A / design 4.4 D4 structure. Added the D4 work package, current ACCESS 2-tick vs target 100-tick distinction, and removed stale model-comparison gating. |
| `docs/iris-sodium-compatibility.md` | Updated current implementation status for branch/D3/D4 archive state and not-started D4. Replaced "must complete R1-R4" with the D4/P1-P2 gate and noted Sodium/Iris runtime validation is still outstanding. |
| `docs/p0-p2-completion-plan.md` | Updated baseline/branch and D4 archive/not-started state. Added D4 holder/level items, P3-frozen wording, current test counts, and D4 test gate; removed stale "model comparison" gating. |
| `docs/requirements-log.md` | Added a later-state note (design 4.3/4.4, D3/D4 archive state, D4 not started) and clarified that D1-D7 are requirement-decision IDs, not D3/D4 workstream IDs. Updated D1/D5/D6 follow-up wording. |
| `docs/section-storage-format.md` | Added D4 branch/archive/not-started status and design 4.4 reference while stating D4 does not change the documented storage format. |
| `docs/technical-report-section-unload.md` | Added a 2026-11-06 current-state note and current test counts, replaced stale "design 4.3 undecided" claims with Plan A/D4 references, and kept the read-through/BitSet description explicitly tied to the D3 baseline rather than the D4 target. |
| `docs/d4-docs-alignment-record.md` | This record. |

Not changed by this pass: `docs/design.md` (pre-existing working-tree modification by PM), `docs/d4-section-holder-table.md` (pre-existing untracked authority doc), `docs/readme.txt`, all code/tests/build files, `docs/ensembleTestP0-P3/log.txt`, and `docs/ensembleTestP0-P3/review.txt`.

## 3. Key contradictions fixed

- **D3/D4 status and archive state**: handover and plans now start from `d4-unified-holder` / `1aea640`, state that D3 is archived, state that the failed D4 candidate is archived at `ac3ed20` on `archive/d4-failed-candidate`, and state that D4 implementation has not started.
- **Holder/level structure**: stale "model undecided" guidance was replaced with design 4.3 Plan A and design 4.4's single `SectionHolder` row per section ticket level. Docs now distinguish the current D3 code (separate `levels` map and three holder indices) from the D4 target (no separate `levels` table, no mixed column/section holder).
- **Materialization/unload threshold**: docs now consistently state that holder rows exist through levels 34..44 but data is materialized only at level <= `FULL_SECTION_LEVEL` (33), dematerialized above 33, and recycled only above `MAX_LEVEL` when unreferenced and without a generation future.
- **ACCESS lifetime**: docs now distinguish the current D3 code (`SectionTicketType.ACCESS` timeout 2 tick) from the D4 target (100 tick bounded lease refreshed by real access, not a permanent pin).
- **P3 status**: docs now state P3 remains frozen until the P1/P2 gate passes; no document claims P3 generation is implemented.
- **Test counts**: replaced stale 77 unit / 40 GameTest / 26 client records with the current D3 baseline evidence: 106 unit tests from current `build/test-results/test`, 63 GameTests from the 2026-11-04 log (63/63), and client selftest 26/0 explicitly marked as the last `9f27064` record and not rerun after D3/D4.
- **Implementation plans**: old R1-R4 "strict vanilla vs lightweight override model comparison" language was marked superseded by design 4.3/4.4; D4 was added as the current holder/level work package and is explicitly not started.
- **Technical report claims**: read-through/BitSet and active-count behavior are now explicitly labeled as D3-baseline temporary behavior, not the D4 target; stale "model not decided" statements were updated to Plan A/D4 references.

## 4. Unresolved contradictions / notes

- `docs/design.md` remains internally stale in two authority sections that were not edited per instructions:
  - section 13 risk bullet says the section lifecycle model (strict vanilla vs lightweight override) has not been compared and lifecycle cannot be called complete;
  - section 14 pending list still says the lifecycle model comparison/final selection is open.
  These contradict the current 4.3 text ("方案 A 已选定；方案 B 不再作为正式实现候选") and 4.4. This requires PM action in the authority doc.
- `docs/design.md` 4.4 "当前实现状态" says D4 holder/level unification is current P1/P2 work; it does not record an implementation start. Non-authoritative docs state "implementation not started" per the task context. If implementation begins, that note will need updating.
- GameTest 63/63 comes from `run/logs/gametest-final.log` dated 2026-11-04, before the final `1aea640` archive commit. It was not rerun during this docs-only pass. Unit tests 106 come from existing `build/test-results/test` output dated 2026-11-06.
- Client `/maxy selftest` 26/0, `persisttest` PASS, and `loadtest` PASS are last recorded at `9f27064`; they were not rerun after D3/D4 and are marked as such.
- `docs/ensembleTestP0-P3/review.txt` is historical player feedback reporting freecam problems and checklist items that could not be tested in-game. No later evidence in the inspected docs shows freecam revalidation; the acceptance checklist still includes F6 as a manual check. The review file was left unchanged because it is raw historical feedback.
- `docs/ensembleTestP0-P3/log.txt` is a raw client log, not a status document; it was inspected but left unchanged.
- `docs/d4-section-holder-table.md` 4.2 lists a `pendingUnloads` `LongLinkedOpenHashSet` while also requiring deletion of the three `LinkedHashMap` holder indices. These are different roles (pending-unload set vs holder indexes), so this was not treated as a contradiction.

## 5. Commands/checks used

Repository/state inspection:

```text
git status
git branch -a
git log --oneline -20
git show -s --format="%h %ci %s" 1aea640 63f4fba e29b307 ac3ed20 9f27064
git diff --stat
git diff --check
git diff -- docs/...
```

Test/count evidence:

```text
Select-String '@Test\b' over src/test/**/*.java                 -> 106 annotations
Select-String '@GameTest\(' over src/main/java/com/maxy/gametest -> 63 annotations
Parse build/test-results/test/*.xml testsuite totals            -> 106 tests, 0 failures/errors
Get-Content run/logs/gametest-final.log -Tail 60                -> "All 63 required tests passed :)"
```

Lightweight stale-term consistency check:

```text
grep pattern: 尚未决定|未决定|待对比|77|40/40|9f27064|R1-R4|模型对比|holder-ring|34\.\.44
```

Result: remaining matches are authority-doc text, explicitly historical snapshots, or current-state sentences that intentionally mention "D4 not started", archive IDs, current-vs-target ACCESS, or last-recorded client results. No non-authoritative doc still asserts that D4 is complete or that the lifecycle model is undecided.

`git diff --check` result: no whitespace errors. Git emitted only LF-to-CRLF working-copy warnings for the edited Markdown files.

No code, tests, or build files were modified. No commit was made.

## 2026-11-07 Post-Implementation Alignment (B2, historical; superseded by Final Status)

Date: 2026-11-07

The audit/pending statements in this section are historical; the later Final Status section records PASS WITH RISKS.

Branch: `d4-unified-holder` (HEAD `1aea640`, D4 implementation present in the uncommitted working tree).

### Current state

- D4 unified holder table is implemented in the working tree. See `docs/d4-implementation-record.md`.
- Independent audit `docs/d4-audit-report.md` returned **FAIL** with blockers B1/B2 and risks R1/R2/R3/R5.
- The implementation thread reports fixing B1/R1/R2/R3/R5. B2 documentation alignment is this pass. **Final independent audit is still pending; D4 is not final PASS/complete.**
- Current recorded test evidence: 115/115 unit tests and 66/66 GameTests. Audit-time 113/65 is historical pre-fix evidence; pre-D4 106/63 is older historical evidence.
- P3 remains frozen. Sodium/Iris runtime validation and quantitative D3-vs-D4 performance comparison remain outstanding.

Inspected this pass: `docs/d4-audit-report.md`, `docs/d4-implementation-record.md`, all non-authoritative docs listed in the 2026-11-06 section, current `SectionMap`/`SectionHolder`/`SectionDistanceManager`/`SectionTicketType` sources, `build/test-results/test`, and `run/logs/latest.log`.

### Files changed in this pass

| File | Rationale |
|---|---|
| `docs/acceptance-checklist.md` | Replaced "D4 not started" and 106/63 with the current implemented state, 115/66 records, audit FAIL/fixes/final-audit-pending wording, and current D4 holder/access semantics. |
| `docs/documentation-audit.md` | Kept the old audit snapshot; marked the 2026-11-06 note as historical and added the 2026-11-07 D4 implemented/audit/fixes/pending state with current counts. |
| `docs/ensemble-test-plan.md` | Updated baseline, L0/L1 counts, D4 gate status, and final-audit-pending wording to 115/66. |
| `docs/handover.md` | Rewrote current status and architecture from pre-D4 to the implemented D4 single-table state; added audit/fix/final-pending status, ACCESS 100 tick, 115/66 evidence, and remaining risks. |
| `docs/implementation-plan.md` | Updated D4 from "not started" to implemented; corrected SectionMap/active-cache and ACCESS 100-tick statements; kept final audit pending. |
| `docs/iris-sodium-compatibility.md` | Replaced "D4 not started" with implemented/final-audit-pending state; kept Sodium/Iris runtime validation and P4 explicitly unverified. |
| `docs/p0-p2-completion-plan.md` | Updated baseline, P1/P2 status, D4 task state, R1/R2 wording, test matrix counts, and final-audit-pending status. |
| `docs/requirements-log.md` | Added 2026-11-07 implemented/final-audit-pending status; updated D1/D6 current-state notes without rewriting historical decisions. |
| `docs/section-storage-format.md` | Updated D4 status and current holder/access semantics while confirming D4 does not change the storage format. |
| `docs/technical-report-section-unload.md` | Marked the old D3 read-through/BitSet analysis as historical, added current D4/audit status, and updated current counts and remaining risks. |
| `docs/d4-docs-alignment-record.md` | This new dated section; the 2026-11-06 sections above are preserved as historical. |

### Stale claims fixed

- "D4 implementation not started" -> D4 unified holder table implemented in the working tree, with implementation record; final independent audit pending.
- Old test counts 106/63 -> current 115/66 where describing current implementation evidence; 106/63 and audit-time 113/65 are explicitly labeled historical.
- Current ACCESS timeout 2 tick -> 100 tick, matching the implemented D4 code.
- "SectionMap is not authority / activeCounts is actual state" -> SectionMap is the holder/level authority; activeCounts/activeByChunk are incremental derived caches.
- "DormantSectionHolder/read-through is the current implementation" -> marked as historical; current workspace has no such symbols, and access goes through SectionMap ensureSection/load-on-access.
- Audit status is recorded as FAIL at audit time, with B1/B2 blockers and R1/R2/R3/R5 fixes by the implementation thread; final audit pending.

### Unresolved issues

- Final independent audit is pending; B2 is addressed by this pass but not yet independently verified.
- `docs/d4-audit-report.md` remains the audit-time FAIL report (113/65, pre-fix). It is not edited here and must not be read as the post-fix final result; a final audit is expected to confirm or supersede it.
- R4 (`computedPositions` bookkeeping), R6 (no quantitative performance comparison / `Can't keep up!` logs), and R7 (`docs/design.md` 13/14 stale authority text) remain.
- `docs/design.md` sections 13 and 14 still say the lifecycle model comparison is open/pending, contradicting 4.3/4.4. Not edited because it is PM-owned authority.
- P3 remains frozen; P4/Sodium/Iris runtime validation and quantitative performance evidence are not complete.
- Historical audit/record statements about D3 read-through/BitSet remain in dated historical sections by design.

### Commands/checks used

```text
git status --porcelain=v1
git diff --check
Select-String '@Test\b' over src/test/**/*.java                 -> 115
Select-String '@GameTest\(' over src/main/java/com/maxy/gametest -> 66
Parse build/test-results/test/*.xml                             -> 115 tests, 0 failures/errors
run/logs/latest.log                                             -> All 66 required tests passed
```

Stale-state grep covered `D4 实现尚未开始`, `D4 未开始`, `106 个单元测试`, `63 个 GameTest`, `2 tick`, `SectionMap not authority`, and `activeCounts actual state`. Remaining matches are in dated historical sections or are explicitly labeled historical/audit-time evidence. `git diff --check` reported no whitespace errors; Git emitted only LF-to-CRLF working-copy warnings.

This pass did not edit `docs/design.md`, `docs/readme.txt`, `docs/d4-section-holder-table.md`, `docs/d4-implementation-record.md`, or `docs/d4-audit-report.md`. No code, tests, or build files were modified by this docs pass. No commit was made.

## 2026-11-07 Final Status (Post-Re-Audit, pre-sparse; historical)

Date: 2026-11-07

Branch: `d4-unified-holder` (HEAD `1aea640`, D4 implementation present in the uncommitted working tree).

**Superseded for current-state purposes by the sparse source-row addendum above; this section is kept as historical.**

### Current final status

- `docs/d4-audit-report.md` now says **PASS WITH RISKS** (post-fix re-audit). The functional D4 holder/level/materialization contract passes.
- Independent evidence: **115/115 unit tests, 66/66 GameTests**.
- Historical evidence remains explicitly historical: audit-time FAIL and 113/65 were pre-fix; pre-D4 106/63 was the earlier baseline.
- D4 is **not final-complete**. Performance acceptance, Sodium/Iris runtime validation, P3, and P4 remain open. P3 remains frozen. Design 12 is not complete.
- Remaining risks from the final audit: performance acceptance not measured; `Can't keep up!` warnings still appear; `computedPositions` bookkeeping; stale `docs/design.md` 13/14 (outside D4 scope); residual `processUnloads` reentrancy; pinned-row scan cost; coverage gaps. No blocking functional issue was found.

### Files changed in this final pass

| File | Rationale |
|---|---|
| `docs/acceptance-checklist.md` | Replaced "audit FAIL / final audit pending" with PASS WITH RISKS, listed remaining risks, and kept D4 non-final-complete/P3/P4/Sodium/Iris caveats. |
| `docs/documentation-audit.md` | Updated the current post-audit note to PASS WITH RISKS while preserving historical 106/63 and 113/65 references. |
| `docs/ensemble-test-plan.md` | Updated D4 gate and baseline status to PASS WITH RISKS; kept performance/P3/P4 limitations. |
| `docs/handover.md` | Updated current D4 status, architecture header, test evidence, risks, and checklist from "audit pending" to PASS WITH RISKS/non-final-complete. |
| `docs/implementation-plan.md` | Updated D4 status to PASS WITH RISKS and corrected remaining-risk wording; kept performance/P3/P4 open. |
| `docs/iris-sodium-compatibility.md` | Replaced audit-pending wording with PASS WITH RISKS while keeping Sodium/Iris runtime validation unverified. |
| `docs/p0-p2-completion-plan.md` | Updated D4/P1/P2 status, R1/R2 notes, test gate, and final acceptance wording to PASS WITH RISKS/non-final-complete. |
| `docs/requirements-log.md` | Updated current-state note to PASS WITH RISKS while preserving historical counts and D1-D7 decision history. |
| `docs/section-storage-format.md` | Updated D4/audit status to PASS WITH RISKS and kept storage-format scope unchanged. |
| `docs/technical-report-section-unload.md` | Updated current D4/audit status and remaining risks; preserved D3 read-through/BitSet as historical analysis. |
| `docs/d4-docs-alignment-record.md` | This final-status section; earlier 2026-11-06 and post-implementation records are preserved as historical. |

### Stale claims fixed in this final pass

- "Final audit pending" / "audit FAIL" as current state -> **PASS WITH RISKS** with functional D4 contract passing.
- Old current-state counts -> 115/66 current independent evidence; 113/65 and 106/63 remain explicitly historical.
- D4 completion wording -> D4 functional contract passes, but D4 is not final-complete; performance, Sodium/Iris, P3, P4, and design 12 remain open.

### Remaining contradictions / unresolved issues

- `docs/d4-audit-report.md` still records the phrase that non-authoritative docs "say final audit is pending" as an audit-time observation. That is historical after this pass and is not edited here.
- `docs/design.md` sections 13/14 still contain stale model-comparison text (R7, outside D4 scope; PM-owned).
- `docs/d4-audit-report.md` remains the post-fix audit source of truth for PASS WITH RISKS; no further independent audit is claimed here.
- Performance acceptance, Sodium/Iris runtime validation, P3 generation, and P4 client work remain incomplete. P3 is frozen.

### Commands/checks used in this final pass

```text
git status --porcelain=v1
git diff --check
Select-String '@Test\b' over src/test/**/*.java                 -> 115
Select-String '@GameTest\(' over src/main/java/com/maxy/gametest -> 66
Parse build/test-results/test/*.xml                             -> 115 tests, 0 failures/errors
run/logs/latest.log                                             -> All 66 required tests passed
```

`git diff --check` reported no whitespace errors; Git emitted only LF-to-CRLF working-copy warnings. Stale-state grep results are limited to this record's own historical/check text and the audit report's audit-time description of the earlier pending state.

This final pass did not edit `docs/design.md`, `docs/readme.txt`, `docs/d4-section-holder-table.md`, `docs/d4-implementation-record.md`, or `docs/d4-audit-report.md`. No code, tests, or build files were modified by this docs pass. No commit was made.

## 2026-11-07 Sparse Source-Row Docs Addendum

Date: 2026-11-07

This pass aligns the non-authoritative status docs with the sparse source-row D4/P1-P2 implementation and the latest evidence. It supersedes earlier unified/full-ring, "no compact `levels` table", and "performance unmeasured" current-state wording in these files.

### Files changed in this pass

| File | Change |
|---|---|
| `docs/acceptance-checklist.md` | Added the sparse source-row addendum; replaced unified holder/34..44-rows wording and updated risks/performance evidence. |
| `docs/documentation-audit.md` | Added the sparse addendum superseding the earlier D4 note; kept older audit sections historical. |
| `docs/ensemble-test-plan.md` | Added the sparse addendum; updated the D4/L1 gates to source-row semantics and measured idle performance. |
| `docs/handover.md` | Added the sparse addendum; corrected holder/levels/materialization architecture, client autotest evidence, and remaining risks. |
| `docs/implementation-plan.md` | Added the sparse addendum; replaced D4 unified/34..44-row and no-levels-table claims with source-row semantics. |
| `docs/iris-sodium-compatibility.md` | Added the sparse status note; kept Sodium/Iris runtime validation explicitly incomplete. |
| `docs/p0-p2-completion-plan.md` | Added the sparse addendum; corrected P1/P2, D4, and test-matrix wording. |
| `docs/requirements-log.md` | Added the sparse addendum; updated D1 current-state notes while keeping D1-D7 decisions historical. |
| `docs/section-storage-format.md` | Added the sparse addendum; corrected D4 holder/recycle wording without changing the storage format. |
| `docs/technical-report-section-unload.md` | Added the sparse addendum; corrected current D4 references and performance risk wording while preserving D3 read-through analysis as historical. |
| `docs/d4-docs-alignment-record.md` | This addendum and section. |

### Checks

- Boundary-crossing freecam samples: -4/+4/+6/+8/+12 absent on the server (no holder/ticket/materialization); -3..+3 loaded/active.
- Idle `viewDistance=3`: p50 2.758ms / p95 4.102ms / p99 5.756ms; rested `holders=343`/`storeSections=343`; earlier vanilla-like comparison p50 5.4-7.3ms / p99 7.9-11.5ms.
- Test evidence: 115/115 unit tests; 66/66 GameTests; client autotest `PASS_WITH_WARNINGS` failures=0 warnings=1; `verifyProblems=0`.

This pass did not edit `docs/design.md`, `docs/d4-section-holder-table.md`, `docs/d4-audit-report.md`, code, tests, or `build.gradle`. No commit was made.

## 2026-11-08 Final Closure Alignment

Date: 2026-11-08

This pass aligns the non-authoritative docs with the final D4 closure state, the incremental-light recipient fix, the latest H3 measurements, and the user's initial Sodium/Iris in-game acceptance. Earlier status/addendum sections remain historical.

Current state:

- Architecture: `SectionMap` is the only holder table; `SectionDistanceManager` keeps the compact `levels` table and BFS stops at `FULL_SECTION_LEVEL`; levels 34..44 have no holder rows; source loss demotes/dematerializes/recycles. View/entity/block simulation layers are `33/31/32`; ACCESS is a 100-tick bounded lease.
- D4/P1-P2 is closed for mainline integration. The final audit remains **PASS WITH RISKS**; residuals do not block closure.
- Evidence: 115/115 unit tests, 70/70 GameTests, client autotest `PASS_WITH_WARNINGS` failures=0, `verifyProblems=0`, `restoreDrift=0`.
- Light: additive network queue, sky-light drain/retry and packet gate, plus `ChunkHolderMixin` sending incremental light packets to all tracking players. Target `(54,-29,46)` now has client/server sky `0`.
- Sodium/Iris passed the user's initial in-game acceptance. P4 standalone section-absent rendering is not claimed.
- Latest H3b: view18 static p50 9.320 / p95 15.567 / p99 21.590ms; horizontal p50 22.878 / p95 53.720 / p99 64.379ms; vertical p50 36.225 / p95 88.083 / p99 146.002ms. H3b vertical tail is an accepted residual; H3 is not marked closed; P3/P4 remain frozen/deferred.

Files changed in this pass:

| File | Change |
|---|---|
| `docs/acceptance-checklist.md` | Added final-status block; marked old current-state wording historical. |
| `docs/documentation-audit.md` | Added final-status block; preserved old audit snapshot. |
| `docs/ensemble-test-plan.md` | Added final-status block; updated gates to 115/70 and D4 closure. |
| `docs/handover.md` | Added final-status block and replaced current D4 residual/risk bullets. |
| `docs/implementation-plan.md` | Added final-status block. |
| `docs/iris-sodium-compatibility.md` | Recorded initial Sodium/Iris in-game acceptance and preserved P4 caveat. |
| `docs/p0-p2-completion-plan.md` | Added final-status block. |
| `docs/requirements-log.md` | Added final-status block and D7 acceptance note. |
| `docs/section-storage-format.md` | Added final-status block; storage format unchanged. |
| `docs/technical-report-section-unload.md` | Added final-status block. |
| `docs/d4-audit-report.md` | Added final closure addendum; fixed stale control-character text. |
| `docs/d4-section-holder-table.md` | Added final status; corrected rested storeSections and current evidence wording. |
| `docs/d4-implementation-record.md` | Updated closure, light result, Sodium/Iris acceptance, and H3 evidence. |
| `docs/h3-performance-optimization-plan.md` | Updated latest measurements and D4-closure relationship. |
| `docs/d4-docs-alignment-record.md` | This final alignment section. |

This pass did not edit `docs/design.md` or `docs/readme.txt`; no code, tests, or build files were modified by this documentation pass. The aligned state is the content committed to mainline after this pass.
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
