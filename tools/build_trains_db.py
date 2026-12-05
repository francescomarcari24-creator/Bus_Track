"""Converte gli orari ufficiali Trenitalia (NeTEx livello 1, dal Punto di Accesso Nazionale) nel
database dei treni regionali di Roma, linee FL1-FL8, da affiancare a gtfs.db nell'app.

Uso:
    python tools/build_trains_db.py <IT-IT-TRENITALIA_L1.xml.gz> app/src/main/assets/trains.db [source_id]

Il file si scarica dal NAP (dataset 1077621 "OAP Trenitalia - NeTEx Livello 1"):
    https://www.cciss.it/nap/mmtis/public/en/catalog/Dataset/1077621
  -> "Valid asset" = https://www.cciss.it/nap/mmtis/public/api/v1/download/blob/Asset/<id>/checkedResource
source_id e' l'identificativo (blobId) del file sul NAP: l'app lo confronta con quello pubblicato
per capire se c'e' un orario nuovo. Il builder dell'app (TrainsDbBuilder.kt) e' la traduzione di
questo script e produce lo stesso database.

Schema: lo stesso di gtfs.db (versione 5), piu' la tabella profile_lengths, con id che non si sovrappongono a quelli di Roma Mobilita':
- stazioni "S08409" (= codice di ViaggiaTreno: "S" + codice RFI a 5 cifre), linee "FL1".."FL8"
  (route_type 2), corse "FS<numero treno>" (con "_2", "_3"... se lo stesso numero ha piu' corse),
  servizi "FS<n>".
Il NeTEx non dice a quale FL appartiene un treno: le linee si ricavano dai capolinea (CANONICAL) e
ogni treno regionale va alla linea con cui condivide piu' stazioni; le stazioni fuori linea (es. oltre
Minturno verso Napoli) si tolgono dalla corsa, che conserva la destinazione vera.
"""

import gzip
import math
import os
import sqlite3
import sys
import xml.etree.ElementTree as ET
from datetime import date, datetime, timedelta, timezone

SCHEMA_VERSION = "5"
NS = "{http://www.netex.org.uk/netex}"

# Categorie dei treni considerati (Line/ShortName del NeTEx).
CATEGORIES = {"0083_REG", "0083_RV"}

# Linee FL: nome, colore, capolinea interno (verso Roma) e capolinea esterno (codici stazione NeTEx),
# e le coppie di capolinea delle corse che definiscono le stazioni della linea.
TERMINI = "830008409"
TIBURTINA = "830008217"
OSTIENSE = "830008406"
FIUMICINO = "830008412"
LINES = [
    ("FL1", "Fiumicino Aeroporto - Orte", "6BB33F", FIUMICINO, "830008209",
     [(FIUMICINO, "830008209"), (FIUMICINO, "830008214")]),
    ("FL2", "Roma Tiburtina - Tivoli", "E2007A", TERMINI, "830008508",
     [(TIBURTINA, "830008526"), (TIBURTINA, "830008508")]),
    ("FL3", "Roma - Cesano - Viterbo", "008D8C", TERMINI, "830008304",
     [(TIBURTINA, "830008304"), (OSTIENSE, "830008304"), (OSTIENSE, "830008319"), (TIBURTINA, "830008319")]),
    ("FL4", "Roma - Castelli Romani", "F2A900", TERMINI, "830008734",
     [(TERMINI, "830008751"), (TERMINI, "830008704"), (TERMINI, "830008734")]),
    ("FL5", "Roma - Civitavecchia", "F08A00", TERMINI, "830008010", [(TERMINI, "830008010")]),
    ("FL6", "Roma - Frosinone - Cassino", "7A5195", TERMINI, "830008671", [(TERMINI, "830008671")]),
    ("FL7", "Roma - Latina - Formia - Minturno", "D7262D", TERMINI, "830009150", [(TERMINI, "830009150")]),
    ("FL8", "Roma - Nettuno", "3E8EDE", TERMINI, "830008710", [(TERMINI, "830008710")]),
]
# Un treno va alla linea se ne tocca almeno 3 stazioni che sono almeno meta' delle sue fermate,
# oppure almeno 5 (es. i regionali Roma-Napoli via Formia, che in Lazio fanno servizio FL7).
MIN_HITS = 3
MIN_SHARE = 0.5
MIN_HITS_ANY_SHARE = 5

