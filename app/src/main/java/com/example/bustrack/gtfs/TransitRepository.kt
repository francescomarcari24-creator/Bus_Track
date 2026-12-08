package com.example.bustrack.gtfs

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Feed GTFS-Realtime pubblici di Roma Mobilità (aggiornati ogni ~30 s). */
object RomeFeeds {
    private const val BASE = "https://romamobilita.it/wp-content/uploads/shared/"
    const val TRIP_UPDATES = BASE + "rome_rtgtfs_trip_updates_feed.pb"
    const val VEHICLE_POSITIONS = BASE + "rome_rtgtfs_vehicle_positions_feed.pb"
    const val SERVICE_ALERTS = BASE + "rome_rtgtfs_service_alerts_feed.pb"
}

private const val TAG = "BusTrack"
/** Finestra del tabellone dei treni (sono meno frequenti dei bus). */
private const val TRAIN_WINDOW_SECONDS = 3 * 3600L
/** Quanto indietro guardare negli orari dei treni: un treno in ritardo non ancora partito resta in elenco. */
private const val TRAIN_LATE_SECONDS = 90 * 60L
/** Bus Cotral: corse programmate fino a un'ora fa, che il tempo reale può dare ancora in arrivo. */
private const val COTRAL_LATE_SECONDS = 60 * 60L
/** Id delle corse mostrate dal sito Cotral ma assenti dall'orario (vedi extraArrivals). */
const val COTRAL_EXTRA_PREFIX = "cotral-extra|"

class TransitRepository(private val context: Context) {

    @Volatile private var parser: GtfsRealtimeParser? = null
    @Volatile private var staticSeen: GtfsStaticDb? = null

    /**
     * Database statico condiviso da tutta l'app (vedi [GtfsStaticDb.shared]): dopo un aggiornamento
     * automatico del GTFS si passa al nuovo alla prima richiesta successiva.
     */
    suspend fun static(): GtfsStaticDb = withContext(Dispatchers.IO) {
        GtfsStaticDb.shared(context).also { db ->
            if (db !== staticSeen) {
                // Database cambiato: parser e cache legati al vecchio non valgono più.
                staticSeen = db
                parser = GtfsRealtimeParser(db)
                allStopsCache = null
            }
        }
    }

    private suspend fun parser(): GtfsRealtimeParser {
        val db = static()
        return parser?.takeIf { staticSeen === db } ?: GtfsRealtimeParser(db).also { parser = it }
    }

    suspend fun searchStops(query: String): List<Stop> =
        withContext(Dispatchers.IO) { static().searchStops(query) }

    suspend fun route(routeId: String): Route? =
        withContext(Dispatchers.IO) { static().route(routeId) }

    /** Partenze dal capolinea: del percorso tipico, o solo della [variant] se indicata (non tipica). */
    suspend fun departures(pattern: RoutePattern, date: java.time.LocalDate, variant: RouteVariant? = null): List<Departure> =
        withContext(Dispatchers.IO) {
            if (variant != null && !variant.main) return@withContext static().departuresOfVariant(variant, date)
            val first = pattern.stopIds.firstOrNull() ?: return@withContext emptyList()
            static().departuresFromFirstStop(pattern.routeId, pattern.directionId, first, date)
        }

    suspend fun searchRoutes(query: String): List<Route> =
        withContext(Dispatchers.IO) { static().searchRoutes(query) }

    suspend fun routePatterns(routeId: String): List<RoutePattern> =
        withContext(Dispatchers.IO) { static().routePatterns(routeId) }

    suspend fun routeVariants(pattern: RoutePattern): List<RouteVariant> =
        withContext(Dispatchers.IO) { static().routeVariants(pattern) }

    suspend fun stopsInOrder(stopIds: List<String>): List<Stop> =
        withContext(Dispatchers.IO) { static().stopsInOrder(stopIds) }

    @Volatile private var allStopsCache: List<Stop>? = null

    /** Tutte le fermate, lette una volta sola. */
    suspend fun allStops(): List<Stop> = allStopsCache ?: withContext(Dispatchers.IO) {
        static().allStops().also { allStopsCache = it }
    }

    suspend fun routeShapes(label: String): List<RouteShape> =
        withContext(Dispatchers.IO) { static().routeShapes(label) }

