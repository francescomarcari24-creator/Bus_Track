package com.example.bustrack.routing

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.example.bustrack.gtfs.distanceMeters
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.time.LocalDate

/** Velocità a piedi usata per tutti i tratti a piedi: 4,5 km/h. */
const val WALK_SPEED_MPS = 1.25

/** Tipo di linea interno al motore dei percorsi per i bus Cotral (per "Evita i bus Cotral"). */
const val ROUTE_TYPE_COTRAL_BUS = 1003

private const val TAG = "BusTrack"

/**
 * Incrocio della rete più vicino a ogni fermata, negli indici di [day] (-1 se nessuno), e distanza.
 * Le fermate che il grafo pedonale non conosce (le stazioni FL, aggiunte dopo il grafo) si agganciano
 * al volo all'incrocio più vicino entro [EXTRA_SNAP_M], con le coordinate [lat]/[lon]. Quelle di
 * [replaced] (metro con ingressi noti) restano a -1: si raggiungono solo dai loro ingressi.
 */
fun stopNodes(walk: WalkData, day: DayTimetable, lat: DoubleArray, lon: DoubleArray, replaced: Set<Int> = emptySet()): Pair<IntArray, DoubleArray> {
    val node = IntArray(day.stopIds.size) { -1 }
    val gap = DoubleArray(day.stopIds.size)
    val known = BooleanArray(day.stopIds.size)
    walk.stopIds.forEachIndexed { k, id ->
        val i = day.stopIndex[id] ?: return@forEachIndexed
        node[i] = walk.stopNode[k]
        gap[i] = walk.stopGap[k].toDouble()
        known[i] = true
    }
    for (i in replaced) { node[i] = -1; gap[i] = 0.0; known[i] = true }
    for (i in node.indices) {
        if (known[i]) continue
        val n = walk.graph.nearestNode(lat[i], lon[i], EXTRA_SNAP_M) ?: continue
        node[i] = n
        gap[i] = distanceMeters(lat[i], lon[i], walk.graph.nodeLat[n], walk.graph.nodeLon[n])
    }
    return node to gap
}

/** Distanza massima tra una stazione FL e la strada più vicina del grafo pedonale. */
const val EXTRA_SNAP_M = 400.0
/** Cambi a piedi tra una stazione FL e le fermate vicine: fino a questa distanza (come nel grafo). */
const val EXTRA_FOOT_MAX_M = 500.0

/** Cambi a piedi in linea d'aria tra fermate fuori dalla rete pedonale (già moltiplicati per la deviazione). */
const val OFF_GRAPH_FOOT_MAX_M = 400.0

/** Con «Evita le scale» i cambi dalle stazioni possono allungarsi fino a questo multiplo di [EXTRA_FOOT_MAX_M]. */
const val FLAT_DETOUR = 2.0


/** Dati di una corsa per mostrarla (riferita da [Timetable.tripRef]). */
data class TripInfo(val tripId: String, val routeId: String, val headsign: String?, val serviceId: String? = null)

/** Orari di un giorno pronti per RAPTOR, con i dati per tradurre gli indici in fermate e corse. */
class DayTimetable(
    val date: LocalDate,
    val timetable: Timetable,
    val stopIds: Array<String>,
    val stopIndex: Map<String, Int>,
    val trips: Array<TripInfo>,
    /** route_type GTFS di ogni percorso RAPTOR (0 tram, 1 metro, 3 bus, ...). */
    val routeType: IntArray,
    /** Durate dei cambi a piedi evitando le scale (stesse posizioni di [Timetable.footSec]). */
    val footSecFlat: IntArray,
) {
    /** trip_id → indice in [trips], per agganciare i dati live. */
    val tripIndex: Map<String, Int> by lazy {
        HashMap<String, Int>(trips.size * 2).apply { trips.forEachIndexed { i, t -> put(t.tripId, i) } }
    }
}

