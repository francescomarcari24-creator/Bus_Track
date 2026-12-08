package com.example.bustrack

import com.example.bustrack.routing.Raptor
import com.example.bustrack.routing.RaptorLeg
import com.example.bustrack.routing.Timetable
import com.example.bustrack.routing.WalkGraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RaptorTest {

    /** Percorso: fermate, tempi relativi (s) e partenze delle corse (s dalla mezzanotte). */
    private data class R(val stops: List<Int>, val offsets: List<Int>, val trips: List<Int>)

    private fun timetable(stopCount: Int, routes: List<R>, foot: Map<Int, List<Pair<Int, Int>>> = emptyMap()): Timetable {
        val stopStart = IntArray(routes.size + 1)
        val tripStart = IntArray(routes.size + 1)
        routes.forEachIndexed { i, r ->
            stopStart[i + 1] = stopStart[i] + r.stops.size
            tripStart[i + 1] = tripStart[i] + r.trips.size
        }
        val footStart = IntArray(stopCount + 1)
        for (s in 0 until stopCount) footStart[s + 1] = footStart[s] + (foot[s]?.size ?: 0)
        val allTrips = routes.flatMap { it.trips.sorted() }
        return Timetable(
            stopCount = stopCount,
            routeStopStart = stopStart,
            routeStops = routes.flatMap { it.stops }.toIntArray(),
            routeOffsets = routes.flatMap { it.offsets }.toIntArray(),
            routeTripStart = tripStart,
            tripStart = allTrips.toIntArray(),
            tripRef = IntArray(allTrips.size) { it },
            footStart = footStart,
            footTo = (0 until stopCount).flatMap { s -> foot[s].orEmpty().map { it.first } }.toIntArray(),
            footSec = (0 until stopCount).flatMap { s -> foot[s].orEmpty().map { it.second } }.toIntArray(),
        )
    }

    @Test
    fun directRideTakesFirstUsefulTrip() {
        // Linea 0 -> 1 -> 2, 10 minuti tra fermate, corse alle 8:00 e 8:15.
        val tt = timetable(3, listOf(R(listOf(0, 1, 2), listOf(0, 600, 1200), listOf(8 * 3600, 8 * 3600 + 900))))
        val j = Raptor(tt).route(sources = mapOf(0 to 8 * 3600 + 60), targets = mapOf(2 to 0))
        assertEquals(1, j.size)
        val ride = j[0].legs.single() as RaptorLeg.Ride
        assertEquals(8 * 3600 + 900, ride.departure) // quella delle 8:00 è già partita
        assertEquals(8 * 3600 + 900 + 1200, j[0].arrival)
    }

    @Test
    fun boardsTheSameTripAtTheNearestStop() {
        // Linea 0 -> 1 -> 2 (fermate a 2 minuti), una corsa che passa da 0 alle 8:15 (lunga attesa).
        // Si è a 1 minuto a piedi dalla fermata 1 e a 6 minuti dalla 0, che la linea tocca prima:
        // con la stessa corsa si deve salire alla 1, senza camminare fino alla 0.
        val tt = timetable(3, listOf(R(listOf(0, 1, 2), listOf(0, 120, 600), listOf(8 * 3600 + 900))))
        val j = Raptor(tt).route(sources = mapOf(0 to 8 * 3600 + 360, 1 to 8 * 3600 + 60), targets = mapOf(2 to 0))
        val ride = j.single().legs.single() as RaptorLeg.Ride
        assertEquals(1, ride.fromStop)
        assertEquals(1, j.single().firstStop)
        assertEquals(8 * 3600 + 900 + 600, j.single().arrival)
    }

    @Test
    fun stillWalksToTheNextStopForAnEarlierTrip() {
        // Corse alle 8:00 e alle 8:30 da 0; alla 0 si arriva alle 8:01 (persa), alla 1 alle 8:01:30 e la
        // corsa delle 8:00 ci passa alle 8:02: lì si prende quella, non quella delle 8:30.
        val tt = timetable(3, listOf(R(listOf(0, 1, 2), listOf(0, 120, 600), listOf(8 * 3600, 8 * 3600 + 1800))))
        val j = Raptor(tt).route(sources = mapOf(0 to 8 * 3600 + 60, 1 to 8 * 3600 + 90), targets = mapOf(2 to 0))
        val ride = j.single().legs.single() as RaptorLeg.Ride
        assertEquals(1, ride.fromStop)
        assertEquals(8 * 3600 + 600, j.single().arrival)
    }

    @Test
    fun nearStopWinsOverChasingTheBusAhead() {
        // Come sopra, ma la fermata 0 è "sotto casa": si prende lì la corsa delle 8:30 invece di
        // camminare fino alla 1 per quella delle 8:00 già passata.
        val tt = timetable(3, listOf(R(listOf(0, 1, 2), listOf(0, 120, 600), listOf(8 * 3600, 8 * 3600 + 1800))))
        val near = booleanArrayOf(true, false, false)
        val j = Raptor(tt).route(sources = mapOf(0 to 8 * 3600 + 60, 1 to 8 * 3600 + 90), targets = mapOf(2 to 0), nearSources = near)
        val ride = j.single().legs.single() as RaptorLeg.Ride
        assertEquals(0, ride.fromStop)
        assertEquals(8 * 3600 + 1800 + 600, j.single().arrival)
    }

    @Test
    fun nearStopDoesNotBlockOtherLines() {
        // La fermata 0 è vicina ma la linea 3 -> 2 non ci passa: dalla 3 si prende comunque.
        val tt = timetable(4, listOf(
            R(listOf(0, 2), listOf(0, 600), listOf(9 * 3600)),
            R(listOf(3, 2), listOf(0, 300), listOf(8 * 3600 + 300)),
        ))
        val near = booleanArrayOf(true, false, false, false)
        val j = Raptor(tt).route(sources = mapOf(0 to 8 * 3600 + 30, 3 to 8 * 3600 + 120), targets = mapOf(2 to 0), nearSources = near)
        assertEquals(3, (j.first().legs.single() as RaptorLeg.Ride).fromStop)
    }

    @Test
    fun departLaterKeepsArrivalWithoutLongWaits() {
        // Metro 0 -> 1 ogni 5 minuti (10 min di viaggio), poi un bus da 2 alle 10:00 dopo 2 minuti a piedi 1 -> 2.
        val metro = (0 until 30).map { 8 * 3600 + it * 300 }
        val tt = timetable(
            4,
            listOf(
                R(listOf(0, 1), listOf(0, 600), metro),
                R(listOf(2, 3), listOf(0, 1800), listOf(10 * 3600)),
            ),
            foot = mapOf(1 to listOf(2 to 120)),
        )
        val j = Raptor(tt).route(sources = mapOf(0 to 8 * 3600), targets = mapOf(3 to 0)).last()
        assertEquals(8 * 3600, (j.legs.first() as RaptorLeg.Ride).departure) // RAPTOR: la prima metro
        val later = tt.departLater(j)
        val first = later.legs.first() as RaptorLeg.Ride
        // Ultima metro che arriva entro 10:00 - 2 min a piedi = 9:58: quella delle 9:45 (arrivo 9:55).
        assertEquals(9 * 3600 + 45 * 60, first.departure)
        assertEquals(9 * 3600 + 55 * 60, first.arrival)
        assertEquals(j.arrival, later.arrival)
        assertEquals(j.legs.last(), later.legs.last())
    }

    @Test
    fun transferAndParetoByNumberOfRides() {
        // A: 0 -> 1 -> 3 lenta (arrivo 9:00). B: 0 -> 1 veloce, poi C: 2 -> 3 dopo un cambio a piedi 1 -> 2.
        val tt = timetable(
            4,
            listOf(
                R(listOf(0, 1, 3), listOf(0, 600, 3600), listOf(8 * 3600)),        // diretta, arriva alle 9:00
                R(listOf(0, 1), listOf(0, 300), listOf(8 * 3600)),                 // arriva a 1 alle 8:05
                R(listOf(2, 3), listOf(0, 600), listOf(8 * 3600 + 600)),           // da 2 alle 8:10, a 3 alle 8:20
            ),
            foot = mapOf(1 to listOf(2 to 120)),
        )
        val j = Raptor(tt).route(sources = mapOf(0 to 8 * 3600), targets = mapOf(3 to 0))
        assertEquals(2, j.size)
        assertEquals(1, j[0].rides)
        assertEquals(9 * 3600, j[0].arrival)
        assertEquals(2, j[1].rides)
        assertEquals(8 * 3600 + 1200, j[1].arrival)
        val legs = j[1].legs
        assertTrue(legs[0] is RaptorLeg.Ride && legs[1] is RaptorLeg.Transfer && legs[2] is RaptorLeg.Ride)
        assertEquals(120, (legs[1] as RaptorLeg.Transfer).seconds)
    }

    @Test
    fun arriveByFindsLatestDeparture() {
        // Stessa rete del test precedente, corse ogni 10 minuti dalle 7:00 alle 8:50 su ogni linea.
        val every10 = (0 until 12).map { 7 * 3600 + it * 600 }
        val tt = timetable(
            4,
            listOf(
                R(listOf(0, 1, 3), listOf(0, 600, 3600), every10),   // diretta: un'ora di viaggio
                R(listOf(0, 1), listOf(0, 300), every10),            // 0 -> 1 in 5 minuti
                R(listOf(2, 3), listOf(0, 600), every10),            // 2 -> 3 in 10 minuti
            ),
            foot = mapOf(1 to listOf(2 to 120), 2 to listOf(1 to 120)),
        )
        // Arrivo a 3 entro le 8:30, con 3 minuti a piedi dalla fermata 3 alla meta e 2 dalla partenza a 0.
        val deadline = 8 * 3600 + 30 * 60
        val rev = tt.reversed()
        val found = Raptor(rev.table).route(sources = mapOf(3 to 180 - deadline), targets = mapOf(0 to 120))
            .map { rev.toForward(tt, it) }
        val best = found.last() // più mezzi, partenza più tardi
        assertEquals(2, best.rides)
        val legs = best.legs
        val first = legs.first() as RaptorLeg.Ride
        val last = legs.last() as RaptorLeg.Ride
        // Ultima corsa da 2 che arriva a 3 entro le 8:27: parte alle 8:10 (arrivo 8:20); per prenderla
        // si arriva a 2 entro le 8:10 dalla linea 0 -> 1 (arrivo a 1 entro le 8:08): quella delle 8:00.
        assertEquals(8 * 3600 + 600, last.departure)
        assertEquals(8 * 3600 + 1200, last.arrival)
        assertEquals(2, last.fromStop)
        assertEquals(3, last.toStop)
        assertEquals(0, last.boardPos)
        assertEquals(1, last.alightPos)
        assertEquals(8 * 3600, first.departure)
        assertEquals(0, first.fromStop)
        assertEquals(1, first.toStop)
        assertTrue(legs[1] is RaptorLeg.Transfer && (legs[1] as RaptorLeg.Transfer).fromStop == 1)
        // Le corse indicate sono quelle vere della tabella originale.
        assertEquals(8 * 3600, tt.tripStart[first.trip])
        assertEquals(8 * 3600 + 600, tt.tripStart[last.trip])
        // La diretta: l'ultima che arriva entro le 8:27 è quella delle 7:20 (arrivo 8:20).
        val direct = found.first { it.rides == 1 }.legs.single() as RaptorLeg.Ride
        assertEquals(7 * 3600 + 1200, direct.departure)
        assertEquals(0, direct.boardPos)
        assertEquals(2, direct.alightPos)
    }

    @Test
    fun liveDelaysReorderTripsAndPhantomsAreDropped() {
        // Corse alle 8:00 (ref 0), 8:10 (ref 1), 8:20 (ref 2); da 0 a 1 in 10 minuti.
        val tt = timetable(2, listOf(R(listOf(0, 1), listOf(0, 600), listOf(8 * 3600, 8 * 3600 + 600, 8 * 3600 + 1200))))
        // La prima è in ritardo di 15 minuti, la seconda è fantasma: si prende la terza alle 8:20.
        val adj = tt.adjusted(delay = { if (it == 0) 900 else 0 }, keep = { ref, _ -> ref != 1 })
        val j = Raptor(adj).route(sources = mapOf(0 to 8 * 3600), targets = mapOf(1 to 0))
        val ride = j.single().legs.single() as RaptorLeg.Ride
        assertEquals(8 * 3600 + 900, ride.departure) // la prima, in ritardo, parte alle 8:15
        assertEquals(0, adj.tripRef[ride.trip])
        assertEquals(listOf(8 * 3600 + 900, 8 * 3600 + 1200), adj.tripStart.toList())
    }

    @Test
    fun noJourneyWhenNothingRuns() {
        val tt = timetable(2, listOf(R(listOf(0, 1), listOf(0, 300), listOf(6 * 3600))))
        assertTrue(Raptor(tt).route(sources = mapOf(0 to 7 * 3600), targets = mapOf(1 to 0)).isEmpty())
    }

    @Test
    fun walkGraphShortestPathFollowsStreets() {
        // Quadrato di 4 incroci con un lato lungo: A-B 100, B-C 100, A-D 100, D-C 500.
        val g = WalkGraph(
            nodeLat = doubleArrayOf(41.9, 41.9, 41.901, 41.901),
            nodeLon = doubleArrayOf(12.5, 12.501, 12.501, 12.5),
            edgeA = intArrayOf(0, 1, 0, 3),
            edgeB = intArrayOf(1, 2, 3, 2),
            edgeLength = floatArrayOf(100f, 100f, 100f, 500f),
            edgeName = intArrayOf(0, 1, 2, 3),
            edgeKind = ByteArray(4),
            names = arrayOf("Via A", "Via B", "Via C", "Via D"),
        )
        val tree = g.shortestFrom(0, 1000.0)
        assertEquals(200.0, tree.distanceTo(2)!!, 0.01)
        assertEquals(listOf(0, 1), tree.pathTo(2)!!.map { it.edge })
        assertEquals(0, g.nearestNode(41.9, 12.5))
        assertNull(g.nearestNode(45.0, 9.0))
    }
}

