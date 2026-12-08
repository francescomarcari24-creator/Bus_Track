package com.example.bustrack.routing

import com.example.bustrack.gtfs.distanceMeters

/** Un tratto di un viaggio pronto da mostrare. Orari in epoch secondi. */
sealed interface JourneyLeg {
    val departure: Long
    val arrival: Long

    /** A piedi lungo [steps] (archi del grafo pedonale); [toStopId]/[fromStopId] se finisce/parte da una palina. */
    data class Walk(
        override val departure: Long,
        override val arrival: Long,
        val meters: Int,
        val steps: List<WalkStep>,
        val fromStopId: String?,
        val toStopId: String?,
    ) : JourneyLeg

    /** In mezzo, dalla palina [fromStopId] a [toStopId] ([stopCount] fermate dopo quella di salita). */
    data class Ride(
        override val departure: Long,
        override val arrival: Long,
        val tripId: String,
        val routeId: String,
        val headsign: String?,
        val fromStopId: String,
        val toStopId: String,
        val stopCount: Int,
        /** Fermate percorse, da quella di salita a quella di discesa comprese. */
        val stopIds: List<String>,
        /** Orario (epoch secondi) a ognuna di [stopIds]. */
        val stopTimes: List<Long> = emptyList(),
    ) : JourneyLeg
}

/** Preferenze dell'utente sul percorso. */
data class PlanOptions(
    val lessWalking: Boolean = false,
    val lessTransfers: Boolean = false,
    val noMetro: Boolean = false,
    val noTram: Boolean = false,
    /** Percorsi a piedi senza scalinate, quando c'è un'alternativa. */
    val avoidStairs: Boolean = false,
    /** Esclude i treni regionali FL e le ferrovie Cotral (route_type 2). */
    val noTrains: Boolean = false,
    /** Esclude i bus extraurbani Cotral (vedi [ROUTE_TYPE_COTRAL_BUS]). */
    val noCotral: Boolean = false,
)

/**
 * Dati live per il calcolo: ritardo attuale delle corse tracciate (trip_id → secondi) e trip_id di
 * tutte le corse presenti nel feed (per riconoscere le corse fantasma); per i treni FL, da
 * ViaggiaTreno, ritardo per numero del treno (secondi) e treni soppressi.
 */
class LiveInfo(
    val delays: Map<String, Int>,
    val liveTripIds: Set<String>,
    val trainDelays: Map<String, Int> = emptyMap(),
    val cancelledTrains: Set<String> = emptySet(),
) {
    fun withTrains(delays: Map<String, Int>, cancelled: Set<String>) = LiveInfo(this.delays, liveTripIds, delays, cancelled)

    /** Con altri ritardi per trip_id (es. i bus Cotral dal sito Cotral), che non contano come corse del feed. */
    fun withDelays(extra: Map<String, Int>) = LiveInfo(delays + extra, liveTripIds, trainDelays, cancelledTrains)
}

data class PlannedJourney(val legs: List<JourneyLeg>, val rides: Int) {
    val departure: Long get() = legs.first().departure
    val arrival: Long get() = legs.last().arrival
    val walkMeters: Int get() = legs.filterIsInstance<JourneyLeg.Walk>().sumOf { it.meters }
}

/**
 * Pianificatore da un punto A a un punto B: tratti a piedi sulla rete pedonale vera, mezzi con
 * RAPTOR. [stopLat]/[stopLon] sono le coordinate delle fermate negli indici di [day].
 */