/** Costruisce gli orari del giorno dal database GTFS e i cambi a piedi dal grafo pedonale. */
object TimetableLoader {
    fun load(gtfs: SQLiteDatabase, walk: WalkData, date: LocalDate, entrances: StationEntrances): DayTimetable {
        val started = System.nanoTime()
        val stopLat = ArrayList<Double>()
        val stopLon = ArrayList<Double>()
        val stopIds = gtfs.rawQuery("SELECT stop_id, lat, lon FROM stops", null).use { c ->
            buildList { while (c.moveToNext()) { add(c.getString(0)); stopLat += c.getDouble(1); stopLon += c.getDouble(2) } }
        }.toTypedArray()
        val stopIndex = indexOf(stopIds)

        // Profili: sequenza di fermate e tempi relativi.
        val profStops = HashMap<Int, IntArray>()
        val profOffsets = HashMap<Int, IntArray>()
        run {
            var cur = -1
            val stops = ArrayList<Int>()
            val offs = ArrayList<Int>()
            fun flush() {
                if (cur >= 0) {
                    profStops[cur] = stops.toIntArray()
                    profOffsets[cur] = offs.toIntArray()
                }
                stops.clear(); offs.clear()
            }
            gtfs.rawQuery("SELECT profile_id, stop_id, offset_sec FROM profile_stops ORDER BY profile_id, idx", null).use { c ->
                while (c.moveToNext()) {
                    val p = c.getInt(0)
                    if (p != cur) { flush(); cur = p }
                    stops += stopIndex[c.getString(1)] ?: -1
                    offs += c.getInt(2)
                }
            }
            flush()
        }

        // Corse del giorno (e del giorno prima che finiscono dopo mezzanotte, con partenza negativa).
        data class T(val profile: Int, val start: Int, val ref: Int)
        val tripInfos = ArrayList<TripInfo>()
        val trips = ArrayList<T>()
        fun loadDay(day: LocalDate, shift: Int) {
            val key = day.year * 10000 + day.monthValue * 100 + day.dayOfMonth
            gtfs.rawQuery(
                """
                SELECT t.trip_id, t.route_id, t.headsign, t.profile_id, t.start_sec, t.service_id
                FROM trips t JOIN calendar_dates c ON c.service_id = t.service_id AND c.date = CAST(? AS INTEGER)
                WHERE t.profile_id IS NOT NULL
                """.trimIndent(),
                arrayOf(key.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    val profile = c.getInt(3)
                    val start = c.getInt(4) - shift
                    val offs = profOffsets[profile] ?: continue
                    if (start + offs.last() < 0) continue // corsa di ieri già finita a mezzanotte
                    trips += T(profile, start, tripInfos.size)
                    tripInfos += TripInfo(c.getString(0), c.getString(1), c.getString(2), c.getString(5))
                }
            }
        }
        loadDay(date.minusDays(1), 86_400)
        loadDay(date, 0)

        // Percorsi RAPTOR = profili con almeno una corsa oggi, corse in ordine di partenza.
        val byProfile = trips.groupBy { it.profile }
        val routeIds = byProfile.keys.filter { p -> profStops[p]?.none { it < 0 } == true }
        val routeStopStart = IntArray(routeIds.size + 1)
        val routeTripStart = IntArray(routeIds.size + 1)
        routeIds.forEachIndexed { i, p ->
            routeStopStart[i + 1] = routeStopStart[i] + profStops[p]!!.size
            routeTripStart[i + 1] = routeTripStart[i] + byProfile[p]!!.size
        }
        val routeStops = IntArray(routeStopStart.last())
        val routeOffsets = IntArray(routeStopStart.last())
        val tripStart = IntArray(routeTripStart.last())
        val tripRef = IntArray(routeTripStart.last())
        routeIds.forEachIndexed { i, p ->
            profStops[p]!!.copyInto(routeStops, routeStopStart[i])
            profOffsets[p]!!.copyInto(routeOffsets, routeStopStart[i])
            byProfile[p]!!.sortedBy { it.start }.forEachIndexed { j, t ->
                tripStart[routeTripStart[i] + j] = t.start
                tripRef[routeTripStart[i] + j] = t.ref
            }
        }

        // Cambi a piedi reali dal grafo pedonale.
        // (per ogni cambio: fermata d'arrivo, secondi, secondi evitando le scale)
        // Le fermate raggiungibili solo dagli ingressi (metro) perdono i cambi precalcolati dal loro
        // punto nel grafo: si ricalcolano dagli ingressi in addExtraFootpaths.
        val entranceNodes = entrances.nodes(walk.graph, stopIndex)
        val replaced = entrances.replaced(entranceNodes, stopIds)
        val footLists = Array(stopIds.size) { ArrayList<Triple<Int, Int, Int>>(4) }
        for (k in walk.footFrom.indices) {
            val f = stopIndex[walk.stopIds[walk.footFrom[k]]] ?: continue
            val t = stopIndex[walk.stopIds[walk.footTo[k]]] ?: continue
            if (f in replaced || t in replaced) continue
            footLists[f] += Triple(t, (walk.footMeters[k] / WALK_SPEED_MPS).toInt(), (walk.footMetersFlat[k] / WALK_SPEED_MPS).toInt())
        }
        addExtraFootpaths(walk, stopIds, stopIndex, stopLat.toDoubleArray(), stopLon.toDoubleArray(), footLists, entranceNodes, replaced)
        val footStart = IntArray(stopIds.size + 1)
        for (s in stopIds.indices) footStart[s + 1] = footStart[s] + footLists[s].size
        val footTo = IntArray(footStart.last())
        val footSec = IntArray(footStart.last())
        val footSecFlat = IntArray(footStart.last())
        for (s in stopIds.indices) footLists[s].forEachIndexed { j, (t, sec, flat) ->
            footTo[footStart[s] + j] = t
            footSec[footStart[s] + j] = sec
            footSecFlat[footStart[s] + j] = flat
        }

        val types = gtfs.rawQuery("SELECT route_id, route_type FROM routes", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), c.getInt(1)) }
        }
        val routeType = IntArray(routeIds.size) { i ->
            val routeId = tripInfos[byProfile[routeIds[i]]!!.first().ref].routeId
            if (com.example.bustrack.gtfs.isCotralBusRouteId(routeId)) ROUTE_TYPE_COTRAL_BUS else types[routeId] ?: 3
        }

        val tt = Timetable(stopIds.size, routeStopStart, routeStops, routeOffsets, routeTripStart, tripStart, tripRef, footStart, footTo, footSec)
        Log.i(TAG, "Orari di $date: ${routeIds.size} percorsi, ${tripStart.size} corse in ${(System.nanoTime() - started) / 1_000_000} ms")
        return DayTimetable(date, tt, stopIds, stopIndex, tripInfos.toTypedArray(), routeType, footSecFlat)
    }

    /**
     * Cambi a piedi delle fermate assenti dal grafo pedonale precalcolato (le stazioni FL) e di quelle
     * con ingressi (metro e FL, vedi [StationEntrances]): da ogni loro punto d'accesso, lungo le
     * strade, verso le fermate (e stazioni) entro [EXTRA_FOOT_MAX_M], in entrambi i versi; per ogni
     * coppia la via più corta e, per «Evita le scale», quella che le evita (stesso peso del grafo
     * precalcolato, [WalkGraph.STAIRS_PENALTY]): la sua durata va nella terza colonna.
     */
    private fun addExtraFootpaths(
        walk: WalkData,
        stopIds: Array<String>,
        stopIndex: Map<String, Int>,
        lat: DoubleArray,
        lon: DoubleArray,
        footLists: Array<ArrayList<Triple<Int, Int, Int>>>,
        entranceNodes: Map<Int, List<Pair<Int, Double>>>,
        replaced: Set<Int>,
    ) {
        val graph = walk.graph
        val known = BooleanArray(stopIds.size)
        for (i in replaced) known[i] = true
        // Incrocio → fermate agganciate lì (indice negli orari, distanza dall'incrocio).
        val atNode = HashMap<Int, MutableList<Pair<Int, Double>>>()
        walk.stopIds.forEachIndexed { k, id ->
            val i = stopIndex[id] ?: return@forEachIndexed
            if (i in replaced) return@forEachIndexed
            known[i] = true
            val n = walk.stopNode[k]
            if (n >= 0) atNode.getOrPut(n) { ArrayList(2) } += i to walk.stopGap[k].toDouble()
        }
        val extra = ArrayList<Pair<Int, Pair<Int, Double>>>() // stazione, (incrocio, distanza)
        for (i in stopIds.indices) {
            if (known[i]) continue
            val n = graph.nearestNode(lat[i], lon[i], EXTRA_SNAP_M) ?: continue
            val g = distanceMeters(lat[i], lon[i], graph.nodeLat[n], graph.nodeLon[n])
            extra += i to (n to g)
            atNode.getOrPut(n) { ArrayList(2) } += i to g
        }
        // Gli ingressi delle stazioni (metro e FL) come punti in più.
        for ((i, list) in entranceNodes) for ((n, g) in list) {
            extra += i to (n to g)
            atNode.getOrPut(n) { ArrayList(2) } += i to g
        }
        // Per ogni coppia la via più corta (con più accessi una stazione si raggiunge da più punti).
        val best = LinkedHashMap<Long, Double>()
        // Stessi cambi evitando le scale (metri veri della via scelta col peso delle scale).
        val bestFlat = HashMap<Long, Double>()
        fun add(from: Int, to: Int, meters: Double, into: MutableMap<Long, Double> = best) {
            if (from == to) return
            val k = (from.toLong() shl 32) or to.toLong()
            if (meters < (into[k] ?: Double.MAX_VALUE)) into[k] = meters
        }
        for ((s, nodeGap) in extra) {
            val (n, g) = nodeGap
            graph.shortestFrom(n, EXTRA_FOOT_MAX_M).forEachReached { node, d ->
                atNode[node]?.forEach { (t, tg) ->
                    val m = d + g + tg
                    if (m <= EXTRA_FOOT_MAX_M) { add(s, t, m); add(t, s, m) }
                }
            }
            // Senza scale si può camminare un po' di più per aggirarle (stesso margine del grafo
            // precalcolato: la ricerca si ferma comunque al limite in metri veri).
            graph.shortestFrom(n, EXTRA_FOOT_MAX_M * FLAT_DETOUR, WalkGraph.STAIRS_PENALTY).forEachReached { node, d ->
                atNode[node]?.forEach { (t, tg) ->
                    val m = d + g + tg
                    if (m <= EXTRA_FOOT_MAX_M * FLAT_DETOUR) { add(s, t, m, bestFlat); add(t, s, m, bestFlat) }
                }
            }
        }
        // Fermate fuori dalla rete pedonale (bus Cotral fuori Roma): cambi in linea d'aria verso le
        // fermate entro OFF_GRAPH_FOOT_MAX_M (distanza diretta per STRAIGHT_LINE_DETOUR).
        val snapped = extra.mapTo(HashSet()) { it.first }
        val offGraph = stopIds.indices.filter { !known[it] && it !in snapped }
        if (offGraph.isNotEmpty()) {
            // Celle di ~550 m: le fermate entro 400 m stanno nella cella o in quelle accanto.
            fun key(i: Int, j: Int) = (i.toLong() shl 32) or (j.toLong() and 0xFFFFFFFFL)
            val grid = HashMap<Long, MutableList<Int>>()
            for (i in stopIds.indices) grid.getOrPut(key((lat[i] * 200).toInt(), (lon[i] * 150).toInt())) { ArrayList(4) } += i
            for (s in offGraph) {
                val ci = (lat[s] * 200).toInt(); val cj = (lon[s] * 150).toInt()
                for (di in -1..1) for (dj in -1..1) {
                    grid[key(ci + di, cj + dj)]?.forEach { t ->
                        val m = distanceMeters(lat[s], lon[s], lat[t], lon[t]) * RoutePlanner.STRAIGHT_LINE_DETOUR
                        if (m <= OFF_GRAPH_FOOT_MAX_M) { add(s, t, m); add(t, s, m) }
                    }
                }
            }
        }
        var flatLonger = 0
        for ((k, meters) in best) {
            val sec = (meters / WALK_SPEED_MPS).toInt()
            // Mai più corto della via più breve (le due ricerche hanno limiti diversi).
            val flat = maxOf(sec, ((bestFlat[k] ?: meters) / WALK_SPEED_MPS).toInt())
            if (flat > sec) flatLonger++
            footLists[(k shr 32).toInt()] += Triple(k.toInt(), sec, flat)
        }
        Log.i(TAG, "Stazioni agganciate al grafo pedonale: ${extra.size}, fermate fuori rete: ${offGraph.size}, cambi a piedi aggiunti: ${best.size} ($flatLonger più lunghi senza scale)")
    }

    internal fun indexOf(stopIds: Array<String>): Map<String, Int> =
        HashMap<String, Int>(stopIds.size * 2).apply { stopIds.forEachIndexed { i, s -> put(s, i) } }
}

