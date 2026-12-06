package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.data.DataRecordCard as OutlinedCard
import de.ernaehrung.demo.ui.c09.design.WorkspaceButton as Button
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceTextButton as TextButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceFilterChip as FilterChip
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.fitness.C09DateButton
import de.ernaehrung.demo.ui.c09.data.DataChoiceRow
import de.ernaehrung.demo.ui.c09.data.C10TaskDialog
import de.ernaehrung.demo.ui.c09.data.C10TaskDetails
import de.ernaehrung.demo.ui.c09.design.GlassButton
import de.ernaehrung.demo.ui.c09.design.EGFloatingSheet
import de.ernaehrung.demo.ui.c09.design.EGSheetFooter
import de.ernaehrung.demo.ui.c09.design.C12PrimaryButton
import de.ernaehrung.demo.ui.c14.C14Action
import de.ernaehrung.demo.ui.c14.C14Small
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.BodyMeasurementViewModel
import java.time.*
import java.util.UUID

@Composable
internal fun rememberBodyMeasurementModel(): BodyMeasurementViewModel {
    val context = LocalContext.current.applicationContext
    val factory = remember(context) { object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
            BodyMeasurementViewModel(FoodStore(FoodDatabase.localSandbox(context))) as T
    } }
    return viewModel(key = "local-body-measurements", factory = factory)
}

/** Read-only entry point. Merely showing local body values never creates an
 * operation key, import consent, provider read or nutrition/stock write.
 */