    suspend fun stopIdsForLine(label: String): Set<String> =
        withContext(Dispatchers.IO) { static().stopIdsForLine(label) }

    suspend fun routesForStop(stopId: String): List<Route> =
        withContext(Dispatchers.IO) { static().routesForStop(stopId) }

    /**
     * Prossimi arrivi alla fermata: previsioni live dove disponibili, altrimenti
     * orari programmati. Le corse presenti nel feed live sostituiscono il loro orario
     * programmato; se il feed non risponde si mostra solo l'orario programmato.
     */
    suspend fun arrivalsAt(
        stopId: String,
        nowEpochSeconds: Long = System.currentTimeMillis() / 1000,
        windowSeconds: Long = 2 * 3600,
    ): StopArrivals {
        val p = parser()
        val db = static()
        if (isTrainStationId(stopId)) return trainDeparturesAt(db, stopId, nowEpochSeconds, maxOf(windowSeconds, TRAIN_WINDOW_SECONDS))
        if (isCotralBusStopId(stopId)) return cotralBusArrivalsAt(db, stopId, nowEpochSeconds, maxOf(windowSeconds, TRAIN_WINDOW_SECONDS))
        return withContext(Dispatchers.IO) {
            val snapshot = runCatching { fetch(RomeFeeds.TRIP_UPDATES) { p.parseTripUpdates(it) }.departingAt(nowEpochSeconds) }
            val live = snapshot.map { s ->
                s.items.filter { it.stopId == stopId && it.time >= nowEpochSeconds - 60 }
            }
            val liveArrivals = live.getOrDefault(emptyList())
            val liveTrips = liveArrivals.mapTo(HashSet()) { it.tripId }
            // Orario programmato delle corse live (previsione meno ritardo), per scartare
            // i duplicati dell'orario che hanno un trip_id diverso da quello del feed live.
            val liveScheduled = liveArrivals.mapNotNull { a ->
                a.delaySeconds?.let { Triple(a.routeId, a.headsign, a.time - it) }
            }
            val allScheduled = db.scheduledArrivals(stopId, nowEpochSeconds - 60, nowEpochSeconds + windowSeconds)
            // Gruppi di servizio realmente in servizio per le linee di questa fermata, dalle corse
            // live di tutto il feed (non solo di questa fermata): servono a togliere gli orari fantasma.
            val routesHere = allScheduled.mapNotNullTo(HashSet()) { it.routeId }
            val liveTripsByRoute = snapshot.getOrNull()?.items.orEmpty()
                .filter { it.routeId in routesHere }
                .groupBy({ it.routeId!! }, { it.tripId })
            val serviceOf = db.serviceIds(liveTripsByRoute.values.flatten())
            val liveGroups = liveTripsByRoute.mapValues { (_, trips) ->
                trips.mapNotNullTo(HashSet()) { serviceOf[it]?.let(::serviceGroup) }
            }
            val scheduled = dropUntrackedSchedules(allScheduled, liveGroups)
                .filter { s ->
                    s.tripId !in liveTrips && liveScheduled.none { (route, headsign, time) ->
                        route == s.routeId && headsign == s.headsign && kotlin.math.abs(time - s.time) < 60
                    }
                }
            StopArrivals(
                arrivals = (liveArrivals + scheduled).sortedBy { it.time },
                realtimeAvailable = live.isSuccess,
                feedTimestamp = snapshot.getOrNull()?.feedTimestamp,
            )
        }
    }

