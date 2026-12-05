package com.example.bustrack.gtfs.update

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import android.util.Log
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.cos

/**
 * Costruisce sul telefono il database dei treni regionali FL dal NeTEx ufficiale Trenitalia (file
 * `IT-IT-TRENITALIA_L1.xml.gz` del Punto di Accesso Nazionale): è la traduzione di
 * tools/build_trains_db.py, con le stesse regole e lo stesso risultato (stesso schema di gtfs.db).
 * Il file XML (~480 MB scompattato) si legge in streaming senza tenerlo in memoria.
 */
internal class TrainsDbBuilder(private val netexGz: File, private val sourceId: String) {

    var onProgress: (String) -> Unit = {}

    private class Line(
        val name: String, val longName: String, val color: String,
        val inner: String, val outer: String, val pairs: List<Pair<String, String>>,
    )

    private class Pattern(val category: String, val codes: Array<String>)

    private class Journey(val number: String, val dayType: String, val pattern: String, val arr: IntArray, val dep: IntArray)

    private class TripRow(
        val tripId: String, val route: String, val headsign: String, val direction: Int, val serviceId: String,
        val stops: List<Pair<String, Int>>, val shapeKey: List<String>,
    )

    // --- dati letti dal NeTEx
    private val stations = HashMap<String, Triple<String, Double, Double>>()
    private val lines = HashMap<String, String>()
    private val links = HashMap<Pair<String, String>, List<Pair<Double, Double>>>()
    private val patterns = HashMap<String, Pattern>()
    private val journeys = ArrayList<Journey>()
    private val periods = HashMap<String, Pair<LocalDate, String>>()
    private var published = ""
    /** Le stesse stringhe (codici, riferimenti) ripetute migliaia di volte: una copia sola. */
    private val pool = HashMap<String, String>()
    private fun intern(s: String) = pool.getOrPut(s) { s }

    fun build(out: File) {
        val started = System.nanoTime()
        onProgress("lettura del NeTEx")
        GZIPInputStream(netexGz.inputStream().buffered(1 shl 16), 1 shl 16).use(::read)
        Log.i(TAG, "NeTEx: ${stations.size} stazioni, ${journeys.size} corse regionali in ${(System.nanoTime() - started) / 1_000_000_000} s")
        onProgress("linee")
        val trips = assign()
        pool.clear()
        out.delete()
        File(out.path + "-journal").delete()
        val db = SQLiteDatabase.openOrCreateDatabase(out, null)
        try {
            db.rawQuery("PRAGMA journal_mode = OFF", null).close()
            db.execSQL("PRAGMA synchronous = OFF")
            write(db, trips)
            db.execSQL("CREATE INDEX stops_name ON stops(name COLLATE NOCASE)")
            db.execSQL("CREATE INDEX trips_profile ON trips(profile_id)")
            db.execSQL("VACUUM")
        } finally {
            db.close()
        }
        Log.i(TAG, "Database dei treni costruito in ${(System.nanoTime() - started) / 1_000_000_000} s (${trips.size} corse)")
    }

    // ------------------------------------------------------------------ lettura

