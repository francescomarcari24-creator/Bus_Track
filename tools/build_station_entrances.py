"""Ingressi delle stazioni della metro e dei treni FL da OpenStreetMap, per il navigatore dell'app.

Uso:
    python tools/build_station_entrances.py app/src/main/assets/gtfs.db \
        app/src/main/assets/trains.db,app/src/main/assets/cotral.db app/src/main/assets/station_entrances.tsv [osm.json]

Il secondo argomento elenca, separati da virgole, i database delle stazioni ferroviarie (treni FL e ferrovie
Cotral), trattate allo stesso modo.

Senza osm.json scarica i dati da Overpass (https://overpass-api.de) con la richiesta QUERY qui sotto;
con osm.json usa quel file (la risposta di Overpass salvata).

Uscita (righe separate da tabulazioni, lette da routing/StationEntrances.kt):
    stop_id  lat  lon  inner_m  replace  nome
- inner_m: percorso dentro la stazione dall'ingresso ai binari, stimato: distanza in linea d'aria
  dalla fermata (metro) o dal marciapiede più vicino (FL) più un tratto fisso per scale e mezzanini.
- replace = 1 per la metro: la fermata si raggiunge solo dagli ingressi (le sue coordinate sono sotto
  terra); 0 per le stazioni FL: gli ingressi si aggiungono al punto della stazione (il fabbricato).

Abbinamento: ogni ingresso della metro (railway=subway_entrance) va alla stazione della metro più
vicina, entro METRO_MAX_M; ogni ingresso di stazione ferroviaria (railway=train_station_entrance, o
nodo entrance=* di un edificio/area di stazione) alla stazione FL più vicina, entro TRAIN_MAX_M. Una
stazione della metro con più fermate (direzioni, linee diverse) dà gli stessi ingressi a tutte.
"""

import json
import math
import sqlite3
import sys
import urllib.parse
import urllib.request
from collections import defaultdict

BBOX = "41.64,12.22,42.11,12.81"  # area delle fermate di Roma Mobilità (+ margine)
QUERY = f"""
[out:json][timeout:240];
(
  node["railway"="subway_entrance"]({BBOX});
  node["railway"="train_station_entrance"]({BBOX});
  way["building"="train_station"]({BBOX});
  way["railway"="station"]({BBOX});
  way["public_transport"="station"]({BBOX});
)->.st;
.st out tags center;
node(w.st)["entrance"]->.ent;
.ent out;
(
  way["railway"="platform"]({BBOX});
  way["public_transport"="platform"]["train"="yes"]({BBOX});
  way["public_transport"="platform"]["subway"="yes"]({BBOX});
);
out tags geom;
"""

METRO_MAX_M = 350.0
TRAIN_MAX_M = 400.0
PLATFORM_MAX_M = 500.0  # marciapiedi considerati di una stazione FL
METRO_VERTICAL_M = 40.0  # scale/scale mobili e mezzanino, come metri a piedi
TRAIN_VERTICAL_M = 30.0  # sottopassaggio e scale verso il binario
EXCLUDED_ENTRANCE = {"service", "emergency", "garage", "exit_only"}


def haversine(lat1, lon1, lat2, lon2):
    r = 6371000.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


def fetch():
    data = urllib.parse.urlencode({"data": QUERY}).encode()
    req = urllib.request.Request("https://overpass-api.de/api/interpreter", data=data,
                                 headers={"User-Agent": "BusTrack-station-entrances"})
    with urllib.request.urlopen(req, timeout=300) as r:
        return json.load(r)


def metro_stations(gtfs):
    """Stazioni della metro: nome → fermate [(stop_id, lat, lon)] (una per direzione e linea)."""
    rows = gtfs.execute(
        """SELECT DISTINCT s.stop_id, s.name, s.lat, s.lon FROM stops s
           JOIN stop_routes sr ON sr.stop_id = s.stop_id JOIN routes r ON r.route_id = sr.route_id
           WHERE r.route_type = 1""").fetchall()
    out = defaultdict(list)
    for sid, name, lat, lon in rows:
        out[name.strip().lower()].append((sid, lat, lon))
    return out


def usable(tags):
    if tags.get("entrance") in EXCLUDED_ENTRANCE:
        return False
    return tags.get("access") not in ("no", "private")


