package com.example.bustrack.gtfs

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Tempo reale dei treni FL da ViaggiaTreno (il servizio pubblico di Trenitalia/RFI usato dal sito
 * viaggiatreno.it): partenze da una stazione con ritardo e binario. Non è un'API documentata: se
 * cambia o non risponde, l'app mostra gli orari programmati. Gli id delle stazioni dell'app ("S08409")
 * sono già i codici di ViaggiaTreno; i treni si riconoscono dal numero.
 */
object ViaggiaTreno {
    private const val TAG = "BusTrack"
    // Risponde solo in HTTP (la versione HTTPS rimanda qui): permesso in res/xml/network_security_config.xml.
    private const val BASE = "http://www.viaggiatreno.it/infomobilita/resteasy/viaggiatreno/"
    private val ROME: ZoneId = ZoneId.of("Europe/Rome")
    /** Formato della data nell'indirizzo, quello di JavaScript: "Sat Dec 05 2026 08:00:00 GMT+0100". */
    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE MMM dd yyyy HH:mm:ss 'GMT'Z", Locale.US)

    data class Departure(
        val trainNumber: String,
        /** Orario programmato di partenza da questa stazione, epoch secondi. */
        val scheduled: Long,
        /** Ritardo in minuti, se il treno è già in viaggio (null prima della partenza dall'origine). */
        val delayMinutes: Int?,
        /** Binario effettivo se già assegnato, altrimenti quello programmato. */
        val platform: String?,
        val notDeparted: Boolean,
        /** Provvedimento di soppressione (campo `provvedimento` = 1). */
        val cancelled: Boolean,
    )

    /** Partenze dalla stazione [stationId] a partire da [fromEpoch] (circa le due ore successive). */
    fun departures(stationId: String, fromEpoch: Long): List<Departure> {
        val date = DATE.format(ZonedDateTime.ofInstant(java.time.Instant.ofEpochSecond(fromEpoch), ROME))
        val url = BASE + "partenze/" + stationId + "/" + URLEncoder.encode(date, "UTF-8").replace("+", "%20")
        return parseDepartures(get(url))
    }

    /** Legge la risposta JSON di `partenze` (pubblica per i test). */
    fun parseDepartures(json: String): List<Departure> {
        val array = JSONArray(json)
        return buildList {
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val number = o.opt("numeroTreno")?.toString()?.takeIf { it.isNotBlank() && it != "null" } ?: continue
                val scheduledMs = o.optLong("orarioPartenza", 0L).takeIf { it > 0 } ?: continue
                add(
                    Departure(
                        trainNumber = number,
                        scheduled = scheduledMs / 1000,
                        delayMinutes = o.intOrNull("ritardo"),
                        platform = o.textOrNull("binarioEffettivoPartenzaDescrizione")
                            ?: o.textOrNull("binarioProgrammatoPartenzaDescrizione"),
                        notDeparted = o.optBoolean("nonPartito", false),
                        cancelled = o.intOrNull("provvedimento") == 1,
                    )
                )
            }
        }
    }

    private fun JSONObject.intOrNull(key: String): Int? =
        if (isNull(key)) null else (opt(key) as? Number)?.toInt() ?: optString(key).trim().toIntOrNull()

    private fun JSONObject.textOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

    /**
     * Pagina dell'infomobilità di Trenitalia (frammento HTML): [regional] = true per gli "INFOLAVORI"
     * di ogni regione, false per le notizie di circolazione e le informazioni sul trasporto regionale.
     */
    fun infomobility(regional: Boolean): String = get(BASE + "infomobilitaRSS/" + regional, accept = "text/html, */*")

    private fun get(url: String, accept: String = "application/json"): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            // Con lo user agent di base delle librerie HTTP il servizio risponde 403.
            conn.setRequestProperty("User-Agent", "BusTrack")
            // L'infomobilità (HTML) risponde 406 se si chiede solo JSON.
            conn.setRequestProperty("Accept", accept)
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code da ViaggiaTreno")
            val started = System.nanoTime()
            return conn.inputStream.bufferedReader(Charsets.UTF_8).readText().also {
                Log.d(TAG, "ViaggiaTreno: ${url.substringAfter("viaggiatreno/").substringBefore('/', "")} in ${(System.nanoTime() - started) / 1_000_000} ms")
            }
        } finally {
            conn.disconnect()
        }
    }
}