SHAPE_TOLERANCE_M = 3.0
VARIANT_MIN_SHARE = 0.02
VARIANT_MIN_TRIPS = 2
VARIANT_MAX = 5


def tag(el):
    t = el.tag
    return t[len(NS):] if t.startswith(NS) else t


def code_of(ref: str) -> str:
    return ref.rsplit(":", 1)[1]


def stop_id_of(code: str) -> str:
    """830008409 -> S08409 (codice ViaggiaTreno)."""
    return "S%05d" % int(code[2:])


def seconds(hhmmss: str, day_offset: int) -> int:
    h, m, s = hhmmss.strip().split(":")
    return int(h) * 3600 + int(m) * 60 + int(s) + 86400 * day_offset


def simplify(points, tolerance_m):
    if len(points) < 3:
        return list(points)
    lat0 = math.radians(sum(p[0] for p in points) / len(points))
    kx, ky = 111320.0 * math.cos(lat0), 110574.0
    xy = [(p[1] * kx, p[0] * ky) for p in points]
    keep = [False] * len(points)
    keep[0] = keep[-1] = True
    stack = [(0, len(points) - 1)]
    while stack:
        a, b = stack.pop()
        ax, ay = xy[a]
        bx, by = xy[b]
        dx, dy = bx - ax, by - ay
        norm = math.hypot(dx, dy)
        far, far_d = -1, 0.0
        for i in range(a + 1, b):
            px, py = xy[i]
            d = math.hypot(px - ax, py - ay) if norm == 0 else abs(dx * (ay - py) - (ax - px) * dy) / norm
            if d > far_d:
                far, far_d = i, d
        if far_d > tolerance_m:
            keep[far] = True
            stack.append((a, far))
            stack.append((far, b))
    return [p for p, k in zip(points, keep) if k]


def encode_polyline(points):
    out = []
    prev_lat = prev_lon = 0
    for lat, lon in points:
        ilat, ilon = round(lat * 1e5), round(lon * 1e5)
        for delta in (ilat - prev_lat, ilon - prev_lon):
            v = ~(delta << 1) if delta < 0 else delta << 1
            while v >= 0x20:
                out.append(chr((0x20 | (v & 0x1F)) + 63))
                v >>= 5
            out.append(chr(v + 63))
        prev_lat, prev_lon = ilat, ilon
    return "".join(out)


