package de.ernaehrung.demo.ui

import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

internal object PlanningHorizons {
    private val days = listOf(1L, 7L, 28L, 35L, 42L, 49L, 56L)
    val daysByLabel = days.associateBy { if (it == 1L) "1 Tag" else "$it Tage" }
    val labels = daysByLabel.keys.toList()

    fun labelForRange(start: String, end: String): String? {
        val count = try {
            ChronoUnit.DAYS.between(LocalDate.parse(start), LocalDate.parse(end)) + 1L
        } catch (_: DateTimeParseException) {
            return null
        }
        return daysByLabel.entries.firstOrNull { it.value == count }?.key
    }
}
