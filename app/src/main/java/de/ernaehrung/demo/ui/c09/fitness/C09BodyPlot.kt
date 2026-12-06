package de.ernaehrung.demo.ui.c09.fitness

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun C09BodyPlot(plot: BodyPlot, unit: String, suffix: String, colors: List<Color>, sourceIndex: Int?) {
    if (plot.points.isEmpty()) {
        Text("Keine darstellbaren Messwerte. Fehlende Werte bleiben unbekannt.")
        return
    }
    val ordered = remember(plot) { plot.points.sortedBy { it.date } }
    // Inspection is local to this projection. No health value is placed in saved instance state.
    var selectedId by remember(plot) { mutableStateOf<String?>(null) }
    val selectedIndex = ordered.indexOfFirst { it.id == selectedId }
    val low = requireNotNull(plot.minimum).stripTrailingZeros().toPlainString().replace('.', ',')
    val high = requireNotNull(plot.maximum).stripTrailingZeros().toPlainString().replace('.', ',')
    val label = "Messbereich $low bis $high $unit"
    val grid = MaterialTheme.colorScheme.outlineVariant
    val accent = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.surface
    Canvas(Modifier.fillMaxWidth().height(150.dp).testTag("body_plot_$suffix")
        .semantics { contentDescription = "Rohmessungen: ${plot.points.size}. $label. Kreuze markieren vom Trend ausgeschlossene Werte." }
        .pointerInput(plot) {
            detectTapGestures { tap ->
                val inset = 9.dp.toPx()
                val width = (size.width - 2 * inset).coerceAtLeast(1f)
                val height = (size.height - 2 * inset).coerceAtLeast(1f)
                fun distance(point: BodyPlotPoint): Float {
                    val dx = inset + width * point.x - tap.x
                    val dy = inset + height * (1f - point.yFromBottom) - tap.y
                    return dx * dx + dy * dy
                }
                val hit = ordered.minByOrNull(::distance)
                val radius = 24.dp.toPx()
                if (hit != null && distance(hit) <= radius * radius) selectedId = hit.id
            }
        }) {
        val inset = 9.dp.toPx()
        val width = (size.width - 2 * inset).coerceAtLeast(1f)
        val height = (size.height - 2 * inset).coerceAtLeast(1f)
        repeat(3) { index ->
            val y = inset + index * height / 2
            drawLine(grid, Offset(inset, y), Offset(inset + width, y), 1.dp.toPx())
        }
        fun position(point: BodyPlotPoint) = Offset(inset + point.x * width, inset + (1f - point.yFromBottom) * height)
        ordered.forEach { point ->
            val p = position(point)
            val color = colors[(sourceIndex ?: point.sourceIndex) % colors.size]
            val r = 4.dp.toPx()
            if (point.excluded) {
                drawLine(color, p - Offset(r, r), p + Offset(r, r), 2.dp.toPx())
                drawLine(color, p + Offset(-r, r), p + Offset(r, -r), 2.dp.toPx())
            } else {
                drawCircle(surface, r + 1.dp.toPx(), p)
                drawCircle(color, r, p)
            }
        }
        ordered.getOrNull(selectedIndex)?.let { drawCircle(accent, 7.dp.toPx(), position(it), style = Stroke(1.5.dp.toPx())) }
    }
    Text("$label · ${plot.first} bis ${plot.last}", style = MaterialTheme.typography.bodySmall)
    val point = ordered.getOrNull(selectedIndex)
    if (point != null) {
        Text("${point.date} · ${point.rawValue} $unit" + if (point.excluded) " · vom Trend ausgeschlossen" else "",
            Modifier.testTag("c09_body_point_$suffix"), style = MaterialTheme.typography.titleMedium)
        val source = plot.sources[point.sourceIndex]
        Text(listOfNotNull(source.method.label, source.device, source.model, source.methodDetail,
            source.conditions, source.quality.label).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        GlassOutlinedButton({ selectedId = ordered[selectedIndex - 1].id },
            Modifier.testTag("c09_body_previous_point_$suffix"), enabled = selectedIndex > 0) { Text("Voriger Punkt") }
        GlassOutlinedButton({ selectedId = ordered[selectedIndex + 1].id },
            Modifier.testTag("c09_body_next_point_$suffix"), enabled = selectedIndex < ordered.lastIndex) {
            Text(if (selectedIndex < 0) "Messpunkt ansehen" else "Nächster Punkt")
        }
    }
}