/**
 * Orari del giorno già pronti, salvati in un file alla prima preparazione: per il resto della
 * giornata il motore si prepara in una frazione di secondo invece di rileggere tutto il GTFS.
 * Il nome del file contiene giorno e versione dei dati (GTFS e grafo): se cambiano si ricostruisce.
 */
object TimetableCache {
    // 4: cambi a piedi anche per le stazioni FL. 5: anche dagli altri accessi delle stazioni.
    // 6: ingressi di metro e stazioni FL da OpenStreetMap (la loro versione è nella chiave dei dati).
    // 7: bus Cotral (tipo di linea a parte, cambi in linea d'aria fuori dalla rete pedonale).
    // 8: cambi dagli ingressi delle stazioni anche evitando le scale.
    private const val FORMAT = 8
    private const val PREFIX = "timetable-"

    private fun file(context: Context, date: LocalDate, dataKey: String) =
        File(context.cacheDir, "$PREFIX$date-${dataKey.hashCode().toUInt()}-v$FORMAT.bin")

    fun load(context: Context, date: LocalDate, dataKey: String): DayTimetable? {
        val f = file(context, date, dataKey)
        if (!f.exists()) return null
        return runCatching {
            // Tutto il file in memoria e letto a blocchi: molto più veloce che numero per numero.
            read(java.nio.ByteBuffer.wrap(f.readBytes()), date)
        }.onFailure { Log.e(TAG, "Orari salvati illeggibili", it); f.delete() }.getOrNull()
    }