def read_netex(path):
    """Legge il NeTEx in streaming; restituisce i dati necessari (tutta Italia, poi si filtra)."""
    stations = {}  # codice -> (nome, lat, lon)
    lines = {}  # Line id -> ShortName
    links = {}  # (codice da, codice a) -> [(lat, lon)]: la prima geometria nel file per quella coppia
    patterns = {}  # ServiceJourneyPattern id -> (categoria, [codici delle fermate])
    journeys = []  # (numero, DayType id, pattern id, [(arrivo, partenza)] nell'ordine delle fermate)
    periods = {}  # DayType id -> (data inizio, bit dei giorni)
    published = ""
    with gzip.open(path) as f:
        for _, el in ET.iterparse(f, events=("end",)):
            t = tag(el)
            if t == "StopPlace":
                loc = el.find(f"{NS}Centroid/{NS}Location")
                stations[el.findtext(f"{NS}PrivateCode").strip()] = (
                    el.findtext(f"{NS}Name").strip(),
                    float(loc.findtext(f"{NS}Latitude")),
                    float(loc.findtext(f"{NS}Longitude")),
                )
                el.clear()
            elif t == "Line":
                lines[el.get("id")] = (el.findtext(f"{NS}ShortName") or "").strip()
            elif t == "ServiceLink":
                pair = (code_of(el.find(f"{NS}FromPointRef").get("ref")), code_of(el.find(f"{NS}ToPointRef").get("ref")))
                if pair not in links:
                    # LineString e posList sono nello spazio dei nomi GML, non in quello NeTEx.
                    pos_el = next((x for x in el.iter() if x.tag.endswith("}posList") or x.tag == "posList"), None)
                    pos = ((pos_el.text if pos_el is not None else "") or "").split()
                    links[pair] = [(float(pos[i]), float(pos[i + 1])) for i in range(0, len(pos) - 1, 2)]
                el.clear()
            elif t == "ServiceJourneyPattern":
                codes = [code_of(sp.find(f"{NS}ScheduledStopPointRef").get("ref"))
                         for sp in el.iter(f"{NS}StopPointInJourneyPattern")]
                line = lines.get(el.find(f"{NS}RouteView/{NS}LineRef").get("ref"), "")
                patterns[el.get("id")] = (line, codes)
                el.clear()
            elif t == "ServiceJourney":
                # I passaggi sono nello stesso ordine delle fermate dello schema (verificato su tutto il file).
                times = []
                for p in el.iter(f"{NS}TimetabledPassingTime"):
                    arr, dep = p.findtext(f"{NS}ArrivalTime"), p.findtext(f"{NS}DepartureTime")
                    times.append((
                        seconds(arr, int(p.findtext(f"{NS}ArrivalDayOffset") or 0)) if arr else None,
                        seconds(dep, int(p.findtext(f"{NS}DepartureDayOffset") or 0)) if dep else None,
                    ))
                journeys.append((
                    (el.findtext(f"{NS}Name") or "").strip(),
                    el.find(f"{NS}dayTypes/{NS}DayTypeRef").get("ref"),
                    el.find(f"{NS}ServiceJourneyPatternRef").get("ref"),
                    times,
                ))
                el.clear()
            elif t == "UicOperatingPeriod":
                day_type = el.get("id").replace(":UicOperatingPeriod:", ":DayType:")
                periods[day_type] = (
                    date.fromisoformat(el.findtext(f"{NS}FromDate").strip()[:10]),
                    el.findtext(f"{NS}ValidDayBits").strip(),
                )
                el.clear()
            elif t == "PublicationTimestamp":
                published = (el.text or "").strip()
    return stations, patterns, journeys, periods, links, published


