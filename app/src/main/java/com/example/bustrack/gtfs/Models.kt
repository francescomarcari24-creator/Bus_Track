package com.example.bustrack.gtfs

/** Dati statici (dal GTFS statico, vedi tools/build_gtfs_db.py). */
data class Route(
    val id: String,
    val shortName: String?,
    val longName: String?,
    val type: Int,
    val agencyName: String?,
) {
    val label: String get() = shortName ?: longName ?: id
}

data class Stop(
    val id: String,
    val code: String?,
    val name: String,
    val lat: Double,
    val lon: Double,
) {
    /** Stazione ferroviaria (treni FL, Roma-Lido o Roma-Viterbo), non palina di Roma Mobilità. */
    val isTrainStation: Boolean get() = isTrainStationId(id)

    /** Sottotitolo della fermata: "Palina 70001" oppure "Stazione ferroviaria". */
    val kindLabel: String get() = stopKindLabel(id, code)
}

/**
 * Le stazioni FL hanno id "S" + codice RFI a 5 cifre (es. S08409 = Roma Termini, lo stesso codice di
 * ViaggiaTreno; vedi tools/build_trains_db.py); le paline di Roma Mobilità hanno id solo numerici.
 */
fun isFlStationId(stopId: String): Boolean =
    stopId.length == 6 && stopId[0] == 'S' && (1 until 6).all { stopId[it].isDigit() }

/** Stazioni delle ferrovie Cotral: id "RL_…" (Roma-Lido) e "RN_…" (Roma-Viterbo); vedi tools/build_cotral_db.py. */
fun isCotralStationId(stopId: String): Boolean = stopId.startsWith("RL_") || stopId.startsWith("RN_")

/** Fermate dei bus Cotral: "CB" + id di Cotral, che resta in `code` (vedi tools/build_cotral_bus_db.py). */
fun isCotralBusStopId(stopId: String): Boolean = stopId.startsWith("CB")

/** Linee dei bus Cotral: "CB" + codice della linea ("CBPI5" = PI5 Roma Ponte Mammolo - Tivoli). */
fun isCotralBusRouteId(routeId: String): Boolean = routeId.startsWith("CB")

/** Stazione ferroviaria: treni FL o ferrovie Cotral (tabellone delle partenze, icona del treno). */
fun isTrainStationId(stopId: String): Boolean = isFlStationId(stopId) || isCotralStationId(stopId)

/** Etichetta delle stazioni FL al posto di "Palina N" (anche nel dettaglio dei luoghi del navigatore). */
const val TRAIN_STATION_LABEL = "Stazione ferroviaria"

fun stopKindLabel(stopId: String, code: String?): String =
    when {
        isTrainStationId(stopId) -> TRAIN_STATION_LABEL
        isCotralBusStopId(stopId) -> "Palina Cotral ${code ?: stopId.removePrefix("CB")}"
        else -> "Palina ${code ?: stopId}"
    }

/** Linee dei treni regionali: "FL1"…"FL8" (vedi tools/build_trains_db.py). */
fun isFlRouteId(routeId: String): Boolean =
    routeId.length == 3 && routeId.startsWith("FL") && routeId[2].isDigit()

/** Ferrovie Cotral: Roma-Lido, Roma-Viterbo urbana ed extraurbana (vedi tools/build_cotral_db.py). */
val COTRAL_ROUTE_IDS = setOf("RL", "RV", "RVX")

/** Linee ferroviarie: treni FL e ferrovie Cotral (icona del treno nel navigatore). */
fun isTrainRouteId(routeId: String): Boolean = isFlRouteId(routeId) || routeId in COTRAL_ROUTE_IDS

/** Numero del treno dall'id della corsa FL ("FS12601_2" → "12601"); null per le corse di Roma Mobilità. */
fun trainNumberOf(tripId: String): String? =
    tripId.takeIf { it.startsWith("FS") }?.drop(2)?.substringBefore('_')?.takeIf { n -> n.isNotEmpty() && n.all { it.isDigit() } }

data class Trip(
    val id: String,
    val routeId: String,
    val headsign: String?,
    val directionId: Int?,
)

