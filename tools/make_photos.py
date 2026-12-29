#!/usr/bin/env python3
"""Makes an offline aerial photo file (.mbtiles) for Maps Coordinator.

Photos: USGS The National Map orthoimagery (USDA, USGS), a US government service with no use restrictions.
Usage: make_photos.py out.mbtiles west south east north [minzoom maxzoom]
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


def main():
    out = sys.argv[1]
    west, south, east, north = map(float, sys.argv[2:6])
    lo, hi = (int(a) for a in sys.argv[6:8]) if len(sys.argv) > 6 else (10, 16)
    tiles = [(z, x, y)
             for z in range(lo, hi + 1)
             for x in range(tile_x(west, z), tile_x(east, z) + 1)
             for y in range(tile_y(north, z), tile_y(south, z) + 1)]
    print(len(tiles), "tiles to get", flush=True)
    db = sqlite3.connect(out)
    db.execute("CREATE TABLE metadata (name TEXT, value TEXT)")
    db.execute("CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
    db.executemany("INSERT INTO metadata VALUES (?, ?)", [
        ("name", "Aerial photos"), ("format", "jpg"), ("minzoom", str(lo)), ("maxzoom", str(hi)),
        ("bounds", f"{west},{south},{east},{north}"), ("year", YEAR), ("attribution", "USDA, USGS The National Map")])
    missing = 0
    with ThreadPoolExecutor(6) as pool:  # gentle on the government server
        for i, ((z, x, y), data) in enumerate(pool.map(fetch, tiles), 1):
            if data is None:
                missing += 1
            else:
                db.execute("INSERT INTO tiles VALUES (?, ?, ?, ?)", (z, x, 2 ** z - 1 - y, data))
            if i % 2000 == 0:
                db.commit()
                print(i, "done,", missing, "missing", flush=True)
    db.execute("CREATE UNIQUE INDEX tile_index ON tiles (zoom_level, tile_column, tile_row)")
    db.commit()
    db.close()
    print("finished,", missing, "missing")
    if missing > len(tiles) * 0.01:
        sys.exit("too many tiles missing")


if __name__ == "__main__":
    main()
