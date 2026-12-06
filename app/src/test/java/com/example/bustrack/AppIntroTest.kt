package com.example.bustrack

import com.example.bustrack.ui.AppIntro
import com.example.bustrack.ui.Release
import com.example.bustrack.ui.ReleaseNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppIntroTest {
    private fun r(code: Int, name: String) = Release(code, name, "", listOf(ReleaseNote(null, name)))
    private val releases = listOf(r(16, "1.8.0"), r(15, "1.7.1"), r(14, "1.7.0"), r(12, "1.6.0"))

    private fun names(s: AppIntro.Show?) = (s as AppIntro.Show.News).releases.map { it.name }

    @Test
    fun firstInstallShowsTour() {
        assertEquals(AppIntro.Show.Tour(), AppIntro.decide(-1, 14, freshInstall = true, releases))
    }

    @Test
    fun alreadySeenShowsNothing() {
        assertNull(AppIntro.decide(14, 14, freshInstall = false, releases))
        assertNull(AppIntro.decide(14, 14, freshInstall = true, releases))
        assertNull(AppIntro.decide(16, 15, freshInstall = false, releases)) // tornati a una versione precedente
    }

    @Test
    fun updateShowsEveryVersionSinceLastSeen() {
        assertEquals(listOf("1.8.0", "1.7.1"), names(AppIntro.decide(14, 16, freshInstall = false, releases)))
        assertEquals(listOf("1.7.1"), names(AppIntro.decide(14, 15, freshInstall = false, releases)))
        // Le versioni più nuove di quella installata non si mostrano.
        assertEquals(listOf("1.7.0"), names(AppIntro.decide(12, 14, freshInstall = false, releases)))
    }

    @Test
    fun updateFromBeforeThisScreenShowsOnlyInstalledVersion() {
        assertEquals(listOf("1.7.0"), names(AppIntro.decide(-1, 14, freshInstall = false, releases)))
    }

    @Test
    fun versionWithoutNotesShowsNothing() {
        assertNull(AppIntro.decide(12, 13, freshInstall = false, releases))
    }

    @Test
    fun releasesAreNewestFirstAndUnique() {
        val codes = AppIntro.RELEASES.map { it.code }
        assertEquals(codes.sortedDescending(), codes)
        assertEquals(codes.size, codes.toSet().size)
        assertTrue(AppIntro.RELEASES.all { it.notes.isNotEmpty() })
    }
}
