package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.design.WorkspaceTextButton as TextButton
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.fitness.BodyRawSeries
import de.ernaehrung.demo.data.fitness.BodyTrend
import de.ernaehrung.demo.data.fitness.BodyTrendGroup
import de.ernaehrung.demo.ui.Fold
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@Composable
internal fun BodyTrendSection(series: BodyRawSeries, start: LocalDate?, end: LocalDate?) {
    Fold("7-Tage-Median · ${series.measure.name ?: series.measure.metric.label}") {
        val result = remember(series) { BodyTrend.summarize(series) }
        val first = remember(series, start) { start ?: series.points.minOfOrNull { LocalDate.parse(it.input.localDate) } }
        val last = remember(series, end) { end ?: series.points.maxOfOrNull { LocalDate.parse(it.input.localDate) } }
        Text("Pro Messtag zählt ein Median. Aus sieben aufeinanderfolgenden Tagen mit gleicher Methode, Geräteangabe, Qualität und gleichen Messbedingungen entsteht ein Trendpunkt. Fehlende Tage unterbrechen den Verlauf.")
        if (result.ineligible > 0)
            Text("Unberücksichtigte Rohmessungen: ${result.ineligible}. Gründe sind fehlende Werte, ein Ausschluss, eigene Schätzungen oder fehlende Angaben zu Methode, Gerät, Bedingungen oder Qualität.")
        if (result.groups.isEmpty()) Text("Keine vergleichbaren Messungen im gewählten Zeitraum.")
        result.groups.forEach { group ->
            val source = group.source
            val sourceLabel = listOfNotNull(source.method.label, source.methodDetail, source.device, source.model,
                source.conditions, source.quality.label).joinToString(" · ")
            Text(sourceLabel, style = MaterialTheme.typography.titleSmall)
            val latest = group.points.lastOrNull()
            if (latest == null) {
                Text("Belegte Messtage: ${group.observedDays}. Im Zeitraum fehlen sieben aufeinanderfolgende Tage dieser Gruppe.")
            } else {
                val unit = series.measure.unit
                Text("Trendpunkte: ${group.points.size} · belegte Messtage: ${group.observedDays}")
                BodyTrendChart(group, checkNotNull(first), checkNotNull(last), unit)
                Text("Letzter Median am ${latest.date}: ${latest.median.display()} $unit. " +
                    "${latest.observations} Messungen in sieben Tagen, beobachtete Spanne " +
                    "${latest.lowestObserved.display()} bis ${latest.highestObserved.display()} $unit.")
                if (group.points.size > 1) key(source, start, end) {
                    val earlier = group.points.subList(0, group.points.lastIndex).asReversed()
                    Fold("Frühere Medianwerte (${earlier.size}) · $sourceLabel") {
                        var shown by remember { mutableIntStateOf(20) }
                        earlier.take(shown).forEach { point ->
                            val from = point.date.minusDays((BodyTrend.WINDOW_DAYS - 1).toLong())
                            Text("$from bis ${point.date} · Median ${point.median.display()} $unit · " +
                                "${point.observations} Messungen · beobachtete Spanne ${point.lowestObserved.display()} bis ${point.highestObserved.display()} $unit")
                        }
                        if (shown < earlier.size) TextButton({ shown += 20 }) { Text("Weitere Medianwerte anzeigen") }
                    }
                }
            }
        }
        Text("Die Spanne beschreibt die Streuung der Messwerte. Methode ${BodyTrend.VERSION}.",
            style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun BodyTrendChart(group: BodyTrendGroup, first: LocalDate, last: LocalDate, unit: String) {
    val points = group.points
    val days = ChronoUnit.DAYS.between(first, last)
    val low = points.minOf { it.median }
    val high = points.maxOf { it.median }
    val span = high - low
    val color = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.outline
    Text("$first bis $last · Medianbereich ${low.display()} bis ${high.display()} $unit",
        style = MaterialTheme.typography.bodySmall)
    Canvas(Modifier.fillMaxWidth().height(112.dp).testTag("body_trend_chart").semantics {
        contentDescription = "7-Tage-Median. Anzahl der Trendpunkte: ${points.size}. Wertebereich: ${low.display()} bis ${high.display()} $unit."
    }) {
        val inset = 5.dp.toPx()
        val width = (size.width - 2 * inset).coerceAtLeast(1f)
        val height = (size.height - 2 * inset).coerceAtLeast(1f)
        drawLine(axis, Offset(inset, inset), Offset(inset, inset + height))
        drawLine(axis, Offset(inset, inset + height), Offset(inset + width, inset + height))
        var previousDate: LocalDate? = null
        var previousPosition = Offset.Zero
        points.forEach { point ->
            val x = if (days == 0L) 0.5f else (ChronoUnit.DAYS.between(first, point.date).toDouble() / days).toFloat()
            val y = if (span.signum() == 0) 0.5f else (point.median - low).divide(span, MathContext.DECIMAL64).toFloat()
            val position = Offset(inset + x * width, inset + (1f - y) * height)
            if (previousDate == point.date.minusDays(1)) drawLine(color, previousPosition, position, 2.dp.toPx())
            drawCircle(color, 3.dp.toPx(), position)
            previousDate = point.date
            previousPosition = position
        }
    }
}

private fun BigDecimal.display(): String = stripTrailingZeros().toPlainString().replace('.', ',')