@Composable
internal fun BodyMeasurementSummary(onOpen: () -> Unit, onOpenHistory: (() -> Unit)? = null,
    model: BodyMeasurementViewModel = rememberBodyMeasurementModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val history = state.history
    OutlinedCard(Modifier.fillMaxWidth().testTag("fitness_body_summary")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Manuelle Körperwerte", style = MaterialTheme.typography.titleMedium)
            when {
                state.readError -> Text("Die lokale Körpermesshistorie ist gerade nicht lesbar.")
                history == null -> Text("Lokale Körpermessungen werden gelesen …")
                history.latest.isEmpty() && history.legacy.isEmpty() ->
                    Text("Noch keine eigenen Körpermessungen.", Modifier.testTag("fitness_body_empty"))
                history.latest.isEmpty() -> Text("Früher erfasste Körperwerte sind in deiner Messhistorie verfügbar.")
                else -> {
                    Text("Aus deiner Messhistorie · jeweils aktueller Korrekturstand")
                    history.latest.take(3).forEach { row ->
                        Text("${row.name ?: BodyMetric.valueOf(row.metric).label}: ${row.rawValue ?: "Unbekannt"} ${row.unit}",
                            Modifier.testTag("fitness_body_value_${row.id}"))
                        Text("Originales Messdatum: ${row.localDate} · ${row.localTime ?: "Uhrzeit unbekannt"} · ${row.zoneId ?: "Zeitzone unbekannt"}")
                        Text("Manuell · ${row.device ?: "Gerät unbekannt"} · ${BodyMethod.valueOf(row.method).label} · ${BodyQuality.valueOf(row.quality).label}")
                        row.methodDetail?.let { Text("Definition / Methode: $it") }
                        Text("Messbedingungen: ${row.conditions ?: "Unbekannt"}")
                        if (row.excludedFromTrend) Text("Für spätere Trends ausgeschlossen")
                    }
                }
            }
            Text("Diese Werte bleiben lokal und benötigen keine Health-Connect-Rechte. Es werden keine Ernährungsziele berechnet oder geändert.")
            OutlinedButton(onOpen, Modifier.testTag("fitness_open_body")) { Text("Körpermessungen erfassen und Verlauf öffnen") }
            onOpenHistory?.let { open ->
                OutlinedButton(open, Modifier.testTag("fitness_open_body_raw")) { Text("Rohwerte im Zeitraum ansehen") }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BodyMeasurementScreen(model: BodyMeasurementViewModel = rememberBodyMeasurementModel(), openNewInitially: Boolean = true) {
    val state by model.state.collectAsStateWithLifecycle()
    val c09 = LocalC09Enabled.current
    var editorOpen by remember { mutableStateOf(c09 && openNewInitially) }
    // No health value, draft or consent is retained in saved instance state.
    // Restore only the random operation key and whether it was a correction.
    var operation by rememberSaveable { mutableStateOf("body-${UUID.randomUUID()}") }
    var correctionOperation by rememberSaveable { mutableStateOf(false) }
    var correcting by remember { mutableStateOf<BodyMeasurementVersionEntity?>(null) }
    var legacyCorrection by remember { mutableStateOf<Pair<BodyMeasurementEntity, LegacyBodyField>?>(null) }
    var correctionToReveal by remember { mutableStateOf<String?>(null) }
    var choosingLegacy by remember { mutableStateOf<String?>(null) }
    var showHistory by remember { mutableStateOf<String?>(null) }
    var shownCurrent by remember { mutableIntStateOf(20) }
    var shownLegacy by remember { mutableIntStateOf(20) }
    val initialPurgeRevision = remember(model) { state.purgeRevision }
    fun begin(previous: BodyMeasurementVersionEntity? = null, legacy: Pair<BodyMeasurementEntity, LegacyBodyField>? = null) {
        editorOpen = true
        correcting = previous
        legacyCorrection = legacy
        correctionOperation = previous != null || legacy != null
        val nextOperation = "body-${UUID.randomUUID()}"
        correctionToReveal = nextOperation.takeIf { correctionOperation }
        operation = nextOperation
    }
    LaunchedEffect(operation) { model.openOperation(operation) }
    LaunchedEffect(state.purgeRevision) {
        if (state.purgeRevision > initialPurgeRevision) {
            choosingLegacy = null
            showHistory = null
            begin()
            if (c09) editorOpen = false
        }
    }
    LaunchedEffect(c09, state.keyChecked, state.key, state.busy, state.run?.kind) {
        if (c09 && state.keyChecked && state.key == operation && !state.busy && state.run?.kind?.let { it != "OPEN" } == true) {
            editorOpen = false
        }
    }
    Column(Modifier.fillMaxWidth().testTag("body_screen"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (c09) "Messhistorie" else "Körpermessungen", style = MaterialTheme.typography.headlineSmall)
        if (c09) {
            GlassButton({ begin() }, Modifier.fillMaxWidth().testTag("body_new"), enabled = !state.busy &&
                !state.readError && state.history != null) { Text("Messung erfassen") }
        }
        C10TaskDetails("Zu den Messdaten") {
            Text("Manuelle Werte bleiben auf diesem Gerät. Messungen und Geräteschätzungen sind getrennt gekennzeichnet. Möglichst unter vergleichbaren Bedingungen messen; Morgen- und Abendwerte können abweichen.")
            Text("Diese Angaben ändern keine Ernährungsziele, Verzehre oder Vorräte.")
        }
        state.message?.let { Text(it, Modifier.testTag("body_message")) }
        if (state.readError) OutlinedButton({ model.retryHistory() }) { Text("Lokale Messhistorie erneut lesen") }
        if (state.busy || state.history == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        val run = state.run
        val keyReady = state.keyChecked && state.key == operation
        if (keyReady && run != null && run.kind != "OPEN") {
            Text(if (run.kind == "SAVE") "Vorgang gespeichert. Ein erneuter Aufruf erzeugt keine zweite Messung."
                else "Abgeschlossener Vorgang ohne gespeicherte Messwerte.", Modifier.testTag("body_saved"))
        } else if (correctionOperation && correcting == null && legacyCorrection == null) {
            if (keyReady && run?.kind == "OPEN") {
                Text("Korrektur unterbrochen. Wähle den zu korrigierenden Wert erneut in der Messhistorie aus.",
                    Modifier.testTag("body_correction_interrupted"))
            }
        } else if (!c09 || editorOpen) key(operation) {
            val editorOperation = operation
            val titleRequester = remember { BringIntoViewRequester() }
            var titlePlaced by remember { mutableStateOf(false) }
            val readyToReveal = titlePlaced && correctionToReveal == editorOperation && keyReady && !state.busy
            LaunchedEffect(readyToReveal) {
                if (readyToReveal) {
                    titleRequester.bringIntoView()
                    if (correctionToReveal == editorOperation) correctionToReveal = null
                }
            }
            val predecessorCurrent = (correcting == null || state.history?.latest?.any { it.id == correcting?.id } == true) &&
                (legacyCorrection == null || state.history?.let { h ->
                    h.legacy.any { it.id == legacyCorrection?.first?.id } && h.legacy.none { it.correctsId == legacyCorrection?.first?.id } &&
                        h.versions.none { it.legacyOriginId == legacyCorrection?.first?.id && it.legacyField == legacyCorrection?.second?.name }
                } == true)
            if (!predecessorCurrent) Text("Diese Messung wurde inzwischen korrigiert. Öffne die aktuelle Version in der Historie.")
            val legacyInput = legacyCorrection?.let { legacyBodyInput(it.first, it.second) }
            val form: @Composable () -> Unit = {
                BodyMeasurementEditor(
                    correcting,
                    state.busy || !keyReady || !predecessorCurrent || state.readError || state.history == null,
                    legacyInput,
                    titleModifier = Modifier.bringIntoViewRequester(titleRequester)
                        .onGloballyPositioned { titlePlaced = true },
                ) { input, confirmed ->
                    model.save(operation, input, correcting?.id, confirmed, legacyCorrection?.first?.id, legacyCorrection?.second)
                }
            }
            if (c09) EGFloatingSheet(
                if (correcting != null || legacyCorrection != null) "Messung korrigieren" else "Neue Messung",
                close = { editorOpen = false }, modifier = Modifier.testTag("c10-body-measurement-dialog"), canClose = !state.busy,
            ) {
                state.message?.let { Text(it, Modifier.testTag("body_dialog_message")) }
                if (!predecessorCurrent) Text("Diese Messung wurde inzwischen korrigiert. Aktuellen Wert in der Historie öffnen.")
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!keyReady && !state.busy) OutlinedButton({ model.openOperation(operation) }) { Text("Vorgangsstatus erneut prüfen") }
                if (state.readError) OutlinedButton({ model.retryHistory() }) { Text("Messdaten erneut lesen") }
                form()
            } else form()
        }
        if (!state.keyChecked && !state.busy) OutlinedButton({ model.openOperation(operation) }) { Text("Vorgangsstatus erneut prüfen") }
        if (!c09) OutlinedButton({ begin() }, enabled = !state.busy && keyReady && !state.readError && state.history != null,
            modifier = Modifier.testTag("body_new")) { Text("Neue Messung beginnen") }
        val history = state.history
        Text("Messhistorie", style = MaterialTheme.typography.titleMedium)
        if (history != null && history.latest.isEmpty() && history.legacy.isEmpty())
            Text("Noch keine eigenen Körpermessungen.", Modifier.testTag("body_empty"))
        history?.latest?.take(shownCurrent)?.forEach { row ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("body_row_${row.id}")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (c09) {
                        Text("${row.name ?: BodyMetric.valueOf(row.metric).label}: ${row.rawValue ?: "Unbekannt"} ${row.unit}",
                            Modifier.testTag("body_value_${row.id}"), style = MaterialTheme.typography.titleLarge)
                        Text("${row.localDate} · Manuell · ${BodyQuality.valueOf(row.quality).label}")
                        C10TaskDetails("Messdetails & Herkunft") { BodyMeasurementDetails(row, "body_detail_${row.id}") }
                    } else BodyMeasurementDetails(row)
                    TextButton({ showHistory = if (showHistory == row.seriesId) null else row.seriesId },
                        Modifier.testTag("body_history_${row.id}")) { Text("Korrekturhistorie anzeigen") }
                    if (showHistory == row.seriesId) {
                        val versions = history.versions.filter { it.seriesId == row.seriesId }.sortedBy { it.revision }
                        versions.firstNotNullOfOrNull { it.legacyOriginId }?.let { id ->
                            history.legacy.find { it.id == id }?.let { old ->
                                Column(Modifier.testTag("body_legacy_original_$id")) { LegacyBodyDetails(old) }
                            }
                        }
                        versions.forEach { old -> BodyMeasurementDetails(old, "body_version_${old.id}") }
                    }
                    OutlinedButton({ begin(previous = row) }, enabled = !state.busy && keyReady && !state.readError,
                        modifier = Modifier.testTag("body_correct_${row.id}")) { Text("Diese Messung korrigieren") }
                }
            }
        }
        if ((history?.latest?.size ?: 0) > shownCurrent) {
            OutlinedButton({ shownCurrent += 20 }) { Text("Weitere Messungen") }
        }
        history?.legacy?.take(shownLegacy)?.forEach { row ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("body_legacy_${row.id}")) { Column(Modifier.padding(12.dp)) {
                LegacyBodyDetails(row)
                val fields = history.versions.filter { it.legacyOriginId == row.id }.mapNotNull { it.legacyField }.toSet()
                if (fields.isNotEmpty()) Text("Bereits feldbezogen korrigiert: ${fields.joinToString()}. Originalwerte bleiben hier unverändert erhalten.")
                OutlinedButton({ choosingLegacy = if (choosingLegacy == row.id) null else row.id },
                    enabled = !state.busy && keyReady && !state.readError && history.legacy.none { it.correctsId == row.id },
                    modifier = Modifier.testTag("body_legacy_choose_${row.id}")) { Text("Bestimmten früheren Wert korrigieren") }
                if (choosingLegacy == row.id) LegacyBodyField.entries.forEach { field ->
                    TextButton({ choosingLegacy = null; begin(legacy = row to field) },
                        enabled = field.name !in fields && !state.busy && keyReady,
                        modifier = Modifier.testTag("body_legacy_field_${row.id}_${field.name}")) {
                        Text(field.customName ?: field.metric.label)
                    }
                }
            } }
        }
        if ((history?.legacy?.size ?: 0) > shownLegacy) {
            OutlinedButton({ shownLegacy += 20 }) { Text("Weitere frühere Messungen") }
        }
        if (history != null && (history.latest.isNotEmpty() || history.legacy.isNotEmpty())) {
            C10TaskDetails("Körpermessdaten verwalten") {
                var deleteApproved by remember(history.versions, history.legacy) { mutableStateOf(false) }
                Row {
                    Checkbox(deleteApproved, { deleteApproved = it }, Modifier.testTag("body_delete_confirm"))
                    Text("Gesamte lokale Körpermesshistorie einschließlich Korrekturen löschen")
                }
                Button({ deleteApproved = false; model.purge(true) }, enabled = deleteApproved && !state.busy && !state.readError,
                    modifier = Modifier.testTag("body_delete")) { Text("Körpermesshistorie löschen") }
                Text("Die Löschung betrifft Körperwerte auf diesem Gerät. Ernährung, Vorräte und Samsung Health bleiben erhalten. Zufällige gesperrte Vorgangskennungen verhindern spätere Wiederholungen; sie enthalten keine Messwerte.")
            }
        }
    }
}

