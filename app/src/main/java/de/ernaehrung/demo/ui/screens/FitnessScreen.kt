package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.data.DataRecordCard as OutlinedCard
import de.ernaehrung.demo.ui.c09.design.WorkspaceButton as Button
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceTextButton as TextButton
import android.content.Intent
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.ernaehrung.demo.FitnessPrivacyActivity
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.Action
import de.ernaehrung.demo.ui.Panel
import de.ernaehrung.demo.ui.c09.data.C10TaskDetails
import de.ernaehrung.demo.ui.c09.design.GlassChoice
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectableGroup
import de.ernaehrung.demo.ui.Heading
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.design.GlassFilterChip
import de.ernaehrung.demo.ui.c09.design.C12PrimaryButton
import de.ernaehrung.demo.ui.c14.C14Segments
import de.ernaehrung.demo.ui.c14.C14Tile
import de.ernaehrung.demo.ui.c14.C14Heading
import de.ernaehrung.demo.ui.c14.C14Small
import de.ernaehrung.demo.ui.c14.C14Action
import de.ernaehrung.demo.ui.FitnessViewModel
import de.ernaehrung.demo.ui.FitnessPresentation
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Composable
internal fun rememberFitnessModel(): FitnessViewModel {
    val context = LocalContext.current.applicationContext
    val factory = remember(context) { object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
            FitnessViewModel(FoodStore(FoodDatabase.localSandbox(context)), AndroidHealthConnectSource(context)) as T
    } }
    return viewModel(key = "local-fitness", factory = factory)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FitnessScreen(model: FitnessViewModel = rememberFitnessModel(), onOpenBody: (() -> Unit)? = null,
    onOpenBodyHistory: (() -> Unit)? = null, nutritionContent: (@Composable () -> Unit)? = null,
    onOpenTraining: (() -> Unit)? = null, onOpenExtra: (() -> Unit)? = null,
    onOpenSourceWindow: ((HealthRecordVersionEntity) -> Unit)? = null, onOpenEnergyCoverage: (() -> Unit)? = null,
    sourcesOnly: Boolean = false, onOpenSources: (() -> Unit)? = null,
    trainingContent: (@Composable () -> Unit)? = null, analysisContent: (@Composable () -> Unit)? = null) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val launcher = rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()) {
        model.onPermissionResult() // Actual grants are reread; callback data grants no consent.
    }
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) model.onForeground() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.permissionLaunch) {
        val id = state.permissionLaunch
        if (id != null && model.consumePermissionLaunch(id)) {
            try { launcher.launch(model.requiredPermissions) }
            catch (_: Exception) { model.permissionLaunchFailed() }
        }
    }
    var approved by remember { mutableStateOf(false) }
    var deleteApproved by remember { mutableStateOf(false) }
    var shown by remember { mutableIntStateOf(20) }
    fun time(at: Long) = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss z")
        .format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))
    fun offset(seconds: Int?) = seconds?.let { ZoneOffset.ofTotalSeconds(it).id } ?: "unbekannt"
    val c09 = LocalC09Enabled.current
    var tab by rememberSaveable { mutableStateOf("Körper") }
    var sourcesOpen by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("fitness_screen"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (c09 && !sourcesOnly && !sourcesOpen) {
            Heading("Körper & Bewegung")
            C14Segments(listOf("Körper", "Training", "Analyse"), tab) { tab = it }
            when (tab) {
                "Körper" -> {
                    EGBodyOverview(onOpenBody, onOpenBodyHistory)
                    onOpenSources?.let { C14Action("Datenquellen", "Gesundheitsverbindung verwalten", onClick = it) }
                        ?: C14Action("Datenquellen", "Gesundheitsverbindung verwalten") { sourcesOpen = true }
                }
                "Training" -> if (trainingContent != null) trainingContent() else onOpenTraining?.let { C14Action("Training öffnen", onClick = it) }
                "Analyse" -> if (analysisContent != null) analysisContent() else onOpenEnergyCoverage?.let { C14Action("Datenabdeckung ansehen", onClick = it) }
            }
            return@Column
        }
        if (c09) {
            Heading("Gesundheitsverbindung", "Samsung Health über Health Connect")
            if (!sourcesOnly) C14Action("Körper & Bewegung") { sourcesOpen = false }
        } else Text("Fitness · Samsung Health", style = MaterialTheme.typography.headlineSmall)
        if (!c09) onOpenExtra?.let { open ->
            OutlinedButton(open, modifier = Modifier.testTag("fitness_open_extra")) { Text("Puls, Energie, Distanz & weitere Gesundheitsdaten") }
        }
        if (!c09) onOpenBody?.let { open ->
            BodyMeasurementSummary(open, onOpenBodyHistory)
        }
        if (!c09) onOpenEnergyCoverage?.let { open ->
            OutlinedButton(open, Modifier.testTag("fitness_open_energy_coverage")) { Text("Datenlage für die Energieanalyse") }
        }
        C10TaskDetails("So funktioniert die Gesundheitsverbindung") {
            Text("Galaxy Watch 4 synchronisiert zunächst mit Samsung Health auf dem Smartphone. Dort müssen Schritte und Training für Health Connect freigegeben sein. Die Übernahme kann verzögert sein.")
        }
        Text(when (state.availability) {
            FitnessHealthSource.Availability.AVAILABLE -> "Health Connect ist verfügbar."
            FitnessHealthSource.Availability.INSTALL_OR_UPDATE_REQUIRED -> "Health Connect muss installiert oder aktualisiert werden."
            FitnessHealthSource.Availability.UNSUPPORTED -> "Health Connect ist auf diesem Gerät nicht verfügbar."
            null -> "Gesundheitsverbindung wird geprüft …"
        }, Modifier.testTag("fitness_source_status"))
        if (state.availability == FitnessHealthSource.Availability.INSTALL_OR_UPDATE_REQUIRED &&
            Build.VERSION.SDK_INT < 34) {
            OutlinedButton({
                // Only this explicit public-store action may leave the app.
                // Installing the provider never grants local import consent.
                val provider = "com.google.android.apps.healthdata" // Same provider as the manifest query.
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("market://details?id=$provider&url=healthconnect%3A%2F%2Fonboarding"))
                        .setPackage("com.android.vending").putExtra("callerId", context.packageName))
                } catch (_: ActivityNotFoundException) {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=$provider"))) }
                    catch (_: RuntimeException) { model.providerInstallUnavailable() }
                } catch (_: SecurityException) { model.providerInstallUnavailable() }
            }, Modifier.testTag("fitness_install_provider")) { Text("Health Connect im Play Store installieren oder aktualisieren") }
        }
        state.message?.let { Text(it, Modifier.testTag("fitness_message")) }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val cache = state.cache
        if (c09 && cache == null) {
            Text("Die lokale Kopie und ihre Freigabe sind noch nicht lesbar.")
            onOpenExtra?.let { C14Action("Weitere Gesundheitsdaten", onClick = it) }
            return@Column
        }
        val enabled = cache?.state?.enabled == true
        if (!enabled) {
            Row {
                Checkbox(approved, { approved = it }, Modifier.testTag("fitness_opt_in"))
                Text("Schritte und Trainings aus Samsung Health nur auf diesem Gerät speichern und beim Öffnen automatisch aktualisieren.")
            }
            Button({ approved = false; model.connect() }, enabled = approved && !state.busy &&
                !state.awaitingPermission && state.availability == FitnessHealthSource.Availability.AVAILABLE,
                modifier = (if (c09) Modifier.fillMaxWidth() else Modifier).testTag("fitness_connect")) { Text(if (c09) "Verbinden & Daten übernehmen" else "Leserechte prüfen und Daten übernehmen") }
        } else {
            Text("Automatische Übernahme beim Öffnen eingeschaltet. Nur Schritte und Trainings werden gelesen.")
            Button({ model.resync() }, enabled = !state.busy && !state.awaitingPermission,
                modifier = (if (c09) Modifier.fillMaxWidth() else Modifier).testTag("fitness_resync")) { Text("Jetzt erneut synchronisieren") }
            OutlinedButton({ model.stop() }, Modifier.testTag("fitness_stop")) { Text("Übernahme ausschalten") }
        }
        C10TaskDetails("Rechte & Datenschutz") {
            OutlinedButton({
                try { context.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)) }
                catch (_: Exception) { model.settingsUnavailable() }
            }, Modifier.fillMaxWidth()) { Text("Health-Connect-Rechte verwalten") }
            OutlinedButton({ context.startActivity(Intent(context, FitnessPrivacyActivity::class.java)) }, Modifier.fillMaxWidth()) { Text("Datenschutz der Gesundheitsverbindung") }
        }
        val success = cache?.lastSuccess
        if (success == null) Text("Noch keine erfolgreich übernommene Gesundheitskopie.", Modifier.testTag("fitness_no_cache"))
        else {
            Text("Letzte erfolgreiche Übernahme: ${time(success.recordedAt)}", Modifier.testTag("fitness_last_sync"))
            Text("Gelesenes Fenster: ${time(requireNotNull(success.windowStart))} bis ${time(requireNotNull(success.windowEnd))}. Ältere Einträge bleiben gespeichert und wurden außerhalb dieses Fensters nicht neu abgeglichen.")
            Text("Schritte am ${success.day} (${success.dayZone}): ${success.aggregatedSteps?.toString() ?: "Unbekannt"}",
                Modifier.testTag("fitness_daily_steps"), style = MaterialTheme.typography.titleMedium)
            Text("Der Tageswert stammt aus Health Connect. Einzelne Telefon-/Uhrintervalle werden hier nicht zusammengezählt. Samsung Health als Quelle allein belegt kein bestimmtes Uhrenmodell.")
        }
        cache?.state?.lastErrorCode?.let {
            Text(FitnessImportDiagnostics.explain(it), Modifier.testTag("fitness_import_error_code"))
        }
        val visible = cache?.records.orEmpty().filter { it.visible }
        Text("Gespeicherte Trainings: ${visible.count { it.kind == FitnessRecordKind.WORKOUT.name }} · Schrittintervalle: ${visible.count { it.kind == FitnessRecordKind.STEPS.name }}",
            Modifier.testTag("fitness_record_counts"))
        if (!c09) onOpenTraining?.let { open ->
            OutlinedButton(open, Modifier.testTag("fitness_open_training")) { Text("Trainingsjournal öffnen") }
        }
        if (!c09) nutritionContent?.invoke()
        if (c09) onOpenExtra?.let { C14Action("Weitere Gesundheitsdaten", "Puls, Energie, Distanz und weitere Quellen", onClick = it) }
        C10TaskDetails("Originale & Quellhistorie") {
            visible.take(shown).forEach { row ->
                OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (row.kind == FitnessRecordKind.STEPS.name) "Schrittintervall: ${row.steps} Schritte"
                        else row.title?.takeIf { it.isNotBlank() } ?: "Training aus Samsung Health",
                        style = MaterialTheme.typography.titleSmall)
                    Text("${time(row.startAt)} bis ${time(row.endAt)} · Zeitspanne: ${FitnessPresentation.duration(row.endAt - row.startAt)}",
                        Modifier.testTag("fitness_duration_${row.kind}_${row.externalId}"))
                    Text("Quelle: Samsung Health · ${row.manufacturer?.takeIf { it.isNotBlank() } ?: "Hersteller unbekannt"} · ${row.model?.takeIf { it.isNotBlank() } ?: "Gerätemodell unbekannt"}")
                    Text(FitnessPresentation.recordingMethod(row.recordingMethod))
                    Text("Erfasster Gerätetyp: ${FitnessPresentation.device(row.deviceType)}")
                    if (row.kind == FitnessRecordKind.WORKOUT.name) {
                        Text("Trainingsart: ${FitnessPresentation.sport(row.exerciseType)}",
                            Modifier.testTag("fitness_sport_${row.externalId}"))
                        WorkoutDurationInfo(row, cache, state.busy || state.awaitingPermission) { model.readWorkoutDuration(row) }
                        Text("Diese Basisaufzeichnung enthält keine Puls- oder Energiewerte. Zusätzliche Health-Connect-Quelldaten können getrennt freigegeben werden; sie werden diesem Training nicht automatisch zugeschrieben.")
                        onOpenSourceWindow?.let { open ->
                            OutlinedButton({ open(row) }, modifier = Modifier.testTag("fitness_source_window_${row.externalId}")) { Text("Quelldaten im Trainingszeitfenster ansehen") }
                        }
                    }
                    Text("Quelländerung: ${time(row.sourceModifiedAt)} · lokale Version ${row.revision}")
                    Text("Zeitzonenversatz der Quelle: ${offset(row.startOffsetSeconds)} / ${offset(row.endOffsetSeconds)}")
                    TextButton({ model.showHistory(row) }) { Text("Änderungen dieses Eintrags") }
                } }
            }
            if (visible.size > shown) OutlinedButton({ shown += 20 }) { Text("Weitere Einträge anzeigen") }
            val deferred = cache?.records.orEmpty().filter {
                !it.visible && it.visibilityReason == FitnessRecordVisibility.DEFERRED_END_AFTER_CAPTURE
            }
            if (deferred.isNotEmpty()) {
                Text("Noch zurückgestellte Quellintervalle: ${deferred.size}", Modifier.testTag("fitness_deferred_records"))
                Text("Bei ihrer letzten Prüfung endeten diese Quellintervalle nach dem Lesestand. Ihre Originaldaten bleiben erhalten und werden bei einer späteren Übernahme erneut geprüft. Sie zählen noch nicht als abgeschlossene Schritte oder Trainings; es wird keine Dauer oder Schrittzahl daraus hochgerechnet.")
                deferred.take(shown).forEach { row ->
                    TextButton({ model.showHistory(row) }, Modifier.testTag("fitness_deferred_${row.externalId}")) {
                        Text("${if (row.kind == FitnessRecordKind.STEPS.name) "Schrittintervall" else "Training"} zurückgestellt · ${time(row.startAt)} bis ${time(row.endAt)}")
                    }
                }
                if (deferred.size > shown) OutlinedButton({ shown += 20 }) { Text("Weitere zurückgestellte Intervalle anzeigen") }
            }
            val noLongerVisible = cache?.records.orEmpty().filter {
                !it.visible && it.visibilityReason == FitnessRecordVisibility.NOT_VISIBLE_IN_WINDOW
            }
            if (noLongerVisible.isNotEmpty()) {
                Text("Im vollständig gelesenen Fenster nicht mehr sichtbar: ${noLongerVisible.size}",
                    Modifier.testTag("fitness_missing_records"))
                Text("Das kann eine Quelländerung oder Löschung sein. Die gespeicherte Historie bleibt erhalten; diese Einträge zählen nicht zum aktuellen Bestand.")
                noLongerVisible.take(shown).forEach { row ->
                    TextButton({ model.showHistory(row) }, Modifier.testTag("fitness_missing_${row.externalId}")) {
                        Text("Historie: ${row.title?.takeIf { it.isNotBlank() } ?: if (row.kind == FitnessRecordKind.STEPS.name) "Schrittintervall" else "Training"} · ${time(row.startAt)}")
                    }
                }
                if (noLongerVisible.size > shown) OutlinedButton({ shown += 20 }) { Text("Weitere nicht sichtbare Einträge anzeigen") }
            }
            state.history?.let { rows ->
                Text("Gespeicherte Änderungshistorie", style = MaterialTheme.typography.titleSmall)
                rows.forEach { row ->
                    val reason = when (row.visibilityReason) {
                        FitnessRecordVisibility.SOURCE_READ -> "aus Quelle gelesen"
                        FitnessRecordVisibility.DEFERRED_END_AFTER_CAPTURE -> "zurückgestellt: Quellintervall endet nach dem Lesestand"
                        FitnessRecordVisibility.NOT_VISIBLE_IN_WINDOW -> "im vollständigen Fenster nicht mehr sichtbar"
                        else -> "Sichtbarkeit unbekannt"
                    }
                    Text("Version ${row.revision}: $reason · ${time(row.startAt)} bis ${time(row.endAt)} · ${if (row.kind == "STEPS") "${row.steps} Schritte (Originalwert)" else row.title ?: "Training"}")
                }
                state.durationHistory.orEmpty().forEach { run ->
                    Text("Dauerprüfung ${run.workoutDurationAttempt} zur Quellversion ${run.workoutRecordRevision} · ${time(run.recordedAt)}: ${workoutDurationStatus(run.workoutDurationStatus)}")
                    WorkoutDurationEvidence(run)
                }
                TextButton({ model.closeHistory() }) { Text("Historie schließen") }
            }
        }
        if (cache?.lastSuccess != null || cache?.records?.isNotEmpty() == true) {
            C10TaskDetails("Lokale Gesundheitsdaten verwalten") {
                Text("Die lokale Gesundheitskopie einschließlich zusätzlich freigegebener Datentypen lässt sich löschen. Deine Ernährung, Vorräte, manuellen Messungen und Daten in Health Connect bleiben erhalten.")
                Row {
                    Checkbox(deleteApproved, { deleteApproved = it }, Modifier.testTag("fitness_delete_opt_in"))
                    Text("Lokale Health-Connect-Basis- und Zusatzkopie einschließlich Änderungshistorie löschen")
                }
                Button({ deleteApproved = false; model.purge(true) }, enabled = deleteApproved,
                    modifier = Modifier.testTag("fitness_delete")) { Text("Lokale Gesundheitskopie löschen") }
            }
        }
    }
}

