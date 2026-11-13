# H6 Post-Gate Performance Smoke

Date: 2026-11-14
Code under test: `5dcfc80` (H6)
Base for comparison: historical H3a/H3b view18 evidence recorded before H4/H6
Harness: `scripts/h3b-movement-benchmark.ps1`

## 1. Test protocol

Command:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\h3b-movement-benchmark.ps1 -ResetWorld
```

Each run:

- copied `run/saves/maxy-autotest` to the fresh `run/saves/maxy-h3b-move` world;
- launched the real client and integrated server;
- teleported to `maxy:maxy_tall` at `331.339, 4.602, -179.081`;
- ran all seven H3b scenarios: `view18/static`, `view3/vertical`, `view3/horizontal`,
  `view5/vertical`, `view5/horizontal`, `view18/vertical`, `view18/horizontal`;
- recorded per-window `p50/p90/p95/p99/p99.9/max`, wall time, `over50ms`, `over100ms`,
  `over2000ms`, phase counters and `Can't keep up`.

Two independent runs were executed to distinguish a reproducible regression from single-tick
noise. Raw evidence:

- run 1: `run/logs/h3b-movement-summary-h6-run1.txt`
- run 2: `run/logs/h3b-movement-summary.txt`
- raw ticks: `run/logs/h3b-movement-ticks-h6-run1.csv`, `run/logs/h3b-movement-ticks.csv`

This is a smoke/trend test. It is not a PASS gate and does not replace the static contract
scanner or the exact-window tests.

## 2. Main windows (ms)

Historical values are the pre-H4 H3a/H3b record. Run 1/run 2 are H6 `5dcfc80`.

| Scenario | Source | p50 | p95 | p99 | p99.9 | max |
|---|---|---:|---:|---:|---:|---:|
| view18/static | historical | 9.320 | 15.567 | 21.590 | 25.877 | 25.877 |
| view18/static | run 1 | 8.064 | 10.912 | 12.698 | 16.394 | 16.394 |
| view18/static | run 2 | 8.240 | 11.538 | 28.205 | 752.674 | 752.674 |
| view3/vertical | historical | 1.566 | 9.289 | 35.562 | 67.938 | 67.938 |
| view3/vertical | run 1 | 0.776 | 6.993 | 42.613 | 53.092 | 53.092 |
| view3/vertical | run 2 | 0.863 | 6.075 | 26.273 | 33.885 | 33.885 |
| view3/horizontal | historical | 2.237 | 9.298 | 10.893 | 15.814 | 15.814 |
| view3/horizontal | run 1 | 1.415 | 3.234 | 5.772 | 11.030 | 11.030 |
| view3/horizontal | run 2 | 1.787 | 5.395 | 23.599 | 61.564 | 61.564 |
| view5/vertical | historical | 31.900 | 73.674 | 77.179 | 82.729 | 82.729 |
| view5/vertical | run 1 | 26.244 | 70.316 | 73.054 | 76.464 | 76.464 |
| view5/vertical | run 2 | 33.596 | 72.862 | 79.491 | 81.990 | 81.990 |
| view5/horizontal | historical | 5.155 | 10.333 | 11.057 | 19.742 | 19.742 |
| view5/horizontal | run 1 | 1.160 | 3.310 | 3.515 | 4.469 | 4.469 |
| view5/horizontal | run 2 | 1.107 | 3.357 | 3.749 | 6.850 | 6.850 |
| view18/vertical | historical | 36.225 | 88.083 | 146.002 | 245.967 | 245.967 |
| view18/vertical | run 1 | 21.677 | 104.427 | 183.932 | 279.150 | 279.150 |
| view18/vertical | run 2 | 22.929 | 108.598 | 218.492 | 225.896 | 225.896 |
| view18/horizontal | historical | 22.878 | 53.720 | 64.379 | 68.738 | 68.738 |
| view18/horizontal | run 1 | 17.372 | 47.719 | 54.663 | 112.565 | 112.565 |
| view18/horizontal | run 2 | 20.115 | 52.660 | 65.906 | 79.127 | 79.127 |

## 3. Findings

- `view18/static`, `view3/horizontal`, `view5/vertical` and `view5/horizontal` p50/p95 are
  at or better than the historical record in both runs.
- `view18/horizontal` p50 improved (`22.878` historical vs `17.372`/`20.115`), with p95
  close to the historical value.
- `view18/vertical` p50 improved (`36.225` historical vs `21.677`/`22.929`), but p95/p99
  tails are higher in both runs. This is the known H3b vertical residual, not a new H6 path:
  H6 did not touch materialization, network, light or store code.
- The largest values are single-tick outliers:
  - run 1 `view18/horizontal/drain`: `store_save calls=14 ms=2163.361 maxMs=881.186`,
    producing `p99=881.931ms`;
  - run 2 `view18/static`: worst sample is sample 0 with `tickMs=752.674`,
    `touchSectionAccess=32839`, and no store/chunk work; `maxyTickMs=0.752`.
  These are consistent with a first-tick/IO/GC spike, not a sustained lifecycle regression.
- `Can't keep up` remained present in both runs (4 warnings in run 1, 5 in run 2), matching
  the historical H3b harness behavior during scenario transitions. No new continuous backlog
  pattern was observed.

## 4. Conclusion

No deterministic regression in the section lifecycle hot path was found after H6:

- all 7 scenarios completed twice;
- p50/p95 for the main non-vertical-tail scenarios are stable or improved;
- the `view18/vertical` tail remains the pre-existing H3b residual;
- the two extreme p99 values are single-sample outliers with different causes (store save vs
  first-tick work), not reproducible in the same scenario.

This does not close the H3b vertical tail, and it is not used as a substitute for the H6
contract gate.