/** Percorso tipico di una linea in una direzione (dal GTFS statico). */
data class RoutePattern(
    val routeId: String,
    val directionId: Int,
    val headsign: String?,
    val stopIds: List<String>,
    /** Nome della prima fermata, per descrivere la direzione ("da ..."). */
    val fromStopName: String?,
)

/**
 * Variante del percorso di una linea in una direzione: una sequenza di fermate diversa da quella del
 * percorso tipico ([RoutePattern]), con la sua quota di corse.
 */
data class RouteVariant(
    val stopIds: List<String>,
    /** Quota delle corse della direzione che fanno questo percorso (0–1). */
    val share: Double,
    /** Sottoinsieme continuo del percorso tipico (corsa limitata); altrimenti percorso deviato. */
    val limited: Boolean,
    val fromStopName: String?,
    val toStopName: String?,
    /** Il percorso tipico stesso (primo dell'elenco). */
    val main: Boolean = false,
    /** Profili d'orario (trips.profile_id) delle corse che fanno questo percorso, per le partenze. */
    val profileIds: List<Long> = emptyList(),
)

/**
 * Percorsi di una direzione a partire dalle corse raggruppate per sequenza di fermate ([trips] =
 * sequenza → numero di corse): prima il percorso tipico [main], poi le varianti (al massimo [max],
 * dalla più frequente, scartate quelle sotto [minShare] delle corse). Vuoto se non ci sono varianti.
 * Funzione pura (test in `RouteVariantsTest`).
 */
fun routeVariants(
    main: List<String>,
    trips: Map<List<String>, Int>,
    stopName: (String) -> String?,
    minShare: Double = 0.01,
    max: Int = 6,
): List<RouteVariant> {
    val total = trips.values.sum().takeIf { it > 0 } ?: return emptyList()
    val variants = trips.entries
        .filter { (seq, _) -> seq.size >= 2 && seq != main }
        .map { (seq, n) -> seq to n.toDouble() / total }
        .filter { it.second >= minShare }
        .sortedByDescending { it.second }
        .take(max)
        .map { (seq, share) ->
            RouteVariant(
                stopIds = seq,
                share = share,
                limited = isContiguousPart(seq, main),
                fromStopName = stopName(seq.first()),
                toStopName = stopName(seq.last()),
            )
        }
    if (variants.isEmpty() || main.isEmpty()) return emptyList()
    val mainRoute = RouteVariant(
        stopIds = main,
        share = (trips[main] ?: 0).toDouble() / total,
        limited = false,
        fromStopName = stopName(main.first()),
        toStopName = stopName(main.last()),
        main = true,
    )
    return listOf(mainRoute) + variants
}

/** [part] compare tale e quale, di seguito, dentro [whole]. */
internal fun isContiguousPart(part: List<String>, whole: List<String>): Boolean {
    if (part.size > whole.size) return false
    var start = whole.indexOf(part.first())
    while (start >= 0 && start + part.size <= whole.size) {
        if (whole.subList(start, start + part.size) == part) return true
        val next = whole.subList(start + 1, whole.size).indexOf(part.first())
        start = if (next < 0) -1 else start + 1 + next
    }
    return false
}

/** Partenza programmata dal capolinea (prima fermata del percorso). */
data class Departure(
    val tripId: String,
    /** Epoch secondi. */
    val time: Long,
    val headsign: String?,
)

/** Tracciato di una linea in una direzione: coordinate in due array paralleli (lat, lon). */
class RouteShape(
    val routeId: String,
    val directionId: Int,
    val lat: DoubleArray,
    val lon: DoubleArray,
    /** true = tracciato principale (il più frequente); false = variante del percorso. */
    val main: Boolean = true,
)

/** Stato del mezzo rispetto a [VehiclePosition.currentStopId] (GTFS-RT VehicleStopStatus). */
enum class VehicleStopStatus { INCOMING_AT, STOPPED_AT, IN_TRANSIT_TO }

