package de.ernaehrung.demo

import de.ernaehrung.demo.data.fitness.*
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BodyTrendTest {
    private val start = LocalDate.of(2026, 10, 22)
    private fun reading(day: Int, value: String?, change: (BodyMeasurementInput) -> BodyMeasurementInput = { it }): BodyRawObservation {
        val input = BodyMeasurementInput(BodyMetric.WEIGHT, value, start.plusDays(day.toLong()).toString(),
            device = "Waage A", method = BodyMethod.SCALE, conditions = "morgens", quality = BodyQuality.MEASURED)
        return BodyRawObservation("reading-$day-$value", change(input))
    }
    private fun summarize(rows: List<BodyRawObservation>) =
        BodyTrend.summarize(BodyRawSeries(BodyRawMeasure(BodyMetric.WEIGHT, null, "kg"), rows, null))

    @Test fun exactDailyMediansGiveEachLocalDayEqualWeightAndPreserveObservedExtremes() {
        val rows = listOf(reading(0, "0,000"), reading(1, "1"), reading(2, "2"), reading(3, "3,2"),
            reading(3, "3,4"), reading(4, "4"), reading(5, "5"), reading(6, "9000")) +
            List(10) { reading(6, "9000").copy(id = "repeat-$it") }
        val group = summarize(rows.reversed()).groups.single()
        assertEquals(7, group.observedDays)
        val point = group.points.single()
        assertEquals(start.plusDays(6), point.date)
        assertEquals("3.3", point.median.toPlainString())
        assertEquals(0, point.lowestObserved.signum())
        assertEquals("9000", point.highestObserved.toPlainString())
        assertEquals(18, point.observations)
    }

    @Test fun sourcesConditionsQualityAndUserExclusionsNeverBridgeMissingLocalDays() {
        val rows = (0..14).filter { it != 7 }.map { reading(it, "70") } +
            listOf(reading(7, null), reading(7, "1") { it.copy(excludedFromTrend = true) },
                reading(7, "2") { it.copy(device = "Waage B") }, reading(7, "3") { it.copy(conditions = "abends") },
                reading(7, "4") { it.copy(quality = BodyQuality.DEVICE_ESTIMATE) },
                reading(7, "5") { it.copy(method = BodyMethod.BIA) },
                reading(7, "6") { it.copy(model = "Anderes Modell") },
                reading(7, "7") { it.copy(methodDetail = "andere Methode") },
                reading(7, "8") { it.copy(quality = BodyQuality.USER_ESTIMATE) },
                reading(7, "9") { it.copy(quality = BodyQuality.UNKNOWN) },
                reading(7, "10") { it.copy(device = null, model = null) },
                reading(7, "11") { it.copy(method = BodyMethod.UNKNOWN) },
                reading(7, "12") { it.copy(conditions = null) })
        val result = summarize(rows)
        assertEquals(7, result.ineligible)
        assertEquals(7, result.groups.size)
        val complete = result.groups.single { it.points.isNotEmpty() }
        assertEquals(listOf(start.plusDays(6), start.plusDays(14)), complete.points.map { it.date })
        assertEquals(14, complete.observedDays)
        assertEquals(6, result.groups.count { it.points.isEmpty() })
    }

    @Test fun shortWindowsAndRepeatedMeasurementsOnOneDayCannotProduceTrend() {
        assertTrue(summarize(emptyList()).groups.isEmpty())
        assertTrue(summarize(List(9) { reading(1, "70") }).groups.single().points.isEmpty())
        assertTrue(summarize((1..6).map { reading(it, "70") }).groups.single().points.isEmpty())
        val input = (0..8).map { reading(it, (it + 60).toString()) }
        val points = summarize(input).groups.single().points
        assertEquals(listOf("63", "64", "65"), points.map { it.median.toPlainString() })
    }

    @Test fun selectedCalendarWindowsUseOneDailyMedianAcrossRepeatedLocalHoursAndUtcDateChanges() {
        val now = Instant.parse("2026-11-01T00:00:00Z")
        val acrossUtcDate = reading(2, "62") {
            it.copy(localTime = "00:30", zoneId = "Pacific/Kiritimati")
        }
        val summer = reading(3, "62") {
            it.copy(localTime = "02:30", zoneId = "Europe/Berlin", explicitOffset = "+02:00")
        }
        val winter = reading(3, "66") {
            it.copy(localTime = "02:30", zoneId = "Europe/Berlin", explicitOffset = "+01:00")
        }
        assertEquals("2026-10-23T10:30:00Z", BodyMeasurementRules.normalize(acrossUtcDate.input, now).utc)
        assertEquals("2026-10-25T00:30:00Z", BodyMeasurementRules.normalize(summer.input, now).utc)
        assertEquals("2026-10-25T01:30:00Z", BodyMeasurementRules.normalize(winter.input, now).utc)

        val rows = listOf(reading(-2, "5000"), reading(-1, "5000") { it.copy(excludedFromTrend = true) },
            reading(-1, "5000") { it.copy(device = "Waage B") }, acrossUtcDate, summer, winter) +
            listOf(0, 1, 4, 5, 6, 7, 8, 9).map { reading(it, (60 + it).toString()) }
        val end = LocalDate.parse("2026-10-30")
        fun expectedPoint(date: String, median: Int, low: Int, high: Int) = BodyTrendPoint(
            LocalDate.parse(date), median.toBigDecimal(), low.toBigDecimal(), high.toBigDecimal(), observations = 8
        )
        // The autumn overlap contributes one daily median of 64, from two observations.
        val expected = listOf(
            expectedPoint("2026-10-28", median = 64, low = 60, high = 66),
            expectedPoint("2026-10-29", median = 64, low = 61, high = 67),
            expectedPoint("2026-10-30", median = 65, low = 62, high = 68)
        )
        for (period in BodyHistoryPeriod.entries.filterNot { it == BodyHistoryPeriod.ALL }) {
            val series = BodyRawHistory.select(rows, period, end).series.single()
            val group = BodyTrend.summarize(series).groups.single { it.source.device == "Waage A" }
            assertEquals(period.name, if (period == BodyHistoryPeriod.DAYS_7) expected.takeLast(1) else expected,
                group.points)
        }
    }
}
