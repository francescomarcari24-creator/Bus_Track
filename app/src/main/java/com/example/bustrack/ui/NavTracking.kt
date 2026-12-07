package com.example.bustrack.ui

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlin.math.cos
import kotlin.math.sqrt

/** Punto proiettato su una spezzata: distanza (m), metri dall'inizio fino alla proiezione, lunghezza totale. */
data class Projection(val distance: Double, val along: Double, val length: Double)

/**
 * Proiezione di un punto su una spezzata, in metri (piano locale: per tratti di qualche km
 * l'errore è trascurabile). Spezzata vuota: distanza infinita.
 */
fun projectOnPolyline(lat: Double, lon: Double, plat: DoubleArray, plon: DoubleArray, minAlong: Double = 0.0): Projection {
    if (plat.isEmpty()) return Projection(Double.MAX_VALUE, 0.0, 0.0)
    val ky = 110_540.0
    val kx = 111_320.0 * cos(Math.toRadians(lat))
    fun x(i: Int) = (plon[i] - lon) * kx
    fun y(i: Int) = (plat[i] - lat) * ky
    if (plat.size == 1) return Projection(sqrt(x(0) * x(0) + y(0) * y(0)), 0.0, 0.0)
    var best = Double.MAX_VALUE
    var bestAlong = 0.0
    var total = 0.0
    for (i in 0 until plat.size - 1) {
        val ax = x(i); val ay = y(i); val bx = x(i + 1); val by = y(i + 1)
        val dx = bx - ax; val dy = by - ay
        val seg = sqrt(dx * dx + dy * dy)
        // Il punto (0, 0) proiettato sul segmento a-b.
        // Con [minAlong] si scartano le parti prima di quel punto (percorsi che ripassano dalla stessa strada).
        if (total + seg < minAlong) { total += seg; continue }
        val t = if (seg == 0.0) 0.0 else ((-ax) * dx + (-ay) * dy) / (seg * seg)
        val tMin = if (seg == 0.0 || minAlong <= total) 0.0 else ((minAlong - total) / seg).coerceIn(0.0, 1.0)
        val tc = t.coerceIn(tMin, 1.0)
        val px = ax + tc * dx; val py = ay + tc * dy
        val d = sqrt(px * px + py * py)
        if (d < best) {
            best = d
            bestAlong = total + tc * seg
        }
        total += seg
    }
    return Projection(best, bestAlong, total)
}

/**
 * Metri dall'inizio della spezzata a cui si trova ogni fermata, nell'ordine (mai all'indietro: un
 * percorso che ripassa dalla stessa strada non confonde l'andata col ritorno).
 */
fun stopsAlong(plat: DoubleArray, plon: DoubleArray, stopLat: DoubleArray, stopLon: DoubleArray): DoubleArray {
    val out = DoubleArray(stopLat.size)
    var min = 0.0
    for (k in stopLat.indices) {
        val p = projectOnPolyline(stopLat[k], stopLon[k], plat, plon, minAlong = min)
        if (p.distance != Double.MAX_VALUE) min = maxOf(min, p.along)
        out[k] = min
    }
    return out
}

/** Entro quanti metri da una fermata la si considera raggiunta (il bus è lì o la sta lasciando). */
const val AT_STOP_METERS = 30.0
/** Entro quanti metri dall'ultima fermata si dice "Scendi ora" (il bus sta accostando). */
const val ALIGHT_NOW_METERS = 60.0

/**
 * Ultima fermata raggiunta a bordo (indice in [stopAlong]): quella già passata o a cui il bus è
 * fermo, mai una più avanti solo perché è la più vicina. [along] = metri percorsi sul tracciato,
 * [previous] = valore precedente (non si torna indietro). L'ultima fermata conta solo entro
 * [ALIGHT_NOW_METERS]: prima si è ancora "alla penultima" e manca una fermata.
 */
fun rideStopIndex(stopAlong: DoubleArray, along: Double, previous: Int = 0): Int {
    var idx = previous.coerceIn(0, maxOf(0, stopAlong.lastIndex))
    for (k in idx + 1..stopAlong.lastIndex) {
        val margin = if (k == stopAlong.lastIndex) ALIGHT_NOW_METERS else AT_STOP_METERS
        if (along >= stopAlong[k] - margin) idx = k else break
    }
    return idx
}

/** Aggiornamenti della posizione (ogni ~3 s) finché si raccolgono; nulla senza permesso o localizzazione. */
@SuppressLint("MissingPermission") // permesso verificato all'inizio
fun Context.locationUpdates(): Flow<Location> = callbackFlow {
    val lm = getSystemService(LocationManager::class.java)
    val provider = if (!hasLocationPermission() || lm == null) null else listOf(
        LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
    ).firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
    if (provider == null) {
        close()
        return@callbackFlow
    }
    val listener = LocationListener { trySend(it) }
    lm!!.requestLocationUpdates(provider, 3_000L, 3f, listener, Looper.getMainLooper())
    awaitClose { lm.removeUpdates(listener) }
}