@Composable
internal fun BodyMeasurementDetails(row: BodyMeasurementVersionEntity, tag: String = "body_value_${row.id}") {
    Text("${row.name ?: BodyMetric.valueOf(row.metric).label}: ${row.rawValue ?: "Unbekannt"} ${row.unit} · Version ${row.revision}", Modifier.testTag(tag),
        style = MaterialTheme.typography.titleSmall)
    Text("${row.localDate} · ${row.localTime ?: "Uhrzeit unbekannt"} · Zeitzone: ${row.zoneId ?: "Unbekannt"}")
    Text("UTC: ${row.utc ?: "Nicht bestimmbar"} · Versatz: ${row.offsetSeconds?.let { ZoneOffset.ofTotalSeconds(it).toString() } ?: "Unbekannt"}")
    Text("Quelle: manuell · Gerät: ${row.device ?: "Unbekannt"} · Modell: ${row.model ?: "Unbekannt"}")
    Text("${BodyMethod.valueOf(row.method).label} · ${BodyQuality.valueOf(row.quality).label}")
    row.methodDetail?.let { Text("Definition / Messmethode: $it") }
    Text("Messbedingungen: ${row.conditions ?: "Unbekannt"}")
    if (row.excludedFromTrend) Text("Von künftigen Trends ausdrücklich ausgeschlossen")
    row.correctionReason?.let { Text("Korrekturgrund: $it") }
}