    /**
     * Tabellone delle partenze di una stazione FL: orari programmati Trenitalia (corse che ripartono
     * dalla stazione) con ritardo e binario da ViaggiaTreno, abbinati per numero del treno. Un treno in
     * ritardo resta in elenco finché non parte (orario programmato + ritardo). Se ViaggiaTreno non
     * risponde restano gli orari programmati.
     */
    private suspend fun trainDeparturesAt(db: GtfsStaticDb, stopId: String, now: Long, windowSeconds: Long): StopArrivals =
        withContext(Dispatchers.IO) {
            val scheduled = db.scheduledArrivals(stopId, now - TRAIN_LATE_SECONDS, now + windowSeconds, limit = 150, departuresOnly = true)
            // Due richieste: i treni partiti poco fa (ancora in ritardo) e quelli dell'ora successiva;
            // ViaggiaTreno restituisce circa le due ore dopo l'orario chiesto, con un tetto di righe.
            // ViaggiaTreno conosce solo le stazioni FL: le ferrovie Cotral hanno solo gli orari programmati.
            val live = if (!isFlStationId(stopId)) null else runCatching {
                (ViaggiaTreno.departures(stopId, now - 30 * 60) + ViaggiaTreno.departures(stopId, now + 60 * 60))
                    .groupBy { it.trainNumber }
            }.onFailure { Log.w(TAG, "ViaggiaTreno non disponibile: ${it.message}") }
            val byNumber = live?.getOrNull()
            val arrivals = scheduled.mapNotNull { a ->
                val d = a.trainNumber?.let { n -> byNumber?.get(n) }
                    ?.minByOrNull { kotlin.math.abs(it.scheduled - a.time) }
                    ?.takeIf { kotlin.math.abs(it.scheduled - a.time) < 3600 }
                val delay = d?.takeIf { !it.notDeparted }?.delayMinutes
                val shown = a.copy(
                    time = a.time + (delay ?: 0) * 60L,
                    delaySeconds = delay?.times(60),
                    isRealtime = delay != null,
                    platform = d?.platform,
                    cancelled = d?.cancelled == true,
                )
                // Senza ritardo noto: solo i treni non ancora partiti secondo l'orario.
                shown.takeIf { it.time >= now - 60 && (delay != null || a.time >= now - 60) }
            }.sortedBy { it.time }.take(40)
            StopArrivals(arrivals = arrivals, realtimeAvailable = live?.isSuccess ?: true, feedTimestamp = null)
        }

    /**
     * Bus Cotral: orari programmati (finestra più lunga, passano di rado) con il tempo reale della
     * pagina "Bus in tempo reale" del sito Cotral ([CotralRealtime]), abbinato per orario e capolinea.
     * Un bus in ritardo resta in elenco finché non passa. Se il sito non risponde restano i programmati.
     */
    private suspend fun cotralBusArrivalsAt(db: GtfsStaticDb, stopId: String, now: Long, windowSeconds: Long): StopArrivals =
        withContext(Dispatchers.IO) {
            val scheduled = db.scheduledArrivals(stopId, now - COTRAL_LATE_SECONDS, now + windowSeconds, limit = 80)
            val code = db.stop(stopId)?.code ?: stopId.removePrefix("CB")
            var live = runCatching { CotralRealtime.passes(code) }
                .onFailure { Log.w(TAG, "Tempo reale Cotral non disponibile: ${it.message}") }
            // La pagina senza nessuna scheda è uguale per "nessun bus" e per una pagina che l'app non sa
            // più leggere: se nei prossimi 90 minuti c'erano almeno 3 corse in orario non si mostra
            // come tempo reale (meglio "programmato" che un tempo reale vuoto e sbagliato).
            if (live.getOrNull()?.isEmpty() == true && scheduled.count { it.time in now..now + 90 * 60 } >= 3) {
                Log.w(TAG, "Sito Cotral: nessuna scheda a $code ma ${scheduled.count { it.time in now..now + 90 * 60 }} corse in orario: pagina cambiata?")
                live = Result.failure(IOException("nessuna scheda"))
            }
            val arrivals = live.getOrNull()?.let { passes ->
                val last = db.endingAt(scheduled.map { it.tripId }, passes.mapNotNull { p -> p.destinationCode?.let { "CB$it" } })
                val applied = CotralRealtime.apply(scheduled, passes) { last[it] }
                applied + extraArrivals(db, stopId, CotralRealtime.extras(scheduled, passes, { last[it] }, now), now)
            } ?: scheduled
            StopArrivals(
                // Solo i passaggi non ancora avvenuti (all'orario previsto se c'è il tempo reale).
                arrivals = arrivals.filter { it.time >= now - 60 }
                    .sortedBy { it.time }.take(60),
                realtimeAvailable = live.isSuccess,
                feedTimestamp = null,
            )
        }

