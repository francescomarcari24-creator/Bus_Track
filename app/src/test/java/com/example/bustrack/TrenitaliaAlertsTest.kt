package com.example.bustrack

import com.example.bustrack.gtfs.TrenitaliaAlerts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrenitaliaAlertsTest {

    private fun resource(name: String): String =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream(name)) { "manca $name" }.bufferedReader(Charsets.UTF_8).readText()

    private val alerts by lazy {
        TrenitaliaAlerts.parse(resource("trains/infomobilita-regionale.html"), resource("trains/infomobilita-generale.html"))
    }

    @Test
    fun solo_gli_avvisi_del_lazio() {
        alerts.forEach { println("${it.routeLabels} ${it.header} | ${it.description?.lineSequence()?.first()} | ${it.url}") }
        // INFOLAVORI LAZIO del 5/12/2026: 12 avvisi (i due link finali senza periodo non lo sono).
        assertEquals(12, alerts.size)
        assertTrue(alerts.all { it.header.startsWith("Trenitalia · ") })
        // Niente dalle altre regioni né dalle notizie nazionali (Bari - Pescara, Napoli - Villa Literno).
        assertTrue(alerts.none { "Pescara: circolazione" in it.header || "Villa Literno" in it.header })
    }

    @Test
    fun linee_fl_dai_titoli() {
        fun lines(title: String) = alerts.filter { it.header == "Trenitalia · $title" }.map { it.routeLabels }.distinct()
        assertEquals(listOf(listOf("FL1")), lines("Linea Orte - Fiumicino Aeroporto"))
        assertEquals(listOf(listOf("FL1", "FL4")), lines("Linee Roma - Fiumicino Aeroporto e Roma - Velletri"))
        assertEquals(listOf(listOf("FL2", "FL3", "FL4", "FL5")), lines("Linee Roma - Ancona / Viterbo / Pisa / Pescara / Vigna Clara / Velletri"))
        assertEquals(listOf(listOf("FL3", "FL5")), lines("Linee Roma - Viterbo e Roma - Pisa"))
        assertEquals(listOf(listOf("FL5")), lines("Linea Roma - Pisa"))
        // Avezzano - Cassino e Terni - Sulmona non sono linee FL.
        assertEquals(listOf(emptyList<String>()), lines("Linee Terni - Sulmona e Avezzano - Cassino"))
    }

    @Test
    fun testo_periodo_e_link() {
        val a = alerts.first { it.header == "Trenitalia · Linea Orte - Fiumicino Aeroporto" }
        val text = a.description!!
        assertTrue(text, text.startsWith("Da martedì 17 novembre a sabato 12 dicembre:\nLavori di manutenzione programmata a Monterotondo."))
        assertEquals("https://www.trenitalia.com/content/dam/trenitalia/tcom/allegati/trenitalia/infomobilita/Monterotondo-Mentana.pdf", a.url)
    }

    @Test
    fun notizie_di_circolazione_solo_sulle_linee_fl() {
        assertEquals(listOf("FL7"), TrenitaliaAlerts.linesOf("Linea Roma - Napoli via Formia: circolazione rallentata"))
        assertEquals(emptyList<String>(), TrenitaliaAlerts.linesOf("Linea Bari - Pescara: circolazione regolare"))
        assertEquals(listOf("FL2"), TrenitaliaAlerts.linesOf("Linea Bari - Pescara", lazio = true))
        assertEquals(emptyList<String>(), TrenitaliaAlerts.linesOf("Linea Ventimiglia - Cuneo: circolazione sospesa"))
    }

    @Test
    fun pagine_mancanti() {
        assertEquals(emptyList<Any>(), TrenitaliaAlerts.parse(null, null))
        assertEquals(emptyList<Any>(), TrenitaliaAlerts.parse("<ul></ul>", "non html"))
    }

    // ---- periodi di validità

    private val today = java.time.LocalDate.of(2026, 12, 6)
    private val rome = java.time.ZoneId.of("Europe/Rome")

    /** Periodi come coppie di date "inizio..fine" (per leggere meglio i test). */
    private fun days(period: String): List<String> = TrenitaliaAlerts.periods(period, today).map { (a, b) ->
        fun d(e: Long?) = java.time.Instant.ofEpochSecond(e!!).atZone(rome).toLocalDate().toString()
        "${d(a)}..${d(b)}"
    }

    @Test
    fun periodi_da_a() {
        assertEquals(listOf("2026-11-02..2026-12-12"), days("Da lunedì 2 novembre a sabato 12 dicembre"))
        assertEquals(listOf("2026-11-01..2026-12-12"), days("Da domenica 1° novembre a sabato 12 dicembre"))
        assertEquals(listOf("2026-12-04..2026-12-06"), days("Da venerdì 4 a domenica 6 dicembre"))
        assertEquals(listOf("2026-12-04..2026-12-07", "2026-12-11..2026-12-12"),
            days("Da venerdì 4 a lunedì 7 e da venerdì 11 a sabato 12 dicembre"))
        assertEquals(listOf("2026-09-30..2026-12-12"), days("Dalle ore 23:00 di mercoledì 30 settembre a sabato 12 dicembre"))
        assertEquals(listOf("2026-11-26..2026-12-13"), days("In alcune notti da giovedì 26 novembre a domenica 13 dicembre"))
    }

    @Test
    fun periodi_giorni_e_notti() {
        assertEquals(listOf("2026-12-08..2026-12-09"), days("Nella notte tra martedì 8 e mercoledì 9 dicembre"))
        assertEquals(listOf("2026-12-07..2026-12-07", "2026-12-09..2026-12-09"), days("Nei giorni 7 e 9 dicembre 2026"))
        assertEquals(listOf("2026-12-05..2026-12-05", "2026-12-06..2026-12-06"), days("Sabato 5 e domenica 6 dicembre"))
        // Anno mancante: gennaio letto a dicembre è l'anno dopo.
        assertEquals(listOf("2027-01-05..2027-01-10"), days("Da martedì 5 a domenica 10 gennaio"))
        // Nessuna data: sempre valido.
        assertEquals(emptyList<String>(), days("Fino a nuova comunicazione"))
    }

    @Test
    fun notte_futura_non_vale_oggi() {
        val p = TrenitaliaAlerts.periods("Nella notte tra martedì 8 e mercoledì 9 dicembre", today)
        val alert = com.example.bustrack.gtfs.ServiceAlert("x", "h", null, emptyList(), emptyList(), p)
        val at = { y: Int, m: Int, d: Int, h: Int -> java.time.LocalDateTime.of(y, m, d, h, 0).atZone(rome).toEpochSecond() }
        assertTrue(!alert.isActiveAt(at(2026, 12, 6, 18)))
        assertTrue(alert.isActiveAt(at(2026, 12, 8, 23)))
        assertTrue(alert.isActiveAt(at(2026, 12, 9, 2)))
        assertTrue(!alert.isActiveAt(at(2026, 12, 10, 8)))
    }

    @Test
    fun avvisi_del_file_hanno_il_periodo() {
        // Tutti gli avvisi INFOLAVORI hanno il periodo in grassetto: nessuno resta senza date.
        val lavori = alerts.filter { it.description?.firstOrNull()?.isLetter() == true && ":" in it.description!!.lineSequence().first() }
        assertTrue(lavori.isNotEmpty())
        assertTrue(lavori.filter { it.activePeriods.isEmpty() }.joinToString { it.description!!.lineSequence().first() },
            lavori.all { it.activePeriods.isNotEmpty() })
    }
}
