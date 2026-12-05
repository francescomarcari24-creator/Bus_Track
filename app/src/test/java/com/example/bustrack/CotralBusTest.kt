package com.example.bustrack

import com.example.bustrack.gtfs.isCotralBusRouteId
import com.example.bustrack.gtfs.isCotralBusStopId
import com.example.bustrack.gtfs.isTrainStationId
import com.example.bustrack.gtfs.stopKindLabel
import com.example.bustrack.gtfs.update.CotralBusDbBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bus Cotral: regole di tools/build_cotral_bus_db.py tradotte in CotralBusDbBuilder, e id nell'app. */
class CotralBusTest {

    @Test
    fun stopNames() {
        assertEquals("Roma, Anagnina (Metro A)", CotralBusDbBuilder.stopName("ROMA | Anagnina (Metro A) # f3583"))
        assertEquals("Tivoli, Via Maremmana (Villaggio Adriano)", CotralBusDbBuilder.stopName("TIVOLI | Via Maremmana (Villaggio Adriano) # f12240"))
        assertEquals("Fonte Nuova, Largo Fiamme Gialle", CotralBusDbBuilder.stopName("FONTE NUOVA |  Largo Fiamme Gialle # f0009"))
        assertEquals("Monte Compatri, Stazione Metro C", CotralBusDbBuilder.stopName("MONTE COMPATRI | Stazione Metro C # f00080"))
        assertEquals("Zoomarine", CotralBusDbBuilder.stopName("ZOOMARINE # 1051"))
        assertEquals("MORLUPO staz.FS", CotralBusDbBuilder.stopName("MORLUPO staz.FS # 1103"))
        assertEquals("Sant'Oreste", CotralBusDbBuilder.title("SANT'ORESTE"))
    }

    @Test
    fun linesAndDirections() {
        assertEquals("PI5" to 0, CotralBusDbBuilder.lineOf("PI5A", "0"))
        assertEquals("PI5" to 1, CotralBusDbBuilder.lineOf("PI5D", "1"))
        assertEquals("XYZ1" to 1, CotralBusDbBuilder.lineOf("XYZ1", "1"))
        assertEquals("Roma Ponte Mammolo - Tivoli", CotralBusDbBuilder.stripCode("Roma Ponte Mammolo - Tivoli # PI5A"))
    }

    @Test
    fun cellsTruncateLikePython() {
        // int(41.8432898071 / 0.0045) = 9298, int(12.5855531083 / 0.006) = 2097
        assertEquals((9298L shl 32) or 2097L, CotralBusDbBuilder.cellOf(41.8432898071, 12.5855531083))
        assertNotEquals(CotralBusDbBuilder.cellOf(41.8432898071, 12.5855531083), CotralBusDbBuilder.cellOf(41.85, 12.5855531083))
    }

    @Test
    fun strayQuotesStayInText() {
        // Virgolette non raddoppiate in mezzo a un campo (stops.txt di Cotral): restano nel testo,
        // come in tools/build_cotral_bus_db.py.
        val csv = "stop_id,stop_name,x\n" +
            "\"f4702\",\"ALATRI |  Istituto Magistrale \"Pietrobono\"  # f4702\",\"1\"\n" +
            "\"a\",\"b \"\"x\"\" c\",\"\"\n"
        com.example.bustrack.gtfs.update.CsvReader(csv.byteInputStream()).use { r ->
            assertTrue(r.next())
            assertEquals("ALATRI |  Istituto Magistrale \"Pietrobono\"  # f4702", r.field(1))
            assertEquals("1", r.field(2))
            assertTrue(r.next())
            assertEquals("b \"x\" c", r.field(1))
            assertEquals(3, r.size)
        }
        assertEquals("Alatri, Istituto Magistrale \"Pietrobono\"", CotralBusDbBuilder.stopName("ALATRI |  Istituto Magistrale \"Pietrobono\"  # f4702"))
    }

    @Test
    fun ids() {
        assertTrue(isCotralBusStopId("CBf3583"))
        assertTrue(isCotralBusRouteId("CBPI5"))
        assertFalse(isCotralBusStopId("70001"))
        assertFalse(isTrainStationId("CBf3583"))
        assertEquals("Palina Cotral f3583", stopKindLabel("CBf3583", "f3583"))
    }
}
