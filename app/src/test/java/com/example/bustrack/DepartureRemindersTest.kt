package com.example.bustrack

import com.example.bustrack.navigation.DepartureReminder
import com.example.bustrack.navigation.DepartureReminders
import com.example.bustrack.navigation.DepartureReminders.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.ZoneId

class DepartureRemindersTest {
    // Sabato 5 dicembre 2026.
    private fun at(day: Int, h: Int, m: Int) = LocalDateTime.of(2026, 12, day, h, m).atZone(ZoneId.of("Europe/Rome")).toEpochSecond()
    private val weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    private fun reminder(days: Set<DayOfWeek> = weekdays) = DepartureReminder(1, "work", "home", 8 * 60 + 30, days)

    @Test
    fun nextOccurrenceSkipsOtherDaysAndDone() {
        // Sabato: il prossimo giorno feriale è lunedì 7.
        assertEquals(at(7, 8, 30), DepartureReminders.nextOccurrence(reminder(), at(5, 10, 0), done = null))
        // Lunedì alle 7: oggi alle 8:30; se oggi è già stato notificato, martedì.
        assertEquals(at(7, 8, 30), DepartureReminders.nextOccurrence(reminder(), at(7, 7, 0), done = null))
        assertEquals(at(8, 8, 30), DepartureReminders.nextOccurrence(reminder(), at(7, 7, 0), done = at(7, 8, 30)))
        // Lunedì dopo le 8:30: martedì.
        assertEquals(at(8, 8, 30), DepartureReminders.nextOccurrence(reminder(), at(7, 9, 0), done = null))
        assertNull(DepartureReminders.nextOccurrence(reminder(emptySet()), at(7, 7, 0), done = null))
    }

    @Test
    fun stepRechecksThenNotifies() {
        val target = at(7, 8, 30)
        // Partenza alle 7:55: alle 6:30 si ricalcola alle 7:35, alle 7:40 un minuto prima, alle 7:54 si avvisa.
        assertEquals(Step.Recheck(at(7, 7, 35)), DepartureReminders.step(at(7, 7, 55), at(7, 6, 30), target))
        assertEquals(Step.Recheck(at(7, 7, 54)), DepartureReminders.step(at(7, 7, 55), at(7, 7, 40), target))
        assertEquals(Step.Notify, DepartureReminders.step(at(7, 7, 55), at(7, 7, 54), target))
        // Partenza già passata da poco (ritardo del calcolo): si avvisa lo stesso; da più di 10 minuti no.
        assertEquals(Step.Notify, DepartureReminders.step(at(7, 7, 55), at(7, 8, 0), target))
        assertEquals(Step.Skip, DepartureReminders.step(at(7, 7, 55), at(7, 8, 10), target))
        // Nessun percorso: si riprova ogni 15 minuti finché manca più di un'ora all'arrivo...
        assertEquals(Step.Recheck(at(7, 7, 15)), DepartureReminders.step(null, at(7, 7, 0), target))
        assertEquals(Step.Recheck(at(7, 7, 40)), DepartureReminders.step(null, at(7, 7, 25), target))
        // ...poi si avvisa che non c'è.
        assertEquals(Step.NoRoute, DepartureReminders.step(null, at(7, 7, 35), target))
        assertEquals(Step.NoRoute, DepartureReminders.step(null, at(7, 8, 10), target))
    }
}
