package com.example.bustrack

import com.example.bustrack.routing.DayTimetable
import com.example.bustrack.routing.JourneyLeg
import com.example.bustrack.routing.PlanOptions
import com.example.bustrack.routing.PlannedJourney
import com.example.bustrack.routing.RoutePlanner
import com.example.bustrack.routing.Timetable
import com.example.bustrack.routing.TripInfo
import com.example.bustrack.routing.WalkGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Numero e ordine delle proposte del navigatore (vedi RoutePlanner.MIN_OPTIONS). */
class RoutePlannerOptionsTest {

    private val h8 = 8 * 3600L

    /**
     * Fermata 0 alla partenza, fermata 1 alla meta (~5,5 km, non collegate a piedi), tre linee
     * dirette 0 -> 1: A 20 minuti (corse 8:00 e 8:20), B 30 minuti (8:05), C 40 minuti (8:10).
     * RAPTOR da solo trova solo la A delle 8:00: le altre sono "peggiori" su tutto.
     */
    private fun planner(routeType: IntArray = intArrayOf(3, 3, 3)): RoutePlanner {
        // Percorsi RAPTOR: 0 = A, 1 = B, 2 = C. Corse in ordine di percorso e di partenza.
        val starts = intArrayOf(8 * 3600, 8 * 3600 + 1200, 8 * 3600 + 300, 8 * 3600 + 600)
        val trips = arrayOf(TripInfo("a1", "A", null), TripInfo("a2", "A", null), TripInfo("b1", "B", null), TripInfo("c1", "C", null))
        val tt = Timetable(
            stopCount = 2,
            routeStopStart = intArrayOf(0, 2, 4, 6),
            routeStops = intArrayOf(0, 1, 0, 1, 0, 1),
            routeOffsets = intArrayOf(0, 1200, 0, 1800, 0, 2400),
            routeTripStart = intArrayOf(0, 2, 3, 4),
            tripStart = starts,
            tripRef = intArrayOf(0, 1, 2, 3),
            footStart = intArrayOf(0, 0, 0),
            footTo = IntArray(0),
            footSec = IntArray(0),
        )
        val day = DayTimetable(
            date = LocalDate.of(2026, 12, 7),
            timetable = tt,
            stopIds = arrayOf("s0", "s1"),
            stopIndex = mapOf("s0" to 0, "s1" to 1),
            trips = trips,
            routeType = routeType,
            footSecFlat = IntArray(0),
        )
        val graph = WalkGraph(
            nodeLat = doubleArrayOf(41.90, 41.95),
            nodeLon = doubleArrayOf(12.50, 12.50),
            edgeA = IntArray(0), edgeB = IntArray(0), edgeLength = FloatArray(0),
            edgeName = IntArray(0), edgeKind = ByteArray(0), names = emptyArray(),
        )
        return RoutePlanner(
            graph, day,
            stopLat = doubleArrayOf(41.90, 41.95), stopLon = doubleArrayOf(12.50, 12.50),
            dayStartEpoch = 0, stopNode = intArrayOf(0, 1), stopNodeGap = doubleArrayOf(0.0, 0.0),
        )
    }

    private fun plan(
        options: PlanOptions = PlanOptions(),
        at: Long = h8 - 60,
        arriveBy: Boolean = false,
        routeType: IntArray = intArrayOf(3, 3, 3),
    ): List<PlannedJourney> =
        (planner(routeType).plan(41.90, 12.50, 41.95, 12.50, at, options, arriveBy = arriveBy) as RoutePlanner.Result.Journeys).journeys

    private fun PlannedJourney.trips() = legs.filterIsInstance<JourneyLeg.Ride>().joinToString { it.tripId }

    @Test
    fun withoutPreferencesAtLeastThreeFromFastestToSlowest() {
        val j = plan()
        assertEquals(listOf("a1", "b1", "c1"), j.map { it.trips() })
        assertTrue(j.zipWithNext().all { (a, b) -> a.arrival <= b.arrival })
    }

