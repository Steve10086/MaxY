#!/usr/bin/env python3
"""Triage: find classes that pack or unpack coordinates in a long by hand.

BlockPos.asLong and SectionPos.asLong are fine to call. What breaks when the
bit layout changes (1.0 repacks BlockPos to 21/21/22 bits) is code that does
its own shifts and masks on a packed long: it keeps working on the old layout
and silently decodes garbage on the new one. javap -c shows the bytecode, so
this script flags classes that have long bit operations together with either
a reference to a packed-coordinate owner or constants that look like the
layout's widths (masks 2^k-1 and shifts by a width).

It is a triage list, not a verdict: hashing code also uses long shifts and
masks. Read each flagged class before deciding it is a real problem.

Usage:
  python scripts/scan-packed-longs.py [jar-or-dir ...]
Defaults to run/mods, run/compat/jars and build/classes/java/main.
"""
import argparse
import os
import re
import subprocess
import sys
import zipfile

JAVAP = os.environ.get("JAVAP", "javap")
OWNERS = re.compile(r"net/minecraft/core/(BlockPos|SectionPos)\.|net/minecraft/world/level/ChunkPos\.")
BIT_OP = re.compile(r"^\s*\d+: (lshl|lshr|lushr|land|lor|lxor)\b")
LONG_CONST = re.compile(r"// long (-?\d+)l\b")
INT_CONST = re.compile(r"// int (-?\d+)\b|\bbipush (-?\d+)\b|\biconst_(\d)\b")
CLASS_HEAD = re.compile(r"^(?:[a-z ]*?)(?:class|interface|enum|record) (\S+?)(?:<|\s|\{|$)")
# 2^k - 1 for the widths a packed coordinate of 1.0 or 1.21.1 could use.
MASK_WIDTHS = {10, 12, 14, 20, 21, 22, 25, 26}
SHIFT_WIDTHS = {12, 20, 21, 22, 25, 26, 38, 42, 43, 44, 46}
BATCH = 200


def class_names(path):
    if os.path.isdir(path):
        base = path
        for root, _, files in os.walk(base):
            for name in files:
                if name.endswith(".class"):
                    rel = os.path.relpath(os.path.join(root, name), base)
                    yield rel[:-6].replace(os.sep, "/")
    else:
        with zipfile.ZipFile(path) as jar:
            for entry in jar.namelist():
                if entry.endswith(".class") and not entry.startswith("META-INF/"):
                    yield entry[:-6]


def analyse(classpath, names):
    """Yield (class, owners, long masks, shifts, bit ops) for each class javap prints."""
    for start in range(0, len(names), BATCH):
        chunk = [n.replace("/", ".") for n in names[start:start + BATCH]]
        result = subprocess.run([JAVAP, "-c", "-p", "-cp", classpath] + chunk,
                                capture_output=True, text=True, errors="replace")
        current = None
        info = None
        for line in result.stdout.splitlines():
            head = CLASS_HEAD.match(line)
            if head and not line.startswith(" "):
                if info:
                    yield info
                current = head.group(1)
                info = {"name": current, "owners": set(), "masks": set(), "shifts": set(), "bitops": 0}
                continue
            if info is None:
                continue
            for owner in OWNERS.finditer(line):
                info["owners"].add(owner.group(0)[:-1])
            if BIT_OP.match(line):
                info["bitops"] += 1
            for m in LONG_CONST.finditer(line):
                value = int(m.group(1))
                if value > 0 and ((value + 1) & value) == 0 and value.bit_length() in MASK_WIDTHS:
                    info["masks"].add(value.bit_length())
            for m in INT_CONST.finditer(line):
                text = next(g for g in m.groups() if g is not None)
                value = int(text)
                if value in SHIFT_WIDTHS and BIT_OP.search(line) is None:
                    info["shifts"].add(value)
        if info:
            yield info


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("paths", nargs="*")
    args = parser.parse_args()
    paths = args.paths or ["run/mods", "run/compat/jars", "build/classes/java/main"]

    jars = []
    for p in paths:
        if os.path.isdir(p) and any(f.endswith(".jar") for f in os.listdir(p)):
            jars += [os.path.join(p, f) for f in sorted(os.listdir(p)) if f.endswith(".jar")]
        elif os.path.exists(p):
            jars.append(p)
    seen = set()
    total = 0
    for target in jars:
        if os.path.basename(target) in seen:
            continue
        seen.add(os.path.basename(target))
        names = sorted(class_names(target))
        if not names:
            continue
        total += len(names)
        flagged = []
        for info in analyse(target, names):
            if not info["bitops"]:
                continue
            evidence = []
            if info["owners"]:
                evidence.append("owners=" + ",".join(sorted(o.split("/")[-1] for o in info["owners"])))
            if info["masks"]:
                evidence.append("masks=" + ",".join(str(w) + "b" for w in sorted(info["masks"])))
            if info["shifts"]:
                evidence.append("shifts=" + ",".join(str(s) for s in sorted(info["shifts"])))
            if info["owners"] or len(info["masks"]) + len(info["shifts"]) >= 2:
                flagged.append((info["name"], info["bitops"], evidence))
        print(f"== {os.path.basename(target)}: {len(names)} classes, {len(flagged)} flagged")
        for name, ops, evidence in flagged:
            print(f"  {name}  bitops={ops}  {' '.join(evidence)}")
    print(f"-- scanned {total} classes", file=sys.stderr)


if __name__ == "__main__":
    main()