/** Ultimi luoghi scelti nella scheda Nav (partenze e arrivi), dal più recente; salvati sul dispositivo. */
class NavRecents private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("nav_recents", Context.MODE_PRIVATE)
    private val _items = kotlinx.coroutines.flow.MutableStateFlow(load())
    val items: kotlinx.coroutines.flow.StateFlow<List<Place>> = _items

    fun add(place: Place) {
        if (place.kind == PlaceKind.MY_LOCATION || place.kind == PlaceKind.HOME || place.kind == PlaceKind.WORK) return
        val updated = (listOf(place) + _items.value.filterNot { it.name == place.name && it.detail == place.detail }).take(MAX)
        _items.value = updated
        save(updated)
    }

    fun clear() {
        _items.value = emptyList()
        save(emptyList())
    }

    private fun load(): List<Place> = prefs.getString(KEY, null).orEmpty().lineSequence().mapNotNull { line ->
        val p = line.split('\t')
        if (p.size < 5) return@mapNotNull null
        Place(
            name = p[0],
            detail = p[1].ifEmpty { null },
            lat = p[2].toDoubleOrNull() ?: return@mapNotNull null,
            lon = p[3].toDoubleOrNull() ?: return@mapNotNull null,
            kind = runCatching { PlaceKind.valueOf(p[4]) }.getOrDefault(PlaceKind.ADDRESS),
        )
    }.toList()

    private fun save(items: List<Place>) {
        fun clean(s: String?) = s.orEmpty().replace('\t', ' ').replace('\n', ' ')
        prefs.edit().putString(
            KEY,
            items.joinToString("\n") { "${clean(it.name)}\t${clean(it.detail)}\t${it.lat}\t${it.lon}\t${it.kind.name}" },
        ).apply()
    }

    companion object {
        const val MAX = 8
        private const val KEY = "items"

        @Volatile private var instance: NavRecents? = null
        fun get(context: Context): NavRecents =
            instance ?: synchronized(this) { instance ?: NavRecents(context.applicationContext).also { instance = it } }
    }
}

/** Viaggio fatto spesso col navigatore: [from] null = dalla posizione del momento. */
data class FrequentTrip(val from: Place?, val to: Place, val count: Int, val lastAt: Long)

/**
 * Viaggi avviati col navigatore, contati per partenza e meta (luoghi entro 150 m sono lo stesso),
 * per proporre quelli abituali nella scheda Nav. Salvati sul dispositivo, al massimo [MAX_STORED].
 */
class NavFrequent private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("nav_frequent", Context.MODE_PRIVATE)
    private val all = kotlinx.coroutines.flow.MutableStateFlow(load())

    private val _top = kotlinx.coroutines.flow.MutableStateFlow(pick(all.value))
    /** I viaggi da proporre: fatti almeno [MIN_COUNT] volte, i più frequenti (poi i più recenti) prima. */
    val top: kotlinx.coroutines.flow.StateFlow<List<FrequentTrip>> = _top

    fun record(from: Place, to: Place, now: Long = System.currentTimeMillis() / 1000) {
        val origin = from.takeUnless { it.kind == PlaceKind.MY_LOCATION }
        val updated = record(all.value, origin, to, now)
        all.value = updated
        _top.value = pick(updated)
        save(updated)
    }

    fun remove(trip: FrequentTrip) {
        val updated = all.value.filterNot { same(it.from, trip.from) && same(it.to, trip.to) }
        all.value = updated
        _top.value = pick(updated)
        save(updated)
    }

    private fun load(): List<FrequentTrip> = prefs.getString(KEY, null).orEmpty().lineSequence().mapNotNull { line ->
        val p = line.split('\t')
        if (p.size < 12) return@mapNotNull null
        fun place(o: Int): Place? = if (p[o].isEmpty()) null else Place(
            p[o], p[o + 1].ifEmpty { null }, p[o + 2].toDoubleOrNull() ?: return null, p[o + 3].toDoubleOrNull() ?: return null,
            runCatching { PlaceKind.valueOf(p[o + 4]) }.getOrDefault(PlaceKind.ADDRESS),
        )
        FrequentTrip(place(2), place(7) ?: return@mapNotNull null, p[0].toIntOrNull() ?: return@mapNotNull null, p[1].toLongOrNull() ?: 0L)
    }.toList()

    private fun save(items: List<FrequentTrip>) {
        fun clean(s: String?) = s.orEmpty().replace('\t', ' ').replace('\n', ' ')
        fun place(p: Place?) = if (p == null) "\t\t\t\t" else "${clean(p.name)}\t${clean(p.detail)}\t${p.lat}\t${p.lon}\t${p.kind.name}"
        prefs.edit().putString(KEY, items.joinToString("\n") { "${it.count}\t${it.lastAt}\t${place(it.from)}\t${place(it.to)}" }).apply()
    }

    companion object {
        private const val KEY = "trips"
        const val MIN_COUNT = 2
        const val SHOW = 3
        const val MAX_STORED = 30

        /** Stesso luogo: entrambi "posizione del momento" o entro 150 m. */
        internal fun same(a: Place?, b: Place?): Boolean =
            if (a == null || b == null) a == null && b == null
            else com.example.bustrack.gtfs.distanceMeters(a.lat, a.lon, b.lat, b.lon) <= 150

        /** Conta un viaggio da [from] (null = posizione) a [to]: aggiorna nomi e ora, tiene i [MAX_STORED] più recenti. */
        internal fun record(items: List<FrequentTrip>, from: Place?, to: Place, now: Long): List<FrequentTrip> {
            val old = items.firstOrNull { same(it.from, from) && same(it.to, to) }
            val trip = FrequentTrip(from, to, (old?.count ?: 0) + 1, now)
            return (listOf(trip) + items.filterNot { it === old }).sortedByDescending { it.lastAt }.take(MAX_STORED)
        }

        internal fun pick(items: List<FrequentTrip>): List<FrequentTrip> =
            items.filter { it.count >= MIN_COUNT }
                .sortedWith(compareByDescending<FrequentTrip> { it.count }.thenByDescending { it.lastAt })
                .take(SHOW)

        @Volatile private var instance: NavFrequent? = null
        fun get(context: Context): NavFrequent =
            instance ?: synchronized(this) { instance ?: NavFrequent(context.applicationContext).also { instance = it } }
    }
}
