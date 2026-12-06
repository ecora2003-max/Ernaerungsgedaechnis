package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import androidx.compose.foundation.layout.*
import de.ernaehrung.demo.ui.c09.design.WorkspaceDropdownMenu as DropdownMenu
import de.ernaehrung.demo.ui.c09.design.WorkspaceMenuItem as DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.ui.Forest
import de.ernaehrung.demo.ui.c09.fitness.C09BodyPlot
import java.time.LocalDate

@Composable
internal fun BodyRawScatter(series: BodyRawSeries, start: LocalDate?, end: LocalDate?,
    selectedSource: BodyPlotSource?, onSourceChange: (BodyPlotSource?) -> Unit) {
    val all = remember(series, start, end) { BodyPlotProjection.project(series, start, end) }
    val suffix = "${series.measure.metric.name}_${series.measure.name.orEmpty()}_${series.measure.unit}"
    val colors = listOf(Forest, Color(0xFF945312), Color(0xFF395AA6), Color(0xFF85458E), Color(0xFF536776), Color(0xFF8B443D))
    val sourceIndex = selectedSource?.let { all.sources.indexOf(it) }?.takeIf { it >= 0 }
    val source = sourceIndex?.let(all.sources::get)
    if (selectedSource != null && source == null) LaunchedEffect(selectedSource) { onSourceChange(null) }
    val selectedLabel = sourceIndex?.let { "${it + 1}. ${all.sources[it].label()}" }
    val plot = remember(all, series, source) {
        if (source == null) all else BodyPlotProjection.project(
            series.copy(points = series.pointsForSource(source)), all.first, all.last)
    }
    if (all.sources.size > 1) {
        var expanded by remember { mutableStateOf(false) }
        Box {
            OutlinedButton({ expanded = true }, Modifier.testTag("body_plot_sources_$suffix")) {
                Text("Messgruppe wählen: ${selectedLabel ?: "Alle (${all.sources.size})"}")
            }
            DropdownMenu(expanded, { expanded = false }) {
                DropdownMenuItem(text = { Text("Alle Messgruppen") }, onClick = { onSourceChange(null); expanded = false },
                    modifier = Modifier.testTag("body_plot_source_all_$suffix"))
                all.sources.forEachIndexed { index, group ->
                    DropdownMenuItem(text = { Text("${index + 1}. ${group.label()}") }, onClick = { onSourceChange(group); expanded = false },
                        modifier = Modifier.testTag("body_plot_source_${index}_$suffix"))
                }
            }
        }
    }
    Text("Rohmesspunkte · ${plot.points.size} darstellbar · ${plot.unknownCount} unbekannt",
        Modifier.testTag("body_plot_count_$suffix"), style = MaterialTheme.typography.titleSmall)
    if (plot.unplottableCount > 0) Text("${plot.unplottableCount} Originaltexte haben keine darstellbare Dezimalposition. Sie bleiben in der Liste erhalten.")
    C09BodyPlot(plot, series.measure.unit, suffix, colors, sourceIndex)
}

internal fun BodyRawSeries.pointsForSource(source: BodyPlotSource?): List<BodyRawObservation> =
    if (source == null) points else points.filter { it.input.plotSource() == source }.ifEmpty { points }

private fun BodyPlotSource.label() = listOf(method.label, methodDetail ?: "keine weitere Methodendefinition",
    device ?: "Gerät unbekannt", model ?: "Modell unbekannt", quality.label, conditions ?: "Bedingungen unbekannt").joinToString(" · ")
