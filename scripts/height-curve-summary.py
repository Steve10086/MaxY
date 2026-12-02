#!/usr/bin/env python3
"""Summarizes height-curve walks: one row per label (run/heap/<label>-*.txt and its save-quit log), by dimension height.

Usage: python scripts/height-curve-summary.py <label>:<height> [<label>:<height> ...]
Columns: result, exceptions, server tick (median ms/tick) while walking and while idle, live heap after the walk (MB, from the
last full-GC class histogram before release), LevelChunk and ProtoChunk counts there, the bytes of all LevelChunkSection[] and
ShortSet[] arrays (the arrays that must not grow with height), and the seconds from the log's first line to the walk start.
A flat line down each column is the goal.
"""
import glob
import os
import re
import statistics
import sys
from datetime import datetime

HEAP = os.path.join(os.path.dirname(__file__), "..", "run", "heap")
LOGS = os.path.join(os.path.dirname(__file__), "..", "run", "logs")
STAMP = re.compile(r"^\[(\d\d):(\d\d):(\d\d)\]")
TICK = re.compile(r"VIEWWALK ms/tick tickServer=([\d.]+)")


def seconds(line):
    match = STAMP.match(line)
    return int(match[1]) * 3600 + int(match[2]) * 60 + int(match[3]) if match else None


def histogram(path):
    live = chunks = protos = arrays = 0
    if not os.path.exists(path):
        return None
    for line in open(path, encoding="utf8", errors="replace"):
        parts = line.split()
        if line.startswith("Total"):
            live = int(parts[2]) // 1048576
        elif len(parts) >= 4 and parts[0].endswith(":"):
            if parts[3] == "net.minecraft.world.level.chunk.LevelChunk":
                chunks = int(parts[1])
            elif parts[3] == "net.minecraft.world.level.chunk.ProtoChunk":
                protos = int(parts[1])
            elif "[Lnet.minecraft.world.level.chunk.LevelChunkSection;" in parts[3] or "[Lit.unimi.dsi.fastutil.shorts.ShortSet;" in parts[3]:
                arrays += int(parts[2])
    return live, chunks, protos, arrays


def row(label, height):
    logs = sorted(glob.glob(os.path.join(LOGS, f"save-quit-heap-{label}-*.log")), key=os.path.getmtime)
    if not logs:
        return f"{height:>9} no log"
    lines = open(logs[-1], encoding="utf8", errors="replace").read().splitlines()
    first = next((seconds(line) for line in lines if seconds(line) is not None), 0)
    start = finish = end = None
    walk, idle = [], []
    exceptions = 0
    result = "?"
    for line in lines:
        stamp = seconds(line)
        if re.search(r"IndexOutOfBounds|NullPointerException|ReportedException|OutOfMemory|NegativeArraySize", line):
            exceptions += 1
        if "VIEWTEST walk start" in line and start is None:
            start = stamp
        elif "VIEWTEST walk finished" in line and finish is None:
            finish = stamp
        elif "RESULT status=" in line:
            result = re.search(r"status=(\w+)", line)[1]
            end = stamp
        elif "SERVERCMD done" in line:
            result = "PASS"
            end = stamp
        match = TICK.search(line)
        if match and start is not None and stamp is not None:
            if finish is None:
                walk.append(float(match[1]))
            elif end is None and stamp <= finish + 120:
                idle.append(float(match[1]))
    snaps = sorted(glob.glob(os.path.join(HEAP, f"{label}-t*.txt")), key=lambda p: int(re.search(r"-t(\d+)\.txt", p)[1]))
    # The last snapshot taken while the walker still holds its rings: the walk is 60 s and idle 120 s after it.
    held = [p for p in snaps if int(re.search(r"-t(\d+)\.txt", p)[1]) <= 180]
    heap = histogram(held[-1]) if held else None
    med = lambda values: f"{statistics.median(values):6.1f}" if values else "   n/a"
    load = f"{(start - first)}" if start is not None else "n/a"
    heap_text = f"{heap[0]:>6} {heap[1]:>6} {heap[2]:>6} {heap[3]:>9}" if heap else "   n/a    n/a    n/a       n/a"
    return f"{height:>9} {result:>8} {exceptions:>4}  {med(walk)} {med(idle)}  {heap_text}  {load:>5}"


if __name__ == "__main__":
    print(f"{'height':>9} {'result':>8} {'exc':>4}  {'walk':>6} {'idle':>6}  {'heapMB':>6} {'LC':>6} {'PC':>6} {'arrBytes':>9}  {'load':>5}")
    for argument in sys.argv[1:]:
        label, height = argument.split(":")
        print(row(label, int(height)))
