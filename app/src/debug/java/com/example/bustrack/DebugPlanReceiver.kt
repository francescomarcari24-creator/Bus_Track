package com.example.bustrack

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.bustrack.gtfs.GtfsStaticDb
import com.example.bustrack.routing.JourneyLeg
import com.example.bustrack.routing.RoutePlanner
import java.time.LocalDate
import java.time.ZoneId

/**
 * Solo debug: calcola un viaggio tra due punti e scrive tempi e risultato nel log (tag BusTrack).
 * `adb shell am broadcast -a com.example.bustrack.DEBUG_PLAN -p com.example.bustrack
 *   --ef fromLat 41.9010 --ef fromLon 12.5010 --ef toLat 41.9022 --ef toLon 12.4573`
 * Facoltativo `--el at <epoch secondi>`: partenza a quell'ora invece che adesso; con `--ez arriveBy true`
 * arrivo entro quell'ora. `--ez noTrains true` esclude i treni FL.
 * `--ez nav true`: come il navigatore dell'app, partenza adesso con i dati live (anche Cotral), e orari live della navigazione.
 *   Con `--ei planBDelay 600` il primo mezzo risulta in ritardo di 600 s (prova del piano B), con `--ez keep true`
 *   la navigazione resta aperta nella scheda Nav; `--ez nav true --ez stop true` la chiude.
 * `--ez noCotral true` esclude i bus Cotral. Per provare i dati live dei treni:
 * `--es trainDelays 12345:20,12347:5` (numero del treno: minuti di ritardo), `--es cancelledTrains 12349`.
 * `--ez cotralUpdate true`: solo aggiornamento forzato degli orari delle ferrovie Cotral; `--ez cotralBusUpdate true`
 * lo stesso per i bus Cotral.
 */