def main(netex_path, out_path, source_id=""):
    stations, patterns, journeys, periods, links, published = read_netex(netex_path)
    print(f"NeTEx: {len(stations)} stazioni, {len(journeys)} corse, pubblicato {published}")

    # Stazioni di ogni linea: quelle delle corse tra le sue coppie di capolinea.
    line_sets = {name: set() for name, *_ in LINES}
    for number, day_type, pattern_id, times in journeys:
        category, codes = patterns[pattern_id]
        if category not in CATEGORIES or len(codes) < 2:
            continue
        ends = {(codes[0], codes[-1]), (codes[-1], codes[0])}
        for name, _, _, _, _, pairs in LINES:
            if any(p in ends for p in pairs):
                line_sets[name].update(codes)

    # Assegnazione dei treni alle linee.
    order = [name for name, *_ in LINES]
    line_info = {name: (inner, outer) for name, _, _, inner, outer, _ in LINES}
    services = {}  # (inizio, bit) -> service_id
    calendar = set()
    trips = []  # (trip_id, route, headsign, direzione, service_id, [(codice, secondi)], [link id tra le fermate tenute])
    used_numbers = {}
    for number, day_type, pattern_id, times in sorted(journeys, key=lambda j: (j[0], j[1])):
        category, codes = patterns[pattern_id]
        if category not in CATEGORIES or len(codes) < 2 or len(times) != len(codes):
            continue
        hits = {name: sum(c in s for c in codes) for name, s in line_sets.items()}
        best = max(order, key=lambda n: hits[n])  # a parita', la prima in ordine
        n = hits[best]
        if not (n >= MIN_HITS_ANY_SHARE or (n >= MIN_HITS and n >= MIN_SHARE * len(codes))):
            continue
        keep = [i for i, c in enumerate(codes) if c in line_sets[best]]
        if len(keep) < 2:
            continue
        stops = []
        for i in keep:
            arr, dep = times[i]
            sec = arr if i == keep[-1] else dep
            if sec is None:
                sec = dep if arr is None else arr
            if sec is None:
                break
            stops.append((codes[i], sec))
        else:
            if any(stops[k + 1][1] < stops[k][1] for k in range(len(stops) - 1)):
                continue
            # Direzione 0 = dal capolinea interno verso quello esterno (lungo l'asse della linea).
            inner, outer = line_info[best]
            (la, oa), (lb, ob) = stations[inner][1:], stations[outer][1:]
            def proj(code):
                _, lat, lon = stations[code]
                return (lat - la) * (lb - la) + (lon - oa) * (ob - oa) * math.cos(math.radians(la)) ** 2
            direction = 0 if proj(stops[-1][0]) >= proj(stops[0][0]) else 1
            start_day, bits = periods[day_type]
            key = (start_day, bits)
            sid = services.get(key)
            if sid is None:
                sid = services[key] = f"FS{len(services) + 1}"
                for k, b in enumerate(bits):
                    if b == "1":
                        d = start_day + timedelta(days=k)
                        calendar.add((d.year * 10000 + d.month * 100 + d.day, sid))
            used_numbers[number] = used_numbers.get(number, 0) + 1
            trip_id = f"FS{number}" if used_numbers[number] == 1 else f"FS{number}_{used_numbers[number]}"
            headsign = stations[codes[-1]][0].upper()
            # Tracciato: le stazioni dalla prima all'ultima fermata tenuta (anche quelle fuori linea in
            # mezzo); la forma e' fatta dei tratti NeTEx tra stazioni consecutive.
            shape_key = tuple(codes[keep[0]:keep[-1] + 1])
            trips.append((trip_id, best, headsign, direction, sid, stops, shape_key))

    if os.path.exists(out_path):
        os.remove(out_path)
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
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
        -- Solo nel database dei treni: numero di fermate di ogni profilo, per il tabellone delle
        -- partenze (i treni che finiscono in una stazione non ne partono).
        CREATE TABLE profile_lengths (profile_id INTEGER PRIMARY KEY, stop_count INTEGER NOT NULL);
        """
    )
    db.executemany(
        "INSERT INTO routes VALUES (?,?,?,?,?,?,?)",
        [(name, name, long_name, 2, color, "FFFFFF", "Trenitalia") for name, long_name, color, *_ in LINES],
    )
    used_codes = sorted({code for t in trips for code, _ in t[5]})
    db.executemany(
        "INSERT INTO stops VALUES (?,?,?,?,?)",
        [(stop_id_of(c), None, stations[c][0].upper(), stations[c][1], stations[c][2]) for c in used_codes],
    )

    profiles = {}
    trip_rows = []
    pairs = set()
    patterns_acc = {}  # (linea, direzione) -> {sequenza: [corse, {capolinea: n}, {tracciato: n}]}
    shape_trips = {}  # (linea, direzione) -> {tracciato: corse}
    for trip_id, route, headsign, direction, sid, stops, shape_links in trips:
        start = stops[0][1]
        key = tuple((stop_id_of(c), s - start) for c, s in stops)
        profile_id = profiles.setdefault(key, len(profiles))
        pairs.update((stop_id_of(c), route) for c, _ in stops)
        seq = tuple(stop_id_of(c) for c, _ in stops)
        entry = patterns_acc.setdefault((route, direction), {}).setdefault(seq, [0, {}, {}])
        entry[0] += 1
        entry[1][headsign] = entry[1].get(headsign, 0) + 1
        entry[2][shape_links] = entry[2].get(shape_links, 0) + 1
        counts = shape_trips.setdefault((route, direction), {})
        counts[shape_links] = counts.get(shape_links, 0) + 1
        trip_rows.append((trip_id, route, headsign, direction, sid, profile_id, start))
    db.executemany("INSERT INTO trips VALUES (?,?,?,?,?,?,?)", trip_rows)
    db.executemany(
        "INSERT OR IGNORE INTO profile_stops VALUES (?,?,?,?)",
        ((stop_id, pid, idx, off) for key, pid in profiles.items() for idx, (stop_id, off) in enumerate(key)),
    )
    db.executemany("INSERT INTO stop_routes VALUES (?,?)", sorted(pairs))
    db.executemany("INSERT INTO profile_lengths VALUES (?,?)", ((pid, len(key)) for key, pid in profiles.items()))

    pattern_rows = []
    main_shape = {}
    for (route, direction), seqs in sorted(patterns_acc.items()):
        seq, (count, headsigns, shape_counts) = max(seqs.items(), key=lambda kv: (kv[1][0], kv[0]))
        headsign = max(headsigns.items(), key=lambda kv: (kv[1], kv[0]))[0]
        total = sum(c[0] for c in seqs.values())
        pattern_rows.append((route, direction, headsign, total, ",".join(seq)))
        main_shape[(route, direction)] = max(shape_counts.items(), key=lambda kv: (kv[1], kv[0]))[0]
    db.executemany("INSERT INTO route_patterns VALUES (?,?,?,?,?)", pattern_rows)

    shape_rows = []
    for (route, direction), counts in sorted(shape_trips.items()):
        main = main_shape.get((route, direction))
        total = sum(counts.values())
        variants = sorted(
            (s for s, n in counts.items() if s != main and n >= VARIANT_MIN_TRIPS and n >= VARIANT_MIN_SHARE * total),
            key=lambda s: (-counts[s], s),
        )[:VARIANT_MAX]
        for k, shape in enumerate(([main] if main else []) + variants):
            pts = []
            for a, b in zip(shape, shape[1:]):
                for p in links.get((a, b), []):
                    if not pts or pts[-1] != p:
                        pts.append(p)
            if len(pts) < 2:
                continue
            shape_rows.append((route, direction, f"{route}-{direction}-{k}", counts[shape], 1 if shape == main else 0,
                               encode_polyline(simplify(pts, SHAPE_TOLERANCE_M))))
    db.executemany("INSERT INTO route_shapes VALUES (?,?,?,?,?,?)", shape_rows)

    db.executemany("INSERT INTO calendar_dates VALUES (?,?)", sorted(calendar))
    dates = sorted({d for d, _ in calendar})
    db.executemany(
        "INSERT INTO meta VALUES (?,?)",
        [
            ("schema_version", SCHEMA_VERSION),
            ("feed_start_date", str(dates[0]) if dates else ""),
            ("feed_end_date", str(dates[-1]) if dates else ""),
            ("built_at", datetime.now(timezone.utc).isoformat(timespec="seconds")),
            ("source_id", source_id),
            ("source_published", published),
        ],
    )
    db.execute("CREATE INDEX stops_name ON stops(name COLLATE NOCASE)")
    db.execute("CREATE INDEX trips_profile ON trips(profile_id)")
    db.commit()
    db.execute("VACUUM")
    db.close()

    per_line = {}
    for t in trips:
        per_line[t[1]] = per_line.get(t[1], 0) + 1
    print("Corse per linea:", ", ".join(f"{k} {v}" for k, v in sorted(per_line.items())))
    print(f"Stazioni {len(used_codes)}, profili {len(profiles)}, servizi {len(services)}, "
          f"giorni {len(calendar)}, tracciati {len(shape_rows)}, validita' {dates[0] if dates else '-'}-{dates[-1] if dates else '-'}")
    print(f"Creato {out_path} ({os.path.getsize(out_path) / 1e6:.2f} MB)")


if __name__ == "__main__":
    if len(sys.argv) not in (3, 4):
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2], sys.argv[3] if len(sys.argv) == 4 else "")
