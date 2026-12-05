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
}