    private fun read(input: InputStream) {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(input, "UTF-8")
        val stack = ArrayList<String>(16)
        val text = StringBuilder()
        // Elemento in lettura
        var spCode: String? = null; var spName: String? = null; var spLat = Double.NaN; var spLon = Double.NaN
        var lineId = ""; var lineShort = ""
        var linkFrom: String? = null; var linkTo: String? = null; var linkPos: String? = null
        var patId = ""; var patLine = ""; val patCodes = ArrayList<String>(32)
        var sjName = ""; var sjDay = ""; var sjPat = ""; val arr = ArrayList<Int>(32); val dep = ArrayList<Int>(32)
        var ptArr: String? = null; var ptArrOff = 0; var ptDep: String? = null; var ptDepOff = 0
        var opId = ""; var opFrom = ""; var opBits = ""
        var events = 0L
        fun local(n: String) = n.substring(n.indexOf(':') + 1)
        fun parent(k: Int = 1) = if (stack.size > k) stack[stack.size - 1 - k] else ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val name = local(p.name)
                    stack += name
                    text.setLength(0)
                    when (name) {
                        "StopPlace" -> { spCode = null; spName = null; spLat = Double.NaN; spLon = Double.NaN }
                        "Line" -> { lineId = p.getAttributeValue(null, "id").orEmpty(); lineShort = "" }
                        "ServiceLink" -> { linkFrom = null; linkTo = null; linkPos = null }
                        "FromPointRef" -> if (parent() == "ServiceLink") linkFrom = codeOf(p.getAttributeValue(null, "ref"))
                        "ToPointRef" -> if (parent() == "ServiceLink") linkTo = codeOf(p.getAttributeValue(null, "ref"))
                        "ServiceJourneyPattern" -> { patId = p.getAttributeValue(null, "id").orEmpty(); patLine = ""; patCodes.clear() }
                        "LineRef" -> if (parent() == "RouteView") patLine = lines[p.getAttributeValue(null, "ref")].orEmpty()
                        "ScheduledStopPointRef" -> if (parent() == "StopPointInJourneyPattern") {
                            patCodes += intern(codeOf(p.getAttributeValue(null, "ref")))
                        }
                        "ServiceJourney" -> { sjName = ""; sjDay = ""; sjPat = ""; arr.clear(); dep.clear() }
                        "DayTypeRef" -> if (parent() == "dayTypes" && parent(2) == "ServiceJourney" && sjDay.isEmpty()) {
                            sjDay = intern(p.getAttributeValue(null, "ref").orEmpty())
                        }
                        "ServiceJourneyPatternRef" -> if (parent() == "ServiceJourney") sjPat = p.getAttributeValue(null, "ref").orEmpty()
                        "TimetabledPassingTime" -> { ptArr = null; ptArrOff = 0; ptDep = null; ptDepOff = 0 }
                        "UicOperatingPeriod" -> { opId = p.getAttributeValue(null, "id").orEmpty(); opFrom = ""; opBits = "" }
                    }
                }
                XmlPullParser.TEXT -> text.append(p.text)
                XmlPullParser.END_TAG -> {
                    val name = stack.removeAt(stack.size - 1)
                    val par = parent(0)
                    val t = text.toString().trim()
                    when (name) {
                        "Name" -> when (par) {
                            "StopPlace" -> if (spName == null) spName = t
                            "ServiceJourney" -> sjName = t
                        }
                        "PrivateCode" -> if (par == "StopPlace") spCode = t
                        "Latitude" -> if (par == "Location" && parent(1) == "Centroid" && parent(2) == "StopPlace" && spLat.isNaN()) spLat = t.toDouble()
                        "Longitude" -> if (par == "Location" && parent(1) == "Centroid" && parent(2) == "StopPlace" && spLon.isNaN()) spLon = t.toDouble()
                        "StopPlace" -> spCode?.let { c -> stations[c] = Triple(spName.orEmpty(), spLat, spLon) }
                        "ShortName" -> if (par == "Line") lineShort = t
                        "Line" -> lines[lineId] = lineShort
                        "posList" -> if (linkPos == null) linkPos = t
                        "ServiceLink" -> {
                            val pair = (linkFrom ?: "") to (linkTo ?: "")
                            if (pair !in links) {
                                val v = linkPos.orEmpty().split(' ', '\n', '\t', '\r').filter { it.isNotEmpty() }
                                links[pair] = (0 until v.size - 1 step 2).map { v[it].toDouble() to v[it + 1].toDouble() }
                            }
                        }
                        "ServiceJourneyPattern" -> patterns[patId] = Pattern(intern(patLine), patCodes.toTypedArray())
                        "ArrivalTime" -> if (par == "TimetabledPassingTime") ptArr = t
                        "ArrivalDayOffset" -> if (par == "TimetabledPassingTime") ptArrOff = t.toIntOrNull() ?: 0
                        "DepartureTime" -> if (par == "TimetabledPassingTime") ptDep = t
                        "DepartureDayOffset" -> if (par == "TimetabledPassingTime") ptDepOff = t.toIntOrNull() ?: 0
                        "TimetabledPassingTime" -> {
                            arr += ptArr?.takeIf { it.isNotEmpty() }?.let { seconds(it, ptArrOff) } ?: NONE
                            dep += ptDep?.takeIf { it.isNotEmpty() }?.let { seconds(it, ptDepOff) } ?: NONE
                        }
                        "ServiceJourney" -> {
                            // Si tengono solo i treni delle categorie considerate (il resto non serve).
                            if (patterns[sjPat]?.category in CATEGORIES) {
                                journeys += Journey(sjName, sjDay, intern(sjPat), arr.toIntArray(), dep.toIntArray())
                            }
                        }
                        "FromDate" -> if (par == "UicOperatingPeriod") opFrom = t
                        "ValidDayBits" -> if (par == "UicOperatingPeriod") opBits = t
                        "UicOperatingPeriod" -> periods[opId.replace(":UicOperatingPeriod:", ":DayType:")] =
                            LocalDate.parse(opFrom.take(10)) to opBits
                        "PublicationTimestamp" -> published = t
                    }
                    text.setLength(0)
                }
            }
            if (++events % 5_000_000L == 0L) onProgress("lettura: ${events / 1_000_000} milioni di elementi")
            ev = p.next()
        }
    }

    // ------------------------------------------------------------------ assegnazione alle linee

    private fun assign(): List<TripRow> {
        // Stazioni di ogni linea: quelle delle corse tra le sue coppie di capolinea.
        val lineSets = LINES.associate { it.name to HashSet<String>() }
        for (j in journeys) {
            val pat = patterns[j.pattern] ?: continue
            if (pat.category !in CATEGORIES || pat.codes.size < 2) continue
            val a = pat.codes.first(); val b = pat.codes.last()
            for (line in LINES) {
                if (line.pairs.any { (x, y) -> (x == a && y == b) || (x == b && y == a) }) lineSets.getValue(line.name).addAll(pat.codes)
            }
        }

        val services = HashMap<Pair<LocalDate, String>, String>()
        val usedNumbers = HashMap<String, Int>()
        val trips = ArrayList<TripRow>()
        val sorted = journeys.sortedWith(compareBy<Journey> { it.number }.thenBy { it.dayType })
        for (j in sorted) {
            val pat = patterns[j.pattern] ?: continue
            val codes = pat.codes
            if (pat.category !in CATEGORIES || codes.size < 2 || j.arr.size != codes.size) continue
            // A parità di stazioni in comune, la prima linea in ordine.
            var best = LINES[0]
            var n = -1
            for (line in LINES) {
                val set = lineSets.getValue(line.name)
                val h = codes.count { it in set }
                if (h > n) { n = h; best = line }
            }
            if (!(n >= MIN_HITS_ANY_SHARE || (n >= MIN_HITS && n >= MIN_SHARE * codes.size))) continue
            val set = lineSets.getValue(best.name)
            val keep = codes.indices.filter { codes[it] in set }
            if (keep.size < 2) continue
            val stops = ArrayList<Pair<String, Int>>(keep.size)
            var ok = true
            for (i in keep) {
                val a = j.arr[i]; val d = j.dep[i]
                var sec = if (i == keep.last()) a else d
                if (sec == NONE) sec = if (a == NONE) d else a
                if (sec == NONE) { ok = false; break }
                stops += codes[i] to sec
            }
            if (!ok) continue
            if ((0 until stops.size - 1).any { stops[it + 1].second < stops[it].second }) continue
            // Direzione 0 = dal capolinea interno verso quello esterno (lungo l'asse della linea).
            val (_, la, oa) = stations.getValue(best.inner)
            val (_, lb, ob) = stations.getValue(best.outer)
            val k = cos(Math.toRadians(la)).let { it * it }
            fun proj(code: String): Double {
                val (_, lat, lon) = stations.getValue(code)
                return (lat - la) * (lb - la) + (lon - oa) * (ob - oa) * k
            }
            val direction = if (proj(stops.last().first) >= proj(stops.first().first)) 0 else 1
            val period = periods[j.dayType] ?: continue
            val sid = services.getOrPut(period) { "FS${services.size + 1}" }
            val count = (usedNumbers[j.number] ?: 0) + 1
            usedNumbers[j.number] = count
            val tripId = if (count == 1) "FS${j.number}" else "FS${j.number}_$count"
            val headsign = stations.getValue(codes.last()).first.uppercase(Locale.ROOT)
            trips += TripRow(tripId, best.name, headsign, direction, sid, stops, codes.slice(keep.first()..keep.last()))
        }
        calendar = services.entries.flatMap { (period, sid) ->
            val (start, bits) = period
            bits.indices.filter { bits[it] == '1' }.map {
                val d = start.plusDays(it.toLong())
                (d.year * 10000 + d.monthValue * 100 + d.dayOfMonth) to sid
            }
        }.toSortedSet(compareBy<Pair<Int, String>> { it.first }.thenBy { it.second })
        journeys.clear()
        patterns.clear()
        return trips
    }

    private var calendar: Set<Pair<Int, String>> = emptySet()

    // ------------------------------------------------------------------ scrittura

    private fun write(db: SQLiteDatabase, trips: List<TripRow>) {
        listOf(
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
        ).forEach(db::execSQL)

        db.beginTransaction()
        try {
            val routeSt = db.compileStatement("INSERT INTO routes VALUES (?,?,?,?,?,?,?)")
            for (l in LINES) { routeSt.bindAll(l.name, l.name, l.longName, 2L, l.color, "FFFFFF", "Trenitalia"); routeSt.executeInsert() }

            val stopSt = db.compileStatement("INSERT INTO stops VALUES (?,?,?,?,?)")
            for (c in trips.flatMapTo(sortedSetOf()) { t -> t.stops.map { it.first } }) {
                val (name, lat, lon) = stations.getValue(c)
                stopSt.bindAll(stopIdOf(c), null, name.uppercase(Locale.ROOT), lat, lon)
                stopSt.executeInsert()
            }

            val profiles = HashMap<List<Pair<String, Int>>, Int>()
            val profileSt = db.compileStatement("INSERT OR IGNORE INTO profile_stops VALUES (?,?,?,?)")
            val tripSt = db.compileStatement("INSERT INTO trips VALUES (?,?,?,?,?,?,?)")
            val pairs = HashSet<Pair<String, String>>()
            // (linea, direzione) -> {sequenza: [corse, {capolinea: n}, {tracciato: n}]}
            class Acc { var count = 0; val headsigns = HashMap<String, Int>(); val shapes = HashMap<List<String>, Int>() }
            val patternsAcc = HashMap<Pair<String, Int>, HashMap<List<String>, Acc>>()
            val shapeTrips = HashMap<Pair<String, Int>, HashMap<List<String>, Int>>()
            for (t in trips) {
                val start = t.stops.first().second
                val key = t.stops.map { (c, s) -> stopIdOf(c) to s - start }
                val profileId = profiles.getOrPut(key) {
                    val id = profiles.size
                    key.forEachIndexed { idx, (stopId, off) -> profileSt.bindAll(stopId, id.toLong(), idx.toLong(), off.toLong()); profileSt.executeInsert() }
                    id
                }
                t.stops.forEach { (c, _) -> pairs += stopIdOf(c) to t.route }
                val routeDir = t.route to t.direction
                val acc = patternsAcc.getOrPut(routeDir) { HashMap() }.getOrPut(key.map { it.first }) { Acc() }
                acc.count++
                acc.headsigns.merge(t.headsign, 1, Int::plus)
                acc.shapes.merge(t.shapeKey, 1, Int::plus)
                shapeTrips.getOrPut(routeDir) { HashMap() }.merge(t.shapeKey, 1, Int::plus)
                tripSt.bindAll(t.tripId, t.route, t.headsign, t.direction.toLong(), t.serviceId, profileId.toLong(), start.toLong())
                tripSt.executeInsert()
            }
            val pairSt = db.compileStatement("INSERT INTO stop_routes VALUES (?,?)")
            for ((s, r) in pairs) { pairSt.bindAll(s, r); pairSt.executeInsert() }
            val lengthSt = db.compileStatement("INSERT INTO profile_lengths VALUES (?,?)")
            for ((key, id) in profiles) { lengthSt.bindAll(id.toLong(), key.size.toLong()); lengthSt.executeInsert() }

            // Percorso tipico: il più frequente (a parità, come Python: il maggiore confrontando le sequenze).
            val patternSt = db.compileStatement("INSERT INTO route_patterns VALUES (?,?,?,?,?)")
            val mainShape = HashMap<Pair<String, Int>, List<String>>()
            for ((routeDir, seqs) in patternsAcc) {
                val (seq, acc) = seqs.entries.maxWith(compareBy<Map.Entry<List<String>, Acc>> { it.value.count }.then { a, b -> compareLists(a.key, b.key) })
                val headsign = acc.headsigns.entries.maxWith(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).key
                patternSt.bindAll(routeDir.first, routeDir.second.toLong(), headsign, seqs.values.sumOf { it.count }.toLong(), seq.joinToString(","))
                patternSt.executeInsert()
                mainShape[routeDir] = acc.shapes.entries.maxWith(compareBy<Map.Entry<List<String>, Int>> { it.value }.then { a, b -> compareLists(a.key, b.key) }).key
            }

            val shapeSt = db.compileStatement("INSERT INTO route_shapes VALUES (?,?,?,?,?,?)")
            for ((routeDir, counts) in shapeTrips) {
                val main = mainShape[routeDir]
                val total = counts.values.sum()
                val variants = counts.entries
                    .filter { (s, c) -> s != main && c >= VARIANT_MIN_TRIPS && c >= VARIANT_MIN_SHARE * total }
                    .sortedWith(compareBy<Map.Entry<List<String>, Int>> { -it.value }.then { a, b -> compareLists(a.key, b.key) })
                    .take(VARIANT_MAX)
                    .map { it.key }
                (listOfNotNull(main) + variants).forEachIndexed { k, shape ->
                    val pts = ArrayList<Pair<Double, Double>>()
                    for (i in 0 until shape.size - 1) {
                        for (pt in links[shape[i] to shape[i + 1]].orEmpty()) if (pts.isEmpty() || pts.last() != pt) pts += pt
                    }
                    if (pts.size < 2) return@forEachIndexed
                    val la = DoubleArray(pts.size) { pts[it].first }
                    val lo = DoubleArray(pts.size) { pts[it].second }
                    shapeSt.bindAll(routeDir.first, routeDir.second.toLong(), "${routeDir.first}-${routeDir.second}-$k",
                        counts.getValue(shape).toLong(), if (shape == main) 1L else 0L, ShapeTools.encode(la, lo, ShapeTools.simplify(la, lo)))
                    shapeSt.executeInsert()
                }
            }

            val calSt = db.compileStatement("INSERT INTO calendar_dates VALUES (?,?)")
            for ((d, sid) in calendar) { calSt.bindAll(d.toLong(), sid); calSt.executeInsert() }
            val dates = calendar.map { it.first }
            val metaSt = db.compileStatement("INSERT INTO meta VALUES (?,?)")
            listOf(
                "schema_version" to GtfsDbBuilder.SCHEMA_VERSION.toString(),
                "feed_start_date" to (dates.minOrNull()?.toString() ?: ""),
                "feed_end_date" to (dates.maxOrNull()?.toString() ?: ""),
                "built_at" to Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(),
                "source_id" to sourceId,
                "source_published" to published,
                "built_on" to "device",
            ).forEach { (k, v) -> metaSt.bindAll(k, v); metaSt.executeInsert() }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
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
        private const val NONE = Int.MIN_VALUE

        /** Categorie dei treni considerati (Line/ShortName del NeTEx). */
        private val CATEGORIES = setOf("0083_REG", "0083_RV")
        private const val MIN_HITS = 3
        private const val MIN_SHARE = 0.5
        private const val MIN_HITS_ANY_SHARE = 5
        private const val VARIANT_MIN_SHARE = 0.02
        private const val VARIANT_MIN_TRIPS = 2
        private const val VARIANT_MAX = 5

        private const val TERMINI = "830008409"
        private const val TIBURTINA = "830008217"
        private const val OSTIENSE = "830008406"
        private const val FIUMICINO = "830008412"

        /** Le stesse linee di tools/build_trains_db.py (LINES): tenerle allineate. */
        private val LINES = listOf(
            Line("FL1", "Fiumicino Aeroporto - Orte", "6BB33F", FIUMICINO, "830008209",
                listOf(FIUMICINO to "830008209", FIUMICINO to "830008214")),
            Line("FL2", "Roma Tiburtina - Tivoli", "E2007A", TERMINI, "830008508",
                listOf(TIBURTINA to "830008526", TIBURTINA to "830008508")),
            Line("FL3", "Roma - Cesano - Viterbo", "008D8C", TERMINI, "830008304",
                listOf(TIBURTINA to "830008304", OSTIENSE to "830008304", OSTIENSE to "830008319", TIBURTINA to "830008319")),
            Line("FL4", "Roma - Castelli Romani", "F2A900", TERMINI, "830008734",
                listOf(TERMINI to "830008751", TERMINI to "830008704", TERMINI to "830008734")),
            Line("FL5", "Roma - Civitavecchia", "F08A00", TERMINI, "830008010", listOf(TERMINI to "830008010")),
            Line("FL6", "Roma - Frosinone - Cassino", "7A5195", TERMINI, "830008671", listOf(TERMINI to "830008671")),
            Line("FL7", "Roma - Latina - Formia - Minturno", "D7262D", TERMINI, "830009150", listOf(TERMINI to "830009150")),
            Line("FL8", "Roma - Nettuno", "3E8EDE", TERMINI, "830008710", listOf(TERMINI to "830008710")),
        )

        private fun codeOf(ref: String?): String = ref.orEmpty().substringAfterLast(':')

        /** 830008409 → S08409 (codice ViaggiaTreno). */
        fun stopIdOf(code: String): String = "S%05d".format(Locale.ROOT, code.substring(2).toInt())

        private fun seconds(hhmmss: String, dayOffset: Int): Int {
            val parts = hhmmss.split(':')
            return parts[0].toInt() * 3600 + parts[1].toInt() * 60 + parts[2].toInt() + 86400 * dayOffset
        }

        /** Confronto tra sequenze come le tuple di Python (elemento per elemento, poi la lunghezza). */
        private fun compareLists(a: List<String>, b: List<String>): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val c = a[i].compareTo(b[i])
                if (c != 0) return c
            }
            return a.size.compareTo(b.size)
        }
    }
}