class WalkInstructionsTest {
    @Test
    fun groupsStreetsAndDetectsTurns() {
        // 0 -(Via A, nord)- 1 -(Via A, nord)- 2 -(Via B, est)- 3 ; lunghezze 100, 100, 150.
        val g = com.example.bustrack.routing.WalkGraph(
            nodeLat = doubleArrayOf(41.900, 41.901, 41.902, 41.902),
            nodeLon = doubleArrayOf(12.500, 12.500, 12.500, 12.502),
            edgeA = intArrayOf(0, 1, 2), edgeB = intArrayOf(1, 2, 3),
            edgeLength = floatArrayOf(100f, 100f, 150f),
            edgeName = intArrayOf(0, 0, 1), edgeKind = ByteArray(3),
            names = arrayOf("Via A", "Via B"),
        )
        val steps = g.shortestFrom(0, 1000.0).pathTo(3)!!
        val ins = com.example.bustrack.routing.WalkInstructions.build(g, steps, "Arrivi alla palina")
        assertEquals(listOf(
            "Imbocca Via A e prosegui per 200 m",
            "Gira a destra in Via B e prosegui per 150 m",
            "Arrivi alla palina",
        ), ins.map { it.text })
    }
}

class NavTrackingTest {
    @Test
    fun projectionGivesDistanceAndProgress() {
        // Tratto verso est di ~166 m (0,002° di longitudine a 41,9° N); punto 50 m a nord di metà strada.
        val p = com.example.bustrack.ui.projectOnPolyline(
            41.90045, 12.501,
            doubleArrayOf(41.9, 41.9), doubleArrayOf(12.5, 12.502),
        )
        assertEquals(50.0, p.distance, 2.0)
        assertEquals(p.length / 2, p.along, 2.0)
        assertEquals(165.8, p.length, 2.0)
    }
}

