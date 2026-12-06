package com.example.bustrack

import com.example.bustrack.ui.NavFrequent
import com.example.bustrack.ui.Place
import com.example.bustrack.ui.PlaceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavFrequentTest {
    private val home = Place("Casa", null, 41.9000, 12.5000, PlaceKind.HOME)
    private val work = Place("Lavoro", null, 41.8700, 12.4800, PlaceKind.WORK)
    private val termini = Place("Termini", null, 41.9010, 12.5010 + 0.03, PlaceKind.STOP)
    // A 50 m da Termini: stesso luogo.
    private val terminiNear = Place("Termini (MA)", null, 41.9014, 12.5310, PlaceKind.STOP)

    @Test
    fun countsSamePlacesTogetherAndShowsFrequentOnly() {
        var items = NavFrequent.record(emptyList(), home, work, 1)
        assertEquals(emptyList<Any>(), NavFrequent.pick(items))
        items = NavFrequent.record(items, home, work, 2)
        items = NavFrequent.record(items, null, termini, 3)
        items = NavFrequent.record(items, null, terminiNear, 4)
        items = NavFrequent.record(items, null, terminiNear, 5)
        val top = NavFrequent.pick(items)
        assertEquals(2, top.size)
        // Più frequente prima; il nome è quello dell'ultima volta.
        assertEquals("Termini (MA)", top[0].to.name)
        assertEquals(3, top[0].count)
        assertNull(top[0].from)
        assertEquals("Casa", top[1].from?.name)
        assertEquals(2, top[1].count)
        // Dalla posizione e da Casa verso la stessa meta sono viaggi diversi.
        items = NavFrequent.record(items, home, termini, 6)
        assertEquals(3, items.size)
    }

    @Test
    fun keepsOnlyMostRecent() {
        var items = emptyList<com.example.bustrack.ui.FrequentTrip>()
        repeat(NavFrequent.MAX_STORED + 5) { i ->
            items = NavFrequent.record(items, null, Place("P$i", null, 41.0 + i * 0.01, 12.0, PlaceKind.ADDRESS), i.toLong())
        }
        assertEquals(NavFrequent.MAX_STORED, items.size)
        assertEquals("P${NavFrequent.MAX_STORED + 4}", items.first().to.name)
    }
}
