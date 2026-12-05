"""Converte il GTFS dei bus Cotral nel database delle linee extraurbane che partono o arrivano a Roma,
da affiancare a gtfs.db, trains.db e cotral.db nell'app.

Uso:
    python tools/build_cotral_bus_db.py <GTFS_COTRAL.zip> app/src/main/assets/gtfs.db app/src/main/assets/cotralbus.db

Il file si scarica da Cotral (pagina Open Data del sito, ~34 MB):
    http://travel.mob.cotralspa.it:7777/GTFS/GTFS_COTRAL.zip
Il builder dell'app (gtfs/update/CotralBusDbBuilder.kt) e' la traduzione di questo script e produce lo
stesso database.

Regole:
- "Roma" = le celle di ~500 m che contengono fermate di Roma Mobilita' (dal gtfs.db passato): si tengono
  le corse con il primo o l'ultimo capolinea a Roma, con tutto il loro percorso (anche fuori Roma);
- linee: Cotral ha un codice per verso ("PI5A" Roma Ponte Mammolo - Tivoli, "PI5D" Tivoli - Roma Ponte
  Mammolo): se il codice finisce con A o D la lettera diventa la direzione (A = 0, D = 1) e il resto il
  nome della linea ("PI5"); altrimenti codice e direzione restano quelli del feed;
- id: linee "CB" + codice ("CBPI5"), fermate "CB" + stop_id con il codice Cotral in `code` ("f3583"),
  corse e servizi "CB" + id;
- nomi delle fermate "ROMA | Anagnina (Metro A) # f3583" -> "Roma, Anagnina (Metro A)";
- capolinea di ogni direzione = ultima parte del nome della linea ("... - Tivoli"), altrimenti il nome
  dell'ultima fermata;
- calendario: calendar.txt (settimanale) piu' le eccezioni di calendar_dates.txt, espanso.
Schema: lo stesso di trains.db (gtfs.db versione 5 piu' profile_lengths).
"""

import csv
import hashlib
import io
import os
import re
import sqlite3
import sys
import zipfile
from datetime import date, datetime, timedelta, timezone

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_trains_db import SCHEMA_VERSION, encode_polyline, simplify  # noqa: E402

PREFIX = "CB"
COLOR = "003C71"
CELL_LAT = 0.0045
CELL_LON = 0.006
SHAPE_TOLERANCE_M = 3.0
VARIANT_MIN_SHARE = 0.02
VARIANT_MIN_TRIPS = 2
VARIANT_MAX = 5


def seconds(hhmmss):
    h, m, s = hhmmss.strip().split(":")
    return int(h) * 3600 + int(m) * 60 + int(s)


# Virgoletta non raddoppiata in mezzo a un campo tra virgolette (Cotral: "ALATRI |  Istituto Magistrale
# "Pietrobono"  # f4702"): non preceduta da virgola o virgoletta e non seguita da virgola, virgoletta o fine riga.
STRAY_QUOTE = re.compile(r'(?<=[^,"])"(?=[^,"\r\n])')


def tolerant(lines):
    """Raddoppia le virgolette sparse, come le tiene il lettore dell'app (CsvReader): restano nel testo."""
    for line in lines:
        yield STRAY_QUOTE.sub('""', line) if '"' in line else line


def read(zf, name):
    with zf.open(name) as f:
        yield from csv.DictReader(tolerant(io.TextIOWrapper(f, encoding="utf-8-sig")))


def ymd(s):
    s = s.strip()
    return date(int(s[:4]), int(s[4:6]), int(s[6:8]))


def strip_code(name):
    i = name.rfind(" # ")
    return (name[:i] if i >= 0 else name).strip()


def title(s):
    """Maiuscola solo dopo un carattere che non e' una lettera (come CotralBusDbBuilder.title)."""
    out = []
    prev_letter = False
    for ch in s:
        out.append(ch.lower() if prev_letter else ch.upper())
        prev_letter = ch.isalpha()
    return "".join(out)


