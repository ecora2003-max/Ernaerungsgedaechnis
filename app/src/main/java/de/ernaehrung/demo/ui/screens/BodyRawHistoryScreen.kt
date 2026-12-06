package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.data.DataRecordCard as OutlinedCard
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceTextButton as TextButton
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import de.ernaehrung.demo.ui.c09.fitness.C09DateButton
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.ui.BodyMeasurementViewModel
import de.ernaehrung.demo.ui.Field
import de.ernaehrung.demo.ui.Fold
import de.ernaehrung.demo.ui.c14.C14Tile
import de.ernaehrung.demo.ui.c14.C14Heading
import de.ernaehrung.demo.ui.c14.C14Small
import de.ernaehrung.demo.ui.c14.C14Action
import de.ernaehrung.demo.ui.c14.c14Date
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Opens only the existing local read flow; no operation key or consent. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BodyRawHistoryScreen(onOpenEditor: () -> Unit, onOpenHealthExtra: () -> Unit,
    model: BodyMeasurementViewModel = rememberBodyMeasurementModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val imported by model.importedBodyFat.collectAsStateWithLifecycle(initialValue = Result.success(emptyList()))
    val today = LocalDate.now()
    var periodName by rememberSaveable { mutableStateOf(BodyHistoryPeriod.DAYS_28.name) }
    var appliedDate by rememberSaveable { mutableStateOf(today.toString()) }
    val referenceDate = LocalDate.parse(appliedDate)
    var shown by remember(periodName, referenceDate) { mutableIntStateOf(20) }
    var selectedSources by remember(periodName, referenceDate) {
        mutableStateOf(emptyMap<BodyRawMeasure, BodyPlotSource>())
    }
    val period = BodyHistoryPeriod.valueOf(periodName)
    val firstDay = period.startOn(referenceDate)
    val history = state.history
    val window = remember(history, period, referenceDate) {
        history?.let { BodyRawHistory.select(it.latest.map { row -> BodyRawObservation(row.id, row.input()) }, period, referenceDate) }
    }
    Column(Modifier.fillMaxWidth().testTag("body_raw_screen"), verticalArrangement = Arrangement.spacedBy(12.dp)) {

        Text("Messverlauf", style = MaterialTheme.typography.headlineSmall)
        C14Small("Deine gespeicherten Messwerte im Zeitverlauf")
        var periodOpen by remember { mutableStateOf(false) }
        Box {
            C14Action(period.label, "Zeitraum wählen") { periodOpen = true }
            DropdownMenu(periodOpen, { periodOpen = false }) {
                BodyHistoryPeriod.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(option.label) }, onClick = { periodName = option.name; periodOpen = false },
                        modifier = Modifier.testTag("body_raw_period_${option.name}"))
                }
            }
        }

        if (firstDay != null) {
            C09DateButton(appliedDate, if (referenceDate == today) "Stichtag · Heute" else "Stichtag · ${c14Date(appliedDate)}", "c09_body_raw_date") {
                appliedDate = it
            }
            if (referenceDate != today) TextButton({ appliedDate = today.toString() }) { Text("Heute") }
        }
        Text(if (firstDay == null) "Alle gespeicherten Messdaten"
            else "${c14Date(firstDay.toString())} – ${c14Date(referenceDate.toString())}",
            Modifier.testTag("body_raw_range"), style = MaterialTheme.typography.bodyMedium)

        when {
            state.readError -> Text("Die lokale Körpermesshistorie ist gerade nicht lesbar.")
            history == null || window == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            history.latest.isEmpty() -> C14Tile(Modifier.testTag("body_raw_empty")) {
                C14Heading("Noch keine Messungen")
                C14Small("Sobald Messwerte mit bekanntem Datum gespeichert sind, erscheinen sie hier.")
            }
            else -> {
                val visiblePoints = remember(window, selectedSources) {
                    window.series.associate { it.measure to it.pointsForSource(selectedSources[it.measure]) }
                }
                Text("${window.series.sumOf { it.points.size }} Messungen im Zeitraum · ${window.outsideWindowCount} außerhalb",
                    Modifier.testTag("body_raw_count"))
                window.series.forEach { series ->
                    val requestedSource = selectedSources[series.measure]
                    val source = remember(series, requestedSource) {
                        requestedSource?.takeIf { wanted -> series.points.any { it.input.plotSource() == wanted } }
                    }
                    val points = visiblePoints.getValue(series.measure)
                    Text("${series.measure.name ?: series.measure.metric.label} · ${series.measure.unit}",
                        style = MaterialTheme.typography.titleMedium)
                    Text("${points.count { it.input.rawValue != null }} bekannte Werte · ${points.count { it.input.rawValue == null }} unbekannte Werte · ${points.count { it.input.excludedFromTrend }} vom Trend ausgeschlossen")
                    BodyRawScatter(series, window.start, window.end, requestedSource) { next ->
                        if (next != selectedSources[series.measure]) {
                            selectedSources = if (next == null) selectedSources - series.measure
                                else selectedSources + (series.measure to next)
                            shown = 20
                        }
                    }
                    BodyTrendSection(series, window.start, window.end)
                    val missingDays = remember(series, source, firstDay, referenceDate) {
                        if (source == null) series.daysWithoutKnownValue
                        else BodyRawHistory.daysWithoutKnownValue(points, firstDay, referenceDate)
                    }
                    missingDays?.let { missing ->
                        val scope = if (source == null) "" else " in dieser Messgruppe"
                        Text("${missing.size} Kalendertage ohne erfassten bekannten Wert$scope. Dies ist keine Bewertung der Messqualität.",
                            Modifier.testTag("body_raw_gaps_${series.measure.metric.name}_${series.measure.name.orEmpty()}"))
                        if (missing.isNotEmpty()) {
                            Fold("Tage ohne Messwert") {
                                Text(missing.joinToString(", "))
                            }
                        }
                    }
                    if (points.isEmpty()) Text("Keine Messung dieses Körpermaßes im gewählten Zeitraum.")
                    if (source != null) Text("Originalmessungen dieser Messgruppe · ${points.size}")
                    points.take(shown).forEach { point ->
                        val row = history.latest.first { it.id == point.id }
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                BodyMeasurementDetails(row, "body_raw_value_${row.id}")
                            }
                        }
                    }
                }
                if (visiblePoints.values.any { it.size > shown }) OutlinedButton({ shown += 20 }) { Text("Weitere Rohwerte anzeigen") }
            }
        }
        if (history?.legacy?.isNotEmpty() == true) Text("${history.legacy.size} früher erfasste Zeilen bleiben in der Messhistorie erhalten. Ihr ursprünglicher lokaler Tagesbezug ist unbekannt; sie werden hier keinem Datumsfenster zugeordnet.")
        if (history?.latest?.isNotEmpty() == true || imported.getOrNull()?.isNotEmpty() == true) Fold("Messwerte vergleichen") {
            de.ernaehrung.demo.ui.c09.fitness.C09BodyDashboard(null, null)
        }
        C14Action("Messhistorie verwalten", "Messungen erfassen oder korrigieren", onClick = onOpenEditor)
        Fold("Hinweise zu Messdaten") {
            Text("Jeweils die aktuelle Korrekturversion. Messdaten werden beim Zeitzonenwechsel nicht verschoben; fehlende Werte bleiben unbekannt.")
            Text("Rohwertsicht ${BodyRawHistory.METHOD_VERSION}. Geräte, Methoden und Bedingungen stehen bei den Originalmessungen. Referenz: $referenceDate (${ZoneId.systemDefault().id})")
        }
        if (imported.isFailure) Text("Importierte Körperfettwerte sind gerade nicht lesbar.")
        imported.getOrNull()?.takeIf { it.isNotEmpty() }?.let { records ->
            ImportedBodyFatSection(records, period, referenceDate, onOpenHealthExtra)
        }
    }
}

