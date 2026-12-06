package de.ernaehrung.demo.ui.c09.fitness

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.ui.KV
import de.ernaehrung.demo.ui.c09.design.GlassIconButton
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

internal data class C10BodyBucket(val first: LocalDate, val last: LocalDate, val mean: BigDecimal, val count: Int)
internal data class C10BodyGroup(
    val source: BodyPlotSource, val buckets: List<C10BodyBucket>,
    val count: Int, val mean: BigDecimal, val minimum: BigDecimal, val maximum: BigDecimal,
)
internal data class C10BodyTimelineResult(val groups: List<C10BodyGroup>, val notAggregated: Int)

/** Read-only presentation, distinct from BodyRawHistory and the stricter BodyTrend method.
 * No invented days or values; do not aggregate across device/method/quality/conditions.
 * Excluded and unparseable observations stay in the separately available raw history.
 */
internal fun c10BodyTimeline(series: BodyRawSeries, period: C09BodyPeriod, window: ClosedRange<LocalDate>): C10BodyTimelineResult {
    data class Sample(val day: LocalDate, val value: BigDecimal, val source: BodyPlotSource)
    val inWindow = series.points.filter { LocalDate.parse(it.input.localDate) in window }
    val samples = inWindow.mapNotNull { observation ->
        val input = observation.input
        if (input.excludedFromTrend || input.method == BodyMethod.UNKNOWN ||
            (input.device.isNullOrBlank() && input.model.isNullOrBlank()) || input.conditions.isNullOrBlank() ||
            input.quality !in setOf(BodyQuality.MEASURED, BodyQuality.DEVICE_ESTIMATE)) return@mapNotNull null
        val number = input.rawValue?.trim()?.replace(',', '.')?.toBigDecimalOrNull() ?: return@mapNotNull null
        Sample(LocalDate.parse(input.localDate), number, input.plotSource())
    }
    fun mean(values: List<BigDecimal>) = values.reduce(BigDecimal::add).divide(values.size.toBigDecimal(), MathContext.DECIMAL128)
    fun start(day: LocalDate): LocalDate = when (period) {
        C09BodyPeriod.WEEK, C09BodyPeriod.MONTH -> day
        C09BodyPeriod.HALF_YEAR -> window.start.plusDays(ChronoUnit.DAYS.between(window.start, day) / 7 * 7)
        C09BodyPeriod.YEAR -> maxOf(window.start, day.withDayOfMonth(1))
    }
    fun end(first: LocalDate): LocalDate = minOf(window.endInclusive, when (period) {
        C09BodyPeriod.WEEK, C09BodyPeriod.MONTH -> first
        C09BodyPeriod.HALF_YEAR -> first.plusDays(6)
        C09BodyPeriod.YEAR -> first.withDayOfMonth(first.lengthOfMonth())
    })
    val groups = samples.groupBy { it.source }.map { (source, values) ->
        val buckets = values.groupBy { start(it.day) }.entries.sortedBy { it.key }.map { (first, bucket) ->
            C10BodyBucket(first, end(first), mean(bucket.map { it.value }), bucket.size)
        }
        val measurements = values.map { it.value }
        C10BodyGroup(source, buckets, measurements.size, mean(measurements), measurements.min(), measurements.max())
    }
    return C10BodyTimelineResult(groups, inWindow.size - samples.size)
}

internal fun C09BodyPeriod.aggregationLabel(): String = when (this) {
    C09BodyPeriod.WEEK, C09BodyPeriod.MONTH -> "Tagesmittel"
    C09BodyPeriod.HALF_YEAR -> "7-Tage-Intervalle"
    C09BodyPeriod.YEAR -> "Monatsmittel"
}
private val axisDate = DateTimeFormatter.ofPattern("dd.MM.")
private val fullDate = DateTimeFormatter.ofPattern("dd.MM.yyyy")
private fun BigDecimal.label(): String = round(MathContext(6)).stripTrailingZeros().toPlainString().replace('.', ',')