/** Both drafts stay in this editor's memory. Changing the preset must not relabel a previous value or device. */
@Composable
private fun <T> rememberBodyDraftField(useWaterPreset: Boolean, initial: () -> T): MutableState<T> {
    val general = remember { mutableStateOf(initial()) }
    val water = remember { mutableStateOf(initial()) }
    return if (useWaterPreset) water else general
}

@Composable
private fun BodyMeasurementEditor(previous: BodyMeasurementVersionEntity?, blocked: Boolean, legacyInput: BodyMeasurementInput? = null,
    titleModifier: Modifier, save: (BodyMeasurementInput, Boolean) -> Unit) {
    val original = previous?.input() ?: legacyInput
    val correcting = previous != null || legacyInput != null
    var metric by remember { mutableStateOf(original?.metric ?: BodyMetric.WEIGHT) }
    var useWaterPreset by remember { mutableStateOf(false) }
    var raw by rememberBodyDraftField(useWaterPreset) { original?.rawValue ?: "" }
    var unknown by rememberBodyDraftField(useWaterPreset) { original != null && original.rawValue == null }
    var date by rememberBodyDraftField(useWaterPreset) { original?.localDate ?: LocalDate.now().toString() }
    var time by rememberBodyDraftField(useWaterPreset) { original?.localTime ?: "" }
    var zone by rememberBodyDraftField(useWaterPreset) { original?.zoneId ?: if (original == null) ZoneId.systemDefault().id else "" }
    var offset by rememberBodyDraftField(useWaterPreset) { original?.explicitOffset ?: "" }
    var name by remember { mutableStateOf(original?.name ?: "") }
    var unit by remember { mutableStateOf(original?.customUnit ?: "") }
    var device by rememberBodyDraftField(useWaterPreset) { original?.device ?: "" }
    var model by rememberBodyDraftField(useWaterPreset) { original?.model ?: "" }
    var method by rememberBodyDraftField(useWaterPreset) { original?.method ?: BodyMethod.UNKNOWN }
    var methodDetail by rememberBodyDraftField(useWaterPreset) { original?.methodDetail ?: "" }
    var conditions by rememberBodyDraftField(useWaterPreset) { original?.conditions ?: "" }
    var quality by rememberBodyDraftField(useWaterPreset) { original?.quality ?: BodyQuality.UNKNOWN }
    var excluded by rememberBodyDraftField(useWaterPreset) { original?.excludedFromTrend ?: false }
    var reason by remember { mutableStateOf("") }
    fun optional(text: String) = text.takeIf(String::isNotBlank)
    val customName = if (useWaterPreset) LegacyBodyField.WATER.customName else optional(name)
    val customUnit = if (useWaterPreset) LegacyBodyField.WATER.unit else optional(unit)
    val input = BodyMeasurementInput(metric, if (unknown) null else raw, date, optional(time), optional(zone), optional(offset),
        customName.takeIf { metric == BodyMetric.OTHER }, customUnit.takeIf { metric == BodyMetric.OTHER },
        optional(device), optional(model), method, optional(methodDetail), optional(conditions),
        if (method == BodyMethod.BIA) BodyQuality.DEVICE_ESTIMATE else quality, excluded,
        optional(reason).takeIf { correcting })
    val c09 = LocalC09Enabled.current
    if (!c09 || correcting) Text(if (previous != null) "Korrektur zu Version ${previous.revision}" else if (legacyInput != null) "Korrektur eines früheren Messfeldes" else "Neue manuelle Messung",
        titleModifier.testTag("body_editor_title"), style = MaterialTheme.typography.titleMedium)
    if (!correcting && c09) {
        var menuOpen by remember { mutableStateOf(false) }
        Box(titleModifier.fillMaxWidth().testTag("body_editor_title")) {
            C14Action(if (useWaterPreset) "${LegacyBodyField.WATER.customName} (${LegacyBodyField.WATER.unit})" else metric.label,
                "Messwert auswählen") { menuOpen = true }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                BodyMetric.entries.forEach { candidate ->
                    DropdownMenuItem(text = { Text(candidate.label) }, onClick = {
                        metric = candidate; useWaterPreset = false; menuOpen = false
                    }, modifier = Modifier.testTag("body_metric_${candidate.name}"))
                }
                DropdownMenuItem(text = { Text("${LegacyBodyField.WATER.customName} (${LegacyBodyField.WATER.unit})") },
                    onClick = { metric = BodyMetric.OTHER; useWaterPreset = true; menuOpen = false },
                    modifier = Modifier.testTag("body_preset_water_percent"))
            }
        }
    } else if (!correcting) {
        DataChoiceRow {
            BodyMetric.entries.forEach { candidate ->
                FilterChip(!useWaterPreset && metric == candidate, { metric = candidate; useWaterPreset = false },
                    label = { Text(candidate.label) }, modifier = Modifier.testTag("body_metric_${candidate.name}"))
            }
            FilterChip(useWaterPreset, { metric = BodyMetric.OTHER; useWaterPreset = true },
                label = { Text("${LegacyBodyField.WATER.customName} (${LegacyBodyField.WATER.unit})") },
                modifier = Modifier.testTag("body_preset_water_percent"))
        }
    } else Text("${original?.name ?: metric.label} · ${original?.customUnit ?: metric.unit} · Original bleibt erhalten")
    if (legacyInput != null) Text("Ursprüngliches Ortsdatum ist nicht überliefert. Datum ausdrücklich neu prüfen und eingeben; es wird nichts aus UTC vorbelegt.")
    if (!c09) when (metric) {
        BodyMetric.WEIGHT -> Text("Möglichst morgens nach dem Toilettengang und vor dem Essen oder Trinken dieselbe Waage verwenden. Ein auf der Uhr eingetragenes Gewicht ist eine Nutzerangabe.")
        BodyMetric.WAIST -> Text("Die Taille regelmäßig an derselben festgelegten Stelle messen. Du kannst die Messstelle unter „Messbedingungen“ festhalten.")
        else -> Unit
    }
    fun Modifier.field(tag: String) = fillMaxWidth().testTag(tag)
    OutlinedTextField(raw, { raw = it }, enabled = !unknown, label = { Text("Messwert · ${if (metric == BodyMetric.OTHER) customUnit.orEmpty() else metric.unit}") },
        modifier = Modifier.field("body_input_value"), singleLine = true)
    Row { Checkbox(unknown, { unknown = it }, Modifier.testTag("body_value_unknown")); Text("Wert unbekannt") }
    if (metric == BodyMetric.OTHER && !correcting && !useWaterPreset) {
        OutlinedTextField(name, { name = it }, label = { Text("Körpermaß eindeutig benennen") }, modifier = Modifier.field("body_input_name"))
        OutlinedTextField(unit, { unit = it }, label = { Text("Originaleinheit") }, modifier = Modifier.field("body_input_unit"))
    }
    if (LocalC09Enabled.current) {
        C09DateButton(date, "Messdatum · ${if (date == LocalDate.now().toString()) "Heute" else de.ernaehrung.demo.ui.c14.c14Date(date)}", "c09_body_date") { date = it }
    } else OutlinedTextField(date, { date = it }, label = { Text("Messdatum JJJJ-MM-TT") }, modifier = Modifier.field("body_input_date"), singleLine = true)
    C10TaskDetails(if (c09) "Weitere Angaben (optional)" else "Uhrzeit, Gerät & Messmethode") {
        if (c09) {
            C14Small("Uhrzeit, Gerät, Messmethode und Qualität")
            OutlinedTextField(date, { date = it }, label = { Text("Messdatum JJJJ-MM-TT") }, modifier = Modifier.field("body_input_date"), singleLine = true)
            if (metric == BodyMetric.WEIGHT) C14Small("Für vergleichbare Messungen möglichst dieselbe Waage unter ähnlichen Bedingungen verwenden.")
            if (metric == BodyMetric.WAIST) C14Small("Die Messstelle kannst du unter Messbedingungen festhalten.")
        }
        OutlinedTextField(time, { time = it }, label = { Text("Uhrzeit HH:MM[:SS] · leer = unbekannt") }, modifier = Modifier.field("body_input_time"), singleLine = true)
        OutlinedTextField(zone, { zone = it }, label = { Text("Zeitzone · leer = unbekannt") }, modifier = Modifier.field("body_input_zone"), singleLine = true)
        OutlinedTextField(offset, { offset = it }, label = { Text("UTC-Versatz bei doppelter Uhrzeit, z.B. +01:00") }, modifier = Modifier.field("body_input_offset"), singleLine = true)
        Text("Ohne bekannte Uhrzeit und Zeitzone oder Versatz wird kein UTC-Zeitpunkt erfunden. Bei der herbstlichen Zeitumstellung wähle den tatsächlich geltenden Versatz.")
        OutlinedTextField(device, { device = it }, label = { Text("Messgerät / Hersteller · optional") }, modifier = Modifier.field("body_input_device"))
        OutlinedTextField(model, { model = it }, label = { Text("Gerätemodell · optional") }, modifier = Modifier.field("body_input_model"))
        Text("Messprinzip")
        DataChoiceRow {
            BodyMethod.entries.forEach { candidate -> FilterChip(method == candidate, { method = candidate },
                label = { Text(candidate.label) }, modifier = Modifier.testTag("body_method_${candidate.name}")) }
        }
        OutlinedTextField(methodDetail, { methodDetail = it }, label = { Text("Messmethode / genaue Muskeldefinition") }, modifier = Modifier.field("body_input_method_detail"))
        OutlinedTextField(conditions, { conditions = it }, label = { Text("Messbedingungen, z.B. morgens vor Frühstück") }, modifier = Modifier.field("body_input_conditions"))
        Text("Qualität")
        DataChoiceRow {
            BodyQuality.entries.forEach { candidate -> FilterChip(quality == candidate, { quality = candidate },
                label = { Text(candidate.label) }, modifier = Modifier.testTag("body_quality_${candidate.name}")) }
        }
        if (method == BodyMethod.BIA) Text("BIA wird als Geräteschätzung gespeichert. Für vergleichbare Werte dasselbe Gerät unter ähnlichen Bedingungen verwenden. Der Flüssigkeitshaushalt beeinflusst die Schätzung.")
        Row { Checkbox(excluded, { excluded = it }, Modifier.testTag("body_exclude_trend")); Text("Für spätere Trends ausschließen") }
    }
    if (correcting) OutlinedTextField(reason, { reason = it }, label = { Text("Grund der Korrektur") }, modifier = Modifier.field("body_input_reason"))
    val validation = runCatching { BodyMeasurementRules.normalize(input, Instant.now()) }
    if (date.isNotBlank() && (!c09 || raw.isNotBlank() || unknown || correcting)) validation.exceptionOrNull()?.message?.let { Text(it) }
    // Keep fields stable while editing; only the approval subtree changes key.
    // Every input change and immutable predecessor requires a fresh gesture.
    key(input, previous?.id, useWaterPreset) {
        var approved by remember { mutableStateOf(false) }
        Row { Checkbox(approved, { approved = it }, Modifier.testTag("body_confirm")); Text(if (c09) "Messung bestätigen" else "Diese Messung mit den angezeigten Angaben ausdrücklich bestätigen") }
        val canSave = approved && !blocked && validation.isSuccess && (!correcting || reason.isNotBlank())
        val submit = { val accepted = approved; approved = false; save(input, accepted) }
        if (c09) EGSheetFooter {
            C12PrimaryButton(if (correcting) "Korrektur speichern" else "Messung speichern", submit,
                Modifier.testTag("body_save"), enabled = canSave)
        } else Button(submit, enabled = canSave,
            modifier = Modifier.testTag("body_save")) { Text(if (!correcting) "Messung speichern" else "Korrekturversion speichern") }
    }
}