class DebugPlanReceiver : BroadcastReceiver() {
    private fun trainLive(intent: Intent): com.example.bustrack.routing.LiveInfo? {
        val delays = intent.getStringExtra("trainDelays").orEmpty().split(',').filter { ':' in it }
            .associate { it.substringBefore(':').trim() to it.substringAfter(':').trim().toInt() * 60 }
        val cancelled = intent.getStringExtra("cancelledTrains").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (delays.isEmpty() && cancelled.isEmpty()) return null
        return com.example.bustrack.routing.LiveInfo(emptyMap(), emptySet(), delays, cancelled)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                if (intent.getBooleanExtra("cotralUpdate", false)) {
                    // `--ez cotralUpdate true`: scarica e ricostruisce subito gli orari delle ferrovie Cotral.
                    val r = com.example.bustrack.gtfs.update.CotralUpdater(context).run(force = true)
                    Log.i("BusTrack", "PLAN aggiornamento Cotral: $r; in uso ${GtfsStaticDb.currentCotralInfo(context)}")
                    return@Thread
                }
                if (intent.getBooleanExtra("cotralBusUpdate", false)) {
                    // `--ez cotralBusUpdate true`: scarica e ricostruisce subito gli orari dei bus Cotral.
                    val r = com.example.bustrack.gtfs.update.CotralBusUpdater(context).run(force = true)
                    Log.i("BusTrack", "PLAN aggiornamento bus Cotral: $r; in uso ${GtfsStaticDb.currentCotralBusInfo(context)?.copy(meta = emptyMap())}")
                    return@Thread
                }
                intent.getStringExtra("arrivals")?.let { stopId ->
                    // `--es arrivals CBf3583`: passaggi alla fermata come li mostra l'app (con il tempo reale).
                    val r = kotlinx.coroutines.runBlocking { com.example.bustrack.gtfs.TransitRepository(context).arrivalsAt(stopId) }
                    val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.of("Europe/Rome"))
                    Log.i("BusTrack", "PLAN arrivi $stopId: tempo reale ${r.realtimeAvailable}, ${r.arrivals.size} passaggi")
                    r.arrivals.take(15).forEach { a ->
                        Log.i("BusTrack", "PLAN   ${fmt.format(java.time.Instant.ofEpochSecond(a.time))} ${a.routeLabel} → ${a.headsign} " +
                            "live=${a.isRealtime} ritardo=${a.delaySeconds} bus=${a.vehicleId}")
                    }
                    return@Thread
                }
                if (intent.getBooleanExtra("nav", false)) {
                    // Come il navigatore dell'app (partenza adesso, dati live di bus, treni e Cotral), poi
                    // gli orari live della navigazione per il viaggio consigliato.
                    val nav = com.example.bustrack.ui.NavigationModel.get(context.applicationContext as android.app.Application)
                    if (intent.getBooleanExtra("stop", false)) { nav.debugDelaySec = 0; nav.stopNavigation(); return@Thread }
                    fun place(lat: String, lon: String) = com.example.bustrack.ui.Place(
                        "punto", null, intent.getFloatExtra(lat, 0f).toDouble(), intent.getFloatExtra(lon, 0f).toDouble(),
                        com.example.bustrack.ui.PlaceKind.entries.first(),
                    )
                    val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.of("Europe/Rome"))
                    kotlinx.coroutines.runBlocking {
                        val j = nav.bestJourney(place("fromLat", "fromLon"), place("toLat", "toLon"))
                        if (j == null) { Log.i("BusTrack", "PLAN nav: nessun percorso"); return@runBlocking }
                        Log.i("BusTrack", "PLAN nav: ${fmt.format(java.time.Instant.ofEpochSecond(j.departure))} → ${fmt.format(java.time.Instant.ofEpochSecond(j.arrival))}")
                        for (l in j.legs) if (l is com.example.bustrack.ui.LegView.Ride) Log.i("BusTrack",
                            "PLAN   ${l.label} ${l.tripId}: ${l.from.name} ${fmt.format(java.time.Instant.ofEpochSecond(l.departure))} → ${l.to.name} ${fmt.format(java.time.Instant.ofEpochSecond(l.arrival))}")
                        nav.startNavigation(j, record = false)
                        // `--ei planBDelay 600`: ritardo finto (secondi) del primo mezzo per provare il piano B;
                        // con `--ez keep true` la navigazione resta aperta nell'app (scheda Nav).
                        nav.debugDelaySec = intent.getIntExtra("planBDelay", 0).toLong()
                        nav.refreshLive()
                        Log.i("BusTrack", "PLAN nav live: " + nav.state.value.live.entries.joinToString { "${it.key}=${fmt.format(java.time.Instant.ofEpochSecond(it.value))}" })
                        if (nav.debugDelaySec > 0) {
                            // Il piano B si calcola in background: un attimo di attesa per il log.
                            kotlinx.coroutines.delay(8_000)
                            val b = nav.state.value.planB
                            Log.i("BusTrack", "PLAN piano B: ${b?.reason} → ${b?.journey?.let { fmt.format(java.time.Instant.ofEpochSecond(it.arrival)) } ?: "nessuna alternativa"}")
                        }
                        if (!intent.getBooleanExtra("keep", false)) { nav.debugDelaySec = 0; nav.stopNavigation() }
                    }
                    return@Thread
                }
                val t0 = System.nanoTime()
                val gtfs = GtfsStaticDb.shared(context)
                val at = intent.getLongExtra("at", System.currentTimeMillis() / 1000)
                val day = java.time.Instant.ofEpochSecond(at).atZone(ZoneId.of("Europe/Rome")).toLocalDate()
                val planner = kotlinx.coroutines.runBlocking { com.example.bustrack.routing.RoutingEngine.prepare(context, day) }
                val graph = com.example.bustrack.routing.RoutingEngine.walkGraph()!!
                val rome = ZoneId.of("Europe/Rome")
                val t1 = System.nanoTime()
                val t2 = t1
                val result = planner.plan(
                    intent.getFloatExtra("fromLat", 0f).toDouble(), intent.getFloatExtra("fromLon", 0f).toDouble(),
                    intent.getFloatExtra("toLat", 0f).toDouble(), intent.getFloatExtra("toLon", 0f).toDouble(),
                    at,
                    com.example.bustrack.routing.PlanOptions(noTrains = intent.getBooleanExtra("noTrains", false), noCotral = intent.getBooleanExtra("noCotral", false)),
                    trainLive(intent),
                    intent.getBooleanExtra("arriveBy", false),
                )
                val t3 = System.nanoTime()
                Log.i("BusTrack", "PLAN carico dati ${(t1 - t0) / 1_000_000} ms, preparo ${(t2 - t1) / 1_000_000} ms, ricerca ${(t3 - t2) / 1_000_000} ms")
                if (result !is RoutePlanner.Result.Journeys) { Log.i("BusTrack", "PLAN risultato: $result"); return@Thread }
                val hhmm = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(rome)
                result.journeys.forEachIndexed { i, j ->
                    Log.i("BusTrack", "PLAN #$i: parti ${hhmm.format(java.time.Instant.ofEpochSecond(j.departure))} arrivi ${hhmm.format(java.time.Instant.ofEpochSecond(j.arrival))}, mezzi ${j.rides}, a piedi ${j.walkMeters} m")
                    for (leg in j.legs) when (leg) {
                        is JourneyLeg.Walk -> Log.i("BusTrack", "PLAN    a piedi ${leg.meters} m (${leg.steps.size} tratti) ${leg.fromStopId ?: "partenza"} -> ${leg.toStopId ?: "meta"}: " +
                            leg.steps.map { graph.names[graph.edgeName[it.edge]] }.filter { it.isNotEmpty() }.distinct().take(6).joinToString(" > "))
                        is JourneyLeg.Ride -> Log.i("BusTrack", "PLAN    linea ${gtfs.route(leg.routeId)?.label} -> ${leg.headsign}: ${gtfs.stop(leg.fromStopId)?.name} ${hhmm.format(java.time.Instant.ofEpochSecond(leg.departure))} -> ${gtfs.stop(leg.toStopId)?.name} ${hhmm.format(java.time.Instant.ofEpochSecond(leg.arrival))} (${leg.stopCount} fermate, corsa ${leg.tripId})")
                    }
                }
            } catch (e: Exception) {
                Log.e("BusTrack", "PLAN errore", e)
            } finally {
                pending.finish()
            }
        }.start()
    }
}
