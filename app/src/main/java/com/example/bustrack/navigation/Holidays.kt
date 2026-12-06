package com.example.bustrack.navigation

import java.time.LocalDate
import java.time.MonthDay

/**
 * Giorni festivi a Roma: le feste nazionali italiane, Pasqua e Pasquetta, e San Pietro e Paolo
 * (29 giugno, patroni di Roma). I promemoria per uscire possono saltarli.
 */
object Holidays {
    private val FIXED = mapOf(
        MonthDay.of(1, 1) to "Capodanno",
        MonthDay.of(1, 6) to "Epifania",
        MonthDay.of(4, 25) to "Festa della Liberazione",
        MonthDay.of(5, 1) to "Festa del Lavoro",
        MonthDay.of(6, 2) to "Festa della Repubblica",
        MonthDay.of(6, 29) to "San Pietro e Paolo",
        MonthDay.of(8, 15) to "Ferragosto",
        MonthDay.of(11, 1) to "Ognissanti",
        MonthDay.of(12, 8) to "Immacolata",
        MonthDay.of(12, 25) to "Natale",
        MonthDay.of(12, 26) to "Santo Stefano",
    )

    /** Nome della festa di [date], o null se è un giorno qualunque. */
    fun name(date: LocalDate): String? {
        FIXED[MonthDay.from(date)]?.let { return it }
        val easter = easter(date.year)
        return when (date) {
            easter -> "Pasqua"
            easter.plusDays(1) -> "Pasquetta"
            else -> null
        }
    }

    fun isHoliday(date: LocalDate): Boolean = name(date) != null

    /** Domenica di Pasqua (calendario gregoriano, algoritmo di Meeus/Jones/Butcher). */
    fun easter(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = (h + l - 7 * m + 114) % 31 + 1
        return LocalDate.of(year, month, day)
    }
}
