package com.example.bustrack

import com.example.bustrack.gtfs.Stop
import com.example.bustrack.ui.LegView
import com.example.bustrack.ui.connectionRisk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionRiskTest {
    private fun stop(id: String) = Stop(id, null, id, 41.9, 12.5)
    private fun ride(trip: String, from: String, to: String, dep: Long, arr: Long) =
        LegView.Ride(dep, arr, trip, "r", trip, null, stop(from), stop(to), 2, DoubleArray(0), DoubleArray(0))
    private fun walk(dep: Long, arr: Long) = LegView.Walk(dep, arr, 100, emptyList(), null, DoubleArray(0), DoubleArray(0))

    // A piedi 0–300, bus A 300–1200 fino a X, 2 minuti a piedi, bus B da Y alle 1500.
    private val legs = listOf(walk(0, 300), ride("A", "P", "X", 300, 1200), walk(1200, 1320), ride("B", "Y", "Z", 1500, 2400), walk(2400, 2500))

    @Test
    fun onTimeIsSafe() {
        assertNull(connectionRisk(legs, 0, emptyMap()))
        // 3 minuti di ritardo: 1380 + 2 min a piedi = 1500, ancora in tempo; 4 minuti: 1560 > 1500, a rischio.
        assertNull(connectionRisk(legs, 0, mapOf("A|X" to 1380L)))
        assertEquals(Triple(1, 3, 1440L), connectionRisk(legs, 0, mapOf("A|X" to 1440L)))
        // Ritardo anche di B: la coincidenza regge.
        assertNull(connectionRisk(legs, 0, mapOf("A|X" to 1440L, "B|Y" to 1620L)))
    }

    @Test
    fun onlyNextConnectionFromCurrentLeg() {
        // Già su B (tratto 3): nessun cambio dopo.
        assertNull(connectionRisk(legs, 3, mapOf("A|X" to 5000L)))
        // A bordo di A (tratto 1): il rischio conta.
        assertEquals(Triple(1, 3, 1500L), connectionRisk(legs, 1, mapOf("A|X" to 1500L)))
    }

    @Test
    fun alreadyTightPlanIsNotARisk() {
        // Stessa fermata: serve un minuto per cambiare. Programmato con 2 minuti, 90 s di ritardo bastano.
        val same = listOf(ride("A", "P", "X", 0, 1000), ride("B", "X", "Z", 1120, 2000))
        assertNull(connectionRisk(same, 0, mapOf("A|X" to 1060L)))
        assertEquals(Triple(0, 1, 1090L), connectionRisk(same, 0, mapOf("A|X" to 1090L)))
        // Cambio programmato già stretto (non è un ritardo): non si propone niente.
        val tight = listOf(ride("A", "P", "X", 0, 1000), ride("B", "X", "Z", 1000, 2000))
        assertNull(connectionRisk(tight, 0, mapOf("A|X" to 1000L)))
    }
}
