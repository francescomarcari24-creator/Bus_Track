package com.example.bustrack.gtfs.update

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import android.util.Log
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.zip.ZipFile

/**
 * Costruisce sul telefono il database delle linee Cotral (bus extraurbani) che partono o arrivano a
 * Roma, dal GTFS dei bus di Cotral: è la traduzione di tools/build_cotral_bus_db.py (stesse regole,
 * stesso risultato). Il file è grande (~190 MB di orari, 4 milioni di righe): gli orari si leggono una
 * corsa alla volta (le righe di ogni corsa sono consecutive) e di ogni corsa tenuta si conserva solo
 * il profilo orario.
 *
 * [romeCells]: celle (vedi [cellOf]) con fermate di Roma Mobilità, cioè "Roma".
 */
internal class CotralBusDbBuilder(
    private val zipFile: File,
    private val sourceMd5: String,
    private val romeCells: Set<Long>,
) {
    var onProgress: (String) -> Unit = {}

    private class Trip(val line: String, val direction: Int, val longName: String, val serviceId: String, val shapeId: String)
    private class Kept(val trip: Trip, val tripId: String, val profileId: Int, val start: Int, val lastStop: String)

    fun build(out: File) {
        out.delete()
        File(out.path + "-journal").delete()
        val started = System.nanoTime()
        ZipFile(zipFile).use { zip ->
            fun open(name: String) = CsvReader(zip.getInputStream(zip.getEntry(name) ?: error("$name mancante nello zip")))

            val stops = HashMap<String, Triple<String, Double, Double>>(16_384)
            open("stops.txt").use { r ->
                val id = r.require("stop_id"); val name = r.require("stop_name"); val lat = r.require("stop_lat"); val lon = r.require("stop_lon")
                while (r.next()) stops[r.field(id)] = Triple(stopName(r.field(name)), r.field(lat).trim().toDouble(), r.field(lon).trim().toDouble())
            }
            val routes = HashMap<String, Pair<String, String>>()
            open("routes.txt").use { r ->
                val id = r.require("route_id"); val short = r.require("route_short_name"); val long = r.require("route_long_name")
                while (r.next()) routes[r.field(id)] = r.field(short).trim() to stripCode(r.field(long))
            }
            val trips = HashMap<String, Trip>(200_000)
            open("trips.txt").use { r ->
                val id = r.require("trip_id"); val route = r.require("route_id"); val service = r.require("service_id")
                val dir = r.index("direction_id"); val shape = r.index("shape_id")
                while (r.next()) {
                    val (code, longName) = routes[r.field(route)] ?: continue
                    val (line, direction) = lineOf(code, r.field(dir).trim())
                    trips[r.field(id)] = Trip(line, direction, longName, r.field(service), r.field(shape).trim())
                }
            }
            onProgress("lette ${trips.size} corse")

            fun inRome(stopId: String): Boolean {
                val (_, la, lo) = stops[stopId] ?: return false
                return cellOf(la, lo) in romeCells
            }

            // Orari: una corsa alla volta; si tengono quelle con un capolinea a Roma.
            val profiles = LinkedHashMap<List<Pair<String, Int>>, Int>()
            val kept = ArrayList<Kept>(60_000)
            open("stop_times.txt").use { r ->
                val tripCol = r.require("trip_id"); val arrCol = r.require("arrival_time"); val depCol = r.require("departure_time")
                val stopCol = r.require("stop_id"); val seqCol = r.require("stop_sequence")
                var cur: String? = null
                val seqs = ArrayList<Int>(64); val ids = ArrayList<String>(64); val arrs = ArrayList<Int>(64); val deps = ArrayList<Int>(64)
                var rowsRead = 0L
                fun flush() {
                    val t = cur ?: return
                    val info = trips[t] ?: return
                    if (ids.isEmpty()) return
                    val order = ids.indices.sortedBy { seqs[it] }
                    val first = ids[order.first()]; val last = ids[order.last()]
                    if (!inRome(first) && !inRome(last)) return
                    val n = order.size
                    val times = order.mapIndexed { i, k -> if (i < n - 1) deps[k] else arrs[k] }
                    val start = times[0]
                    val key = order.mapIndexed { i, k -> (PREFIX + ids[k]) to times[i] - start }
                    val pid = profiles.getOrPut(key) { profiles.size }
                    kept += Kept(info, t, pid, start, last)
                }
                while (r.next()) {
                    rowsRead++
                    val t = r.field(tripCol)
                    if (t != cur) {
                        flush()
                        cur = t
                        seqs.clear(); ids.clear(); arrs.clear(); deps.clear()
                    }
                    var a = r.seconds(arrCol)
                    var d = r.seconds(depCol)
                    if (a < 0) a = d
                    if (d < 0) d = a
                    if (a < 0) continue
                    seqs += r.int(seqCol); ids += r.field(stopCol).trim(); arrs += a; deps += d
                    if (rowsRead % 1_000_000L == 0L) onProgress("orari: ${rowsRead / 1_000_000} milioni di righe")
                }
                flush()
            }
            onProgress("tenute ${kept.size} corse, ${profiles.size} profili")

            val days = HashMap<String, MutableSet<LocalDate>>()
            open("calendar.txt").use { r ->
                val id = r.require("service_id"); val start = r.require("start_date"); val end = r.require("end_date")
                val wd = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday").map(r::require)
                while (r.next()) {
                    val set = days.getOrPut(r.field(id)) { HashSet() }
                    var d = ymd(r.field(start)); val lastDay = ymd(r.field(end))
                    while (!d.isAfter(lastDay)) {
                        if (r.field(wd[d.dayOfWeek.value - 1]).trim() == "1") set += d
                        d = d.plusDays(1)
                    }
                }
            }
            zip.getEntry("calendar_dates.txt")?.let {
                open("calendar_dates.txt").use { r ->
                    val id = r.require("service_id"); val date = r.require("date"); val type = r.require("exception_type")
                    while (r.next()) {
                        val set = days.getOrPut(r.field(id)) { HashSet() }
                        val d = ymd(r.field(date))
                        if (r.field(type).trim() == "1") set += d else set -= d
                    }
                }
            }
            val usedServices = kept.mapTo(HashSet()) { it.trip.serviceId }
            val calendar = usedServices.flatMap { sid -> days[sid].orEmpty().map { d -> d.year * 10000 + d.monthValue * 100 + d.dayOfMonth to "$PREFIX$sid" } }
                .sortedWith(compareBy({ it.first }, { it.second }))

            val db = SQLiteDatabase.openOrCreateDatabase(out, null)
            try {
                db.rawQuery("PRAGMA journal_mode = OFF", null).close()
                db.execSQL("PRAGMA synchronous = OFF")
                SCHEMA.forEach(db::execSQL)
                db.beginTransaction()
                try {
                    write(db, zip, stops, kept, profiles, calendar)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                db.execSQL("VACUUM")
            } finally {
                db.close()
            }
        }
        Log.i(TAG, "Database dei bus Cotral costruito in ${(System.nanoTime() - started) / 1_000_000} ms")
    }

    private fun write(
        db: SQLiteDatabase,
        zip: ZipFile,
        stops: Map<String, Triple<String, Double, Double>>,
        kept: List<Kept>,
        profiles: Map<List<Pair<String, Int>>, Int>,
        calendar: List<Pair<Int, String>>,
    ) {
        val keyOrder = compareBy<Pair<String, Int>>({ it.first }, { it.second })
        val profileList = arrayOfNulls<List<Pair<String, Int>>>(profiles.size).also { a -> profiles.forEach { (k, v) -> a[v] = k } }
        val usedStops = sortedSetOf<String>()
        val pairs = sortedSetOf<String>() // "fermata\tlinea"
        // (linea, direzione) -> (profilo -> corse): le sequenze di fermate si ricavano dai profili.
        val profileCounts = HashMap<Pair<String, Int>, HashMap<Int, Int>>()
        val shapeTrips = sortedMapOf<Pair<String, Int>, HashMap<String, Int>>(keyOrder)
        // (linea, direzione) -> (profilo -> (tracciato -> corse))
        val profileShapes = HashMap<Pair<String, Int>, HashMap<Int, HashMap<String, Int>>>()
        val names = sortedMapOf<String, HashMap<Pair<Int, String>, Int>>()
        val headsigns = HashMap<Pair<String, Int>, HashMap<String, Int>>()

        val tripSt = db.compileStatement("INSERT INTO trips VALUES (?,?,?,?,?,?,?)")
        for (k in kept) {
            val t = k.trip
            val route = PREFIX + t.line
            val pk = route to t.direction
            val key = profileList[k.profileId]!!
            for ((sid, _) in key) { usedStops += sid; pairs += "$sid\t$route" }
            names.getOrPut(t.line) { HashMap() }.merge(t.direction to t.longName, 1, Int::plus)
            profileCounts.getOrPut(pk) { HashMap() }.merge(k.profileId, 1, Int::plus)
            if (t.shapeId.isNotEmpty()) {
                profileShapes.getOrPut(pk) { HashMap() }.getOrPut(k.profileId) { HashMap() }.merge(t.shapeId, 1, Int::plus)
                shapeTrips.getOrPut(pk) { HashMap() }.merge(t.shapeId, 1, Int::plus)
            }
            val i = t.longName.lastIndexOf(" - ")
            val headsign = if (i >= 0) t.longName.substring(i + 3).trim() else stops[k.lastStop]?.first
            headsigns.getOrPut(pk) { HashMap() }.merge(headsign.orEmpty(), 1, Int::plus)
            tripSt.bindAll(PREFIX + k.tripId, route, headsign, t.direction.toLong(), PREFIX + t.serviceId, k.profileId.toLong(), k.start.toLong())
            tripSt.executeInsert()
        }

        val routeSt = db.compileStatement("INSERT INTO routes VALUES (?,?,?,?,?,?,?)")
        for ((line, acc) in names) {
            val best = acc.entries.maxWith(
                compareBy<Map.Entry<Pair<Int, String>, Int>> { if (it.key.first == 0) 1 else 0 }.thenBy { it.value }.thenBy { it.key.second }
            ).key.second
            routeSt.bindAll(PREFIX + line, line, best, 3L, COLOR, "FFFFFF", "Cotral"); routeSt.executeInsert()
        }
        val stopSt = db.compileStatement("INSERT INTO stops VALUES (?,?,?,?,?)")
        for (s in usedStops) {
            val code = s.removePrefix(PREFIX)
            val (name, lat, lon) = stops[code] ?: continue
            stopSt.bindAll(s, code, name, lat, lon); stopSt.executeInsert()
        }
        val profileSt = db.compileStatement("INSERT OR IGNORE INTO profile_stops VALUES (?,?,?,?)")
        val lengthSt = db.compileStatement("INSERT INTO profile_lengths VALUES (?,?)")
        profileList.forEachIndexed { pid, key ->
            key!!.forEachIndexed { idx, (sid, off) -> profileSt.bindAll(sid, pid.toLong(), idx.toLong(), off.toLong()); profileSt.executeInsert() }
            lengthSt.bindAll(pid.toLong(), key.size.toLong()); lengthSt.executeInsert()
        }
        val pairSt = db.compileStatement("INSERT INTO stop_routes VALUES (?,?)")
        for (p in pairs) { pairSt.bindAll(p.substringBefore('\t'), p.substringAfter('\t')); pairSt.executeInsert() }

        // Percorso più frequente di ogni (linea, direzione): sequenze di fermate dai profili.
        val patternSt = db.compileStatement("INSERT INTO route_patterns VALUES (?,?,?,?,?)")
        val mainShape = HashMap<Pair<String, Int>, String>()
        for (pk in profileCounts.keys.sortedWith(keyOrder)) {
            val seqCount = HashMap<List<String>, Int>()
            val seqShapes = HashMap<List<String>, HashMap<String, Int>>()
            for ((pid, n) in profileCounts.getValue(pk)) {
                val seq = profileList[pid]!!.map { it.first }
                seqCount.merge(seq, n, Int::plus)
                profileShapes[pk]?.get(pid)?.forEach { (s, c) -> seqShapes.getOrPut(seq) { HashMap() }.merge(s, c, Int::plus) }
            }
            val seq = seqCount.entries.maxWith(compareBy<Map.Entry<List<String>, Int>> { it.value }.thenComparator { a, b -> compareLists(a.key, b.key) }).key
            val total = seqCount.values.sum()
            val headsign = headsigns.getValue(pk).entries.maxWith(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).key
            patternSt.bindAll(pk.first, pk.second.toLong(), headsign, total.toLong(), seq.joinToString(","))
            patternSt.executeInsert()
            seqShapes[seq]?.entries?.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })?.let { mainShape[pk] = it.key }
        }

        // Tracciati: il principale più le varianti frequenti; da shapes.txt si leggono solo quelli.
        val chosen = LinkedHashMap<Pair<String, Int>, List<String>>()
        for ((pk, counts) in shapeTrips) {
            val main = mainShape[pk]
            val total = counts.values.sum()
            val variants = counts.entries
                .filter { (s, c) -> s != main && c >= VARIANT_MIN_TRIPS && c >= VARIANT_MIN_SHARE * total }
                .sortedWith(compareBy<Map.Entry<String, Int>> { -it.value }.thenBy { it.key })
                .take(VARIANT_MAX).map { it.key }
            chosen[pk] = listOfNotNull(main) + variants
        }
        val needed = chosen.values.flatten().toHashSet()
        val points = HashMap<String, MutableList<Triple<Int, Double, Double>>>()
        zip.getEntry("shapes.txt")?.let { entry ->
            CsvReader(zip.getInputStream(entry)).use { r ->
                val id = r.require("shape_id"); val seq = r.require("shape_pt_sequence")
                val lat = r.require("shape_pt_lat"); val lon = r.require("shape_pt_lon")
                while (r.next()) {
                    val s = r.field(id)
                    if (s !in needed) continue
                    points.getOrPut(s) { ArrayList() } += Triple(r.int(seq), r.field(lat).trim().toDouble(), r.field(lon).trim().toDouble())
                }
            }
        }
        val shapeSt = db.compileStatement("INSERT INTO route_shapes VALUES (?,?,?,?,?,?)")
        for ((pk, list) in chosen) {
            val counts = shapeTrips.getValue(pk)
            for (shape in list) {
                val pts = points[shape].orEmpty().sortedBy { it.first }
                if (pts.size < 2) continue
                val la = DoubleArray(pts.size) { pts[it].second }
                val lo = DoubleArray(pts.size) { pts[it].third }
                shapeSt.bindAll(pk.first, pk.second.toLong(), shape, counts.getValue(shape).toLong(), if (shape == mainShape[pk]) 1L else 0L,
                    ShapeTools.encode(la, lo, ShapeTools.simplify(la, lo)))
                shapeSt.executeInsert()
            }
        }

        val calSt = db.compileStatement("INSERT OR IGNORE INTO calendar_dates VALUES (?,?)")
        for ((d, sid) in calendar) { calSt.bindAll(d.toLong(), sid); calSt.executeInsert() }
        val metaSt = db.compileStatement("INSERT INTO meta VALUES (?,?)")
        listOf(
            "schema_version" to GtfsDbBuilder.SCHEMA_VERSION.toString(),
            "feed_start_date" to (calendar.minOfOrNull { it.first }?.toString() ?: ""),
            "feed_end_date" to (calendar.maxOfOrNull { it.first }?.toString() ?: ""),
            "built_at" to Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(),
            "source_id" to sourceMd5,
            "built_on" to "device",
        ).forEach { (k, v) -> metaSt.bindAll(k, v); metaSt.executeInsert() }
    }

    private fun SQLiteStatement.bindAll(vararg values: Any?) {
        clearBindings()
        values.forEachIndexed { i, v ->
            when (v) {
                null -> bindNull(i + 1)
                is String -> bindString(i + 1, v)
                is Long -> bindLong(i + 1, v)
                is Int -> bindLong(i + 1, v.toLong())
                is Double -> bindDouble(i + 1, v)
                else -> bindString(i + 1, v.toString())
            }
        }
    }

    companion object {
        private const val TAG = "BusTrack"
        /** Prefisso degli id (linee, fermate, corse, servizi): vedi [com.example.bustrack.gtfs.isCotralBusStopId]. */
        const val PREFIX = "CB"
        private const val COLOR = "003C71"
        private const val CELL_LAT = 0.0045
        private const val CELL_LON = 0.006
        private const val VARIANT_MIN_SHARE = 0.02
        private const val VARIANT_MIN_TRIPS = 2
        private const val VARIANT_MAX = 5

        /** Cella di ~500 m (come rome_cells in tools/build_cotral_bus_db.py: troncamento verso zero). */
        fun cellOf(lat: Double, lon: Double): Long =
            ((lat / CELL_LAT).toInt().toLong() shl 32) or ((lon / CELL_LON).toInt().toLong() and 0xFFFFFFFFL)

        internal fun stripCode(name: String): String {
            val i = name.lastIndexOf(" # ")
            return (if (i >= 0) name.substring(0, i) else name).trim()
        }

        /** Maiuscola solo dopo un carattere che non è una lettera (come title() dello script). */
        internal fun title(s: String): String {
            val sb = StringBuilder(s.length)
            var prevLetter = false
            for (ch in s) {
                sb.append(if (prevLetter) ch.lowercaseChar() else ch.uppercaseChar())
                prevLetter = ch.isLetter()
            }
            return sb.toString()
        }

        private fun squeeze(s: String) = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

        /** "ROMA | Anagnina (Metro A) # f3583" → "Roma, Anagnina (Metro A)". */
        internal fun stopName(raw: String): String {
            val name = stripCode(raw)
            val bar = name.indexOf('|')
            if (bar >= 0) {
                val loc = title(squeeze(name.substring(0, bar)))
                val rest = squeeze(name.substring(bar + 1))
                return if (rest.isNotEmpty()) "$loc, $rest" else loc
            }
            val n = squeeze(name)
            return if (n.uppercase() == n) title(n) else n
        }

        /** ("PI5A", "0") → ("PI5", 0): A/D finale = direzione; altri codici restano interi. */
        internal fun lineOf(code: String, directionId: String): Pair<String, Int> =
            if (code.length > 1 && (code.last() == 'A' || code.last() == 'D')) code.dropLast(1) to (if (code.last() == 'A') 0 else 1)
            else code to (directionId.toIntOrNull() ?: 0)

        private fun ymd(s: String): LocalDate {
            val t = s.trim()
            return LocalDate.of(t.substring(0, 4).toInt(), t.substring(4, 6).toInt(), t.substring(6, 8).toInt())
        }

        private fun compareLists(a: List<String>, b: List<String>): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val c = a[i].compareTo(b[i])
                if (c != 0) return c
            }
            return a.size.compareTo(b.size)
        }

        private val SCHEMA = listOf(
            "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID",
            """CREATE TABLE routes (route_id TEXT PRIMARY KEY, short_name TEXT, long_name TEXT,
                route_type INTEGER NOT NULL, color TEXT, text_color TEXT, agency_name TEXT) WITHOUT ROWID""",
            """CREATE TABLE stops (stop_id TEXT PRIMARY KEY, code TEXT, name TEXT NOT NULL,
                lat REAL NOT NULL, lon REAL NOT NULL) WITHOUT ROWID""",
            """CREATE TABLE trips (trip_id TEXT PRIMARY KEY, route_id TEXT NOT NULL, headsign TEXT,
                direction_id INTEGER, service_id TEXT NOT NULL, profile_id INTEGER, start_sec INTEGER) WITHOUT ROWID""",
            """CREATE TABLE profile_stops (stop_id TEXT NOT NULL, profile_id INTEGER NOT NULL, idx INTEGER NOT NULL,
                offset_sec INTEGER NOT NULL, PRIMARY KEY (stop_id, profile_id, idx)) WITHOUT ROWID""",
            """CREATE TABLE route_patterns (route_id TEXT NOT NULL, direction_id INTEGER NOT NULL, headsign TEXT,
                trip_count INTEGER NOT NULL, stop_ids TEXT NOT NULL, PRIMARY KEY (route_id, direction_id)) WITHOUT ROWID""",
            """CREATE TABLE route_shapes (route_id TEXT NOT NULL, direction_id INTEGER NOT NULL, shape_id TEXT NOT NULL,
                trip_count INTEGER NOT NULL, is_main INTEGER NOT NULL, polyline TEXT NOT NULL,
                PRIMARY KEY (route_id, direction_id, shape_id)) WITHOUT ROWID""",
            """CREATE TABLE calendar_dates (date INTEGER NOT NULL, service_id TEXT NOT NULL,
                PRIMARY KEY (date, service_id)) WITHOUT ROWID""",
            """CREATE TABLE stop_routes (stop_id TEXT NOT NULL, route_id TEXT NOT NULL,
                PRIMARY KEY (stop_id, route_id)) WITHOUT ROWID""",
            "CREATE TABLE profile_lengths (profile_id INTEGER PRIMARY KEY, stop_count INTEGER NOT NULL)",
        )
    }
}
