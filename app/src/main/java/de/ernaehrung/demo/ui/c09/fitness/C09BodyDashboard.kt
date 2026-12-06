package de.ernaehrung.demo.ui.c09.fitness

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.ui.Action
import de.ernaehrung.demo.ui.Panel
import de.ernaehrung.demo.ui.Fold
import de.ernaehrung.demo.ui.c09.data.C10TaskDetails
import de.ernaehrung.demo.ui.c09.design.C09DateDialog
import de.ernaehrung.demo.ui.c09.design.GlassFilterChip
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton
import de.ernaehrung.demo.ui.screens.BodyRawScatter
import de.ernaehrung.demo.ui.screens.rememberBodyMeasurementModel
import java.time.LocalDate
import java.time.Period
import java.time.format.DateTimeFormatter

internal enum class C09BodyPeriod(val label: String, private val span: Period) {
    WEEK("7 Tage", Period.ofDays(7)),
    MONTH("30 Tage", Period.ofDays(30)),
    HALF_YEAR("6 Monate", Period.ofMonths(6)),
    YEAR("1 Jahr", Period.ofYears(1));

    // Both ends derive from the same anchor, including across leap years and month ends.
    fun window(anchor: LocalDate, pagesBack: Int): ClosedRange<LocalDate> {
        val last = anchor.minus(span.multipliedBy(pagesBack))
        val first = anchor.minus(span.multipliedBy(pagesBack + 1)).plusDays(1)
        return first..last
    }
}

private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy")

