package com.example.bustrack

import com.example.bustrack.gtfs.ViaggiaTreno
import com.example.bustrack.gtfs.isFlStationId
import com.example.bustrack.gtfs.isFlRouteId
import com.example.bustrack.gtfs.isTrainRouteId
import com.example.bustrack.gtfs.isTrainStationId
import com.example.bustrack.gtfs.stopKindLabel
import com.example.bustrack.gtfs.trainNumberOf
import com.example.bustrack.gtfs.update.TrainsUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Treni regionali FL: id delle stazioni e delle corse, ViaggiaTreno e pagina del NAP. */
class TrainsTest {

    private fun resource(name: String) =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream(name)) { "manca $name" }.bufferedReader().readText()

    @Test
    fun stationIds() {
        assertTrue(isTrainStationId("S08409"))
        // Paline di Roma Mobilità: solo cifre (3–5).
        assertFalse(isTrainStationId("70001"))
        assertFalse(isTrainStationId("05000"))
        assertFalse(isTrainStationId("S0840"))
        assertFalse(isTrainStationId("SX8409"))
        assertEquals("Stazione ferroviaria", stopKindLabel("S08409", null))
        assertEquals("Palina 70001", stopKindLabel("70001", "70001"))
        assertEquals("Palina 123", stopKindLabel("123", null))
    }

    @Test
    fun trainNumbers() {
        assertEquals("12601", trainNumberOf("FS12601"))
        assertEquals("12601", trainNumberOf("FS12601_2"))
        assertNull(trainNumberOf("0#575-13"))
        assertNull(trainNumberOf("FSX"))
    }

    @Test
    fun viaggiaTrenoDepartures() {
        // Risposta reale di "partenze" da Roma Termini (5/12/2026), più due righe costruite sullo stesso
        // formato: un treno in viaggio con ritardo e binario cambiato, e uno soppresso.
        val list = ViaggiaTreno.parseDepartures(resource("trains/partenze-termini.json"))
        assertEquals(5, list.size)
        val byNumber = list.associateBy { it.trainNumber }
        val cassino = byNumber.getValue("12601")
        assertEquals(1796454000L, cassino.scheduled)
        assertTrue(cassino.notDeparted)
        assertNull(cassino.delayMinutes)
        assertNull(cassino.platform) // a Termini il binario di questo treno non era ancora assegnato
        val nettuno = byNumber.getValue("20233")
        assertEquals("17", nettuno.platform)
        val late = byNumber.getValue("12605")
        assertEquals(7, late.delayMinutes)
        assertFalse(late.notDeparted)
        assertEquals("11", late.platform) // effettivo prima del programmato
        assertTrue(byNumber.getValue("12507").cancelled)
        assertFalse(cassino.cancelled)
    }

    @Test
    fun napDatasetPage() {
        val published = TrainsUpdater.parseDatasetPage(resource("trains/nap-dataset.html"))!!
        assertEquals("1080596", published.assetId)
        // Il file "validato" (checkedResource), non l'ultimo importato (resource).
        assertEquals("c2732f94-db44-4e3f-b136-6ab8eb87464d", published.blobId)
        assertEquals(
            "https://www.cciss.it/nap/mmtis/public/api/v1/download/blob/Asset/1080596/checkedResource",
            TrainsUpdater.downloadUrl(published.assetId),
        )
        assertNull(TrainsUpdater.parseDatasetPage("<html></html>"))
    }

    @Test
    fun cotralRailIds() {
        assertTrue(isTrainStationId("RL_PORTASPAOLO"))
        assertTrue(isTrainStationId("RN_FLAMINIO"))
        assertFalse(isFlStationId("RL_PORTASPAOLO"))
        assertTrue(isTrainRouteId("RL"))
        assertTrue(isTrainRouteId("RV"))
        assertTrue(isTrainRouteId("RVX"))
        assertFalse(isTrainRouteId("C19"))
        assertFalse(isFlRouteId("RL"))
        assertTrue(isFlRouteId("FL1"))
        // Nessun numero di treno: niente richieste a ViaggiaTreno per le ferrovie Cotral.
        assertNull(trainNumberOf("RL160_8957364"))
        assertNull(trainNumberOf("RV160_8957500"))
        assertEquals("Stazione ferroviaria", stopKindLabel("RL_COLOMBO", null))
    }
}
