package com.example.bustrack

import com.example.bustrack.gtfs.Arrival
import com.example.bustrack.gtfs.CotralRealtime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Pagina "Bus in tempo reale" del sito Cotral: lettura delle schede e abbinamento alle corse. */
class CotralRealtimeTest {
    private val html = requireNotNull(javaClass.classLoader!!.getResourceAsStream("cotral_realtime.html")) { "manca la pagina" }
        .bufferedReader(Charsets.UTF_8).readText()

    @Test
    fun parsesCards() {
        val passes = CotralRealtime.parse(html)
        assertEquals(13, passes.size)
        val first = passes[0]
        assertEquals("21:40", first.scheduled)
        assertEquals("9530", first.busNumber)
        assertEquals("f2818", first.destinationCode)
        assertFalse(first.live)
        val sora = passes[1]
        assertTrue(sora.live)
        assertNull(sora.expected)
        assertEquals("f5890", sora.destinationCode)
        // Senza numero del bus.
        assertNull(passes.first { it.scheduled == "23:05" }.busNumber)
        val late = passes.last()
        assertEquals("21:35", late.scheduled)
        assertEquals("21:41", late.expected)
        assertEquals("f10921", late.destinationCode)
        assertTrue(CotralRealtime.parse("<html>nessuna corsa</html>").isEmpty())
    }

    private fun at(h: Int, m: Int) = LocalDateTime.of(2026, 12, 5, h, m).atZone(ZoneId.of("Europe/Rome")).toEpochSecond()

    private fun arrival(trip: String, time: Long) =
        Arrival(trip, "CBX", "X", "Meta", "CBf1", time, null, null, isRealtime = false)

    @Test
    fun appliesToScheduled() {
        val passes = listOf(
            CotralRealtime.Pass("21:35", "6610", "f10921", live = true, expected = "21:41"),
            CotralRealtime.Pass("22:00", "0150", "f5890", live = true, expected = null),
            CotralRealtime.Pass("22:00", "6678", "f14308", live = false, expected = null),
        )
        val last = mapOf("a" to "CBf10921", "b" to "CBf14308", "c" to "CBf5890", "d" to "CBf999")
        val out = CotralRealtime.apply(
            listOf(arrival("a", at(21, 35)), arrival("b", at(22, 0)), arrival("c", at(22, 0)), arrival("d", at(22, 30))),
            passes,
        ) { last[it] }
        // In ritardo di 6 minuti.
        assertTrue(out[0].isRealtime); assertEquals(360, out[0].delaySeconds); assertEquals(at(21, 41), out[0].time); assertEquals("6610", out[0].vehicleId)
        // Stesso orario, capolinea diverso: senza tempo reale (solo il numero del bus).
        assertFalse(out[1].isRealtime); assertEquals("6678", out[1].vehicleId)
        // In orario.
        assertTrue(out[2].isRealtime); assertEquals(0, out[2].delaySeconds); assertEquals(at(22, 0), out[2].time)
        // Nessuna scheda: resta programmato.
        assertFalse(out[3].isRealtime); assertNull(out[3].vehicleId)
    }

    @Test
    fun extrasAreCardsWithoutAnyScheduledTrip() {
        val passes = listOf(
            CotralRealtime.Pass("21:35", "6610", "f10921", live = true, expected = "21:41"), // abbinata
            CotralRealtime.Pass("21:36", "7001", "f999", live = true, expected = null),     // stesso minuto ±1: no
            CotralRealtime.Pass("23:06", "7018", "f00018", live = true, expected = "23:10"), // corsa in più
            CotralRealtime.Pass("23:20", null, "f5890", live = false, expected = null),      // in più, senza tempo reale
        )
        val scheduled = listOf(arrival("a", at(21, 35)))
        val extras = CotralRealtime.extras(scheduled, passes, { "CBf10921" }, now = at(21, 0))
        assertEquals(listOf("23:06", "23:20"), extras.map { it.scheduled })
        assertEquals(at(23, 10), CotralRealtime.expectedEpoch(extras[0], at(21, 0)))
        assertEquals(240L, CotralRealtime.delayOf(extras[0]))
        assertEquals(at(23, 20), CotralRealtime.expectedEpoch(extras[1], at(21, 0)))
        assertEquals(0L, CotralRealtime.delayOf(extras[1]))
    }

    @Test
    fun expectedEpochPicksNearestDay() {
        // Alle 23:50 una corsa delle 00:10 è di domani; alle 00:10 una delle 23:55 è di ieri.
        val p = CotralRealtime.Pass("00:10", null, "f1", live = false, expected = null)
        assertEquals(at(23, 50) + 20 * 60, CotralRealtime.expectedEpoch(p, at(23, 50)))
        val q = CotralRealtime.Pass("23:55", null, "f1", live = false, expected = null)
        assertEquals(at(0, 10) - 15 * 60, CotralRealtime.expectedEpoch(q, at(0, 10)))
    }
}