    fun save(context: Context, day: DayTimetable, dataKey: String) {
        val f = file(context, day.date, dataKey)
        // Si tengono gli orari di oggi e dei giorni futuri già preparati (al massimo 3 file): i giorni
        // passati e le versioni vecchie dei dati si cancellano.
        val today = LocalDate.now(java.time.ZoneId.of("Europe/Rome")).toString()
        val suffix = f.name.substringAfter("$PREFIX${day.date}")
        context.cacheDir.listFiles { x -> x.name.startsWith(PREFIX) && x.name != f.name }
            ?.sortedByDescending { it.name }
            ?.forEachIndexed { i, x ->
                val date = x.name.removePrefix(PREFIX).take(10)
                if (date < today || !x.name.endsWith(suffix) || i >= 2) x.delete()
            }
        val tmp = File(f.path + ".tmp")
        runCatching {
            DataOutputStream(BufferedOutputStream(tmp.outputStream(), 1 shl 16)).use { write(it, day) }
            check(tmp.renameTo(f))
        }.onFailure { Log.e(TAG, "Salvataggio degli orari", it); tmp.delete() }
    }

    private fun write(o: DataOutputStream, d: DayTimetable) {
        fun ints(a: IntArray) {
            o.writeInt(a.size)
            val buf = java.nio.ByteBuffer.allocate(4 * a.size)
            buf.asIntBuffer().put(a)
            o.write(buf.array())
        }
        fun str(s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            o.writeShort(bytes.size)
            o.write(bytes)
        }
        val t = d.timetable
        o.writeInt(d.stopIds.size); d.stopIds.forEach(::str)
        ints(t.routeStopStart); ints(t.routeStops); ints(t.routeOffsets)
        ints(t.routeTripStart); ints(t.tripStart); ints(t.tripRef)
        ints(t.footStart); ints(t.footTo); ints(t.footSec)
        ints(d.routeType)
        ints(d.footSecFlat)
        o.writeInt(d.trips.size)
        d.trips.forEach { tr ->
            str(tr.tripId); str(tr.routeId); str(tr.headsign ?: ""); str(tr.serviceId ?: "")
        }
    }

    private fun read(b: java.nio.ByteBuffer, date: LocalDate): DayTimetable {
        fun ints(): IntArray {
            val n = b.int
            return IntArray(n).also { b.asIntBuffer().get(it); b.position(b.position() + 4 * n) }
        }
        val raw = b.array()
        fun str(): String {
            val len = b.short.toInt() and 0xFFFF
            val s = String(raw, b.position(), len, Charsets.UTF_8)
            b.position(b.position() + len)
            return s
        }
        val stopIds = Array(b.int) { str() }
        val routeStopStart = ints(); val routeStops = ints(); val routeOffsets = ints()
        val routeTripStart = ints(); val tripStart = ints(); val tripRef = ints()
        val footStart = ints(); val footTo = ints(); val footSec = ints()
        val routeType = ints()
        val footSecFlat = ints()
        val trips = Array(b.int) {
            TripInfo(str(), str(), str().ifEmpty { null }, str().ifEmpty { null })
        }
        val tt = Timetable(stopIds.size, routeStopStart, routeStops, routeOffsets, routeTripStart, tripStart, tripRef, footStart, footTo, footSec)
        return DayTimetable(date, tt, stopIds, TimetableLoader.indexOf(stopIds), trips, routeType, footSecFlat)
    }
}