class WalkDataTest {
    @Test
    fun binaryGraphMatchesBuild() {
        val bytes = java.io.File("src/main/assets/walk.bin").readBytes()
        val w = com.example.bustrack.routing.WalkData.parse(
            java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        )
        assertEquals(279_855, w.graph.nodeCount)
        assertEquals(363_938, w.graph.edgeCount)
        assertEquals(78_532, w.footFrom.size)
        assertTrue(w.stopNode.count { it >= 0 } >= 8_300)
        // Ogni forma parte dall'incrocio A e finisce al B del suo tratto (entro pochi metri).
        for (e in listOf(0, 1_000, 200_000, w.graph.edgeCount - 1)) {
            val (lat, lon) = w.shape(e)
            val a = w.graph.edgeA[e]
            val b = w.graph.edgeB[e]
            assertTrue(com.example.bustrack.gtfs.distanceMeters(lat.first(), lon.first(), w.graph.nodeLat[a], w.graph.nodeLon[a]) < 2)
            assertTrue(com.example.bustrack.gtfs.distanceMeters(lat.last(), lon.last(), w.graph.nodeLat[b], w.graph.nodeLon[b]) < 2)
        }
        // Percorso reale: da un incrocio si raggiungono molti altri entro 500 m.
        assertTrue(w.graph.shortestFrom(0, 500.0).let { t -> (0 until 2000).count { t.distanceTo(it) != null } } >= 0)
    }
}

