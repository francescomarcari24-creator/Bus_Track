package com.example.bustrack.gtfs

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

/**
 * Tempo reale dei bus Cotral dalla pagina "Bus in tempo reale" del sito di Cotral
 * (`cotralspa.it/bus-in-tempo-reale/?codicePalina=f3583`): non è un dato aperto né un'API documentata,
 * è la pagina HTML che vede chi usa il sito. Per ogni corsa delle 2 ore successive riporta l'orario
 * programmato alla palina, il numero del bus, il capolinea con il suo codice e, se il bus è
 * tracciato, "In orario" oppure "In arrivo alle HH:MM". I codici delle paline sono gli stessi del
 * GTFS (le fermate dell'app sono "CB" + codice). Se la pagina cambia o non risponde restano gli
 * orari programmati. Kotlin puro tranne il download: [parse] e [apply] sono testati.
 */
object CotralRealtime {
    private const val URL_PAGE = "https://cotralspa.it/bus-in-tempo-reale/?codicePalina="
    private val ROME: ZoneId = ZoneId.of("Europe/Rome")

    data class Pass(
        /** Orario programmato alla palina, "HH:MM". */
        val scheduled: String,
        /** Numero del bus (assente se non ancora assegnato). */
        val busNumber: String?,
        /** Codice Cotral del capolinea ("f2818"). */
        val destinationCode: String?,
        /** true = bus tracciato ("In orario" o "In arrivo alle…"). */
        val live: Boolean,
        /** "In arrivo alle HH:MM": orario previsto; null se in orario o senza tempo reale. */
        val expected: String?,
    )

    /** Passaggi alla palina [code] (codice Cotral, senza il prefisso "CB"). */
    fun passes(code: String): List<Pass> = parse(get(URL_PAGE + URLEncoder.encode(code, "UTF-8")))

