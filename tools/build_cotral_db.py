"""Converte il GTFS ferroviario di Cotral nel database delle ferrovie Roma-Lido (Metromare) e
Roma-Viterbo, da affiancare a gtfs.db e trains.db nell'app.

Uso:
    python tools/build_cotral_db.py <GTFS_FERRO.zip> app/src/main/assets/cotral.db

Il file si scarica da Cotral (solo in HTTP):
    http://travel.mob.cotralspa.it:7777/GTFS/GTFS_FERRO.zip
Il builder dell'app (gtfs/update/CotralDbBuilder.kt) e' la traduzione di questo script e produce lo
stesso database.

Schema: lo stesso di trains.db (gtfs.db versione 5 piu' profile_lengths), con id che non si
sovrappongono a quelli di Roma Mobilita' e dei treni FL:
- linee (route_type 2, agenzia Cotral): ROMALIDO -> "RL", RVURB -> "RV" (Flaminio - Montebello),
  RVEXT -> "RVX" (Catalano - Viterbo);
- fermate con gli id di Cotral ("RL_PORTASPAOLO", "RN_FLAMINIO"...);
- corse: id della linea + trip_id ("RL160_8957364"); servizi "CO" + service_id (comuni alle linee);
- calendario: calendar.txt (giorni della settimana tra le date) piu' le eccezioni di calendar_dates.txt,
  espanso in calendar_dates (data, servizio) come quello di Roma Mobilita';
- capolinea (headsign) = nome dell'ultima fermata (il feed non ha trip_headsign).
"""

import csv
import hashlib
import io
import os
import sqlite3
import sys
import zipfile
from datetime import date, datetime, timedelta, timezone

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_trains_db import SCHEMA_VERSION, encode_polyline, simplify  # noqa: E402

# Linea nel feed di Cotral -> (route_id, nome breve, nome lungo, colore)
ROUTES = {
    "ROMALIDO": ("RL", "RL", "Roma - Lido (Metromare)", "00AEEF"),
    "RVURB": ("RV", "RV", "Roma - Viterbo (Flaminio - Montebello)", "F39200"),
    "RVEXT": ("RVX", "RVX", "Roma - Viterbo extraurbana (Catalano - Viterbo)", "C77700"),
}
SERVICE_PREFIX = "CO"
SHAPE_TOLERANCE_M = 3.0
VARIANT_MIN_SHARE = 0.02
VARIANT_MIN_TRIPS = 2
VARIANT_MAX = 5


def seconds(hhmmss):
    h, m, s = hhmmss.strip().split(":")
    return int(h) * 3600 + int(m) * 60 + int(s)


