#!/usr/bin/env python3
"""Builds the height-curve test worlds: run/saves/<name> from run/saves/Abyss World, with its overworld's dimension type
replaced by maxy:abyss_h<N> (a datapack in the save: the abyss type with height N and min_y -N/2, so the terrain, which sits in
-1664..384, is the same in every world and only the dimension's height changes).

Usage: python scripts/make-height-world.py <height> [more heights ...]
The save is named "Abyss H<height>" and holds level.dat and the datapack only (a new world: no region files).
"""
import json
import os
import shutil
import sys

import nbtlib

SAVES = os.path.join(os.path.dirname(__file__), "..", "run", "saves")
TEMPLATE = os.path.join(SAVES, "Abyss World")
PACK = "heights"


def build(height):
    if height % 16 or height < 4096:
        raise SystemExit("height must be a multiple of 16 and at least 4096 (the terrain spans -1664..384)")
    name = f"Abyss H{height}"
    target = os.path.join(SAVES, name)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(target)

    kind = json.load(open(os.path.join(os.path.dirname(__file__), "..", "src", "main", "resources", "data", "maxy",
                                       "dimension_type", "abyss.json"), encoding="utf8"))
    kind["height"] = height
    kind["logical_height"] = height
    kind["min_y"] = -height // 2
    type_dir = os.path.join(target, "datapacks", PACK, "data", "maxy", "dimension_type")
    os.makedirs(type_dir)
    with open(os.path.join(type_dir, f"abyss_h{height}.json"), "w", encoding="utf8") as handle:
        json.dump(kind, handle, indent=2)
    with open(os.path.join(target, "datapacks", PACK, "pack.mcmeta"), "w", encoding="utf8") as handle:
        json.dump({"pack": {"pack_format": 48, "description": f"height curve {height}"}}, handle)

    level = nbtlib.load(os.path.join(TEMPLATE, "level.dat"))
    data = level["Data"]
    data["WorldGenSettings"]["dimensions"]["minecraft:overworld"]["type"] = nbtlib.String(f"maxy:abyss_h{height}")
    data["DataPacks"]["Enabled"].append(nbtlib.String(f"file/{PACK}"))
    data["LevelName"] = nbtlib.String(name)
    level.save(os.path.join(target, "level.dat"))
    print(f"{name}: min_y {kind['min_y']} height {height} ({height // 16} sections)")


if __name__ == "__main__":
    for value in sys.argv[1:] or ["4096"]:
        build(int(value))