    /**
     * Corse del sito Cotral che non sono nell'orario: senza linea (la pagina non la scrive), con il
     * capolinea preso dal nome della sua palina e un id stabile tra un aggiornamento e l'altro.
     */
    private fun extraArrivals(db: GtfsStaticDb, stopId: String, passes: List<CotralRealtime.Pass>, now: Long): List<Arrival> =
        passes.mapNotNull { p ->
            val time = CotralRealtime.expectedEpoch(p, now) ?: return@mapNotNull null
            val dest = p.destinationCode?.let { db.stop("CB$it")?.name }
            Arrival(
                tripId = "$COTRAL_EXTRA_PREFIX$stopId|${p.scheduled}|${p.destinationCode}",
                routeId = null,
                routeLabel = "Cotral",
                headsign = dest?.let { "$it · corsa non in orario" } ?: "Corsa non in orario",
                stopId = stopId,
                time = time,
                delaySeconds = if (p.live) CotralRealtime.delayOf(p).toInt() else null,
                vehicleId = p.busNumber,
                isRealtime = p.live,
            )
        }

    /**
     * Tempo reale dei bus Cotral alle paline [stops] (dal sito Cotral, come nella pagina della palina):
     * per ogni corsa live trip_id → passaggio previsto (con ritardo e numero del bus). Le paline che
     * non rispondono si saltano.
     */
    suspend fun cotralBusLive(stops: Collection<String>, now: Long = System.currentTimeMillis() / 1000): Map<String, Arrival> {
        val db = static()
        val todo = stops.filter(::isCotralBusStopId).distinct()
        if (todo.isEmpty()) return emptyMap()
        return coroutineScope {
            todo.map { stop -> async { cotralBusArrivalsAt(db, stop, now, TRAIN_WINDOW_SECONDS) } }
                .flatMap { it.await().arrivals.filter { a -> a.isRealtime && a.delaySeconds != null } }
                .associateBy { "${it.tripId}|${it.stopId}" }
        }
    }

    /** Previsioni live di tutte le corse (feed TripUpdates), per seguire i mezzi di una navigazione. */
    suspend fun tripUpdates(): RealtimeSnapshot<Arrival> {
        val p = parser()
        // Bus fermi al capolinea in ritardo: partono adesso (vedi [Arrival.departingAt]).
        return withContext(Dispatchers.IO) {
            fetch(RomeFeeds.TRIP_UPDATES) { p.parseTripUpdates(it) }.departingAt(System.currentTimeMillis() / 1000)
        }
    }

    suspend fun vehiclePositions(): RealtimeSnapshot<VehiclePosition> {
        val p = parser()
        return withContext(Dispatchers.IO) { fetch(RomeFeeds.VEHICLE_POSITIONS) { p.parseVehiclePositions(it) } }
    }

    /**
     * Avvisi di Roma Mobilità più quelli Trenitalia sulle linee FL (infomobilità di ViaggiaTreno),
     * scaricati in parallelo. Se ViaggiaTreno non risponde restano quelli di Roma Mobilità; il
     * timestamp è sempre quello del feed di Roma Mobilità (serve a sapere quando riscaricarlo).
     */
    suspend fun serviceAlerts(): RealtimeSnapshot<ServiceAlert> = coroutineScope {
        val p = parser()
        val trains = async(Dispatchers.IO) { trenitaliaAlerts() }
        val rome = withContext(Dispatchers.IO) { fetch(RomeFeeds.SERVICE_ALERTS) { p.parseServiceAlerts(it) } }
        rome.copy(items = rome.items + trains.await())
    }

    private fun trenitaliaAlerts(): List<ServiceAlert> {
        fun page(regional: Boolean) = runCatching { ViaggiaTreno.infomobility(regional) }
            .onFailure { Log.w(TAG, "Infomobilità Trenitalia non disponibile: ${it.message}") }
            .getOrNull()
        val regional = page(regional = true)
        val general = page(regional = false)
        return runCatching { TrenitaliaAlerts.parse(regional, general) }
            .onFailure { Log.w(TAG, "Avvisi Trenitalia illeggibili: ${it.message}") }
            .getOrDefault(emptyList())
    }

    private fun <T> fetch(url: String, parse: (InputStream) -> T): T {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Accept", "application/x-protobuf, application/octet-stream")
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code da $url")
            val started = System.nanoTime()
            return conn.inputStream.buffered().use(parse).also {
                Log.d(TAG, "Scaricato ${url.substringAfterLast('/')} in ${(System.nanoTime() - started) / 1_000_000} ms")
            }
        } finally {
            conn.disconnect()
        }
    }
}