def read(zf, name):
    with zf.open(name) as f:
        return list(csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig")))


def ymd(s):
    return date(int(s[:4]), int(s[4:6]), int(s[6:8]))


def build(zip_path, out_path):
    data = open(zip_path, "rb").read()
    md5 = hashlib.md5(data).hexdigest()
    zf = zipfile.ZipFile(io.BytesIO(data))

    stops = {r["stop_id"]: (r["stop_name"].strip(), float(r["stop_lat"]), float(r["stop_lon"])) for r in read(zf, "stops.txt")}
    trips = {r["trip_id"]: r for r in read(zf, "trips.txt") if r["route_id"] in ROUTES}
    times = {}
    for r in read(zf, "stop_times.txt"):
        if r["trip_id"] in trips:
            t = r["arrival_time"] or r["departure_time"]
            dep = r["departure_time"] or r["arrival_time"]
            times.setdefault(r["trip_id"], []).append((int(r["stop_sequence"]), r["stop_id"], seconds(t), seconds(dep)))

    # Calendario: settimanale + eccezioni.
    days = {}  # servizio -> set di date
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
    used_services = {t["service_id"] for t in trips.values()}
    calendar = sorted((int(d.strftime("%Y%m%d")), SERVICE_PREFIX + sid) for sid in used_services for d in days.get(sid, ()))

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
    used_routes = sorted({trips[t]["route_id"] for t in times})
    db.executemany(
        "INSERT INTO routes VALUES (?,?,?,?,?,?,?)",
        [(ROUTES[r][0], ROUTES[r][1], ROUTES[r][2], 2, ROUTES[r][3], "FFFFFF", "Cotral") for r in used_routes],
    )

    profiles = {}
    trip_rows = []
    used_stops = set()
    pairs = set()
    patterns = {}  # (linea, direzione) -> {sequenza: [corse, {tracciato: n}]}
    shape_trips = {}  # (linea, direzione) -> {tracciato: corse}
    for trip_id in sorted(times):
        rows = sorted(times[trip_id])
        info = trips[trip_id]
        route = ROUTES[info["route_id"]][0]
        direction = int(info.get("direction_id") or 0)
        start = rows[0][2]
        # Orario a ogni fermata: partenza (all'ultima l'arrivo), come per i treni FL.
        secs = [r[3] if i < len(rows) - 1 else r[2] for i, r in enumerate(rows)]
        key = tuple((r[1], s - start) for r, s in zip(rows, secs))
        profile_id = profiles.setdefault(key, len(profiles))
        seq = tuple(r[1] for r in rows)
        used_stops.update(seq)
        pairs.update((s, route) for s in seq)
        headsign = stops[seq[-1]][0]
        shape = info.get("shape_id") or ""
        entry = patterns.setdefault((route, direction), {}).setdefault(seq, [0, {}])
        entry[0] += 1
        if shape:
            entry[1][shape] = entry[1].get(shape, 0) + 1
            counts = shape_trips.setdefault((route, direction), {})
            counts[shape] = counts.get(shape, 0) + 1
        trip_rows.append((route + trip_id, route, headsign, direction, SERVICE_PREFIX + info["service_id"], profile_id, start))

    db.executemany("INSERT INTO stops VALUES (?,?,?,?,?)", [(s, None, *stops[s]) for s in sorted(used_stops)])
    db.executemany("INSERT INTO trips VALUES (?,?,?,?,?,?,?)", trip_rows)
    db.executemany(
        "INSERT OR IGNORE INTO profile_stops VALUES (?,?,?,?)",
        ((stop_id, pid, idx, off) for key, pid in profiles.items() for idx, (stop_id, off) in enumerate(key)),
    )
    db.executemany("INSERT INTO profile_lengths VALUES (?,?)", ((pid, len(key)) for key, pid in profiles.items()))
    db.executemany("INSERT INTO stop_routes VALUES (?,?)", sorted(pairs))

    main_shape = {}
    for (route, direction), seqs in sorted(patterns.items()):
        seq, (count, shape_counts) = max(seqs.items(), key=lambda kv: (kv[1][0], kv[0]))
        total = sum(c[0] for c in seqs.values())
        db.execute("INSERT INTO route_patterns VALUES (?,?,?,?,?)",
                   (route, direction, stops[seq[-1]][0], total, ",".join(seq)))
        if shape_counts:
            main_shape[(route, direction)] = max(shape_counts.items(), key=lambda kv: (kv[1], kv[0]))[0]

    points = {}
    for r in read(zf, "shapes.txt"):
        points.setdefault(r["shape_id"], []).append((int(r["shape_pt_sequence"]), float(r["shape_pt_lat"]), float(r["shape_pt_lon"])))
    for (route, direction), counts in sorted(shape_trips.items()):
        main = main_shape.get((route, direction))
        total = sum(counts.values())
        variants = sorted(
            (s for s, c in counts.items() if s != main and c >= VARIANT_MIN_TRIPS and c >= VARIANT_MIN_SHARE * total),
            key=lambda s: (-counts[s], s),
        )[:VARIANT_MAX]
        for shape in ([main] if main else []) + variants:
            pts = [(la, lo) for _, la, lo in sorted(points.get(shape, []))]
            if len(pts) < 2:
                continue
            db.execute("INSERT INTO route_shapes VALUES (?,?,?,?,?,?)",
                       (route, direction, shape, counts[shape], 1 if shape == main else 0,
                        encode_polyline(simplify(pts, SHAPE_TOLERANCE_M))))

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
    print(f"Cotral: linee {', '.join(ROUTES[r][0] for r in used_routes)}; {len(trip_rows)} corse, {len(used_stops)} stazioni, "
          f"{len(profiles)} profili, valido dal {meta['feed_start_date']} al {meta['feed_end_date']} -> {out_path}")


if __name__ == "__main__":
    build(sys.argv[1], sys.argv[2])