    @Test
    fun withPreferencesAtLeastTwo() {
        val j = plan(PlanOptions(lessTransfers = true))
        assertEquals(listOf("a1", "b1"), j.map { it.trips() })
    }

    @Test
    fun alternativesKeepThePreferences() {
        // B è una metro: con "evita la metro" l'alternativa alla A è la C, mai la B.
        val j = plan(PlanOptions(noMetro = true), routeType = intArrayOf(3, 1, 3))
        assertEquals(listOf("a1", "c1"), j.map { it.trips() })
    }

    @Test
    fun arriveByFromLatestDeparture() {
        // Arrivo entro le 9:00: A delle 8:20 (arrivo 8:40), poi C delle 8:10, poi B delle 8:05.
        val j = plan(at = 9 * 3600L, arriveBy = true)
        assertEquals(listOf("a2", "c1", "b1"), j.map { it.trips() })
        assertTrue(j.all { it.arrival <= 9 * 3600L })
    }

    @Test
    fun onlyOneLineFallsBackToTheNextTrip() {
        // B metro e C tram escluse: resta solo la A, quindi la seconda proposta è la corsa delle 8:20.
        val j = plan(PlanOptions(noMetro = true, noTram = true), routeType = intArrayOf(3, 1, 0))
        assertEquals(listOf("a1", "a2"), j.map { it.trips() })
    }

    @Test
    fun arriveByBoardsAtTheNearStop() {
        // Partenza sulla fermata "a" (0 m); "b" è 300 m più in là a piedi ma la linea ci passa 10 minuti
        // dopo: cercando la partenza più tardi si camminerebbe fino a "b". Con «arrivo entro» si sale
        // comunque ad "a", sotto casa (stessa corsa, stesso arrivo).
        val tt = Timetable(
            stopCount = 3,
            routeStopStart = intArrayOf(0, 3),
            routeStops = intArrayOf(0, 1, 2), // a, b, meta
            routeOffsets = intArrayOf(0, 600, 1200),
            routeTripStart = intArrayOf(0, 1),
            tripStart = intArrayOf(8 * 3600 + 1800),
            tripRef = intArrayOf(0),
            footStart = intArrayOf(0, 0, 0, 0),
            footTo = IntArray(0),
            footSec = IntArray(0),
        )
        val day = DayTimetable(
            date = LocalDate.of(2026, 12, 8), timetable = tt,
            stopIds = arrayOf("a", "b", "meta"), stopIndex = mapOf("a" to 0, "b" to 1, "meta" to 2),
            trips = arrayOf(TripInfo("t1", "A", null)), routeType = intArrayOf(3), footSecFlat = IntArray(0),
        )
        val graph = WalkGraph(
            nodeLat = doubleArrayOf(41.90, 41.9027, 41.95),
            nodeLon = doubleArrayOf(12.50, 12.50, 12.50),
            edgeA = intArrayOf(0), edgeB = intArrayOf(1), edgeLength = floatArrayOf(300f),
            edgeName = intArrayOf(0), edgeKind = ByteArray(1), names = arrayOf("Via A"),
        )
        val planner = RoutePlanner(
            graph, day,
            stopLat = doubleArrayOf(41.90, 41.9027, 41.95), stopLon = doubleArrayOf(12.50, 12.50, 12.50),
            dayStartEpoch = 0, stopNode = intArrayOf(0, 1, 2), stopNodeGap = doubleArrayOf(0.0, 0.0, 0.0),
        )
        val j = (planner.plan(41.90, 12.50, 41.95, 12.50, 9 * 3600L, PlanOptions(), arriveBy = true) as RoutePlanner.Result.Journeys)
            .journeys.first()
        val ride = j.legs.filterIsInstance<JourneyLeg.Ride>().single()
        assertEquals("a", ride.fromStopId)
        assertEquals(listOf("a", "b", "meta"), ride.stopIds)
        assertEquals(8 * 3600L + 1800, ride.departure)
    }
}