private fun legacyBodyInput(row: BodyMeasurementEntity, field: LegacyBodyField): BodyMeasurementInput {
    val value = when (field) {
        LegacyBodyField.WEIGHT -> row.weightKg
        LegacyBodyField.WAIST -> row.waistCm
        LegacyBodyField.BODY_FAT -> row.bodyFatPercent
        LegacyBodyField.MUSCLE_MASS -> row.muscleKg
        LegacyBodyField.WATER -> row.waterPercent
    }
    return BodyMeasurementInput(field.metric, value?.toString(), "", name = field.customName,
        customUnit = field.unit.takeIf { field.metric == BodyMetric.OTHER }, device = row.device,
        methodDetail = "Ursprüngliche Muskeldefinition nicht überliefert".takeIf { field == LegacyBodyField.MUSCLE_MASS },
        conditions = row.conditions?.takeIf { it.isNotBlank() }, excludedFromTrend = row.excludedFromTrend)
}

@Composable
private fun LegacyBodyDetails(row: BodyMeasurementEntity) {
    Text("Früher erfasste Originalmessung · ${Instant.ofEpochMilli(row.measuredAt)} (UTC)")
    Text("Gewicht: ${row.weightKg ?: "Unbekannt"} kg · Taille: ${row.waistCm ?: "Unbekannt"} cm")
    Text("Körperfett: ${row.bodyFatPercent ?: "Unbekannt"} % · Muskelmasse: ${row.muscleKg ?: "Unbekannt"} kg · Wasser: ${row.waterPercent ?: "Unbekannt"} %")
    Text("Quelle: ${row.source.label} · Gerät: ${row.device ?: "Unbekannt"} · Methode: ${row.method} · Qualität: ${row.quality.label}")
    Text("Bedingungen: ${row.conditions ?: "Unbekannt"}. Ursprünglicher lokaler Tages-/Zeitzonenbezug und genaue Muskeldefinition sind nicht überliefert.")
    Text("Erfasst: ${Instant.ofEpochMilli(row.recordedAt)} UTC · Vorgänger: ${row.correctsId ?: "Keiner überliefert"}")
    if (row.excludedFromTrend) Text("Von Trends ausgeschlossen")
}
