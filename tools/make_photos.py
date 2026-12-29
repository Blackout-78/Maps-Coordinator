#!/usr/bin/env python3
"""Makes an offline aerial photo file (.mbtiles) for Maps Coordinator.

Photos: USGS The National Map orthoimagery (USDA, USGS), a US government service with no use restrictions.
Usage: make_photos.py out.mbtiles west south east north [minzoom maxzoom]
       make_photos.py --arizona-count            (how many parts the whole state takes)
       make_photos.py --arizona N                (make part N, from 1, as arizona-NN.mbtiles)
"""
import math
import sqlite3
import sys
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor

URL = "https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer/tile/{z}/{y}/{x}"
YEAR = "2024"  # the year the service says its pictures were last refreshed


def tile_x(lon, z):
    return int((lon + 180) / 360 * 2 ** z)


def tile_y(lat, z):
    return int((1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2 * 2 ** z)


def fetch(t):
    z, x, y = t
    for attempt in range(5):
        try:
            req = urllib.request.Request(URL.format(z=z, x=x, y=y), headers={"User-Agent": "MapsCoordinator-photo-maker"})
            with urllib.request.urlopen(req, timeout=60) as r:
                data = r.read()
            if data[:2] == b"\xff\xd8" or data[:4] == b"\x89PNG":
                return t, data
        except Exception:
            pass
        time.sleep(2 * (attempt + 1))
    return t, None


# the state line, roughly (lon, lat)
ARIZONA = [(-109.05, 37.0), (-114.05, 37.0), (-114.05, 36.19), (-114.74, 36.02), (-114.57, 35.14), (-114.63, 34.87),
           (-114.14, 34.30), (-114.53, 33.93), (-114.72, 33.40), (-114.52, 33.03), (-114.47, 32.84), (-114.72, 32.72),
           (-114.81, 32.49), (-111.07, 31.33), (-109.05, 31.33)]
PART_TILES = 100_000          # about 1.5 GB
MAX_BYTES = 1_850_000_000     # GitHub takes files under 2 GiB


def inside(z, x, y):
    """True when the tile, plus a little margin, touches Arizona."""
    n = 2 ** z
    def lon(i): return i / n * 360 - 180
    def lat(j): return math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * j / n))))
    w, e, north, south = lon(x) - 0.03, lon(x + 1) + 0.03, lat(y) + 0.03, lat(y + 1) - 0.03
    def in_state(px, py):
        hit = False
        for (x1, y1), (x2, y2) in zip(ARIZONA, ARIZONA[1:] + ARIZONA[:1]):
            if (y1 > py) != (y2 > py) and px < x1 + (py - y1) * (x2 - x1) / (y2 - y1):
                hit = not hit
        return hit
    return (any(in_state(px, py) for px in (w, (w + e) / 2, e) for py in (south, (south + north) / 2, north))
            or any(w <= px <= e and south <= py <= north for px, py in ARIZONA))


def cell_tiles(cell):
    """Every tile of zoom 10 to 16 under one zoom-10 cell, kept to the state from zoom 13 down."""
    cx, cy = cell
    out = []
    for z in range(10, 17):
        k = z - 10
        for x in range(cx << k, (cx + 1) << k):
            for y in range(cy << k, (cy + 1) << k):
                if z < 13 or inside(13, x >> (z - 13), y >> (z - 13)):
                    out.append((z, x, y))
    return out


def arizona_parts():
    cells = [(x, y)
             for y in range(tile_y(37.05, 10), tile_y(31.30, 10) + 1)
             for x in range(tile_x(-114.85, 10), tile_x(-109.0, 10) + 1)
             if inside(10, x, y)]
    parts, size = [[]], 0
    for c in cells:
        n = len(cell_tiles(c))
        if size + n > PART_TILES:
            parts.append([])
            size = 0
        parts[-1].append(c)
        size += n
    return parts


def new_file(path, lo, hi):
    db = sqlite3.connect(path)
    db.execute("CREATE TABLE metadata (name TEXT, value TEXT)")
    db.execute("CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
    db.executemany("INSERT INTO metadata VALUES (?, ?)", [
        ("name", "Aerial photos"), ("format", "jpg"), ("minzoom", str(lo)), ("maxzoom", str(hi)),
        ("year", YEAR), ("attribution", "USDA, USGS The National Map")])
    return db


def close_file(db):
    db.execute("CREATE UNIQUE INDEX tile_index ON tiles (zoom_level, tile_column, tile_row)")
    db.commit()
    db.close()


def build(out, tiles, lo, hi):
    """Writes the tiles to [out]; past MAX_BYTES it goes on in out-b, out-c, ..."""
    print(len(tiles), "tiles to get", flush=True)
    db, size, extra = new_file(out, lo, hi), 0, 0
    missing = 0
    with ThreadPoolExecutor(6) as pool:  # gentle on the government server
        for i, ((z, x, y), data) in enumerate(pool.map(fetch, tiles), 1):
            if data is None:
                missing += 1
            else:
                if size + len(data) > MAX_BYTES:
                    close_file(db)
                    extra += 1
                    db, size = new_file(out.replace(".mbtiles", "-" + "abcdefgh"[extra] + ".mbtiles"), lo, hi), 0
                db.execute("INSERT INTO tiles VALUES (?, ?, ?, ?)", (z, x, 2 ** z - 1 - y, data))
                size += len(data)
            if i % 2000 == 0:
                db.commit()
                print(i, "done,", missing, "missing", flush=True)
    close_file(db)
    print("finished,", missing, "missing")
    if missing > len(tiles) * 0.01:
        sys.exit("too many tiles missing")


def main():
    if sys.argv[1] == "--arizona-count":
        print(len(arizona_parts()))
        return
    if sys.argv[1] == "--arizona":
        n = int(sys.argv[2])
        build(f"arizona-{n:02d}.mbtiles", [t for c in arizona_parts()[n - 1] for t in cell_tiles(c)], 10, 16)
        return
    out = sys.argv[1]
    west, south, east, north = map(float, sys.argv[2:6])
    lo, hi = (int(a) for a in sys.argv[6:8]) if len(sys.argv) > 6 else (10, 16)
    build(out, [(z, x, y)
                for z in range(lo, hi + 1)
                for x in range(tile_x(west, z), tile_x(east, z) + 1)
                for y in range(tile_y(north, z), tile_y(south, z) + 1)], lo, hi)


if __name__ == "__main__":
    main()
