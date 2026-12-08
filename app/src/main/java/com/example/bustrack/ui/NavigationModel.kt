package com.example.bustrack.ui

import android.app.Application
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.util.Log
import com.example.bustrack.gtfs.GtfsStaticDb
import com.example.bustrack.gtfs.Polyline
import com.example.bustrack.gtfs.Stop
import com.example.bustrack.gtfs.TransitRepository
import com.example.bustrack.gtfs.distanceMeters
import com.example.bustrack.routing.JourneyLeg
import com.example.bustrack.routing.PlannedJourney
import com.example.bustrack.routing.RoutePlanner
import com.example.bustrack.routing.RoutingEngine
import com.example.bustrack.routing.WalkInstruction
import com.example.bustrack.routing.WalkInstructions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import kotlin.coroutines.resume

enum class PlaceKind { MY_LOCATION, STOP, ADDRESS, HOME, WORK }

/** Luogo scelto come partenza o arrivo. */
data class Place(
    val name: String,
    val detail: String?,
    val lat: Double,
    val lon: Double,
    val kind: PlaceKind,
)

enum class PlaceField { FROM, TO }

/** Un tratto di un percorso pronto da mostrare (orari in epoch secondi). */
sealed interface LegView {
    val departure: Long
    val arrival: Long

    class Walk(
        override val departure: Long,
        override val arrival: Long,
        val meters: Int,
        val instructions: List<WalkInstruction>,
        /** Palina a cui porta (null = la meta). */
        val toStop: Stop?,
        val lat: DoubleArray,
        val lon: DoubleArray,
    ) : LegView

    class Ride(
        override val departure: Long,
        override val arrival: Long,
        val tripId: String,
        val routeId: String,
        val label: String,
        val headsign: String?,
        val from: Stop,
        val to: Stop,
        val stopCount: Int,
        val lat: DoubleArray,
        val lon: DoubleArray,
        /** Tutte le fermate del tratto, dalla salita alla discesa, e i loro orari (epoch secondi). */
        val stops: List<Stop> = listOf(from, to),
        val stopTimes: LongArray = longArrayOf(departure, arrival),
    ) : LegView
}

fun LegView.lat(): DoubleArray = when (this) { is LegView.Walk -> lat; is LegView.Ride -> lat }
fun LegView.lon(): DoubleArray = when (this) { is LegView.Walk -> lon; is LegView.Ride -> lon }

class JourneyView(val legs: List<LegView>, val rides: Int, val walkMeters: Int, val origin: Place, val destination: Place) {
    val departure: Long get() = legs.first().departure
    val arrival: Long get() = legs.last().arrival
    val key: String = legs.joinToString("|") { "${it.departure}-${(it as? LegView.Ride)?.tripId}" }
}

sealed interface PlanStatus {
    data object Idle : PlanStatus
    data object Locating : PlanStatus
    data object Preparing : PlanStatus
    data object Searching : PlanStatus
    /** [live] = orari corretti con i ritardi live e senza corse fantasma. */
    data class Ready(val journeys: List<JourneyView>, val live: Boolean = false) : PlanStatus
    data class Failed(val message: String) : PlanStatus
}

data class NavigationState(
    val suggestions: List<Place> = emptyList(),
    /** Campo a cui si riferiscono i suggerimenti. */
    val suggestField: PlaceField? = null,
    val searchingPlaces: Boolean = false,
    /** null = posizione attuale. */
    val origin: Place? = null,
    val destination: Place? = null,
    val plan: PlanStatus = PlanStatus.Idle,
    /** Navigazione in corso. */
    val active: JourneyView? = null,
    /** Orari live delle corse della navigazione, per "tripId|stopId" (epoch secondi). */
    val live: Map<String, Long> = emptyMap(),
    /** Dove si è nel percorso, dalla posizione (null finché non arriva una posizione). */
    val progress: NavProgress? = null,
    /** Ultimo ricalcolo automatico del percorso durante il viaggio. */
    val reroute: RerouteNotice? = null,
    /** Fermata presso cui si trova il mezzo di ogni corsa della navigazione (trip_id → nome), dal feed. */
    val vehicleAt: Map<String, String> = emptyMap(),
    /** Coincidenza a rischio per i ritardi e alternativa proposta (null: nessun rischio). */
    val planB: PlanB? = null,
    /** Ora dell'ultimo aggiornamento degli orari live della navigazione (epoch secondi). */
    val liveAt: Long? = null,
)

/**
 * Piano B: con i dati live il mezzo [missedLabel] non si fa più in tempo a prenderlo ([reason]);
 * [journey] è il viaggio con la stessa prima parte e, dalla fermata del cambio, l'alternativa
 * migliore (null se non ce n'è). [key] identifica il rischio, per non riproporre lo stesso.
 */
data class PlanB(val key: String, val reason: String, val missedLabel: String, val journey: JourneyView?)

/**
 * Tratto in corso ([leg], indice in [JourneyView.legs]); se a piedi, metri che mancano alla sua fine;
 * se in mezzo, indice in [LegView.Ride.stops] dell'ultima fermata raggiunta (non si torna indietro).
 */
data class NavProgress(val leg: Int, val remainingMeters: Int?, val rideStop: Int? = null)

/**
 * Prossimo cambio a rischio dal tratto [from] in poi: (indice del mezzo prima, indice del mezzo dopo,
 * arrivo previsto del primo) se l'arrivo previsto più i tratti a piedi in mezzo (o [minTransferSec]
 * se si cambia alla stessa fermata, come nel calcolo dei percorsi) supera la partenza prevista del
 * secondo, ma con gli orari programmati bastava. [live]: orari live
 * per "tripId|stopId". Si guarda solo il primo cambio ancora da fare.
 */
fun connectionRisk(legs: List<LegView>, from: Int, live: Map<String, Long>, minTransferSec: Long = 60): Triple<Int, Int, Long>? {
    val i = (from until legs.size).firstOrNull { legs[it] is LegView.Ride } ?: return null
    val j = (i + 1 until legs.size).firstOrNull { legs[it] is LegView.Ride } ?: return null
    val a = legs[i] as LegView.Ride
    val b = legs[j] as LegView.Ride
    val walk = (i + 1 until j).sumOf { legs[it].arrival - legs[it].departure }
    val need = walk + if (j == i + 1) minTransferSec else 0
    val arrA = live["${a.tripId}|${a.to.id}"] ?: a.arrival
    val depB = live["${b.tripId}|${b.from.id}"] ?: b.departure
    val plannedOk = a.arrival + need <= b.departure + 30
    return if (plannedOk && arrA + need > depB) Triple(i, j, arrA) else null
}

/**
 * Quando viaggiare: adesso, in partenza a un'ora data o in arrivo entro un'ora data ([epoch], epoch
 * secondi). Con [ARRIVE] i percorsi indicano a che ora uscire.
 */
data class TimeChoice(val mode: Mode = Mode.NOW, val epoch: Long = 0L) {
    enum class Mode { NOW, DEPART, ARRIVE }
    val isNow: Boolean get() = mode == Mode.NOW
}

/** Percorso ricalcolato alle [at] (epoch secondi) per il motivo [reason]. */
data class RerouteNotice(val at: Long, val reason: String)

/**
 * Logica della scheda Nav: suggerimenti dei luoghi (fermate dal GTFS e indirizzi dal geocoder di
 * Android, limitati all'area di Roma), calcolo dei percorsi con [RoutingEngine] e dati live della
 * navigazione in corso.
 */
