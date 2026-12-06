package de.ernaehrung.demo

import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.ui.c09.fitness.C09BodyPeriod
import de.ernaehrung.demo.ui.c09.fitness.c10BodyTimeline
import de.ernaehrung.demo.ui.c09.diary.C09DiaryPeriod
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class C10BodyTimelineTest {
    private val last = LocalDate.of(2026, 11, 30)
    private val first = last.minusDays(29)
    private fun sample(id: String, date: LocalDate, value: String?, device: String = "Waage A",
        excluded: Boolean = false, conditions: String? = "Gleiches Messprotokoll") =
        BodyRawObservation(id, BodyMeasurementInput(BodyMetric.WEIGHT, value, date.toString(),
            method = BodyMethod.SCALE, device = device, conditions = conditions,
            quality = BodyQuality.MEASURED, excludedFromTrend = excluded))

    @Test fun missingExcludedAndDifferentSourcesAreNotAveragedTogether() {
        val series = BodyRawSeries(BodyRawMeasure(BodyMetric.WEIGHT, null, "kg"), listOf(
            sample("a", first, "70,0"), sample("b", first, "72"),
            sample("c", first.plusDays(2), "74"),
            sample("d", first.plusDays(2), "100", device = "Waage B"),
            sample("e", first.plusDays(1), null),
            sample("f", first.plusDays(2), "90", excluded = true),
            sample("g", first.plusDays(2), "95", conditions = null),
        ), null)
        val result = c10BodyTimeline(series, C09BodyPeriod.MONTH, first..last)
        assertEquals(2, result.groups.size)
        assertEquals(3, result.notAggregated)
        val a = result.groups.single { it.source.device == "Waage A" }
        assertEquals(3, a.count)
        assertEquals(listOf(first, first.plusDays(2)), a.buckets.map { it.first })
        assertEquals(71.0, a.buckets.first().mean.toDouble(), 0.0001)
        assertEquals(70.0, a.minimum.toDouble(), 0.0001)
        assertEquals(74.0, a.maximum.toDouble(), 0.0001)
        assertEquals(72.0, a.mean.toDouble(), 0.0001)
    }

    @Test fun yearBucketsDoNotJumpOutsideWindowAndZeroStaysObserved() {
        val window = C09BodyPeriod.YEAR.window(LocalDate.of(2026, 11, 15), 0)
        val series = BodyRawSeries(BodyRawMeasure(BodyMetric.WEIGHT, null, "kg"), listOf(
            sample("a", window.start, "0,00"), sample("b", window.endInclusive, "1"),
        ), null)
        val group = c10BodyTimeline(series, C09BodyPeriod.YEAR, window).groups.single()
        assertEquals(window.start, group.buckets.first().first)
        assertEquals(window.endInclusive, group.buckets.last().last)
        assertEquals(0.0, group.minimum.toDouble(), 0.0)
    }

    @Test fun diaryWeeksAreMondayToSundayAndLeapMonthIsComplete() {
        val day = LocalDate.of(2024, 2, 29)
        val month = C09DiaryPeriod.MONTH.dates(day)
        assertEquals(29, month.size)
        assertEquals("2024-02-01", month.first())
        assertEquals("2024-02-29", month.last())
        val week = C09DiaryPeriod.WEEK.dates(day)
        assertEquals("2024-02-26", week.first())
        assertEquals("2024-03-03", week.last())
    }
}
