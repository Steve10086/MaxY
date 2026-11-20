"""Generates MaxY's World 2 ("maxy:abyss") data from vanilla's generated data pack.

Usage: python tools/worldgen/gen_abyss.py <vanilla data dir>

<vanilla data dir> is the "data/minecraft" folder of vanilla's generated server data, produced by
    java -DbundlerMainClass=net.minecraft.data.Main -jar minecraft_1.21.1_server.jar --server --output out
(then out/data/minecraft). Writes into src/main/resources/data.
"""
import copy
import json
import os
import sys

MIN_Y = -1664
HEIGHT = 2048
# (biome, vanilla biome it copies, water fog color), terraces from the top down.
ABYSS_BIOMES = [
    ('abyss_verdant', 'lush_caves', 0x1F3D2A),
    ('abyss_dripstone', 'dripstone_caves', 0x2E2418),
    ('abyss_sculk', 'deep_dark', 0x0B1A20),
    ('abyss_depths', 'dripstone_caves', 0x100A16),
]
# Vanilla's plains sky and the overworld's fog color.
SURFACE_SKY = 7907327
SURFACE_FOG = 12638463
OUT = os.path.join(os.path.dirname(__file__), '..', '..', 'src', 'main', 'resources', 'data')


def write(path, value):
    path = os.path.join(OUT, path)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        json.dump(value, f, indent=2)
        f.write('\n')


def move_bottom_slide(node):
    """Vanilla's bottom slide (y_clamped_gradient -64 -> -40) moves to the new bottom."""
    if isinstance(node, dict):
        if node.get('type') == 'minecraft:y_clamped_gradient' and node.get('from_y') == -64 and node.get('to_y') == -40:
            node['from_y'] = MIN_Y
            node['to_y'] = MIN_Y + 24
        for value in node.values():
            move_bottom_slide(value)
    elif isinstance(node, list):
        for value in node:
            move_bottom_slide(value)


def main(vanilla):
    with open(os.path.join(vanilla, 'worldgen', 'noise_settings', 'overworld.json'), encoding='utf-8') as f:
        settings = json.load(f)
    settings = copy.deepcopy(settings)
    settings['noise']['min_y'] = MIN_Y
    settings['noise']['height'] = HEIGHT
    router = settings['noise_router']
    move_bottom_slide(router['final_density'])
    move_bottom_slide(router['initial_density_without_jaggedness'])
    # The abyss: carved out of (and its mountain ring raised on) vanilla's terrain (AbyssDensity).
    router['final_density'] = {'type': 'maxy:abyss', 'argument': router['final_density']}
    write('maxy/worldgen/noise_settings/abyss.json', settings)

    with open(os.path.join(vanilla, 'dimension_type', 'overworld.json'), encoding='utf-8') as f:
        dimension_type = json.load(f)
    dimension_type['min_y'] = MIN_Y
    dimension_type['height'] = HEIGHT
    dimension_type['logical_height'] = HEIGHT
    write('maxy/dimension_type/abyss.json', dimension_type)

    # The abyss biomes, one per terrace from the top down: vanilla cave biomes' features and mobs
    # (so their feature order stays vanilla's), their own colors.
    abyss_biomes = []
    for name, source, water in ABYSS_BIOMES:
        with open(os.path.join(vanilla, 'worldgen', 'biome', source + '.json'), encoding='utf-8') as f:
            biome = json.load(f)
        # The abyss is open to the sky: vanilla's surface sky and fog (the client's abyssBackground
        # setting can still render it as a cave). Each terrace keeps its own water tint.
        biome['effects']['fog_color'] = SURFACE_FOG
        biome['effects']['sky_color'] = SURFACE_SKY
        biome['effects']['water_fog_color'] = water
        # No lava in the abysses: drop lava lakes and springs (removing keeps vanilla's order).
        biome['features'] = [[feature for feature in step if 'lava' not in feature] for step in biome['features']]
        write('maxy/worldgen/biome/' + name + '.json', biome)
        abyss_biomes.append('maxy:' + name)
    write('maxy/tags/worldgen/biome/abyss.json', {'values': abyss_biomes})
    # Sky light at least 9 where covered (TierLight), and exempt from the dark default below y 64.
    write('maxy/tags/worldgen/biome/abyss_light.json', {'values': ['#maxy:abyss']})
    write('maxy/tags/worldgen/biome/open_sky.json', {'values': ['#maxy:abyss']})

    write('maxy/worldgen/world_preset/abyss.json', {
        'dimensions': {
            'minecraft:overworld': {
                'type': 'maxy:abyss',
                'generator': {
                    'type': 'minecraft:noise',
                    'settings': 'maxy:abyss',
                    'biome_source': {
                        'type': 'maxy:abyss',
                        'surface': {'type': 'minecraft:multi_noise', 'preset': 'minecraft:overworld'},
                        'abyss': abyss_biomes,
                    },
                },
            },
        },
    })


if __name__ == '__main__':
    main(sys.argv[1])
