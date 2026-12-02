#!/usr/bin/env python3
"""Builds run/saves/Deep <depth> from run/saves/Abyss World: its overworld becomes the deep world maxy:deep_<depth> (vanilla's overworld
biome source, the deep noise settings and dimension type of the mod's own data; no datapack needed).

Usage: python scripts/make-deep-world.py <depth> [more depths ...]     (depth as in scripts/make-deep-data.py)
"""
import os
import shutil
import sys

import nbtlib
from nbtlib import Compound, String

SAVES = os.path.join(os.path.dirname(__file__), "..", "run", "saves")


def build(depth):
    name = f"Deep {depth}"
    target = os.path.join(SAVES, name)
    shutil.rmtree(target, ignore_errors=True)
    os.makedirs(target)
    level = nbtlib.load(os.path.join(SAVES, "Abyss World", "level.dat"))
    data = level["Data"]
    overworld = data["WorldGenSettings"]["dimensions"]["minecraft:overworld"]
    overworld["type"] = String(f"maxy:deep_{depth}")
    overworld["generator"] = Compound({
        "type": String("minecraft:noise"),
        "settings": String(f"maxy:deep_{depth}"),
        "biome_source": Compound({"type": String("minecraft:multi_noise"), "preset": String("minecraft:overworld")}),
    })
    data["LevelName"] = String(name)
    level.save(os.path.join(target, "level.dat"))
    print(name)


if __name__ == "__main__":
    for value in sys.argv[1:] or ["8192"]:
        build(int(value))