class RoutePlanner(
    private val graph: WalkGraph,
    private val day: DayTimetable,
    private val stopLat: DoubleArray,
    private val stopLon: DoubleArray,
    /** Mezzanotte (epoch secondi) del giorno degli orari. */
    private val dayStartEpoch: Long,
    /** Incrocio più vicino a ogni fermata (-1 se nessuno) e distanza, pre-calcolati nel grafo. */
    private val stopNode: IntArray,
    private val stopNodeGap: DoubleArray,
    /** Ingressi delle stazioni (vedi [StationEntrances]): indice → (incrocio, metri ai binari). */
    private val extraNodes: Map<Int, List<Pair<Int, Double>>> = emptyMap(),
) {
    companion object {
        /** Distanza massima a piedi verso le prime fermate e dalle ultime alla meta (~16 minuti). */
        const val ACCESS_MAX_M = 1_200.0
        /** Fino a questa distanza si propone anche di andare tutto a piedi. */
        const val WALK_ONLY_MAX_M = 2_500.0
        /** Distanza massima di un punto (partenza/arrivo/fermata) dalla rete pedonale. */
        const val SNAP_MAX_M = 400.0
        /**
         * Fuori dalla rete pedonale (fuori Roma e dintorni: mete dei bus Cotral) si cammina "in linea
         * d'aria": distanza diretta per questo fattore, che tiene conto delle curve delle strade.
         */
        const val STRAIGHT_LINE_DETOUR = 1.3
        /** Fermata "sotto casa": a piedi entro questa distanza le sue linee si prendono lì (vedi Raptor.route). */
        const val NEAR_STOP_M = 60.0
        /** Proposte minime senza preferenze, e con almeno una preferenza scelta. */
        const val MIN_OPTIONS = 3
        const val MIN_OPTIONS_WITH_PREFS = 2
        /** Ricerche in più al massimo per trovare alternative con altre linee. */
        const val MAX_ALT_SEARCHES = 4
        /** Un'alternativa con altre linee può arrivare al massimo così dopo la più veloce (secondi). */
        const val ALT_MAX_EXTRA_SEC = 45 * 60
    }

    /** Linea (route_id) di ogni percorso RAPTOR, per escluderla nella ricerca delle alternative. */
    private val lineOf: Array<String?> by lazy {
        val t = day.timetable
        Array(t.routeCount) { r ->
            val a = t.routeTripStart[r]
            if (a < t.routeTripStart[r + 1]) day.trips[t.tripRef[a]].routeId else null
        }
    }

    private val raptor = Raptor(day.timetable)

    sealed interface Result {
        data class Journeys(val journeys: List<PlannedJourney>) : Result
        /** Partenza o arrivo troppo lontani dalle strade percorribili a piedi. */
        data object OffNetwork : Result
        /** Nessun mezzo utile e meta troppo lontana per andarci a piedi. */
        data object NoRoute : Result
    }

    /**
     * Percorsi da A a B. Con [arriveBy] falso si parte non prima di [timeEpoch] e si cerca l'arrivo
     * più presto; con [arriveBy] vero si deve arrivare entro [timeEpoch] e si cerca la partenza più
     * tardi (RAPTOR sulla tabella rovesciata, vedi [Timetable.reversed]).
     */
    fun plan(
        fromLat: Double,
        fromLon: Double,
        toLat: Double,
        toLon: Double,
        timeEpoch: Long,
        options: PlanOptions = PlanOptions(),
        live: LiveInfo? = null,
        arriveBy: Boolean = false,
    ): Result {
        // Meno tratti a piedi: fermate più vicine, cambi a piedi brevi, tutto a piedi solo se vicino.
        val accessMax = if (options.lessWalking) 600.0 else ACCESS_MAX_M
        val walkOnlyMax = if (options.lessWalking) 1_000.0 else WALK_ONLY_MAX_M
        val maxFootSec = if (options.lessWalking) (250 / WALK_SPEED_MPS).toInt() else Int.MAX_VALUE
        val allowed = if (options.noMetro || options.noTram || options.noTrains || options.noCotral) {
            BooleanArray(day.routeType.size) { r ->
                val t = day.routeType[r]
                !(options.noMetro && t == 1) && !(options.noTram && t == 0) && !(options.noTrains && t == 2) &&
                    !(options.noCotral && t == ROUTE_TYPE_COTRAL_BUS)
            }
        } else null
        // Punti fuori dalla rete pedonale: si arriva alle fermate in linea d'aria (vedi STRAIGHT_LINE_DETOUR).
        val fromNode = graph.nearestNode(fromLat, fromLon, SNAP_MAX_M)
        val toNode = graph.nearestNode(toLat, toLon, SNAP_MAX_M)
        val fromGap = fromNode?.let { distanceMeters(fromLat, fromLon, graph.nodeLat[it], graph.nodeLon[it]) } ?: 0.0
        val toGap = toNode?.let { distanceMeters(toLat, toLon, graph.nodeLat[it], graph.nodeLon[it]) } ?: 0.0
        val now = (timeEpoch - dayStartEpoch).toInt()
        // Evita le scale: cambi a piedi con le durate della via senza scale (pre-calcolate nel grafo).
        val base = if (options.avoidStairs) day.timetable.withFootSec(day.footSecFlat) else day.timetable
        val tt = live?.let { adjustedTimetable(base, it, now) } ?: base
        val raptor = if (tt === day.timetable) this.raptor else Raptor(tt)

        // Evita le scale: ogni metro di scale vale come 15 metri di strada.
        val stairs = if (options.avoidStairs) WalkGraph.STAIRS_PENALTY else 1.0
        val fromTree = fromNode?.let { graph.shortestFrom(it, maxOf(accessMax, walkOnlyMax), stairs) }
        val toTree = toNode?.let { graph.shortestFrom(it, accessMax, stairs) }

        // Fermate raggiungibili a piedi dalla partenza, e da cui si raggiunge a piedi la meta (secondi a
        // piedi): lungo le strade, o in linea d'aria per i punti e le fermate fuori dalla rete pedonale.
        val access = HashMap<Int, Int>()
        val near = BooleanArray(stopNode.size)
        val egress = HashMap<Int, Int>()
        val accessLine = HashMap<Int, Double>()
        val egressLine = HashMap<Int, Double>()
        // Riquadro (gradi) che contiene di sicuro le fermate raggiungibili in linea d'aria.
        val boxLat = accessMax / 111_000.0
        val boxLon = accessMax / 80_000.0
        for (s in stopNode.indices) {
            val onGraph = stopNode[s] >= 0 || s in extraNodes
            if (fromTree != null && onGraph) {
                fromTree.nearest(s)?.let { (_, d) ->
                    val m = d + fromGap
                    if (m <= accessMax) access[s] = (m / WALK_SPEED_MPS).toInt()
                    if (m <= NEAR_STOP_M) near[s] = true
                }
            } else if (kotlin.math.abs(stopLat[s] - fromLat) <= boxLat && kotlin.math.abs(stopLon[s] - fromLon) <= boxLon) {
                val m = distanceMeters(fromLat, fromLon, stopLat[s], stopLon[s]) * STRAIGHT_LINE_DETOUR
                if (m <= accessMax) { access[s] = (m / WALK_SPEED_MPS).toInt(); accessLine[s] = m }
                if (m <= NEAR_STOP_M) near[s] = true
            }
            if (toTree != null && onGraph) {
                toTree.nearest(s)?.let { (_, d) ->
                    val m = d + toGap
                    if (m <= accessMax) egress[s] = (m / WALK_SPEED_MPS).toInt()
                }
            } else if (kotlin.math.abs(stopLat[s] - toLat) <= boxLat && kotlin.math.abs(stopLon[s] - toLon) <= boxLon) {
                val m = distanceMeters(toLat, toLon, stopLat[s], stopLon[s]) * STRAIGHT_LINE_DETOUR
                if (m <= accessMax) { egress[s] = (m / WALK_SPEED_MPS).toInt(); egressLine[s] = m }
            }
        }
        // Fuori dalla rete e senza fermate vicine: zona non coperta.
        if ((fromNode == null && access.isEmpty()) || (toNode == null && egress.isEmpty())) return Result.OffNetwork

        val journeys = ArrayList<PlannedJourney>()
        // Tutto a piedi, se la meta è abbastanza vicina.
        if (fromTree != null && toNode != null) {
            fromTree.distanceTo(toNode)?.let { d ->
                val m = d + fromGap + toGap
                if (m <= walkOnlyMax) {
                    val sec = (m / WALK_SPEED_MPS).toLong()
                    val leave = if (arriveBy) timeEpoch - sec else timeEpoch
                    journeys += PlannedJourney(
                        listOf(JourneyLeg.Walk(leave, leave + sec, m.toInt(), fromTree.pathTo(toNode).orEmpty(), null, null)),
                        rides = 0,
                    )
                }
            }
        } else {
            val m = distanceMeters(fromLat, fromLon, toLat, toLon) * STRAIGHT_LINE_DETOUR
            if (m <= walkOnlyMax) {
                val sec = (m / WALK_SPEED_MPS).toLong()
                val leave = if (arriveBy) timeEpoch - sec else timeEpoch
                journeys += PlannedJourney(listOf(JourneyLeg.Walk(leave, leave + sec, m.toInt(), emptyList(), null, null)), rides = 0)
            }
        }
        val walks = EndWalks(fromTree, toTree, fromGap, toGap, accessLine, egressLine)

        val canRide = access.isNotEmpty() && egress.isNotEmpty()
        val maxRides = if (options.lessTransfers) 3 else 5
        // A ritroso: si "parte" dalla meta all'ora d'arrivo (tempo rovesciato) e si cerca la partenza.
        val rev = if (arriveBy && canRide) tt.reversed() else null
        val revRaptor = rev?.let { Raptor(it.table) }
        /**
         * Viaggi coi mezzi senza le linee [banned]; [at] (secondi dalla mezzanotte degli orari) è
         * l'ora di partenza, o con [arriveBy] l'ora entro cui arrivare.
         */
        // Fermate a pochi metri dalla partenza: in partenza le usa RAPTOR (nearSources); con «arrivo
        // entro» (ricerca a ritroso) si sistema la salita dopo, con boardAtNear.
        val nearOrNull = near.takeIf { n -> n.any { it } }
        fun search(banned: Set<String> = emptySet(), at: Int = now): List<PlannedJourney> {
            val routes = if (banned.isEmpty()) allowed else BooleanArray(tt.routeCount) { r ->
                (allowed == null || allowed[r]) && lineOf[r] !in banned
            }
            return if (rev == null) {
                val sources = access.mapValues { (_, w) -> at + w }
                raptor.route(sources, egress, maxRides = maxRides, maxFootSec = maxFootSec, routeAllowed = routes, nearSources = nearOrNull)
                    // Si parte il più tardi possibile per lo stesso arrivo (niente attese inutili ai cambi).
                    .mapNotNull { toJourney(tt, tt.departLater(it), walks, timeEpoch, stairs) }
            } else {
                val sources = egress.mapValues { (_, w) -> w - at }
                revRaptor!!.route(sources, access, maxRides = maxRides, maxFootSec = maxFootSec, routeAllowed = routes)
                    .mapNotNull { toJourney(tt, boardAtNear(tt, rev.toForward(tt, it), near, access), walks, Long.MIN_VALUE, stairs) }
            }
        }

        if (canRide) journeys += search()
        if (journeys.isEmpty()) return Result.NoRoute

        // Ordine delle proposte. Senza preferenze: dalla più veloce alla più lenta (arrivo più presto,
        // o con l'orario d'arrivo la partenza più tardi). Con le preferenze, un "costo" che le segue:
        // ogni cambio vale 2 minuti (10 con "meno cambi"), con "meno tratti a piedi" ogni minuto a
        // piedi conta il doppio.
        val noPrefs = options == PlanOptions()
        val transferCost = if (noPrefs) 0 else if (options.lessTransfers) 600 else 120
        val walkWeight = if (options.lessWalking) 1.0 else 0.0
        fun cost(j: PlannedJourney): Double =
            (if (arriveBy) -j.departure else j.arrival).toDouble() +
                transferCost * (j.rides - 1).coerceAtLeast(0) + walkWeight * j.walkMeters / WALK_SPEED_MPS
        val order = compareBy<PlannedJourney>(::cost).thenBy { it.rides }.thenBy { it.walkMeters }

        // Si scartano i viaggi peggiori di un altro per orario, mezzi e metri a piedi insieme.
        fun better(o: PlannedJourney, j: PlannedJourney) =
            if (arriveBy) o.departure >= j.departure && (o.departure > j.departure || o.rides < j.rides || o.walkMeters < j.walkMeters)
            else o.arrival <= j.arrival && (o.arrival < j.arrival || o.rides < j.rides || o.walkMeters < j.walkMeters)
        val kept = journeys.filter { j ->
            journeys.none { o -> o !== j && o.rides <= j.rides && o.walkMeters <= j.walkMeters && better(o, j) }
        }.toMutableList()

        // Almeno MIN_OPTIONS proposte (MIN_OPTIONS_WITH_PREFS con preferenze, che restano rispettate:
        // le alternative usano le stesse regole). Prima linee diverse, poi le corse successive.
        val wanted = if (noPrefs) MIN_OPTIONS else MIN_OPTIONS_WITH_PREFS
        if (canRide && kept.size < wanted) addAlternatives(kept, wanted, arriveBy, now, order, ::search)
        return Result.Journeys(kept.sortedWith(order))
    }

    /**
     * Aggiunge a [kept] alternative fino ad averne [wanted]: viaggi che evitano una linea (poi tutte
     * le linee) dei viaggi già trovati, senza allungare troppo il viaggio ([ALT_MAX_EXTRA_SEC]);
     * se non bastano, lo stesso viaggio con la corsa dopo (o prima, con l'orario d'arrivo).
     */
    private fun addAlternatives(
        kept: MutableList<PlannedJourney>,
        wanted: Int,
        arriveBy: Boolean,
        /** Ora della richiesta (secondi dalla mezzanotte degli orari). */
        now: Int,
        order: Comparator<PlannedJourney>,
        search: (banned: Set<String>, at: Int) -> List<PlannedJourney>,
    ) {
        fun key(j: PlannedJourney) = j.legs.filterIsInstance<JourneyLeg.Ride>().joinToString("|") { it.tripId }
        fun lines(j: PlannedJourney) = j.legs.filterIsInstance<JourneyLeg.Ride>().map { it.routeId }.toSet()
        val seen = kept.mapTo(HashSet(), ::key)
        val best = kept.minWith(order)
        // Oltre questo limite un'alternativa con altre linee non vale la pena (meglio la corsa dopo).
        val limit = if (arriveBy) best.departure - ALT_MAX_EXTRA_SEC else best.arrival + ALT_MAX_EXTRA_SEC
        fun acceptable(j: PlannedJourney) = if (arriveBy) j.departure >= limit else j.arrival <= limit

        // Linee da evitare: prima ognuna di quelle dei viaggi trovati (dal migliore); a ogni
        // alternativa trovata si prova anche senza le sue linee, così le proposte sono tutte diverse.
        val queue = ArrayDeque<Set<String>>()
        val tried = HashSet<Set<String>>()
        fun enqueue(ban: Set<String>) { if (ban.isNotEmpty() && tried.add(ban)) queue += ban }
        for (j in kept.sortedWith(order)) lines(j).forEach { enqueue(setOf(it)) }
        val pool = ArrayList<PlannedJourney>()
        var searches = 0
        while (queue.isNotEmpty() && kept.size + pool.size < wanted && searches < MAX_ALT_SEARCHES) {
            val ban = queue.removeFirst()
            searches++
            for (j in search(ban, now)) {
                if (j.rides > 0 && acceptable(j) && seen.add(key(j))) {
                    pool += j
                    enqueue(ban + lines(j))
                }
            }
        }
        pool.sortWith(order)
        kept += pool.take(wanted - kept.size)

        // Ancora poche: la stessa strada con le corse successive (o precedenti, con l'orario d'arrivo).
        var from = kept.filter { it.rides > 0 }.let { t ->
            if (arriveBy) t.minByOrNull { it.arrival } else t.maxByOrNull { it.departure }
        } ?: return
        repeat(wanted) {
            if (kept.size >= wanted) return
            val at = if (arriveBy) (from.arrival - dayStartEpoch).toInt() - 60
            else (from.departure - dayStartEpoch).toInt() + 60
            val next = search(emptySet(), at).filter { it.rides > 0 && seen.add(key(it)) }.minWithOrNull(order) ?: return
            kept += next
            from = next
        }
    }

    /**
     * Orari del giorno corretti con i dati live:
     * - ritardi: ogni corsa tracciata parte spostata del suo ritardo attuale;
     * - corse fantasma: per le linee con corse nel feed si tengono solo le corse dei gruppi di
     *   servizio effettivamente in servizio (come negli arrivi, vedi dropUntrackedSchedules), ma
     *   solo vicino all'ora della partenza: più in là il servizio può cambiare;
     * - treni FL: ritardo e soppressione per numero del treno (un numero vale una sola corsa al
     *   giorno; si guardano solo le corse vicine ad adesso).
     */
    private fun adjustedTimetable(base: Timetable, live: LiveInfo, now: Int): Timetable {
        val delays = HashMap<Int, Int>()
        for ((tripId, d) in live.delays) day.tripIndex[tripId]?.let { delays[it] = d }
        val cancelled = HashSet<Int>()
        if (live.trainDelays.isNotEmpty() || live.cancelledTrains.isNotEmpty()) {
            for (i in day.trips.indices) {
                val n = com.example.bustrack.gtfs.trainNumberOf(day.trips[i].tripId) ?: continue
                live.trainDelays[n]?.let { delays[i] = it }
                if (n in live.cancelledTrains) cancelled += i
            }
        }
        val groups = HashMap<String, MutableSet<String>>()
        for (tripId in live.liveTripIds) {
            val t = day.trips[day.tripIndex[tripId] ?: continue]
            val service = t.serviceId ?: continue
            groups.getOrPut(t.routeId) { HashSet() } += com.example.bustrack.gtfs.serviceGroup(service)
        }
        return base.adjusted(
            delay = { delays[it] ?: 0 },
            keep = { ref, start ->
                if (ref in cancelled && start in now - 3 * 3600..now + 4 * 3600) return@adjusted false
                val t = day.trips[ref]
                val g = groups[t.routeId]
                g.isNullOrEmpty() || t.serviceId == null || start < now - 3 * 3600 || start > now + 2 * 3600 ||
                    com.example.bustrack.gtfs.serviceGroup(t.serviceId) in g
            },
        )
    }

    /**
     * Con «arrivo entro»: la ricerca a ritroso cerca la partenza più tardi, e può far camminare fino a
     * una fermata più avanti della stessa corsa per uscire qualche minuto dopo. Se la prima corsa passa
     * anche da una fermata [near] (a pochi metri dalla partenza) prima della discesa, si sale lì: stessa
     * corsa e stesso arrivo, niente camminata (si esce solo un po' prima).
     */
    private fun boardAtNear(tt: Timetable, j: RaptorJourney, near: BooleanArray, access: Map<Int, Int>): RaptorJourney {
        val first = j.legs.firstOrNull() as? RaptorLeg.Ride ?: return j
        if (near[first.fromStop]) return j
        var bestPos = -1
        var bestWalk = Int.MAX_VALUE
        for (pos in 0 until first.alightPos) {
            val s = tt.stopAt(first.route, pos)
            if (!near[s]) continue
            val w = access[s] ?: continue
            if (w < bestWalk) { bestWalk = w; bestPos = pos }
        }
        if (bestPos < 0) return j
        val s = tt.stopAt(first.route, bestPos)
        val ride = first.copy(
            fromStop = s,
            boardPos = bestPos,
            departure = tt.tripStart[first.trip] + tt.offsetAt(first.route, bestPos),
        )
        return j.copy(firstStop = s, legs = listOf(ride) + j.legs.drop(1))
    }

    /** Punti di aggancio della fermata al grafo: incrocio e metri fino alla fermata (più d'uno per le stazioni con altri accessi). */
    private fun nodesOf(s: Int): List<Pair<Int, Double>> {
        val main = if (stopNode[s] >= 0) listOf(stopNode[s] to stopNodeGap[s]) else emptyList()
        return extraNodes[s]?.let { main + it } ?: main
    }

    /** Accesso della fermata [s] più vicino all'origine dell'albero: (incrocio, metri fino alla fermata). */
    private fun WalkTree.nearest(s: Int): Pair<Int, Double>? {
        // Caso comune (una sola fermata, un solo aggancio) senza liste: gira su tutte le fermate a ogni calcolo.
        if (s !in extraNodes) {
            val n = stopNode[s]
            return if (n < 0) null else distanceTo(n)?.let { n to it + stopNodeGap[s] }
        }
        return nodesOf(s).mapNotNull { (n, g) -> distanceTo(n)?.let { n to it + g } }.minByOrNull { it.second }
    }

    /**
     * Tratti a piedi iniziale e finale: alberi dei percorsi dalla partenza e dalla meta (null fuori
     * dalla rete pedonale), distanze dalla rete e fermate raggiunte in linea d'aria (metri).
     */
    private class EndWalks(
        val fromTree: WalkTree?,
        val toTree: WalkTree?,
        val fromGap: Double,
        val toGap: Double,
        val accessLine: Map<Int, Double>,
        val egressLine: Map<Int, Double>,
    )

    private fun toJourney(
        tt: Timetable,
        j: RaptorJourney,
        walks: EndWalks,
        departEpoch: Long,
        /** Peso delle scale (per i cambi a piedi tra fermate). */
        stairs: Double,
    ): PlannedJourney? {
        val legs = ArrayList<JourneyLeg>()
        val firstRide = j.legs.firstOrNull { it is RaptorLeg.Ride } as RaptorLeg.Ride? ?: return null

        // A piedi dalla partenza alla prima palina: si parte giusto in tempo per la prima corsa.
        val lineA = walks.accessLine[j.firstStop]
        val accessPath: List<WalkStep>
        val accessM: Double
        if (lineA != null || walks.fromTree == null) {
            accessPath = emptyList()
            accessM = lineA ?: 0.0
        } else {
            val (accessNode, accessD) = walks.fromTree.nearest(j.firstStop) ?: (stopNode[j.firstStop] to stopNodeGap[j.firstStop])
            accessPath = walks.fromTree.pathTo(accessNode).orEmpty()
            accessM = accessD + walks.fromGap
        }
        val accessSec = (accessM / WALK_SPEED_MPS).toLong()
        val firstDep = dayStartEpoch + firstRide.departure
        val leave = maxOf(departEpoch, firstDep - accessSec)
        legs += JourneyLeg.Walk(leave, leave + accessSec, accessM.toInt(), accessPath, null, day.stopIds[j.firstStop])

        for (leg in j.legs) {
            when (leg) {
                is RaptorLeg.Ride -> {
                    val trip = day.trips[tt.tripRef[leg.trip]]
                    legs += JourneyLeg.Ride(
                        departure = dayStartEpoch + leg.departure,
                        arrival = dayStartEpoch + leg.arrival,
                        tripId = trip.tripId,
                        routeId = trip.routeId,
                        headsign = trip.headsign,
                        fromStopId = day.stopIds[leg.fromStop],
                        toStopId = day.stopIds[leg.toStop],
                        stopCount = leg.alightPos - leg.boardPos,
                        stopIds = (leg.boardPos..leg.alightPos).map { day.stopIds[tt.stopAt(leg.route, it)] },
                        stopTimes = (leg.boardPos..leg.alightPos).map {
                            dayStartEpoch + tt.tripStart[leg.trip] + tt.offsetAt(leg.route, it)
                        },
                    )
                }
                is RaptorLeg.Transfer -> {
                    val start = legs.last().arrival
                    // Tra gli accessi delle due fermate, la coppia più vicina.
                    val path = nodesOf(leg.fromStop).mapNotNull { (a, ga) ->
                        val tree = graph.shortestFrom(a, 800.0, stairs)
                        nodesOf(leg.toStop).mapNotNull { (b, gb) -> tree.distanceTo(b)?.let { d -> (d + ga + gb) to { tree.pathTo(b).orEmpty() } } }
                            .minByOrNull { it.first }
                    }.minByOrNull { it.first }?.second?.invoke().orEmpty()
                    legs += JourneyLeg.Walk(
                        start, start + leg.seconds, (leg.seconds * WALK_SPEED_MPS).toInt(), path,
                        day.stopIds[leg.fromStop], day.stopIds[leg.toStop],
                    )
                }
            }
        }

        // Dall'ultima palina alla meta (l'albero parte dalla meta: il percorso va rovesciato).
        val lineE = walks.egressLine[j.lastStop]
        val egressPath: List<WalkStep>
        val egressM: Double
        if (lineE != null || walks.toTree == null) {
            egressPath = emptyList()
            egressM = lineE ?: 0.0
        } else {
            val (egressNode, egressD) = walks.toTree.nearest(j.lastStop) ?: (stopNode[j.lastStop] to stopNodeGap[j.lastStop])
            egressPath = walks.toTree.pathTo(egressNode).orEmpty().reversed().map { WalkStep(it.edge, it.toNode, it.fromNode) }
            egressM = egressD + walks.toGap
        }
        val start = legs.last().arrival
        legs += JourneyLeg.Walk(start, start + (egressM / WALK_SPEED_MPS).toLong(), egressM.toInt(), egressPath, day.stopIds[j.lastStop], null)
        return PlannedJourney(legs, j.rides)
    }
}