@Composable
private fun ImportedBodyFatSection(records: List<HealthExtraStored>, period: BodyHistoryPeriod, day: LocalDate,
    onOpenHealthExtra: () -> Unit) {
    val window = remember(records, period, day) { selectImportedBodyFat(records, period, day) }
    var shown by remember(period, day) { mutableIntStateOf(20) }
    var source by remember(period, day) { mutableStateOf<BodyPlotSource?>(null) }
    val visible = remember(window, source) {
        if (source == null) window.samples else {
            val sourceIds = window.series.pointsForSource(source).mapTo(mutableSetOf()) { it.id }
            window.samples.filter { it.id in sourceIds }
        }
    }
    Text("Körperfettanteil aus Health Connect", Modifier.testTag("body_raw_imported"), style = MaterialTheme.typography.titleMedium)
    Text("Bereits lokal gespeicherte Quellmessungen. Messprinzip und Messbedingungen sind unbekannt.")
    BodyRawScatter(window.series, window.start, window.end, source) { next ->
        if (next != source) {
            source = next
            shown = 20
        }
    }
    if (visible.isEmpty()) Text("Keine importierte Körperfettmessung im gewählten Datumsfenster.")
    visible.take(shown).forEach { ImportedBodyFatRow(it) }
    if (window.missingSourceDay.isNotEmpty()) {
        Text("Quellmessungen ohne überlieferten lokalen Tag", style = MaterialTheme.typography.titleSmall)
        window.missingSourceDay.take(shown).forEach { ImportedBodyFatRow(it) }
    }
    if (visible.size > shown || window.missingSourceDay.size > shown)
        OutlinedButton({ shown += 20 }) { Text("Weitere importierte Messungen anzeigen") }
    OutlinedButton(onOpenHealthExtra) { Text("Quellen und Änderungshistorie öffnen") }
}

@Composable
private fun ImportedBodyFatRow(sample: ImportedBodyFatSample) {
    val row = sample.original
    val record = row.record
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(sample.value?.let { "${it.toString().replace('.', ',')} %" } ?: "Unbekannt",
                Modifier.testTag("body_raw_health_value_${record.externalId}"), style = MaterialTheme.typography.titleSmall)
            Text("Lokale Quellzeit: ${sample.sourceTime ?: "unbekannt"}")
            Text("UTC: ${Instant.ofEpochMilli(record.startAt)}")
            Text("Quellpaket: ${record.sourcePackage}")
            Text("Hersteller: ${record.manufacturer ?: "unbekannt"} · Modell: ${record.model ?: "unbekannt"}")
            Text("Lokale Version ${row.revision} · Quellversion ${record.clientRecordVersion}")
        }
    }
}
