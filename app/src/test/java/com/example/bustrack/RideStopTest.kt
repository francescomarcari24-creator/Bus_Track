package com.example.bustrack

import com.example.bustrack.ui.projectOnPolyline
import com.example.bustrack.ui.rideStopIndex
import com.example.bustrack.ui.stopsAlong
import org.junit.Assert.assertEquals
import org.junit.Test

class RideStopTest {

    // Tracciato dritto verso est da (41.9, 12.5): un grado di longitudine qui sono ~82.900 m.
    private val lat0 = 41.9
    private val lon0 = 12.5
    private val mPerDegLon = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun lonAt(m: Double) = lon0 + m / mPerDegLon
    private val plat = DoubleArray(11) { lat0 }
    private val plon = DoubleArray(11) { lonAt(it * 120.0) } // 1200 m

    // Cinque fermate ogni 300 m: 0, 300, 600, 900, 1200.
    private val stopLat = DoubleArray(5) { lat0 + 0.0001 } // a lato della strada (~11 m)
    private val stopLon = DoubleArray(5) { lonAt(it * 300.0) }
    private val along = stopsAlong(plat, plon, stopLat, stopLon)

    @Test
    fun fermate_lungo_il_tracciato() {
        assertEquals(listOf(0, 300, 600, 900, 1200), along.map { Math.round(it).toInt() })
    }

    @Test
    fun non_salta_alla_fermata_piu_vicina() {
        // A 1000 m il bus ha lasciato la penultima (900) ma l'ultima (1200) è più lontana:
        // manca ancora una fermata, quindi la fermata raggiunta resta la penultima.
        assertEquals(3, rideStopIndex(along, 1000.0, previous = 3))
        // Prima, con la fermata più vicina, a 1080 m (più vicini a 1200 che a 900) diceva "Scendi ora".
        assertEquals(3, rideStopIndex(along, 1080.0, previous = 3))
        // Solo a 60 m dall'ultima fermata: "Scendi ora".
        assertEquals(4, rideStopIndex(along, 1145.0, previous = 3))
    }

    @Test
    fun la_penultima_conta_solo_quando_si_e_li() {
        // A 800 m: passata la terza (600), non ancora la penultima (900) → mancano 2 fermate.
        assertEquals(2, rideStopIndex(along, 800.0, previous = 1))
        // A 880 m il bus è alla penultima: "Scendi alla prossima".
        assertEquals(3, rideStopIndex(along, 880.0, previous = 2))
    }

    @Test
    fun non_torna_indietro() {
        assertEquals(3, rideStopIndex(along, 100.0, previous = 3))
    }

    @Test
    fun proiezione_da_un_punto_in_poi() {
        // Tracciato di andata e ritorno sulla stessa strada: 0 → 600 → 0.
        val lat = doubleArrayOf(lat0, lat0, lat0)
        val lon = doubleArrayOf(lonAt(0.0), lonAt(600.0), lonAt(0.0))
        val p = lonAt(200.0)
        assertEquals(200.0, projectOnPolyline(lat0, p, lat, lon).along, 1.0)
        // Già oltre i 600 m (sul ritorno): la stessa posizione è a 1000 m.
        assertEquals(1000.0, projectOnPolyline(lat0, p, lat, lon, minAlong = 650.0).along, 1.0)
    }
}
