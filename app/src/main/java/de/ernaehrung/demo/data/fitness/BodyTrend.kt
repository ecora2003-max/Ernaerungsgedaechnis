package de.ernaehrung.demo.data.fitness

import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal data class BodyTrendPoint(
    val date: LocalDate,
    val median: BigDecimal,
    val lowestObserved: BigDecimal,
    val highestObserved: BigDecimal,
    val observations: Int
)

internal data class BodyTrendGroup(
    val source: BodyPlotSource,
    val observedDays: Int,
    val points: List<BodyTrendPoint>
)

internal data class BodyTrendResult(val groups: List<BodyTrendGroup>, val ineligible: Int)

/** A descriptive trailing median on complete, consecutive local days. Each day has equal
 * weight even if a person measured repeatedly. Inputs are the selected current versions.
 */
internal object BodyTrend {
    const val VERSION = "DAILY_MEDIAN_7_COMPLETE_V1"
    const val WINDOW_DAYS = 7

    fun summarize(series: BodyRawSeries): BodyTrendResult {
        val groups = linkedMapOf<BodyPlotSource, MutableMap<LocalDate, MutableList<BigDecimal>>>()
        var ineligible = 0
        for (observation in series.points) {
            val input = observation.input
            val value = input.rawValue?.trim()?.replace(',', '.')?.toBigDecimalOrNull()
            if (value == null || input.excludedFromTrend || input.method == BodyMethod.UNKNOWN ||
                (input.device.isNullOrBlank() && input.model.isNullOrBlank()) || input.conditions.isNullOrBlank() ||
                (input.quality != BodyQuality.MEASURED && input.quality != BodyQuality.DEVICE_ESTIMATE)) {
                ineligible++
                continue
            }
            val source = input.plotSource()
            val days = groups.getOrPut(source) { sortedMapOf() }
            days.getOrPut(LocalDate.parse(input.localDate)) { mutableListOf() }.add(value)
        }
        return BodyTrendResult(groups.map { (source, days) ->
            val summaries = days.map { (date, values) ->
                val sorted = values.sorted()
                Day(date, median(sorted), sorted.first(), sorted.last(), sorted.size)
            }
            val points = summaries.windowed(WINDOW_DAYS).mapNotNull { week ->
                if (ChronoUnit.DAYS.between(week.first().date, week.last().date) != (WINDOW_DAYS - 1).toLong())
                    return@mapNotNull null
                BodyTrendPoint(week.last().date, median(week.map { it.median }.sorted()),
                    week.minOf { it.minimum }, week.maxOf { it.maximum }, week.sumOf { it.observations })
            }
            BodyTrendGroup(source, days.size, points)
        }, ineligible)
    }

    private data class Day(val date: LocalDate, val median: BigDecimal, val minimum: BigDecimal,
        val maximum: BigDecimal, val observations: Int)

    private fun median(sorted: List<BigDecimal>): BigDecimal {
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle]
            else (sorted[middle - 1] + sorted[middle]).divide(BigDecimal.valueOf(2))
    }
}
