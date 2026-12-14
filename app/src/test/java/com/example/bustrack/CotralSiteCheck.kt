package com.example.bustrack

import com.example.bustrack.gtfs.CotralRealtime
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneId

/**
 * Controllo della pagina "Bus in tempo reale" del sito Cotral, che l'app legge per il tempo reale
 * dei bus Cotral (non è un'API: se Cotral cambia la pagina la lettura si rompe senza errori).
 * Gira solo con COTRAL_SITE_CHECK=1, ogni mattina dal workflow .github/workflows/cotral-site.yml,
 * e solo di giorno a Roma (07:00–20:59): ai capolinea più trafficati (Anagnina, Ponte Mammolo)
 * in quelle ore ci sono sempre corse programmate nelle due ore successive, quindi nessuna scheda
 * letta vuol dire pagina cambiata. Di notte il controllo si salta: GitHub può ritardare i workflow
 * programmati di molte ore e a notte fonda le paline possono non avere corse, il che non è un
 * cambiamento della pagina. Se fallisce GitHub manda un'email.
 */
class CotralSiteCheck {
    @Test
    fun busiestStopsHavePasses() {
        assumeTrue(System.getenv("COTRAL_SITE_CHECK") == "1")
        val hour = LocalTime.now(ZoneId.of("Europe/Rome")).hour
        assumeTrue("Controllo saltato: a Roma sono le $hour, di notte le paline possono non avere corse", hour in 7..20)
        val stops = listOf("f3583", "f9014")
        val all = stops.associateWith { CotralRealtime.passes(it) }
        all.forEach { (stop, p) -> println("$stop: ${p.size} passaggi, ${p.count { it.live }} live, ${p.count { it.busNumber != null }} con il numero del bus") }
        val passes = all.values.flatten()
        assertTrue("Nessun passaggio letto dalle paline $stops: la pagina del sito Cotral è cambiata?", passes.isNotEmpty())
        assertTrue("Passaggi senza capolinea: il formato delle schede è cambiato?", passes.all { it.destinationCode != null })
        assertTrue(
            "Nessun bus tracciato né numero del bus: il formato dello stato è cambiato?",
            passes.any { it.live || it.busNumber != null },
        )
    }
}
