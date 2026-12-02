#!/usr/bin/env python3
"""Generates the deep worlds' data: for each depth in DEPTHS, data/maxy/dimension_type/deep_<depth>.json and
data/maxy/worldgen/noise_settings/deep_<depth>.json.

A deep world is the overworld with its bottom moved down to -depth: the same router as vanilla's (maxy:abyss's noise settings are vanilla's
overworld with exactly three changes, which this undoes or repeats), with the world's range [-depth, 320) and the bottom slide
(the two y_clamped_gradients of final_density and initial_density_without_jaggedness) anchored at the new bottom, and without the abysses (the maxy:abyss
wrapper of final_density). The generation below vanilla's minimum is World 2's (DeepBands), shared with it.

Usage: python scripts/make-deep-data.py        (rewrites the files; commit them)
"""
import copy
import json
import os

ROOT = os.path.join(os.path.dirname(__file__), "..", "src", "main", "resources", "data", "maxy")
DEPTHS = [2048, 8192, 32768, 131072, 524288, 1000000]
TOP = 320  # vanilla's: above the ground nothing changes


def load(path):
    with open(os.path.join(ROOT, path), encoding="utf8") as handle:
        return json.load(handle)


def save(path, value):
    with open(os.path.join(ROOT, path), "w", encoding="utf8", newline="\n") as handle:
        json.dump(value, handle, indent=2)
        handle.write("\n")


def anchored(node, depth):
    """Moves every y_clamped_gradient of the bottom slide (abyss: from -1664 to -1640) to the new bottom."""
    found = 0
    if isinstance(node, dict):
        if node.get("type") == "minecraft:y_clamped_gradient" and node.get("from_y") == -1664:
            node["from_y"] = -depth
            node["to_y"] = -depth + 24
            found += 1
        for value in node.values():
            found += anchored(value, depth)
    elif isinstance(node, list):
        for value in node:
            found += anchored(value, depth)
    return found


def main():
    kind = load("dimension_type/abyss.json")
    settings = load("worldgen/noise_settings/abyss.json")
    for depth in DEPTHS:
        height = depth + TOP
        dimension = copy.deepcopy(kind)
        dimension["min_y"] = -depth
        dimension["height"] = height
        dimension["logical_height"] = height
        save(f"dimension_type/deep_{depth}.json", dimension)

        noise = copy.deepcopy(settings)
        noise["noise"]["min_y"] = -depth
        noise["noise"]["height"] = height
        final = noise["noise_router"]["final_density"]
        assert final["type"] == "maxy:abyss", "the abyss settings changed: re-check what makes them differ from vanilla's"
        noise["noise_router"]["final_density"] = final["argument"]
        moved = anchored(noise, depth)
        assert moved == 2, f"expected the two bottom slide gradients (final_density and initial_density_without_jaggedness), found {moved}"
        save(f"worldgen/noise_settings/deep_{depth}.json", noise)
        print(f"deep_{depth}: min_y {-depth} height {height}")


if __name__ == "__main__":
    main()