/** Arrivo a una fermata: previsione live (TripUpdates) oppure orario programmato. */
data class Arrival(
    val tripId: String,
    val routeId: String?,
    val routeLabel: String,
    val headsign: String?,
    val stopId: String,
    /** Orario previsto, epoch secondi. */
    val time: Long,
    /** Ritardo in secondi rispetto all'orario programmato (null se non fornito). */
    val delaySeconds: Int?,
    val vehicleId: String?,
    /** true = previsione dal feed live, false = orario programmato dal GTFS statico. */
    val isRealtime: Boolean = true,
    /** service_id GTFS della corsa (solo per gli orari programmati). */
    val serviceId: String? = null,
    /** Treni FL: numero del treno. */
    val trainNumber: String? = null,
    /** Treni FL: binario (effettivo se noto, altrimenti programmato; da ViaggiaTreno). */
    val platform: String? = null,
    /** Treni FL: corsa soppressa secondo ViaggiaTreno. */
    val cancelled: Boolean = false,
    /**
     * Partenza dal capolinea (prima fermata della corsa) ancora nel feed live: il bus non è partito.
     * Roma Mobilità toglie le fermate già passate, ma finché il bus aspetta al capolinea in ritardo
     * ne dà la partenza "adesso" (poche decine di secondi fa): vedi [departingAt].
     */
    val atTerminus: Boolean = false,
)

/** Oltre questo ritardo sull'orario del feed, una partenza dal capolinea non si considera più in attesa. */
const val TERMINUS_WAIT_MAX_SECONDS = 15 * 60L

/**
 * Bus ancora fermo al capolinea con la partenza prevista già trascorsa: parte "adesso", non è
 * passato (prima lo si toglieva dagli arrivi o lo si dava per perso appena partiva in ritardo).
 */
fun Arrival.departingAt(now: Long): Arrival =
    if (atTerminus && time < now && time >= now - TERMINUS_WAIT_MAX_SECONDS)
        copy(time = now, delaySeconds = delaySeconds?.plus((now - time).toInt()))
    else this

/** [departingAt] per tutte le previsioni del feed. */
fun RealtimeSnapshot<Arrival>.departingAt(now: Long): RealtimeSnapshot<Arrival> =
    copy(items = items.map { it.departingAt(now) })

/** Gruppo di servizio di un service_id di Roma: la parte prima del trattino ("0#57-4926" → "0#57"). */
fun serviceGroup(serviceId: String): String = serviceId.substringBefore('-')

/**
 * Toglie gli orari programmati "fantasma". Il GTFS di Roma a volte pubblica per la stessa linea
 * due servizi alternativi (es. linea 8, novembre 2026: `0#35` e `0#57`), ma i mezzi ne effettuano
 * uno solo. Se una linea ha corse live ([liveGroupsByRoute]: linea → gruppi di servizio delle sue
 * corse live), si tengono solo i programmati dei gruppi effettivamente in servizio; le linee senza
 * dati live restano com'erano.
 */
fun dropUntrackedSchedules(scheduled: List<Arrival>, liveGroupsByRoute: Map<String, Set<String>>): List<Arrival> =
    scheduled.filter { a ->
        val groups = a.routeId?.let { liveGroupsByRoute[it] }
        val service = a.serviceId
        groups.isNullOrEmpty() || service == null || serviceGroup(service) in groups
    }

data class StopArrivals(
    val arrivals: List<Arrival>,
    /** false se il feed live non era raggiungibile: si mostrano solo orari programmati. */
    val realtimeAvailable: Boolean,
    /** Timestamp del feed live usato (epoch secondi), per agganciare l'aggiornamento alla centrale. */
    val feedTimestamp: Long? = null,
)

/** Posizione di un mezzo, dal feed VehiclePositions. */
data class VehiclePosition(
    val vehicleId: String,
    val label: String?,
    val tripId: String?,
    val routeId: String?,
    val routeLabel: String,
    val headsign: String?,
    val directionId: Int?,
    val lat: Double,
    val lon: Double,
    val bearing: Float?,
    val currentStopId: String?,
    val currentStopName: String?,
    val currentStatus: VehicleStopStatus?,
    /** Epoch secondi dell'ultima posizione. */
    val timestamp: Long?,
)