    private val CARD = Regex("""data-tw-controller="single-stop"""")
    private val LIVE = Regex("""data-is-live="(true|false)"""")
    private val TEXT = Regex(""">([^<>]+)<""")
    private val TIME = Regex("""^\d{1,2}:\d{2}$""")
    private val DEST_CODE = Regex("""\(([A-Za-z]?\d+)\)\s*$""")
    private val EXPECTED = Regex("""In arrivo alle (\d{1,2}:\d{2})""")

    /** Legge le schede delle corse dalla pagina (pubblica per i test). */
    fun parse(html: String): List<Pass> {
        val parts = CARD.split(html)
        if (parts.size < 2) return emptyList()
        return parts.drop(1).mapNotNull { raw ->
            val card = raw.substringBefore("icon-chevron-right")
            val texts = TEXT.findAll(card).map { HtmlEntities.clean(it.groupValues[1]).trim() }.filter { it.isNotEmpty() }.toList()
            val scheduled = texts.firstOrNull { TIME.matches(it) } ?: return@mapNotNull null
            val busIdx = texts.indexOfFirst { it.startsWith("Bus n") }
            // "Bus n." seguito dal numero; senza numero segue subito il capolinea "COMUNE | Fermata (f123)".
            val bus = texts.getOrNull(busIdx + 1)?.takeIf { busIdx >= 0 && it.all(Char::isDigit) }
            val destination = texts.firstOrNull { DEST_CODE.containsMatchIn(it) && it.contains('|') }
            Pass(
                scheduled = scheduled.padStart(5, '0'),
                busNumber = bus,
                destinationCode = destination?.let { DEST_CODE.find(it)?.groupValues?.get(1) },
                live = LIVE.find(card)?.groupValues?.get(1) == "true",
                expected = texts.firstNotNullOfOrNull { EXPECTED.find(it)?.groupValues?.get(1)?.padStart(5, '0') },
            )
        }
    }

    /**
     * Applica i passaggi live agli orari programmati della palina: una corsa si riconosce dall'orario
     * programmato (al minuto, ±1) e dal capolinea ([lastStopOf]: corsa → fermata finale "CB…", null se
     * non è uno dei capolinea delle schede: allora la corsa non si abbina).
     */
    fun apply(scheduled: List<Arrival>, passes: List<Pass>, lastStopOf: (String) -> String?): List<Arrival> {
        val matched = match(scheduled, passes, lastStopOf)
        return scheduled.mapIndexed { i, a ->
            val p = matched[i] ?: return@mapIndexed a
            if (!p.live) return@mapIndexed a.copy(vehicleId = p.busNumber)
            val scheduledMinute = a.time - a.time % 60
            val delay = delayOf(p)
            a.copy(time = scheduledMinute + delay, delaySeconds = delay.toInt(), isRealtime = true, vehicleId = p.busNumber)
        }
    }

    /**
     * Corse che il sito mostra ma che non sono nell'orario pubblicato (es. corse aggiunte): schede non
     * abbinate a nessuna corsa di [scheduled] e senza nessuna corsa programmata allo stesso minuto (±1),
     * qualunque sia il capolinea, così una corsa abbinata male non compare due volte. [now]: per dare
     * la data all'orario "HH:MM" (quella che lo rende più vicino ad adesso).
     */
    fun extras(scheduled: List<Arrival>, passes: List<Pass>, lastStopOf: (String) -> String?, now: Long): List<Pass> {
        val used = match(scheduled, passes, lastStopOf).values.toSet()
        val minutes = scheduled.map { Instant.ofEpochSecond(it.time).atZone(ROME).toLocalTime() }
        return passes.filter { p ->
            if (p in used) return@filter false
            val t = runCatching { LocalTime.parse(p.scheduled) }.getOrNull() ?: return@filter false
            minutes.none { minutesBetween(it.withSecond(0).withNano(0), t) <= 1 }
        }
    }

    /** Orario previsto (epoch secondi) di una scheda: orario programmato, nel giorno più vicino a [now], più il ritardo. */
    fun expectedEpoch(p: Pass, now: Long): Long? {
        val t = runCatching { LocalTime.parse(p.scheduled) }.getOrNull() ?: return null
        val today = Instant.ofEpochSecond(now).atZone(ROME).toLocalDate()
        val epoch = listOf(today.minusDays(1), today, today.plusDays(1))
            .map { it.atTime(t).atZone(ROME).toEpochSecond() }
            .minBy { abs(it - now) }
        return epoch + delayOf(p)
    }

    /** Ritardo della scheda in secondi: previsto meno programmato (al minuto, come li scrive Cotral). */
    fun delayOf(p: Pass): Long {
        if (!p.live) return 0L
        val planned = runCatching { LocalTime.parse(p.scheduled) }.getOrNull() ?: return 0L
        val t = p.expected?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: return 0L
        // Anche a cavallo della mezzanotte.
        var d = (t.toSecondOfDay() - planned.toSecondOfDay()).toLong()
        if (d > 12 * 3600) d -= 24 * 3600
        if (d < -12 * 3600) d += 24 * 3600
        return d
    }

    /** Scheda abbinata a ogni corsa di [scheduled] (per indice), con le regole di [apply]. */
    private fun match(scheduled: List<Arrival>, passes: List<Pass>, lastStopOf: (String) -> String?): Map<Int, Pass> {
        val free = passes.filter { it.live || it.busNumber != null }.toMutableList()
        val out = HashMap<Int, Pass>()
        scheduled.forEachIndexed { i, a ->
            val minute = Instant.ofEpochSecond(a.time).atZone(ROME).toLocalTime().withSecond(0).withNano(0)
            val last = lastStopOf(a.tripId)?.removePrefix("CB")
            val p = free.firstOrNull { p ->
                val t = runCatching { LocalTime.parse(p.scheduled) }.getOrNull() ?: return@firstOrNull false
                minutesBetween(minute, t) <= 1 && (p.destinationCode == null || p.destinationCode.equals(last, ignoreCase = true))
            } ?: return@forEachIndexed
            free -= p
            out[i] = p
        }
        return out
    }

    private fun minutesBetween(a: LocalTime, b: LocalTime): Int {
        val d = abs(a.toSecondOfDay() - b.toSecondOfDay()) / 60
        return minOf(d, 24 * 60 - d)
    }

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) BusTrack")
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code dal sito Cotral")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
