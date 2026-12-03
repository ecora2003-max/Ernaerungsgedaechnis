package de.ernaehrung.demo.data.fitness

import java.time.LocalDate
import java.time.Period
import java.time.temporal.ChronoUnit

internal enum class BodyHistoryPeriod(private val span: Period?, val label: String) {
    DAYS_7(Period.ofDays(7), "7 Tage"), DAYS_14(Period.ofDays(14), "14 Tage"),
    DAYS_28(Period.ofDays(28), "28 Tage"), DAYS_30(Period.ofDays(30), "30 Tage"),
    DAYS_42(Period.ofDays(42), "42 Tage"), DAYS_90(Period.ofDays(90), "90 Tage"),
    YEAR(Period.ofYears(1), "1 Jahr"), ALL(null, "Alle");

    /** The selected day is included; the preceding anniversary is excluded. */
    fun startOn(referenceDate: LocalDate): LocalDate? = span?.let { referenceDate.minus(it).plusDays(1) }
}

internal data class BodyRawObservation(val id: String, val input: BodyMeasurementInput)
internal data class BodyRawMeasure(val metric: BodyMetric, val name: String?, val unit: String)
internal data class BodyRawSeries(val measure: BodyRawMeasure, val points: List<BodyRawObservation>,
    val daysWithoutKnownValue: List<LocalDate>?)
internal data class BodyRawWindow(val start: LocalDate?, val end: LocalDate?,
    val series: List<BodyRawSeries>, val outsideWindowCount: Int)

/** Read-only calendar selection of current immutable versions. Original local
 * measurement dates are never shifted into the display timezone. Date-only
 * observations remain date-only. No interpolation, outlier removal, averaging,
 * source merging or energy estimation takes place.
 */
internal object BodyRawHistory {
    const val METHOD_VERSION = "ORIGINAL_LOCAL_DATE_V1"

    fun select(current: List<BodyRawObservation>, period: BodyHistoryPeriod, referenceDate: LocalDate): BodyRawWindow {
        val start = period.startOn(referenceDate)
        val selected = current.filter {
            val date = LocalDate.parse(it.input.localDate)
            start == null || (date >= start && date <= referenceDate)
        }.sortedWith(compareByDescending<BodyRawObservation> { it.input.localDate }
            .thenByDescending { it.input.localTime }.thenBy { it.id })
        // Known measures remain visible even when the selected window is empty.
        // Different custom names/units never become a single measure.
        val measures = current.map { row -> BodyRawMeasure(row.input.metric, row.input.name,
            row.input.customUnit ?: row.input.metric.unit) }.distinct()
            .sortedWith(compareBy<BodyRawMeasure> { it.metric.ordinal }.thenBy { it.name }.thenBy { it.unit })
        val series = measures.map { measure ->
            val points = selected.filter { it.input.metric == measure.metric && it.input.name == measure.name &&
                (it.input.customUnit ?: it.input.metric.unit) == measure.unit }
            BodyRawSeries(measure, points, daysWithoutKnownValue(points, start, referenceDate))
        }
        return BodyRawWindow(start, referenceDate.takeIf { start != null }, series, current.size - selected.size)
    }

    fun daysWithoutKnownValue(points: List<BodyRawObservation>, start: LocalDate?, end: LocalDate): List<LocalDate>? {
        if (start == null) return null
        val knownDates = points.asSequence().filter { it.input.rawValue != null }
            .map { LocalDate.parse(it.input.localDate) }.toSet()
        return (0L..ChronoUnit.DAYS.between(start, end)).mapNotNull { offset ->
            start.plusDays(offset).takeUnless { it in knownDates }
        }
    }
}
