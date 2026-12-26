#!/usr/bin/env python3
"""Compare two MaxY 1.1 benchmark result directories (baseline vs candidate) across CPU, memory, latency, and DH hashes."""
import json
import pathlib
import sys


def load_reports(directory: pathlib.Path) -> dict[str, dict]:
    reports = {}
    for path in sorted(directory.glob("*.json")):
        with path.open("r", encoding="utf-8") as fh:
            data = json.load(fh)
        reports[path.stem] = data
    return reports


def pct_delta(base: float, cand: float) -> str:
    if base == 0:
        return "n/a"
    delta = (cand - base) / base * 100.0
    sign = "+" if delta > 0 else ""
    return f"{sign}{delta:.1f}%"


def num(d: dict, key: str) -> float:
    v = d.get(key, 0)
    try:
        return float(v)
    except (TypeError, ValueError):
        return 0.0


def main() -> int:
    if len(sys.argv) < 2:
        print("Usage: bench-compare.py <baseline-dir> [candidate-dir]")
        return 1

    base_dir = pathlib.Path(sys.argv[1])
    base = load_reports(base_dir)
    if len(sys.argv) == 2:
        print(f"=== Benchmark Summary: {base_dir} ===")
        print(
            f"{'Label':<30} {'Wall(ms)':>9} {'p50':>7} {'p95':>7} {'p99':>7} {'Max':>7} "
            f"{'Proc%':>6} {'Srv%':>6} {'WrkC':>5} {'HeapPk':>7} {'Alloc/s':>8} {'GCms':>6}"
        )
        for name, d in base.items():
            t = d.get("tick", {})
            c = d.get("cpu", {})
            m = d.get("memory", {})
            print(
                f"{name:<30} {num(d, 'wallMs'):9.1f} {num(t, 'p50Ms'):7.2f} {num(t, 'p95Ms'):7.2f} "
                f"{num(t, 'p99Ms'):7.2f} {num(t, 'maxMs'):7.2f} {num(c, 'processCpuPct'):6.1f} "
                f"{num(c, 'serverCpuPct'):6.1f} {num(c, 'workerCores'):5.2f} {num(m, 'heapPeakMb'):7.1f} "
                f"{num(m, 'allocMbPerSec'):8.1f} {int(num(m, 'gcTimeMs')):6d}"
            )
            extra = d.get("extra", {})
            if extra:
                interesting = {
                    k: v
                    for k, v in extra.items()
                    if k
                    in (
                        "settleMs",
                        "innerCompleteMs",
                        "outerCompleteMs",
                        "farCompleteMs",
                        "spawn3dPrepMs",
                        "spawnSectionsLoaded",
                        "spawnSectionsTotal",
                        "finishedInViewPerSec",
                        "missingInnerAvg",
                        "missingInnerMax",
                        "postTeleportTicketsSeen",
                        "roughD0Hash",
                        "roughD2Hash",
                        "savedHash",
                        "savedOk",
                        "status",
                    )
                }
                if interesting:
                    print("   extra:", " ".join(f"{k}={v}" for k, v in interesting.items()))
        return 0

    cand_dir = pathlib.Path(sys.argv[2])
    cand = load_reports(cand_dir)
    keys = sorted(set(base.keys()) | set(cand.keys()))
    print(f"=== A/B Compare: {base_dir.name} -> {cand_dir.name} ===")
    for key in keys:
        b = base.get(key)
        c = cand.get(key)
        if not b or not c:
            print(f"[{key}] only in {'baseline' if b else 'candidate'}")
            continue
        bt, ct = b.get("tick", {}), c.get("tick", {})
        bc, cc = b.get("cpu", {}), c.get("cpu", {})
        bm, cm = b.get("memory", {}), c.get("memory", {})
        print(
            f"[{key}]\n"
            f"  wallMs   : {num(b, 'wallMs'):.1f} -> {num(c, 'wallMs'):.1f} ({pct_delta(num(b, 'wallMs'), num(c, 'wallMs'))})\n"
            f"  tick p50 : {num(bt, 'p50Ms'):.2f} -> {num(ct, 'p50Ms'):.2f} ({pct_delta(num(bt, 'p50Ms'), num(ct, 'p50Ms'))}) | "
            f"p95: {num(bt, 'p95Ms'):.2f} -> {num(ct, 'p95Ms'):.2f} ({pct_delta(num(bt, 'p95Ms'), num(ct, 'p95Ms'))}) | "
            f"max: {num(bt, 'maxMs'):.2f} -> {num(ct, 'maxMs'):.2f} ({pct_delta(num(bt, 'maxMs'), num(ct, 'maxMs'))})\n"
            f"  cpu      : proc {num(bc, 'processCpuPct'):.1f}% -> {num(cc, 'processCpuPct'):.1f}% | "
            f"server {num(bc, 'serverCpuPct'):.1f}% -> {num(cc, 'serverCpuPct'):.1f}% | "
            f"workers {num(bc, 'workerCores'):.2f}c -> {num(cc, 'workerCores'):.2f}c\n"
            f"  memory   : heapPeak {num(bm, 'heapPeakMb'):.1f} -> {num(cm, 'heapPeakMb'):.1f} MB | "
            f"alloc {num(bm, 'allocMbPerSec'):.1f} -> {num(cm, 'allocMbPerSec'):.1f} MB/s ({pct_delta(num(bm, 'allocMbPerSec'), num(cm, 'allocMbPerSec'))}) | "
            f"gc {int(num(bm, 'gcTimeMs'))} -> {int(num(cm, 'gcTimeMs'))} ms"
        )
        be, ce = b.get("extra", {}), c.get("extra", {})
        for hash_key in ("roughD0Hash", "roughD2Hash", "savedHash"):
            if hash_key in be or hash_key in ce:
                match = be.get(hash_key) == ce.get(hash_key)
                print(f"  DH {hash_key}: {'MATCH' if match else 'MISMATCH!'} ({be.get(hash_key)} vs {ce.get(hash_key)})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
