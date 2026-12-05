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
 * Costruisce sul telefono il database delle ferrovie Roma-Lido (Metromare) e Roma-Viterbo dal GTFS
 * ferroviario di Cotral: è la traduzione di tools/build_cotral_db.py (stesso schema e stesse regole).
 * Il file è piccolo (~150 KB, ~25 000 orari): si legge tutto in memoria.
 */
internal class CotralDbBuilder(private val zipFile: File, private val sourceMd5: String) {

    private class Trip(val route: String, val serviceId: String, val direction: Int, val shapeId: String?)
    private class StopTime(val seq: Int, val stopId: String, val arr: Int, val dep: Int)

    fun build(out: File) {
        out.delete()
        File(out.path + "-journal").delete()
        val started = System.nanoTime()
        ZipFile(zipFile).use { zip ->
            fun open(name: String) = CsvReader(zip.getInputStream(zip.getEntry(name) ?: error("$name mancante nello zip")))

            val stops = HashMap<String, Triple<String, Double, Double>>()
            open("stops.txt").use { r ->
                val id = r.require("stop_id"); val name = r.require("stop_name"); val lat = r.require("stop_lat"); val lon = r.require("stop_lon")
                while (r.next()) stops[r.field(id)] = Triple(r.field(name).trim(), r.field(lat).toDouble(), r.field(lon).toDouble())
            }
            val trips = HashMap<String, Trip>()
            open("trips.txt").use { r ->
                val id = r.require("trip_id"); val route = r.require("route_id"); val service = r.require("service_id")
                val dir = r.index("direction_id"); val shape = r.index("shape_id")
                while (r.next()) {
                    val routeId = ROUTES[r.field(route)]?.id ?: continue
                    trips[r.field(id)] = Trip(routeId, r.field(service), if (r.isBlank(dir)) 0 else r.int(dir), r.fieldOrNull(shape))
                }
            }
            val times = HashMap<String, MutableList<StopTime>>()
            open("stop_times.txt").use { r ->
                val trip = r.require("trip_id"); val arr = r.require("arrival_time"); val dep = r.require("departure_time")
                val stop = r.require("stop_id"); val seq = r.require("stop_sequence")
                while (r.next()) {
                    val tripId = r.field(trip)
                    if (tripId !in trips) continue
                    var a = r.seconds(arr); var d = r.seconds(dep)
                    if (a < 0) a = d
                    if (d < 0) d = a
                    if (a < 0) continue
                    times.getOrPut(tripId) { ArrayList(16) } += StopTime(r.int(seq), r.field(stop), a, d)
                }
            }

            // Calendario: giorni della settimana tra le date, più le eccezioni.
            val days = HashMap<String, MutableSet<LocalDate>>()
            open("calendar.txt").use { r ->
                val id = r.require("service_id"); val start = r.require("start_date"); val end = r.require("end_date")
                val wd = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday").map(r::require)
                while (r.next()) {
                    val set = days.getOrPut(r.field(id)) { HashSet() }
                    var d = ymd(r.field(start)); val last = ymd(r.field(end))
                    while (!d.isAfter(last)) {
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
            val usedServices = trips.values.mapTo(HashSet()) { it.serviceId }
            val calendar = usedServices.flatMap { sid -> days[sid].orEmpty().map { d -> d.year * 10000 + d.monthValue * 100 + d.dayOfMonth to "$SERVICE_PREFIX$sid" } }
                .sortedWith(compareBy({ it.first }, { it.second }))

            val shapes = HashMap<String, MutableList<Triple<Int, Double, Double>>>()
            zip.getEntry("shapes.txt")?.let {
                open("shapes.txt").use { r ->
                    val id = r.require("shape_id"); val seq = r.require("shape_pt_sequence")
                    val lat = r.require("shape_pt_lat"); val lon = r.require("shape_pt_lon")
                    while (r.next()) shapes.getOrPut(r.field(id)) { ArrayList() } += Triple(r.int(seq), r.field(lat).toDouble(), r.field(lon).toDouble())
                }
            }

            val db = SQLiteDatabase.openOrCreateDatabase(out, null)
            try {
                db.rawQuery("PRAGMA journal_mode = OFF", null).close()
                db.execSQL("PRAGMA synchronous = OFF")
                SCHEMA.forEach(db::execSQL)
                db.beginTransaction()
                try {
                    write(db, stops, trips, times, calendar, shapes)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                db.execSQL("VACUUM")
            } finally {
                db.close()
            }
        }
        Log.i(TAG, "Database delle ferrovie Cotral costruito in ${(System.nanoTime() - started) / 1_000_000} ms")
    }

    private fun write(
        db: SQLiteDatabase,
        stops: Map<String, Triple<String, Double, Double>>,
        trips: Map<String, Trip>,
        times: Map<String, MutableList<StopTime>>,
        calendar: List<Pair<Int, String>>,
        shapes: Map<String, MutableList<Triple<Int, Double, Double>>>,
    ) {
        val routeSt = db.compileStatement("INSERT INTO routes VALUES (?,?,?,?,?,?,?)")
        val usedRoutes = trips.filterKeys { it in times }.values.mapTo(HashSet()) { it.route }
        for (r in ROUTES.values) if (r.id in usedRoutes) {
            routeSt.bindAll(r.id, r.id, r.longName, 2L, r.color, "FFFFFF", "Cotral"); routeSt.executeInsert()
        }
        val profiles = LinkedHashMap<List<Pair<String, Int>>, Int>()
        val usedStops = sortedSetOf<String>()
        val pairs = sortedSetOf<String>() // "fermata\tlinea"
        // (linea, direzione) -> (sequenza -> [corse, tracciati])
        val keyOrder = compareBy<Pair<String, Int>>({ it.first }, { it.second })
        val patterns = sortedMapOf<Pair<String, Int>, HashMap<List<String>, Pair<IntArray, HashMap<String, Int>>>>(keyOrder)
        val shapeTrips = sortedMapOf<Pair<String, Int>, HashMap<String, Int>>(keyOrder)
        val tripSt = db.compileStatement("INSERT INTO trips VALUES (?,?,?,?,?,?,?)")
        for (tripId in times.keys.sorted()) {
            val rows = times.getValue(tripId).sortedBy { it.seq }
            val info = trips.getValue(tripId)
            val start = rows[0].arr
            val secs = rows.mapIndexed { i, r -> if (i < rows.size - 1) r.dep else r.arr }
            val key = rows.mapIndexed { i, r -> r.stopId to secs[i] - start }
            val profileId = profiles.getOrPut(key) { profiles.size }
            val seq = rows.map { it.stopId }
            usedStops += seq
            seq.forEach { pairs += "$it\t${info.route}" }
            val headsign = stops[seq.last()]?.first
            val pk = info.route to info.direction
            val entry = patterns.getOrPut(pk) { HashMap() }.getOrPut(seq) { IntArray(1) to HashMap() }
            entry.first[0]++
            info.shapeId?.let { s ->
                entry.second.merge(s, 1, Int::plus)
                shapeTrips.getOrPut(pk) { HashMap() }.merge(s, 1, Int::plus)
            }
            tripSt.bindAll(info.route + tripId, info.route, headsign, info.direction.toLong(), SERVICE_PREFIX + info.serviceId, profileId.toLong(), start.toLong())
            tripSt.executeInsert()
        }
        val stopSt = db.compileStatement("INSERT INTO stops VALUES (?,?,?,?,?)")
        val pairSt = db.compileStatement("INSERT INTO stop_routes VALUES (?,?)")
        for (s in usedStops) {
            val (name, lat, lon) = stops[s] ?: continue
            stopSt.bindAll(s, null, name, lat, lon); stopSt.executeInsert()
        }
        for (p in pairs) { pairSt.bindAll(p.substringBefore('\t'), p.substringAfter('\t')); pairSt.executeInsert() }
        val profileSt = db.compileStatement("INSERT OR IGNORE INTO profile_stops VALUES (?,?,?,?)")
        val lengthSt = db.compileStatement("INSERT INTO profile_lengths VALUES (?,?)")
        for ((key, pid) in profiles) {
            key.forEachIndexed { idx, (stopId, off) -> profileSt.bindAll(stopId, pid.toLong(), idx.toLong(), off.toLong()); profileSt.executeInsert() }
            lengthSt.bindAll(pid.toLong(), key.size.toLong()); lengthSt.executeInsert()
        }

        val patternSt = db.compileStatement("INSERT INTO route_patterns VALUES (?,?,?,?,?)")
        val mainShape = HashMap<Pair<String, Int>, String>()
        for ((pk, seqs) in patterns) {
            val (route, direction) = pk
            val (seq, acc) = seqs.entries.maxWith(compareBy<Map.Entry<List<String>, Pair<IntArray, HashMap<String, Int>>>> { it.value.first[0] }
                .thenComparator { a, b -> compareLists(a.key, b.key) }).toPair()
            val total = seqs.values.sumOf { it.first[0] }
            patternSt.bindAll(route, direction.toLong(), stops[seq.last()]?.first, total.toLong(), seq.joinToString(","))
            patternSt.executeInsert()
            acc.second.entries.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })?.let { mainShape[pk] = it.key }
        }
        val shapeSt = db.compileStatement("INSERT INTO route_shapes VALUES (?,?,?,?,?,?)")
        for ((pk, counts) in shapeTrips) {
            val (route, direction) = pk
            val main = mainShape[pk]
            val total = counts.values.sum()
            val variants = counts.entries
                .filter { (s, c) -> s != main && c >= VARIANT_MIN_TRIPS && c >= VARIANT_MIN_SHARE * total }
                .sortedWith(compareBy<Map.Entry<String, Int>> { -it.value }.thenBy { it.key })
                .take(VARIANT_MAX).map { it.key }
            for (shape in listOfNotNull(main) + variants) {
                val pts = shapes[shape].orEmpty().sortedBy { it.first }
                if (pts.size < 2) continue
                val la = DoubleArray(pts.size) { pts[it].second }
                val lo = DoubleArray(pts.size) { pts[it].third }
                shapeSt.bindAll(route, direction.toLong(), shape, counts.getValue(shape).toLong(), if (shape == main) 1L else 0L,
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
        private class Line(val id: String, val longName: String, val color: String)

        /** Linee nel feed di Cotral → id, nome e colore nell'app (come ROUTES in tools/build_cotral_db.py). */
        private val ROUTES = linkedMapOf(
            "ROMALIDO" to Line("RL", "Roma - Lido (Metromare)", "00AEEF"),
            "RVURB" to Line("RV", "Roma - Viterbo (Flaminio - Montebello)", "F39200"),
            "RVEXT" to Line("RVX", "Roma - Viterbo extraurbana (Catalano - Viterbo)", "C77700"),
        )
        private const val SERVICE_PREFIX = "CO"
        private const val VARIANT_MIN_SHARE = 0.02
        private const val VARIANT_MIN_TRIPS = 2
        private const val VARIANT_MAX = 5

        private fun ymd(s: String): LocalDate {
            val t = s.trim()
            return LocalDate.of(t.substring(0, 4).toInt(), t.substring(4, 6).toInt(), t.substring(6, 8).toInt())
        }

        /** Confronto tra sequenze come le tuple di Python. */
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
