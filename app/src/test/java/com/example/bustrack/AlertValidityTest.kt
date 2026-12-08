package com.example.bustrack

import com.example.bustrack.gtfs.ServiceAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AlertValidityTest {
    private val rome = ZoneId.of("Europe/Rome")
    private fun start(d: LocalDate) = d.atStartOfDay(rome).toEpochSecond()
    private fun end(d: LocalDate) = d.plusDays(1).atStartOfDay(rome).toEpochSecond() - 1
    private fun alert(vararg p: Pair<Long?, Long?>) = ServiceAlert("id", "t", null, emptyList(), emptyList(), p.toList())
    private val today = LocalDate.of(2026, 12, 8)
    private val now = start(today) + 12 * 3600

    @Test
    fun currentPeriodShowsItsEnd() {
        val a = alert(start(LocalDate.of(2026, 11, 2)) to end(LocalDate.of(2026, 12, 12)))
        assertEquals("In vigore fino al 12/12", a.validityLabel(now, rome))
    }

    @Test
    fun futureNightAndSingleDay() {
        assertEquals("Dal 10/12 all'11/12", alert(start(LocalDate.of(2026, 12, 10)) to end(LocalDate.of(2026, 12, 11))).validityLabel(now, rome))
        assertEquals("Il 9/12", alert(start(LocalDate.of(2026, 12, 9)) to end(LocalDate.of(2026, 12, 9))).validityLabel(now, rome))
    }

    @Test
    fun currentThenNextDates() {
        val a = alert(
            start(today) to end(today),
            start(LocalDate.of(2026, 12, 11)) to end(LocalDate.of(2026, 12, 12)),
            start(LocalDate.of(2026, 12, 18)) to end(LocalDate.of(2026, 12, 18)),
        )
        assertEquals("In vigore fino all'8/12 · poi dall'11/12 al 12/12 e altre date", a.validityLabel(now, rome))
    }

    @Test
    fun noLabelWithoutUsefulEnd() {
        assertNull(alert().validityLabel(now, rome))
        assertNull(alert(null to null).validityLabel(now, rome))
        assertNull(alert(start(today) to start(LocalDate.of(2030, 1, 1))).validityLabel(now, rome))
    }
}
