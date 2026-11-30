package de.ernaehrung.demo

import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.data.local.HealthSourceInterval
import de.ernaehrung.demo.data.local.FitnessActivityCoverage
import de.ernaehrung.demo.data.local.activityCoverage
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class FitnessActivityCoverageTest {
    private fun interval(source: String, start: Long, end: Long) = HealthSourceInterval(source, start, end)

    @Test fun overlappingIntervalsCountElapsedTimeOnceAndSeparateCrossSourceOverlap() {
        val intervals = listOf(interval("watch", -10, 40), interval("watch", 20, 60),
            interval("phone", 30, 50), interval("phone", 50, 80), interval("watch", 90, 115))
        val result = activityCoverage(0, 100, intervals)
        assertEquals(FitnessActivityCoverage(100, 90, 40, 30, setOf("phone", "watch")), result)
        assertTrue(result.hasOverlap)
        assertEquals(result, activityCoverage(0, 100, intervals.reversed()))
    }

    @Test fun touchingIntervalsEmptyAndOutsideIntervalsAreNotOverlaps() {
        val rows = listOf(interval("a", -10, 0), interval("a", 0, 50),
            interval("b", 50, 100), interval("b", 100, 110), interval("invalid", 60, 60))
        assertEquals(FitnessActivityCoverage(100, 100, 0, 0, setOf("a", "b")), activityCoverage(0, 100, rows))
        assertEquals(FitnessActivityCoverage(100, 0, 0, 0, emptySet()), activityCoverage(0, 100, emptyList()))
        assertFalse(activityCoverage(0, 100, rows).hasOverlap)
    }

    @Test fun duplicateSourceRecordsCompareWithoutCountingTimeTwice() {
        val row = interval("a", 10, 90)
        assertEquals(FitnessActivityCoverage(100, 80, 80, 0, setOf("a")),
            activityCoverage(0, 100, listOf(row, row)))
    }

    @Test fun springAndAutumnBerlinDaysHaveActualDurations() {
        for ((date, hours) in listOf(LocalDate.parse("2025-03-30") to 23, LocalDate.parse("2025-10-26") to 25)) {
            val start = AppCalendar.startOfDayMillis(date)
            val end = AppCalendar.startOfDayMillis(date.plusDays(1))
            val expected = hours * 3_600_000L
            val row = interval("watch", start - 1, end + 1)
            assertEquals(FitnessActivityCoverage(expected, expected, 0, 0, setOf("watch")),
                activityCoverage(start, end, listOf(row)))
        }
    }
}
