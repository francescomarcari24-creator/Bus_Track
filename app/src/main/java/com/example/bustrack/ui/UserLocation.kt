package com.example.bustrack.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.CancellationSignal
import android.os.SystemClock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal fun Context.hasLocationPermission(): Boolean =
    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun Context.isLocationEnabled(): Boolean =
    getSystemService(LocationManager::class.java)?.isLocationEnabled == true

/**
 * Posizione dell'utente con il motore di Android (niente Play Services, come la mappa).
 * Se c'è una posizione nota di meno di [maxAgeMs] usa quella (risposta immediata), altrimenti
 * ne chiede una nuova e aspetta al massimo [timeoutMs]. Null senza permesso, con la localizzazione
 * spenta o se non arriva nessuna posizione: mai una posizione più vecchia di [maxAgeMs] spacciata
 * per attuale (chi chiama ripiega su [lastSavedLocation], che ha la sua ora).
 */
@SuppressLint("MissingPermission") // permesso verificato all'inizio
internal suspend fun Context.currentLocation(maxAgeMs: Long = 120_000, timeoutMs: Long = 15_000): Location? =
    findLocation(maxAgeMs, timeoutMs)?.also { saveLastLocation(it) }

/** Ultima posizione trovata dall'app (es. per il widget "Verso casa", che ad app chiusa non può chiederla). */
data class SavedLocation(val lat: Double, val lon: Double, val timeMs: Long)

internal fun Context.saveLastLocation(loc: Location) {
    getSharedPreferences("last_location", Context.MODE_PRIVATE).edit()
        .putString("lat", loc.latitude.toString())
        .putString("lon", loc.longitude.toString())
        // Ora della posizione, non del salvataggio: una posizione vecchia non deve sembrare di adesso.
        .putLong("time", loc.time.takeIf { it > 0 } ?: System.currentTimeMillis())
        .apply()
}

internal fun Context.lastSavedLocation(): SavedLocation? {
    val p = getSharedPreferences("last_location", Context.MODE_PRIVATE)
    val lat = p.getString("lat", null)?.toDoubleOrNull() ?: return null
    val lon = p.getString("lon", null)?.toDoubleOrNull() ?: return null
    return SavedLocation(lat, lon, p.getLong("time", 0))
}

/** Posizione per il navigatore: [fresh] se appena misurata, altrimenti l'ultima nota (di [Location.getTime]). */
internal class LocationFix(val location: Location, val fresh: Boolean)

/** Una posizione è "di adesso" se ha al massimo questa età (getCurrentLocation non dà posizioni più vecchie). */
private const val FRESH_MAX_AGE_MS = 30_000L

/**
 * Posizione attuale per il calcolo di un percorso: chiede sempre una misura nuova e precisa
 * (Android la dà dalla memoria solo se di pochi secondi) e aspetta al massimo
 * [timeoutMs]. Se non arriva, l'ultima posizione nota con [LocationFix.fresh] falso, perché si
 * dica di che ora è. Null senza permesso, con la localizzazione spenta o senza nessuna posizione.
 */
@SuppressLint("MissingPermission") // permesso verificato all'inizio
internal suspend fun Context.freshLocation(timeoutMs: Long = 15_000): LocationFix? {
    if (!hasLocationPermission()) return null
    val lm = getSystemService(LocationManager::class.java) ?: return null
    if (!lm.isLocationEnabled) return null
    val providers = enabledProviders(lm)
    val provider = providers.firstOrNull() ?: return null
    val request = LocationRequest.Builder(0)
        .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
        .setDurationMillis(timeoutMs)
        .build()
    val fresh = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Location?> { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            lm.getCurrentLocation(provider, request, signal, mainExecutor) { location -> if (cont.isActive) cont.resume(location) }
        }
    }
    if (fresh != null) {
        saveLastLocation(fresh)
        return LocationFix(fresh, fresh = true)
    }
    val last = lastKnown(lm, providers) ?: return null
    val ageMs = (SystemClock.elapsedRealtimeNanos() - last.elapsedRealtimeNanos) / 1_000_000
    return LocationFix(last, fresh = ageMs <= FRESH_MAX_AGE_MS)
}

private fun enabledProviders(lm: LocationManager) =
    listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

@SuppressLint("MissingPermission") // permesso verificato da chi chiama
private fun lastKnown(lm: LocationManager, providers: List<String>): Location? =
    providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
        .maxByOrNull { it.elapsedRealtimeNanos }

@SuppressLint("MissingPermission") // permesso verificato all'inizio
private suspend fun Context.findLocation(maxAgeMs: Long, timeoutMs: Long): Location? {
    if (!hasLocationPermission()) return null
    val lm = getSystemService(LocationManager::class.java) ?: return null
    if (!lm.isLocationEnabled) return null
    val providers = enabledProviders(lm)
    val lastKnown = lastKnown(lm, providers)
    val ageMs = lastKnown?.let { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 1_000_000 }
    if (lastKnown != null && ageMs != null && ageMs <= maxAgeMs) return lastKnown
    // Nessun motore attivo: niente posizione, non una vecchia spacciata per attuale.
    val provider = providers.firstOrNull() ?: return null
    val fresh = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Location?> { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            lm.getCurrentLocation(provider, signal, mainExecutor) { location -> if (cont.isActive) cont.resume(location) }
        }
    }
    return fresh
}