/** A short read-only overview; original measurements and correction versions remain in the history. */
@Composable
private fun EGBodyOverview(onOpenBody: (() -> Unit)?, onOpenBodyHistory: (() -> Unit)?) {
    val model = rememberBodyMeasurementModel()
    val state by model.state.collectAsStateWithLifecycle()
    val history = state.history
    val imported by model.importedBodyFat.collectAsStateWithLifecycle(initialValue = null)
    C14Tile(Modifier.testTag("fitness_body_summary")) {
        C14Heading("Körpermessungen")
        when {
            state.readError -> {
                C14Small("Messdaten gerade nicht lesbar.")
                TextButton(model::retryHistory) { Text("Erneut laden") }
            }
            history == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            history.latest.isEmpty() -> C14Small(if (history.legacy.isEmpty()) "Noch keine eigenen Messungen erfasst." else "Frühere Werte sind im Messverlauf verfügbar.")
            else -> history.latest.take(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text(row.name ?: BodyMetric.valueOf(row.metric).label, style = MaterialTheme.typography.titleSmall)
                        C14Small(de.ernaehrung.demo.ui.c14.c14Date(row.localDate))
                    }
                    Text(row.rawValue?.let { "$it ${row.unit}" } ?: "Unbekannt", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        if (imported?.isFailure == true) C14Small("Importierte Körperfettwerte gerade nicht lesbar.")
        else if (imported?.getOrNull()?.isNotEmpty() == true) C14Small("Importierte Körperfettwerte findest du im Messverlauf.")
        onOpenBody?.let { C12PrimaryButton("+ Messung erfassen", it, Modifier.testTag("fitness_open_body"),
            enabled = history != null && !state.readError) }
        onOpenBodyHistory?.let { C14Action("Messverlauf", "Werte und Korrekturen", onClick = it) }
    }
}