@Composable
internal fun C09DateButton(value: String, label: String, tag: String, enabled: Boolean = true,
    onDate: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    GlassOutlinedButton({ open = true }, Modifier.testTag(tag), enabled = enabled) { Text(label) }
    if (open) {
        val today = LocalDate.now()
        val initial = runCatching { LocalDate.parse(value) }.getOrNull()?.takeIf { it.year in 1..9999 }?.coerceAtMost(today) ?: today
        C09DateDialog(initialDate = initial, onDismiss = { open = false }, onConfirm = {
            open = false
            onDate(it.toString())
        }, title = label, maxDate = today)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun C09BodyDashboard(onOpenEditor: (() -> Unit)?, onOpenHistory: (() -> Unit)?) {
    val model = rememberBodyMeasurementModel()
    val state by model.state.collectAsStateWithLifecycle()
    val history = state.history
    val importedState by model.importedBodyFat.collectAsStateWithLifecycle(initialValue = null)
    var period by remember { mutableStateOf(C09BodyPeriod.MONTH) }
    var anchor by remember { mutableStateOf(LocalDate.now()) }
    var pagesBack by remember { mutableIntStateOf(0) }
    val window = period.window(anchor, pagesBack)
    val today = LocalDate.now()
    val imported = remember(importedState) {
        importedState?.getOrNull()?.let { selectImportedBodyFat(it, BodyHistoryPeriod.ALL, today) }
    }
    val all = remember(history, state.readError, imported) {
        val manual = history?.takeUnless { state.readError }?.let {
            BodyRawHistory.select(it.latest.map { row -> BodyRawObservation(row.id, row.input()) },
                BodyHistoryPeriod.ALL, today).series
        }.orEmpty()
        manual + listOfNotNull(imported?.series?.takeIf { it.points.isNotEmpty() })
    }
    var selected by remember { mutableStateOf<BodyRawMeasure?>(null) }
    val primary = all.find { it.measure == selected } ?: all.firstOrNull()
    var comparisons by remember { mutableStateOf(emptyList<BodyRawMeasure>()) }
    val activeComparisons = all.filter { it.measure in comparisons && it.measure != primary?.measure }
    Panel(Modifier.testTag("fitness_body_summary")) {
        Text("Körpermessungen", style = MaterialTheme.typography.titleLarge)
        if (state.readError) {
            Text("Die manuelle Messhistorie konnte nicht gelesen werden.")
            GlassOutlinedButton(model::retryHistory) { Text("Messhistorie erneut lesen") }
        }
        if (importedState?.isFailure == true) Text("Gespeicherte Körperfettwerte aus Health Connect sind gerade nicht lesbar.")
        if ((!state.readError && history == null) || importedState == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!imported?.missingSourceDay.isNullOrEmpty()) Text("Bei importierten Messungen fehlt der lokale Messtag. Diese Einträge stehen unter Rohwerte, Quellen und Trends.")
        if (primary == null) {
            if (history != null && !state.readError && importedState?.isSuccess == true) {
                Text(if (history.legacy.isEmpty()) "Keine Körpermessungen mit bekanntem lokalem Messtag."
                    else "Den früheren Messungen fehlt das lokale Messdatum. Sie stehen in der Messhistorie.",
                    Modifier.testTag("fitness_body_empty"))
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                all.forEach { series ->
                    val measure = series.measure
                    GlassFilterChip(primary.measure == measure, {
                        selected = measure
                        comparisons = activeComparisons.map { it.measure } - measure
                    }, label = { Text(measure.displayName()) })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                C09BodyPeriod.entries.forEach { choice ->
                    GlassFilterChip(period == choice, { period = choice; pagesBack = 0 },
                        label = { Text(choice.label) }, modifier = Modifier.testTag("c09_body_period_${choice.name}"))
                }
            }
            Text("${window.start.format(dateFormat)} – ${window.endInclusive.format(dateFormat)}",
                Modifier.testTag("c09_body_period_range"), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GlassOutlinedButton({ pagesBack++ }, Modifier.testTag("c09_body_previous_window")) { Text("Früher") }
                GlassOutlinedButton({ pagesBack-- }, Modifier.testTag("c09_body_next_window"), enabled = pagesBack > 0) { Text("Später") }
                C09DateButton(window.endInclusive.toString(), "Stichtag wählen", "c09_body_calendar") {
                    anchor = LocalDate.parse(it)
                    pagesBack = 0
                }
                if (pagesBack > 0 || anchor != today) GlassOutlinedButton({ anchor = today; pagesBack = 0 }) { Text("Heute") }
            }
            C09BodySeries(primary, window, period)
            if (all.size > 1) {
                Text("Vergleichen · bis zu zwei weitere Körpermaße", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    all.filter { it.measure != primary.measure }.forEach { series ->
                        val measure = series.measure
                        val checked = series in activeComparisons
                        GlassFilterChip(checked, {
                            val current = activeComparisons.map { it.measure }
                            comparisons = if (checked) current - measure else current + measure
                        }, label = { Text(measure.displayName()) }, enabled = checked || activeComparisons.size < 2,
                            modifier = Modifier.testTag("c09_body_compare_${measure.metric.name}_${measure.name.orEmpty()}_${measure.unit}"))
                    }
                }
                activeComparisons.forEach { series -> key(series.measure) { C09BodySeries(series, window, period) } }
            }
        }
        onOpenEditor?.let { Action("Messung erfassen oder korrigieren", tag = "fitness_open_body", onClick = it) }
        onOpenHistory?.let { Action("Rohwerte, Quellen und Trends", secondary = true, tag = "fitness_open_body_raw", onClick = it) }
    }
}

@Composable
private fun C09BodySeries(series: BodyRawSeries, window: ClosedRange<LocalDate>, period: C09BodyPeriod) {
    val visible = remember(series, window) {
        series.copy(points = series.points.filter { LocalDate.parse(it.input.localDate) in window })
    }
    var source by remember(series.measure, window) { mutableStateOf<BodyPlotSource?>(null) }
    Text(series.measure.displayName(), style = MaterialTheme.typography.titleMedium)
    if (visible.points.isEmpty()) Text("Keine Messung im gewählten Zeitraum.")
    else {
        val timeline = remember(visible, period, window) { c10BodyTimeline(visible, period, window) }
        val suffix = "${series.measure.metric.name}_${series.measure.name.orEmpty()}_${series.measure.unit}"
        var chosen by remember(series.measure, window) { mutableStateOf<BodyPlotSource?>(null) }
        val group = timeline.groups.firstOrNull { it.source == chosen } ?: timeline.groups.firstOrNull()
        if (group == null) {
            Text("Keine Messgruppe mit vergleichbarer Herkunft im Zeitraum. Einzelwerte werden unverändert dargestellt.",
                style = MaterialTheme.typography.bodySmall)
            BodyRawScatter(visible, window.start, window.endInclusive, source, onSourceChange = { source = it })
        } else {
            if (timeline.groups.size > 1) {
                timeline.groups.forEachIndexed { index, entry ->
                    GlassFilterChip(entry == group, { chosen = entry.source },
                        label = { Text("Messgruppe ${index + 1} · ${entry.source.device ?: entry.source.model ?: "Gerät unbekannt"}") })
                }
            }
            Text(listOfNotNull(group.source.method.label, group.source.methodDetail, group.source.device,
                group.source.model, group.source.conditions, group.source.quality.label).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
            C10BodyTimeline(group, window, series.measure.unit, suffix, period)
            if (timeline.notAggregated > 0) Text("${timeline.notAggregated} Rohangaben nicht gemittelt (fehlender Wert, Ausschluss oder nicht ausreichende Quellenangaben).",
                style = MaterialTheme.typography.bodySmall)
            C10TaskDetails("Einzelmessungen anzeigen") {
                BodyRawScatter(visible, window.start, window.endInclusive, source, onSourceChange = { source = it })
            }
        }
    }
}

private fun BodyRawMeasure.displayName() =
    if (metric == BodyMetric.BODY_FAT && name == "Health Connect") "${metric.label} · Health Connect ($unit)"
    else "${name ?: metric.label} · manuell ($unit)"