def stop_name(raw):
    name = strip_code(raw)
    if "|" in name:
        loc, rest = name.split("|", 1)
        loc, rest = title(" ".join(loc.split())), " ".join(rest.split())
        return f"{loc}, {rest}" if rest else loc
    name = " ".join(name.split())
    return title(name) if name.upper() == name else name


def line_of(code, direction_id):
    """("PI5A", "0") -> ("PI5", 0); codici senza A/D finale restano interi."""
    if len(code) > 1 and code[-1] in "AD":
        return code[:-1], 0 if code[-1] == "A" else 1
    return code, int(direction_id or 0)


def rome_cells(gtfs_db):
    db = sqlite3.connect(gtfs_db)
    cells = {(int(la / CELL_LAT), int(lo / CELL_LON)) for la, lo in db.execute("SELECT lat, lon FROM stops")}
    db.close()
    return cells


def build(zip_path, gtfs_db, out_path):
    md5 = hashlib.md5(open(zip_path, "rb").read()).hexdigest()
    zf = zipfile.ZipFile(zip_path)
    cells = rome_cells(gtfs_db)

    stops = {r["stop_id"]: (stop_name(r["stop_name"]), float(r["stop_lat"]), float(r["stop_lon"])) for r in read(zf, "stops.txt")}

    def in_rome(sid):
        _, la, lo = stops[sid]
        return (int(la / CELL_LAT), int(lo / CELL_LON)) in cells

    routes = {}
    for r in read(zf, "routes.txt"):
        line, direction = line_of(r["route_short_name"].strip(), None)
        routes[r["route_id"]] = (r["route_short_name"].strip(), strip_code(r["route_long_name"]))
    trips = {}
    for r in read(zf, "trips.txt"):
        code, long_name = routes[r["route_id"]]
        line, direction = line_of(code, r.get("direction_id"))
        trips[r["trip_id"]] = (line, direction, long_name, r["service_id"], r.get("shape_id") or "")

    # stop_times: le righe di ogni corsa sono consecutive; si tengono le corse con un capolinea a Roma.
    kept = {}  # trip_id -> [(stop_id, secondi)]
    cur, rows = None, []

    def flush():
        if cur is not None and rows and cur in trips:
            rows.sort()
            if in_rome(rows[0][1]) or in_rome(rows[-1][1]):
                n = len(rows)
                kept[cur] = [(sid, dep if i < n - 1 else arr) for i, (_, sid, arr, dep) in enumerate(rows)]

    for r in read(zf, "stop_times.txt"):
        t = r["trip_id"]
        if t != cur:
            flush()
            cur, rows = t, []
        a = r["arrival_time"].strip() or r["departure_time"].strip()
        d = r["departure_time"].strip() or a
        if not a:
            continue
        rows.append((int(r["stop_sequence"]), r["stop_id"], seconds(a), seconds(d)))
    flush()

    days = {}
    for r in read(zf, "calendar.txt"):
        d, end = ymd(r["start_date"]), ymd(r["end_date"])
        wd = [r[k].strip() == "1" for k in ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")]
        s = days.setdefault(r["service_id"], set())
        while d <= end:
            if wd[d.weekday()]:
                s.add(d)
            d += timedelta(days=1)
    if "calendar_dates.txt" in zf.namelist():
        for r in read(zf, "calendar_dates.txt"):
            s = days.setdefault(r["service_id"], set())
            d = ymd(r["date"])
            if r["exception_type"].strip() == "1":
                s.add(d)
            else:
                s.discard(d)
    used_services = {trips[t][3] for t in kept}
    calendar = sorted((int(d.strftime("%Y%m%d")), PREFIX + sid) for sid in used_services for d in days.get(sid, ()))

    if os.path.exists(out_path):
        os.remove(out_path)
    db = sqlite3.connect(out_path)
    db.executescript(
        """
        PRAGMA journal_mode = OFF;
        PRAGMA synchronous = OFF;
        CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID;
        CREATE TABLE routes (route_id TEXT PRIMARY KEY, short_name TEXT, long_name TEXT,
            route_type INTEGER NOT NULL, color TEXT, text_color TEXT, agency_name TEXT) WITHOUT ROWID;
        CREATE TABLE stops (stop_id TEXT PRIMARY KEY, code TEXT, name TEXT NOT NULL,
            lat REAL NOT NULL, lon REAL NOT NULL) WITHOUT ROWID;
        CREATE TABLE trips (trip_id TEXT PRIMARY KEY, route_id TEXT NOT NULL, headsign TEXT,
            direction_id INTEGER, service_id TEXT NOT NULL, profile_id INTEGER, start_sec INTEGER) WITHOUT ROWID;
        CREATE TABLE profile_stops (stop_id TEXT NOT NULL, profile_id INTEGER NOT NULL, idx INTEGER NOT NULL,
            offset_sec INTEGER NOT NULL, PRIMARY KEY (stop_id, profile_id, idx)) WITHOUT ROWID;
        CREATE TABLE route_patterns (route_id TEXT NOT NULL, direction_id INTEGER NOT NULL, headsign TEXT,
            trip_count INTEGER NOT NULL, stop_ids TEXT NOT NULL, PRIMARY KEY (route_id, direction_id)) WITHOUT ROWID;
        CREATE TABLE route_shapes (route_id TEXT NOT NULL, direction_id INTEGER NOT NULL, shape_id TEXT NOT NULL,
            trip_count INTEGER NOT NULL, is_main INTEGER NOT NULL, polyline TEXT NOT NULL,
            PRIMARY KEY (route_id, direction_id, shape_id)) WITHOUT ROWID;
        CREATE TABLE calendar_dates (date INTEGER NOT NULL, service_id TEXT NOT NULL,
            PRIMARY KEY (date, service_id)) WITHOUT ROWID;
        CREATE TABLE stop_routes (stop_id TEXT NOT NULL, route_id TEXT NOT NULL,
            PRIMARY KEY (stop_id, route_id)) WITHOUT ROWID;
        CREATE TABLE profile_lengths (profile_id INTEGER PRIMARY KEY, stop_count INTEGER NOT NULL);
        """
    )

    profiles = {}
    trip_rows = []
    used_stops = set()
    pairs = set()
    patterns = {}  # (linea, direzione) -> {sequenza: [corse, {tracciato: n}]}
    shape_trips = {}  # (linea, direzione) -> {tracciato: corse}
    names = {}  # linea -> {(direzione, nome lungo): corse}
    for trip_id in kept:  # ordine del file (come il builder dell'app)
        seq_times = kept[trip_id]
        line, direction, long_name, service, shape = trips[trip_id]
        start = seq_times[0][1]
        key = tuple((PREFIX + sid, s - start) for sid, s in seq_times)
        profile_id = profiles.setdefault(key, len(profiles))
        seq = tuple(PREFIX + sid for sid, _ in seq_times)
        used_stops.update(sid for sid, _ in seq_times)
        route = PREFIX + line
        pairs.update((s, route) for s in seq)
        acc = names.setdefault(line, {})
        acc[(direction, long_name)] = acc.get((direction, long_name), 0) + 1
        entry = patterns.setdefault((route, direction), {}).setdefault(seq, [0, {}])
        entry[0] += 1
        if shape:
            entry[1][shape] = entry[1].get(shape, 0) + 1
            counts = shape_trips.setdefault((route, direction), {})
            counts[shape] = counts.get(shape, 0) + 1
        headsign = long_name.rsplit(" - ", 1)[-1].strip() if " - " in long_name else stops[seq_times[-1][0]][0]
        trip_rows.append((PREFIX + trip_id, route, headsign, direction, PREFIX + service, profile_id, start))

    # Nome della linea: quello della direzione 0 piu' frequente (altrimenti il piu' frequente).
    route_rows = []
    for line, acc in sorted(names.items()):
        best = max(acc.items(), key=lambda kv: (kv[0][0] == 0, kv[1], kv[0][1]))[0][1]
        route_rows.append((PREFIX + line, line, best, 3, COLOR, "FFFFFF", "Cotral"))
    db.executemany("INSERT INTO routes VALUES (?,?,?,?,?,?,?)", route_rows)
    db.executemany("INSERT INTO stops VALUES (?,?,?,?,?)",
                   [(PREFIX + s, s, *stops[s]) for s in sorted(used_stops)])
    db.executemany("INSERT INTO trips VALUES (?,?,?,?,?,?,?)", trip_rows)
    db.executemany(
        "INSERT OR IGNORE INTO profile_stops VALUES (?,?,?,?)",
        ((stop_id, pid, idx, off) for key, pid in profiles.items() for idx, (stop_id, off) in enumerate(key)),
    )
    db.executemany("INSERT INTO profile_lengths VALUES (?,?)", ((pid, len(key)) for key, pid in profiles.items()))
    db.executemany("INSERT INTO stop_routes VALUES (?,?)", sorted(pairs))

    headsign_of = {}
    for t in trip_rows:
        acc = headsign_of.setdefault((t[1], t[3]), {})
        acc[t[2]] = acc.get(t[2], 0) + 1
    main_shape = {}
    pattern_rows = []
    for (route, direction), seqs in sorted(patterns.items()):
        seq, (count, shape_counts) = max(seqs.items(), key=lambda kv: (kv[1][0], kv[0]))
        total = sum(c[0] for c in seqs.values())
        headsign = max(headsign_of[(route, direction)].items(), key=lambda kv: (kv[1], kv[0]))[0]
        pattern_rows.append((route, direction, headsign, total, ",".join(seq)))
        if shape_counts:
            main_shape[(route, direction)] = max(shape_counts.items(), key=lambda kv: (kv[1], kv[0]))[0]
    db.executemany("INSERT INTO route_patterns VALUES (?,?,?,?,?)", pattern_rows)

    chosen = {}  # (linea, direzione) -> [tracciati]
    for (route, direction), counts in sorted(shape_trips.items()):
        main = main_shape.get((route, direction))
        total = sum(counts.values())
        variants = sorted(
            (s for s, c in counts.items() if s != main and c >= VARIANT_MIN_TRIPS and c >= VARIANT_MIN_SHARE * total),
            key=lambda s: (-counts[s], s),
        )[:VARIANT_MAX]
        chosen[(route, direction)] = ([main] if main else []) + variants
    needed = {s for lst in chosen.values() for s in lst}
    points = {}
    for r in read(zf, "shapes.txt"):
        if r["shape_id"] in needed:
            points.setdefault(r["shape_id"], []).append((int(r["shape_pt_sequence"]), float(r["shape_pt_lat"]), float(r["shape_pt_lon"])))
    shape_rows = []
    for (route, direction), lst in sorted(chosen.items()):
        counts = shape_trips[(route, direction)]
        for shape in lst:
            pts = [(la, lo) for _, la, lo in sorted(points.get(shape, []))]
            if len(pts) < 2:
                continue
            shape_rows.append((route, direction, shape, counts[shape], 1 if shape == main_shape.get((route, direction)) else 0,
                               encode_polyline(simplify(pts, SHAPE_TOLERANCE_M))))
    db.executemany("INSERT INTO route_shapes VALUES (?,?,?,?,?,?)", shape_rows)

    db.executemany("INSERT INTO calendar_dates VALUES (?,?)", calendar)
    dates = [d for d, _ in calendar]
    meta = {
        "schema_version": SCHEMA_VERSION,
        "feed_start_date": str(min(dates)) if dates else "",
        "feed_end_date": str(max(dates)) if dates else "",
        "built_at": datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z"),
        "source_id": md5,
        "built_on": "pc",
    }
    db.executemany("INSERT INTO meta VALUES (?,?)", sorted(meta.items()))
    db.commit()
    db.execute("VACUUM")
    db.close()
    print(f"Cotral bus: {len(route_rows)} linee, {len(trip_rows)} corse, {len(used_stops)} fermate, "
          f"{len(profiles)} profili, {len(shape_rows)} tracciati, valido dal {meta['feed_start_date']} "
          f"al {meta['feed_end_date']} -> {out_path} ({os.path.getsize(out_path) / 1e6:.1f} MB)")


if __name__ == "__main__":
    build(sys.argv[1], sys.argv[2], sys.argv[3])