/** Avviso di servizio, dal feed ServiceAlerts. */
data class ServiceAlert(
    val id: String,
    val header: String,
    val description: String?,
    val routeLabels: List<String>,
    val stopIds: List<String>,
    /** Periodi attivi (epoch secondi); null = aperto. */
    val activePeriods: List<Pair<Long?, Long?>>,
    /** Pagina o PDF con i dettagli (avvisi Trenitalia). */
    val url: String? = null,
) {
    /** true se l'avviso cita almeno una di queste linee (per numero) o fermate (per id). */
    fun concerns(routeLabels: Collection<String>, stopIds: Collection<String>): Boolean =
        routeLabels.any { it in this.routeLabels } || stopIds.any { it in this.stopIds }

    /**
     * Ricerca nella scheda Avvisi: numero di linea esatto (senza maiuscole/minuscole, così "6" non
     * trova il 64); da 3 caratteri anche nel titolo e nel testo (es. una via o una fermata).
     */
    fun matchesSearch(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        if (routeLabels.any { it.equals(q, ignoreCase = true) }) return true
        return q.length >= 3 && (header.contains(q, ignoreCase = true) || description?.contains(q, ignoreCase = true) == true)
    }

    fun isActiveAt(epochSeconds: Long): Boolean =
        activePeriods.isEmpty() || activePeriods.any { (start, end) ->
            (start == null || epochSeconds >= start) && (end == null || epochSeconds <= end)
        }

    /**
     * Validità da mostrare nella scheda dell'avviso, rispetto ad adesso ([now], epoch secondi):
     * «In vigore fino al 12/12», «Dal 10/12 al 12/12», «Il 9/12», con le date successive se ce ne
     * sono. Null senza periodi, per un avviso senza fine o con una fine lontana più di un anno.
     */
    fun validityLabel(now: Long, zone: java.time.ZoneId = java.time.ZoneId.of("Europe/Rome")): String? {
        fun day(epoch: Long) = java.time.Instant.ofEpochSecond(epoch).atZone(zone).toLocalDate()
        fun fmt(d: java.time.LocalDate) = "${d.dayOfMonth}/${d.monthValue}"
        // Preposizione articolata davanti alla data: «dal 10/12» ma «dall'8/12», «l'11/12».
        fun art(prep: String, d: java.time.LocalDate): String {
            val elided = d.dayOfMonth == 8 || d.dayOfMonth == 11
            val p = when (prep) {
                "il" -> if (elided) "l'" else "il "
                "dal" -> if (elided) "dall'" else "dal "
                "al" -> if (elided) "all'" else "al "
                else -> "$prep "
            }
            return p + fmt(d)
        }
        // Fine del periodo: l'ultimo secondo che vale (una fine a mezzanotte è del giorno prima).
        fun lastDay(end: Long) = day(end - 1)
        fun range(start: Long, end: Long): String {
            val a = day(start); val b = lastDay(end)
            return if (!b.isAfter(a)) art("il", a) else "${art("dal", a)} ${art("al", b)}"
        }
        val current = activePeriods.firstOrNull { (s, e) -> (s == null || now >= s) && (e == null || now <= e) }
        val next = activePeriods.filter { (s, _) -> s != null && s > now }.sortedBy { it.first }
        val far = now + 366L * 24 * 3600
        val nextText = next.firstOrNull()?.let { (s, e) ->
            if (e == null || e > far) art("dal", day(s!!)) else range(s!!, e)
        }
        val more = if (next.size > 1) " e altre date" else ""
        if (current != null) {
            val end = current.second ?: return null
            if (end > far) return null
            val head = "In vigore fino " + art("al", lastDay(end))
            return if (nextText != null) "$head · poi $nextText$more" else head
        }
        return nextText?.let { it.replaceFirstChar(Char::uppercase) + more }
    }
}

data class RealtimeSnapshot<T>(
    /** Timestamp dell'header del feed, epoch secondi. */
    val feedTimestamp: Long,
    val items: List<T>,
)