def main():
    gtfs = sqlite3.connect(sys.argv[1])
    out_path = sys.argv[3]
    osm = json.load(open(sys.argv[4], encoding="utf-8")) if len(sys.argv) > 4 else fetch()
    stamp = osm.get("osm3s", {}).get("timestamp_osm_base", "?")

    metro = metro_stations(gtfs)
    metro_center = {k: (sum(s[1] for s in v) / len(v), sum(s[2] for s in v) / len(v)) for k, v in metro.items()}
    fl = [row for path in sys.argv[2].split(",")
          for row in sqlite3.connect(path).execute("SELECT stop_id, name, lat, lon FROM stops").fetchall()]

    subway_entrances, train_entrances, platforms = [], [], []
    for e in osm["elements"]:
        t = e.get("tags", {})
        if e["type"] == "node":
            if not usable(t):
                continue
            if t.get("railway") == "subway_entrance":
                subway_entrances.append(e)
            elif t.get("railway") == "train_station_entrance" or "entrance" in t:
                train_entrances.append(e)
        elif e["type"] == "way" and "geometry" in e and (t.get("railway") == "platform" or t.get("public_transport") == "platform"):
            if t.get("subway") == "yes" or t.get("tram") == "yes" or t.get("bus") == "yes":
                continue
            platforms.append([(p["lat"], p["lon"]) for p in e["geometry"]])

    rows = []
    # Metro: ogni ingresso alla stazione più vicina (per nome), a tutte le sue fermate.
    used_metro = defaultdict(int)
    for e in subway_entrances:
        lat, lon = e["lat"], e["lon"]
        best = min(metro_center, key=lambda k: haversine(lat, lon, *metro_center[k]))
        if haversine(lat, lon, *metro_center[best]) > METRO_MAX_M:
            continue
        used_metro[best] += 1
        for sid, slat, slon in metro[best]:
            inner = haversine(lat, lon, slat, slon) + METRO_VERTICAL_M
            rows.append((sid, lat, lon, inner, 1, metro[best] and best))

    # Stazioni FL: ogni ingresso alla stazione più vicina.
    used_fl = defaultdict(int)
    for e in train_entrances:
        lat, lon = e["lat"], e["lon"]
        sid, name, slat, slon = min(fl, key=lambda s: haversine(lat, lon, s[2], s[3]))
        if haversine(lat, lon, slat, slon) > TRAIN_MAX_M:
            continue
        near = [p for p in platforms if any(haversine(slat, slon, a, b) <= PLATFORM_MAX_M for a, b in p)]
        pts = [pt for p in near for pt in p] or [(slat, slon)]
        inner = min(haversine(lat, lon, a, b) for a, b in pts) + TRAIN_VERTICAL_M
        used_fl[name] += 1
        rows.append((sid, lat, lon, inner, 0, name.lower()))

    # Doppioni (stesso ingresso mappato due volte): uno solo per fermata e posizione.
    seen = set()
    with open(out_path, "w", encoding="utf-8", newline="\n") as f:
        f.write(f"# version {stamp}\n")
        f.write("# Ingressi delle stazioni da OpenStreetMap (tools/build_station_entrances.py)\n")
        f.write("# stop_id\tlat\tlon\tinner_m\treplace\tnome\n")
        n = 0
        for sid, lat, lon, inner, repl, name in sorted(rows):
            key = (sid, round(lat, 6), round(lon, 6))
            if key in seen:
                continue
            seen.add(key)
            f.write(f"{sid}\t{lat:.6f}\t{lon:.6f}\t{inner:.0f}\t{repl}\t{name}\n")
            n += 1

    print(f"OSM al {stamp}: {len(subway_entrances)} ingressi metro, {len(train_entrances)} ingressi di stazioni, {len(platforms)} marciapiedi")
    print(f"metro: {len(used_metro)}/{len(metro)} stazioni con ingressi; senza: {sorted(set(metro) - set(used_metro))}")
    print(f"FL: {len(used_fl)} stazioni con ingressi: {dict(sorted(used_fl.items()))}")
    print(f"{n} righe in {out_path}")


if __name__ == "__main__":
    main()