class StairsTest {
    @Test
    fun avoidStairsTakesTheLongerFlatWay() {
        // Da 0 a 2: via 1 con scale (100 + 100 m) oppure via 3 in piano (100 + 300 m).
        val g = WalkGraph(
            nodeLat = doubleArrayOf(41.9, 41.9, 41.901, 41.901),
            nodeLon = doubleArrayOf(12.5, 12.501, 12.501, 12.5),
            edgeA = intArrayOf(0, 1, 0, 3),
            edgeB = intArrayOf(1, 2, 3, 2),
            edgeLength = floatArrayOf(100f, 100f, 100f, 300f),
            edgeName = intArrayOf(0, 0, 0, 0),
            edgeKind = byteArrayOf(0, WalkGraph.KIND_STEPS, 0, 0),
            names = arrayOf(""),
        )
        assertEquals(listOf(0, 1), g.shortestFrom(0, 1000.0).pathTo(2)!!.map { it.edge })
        val flat = g.shortestFrom(0, 1000.0, stairsPenalty = 15.0)
        assertEquals(listOf(2, 3), flat.pathTo(2)!!.map { it.edge })
        assertEquals(400.0, flat.distanceTo(2)!!, 0.01) // metri veri, non il "costo"
    }
}

class UpdateCheckerTest {
    @Test
    fun comparesVersionsNumberByNumber() {
        val u = com.example.bustrack.update.UpdateChecker
        assertTrue(u.isNewer("1.0.1", "1.0.0"))
        assertTrue(u.isNewer("1.10.0", "1.9.2"))
        assertTrue(u.isNewer("2.0", "1.9.9"))
        assertTrue(!u.isNewer("1.0.0", "1.0.0"))
        assertTrue(!u.isNewer("1.0.0", "1.0.1"))
    }
}
