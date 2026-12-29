"""Run: python3 tests/arizona_test.py"""
import os, sys
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "tools"))
import make_photos as m

parts = m.arizona_parts()
cells = [c for p in parts for c in p]
assert len(cells) == len(set(cells)), "a cell is in two parts"
def has(lat, lon):
    return (m.tile_x(lon, 16), m.tile_y(lat, 16))
def covered(lat, lon):
    x, y = has(lat, lon)
    return (x >> 6, y >> 6) in set(cells) and m.inside(13, x >> 3, y >> 3)
for name, p in {"Phoenix": (33.45, -112.07), "Yuma": (32.69, -114.62), "Four Corners": (36.99, -109.05),
                "Page": (36.91, -111.46), "Nogales": (31.34, -110.94), "Kingman": (35.19, -114.05),
                "Lake Havasu": (34.48, -114.32), "Douglas": (31.35, -109.55), "Tucson": (32.22, -110.97)}.items():
    assert covered(*p), name + " is not covered"
for name, p in {"Las Vegas": (36.17, -115.14), "Albuquerque": (35.08, -106.65), "Salt Lake": (40.76, -111.89)}.items():
    assert not covered(*p), name + " should not be covered"
sizes = [sum(len(m.cell_tiles(c)) for c in p) for p in parts]
print(len(parts), "parts,", len(cells), "cells,", sum(sizes), "tiles, largest part", max(sizes))
assert 1_000_000 < sum(sizes) < 2_000_000 and max(sizes) <= m.PART_TILES
print("ALL PASS")
