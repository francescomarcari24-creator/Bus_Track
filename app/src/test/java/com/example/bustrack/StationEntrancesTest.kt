package com.example.bustrack

import com.example.bustrack.routing.StationEntrances
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StationEntrancesTest {

    @Test
    fun lettura_righe_e_correzioni_a_mano() {
        val e = StationEntrances.read(
            """
            # version 2026-12-05T16:40:51Z
            # stop_id	lat	lon	inner_m	replace	nome
            BD15	41.874063	12.483041	238	1	piramide
            BD15	41.875900	12.482000	60	1	piramide
            S08405	41.872576	12.465692	42	0	roma trastevere
            riga sbagliata
            """.trimIndent()
        )
        assertEquals(2, e.byStop.getValue("BD15").size)
        assertEquals(238.0, e.byStop.getValue("BD15")[0].innerMeters, 0.0)
        assertTrue("BD15" in e.replace)
        assertFalse("S08405" in e.replace)
        // Roma Ostiense ha sempre l'accesso dalla metro Piramide (correzione a mano).
        assertTrue(e.byStop.getValue("S08406").any { it.innerMeters == 250.0 })
        assertTrue(e.version.startsWith("2026-12-05T16:40:51Z"))
    }

    @Test
    fun file_dell_app() {
        val f = listOf("src/main/assets/station_entrances.tsv", "app/src/main/assets/station_entrances.tsv").map(::File).first { it.exists() }
        val e = StationEntrances.read(f.readText())
        // Metro con ingressi: da raggiungere solo dagli ingressi; stazioni FL in aggiunta al fabbricato.
        assertTrue("BD15" in e.replace) // Piramide
        assertTrue("AD12" in e.replace) // Termini linea A
        assertFalse("S08409" in e.replace) // Roma Termini (FL)
        // Roma-Lido a EUR Magliana e San Paolo: gli ingressi della metro B (stesso fabbricato),
        // in aggiunta al punto della stazione.
        assertEquals(3, e.byStop.getValue("RL_EURMAGLIANA").size)
        assertEquals(4, e.byStop.getValue("RL_SANPAOLO").size)
        assertEquals(58.0, e.byStop.getValue("RL_SANPAOLO").first { it.lat == 41.856140 }.innerMeters, 0.0)
        assertFalse("RL_SANPAOLO" in e.replace)
        assertTrue(e.byStop.getValue("S08409").size >= 3)
        assertTrue(e.byStop.values.flatten().all { it.innerMeters in 30.0..400.0 })
    }
}
