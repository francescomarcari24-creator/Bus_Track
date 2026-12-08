package com.example.bustrack

import com.example.bustrack.gtfs.isContiguousPart
import com.example.bustrack.gtfs.routeVariants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteVariantsTest {
    private val main = listOf("a", "b", "c", "d", "e")
    private val name = { id: String -> id.uppercase() }

    @Test
    fun noVariantsMeansEmpty() {
        assertTrue(routeVariants(main, mapOf(main to 10), name).isEmpty())
    }

    @Test
    fun mainFirstThenVariantsByShare() {
        val limited = listOf("b", "c", "d")
        val deviated = listOf("a", "x", "y", "e")
        val result = routeVariants(main, mapOf(main to 80, deviated to 15, limited to 5), name)
        assertEquals(listOf(main, deviated, limited), result.map { it.stopIds })
        assertTrue(result[0].main)
        assertEquals(0.8, result[0].share, 1e-9)
        assertFalse(result[1].limited)
        assertTrue(result[2].limited)
        assertEquals("B", result[2].fromStopName)
        assertEquals("D", result[2].toStopName)
    }

    @Test
    fun rareVariantsAreDropped() {
        val rare = listOf("a", "z")
        assertTrue(routeVariants(main, mapOf(main to 999, rare to 1), name, minShare = 0.01).isEmpty())
    }

    @Test
    fun contiguousPart() {
        assertTrue(isContiguousPart(listOf("c", "d"), main))
        assertFalse(isContiguousPart(listOf("b", "d"), main))
        assertTrue(isContiguousPart(listOf("x", "y"), listOf("x", "q", "x", "y")))
    }
}