class NavigationModel(
    private val app: Application,
    private val scope: CoroutineScope,
    private val repo: TransitRepository,
) {
    private val settings = com.example.bustrack.settings.AppSettings.get(app)
    /** Preferenze sul percorso (salvate). */
    val options: StateFlow<com.example.bustrack.routing.PlanOptions> = settings.routeOptions

    /**
     * Cambia le preferenze e, se c'è già una meta, ricalcola i percorsi. Vale anche a navigazione
     * avviata: la navigazione si chiude e si torna all'elenco dei percorsi, ricalcolato.
     */
    fun setOptions(value: com.example.bustrack.routing.PlanOptions) {
        settings.setRouteOptions(value)
        if (_state.value.destination != null) {
            _state.update { it.copy(active = null, live = emptyMap(), progress = null, reroute = null) }
            plan()
        }
    }

    private val _time = MutableStateFlow(TimeChoice())
    /** Orario di partenza o di arrivo scelto (non salvato: riaprendo l'app si torna ad "adesso"). */
    val time: StateFlow<TimeChoice> = _time

    /** Cambia l'orario e, se c'è già una meta, ricalcola (come per le preferenze). */
    fun setTime(value: TimeChoice) {
        if (value == _time.value) return
        _time.value = value
        if (_state.value.destination != null) {
            _state.update { it.copy(active = null, live = emptyMap(), progress = null, reroute = null) }
            plan()
        }
    }

    private val _state = MutableStateFlow(NavigationState(active = ActiveJourneyStore.load(app)))
    val state: StateFlow<NavigationState> = _state

    init {
        // La navigazione in corso si salva su disco a ogni cambio (avvio, ricalcolo, fine): se il
        // sistema chiude l'app, riaprendola si riprende da dove si era.
        scope.launch {
            var saved = _state.value.active
            _state.collect { s ->
                if (s.active !== saved) {
                    saved = s.active
                    withContext(Dispatchers.IO) { ActiveJourneyStore.save(app, s.active) }
                }
            }
        }
    }

    /**
     * Torna alla pagina iniziale della scheda Nav (tasto "Nav" della barra): toglie arrivo,
     * partenza scelta, percorsi e suggerimenti. Una navigazione in corso resta.
     */
    fun resetSearch() {
        suggestJob?.cancel()
        planJob?.cancel()
        _state.update {
            it.copy(
                origin = null, destination = null, plan = PlanStatus.Idle,
                suggestions = emptyList(), suggestField = null, searchingPlaces = false,
            )
        }
    }

    /** Ultimi luoghi scelti (pannello "Ricerche recenti" dei campi). */
    val recents = NavRecents.get(app)

    /** Viaggi fatti spesso (proposti nel pannello della meta). */
    val frequent = NavFrequent.get(app)

    /** Viaggio frequente scelto: partenza (o posizione attuale) e meta, poi il calcolo. */
    fun useTrip(trip: FrequentTrip) = route(trip.from, trip.to)

    /** Al prossimo calcolo riuscito parte la navigazione col primo percorso ("Avvia navigazione" dei promemoria). */
    @Volatile private var startWhenReady = false

    /**
     * Partenza [origin] (null = posizione attuale) e meta [dest], poi il calcolo (chiude un'eventuale
     * navigazione); con [start] la navigazione parte da sola col primo percorso trovato.
     */
    fun route(origin: Place?, dest: Place, start: Boolean = false) {
        startWhenReady = start
        suggestJob?.cancel()
        _state.update {
            it.copy(
                origin = origin, destination = dest, active = null, live = emptyMap(), progress = null, reroute = null,
                suggestions = emptyList(), suggestField = null, searchingPlaces = false,
            )
        }
        plan()
    }

    private val _shortcuts = MutableStateFlow<List<Place>>(emptyList())
    /**
     * Casa e Lavoro da proporre come mete: quelli impostati, tranne quello entro 500 m dalla
     * posizione attuale (a casa si propone solo il lavoro e viceversa; altrove entrambi).
     * Vedi [refreshShortcuts].
     */
    val shortcuts: StateFlow<List<Place>> = _shortcuts

    init {
        // Cambiando Casa o Lavoro nelle impostazioni le scorciatoie si aggiornano.
        scope.launch {
            kotlinx.coroutines.flow.combine(settings.homePlace, settings.workPlace) { _, _ -> }.collect { refreshShortcuts() }
        }
    }

    /** Ricalcola le scorciatoie Casa/Lavoro con la posizione attuale (se nota da poco). */
    fun refreshShortcuts() {
        scope.launch {
            val all = listOfNotNull(
                settings.homePlace.value?.copy(name = "Casa", kind = PlaceKind.HOME, detail = settings.homePlace.value?.name),
                settings.workPlace.value?.copy(name = "Lavoro", kind = PlaceKind.WORK, detail = settings.workPlace.value?.name),
            )
            if (all.isEmpty()) {
                _shortcuts.value = emptyList()
                return@launch
            }
            val here = runCatching { app.currentLocation(maxAgeMs = 300_000, timeoutMs = 5_000) }.getOrNull()
            _shortcuts.value = all.filter { p ->
                here == null || distanceMeters(here.latitude, here.longitude, p.lat, p.lon) > SHORTCUT_NEAR_M
            }
        }
    }

    /** Fermate e indirizzi che corrispondono a [query] (per scegliere Casa e Lavoro nelle impostazioni). */
    suspend fun searchPlaces(query: String): List<Place> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val stops = runCatching { repo.searchStops(q) }.getOrDefault(emptyList()).take(4).map {
            Place(it.name, it.kindLabel, it.lat, it.lon, PlaceKind.STOP)
        }
        val places = geocode(q).filter { p -> stops.none { distanceMeters(it.lat, it.lon, p.lat, p.lon) < 30 } }
        return places + stops
    }

    /**
     * Navigazione diretta verso [place] (es. una fermata aperta dalla Home): chiude un'eventuale
     * navigazione in corso, imposta l'arrivo e calcola i percorsi dalla partenza scelta.
     */
    fun navigateTo(place: Place, start: Boolean = false) {
        startWhenReady = start
        suggestJob?.cancel()
        recents.add(place)
        _state.update {
            it.copy(
                destination = place, active = null, live = emptyMap(), progress = null, reroute = null,
                suggestions = emptyList(), suggestField = null, searchingPlaces = false,
            )
        }
        plan()
    }
    private var suggestJob: Job? = null
    private var planJob: Job? = null

    /** Quando è finito l'ultimo calcolo (ms), per ricalcolare i risultati vecchi ([refreshIfStale]). */
    @Volatile private var plannedAtMs = 0L

    /**
     * Risultati dalla posizione attuale ormai vecchi (più di [STALE_PLAN_MS]): si ricalcolano, quindi
     * rimisurando la posizione. Lo chiama la scheda Nav quando torna visibile o l'app torna in primo
     * piano: chi si è spostato nel frattempo non vede percorsi dal punto di prima.
     */
    fun refreshIfStale() {
        val s = _state.value
        if (s.active != null || s.origin != null || s.destination == null) return
        if (s.plan !is PlanStatus.Ready && s.plan !is PlanStatus.Failed) return
        if (planJob?.isActive == true) return
        if (System.currentTimeMillis() - plannedAtMs < STALE_PLAN_MS) return
        Log.d(TAG, "Risultati vecchi dalla posizione attuale: ricalcolo")
        plan()
    }

    /** Carica in anticipo grafo pedonale e orari del giorno (non fa nulla se sono già pronti). */
    fun prepareEngine() {
        scope.launch { runCatching { RoutingEngine.prepare(app) }.onFailure { Log.e(TAG, "Motore percorsi", it) } }
    }

    /** Testo scritto in un campo: la scelta fatta prima per quel campo non vale più; nuovi suggerimenti. */
    fun query(field: PlaceField, text: String) {
        suggestJob?.cancel()
        startWhenReady = false // l'utente cambia il viaggio: niente partenza automatica
        _state.update { s ->
            when (field) {
                PlaceField.FROM -> if (s.origin?.name != text) s.copy(origin = null) else s
                PlaceField.TO -> if (s.destination?.name != text) s.copy(destination = null, plan = PlanStatus.Idle) else s
            }
        }
        val q = text.trim()
        if (q.length < 2) {
            _state.update { it.copy(suggestions = emptyList(), suggestField = field, searchingPlaces = false) }
            return
        }
        suggestJob = scope.launch {
            delay(250)
            _state.update { it.copy(suggestField = field, searchingPlaces = true) }
            val stops = runCatching { repo.searchStops(q) }.getOrDefault(emptyList()).take(5).map {
                Place(it.name, it.kindLabel, it.lat, it.lon, PlaceKind.STOP)
            }
            _state.update { it.copy(suggestions = stops, suggestField = field) }
            // Indirizzi e luoghi dopo le fermate: arrivano più tardi e non spostano le righe già viste.
            val places = geocode(q).filter { p -> stops.none { distanceMeters(it.lat, it.lon, p.lat, p.lon) < 30 } }
            _state.update { it.copy(suggestions = stops + places, suggestField = field, searchingPlaces = false) }
        }
    }

    /** Luogo scelto da un suggerimento ([place] null = posizione attuale, solo per la partenza). */
    fun choose(field: PlaceField, place: Place?) {
        suggestJob?.cancel()
        startWhenReady = false // l'utente cambia il viaggio: niente partenza automatica
        place?.let(recents::add)
        _state.update {
            val s = it.copy(suggestions = emptyList(), suggestField = null, searchingPlaces = false)
            when (field) {
                PlaceField.FROM -> s.copy(origin = place)
                PlaceField.TO -> s.copy(destination = place)
            }
        }
        plan()
    }

    fun clearSuggestions() {
        suggestJob?.cancel()
        _state.update { it.copy(suggestions = emptyList(), suggestField = null, searchingPlaces = false) }
    }

    /** Calcola i percorsi da partenza (o posizione attuale) ad arrivo, in partenza adesso. */
    fun plan() {
        val dest = _state.value.destination ?: return
        planJob?.cancel()
        planJob = scope.launch {
            try {
                val origin = _state.value.origin ?: run {
                    // Senza partenza scelta: a ogni ricerca si rimisura la posizione (mai quella di
                    // una ricerca precedente). Se adesso non arriva, l'ultima nota col suo orario.
                    _state.update { it.copy(plan = PlanStatus.Locating) }
                    val fix = runCatching { app.freshLocation() }.getOrNull()
                        ?.takeIf { it.fresh || System.currentTimeMillis() - it.location.time < SAVED_LOCATION_MAX_MS }
                    if (fix != null) {
                        val loc = fix.location
                        val name = if (fix.fresh) "La tua posizione" else {
                            val hhmm = java.time.Instant.ofEpochMilli(loc.time).atZone(ROME).toLocalTime()
                                .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                            "La tua posizione delle $hhmm"
                        }
                        Place(name, null, loc.latitude, loc.longitude, PlaceKind.MY_LOCATION)
                    } else {
                        // Nessuna posizione adesso (GPS lento, al chiuso): l'ultima trovata dall'app, se
                        // è di oggi, col suo orario nel nome perché si veda da dove si parte.
                        val saved = app.lastSavedLocation()
                            ?.takeIf { System.currentTimeMillis() - it.timeMs < SAVED_LOCATION_MAX_MS }
                        if (saved == null) {
                            fail("Non trovo la tua posizione: attiva la localizzazione oppure scegli la partenza.")
                            return@launch
                        }
                        val hhmm = java.time.Instant.ofEpochMilli(saved.timeMs).atZone(ROME).toLocalTime()
                            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
                        Place("La tua posizione delle $hhmm", null, saved.lat, saved.lon, PlaceKind.MY_LOCATION)
                    }
                }
                _state.update { it.copy(plan = PlanStatus.Preparing) }
                val status = compute(origin, dest, _time.value) { _state.update { it.copy(plan = PlanStatus.Searching) } }
                plannedAtMs = System.currentTimeMillis()
                _state.update { it.copy(plan = status) }
                if (startWhenReady) {
                    startWhenReady = false
                    (status as? PlanStatus.Ready)?.journeys?.firstOrNull()?.let { startNavigation(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Calcolo del percorso", e)
                fail("Errore nel calcolo del percorso.")
            }
        }
    }

    /**
     * Percorso consigliato da [origin] a [dest] per arrivare entro [epoch] (promemoria per uscire):
     * quello che parte più tardi, con i dati live se l'arrivo è entro qualche ora.
     */
    suspend fun journeyArrivingBy(origin: Place, dest: Place, epoch: Long): JourneyView? =
        (compute(origin, dest, TimeChoice(TimeChoice.Mode.ARRIVE, epoch)) as? PlanStatus.Ready)?.journeys
            ?.filter { it.arrival <= epoch }?.maxByOrNull { it.departure }

    /** Percorso consigliato da [origin] a [dest] in partenza adesso (per il widget "Verso casa"). */
    suspend fun bestJourney(origin: Place, dest: Place): JourneyView? =
        (compute(origin, dest) as? PlanStatus.Ready)?.journeys?.firstOrNull()

    /**
     * Percorsi da [origin] a [dest] secondo [time] (adesso, se non indicato), con i dati live se
     * raggiungibili e se l'orario è vicino ad adesso (più in là i ritardi di ora non valgono).
     */
    private suspend fun compute(origin: Place, dest: Place, time: TimeChoice = TimeChoice(), onSearching: () -> Unit = {}): PlanStatus {
        val now = System.currentTimeMillis() / 1000
        val at = if (time.isNow) now else time.epoch
        val arriveBy = time.mode == TimeChoice.Mode.ARRIVE
        // Giorno degli orari: quello della partenza, o dell'arrivo (le corse dopo mezzanotte del giorno
        // prima sono comprese negli orari di ogni giorno).
        val date = java.time.Instant.ofEpochSecond(at).atZone(ROME).toLocalDate()
        // Dati live solo se il viaggio è entro un'ora circa da adesso.
        val useLive = time.isNow || (if (arriveBy) at - now < 3 * 3600 else kotlin.math.abs(at - now) < 3600)
        // Previsioni live scaricate intanto che si preparano gli orari.
        val liveJob = if (useLive) scope.async { withTimeoutOrNull(8_000) { runCatching { repo.tripUpdates() }.getOrNull() } } else null
        val planner = RoutingEngine.prepare(app, date)
        onSearching()
        var live = liveJob?.await()?.let { snapshot -> liveInfo(snapshot.items, now) }
        suspend fun plan(l: com.example.bustrack.routing.LiveInfo?) = withContext(Dispatchers.Default) {
            planner.plan(origin.lat, origin.lon, dest.lat, dest.lon, at, options.value, l, arriveBy)
        }
        var result = plan(live)
        // Ritardi dei treni (ViaggiaTreno): solo per le stazioni dove si sale sui treni proposti. Un
        // ritardo può solo peggiorare un treno, quindi un percorso senza treni resta valido; col
        // ricalcolo può comparire un treno da un'altra stazione: si controlla anche quella (max 2 giri).
        if (useLive) {
            val trains = TrainLive()
            for (round in 0 until 2) {
                val boardings = (result as? RoutePlanner.Result.Journeys)?.journeys.orEmpty()
                    .flatMap { it.legs }.filterIsInstance<JourneyLeg.Ride>()
                    .filter { com.example.bustrack.gtfs.trainNumberOf(it.tripId) != null }
                    .map { it.fromStopId to it.departure }
                if (!trains.fetch(boardings)) break
                live = (live ?: com.example.bustrack.routing.LiveInfo(emptyMap(), emptySet()))
                    .withTrains(trains.delays, trains.cancelled)
                result = plan(live)
            }
            // Bus Cotral: tempo reale dalle paline di salita (sito Cotral). Come per i treni, un ritardo
            // può solo peggiorare la corsa; col ricalcolo può comparire un'altra palina (max 2 giri).
            val asked = HashSet<String>()
            val cotral = HashMap<String, Int>()
            for (round in 0 until 2) {
                val stops = (result as? RoutePlanner.Result.Journeys)?.journeys.orEmpty()
                    .flatMap { it.legs }.filterIsInstance<JourneyLeg.Ride>()
                    .filter { com.example.bustrack.gtfs.isCotralBusRouteId(it.routeId) }
                    .map { it.fromStopId }.filter { it !in asked }.distinct().take(MAX_COTRAL_STOPS)
                if (stops.isEmpty()) break
                asked += stops
                val found = withTimeoutOrNull(8_000) { runCatching { repo.cotralBusLive(stops, now) }.getOrNull() } ?: break
                var changed = false
                for (a in found.values) {
                    val d = a.delaySeconds ?: continue
                    if (cotral.put(a.tripId, d) != d && d != 0) changed = true
                }
                Log.d(TAG, "Tempo reale Cotral: ${found.size} passaggi live a ${stops.size} paline, ${cotral.count { it.value != 0 }} in ritardo")
                if (!changed) break
                live = (live ?: com.example.bustrack.routing.LiveInfo(emptyMap(), emptySet())).withDelays(cotral)
                result = plan(live)
            }
        }
        val whenText = when (time.mode) {
            TimeChoice.Mode.NOW -> "in partenza adesso"
            TimeChoice.Mode.DEPART -> "in partenza a quell'ora"
            TimeChoice.Mode.ARRIVE -> "per arrivare entro quell'ora"
        }
        return when (result) {
            RoutePlanner.Result.OffNetwork -> PlanStatus.Failed("Partenza o arrivo fuori dalla zona coperta (Roma).")
            RoutePlanner.Result.NoRoute -> PlanStatus.Failed(
                if (options.value == com.example.bustrack.routing.PlanOptions()) "Nessun percorso trovato $whenText."
                else "Nessun percorso trovato $whenText con le preferenze scelte."
            )
            is RoutePlanner.Result.Journeys ->
                PlanStatus.Ready(withContext(Dispatchers.IO) { result.journeys.map { toView(it, origin, dest) } }, live = live != null)
        }
    }

    /**
     * Ritardi e soppressioni dei treni da ViaggiaTreno, raccolti dai tabelloni delle partenze delle
     * stazioni di salita (ogni stazione una volta sola, al massimo [MAX_STATIONS] per giro).
     */
    private class TrainLive {
        val delays = HashMap<String, Int>()
        val cancelled = HashSet<String>()
        private val asked = HashSet<String>()

        /** Scarica i tabelloni di [boardings] (stazione, orario di salita) non ancora visti; true se è cambiato qualcosa. */
        suspend fun fetch(boardings: List<Pair<String, Long>>): Boolean {
            val todo = boardings.filter { it.first !in asked }.distinctBy { it.first }.take(MAX_STATIONS)
            if (todo.isEmpty()) return false
            asked += todo.map { it.first }
            val boards = withTimeoutOrNull(6_000) {
                kotlinx.coroutines.coroutineScope {
                    todo.map { (station, dep) ->
                        async(Dispatchers.IO) {
                            runCatching { com.example.bustrack.gtfs.ViaggiaTreno.departures(station, dep - 30 * 60) }
                                .onFailure { Log.w(TAG, "ViaggiaTreno non disponibile per $station: ${it.message}") }
                                .getOrDefault(emptyList())
                        }
                    }.map { it.await() }
                }
            } ?: return false
            var changed = false
            for (d in boards.flatten()) {
                if (d.cancelled && cancelled.add(d.trainNumber)) changed = true
                val sec = (d.delayMinutes ?: continue) * 60
                if (delays.put(d.trainNumber, sec) != sec && sec != 0) changed = true
            }
            Log.d(TAG, "Ritardi dei treni: ${delays.count { it.value != 0 }} in ritardo, ${cancelled.size} soppressi")
            return changed
        }

        companion object { const val MAX_STATIONS = 3 }
    }

    /**
     * Ritardo attuale di ogni corsa nel feed: quello della prossima fermata non ancora passata
     * (le previsioni più lontane sono meno affidabili); più l'elenco di tutte le corse del feed.
     */
    private fun liveInfo(items: List<com.example.bustrack.gtfs.Arrival>, now: Long): com.example.bustrack.routing.LiveInfo {
        val delays = HashMap<String, Int>()
        for ((tripId, list) in items.groupBy { it.tripId }) {
            val next = list.filter { it.time >= now - 60 }.minByOrNull { it.time } ?: continue
            next.delaySeconds?.let { delays[tripId] = it }
        }
        return com.example.bustrack.routing.LiveInfo(delays, items.mapTo(HashSet()) { it.tripId })
    }

    private fun fail(message: String) = _state.update { it.copy(plan = PlanStatus.Failed(message)) }

    fun startNavigation(journey: JourneyView, record: Boolean = true) {
        if (record) frequent.record(journey.origin, journey.destination)
        offRouteFixes = 0
        lateFixes = 0
        walkSpeed = null
        walkSamples = 0
        planBKey = null
        _state.update { it.copy(active = journey, live = emptyMap(), progress = null, reroute = null, planB = null, liveAt = null) }
    }

    fun stopNavigation() {
        planBKey = null
        _state.update { it.copy(active = null, live = emptyMap(), progress = null, reroute = null, planB = null) }
    }

    /** Usa il piano B proposto: stessa prima parte del viaggio, poi l'alternativa. */
    fun usePlanB() {
        val now = System.currentTimeMillis() / 1000
        _state.update { s ->
            val alt = s.planB?.journey ?: return@update s
            s.copy(active = alt, planB = null, reroute = RerouteNotice(now, "piano B, coincidenza col ${s.planB.missedLabel} persa"))
        }
    }

    /** Ignora il piano B (non si ripropone per lo stesso rischio). */
    fun dismissPlanB() = _state.update { it.copy(planB = null) }

    // ---- Posizione durante il viaggio e ricalcolo ----

    private var offRouteFixes = 0
    private var lastRerouteAt = 0L
    private var rerouting = false

    /**
     * Segue la posizione finché la coroutine è attiva (la chiama l'app mentre è in primo piano e
     * c'è una navigazione): aggiorna il tratto in corso e, se serve, ricalcola il percorso.
     */
    suspend fun track() {
        app.locationUpdates().collect(::onLocation)
    }

    /** Nuova posizione (dal servizio della navigazione). */
    fun onLocation(loc: Location) {
        val journey = _state.value.active ?: return
        val accuracy = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 30.0
        // Al chiuso la precisione è spesso scarsa: fino a 200 m serve per seguire il passo in corso,
        // ma per ricalcolare il percorso (sotto) serve una posizione entro 50 m.
        if (accuracy > 200) return
        val now = System.currentTimeMillis() / 1000
        // Tratto in corso: il più vicino tra quello attuale e i due successivi (non si torna indietro,
        // e non si salta lontano solo perché la strada incrocia un tratto di molto dopo).
        val from = _state.value.progress?.leg ?: 0
        var leg = from
        var proj = projectOnPolyline(loc.latitude, loc.longitude, journey.legs[from].lat(), journey.legs[from].lon())
        for (i in from + 1..minOf(from + 2, journey.legs.lastIndex)) {
            val p = projectOnPolyline(loc.latitude, loc.longitude, journey.legs[i].lat(), journey.legs[i].lon())
            if (p.distance < proj.distance - 5) { leg = i; proj = p }
        }
        val current = journey.legs[leg]
        val remaining = if (current is LegView.Walk) (proj.length - proj.along).coerceAtLeast(0.0).toInt() else null
        val rideStop = (current as? LegView.Ride)?.let { r ->
            val previous = _state.value.progress?.takeIf { it.leg == leg }?.rideStop
            rideStopFor(journey, leg, r, loc, accuracy, previous, now)
        }
        _state.update { if (it.active === journey) it.copy(progress = NavProgress(leg, remaining, rideStop)) else it }
        lastLocation = loc
        // Velocità a piedi misurata (media mobile), per stimare se si arriva in tempo alla palina.
        val speed = if (loc.hasSpeed()) loc.speed.toDouble() else null
        if (current is LegView.Walk && speed != null && speed in 0.5..3.0 && accuracy <= 50) {
            walkSpeed = walkSpeed?.let { it * 0.8 + speed * 0.2 } ?: speed
            walkSamples++
        }

        // Fuori strada: a piedi e lontani dal percorso per due posizioni di fila.
        val tolerance = maxOf(50.0, accuracy * 1.5)
        offRouteFixes = when {
            accuracy > 50 -> offRouteFixes // troppo imprecisa per dire che si è fuori strada
            current is LegView.Walk && proj.distance > tolerance -> offRouteFixes + 1
            else -> 0
        }
        // Mezzo perso: è partito (orario live se c'è) da più di un minuto e mezzo e si è ancora a piedi
        // o fermi alla palina di salita.
        val ride = when {
            current is LegView.Ride && proj.along < 60 -> current
            current is LegView.Walk -> journey.legs.getOrNull(leg + 1) as? LegView.Ride
            else -> null
        }
        val liveDep = ride?.let { _state.value.live["${it.tripId}|${it.from.id}"] }
        val dep = liveDep ?: ride?.departure
        // In movimento a velocità da mezzo sul tratto in bus: si è saliti, non è "perso".
        val onBoard = current is LegView.Ride && speed != null && speed > 3.0
        val missed = ride != null && dep != null && !onBoard && now > dep + 90
        // Non si arriva in tempo: a piedi verso la palina, con la velocità a cui si sta camminando
        // servono più minuti di quelli che mancano alla partenza (con margine maggiore senza orario live).
        lateFixes = if (current is LegView.Walk && ride != null && dep != null && remaining != null &&
            remaining > 100 && accuracy <= 50 &&
            now + (remaining / walkSpeedMps()).toLong() > dep + (if (liveDep != null) 45 else 120)
        ) lateFixes + 1 else 0
        val reason = when {
            offRouteFixes >= 2 -> "sei fuori dal percorso"
            missed -> "il ${ride!!.label} è già passato"
            lateFixes >= 3 -> "a piedi non arrivi in tempo per il ${ride!!.label}"
            else -> return
        }
        if (rerouting || now - lastRerouteAt < 45) return
        reroute(journey, loc, reason)
    }

    /** Posizione delle fermate lungo il tracciato del tratto in mezzo, calcolata una volta per tratto. */
    private var stopAlongCache: Pair<String, DoubleArray>? = null

    /**
     * Ultima fermata raggiunta a bordo: si misura quanta strada ha fatto il mezzo sul suo tracciato e
     * si contano le fermate già raggiunte ([rideStopIndex]). Prima si prendeva la fermata più vicina,
     * che a metà strada è già la successiva: così si diceva "Scendi ora" con ancora una fermata da fare.
     * Con una posizione imprecisa (oltre 100 m) non si avanza; senza un valore precedente si usano gli orari.
     */
    private fun rideStopFor(journey: JourneyView, leg: Int, r: LegView.Ride, loc: Location, accuracy: Double, previous: Int?, now: Long): Int {
        val byTime = r.stopTimes.indexOfLast { it <= now }.coerceAtLeast(0)
        if (accuracy > 100) return previous ?: byTime
        val key = "${journey.key}|$leg"
        val stopAlong = stopAlongCache?.takeIf { it.first == key }?.second
            ?: stopsAlong(r.lat, r.lon, DoubleArray(r.stops.size) { r.stops[it].lat }, DoubleArray(r.stops.size) { r.stops[it].lon })
                .also { stopAlongCache = key to it }
        val start = previous ?: 0
        // Un po' prima dell'ultima fermata raggiunta: la posizione oscilla, ma non deve saltare a un
        // pezzo di strada già fatto (andata e ritorno sulla stessa via).
        val along = projectOnPolyline(loc.latitude, loc.longitude, r.lat, r.lon, minAlong = maxOf(0.0, stopAlong[start] - 50)).along
        return rideStopIndex(stopAlong, along, start)
    }

    /** Ultima posizione ricevuta durante la navigazione (per il ricalcolo a mano). */
    @Volatile private var lastLocation: Location? = null
    /** Velocità a piedi misurata (m/s) e quante misure la compongono. */
    @Volatile private var walkSpeed: Double? = null
    private var walkSamples = 0
    private var lateFixes = 0

    /** Velocità a piedi da usare: quella misurata dopo qualche posizione, altrimenti quella standard. */
    fun walkSpeedMps(): Double =
        walkSpeed?.takeIf { walkSamples >= 5 }?.coerceIn(0.7, 2.2) ?: com.example.bustrack.routing.WALK_SPEED_MPS

    private val _rerouting = MutableStateFlow(false)
    /** Ricalcolo in corso (per la rotellina del tasto "Ricalcola"). */
    val reroutingNow: StateFlow<Boolean> = _rerouting

    /** Ricalcolo chiesto dall'utente: dalla posizione attuale (l'ultima ricevuta, o una nuova). */
    fun rerouteNow() {
        val journey = _state.value.active ?: return
        if (rerouting) return
        // L'ultima posizione della navigazione solo se di pochi secondi fa, altrimenti una misura nuova.
        val loc = lastLocation?.takeIf { System.currentTimeMillis() - it.time < 30_000 }
        if (loc != null) {
            reroute(journey, loc, "su tua richiesta")
            return
        }
        scope.launch {
            _rerouting.value = true
            val fresh = runCatching { app.freshLocation() }.getOrNull()?.takeIf { it.fresh }?.location
            _rerouting.value = false
            if (fresh != null) reroute(journey, fresh, "su tua richiesta")
            else _state.update { it.copy(reroute = RerouteNotice(System.currentTimeMillis() / 1000, "posizione non disponibile, percorso invariato")) }
        }
    }

    /**
     * Scelta del nuovo percorso tra quelli calcolati dalla posizione attuale:
     * - si scartano quelli il cui primo mezzo, alla velocità a cui si sta camminando, non si fa in tempo
     *   a prendere;
     * - a parità quasi di arrivo (entro 3 minuti dal primo) si preferisce quello che usa ancora un mezzo
     *   del percorso scelto (stessa corsa, o almeno la stessa linea), così non si stravolge il viaggio.
     */
    private fun pickReroute(candidates: List<JourneyView>, old: JourneyView, now: Long): JourneyView? {
        val speed = walkSpeedMps()
        val feasible = candidates.filter { j ->
            val first = j.legs.indexOfFirst { it is LegView.Ride }
            if (first < 0) return@filter true
            val walk = j.legs.take(first).sumOf { (it as? LegView.Walk)?.meters ?: 0 }
            now + (walk / speed).toLong() <= j.legs[first].departure + 30
        }.ifEmpty { candidates }
        val top = feasible.firstOrNull() ?: return null
        val from = _state.value.progress?.leg ?: 0
        val oldRides = old.legs.drop(from).filterIsInstance<LegView.Ride>()
        val trips = oldRides.mapTo(HashSet()) { it.tripId }
        val labels = oldRides.mapTo(HashSet()) { it.label }
        fun affinity(j: JourneyView): Int = j.legs.filterIsInstance<LegView.Ride>().maxOfOrNull {
            when { it.tripId in trips -> 2; it.label in labels -> 1; else -> 0 }
        } ?: 0
        val near = feasible.filter { it.arrival <= top.arrival + 180 }
        val bestAffinity = near.maxOf { affinity(it) }
        return if (bestAffinity == 0) top else near.first { affinity(it) == bestAffinity }
    }

    private fun reroute(journey: JourneyView, loc: Location, reason: String) {
        rerouting = true
        _rerouting.value = true
        lastRerouteAt = System.currentTimeMillis() / 1000
        scope.launch {
            try {
                val origin = Place("La tua posizione", null, loc.latitude, loc.longitude, PlaceKind.MY_LOCATION)
                val candidates = (compute(origin, journey.destination) as? PlanStatus.Ready)?.journeys.orEmpty()
                val best = pickReroute(candidates, journey, System.currentTimeMillis() / 1000) ?: return@launch
                planBKey = null
                _state.update {
                    if (it.active === journey) {
                        it.copy(
                            active = best, live = emptyMap(), progress = null, liveAt = null,
                            reroute = RerouteNotice(System.currentTimeMillis() / 1000, reason), planB = null,
                        )
                    } else it
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Ricalcolo del percorso", e)
            } finally {
                offRouteFixes = 0
                lateFixes = 0
                rerouting = false
                _rerouting.value = false
            }
        }
    }

    /**
     * Aggiorna gli orari live di salite e discese della navigazione in corso.
     * Restituisce il timestamp del feed (per agganciare il prossimo aggiornamento), null se fallito.
     */
    suspend fun refreshLive(): Long? {
        val journey = _state.value.active ?: return null
        val rides = journey.legs.filterIsInstance<LegView.Ride>()
        if (rides.isEmpty()) return null
        val snapshot = runCatching { repo.tripUpdates() }.getOrNull()
        val trainTimes = trainRideTimes(rides)
        val cotral = cotralRideTimes(rides)
        if (snapshot == null && trainTimes.isEmpty() && cotral.isEmpty() && debugDelaySec == 0L) return null
        val wanted = rides.flatMap { listOf("${it.tripId}|${it.from.id}", "${it.tripId}|${it.to.id}") }.toSet()
        var live = snapshot?.items.orEmpty().asSequence()
            .map { "${it.tripId}|${it.stopId}" to it.time }
            .filter { it.first in wanted }
            .toMap() + trainTimes + cotral
        // Solo per le prove (DebugPlanReceiver): primo mezzo in ritardo finto, per vedere il piano B.
        if (debugDelaySec > 0) rides.first().let { r ->
            val key = "${r.tripId}|${r.to.id}"
            live = live + (key to (live[key] ?: r.arrival) + debugDelaySec)
        }
        val trips = rides.mapTo(HashSet()) { it.tripId }
        val vehicleAt = runCatching { repo.vehiclePositions() }.getOrNull()?.items.orEmpty()
            .filter { it.tripId in trips }
            .mapNotNull { v -> v.currentStopName?.let { v.tripId!! to it } }
            .toMap()
        _state.update {
            if (it.active === journey) it.copy(live = live, vehicleAt = vehicleAt, liveAt = System.currentTimeMillis() / 1000) else it
        }
        checkConnections(journey, live)
        return snapshot?.feedTimestamp
    }

    /** Ritardo finto del primo mezzo (secondi), solo per provare il piano B dalla build di prova. */
    @Volatile var debugDelaySec = 0L

    /** Rischio per cui si è già calcolato (o ignorato) il piano B. */
    @Volatile private var planBKey: String? = null

    /**
     * Coincidenze a rischio: per il prossimo cambio ancora da fare, arrivo previsto del mezzo (live se
     * c'è) più i tratti a piedi del cambio e un minuto, contro la partenza prevista del mezzo dopo.
     * Se non basta più si calcola il piano B dalla fermata di discesa all'ora di arrivo prevista.
     */
    private fun checkConnections(journey: JourneyView, live: Map<String, Long>) {
        val now = System.currentTimeMillis() / 1000
        val legs = journey.legs
        val from = _state.value.progress?.leg ?: legs.indexOfFirst { it.arrival > now }.takeIf { it >= 0 } ?: return
        val risk = connectionRisk(legs, from, live)
        if (risk == null) {
            if (_state.value.planB != null) _state.update { if (it.active === journey) it.copy(planB = null) else it }
            planBKey = null
            return
        }
        val (i, j, arrA) = risk
        val a = legs[i] as LegView.Ride
        val b = legs[j] as LegView.Ride
        val key = "${a.tripId}|${b.tripId}"
        if (key == planBKey) return
        planBKey = key
        val depB = live["${b.tripId}|${b.from.id}"] ?: b.departure
        val reason = "Il ${a.label} arriva a ${a.to.name} alle ${hhmm(arrA)} e il ${b.label} parte alle ${hhmm(depB)}"
        Log.i(TAG, "Coincidenza a rischio: $reason")
        scope.launch {
            val origin = Place(a.to.name, null, a.to.lat, a.to.lon, PlaceKind.STOP)
            val alt = runCatching {
                (compute(origin, journey.destination, TimeChoice(TimeChoice.Mode.DEPART, arrA)) as? PlanStatus.Ready)?.journeys?.firstOrNull()
            }.getOrNull()
            // Se il calcolo fa ancora prendere lo stesso mezzo, la coincidenza è ancora possibile.
            if (alt != null && alt.legs.any { it is LegView.Ride && it.tripId == b.tripId }) return@launch
            val combined = alt?.let {
                // Il tratto a piedi nullo all'inizio (si parte dalla fermata stessa) non serve.
                val rest = it.legs.dropWhile { l -> l is LegView.Walk && l.meters < 15 }
                val prefix = legs.take(i + 1)
                JourneyView(
                    legs = prefix + rest,
                    rides = prefix.count { l -> l is LegView.Ride } + it.rides,
                    walkMeters = prefix.sumOf { l -> (l as? LegView.Walk)?.meters ?: 0 } + rest.sumOf { l -> (l as? LegView.Walk)?.meters ?: 0 },
                    origin = journey.origin,
                    destination = journey.destination,
                )
            }
            _state.update {
                if (it.active === journey && planBKey == key) it.copy(planB = PlanB(key, reason, b.label, combined)) else it
            }
        }
    }

    private fun hhmm(epoch: Long) = java.time.Instant.ofEpochSecond(epoch).atZone(ROME).toLocalTime().toString().take(5)

    /** Ultimi orari dei treni: per quali corse, quando (ms), orari. */
    private var trainTimesCache: Triple<List<String>, Long, Map<String, Long>>? = null

    /**
     * Orari live di salita e discesa dei tratti in treno: orario programmato + ritardo attuale del
     * treno nel tabellone di ViaggiaTreno della stazione di salita (al massimo ogni minuto).
     */
    private suspend fun trainRideTimes(rides: List<LegView.Ride>): Map<String, Long> {
        val trains = rides.mapNotNull { r -> com.example.bustrack.gtfs.trainNumberOf(r.tripId)?.let { r to it } }
        if (trains.isEmpty()) return emptyMap()
        val nowMs = System.currentTimeMillis()
        val key = trains.map { it.first.tripId }
        trainTimesCache?.let { (k, at, times) -> if (k == key && nowMs - at < TransitViewModel.TRAIN_REFRESH_MS) return times }
        val times = HashMap<String, Long>()
        for ((ride, number) in trains) {
            val board = withContext(Dispatchers.IO) {
                withTimeoutOrNull(8_000) {
                    runCatching { com.example.bustrack.gtfs.ViaggiaTreno.departures(ride.from.id, ride.departure - 30 * 60) }.getOrNull()
                }
            } ?: continue
            val delay = board.firstOrNull { it.trainNumber == number }?.delayMinutes ?: continue
            times["${ride.tripId}|${ride.from.id}"] = ride.departure + delay * 60L
            times["${ride.tripId}|${ride.to.id}"] = ride.arrival + delay * 60L
        }
        trainTimesCache = Triple(key, nowMs, times)
        return times
    }

    /** Ultimi orari Cotral: per quali corse, quando (ms), orari. */
    private var cotralCache: Triple<List<String>, Long, Map<String, Long>>? = null

    /**
     * Orari live dei tratti in bus Cotral: passaggio previsto alla palina di salita (sito Cotral) e,
     * con lo stesso ritardo, alla discesa. Al massimo ogni minuto; se il sito non risponde restano gli ultimi.
     */
    private suspend fun cotralRideTimes(rides: List<LegView.Ride>): Map<String, Long> = cotralLock.withLock {
        // Un aggiornamento alla volta: due richieste ravvicinate (schermata e servizio della
        // navigazione) aspettano la prima e ne riusano il risultato invece di riscaricare le paline.
        cotralRideTimesLocked(rides)
    }

    private val cotralLock = kotlinx.coroutines.sync.Mutex()

    private suspend fun cotralRideTimesLocked(rides: List<LegView.Ride>): Map<String, Long> {
        val cotral = rides.filter { com.example.bustrack.gtfs.isCotralBusRouteId(it.routeId) }
        if (cotral.isEmpty()) return emptyMap()
        val nowMs = System.currentTimeMillis()
        val key = cotral.map { it.tripId }
        cotralCache?.let { (k, at, t) -> if (k == key && nowMs - at < TransitViewModel.TRAIN_REFRESH_MS) return t }
        val found = withTimeoutOrNull(8_000) {
            runCatching { repo.cotralBusLive(cotral.map { it.from.id }) }.getOrNull()
        } ?: return cotralCache?.takeIf { it.first == key }?.third.orEmpty()
        val times = HashMap<String, Long>()
        for (ride in cotral) {
            val a = found["${ride.tripId}|${ride.from.id}"] ?: continue
            val delay = a.delaySeconds ?: continue
            times["${ride.tripId}|${ride.from.id}"] = a.time
            // Discesa: stesso ritardo, cioè l'orario previsto alla salita più la durata del tratto.
            times["${ride.tripId}|${ride.to.id}"] = a.time + (ride.arrival - ride.departure)
            Log.d(TAG, "Cotral ${ride.label} ${ride.tripId}: ritardo $delay s, bus ${a.vehicleId}")
        }
        cotralCache = Triple(key, nowMs, times)
        return times
    }

    // ---- Conversione dei percorsi per la UI ----

    private fun toView(j: PlannedJourney, origin: Place, dest: Place): JourneyView {
        val gtfs = GtfsStaticDb.shared(app)
        val graph = checkNotNull(RoutingEngine.walkGraph())
        val walk = checkNotNull(RoutingEngine.walkData())
        val edges = j.legs.filterIsInstance<JourneyLeg.Walk>().flatMap { w -> w.steps.map { it.edge } }
        val shapes = edges.distinct().associateWith { walk.shape(it) }
        val legs = j.legs.map { leg ->
            when (leg) {
                is JourneyLeg.Walk -> {
                    val fromStop = leg.fromStopId?.let(gtfs::stop)
                    val toStop = leg.toStopId?.let(gtfs::stop)
                    val lat = ArrayList<Double>()
                    val lon = ArrayList<Double>()
                    lat += fromStop?.lat ?: origin.lat
                    lon += fromStop?.lon ?: origin.lon
                    for (s in leg.steps) {
                        val (la, lo) = shapes[s.edge] ?: continue
                        val idx = if (graph.edgeA[s.edge] == s.fromNode) la.indices else la.indices.reversed()
                        for (i in idx) { lat += la[i]; lon += lo[i] }
                    }
                    lat += toStop?.lat ?: dest.lat
                    lon += toStop?.lon ?: dest.lon
                    val arrival = if (toStop != null) {
                        "Arrivi alla palina ${toStop.name}" + (toStop.code?.let { " ($it)" } ?: "")
                    } else {
                        "Sei arrivato: ${dest.name}"
                    }
                    LegView.Walk(
                        leg.departure, leg.arrival, leg.meters,
                        WalkInstructions.build(graph, leg.steps, arrival), toStop,
                        lat.toDoubleArray(), lon.toDoubleArray(),
                    )
                }
                is JourneyLeg.Ride -> {
                    val from = checkNotNull(gtfs.stop(leg.fromStopId))
                    val to = checkNotNull(gtfs.stop(leg.toStopId))
                    val (lat, lon) = rideShape(gtfs, leg)
                    val stops = leg.stopIds.indices.mapNotNull { k ->
                        gtfs.stop(leg.stopIds[k])?.let { it to (leg.stopTimes.getOrNull(k) ?: leg.departure) }
                    }
                    LegView.Ride(
                        leg.departure, leg.arrival, leg.tripId, leg.routeId,
                        gtfs.route(leg.routeId)?.label ?: leg.routeId, leg.headsign,
                        from, to, leg.stopCount, lat, lon,
                        stops = stops.map { it.first }.ifEmpty { listOf(from, to) },
                        stopTimes = if (stops.isEmpty()) longArrayOf(leg.departure, leg.arrival)
                        else LongArray(stops.size) { stops[it].second },
                    )
                }
            }
        }
        return JourneyView(legs, j.rides, j.walkMeters, origin, dest)
    }

    /**
     * Tracciato del tratto in mezzo: il pezzo del tracciato della linea tra la fermata di salita e
     * quella di discesa; se nessun tracciato passa vicino a entrambe, la spezzata tra le fermate.
     */
    private fun rideShape(gtfs: GtfsStaticDb, leg: JourneyLeg.Ride): Pair<DoubleArray, DoubleArray> {
        val stops = leg.stopIds.mapNotNull(gtfs::stop)
        val fallback = DoubleArray(stops.size) { stops[it].lat } to DoubleArray(stops.size) { stops[it].lon }
        if (stops.size < 2) return fallback
        val a = stops.first()
        val b = stops.last()
        var best: Pair<DoubleArray, DoubleArray>? = null
        var bestScore = 300.0
        gtfs.db.rawQuery("SELECT polyline FROM route_shapes WHERE route_id = ?", arrayOf(leg.routeId)).use { c ->
            while (c.moveToNext()) {
                val (la, lo) = Polyline.decode(c.getString(0))
                val (i1, d1) = nearest(la, lo, a, 0) ?: continue
                val (i2, d2) = nearest(la, lo, b, i1 + 1) ?: continue
                if (d1 + d2 < bestScore) {
                    bestScore = d1 + d2
                    best = (doubleArrayOf(a.lat) + la.copyOfRange(i1, i2 + 1) + doubleArrayOf(b.lat)) to
                        (doubleArrayOf(a.lon) + lo.copyOfRange(i1, i2 + 1) + doubleArrayOf(b.lon))
                }
            }
        }
        return best ?: fallback
    }

    private fun nearest(lat: DoubleArray, lon: DoubleArray, stop: Stop, from: Int): Pair<Int, Double>? {
        var bi = -1
        var bd = Double.MAX_VALUE
        for (i in from until lat.size) {
            val d = distanceMeters(stop.lat, stop.lon, lat[i], lon[i])
            if (d < bd) { bd = d; bi = i }
        }
        return if (bi >= 0) bi to bd else null
    }

    // ---- Geocoder ----

    /**
     * Luogo per un punto scelto sulla mappa: indirizzo (o nome del luogo) dal geocoder di Android;
     * se non risponde, "Punto sulla mappa" con le coordinate.
     */
    suspend fun describePoint(lat: Double, lon: Double): Place {
        val fallback = Place("Punto sulla mappa", "%.5f, %.5f".format(Locale.ITALY, lat, lon), lat, lon, PlaceKind.ADDRESS)
        if (!Geocoder.isPresent()) return fallback
        val address = withTimeoutOrNull(6_000) {
            suspendCancellableCoroutine<List<Address>> { cont ->
                Geocoder(app, Locale.ITALY).getFromLocation(
                    lat, lon, 1,
                    object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) { if (cont.isActive) cont.resume(addresses) }
                        override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume(emptyList()) }
                    },
                )
            }
        }?.firstOrNull() ?: return fallback
        // Le coordinate restano quelle toccate (l'indirizzo è solo il nome da mostrare).
        return placeOf(address)?.copy(lat = lat, lon = lon) ?: fallback
    }

    private suspend fun geocode(query: String): List<Place> {
        if (!Geocoder.isPresent()) return emptyList()
        val addresses = withTimeoutOrNull(6_000) {
            suspendCancellableCoroutine<List<Address>> { cont ->
                // Solo nell'area di Roma: "Via Nazionale" deve essere quella di Roma.
                Geocoder(app, Locale.ITALY).getFromLocationName(
                    query, 5, 41.65, 12.20, 42.15, 12.85,
                    object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) { if (cont.isActive) cont.resume(addresses) }
                        override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume(emptyList()) }
                    },
                )
            }
        }.orEmpty()
        return addresses.filter { it.hasLatitude() && it.hasLongitude() }
            .mapNotNull(::placeOf)
            .distinctBy { "${it.name}|${it.detail}" }
    }

    /**
     * Nome pulito di un risultato del geocoder:
     * - titolo: il nome del luogo (es. "Colosseo") se c'è, altrimenti via e civico ("Via Nazionale, 194");
     * - dettaglio: quartiere e città ("Monti, Roma"), senza CAP, provincia ("Città Metropolitana di
     *   Roma Capitale"), regione e nazione.
     * Si scartano i risultati che sono solo una città o una zona intera (inutili come meta).
     */
    private fun placeOf(a: Address): Place? {
        val street = a.thoroughfare?.let { t -> a.subThoroughfare?.let { "$t, $it" } ?: t }
        val city = a.locality ?: a.subAdminArea?.let(::cleanArea)
        val feature = a.featureName?.trim()?.takeIf { f ->
            f.isNotEmpty() && !f.first().isDigit() && f != a.thoroughfare && f != a.subThoroughfare &&
                f != a.locality && f != a.subLocality && f != a.postalCode && f != a.adminArea && f != a.subAdminArea
        }
        val title = feature ?: street ?: return null
        val detail = listOfNotNull(
            street.takeIf { feature != null },
            a.subLocality?.takeIf { it != title },
            city,
        ).distinct().joinToString(", ").ifEmpty { null }
        return Place(title, detail, a.latitude, a.longitude, PlaceKind.ADDRESS)
    }

    /** "Città Metropolitana di Roma Capitale" → "Roma". */
    private fun cleanArea(area: String): String =
        area.removePrefix("Città Metropolitana di ").removePrefix("Città metropolitana di ")
            .removePrefix("Provincia di ").removeSuffix(" Capitale").trim()

    companion object {
        private const val TAG = "BusTrack"
        private val ROME: java.time.ZoneId = java.time.ZoneId.of("Europe/Rome")
        /** Ultima posizione dell'app usabile come partenza quando adesso non se ne trova una: 6 ore. */
        private const val SAVED_LOCATION_MAX_MS = 6 * 3600_000L
        /** Oltre questa età i percorsi dalla posizione attuale si ricalcolano tornando sulla scheda. */
        private const val STALE_PLAN_MS = 2 * 60_000L
        /** Entro questa distanza da Casa (o Lavoro) quella meta non si propone. */
        private const val SHORTCUT_NEAR_M = 500.0

        @Volatile private var instance: NavigationModel? = null

        /** Paline Cotral di salita interrogate per giro di calcolo (una pagina del sito ciascuna). */
        private const val MAX_COTRAL_STOPS = 3

        /**
         * Modello unico per tutta l'app: lo usano le schermate e il servizio della navigazione
         * (notifica e posizione anche ad app chiusa).
         */
        fun get(app: Application): NavigationModel = instance ?: synchronized(this) {
            instance ?: NavigationModel(
                app,
                CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate),
                TransitRepository(app),
            ).also { instance = it }
        }
    }
}