@Composable
internal fun C10BodyTimeline(
    group: C10BodyGroup, window: ClosedRange<LocalDate>, unit: String, suffix: String, period: C09BodyPeriod,
) {
    val buckets = group.buckets
    if (buckets.isEmpty()) return
    var index by remember(group, window, period) { mutableIntStateOf(buckets.lastIndex) }
    val point = buckets[index]
    val low = minOf(group.minimum, buckets.minOf { it.mean })
    val high = maxOf(group.maximum, buckets.maxOf { it.mean })
    val daySpan = ChronoUnit.DAYS.between(window.start, window.endInclusive).coerceAtLeast(1L).toDouble()
    fun x(bucket: C10BodyBucket): Float =
        ((ChronoUnit.DAYS.between(window.start, bucket.first) + ChronoUnit.DAYS.between(bucket.first, bucket.last) / 2.0) / daySpan).toFloat()
    fun y(bucket: C10BodyBucket): Float = if (high.compareTo(low) == 0) 0.5f else
        (bucket.mean - low).divide(high - low, MathContext.DECIMAL128).toFloat()
    val axis = MaterialTheme.colorScheme.outlineVariant
    val accent = MaterialTheme.colorScheme.primary

    Text(period.aggregationLabel(), style = MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("${high.label()} $unit", style = MaterialTheme.typography.labelSmall)
        Text("${low.label()} $unit", style = MaterialTheme.typography.labelSmall)
    }
    Canvas(Modifier.fillMaxWidth().height(132.dp).testTag("c10_body_timeline_$suffix")
        .semantics { contentDescription = "${period.aggregationLabel()}: ${buckets.size} belegte Intervalle. Lücken bleiben leer." }
        .pointerInput(group, window, period) {
            detectTapGestures { tap ->
                val inset = 9.dp.toPx()
                val width = (size.width - 2 * inset).coerceAtLeast(1f)
                val nearest = buckets.indices.minByOrNull { kotlin.math.abs(inset + x(buckets[it]) * width - tap.x) }
                if (nearest != null) index = nearest
            }
        }) {
        val inset = 9.dp.toPx()
        val w = (size.width - 2 * inset).coerceAtLeast(1f)
        val h = (size.height - 2 * inset).coerceAtLeast(1f)
        for (i in 0..4) {
            val yy = inset + h * i / 4f
            drawLine(axis, Offset(inset, yy), Offset(inset + w, yy))
        }
        fun center(p: C10BodyBucket) = Offset(inset + w * x(p), inset + h * (1f - y(p)))
        buckets.zipWithNext().forEach { (a, b) ->
            if (a.last.plusDays(1) == b.first) drawLine(accent.copy(alpha = .7f), center(a), center(b), 2.dp.toPx())
        }
        buckets.forEachIndexed { i, p ->
            drawCircle(accent, 3.5.dp.toPx(), center(p))
            if (i == index) drawCircle(accent, 7.dp.toPx(), center(p), style = Stroke(1.5.dp.toPx()))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(window.start.format(axisDate), style = MaterialTheme.typography.labelSmall)
        Text(window.endInclusive.format(fullDate), style = MaterialTheme.typography.labelSmall)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        GlassIconButton({ index-- }, enabled = index > 0) { Icon(Icons.Outlined.ChevronLeft, "Vorheriges Messintervall") }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Ø ${point.mean.label()} $unit", Modifier.testTag("c10_body_timeline_value_$suffix"),
                style = MaterialTheme.typography.titleMedium)
            Text(if (point.first == point.last) point.first.format(fullDate)
                else "${point.first.format(axisDate)} – ${point.last.format(fullDate)}", style = MaterialTheme.typography.labelMedium)
            Text("${point.count} belegte Messwerte", style = MaterialTheme.typography.bodySmall)
        }
        GlassIconButton({ index++ }, enabled = index < buckets.lastIndex) { Icon(Icons.Outlined.ChevronRight, "Nächstes Messintervall") }
    }
    KV("Durchschnitt", "${group.mean.label()} $unit")
    KV("Minimum / Maximum", "${group.minimum.label()} / ${group.maximum.label()} $unit")
    Text("Nur Angaben dieser Messgruppe · ${group.count} einzelne Messwerte. Fehlende Tage bleiben fehlend.",
        style = MaterialTheme.typography.bodySmall)
}
