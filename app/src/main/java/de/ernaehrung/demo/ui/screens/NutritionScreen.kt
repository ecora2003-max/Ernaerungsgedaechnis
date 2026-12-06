package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import de.ernaehrung.demo.ui.c09.design.C12PrimaryButton
import de.ernaehrung.demo.ui.c09.design.EGFloatingSheet
import de.ernaehrung.demo.ui.c09.design.EGSheetFooter
import de.ernaehrung.demo.ui.c14.C14Tile
import de.ernaehrung.demo.ui.c14.C14Heading
import de.ernaehrung.demo.ui.c14.C14Small
import de.ernaehrung.demo.ui.c14.C14Action
import de.ernaehrung.demo.ui.c09.design.WorkspaceTextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.fitness.FitnessTimestampInput
import de.ernaehrung.demo.data.fitness.FitnessTimestampRules
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import kotlinx.coroutines.CancellationException
import java.math.BigDecimal
import java.math.RoundingMode
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.diary.*
import de.ernaehrung.demo.ui.c09.data.C10TaskDialog
import de.ernaehrung.demo.ui.c09.data.C10TaskDetails
import de.ernaehrung.demo.ui.c09.fitness.C09DateButton
import java.time.LocalDate
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

private val mealZone = ZoneId.of("Europe/Berlin")

internal fun mealOccurrence(date: String, time: String, offset: String?, now: Instant): Long? {
    require(time.isBlank() || time.matches(Regex("[0-9]{2}:[0-9]{2}"))) { "Verzehrzeit als HH:MM eingeben." }
    val input = FitnessTimestampInput(date, time.takeIf { it.isNotBlank() }, mealZone.id, offset)
    return FitnessTimestampRules.normalize(input, now).utc?.let { Instant.parse(it).toEpochMilli() }
}

@Composable
internal fun NutritionScreen(state: LocalDataState, blocked: Boolean, operationId: String, model: LocalDataViewModel,
    onOpenKitchen: (() -> Unit)? = null) {
    val requested by model.selectedDay.collectAsStateWithLifecycle()
    val daily by model.daily.collectAsStateWithLifecycle()
    var draftDate by rememberSaveable { mutableStateOf(requested) }
    val c09 = LocalC09Enabled.current
    Heading(if (c09) "Ernährungstagebuch" else "Deine lokale Ernährung", if (c09) "Deine gegessenen Mahlzeiten" else "Nur tatsächlich erfasster Verzehr zählt.")
    if (c09) {
        var period by rememberSaveable { mutableStateOf(C09DiaryPeriod.DAY) }
        val applied = runCatching { LocalDate.parse(requested) }.getOrNull()
        fun show(day: LocalDate) { draftDate = day.toString(); model.showDay(draftDate) }
        C09DiaryNavigation(applied ?: AppCalendar.today(), period, ::show) { period = it }
        if (applied != null && period != C09DiaryPeriod.DAY) {
            C09DiaryRange(period.dates(applied), onOpenKitchen) { day -> period = C09DiaryPeriod.DAY; show(LocalDate.parse(day)) }
            return
        }
    } else {
        Field("Tag JJJJ-MM-TT", draftDate, { draftDate = it }, modifier = Modifier.testTag("nutrition_day_input"))
        Action("Tag anzeigen", true) { model.showDay(draftDate) }
    }
    daily.error?.let { Hint(it) }
    val report = daily.report?.takeIf { daily.date == requested }
    if (report == null) {
        if (daily.error == null) CircularProgressIndicator()
    }
    if (!c09 && report != null) DiaryDaySummary(report, blocked, operationId, model, false)

    // Keep unconfirmed entry fields mounted while the new day's Room read is
    // pending. Approval belongs to the requested day and never to a saved form.
    if (c09) {
        val save by model.saveState.collectAsStateWithLifecycle()
        var mealOpen by rememberSaveable(operationId, requested) { mutableStateOf(false) }
        LaunchedEffect(save.succeeded) { if (save.succeeded) mealOpen = false }
        if (report != null) {
            DiaryDaySummary(report, blocked, operationId, model, true)
            C12PrimaryButton("+ Mahlzeit erfassen", { mealOpen = true }, Modifier.testTag("c10-diary-add-meal"), enabled = !blocked)
            onOpenKitchen?.let { C14Action("Vorbereitete Portionen", "Verzehr aus der Küche bestätigen", onClick = it) }
        }
        if (mealOpen) EGFloatingSheet("Mahlzeit erfassen", close = { mealOpen = false },
            modifier = Modifier.testTag("c10-diary-meal-dialog"), canClose = !save.busy) {
            save.message?.let { Hint(it) }
            LocalMealEditor(state, requested, blocked || report == null, operationId, model, useFold = false)
        }
    } else LocalMealEditor(state, requested, blocked || report == null, operationId, model)
    if (report != null) {
        if (!c09 || report.meals.isNotEmpty()) Section(if (c09) "Erfasste Mahlzeiten" else "Tatsächlich erfasst",
            if (c09) null else "Fehlerhafte Einträge stornieren und anschließend korrekt neu erfassen.")
        var reverseId by rememberSaveable { mutableStateOf<String?>(null) }
        report.meals.forEach { meal -> key(meal.event.id) {
            Panel(Modifier.testTag("meal_${meal.event.id}")) {
                Section(meal.event.meal, if (c09 || meal.event.productVersionId == null) meal.productName
                    else "${meal.productName} · Version ${meal.revision ?: "unbekannt"}")
                val quantity = meal.event.amount?.let { "${Amounts.format(it)} ${meal.unit?.label ?: "Einheit unbekannt"}" } ?: "Unbekannt"
                KV("Menge", quantity)
                val localTime = meal.event.occurredAt?.let { Instant.ofEpochMilli(it).atZone(mealZone) }
                if (c09) {
                    Text(Nutrient.entries.take(4).joinToString(" · ") { nutrient ->
                        "${nutrient.label}: ${nutrientText(nutrient, meal.nutrition[nutrient])}"
                    }, style = MaterialTheme.typography.bodyMedium)
                    Text(meal.event.source.label + " · " + (localTime?.toLocalTime()?.toString() ?: "Uhrzeit unbekannt"),
                        style = MaterialTheme.typography.labelMedium)
                }
                C10TaskDetails("Mahlzeitendetails & Korrektur") {
                    if (c09 && meal.event.productVersionId != null) KV("Artikelversion", meal.revision?.toString() ?: "Unbekannt")
                    KV("Verzehrzeit (Berlin)", localTime?.let { "${it.toLocalTime()} (UTC${it.offset.id})" } ?: "Unbekannt")
                    KV("Erfassungsquelle", meal.event.source.label)
                    KV("Erfassungsqualität", meal.event.quality.label)
                    meal.event.note?.takeIf { it.isNotBlank() }?.let { Text(it) }
                    NutrientLines(meal.nutrition, "meal_${meal.event.id}")
                    Action("Eintrag stornieren", true, "storno_meal_${meal.event.id}") { reverseId = meal.event.operationId }
                }
            }
        } }
        reverseId?.let { original ->
            var reason by rememberSaveable(original) { mutableStateOf("") }
            var date by rememberSaveable(original) { mutableStateOf(AppCalendar.today().toString()) }
            val close = { reverseId = null }
            val confirm = {
                val note = reason; val day = date; reverseId = null
                model.save(operationId) { reverse(operationId, ReversalInput(original, day, note), true) }
            }
            if (c09) EGFloatingSheet("Verzehr stornieren", close, Modifier.testTag("nutrition_storno_dialog"), footer = {
                C12PrimaryButton("Storno bestätigen", confirm, Modifier.testTag("confirm_meal_storno"), enabled = !blocked && reason.isNotBlank())
            }) {
                Text("Verzehr und zugehörige Entnahmen gemeinsam zurückbuchen. Die Historie bleibt erhalten.")
                C09DateButton(date, "Stornodatum · $date", "c10-diary-storno-date") { date = it }
                Field("Stornogrund", reason, { reason = it })
            } else AlertDialog(onDismissRequest = close, modifier = Modifier.testTag("nutrition_storno_dialog"),
                title = { Text("Verzehr stornieren") }, text = { Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * .5f).dp).verticalScroll(rememberScrollState())) {
                    Text("Verzehr aus der aktiven Bilanz entfernen und zugehörige Entnahmen gemeinsam zurückbuchen. Die Historie bleibt erhalten.")
                    Field("Stornodatum JJJJ-MM-TT", date, { date = it }); Field("Stornogrund", reason, { reason = it })
                } }, confirmButton = { WorkspaceTextButton(enabled = !blocked && reason.isNotBlank(), onClick = confirm,
                    modifier = Modifier.testTag("confirm_meal_storno")) { Text("Storno bestätigen") } },
                dismissButton = { WorkspaceTextButton(close) { Text("Abbrechen") } })
        }
    }
    if (c09 && report != null) {
        C10TaskDetails("Tagesstatus & persönliche Ziele") {
            Text("Nur bestätigter tatsächlicher Verzehr zählt. Pläne und vorbereitete Portionen sind keine erfassten Mahlzeiten.")
            PersonalNutritionGoalSummary(report)
            DayConfirmation(report, blocked, operationId, model)
        }
    }

}

@Composable
private fun DiaryDaySummary(report: DayNutrition, blocked: Boolean, operationId: String, model: LocalDataViewModel, c09: Boolean) {
    if (c09) {
        C14Tile(Modifier.testTag("nutrition_applied_day_${report.date}")) {
            C14Heading("Tagesübersicht")
            Text(dayStatusLabel(report.status), Modifier.testTag("day_status"), style = MaterialTheme.typography.labelMedium)
            Text(if (report.meals.size == 1) "1 Mahlzeit erfasst" else "${report.meals.size} Mahlzeiten erfasst", Modifier.testTag("active_meal_count"))
            if (report.meals.isEmpty()) C14Small("Nährwerte noch unbekannt.") else C10DiaryTotals(report.totals, "day")
            if (report.meals.isNotEmpty()) C10TaskDetails("Weitere Nährwerte & Datenqualität") {
                NutrientLines(report.totals, "day_extra", extra = true)
                QualityNotes(report.totals)
                val qualityCounts = report.meals.groupingBy { it.event.quality }.eachCount()
                val qualities = Quality.entries.mapNotNull { quality -> qualityCounts[quality]?.let { "${quality.label} ($it)" } }
                Text("Erfassungsqualität · ${qualities.joinToString(", ")}", Modifier.testTag("day_meal_quality"))
                Text("Mahlzeiten ohne Uhrzeit: ${report.meals.count { it.event.occurredAt == null }}", Modifier.testTag("day_meal_time"))
            }
        }
        return
    }
    Panel(Modifier.testTag("nutrition_applied_day_${report.date}"), color = Sage) {
        Section(if (c09) "Tagessumme" else report.date, if (c09) report.date else "Tageserfassung und Nährwertabdeckung sind getrennte Angaben.")
        Text(dayStatusLabel(report.status), Modifier.testTag("day_status"))
        val mealCount = if (report.meals.size == 1) "1 aktiver Verzehr" else "${report.meals.size} aktive Verzehre"
        Text(mealCount, Modifier.testTag("active_meal_count"))
        if (report.meals.isEmpty()) Text("Keine erfassten Werte; fehlende Angaben bleiben unbekannt.")
        else {
            if (c09) C10DiaryTotals(report.totals, "day")
            C10TaskDetails("Abdeckung & Erfassungsqualität") {
                val qualityCounts = report.meals.groupingBy { it.event.quality }.eachCount()
                val qualities = Quality.entries.mapNotNull { quality -> qualityCounts[quality]?.let { "${quality.label} ($it)" } }
                Text("Erfassungsqualität der Mahlzeiten · ${qualities.joinToString(", ")}", Modifier.testTag("day_meal_quality"))
                val untimed = report.meals.count { it.event.occurredAt == null }
                Text("Mahlzeiten ohne Uhrzeit: $untimed", Modifier.testTag("day_meal_time"))
            }
            if (!c09) NutrientLines(report.totals, "day")
        }
    }
    if (report.meals.isNotEmpty()) {
        Fold("Weitere Tagesnährwerte & Datenqualität") { NutrientLines(report.totals, "day_extra", extra = true); QualityNotes(report.totals) }
    }
    // Existing goal display is retained as a separate user-selected detail, not generated from the diary.
    C10TaskDetails("Gespeicherte persönliche Ziele") { PersonalNutritionGoalSummary(report) }
    DayConfirmation(report, blocked, operationId, model)
}

@Composable
private fun DayConfirmation(report: DayNutrition, blocked: Boolean, key: String, model: LocalDataViewModel) {
    var token by remember(key,report.date) { mutableStateOf<String?>(null) }
    var target by remember(key,report.date) { mutableStateOf(DayStatus.COMPLETE.name) }
    var date by remember(key,report.date) { mutableStateOf(report.date) }
    val complete = report.status == DayStatus.COMPLETE
    val begin = { token = report.snapshot; date = report.date; target = if (complete) DayStatus.OPEN.name else DayStatus.COMPLETE.name }
    val action = if (complete) "Tag wieder öffnen" else "Erfassung als vollständig bestätigen"
    if (LocalC09Enabled.current) C14Action(action, enabled = !blocked, onClick = begin)
    else SaveButton(action, blocked, begin)
    token?.let { snapshot ->
        var accepted by remember(snapshot) { mutableStateOf(false) }
        val title = if (target == DayStatus.COMPLETE.name) "Tageserfassung bestätigen" else "Tag wieder öffnen"
        val close = { token = null }
        val confirm = {
            val status = DayStatus.valueOf(target); val day = date; token = null
            model.save(key) { setDayStatus(key, day, status, snapshot, true) }
        }
        val body: @Composable () -> Unit = {
            Text("$date: Vollständig heißt, dass alle tatsächlichen Mahlzeiten erfasst sind. Unbekannte Mengen oder Nährwerte bleiben dennoch Datenlücken. Spätere Einträge heben die Bestätigung auf.")
            Check(if (target == DayStatus.COMPLETE.name) "Alle Mahlzeiten dieses Tages sind erfasst" else "Vollständigkeitsbestätigung zurücknehmen", accepted) { accepted = it }
        }
        if (LocalC09Enabled.current) EGFloatingSheet(title, close, modifier = Modifier.testTag("day_status_dialog"), footer = {
            C12PrimaryButton("Bestätigen", confirm, Modifier.testTag("confirm_day_status"), enabled = accepted && !blocked)
        }) { body() } else AlertDialog(onDismissRequest = close, modifier = Modifier.testTag("day_status_dialog"),
            title = { Text(title) },
            text = { Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * .5f).dp)
                .verticalScroll(rememberScrollState())) { body() } },
            confirmButton = { WorkspaceTextButton(confirm, modifier = Modifier.testTag("confirm_day_status"),
                enabled = accepted && !blocked) { Text("Bestätigen") } },
            dismissButton = { WorkspaceTextButton(close) { Text("Abbrechen") } })
    }
}

@Composable
private fun LocalMealEditor(state: LocalDataState, date: String, blocked: Boolean, key: String, model: LocalDataViewModel,
    useFold: Boolean = true) {
    var mode by rememberSaveable { mutableStateOf("Ohne Lagerbezug") }
    var versionId by rememberSaveable { mutableStateOf("") }
    var unidentified by rememberSaveable { mutableStateOf(false) }
    var reportedUnit by rememberSaveable { mutableStateOf<BaseUnit?>(null) }
    var batchId by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var time by rememberSaveable(key) { mutableStateOf("") }
    var quality by rememberSaveable(key) { mutableStateOf(Quality.UNKNOWN) }
    // Saved values must belong to the same operation and Berlin wall time
    // even when a stopped Activity is recreated with a different selected day.
    var offsetChoice by rememberSaveable(key, date, time) { mutableStateOf<ArrayList<String>?>(null) }
    val offset = offsetChoice?.takeIf { it.size == 4 && it[0] == key && it[1] == date && it[2] == time }?.last()
    var confirmed by remember(key,date) { mutableStateOf(false) }
    val content: @Composable () -> Unit = {
        WrappingChoices(listOf("Ohne Lagerbezug", "Aus Charge", "Bestand nach FEFO"), mode, "meal_source_") {
            if (unidentified && it != mode) {
                unidentified = false
                amount = ""
                reportedUnit = null
            }
            mode = it; confirmed = false
        }
        if (mode == "Ohne Lagerbezug") {
            Check("Artikel unbekannt · ohne Zuordnung", unidentified) {
                if (unidentified != it) {
                    unidentified = it
                    amount = ""
                    reportedUnit = null
                    confirmed = false
                }
            }
        }
        Text("Datum: $date. Einen anderen Tag oben auswählen.")
        val batch = state.batches.find { it.batch.id == batchId }
        val version = if (mode == "Aus Charge") state.versions.find { it.id == batch?.batch?.versionId } else state.versions.find { it.id == versionId }
        if (mode == "Aus Charge") {
            IdPicker("Verzehrcharge", state.batches.filter { !it.originReversed && it.stockAmount > 0 }.map {
                it.batch.id to "${it.productName} · ${it.locationName} · ${Amounts.format(it.stockAmount)} ${it.unit.label} · ${it.batch.id.take(8)}"
            }, batchId) { batchId = it; confirmed = false }
            Text("Freigabe, Verbrauchsdatum und ausreichender Bestand werden vor der Entnahme geprüft.")
        } else if (unidentified) {
            Text("Beschreibung genügt. Ohne Artikelzuordnung bleiben die Nährwerte unbekannt.")
        } else {
            IdPicker("Verzehr-Artikelversion", state.versions.map { it.id to "${it.name} · v${it.revision} · ${it.baseUnit.label} · ${it.id.take(8)}" }, versionId) { versionId = it; confirmed = false }
            Text(if (mode == "Bestand nach FEFO")
                "Die tatsächlich gegessene Menge wird auf passende freigegebene Chargen verteilt. Den Vorschlag vor der Buchung prüfen."
                else "Zum Beispiel unterwegs gegessen: keine fiktive Lagerentnahme. Ohne bekannte Menge das Mengenfeld leer lassen.")
        }
        Field("Mahlzeit / Beschreibung", name, { name = it; confirmed = false })
        if (unidentified) {
            Field("Gegessene Menge · optional", amount, {
                amount = it
                if (it.isBlank()) reportedUnit = null
                confirmed = false
            })
            if (amount.isNotBlank()) {
                Text("Einheit der gegessenen Menge")
                WrappingChoices(BaseUnit.entries.map { it.label }, reportedUnit?.label.orEmpty(), "meal_reported_unit_") { label ->
                    reportedUnit = BaseUnit.entries.single { it.label == label }
                    confirmed = false
                }
            }
        } else Field("Gegessene Menge in ${version?.baseUnit?.label ?: "Basiseinheit"}", amount, { amount = it; confirmed = false })
        Field("Verzehrnotiz · optional", note, { note = it; confirmed = false })
        Fold("Verzehrzeit und Erfassungsqualität") {
            Field("Verzehrzeit (Berlin) HH:MM · optional", time, { time = it; confirmed = false },
                modifier = Modifier.testTag("meal_time_input"))
            val offsets = remember(date, time) {
                runCatching { mealZone.rules.getValidOffsets(LocalDateTime.parse("${date}T$time")) }.getOrDefault(emptyList())
            }
            if (offsets.size > 1) {
                Text("Diese Uhrzeit kommt zweimal vor. Welcher UTC-Versatz gilt?")
                WrappingChoices(offsets.map { it.id }, offset.orEmpty(), "meal_offset_") {
                    offsetChoice = arrayListOf(key, date, time, it)
                    confirmed = false
                }
            }
            Text("Qualität der Verzehrangabe")
            WrappingChoices(Quality.entries.map { it.label }, quality.label, "meal_quality_") { label ->
                quality = Quality.entries.first { it.label == label }
                confirmed = false
            }
        }
        val asOf = AppCalendar.today().toString()
        val timedFefo = mode == "Bestand nach FEFO" && time.isNotBlank()
        var refresh by remember { mutableIntStateOf(0) }
        val preview = if (timedFefo) {
            key(key, model, versionId, amount, date, time, offset, asOf, refresh,
                state.versions, state.batches, state.locations, state.movements, state.operations) {
                timedMealPreview(model, versionId, amount, date, time, offset)
            }
        } else if (mode == "Bestand nach FEFO") remember(state.versions, state.batches, state.locations, versionId, amount, date, asOf) {
            MealStockPreviews.build(state.versions, state.batches, state.locations, versionId,
                amount.takeIf(String::isNotBlank)?.let { runCatching { Amounts.parse(it) }.getOrNull() }, date, asOf)
        } else null
        preview?.let { proposal ->
            Panel {
                Section("Vorgeschlagene Chargenentnahmen", if (timedFefo)
                    "Chargenstand zur Verzehrzeit · frühestes Haltbarkeitsdatum zuerst · noch keine Buchung"
                    else "Frühestes Haltbarkeitsdatum zuerst · noch keine Buchung")
                proposal.issue?.let { Text(it) }
                proposal.allocations.forEach { allocation ->
                    val rows = if (timedFefo) proposal.reviewedBatches else state.batches
                    val row = rows.single { it.batch.id == allocation.batchId }
                    Text("${Amounts.format(allocation.amount)} ${row.unit.label} · ${row.locationName} · ${row.batch.id}",
                        Modifier.testTag("meal_fefo_${allocation.batchId}"))
                    Text("Verbrauchsdatum: ${row.batch.useBy ?: "unbekannt"} · MHD: ${row.batch.bestBefore ?: "unbekannt"}")
                }
                proposal.missing?.let { missing ->
                    Text("Nicht gedeckt: ${Amounts.format(missing)} ${version?.baseUnit?.label.orEmpty()}",
                        Modifier.testTag("meal_fefo_missing"))
                }
                proposal.excluded.forEach { excluded -> Text("${excluded.batchId}: ${excluded.reason.label}") }
                if (timedFefo) {
                    proposal.timeLimits.forEach { limit ->
                        Text("${limit.batchId}: ${limit.reason}. Für diese Buchung verwendbar: ${Amounts.format(limit.available)} ${version?.baseUnit?.label.orEmpty()}",
                            Modifier.testTag("meal_fefo_limit_${limit.batchId}"))
                    }
                    Action("Chargen zur Verzehrzeit erneut prüfen", true) { refresh++ }
                }
                Text("Alle angezeigten Entnahmen werden erst nach Bestätigung gemeinsam geprüft und gebucht. Änderungen am Vorschlag erfordern eine neue Bestätigung.")
            }
        }
        // This approval is deliberately live-only: any proposal/form change or
        // Activity recreation requires a fresh gesture, even if stock later
        // returns to a previously displayed combination.
        var stockApproved by remember(key, preview?.digest, mode, version?.id, amount, date, name, note, time, offset, quality, refresh) { mutableStateOf(false) }
        val gestureMatches = if (preview == null) confirmed else preview.complete && stockApproved
        if (preview == null || preview.complete) Check("Tatsächlich gegessen · lokal speichern", gestureMatches) {
            if (preview == null) confirmed = it else stockApproved = it
        }
        val missingSelection = if (unidentified) amount.isNotBlank() && reportedUnit == null else version == null
        val book: () -> Unit = {
            val selected = version; val selectedBatch = batch; val modeValue = mode; val quantity = amount
            val title = name; val notes = note.takeIf { it.isNotBlank() }; val accept = gestureMatches
            val selectedPreview = preview
            val eventTime = time
            val eventOffset = offset
            val eventQuality = quality
            val withoutArticle = unidentified
            val unit = reportedUnit
            if (timedFefo) stockApproved = false
            model.save(key) {
                val parsed = quantity.takeIf { it.isNotBlank() }?.let(Amounts::parse)
                val occurredAt = mealOccurrence(date, eventTime, eventOffset, Instant.now())
                if (withoutArticle) {
                    require(modeValue == "Ohne Lagerbezug") { "Ohne Artikelzuordnung ist keine Lagerentnahme möglich." }
                    return@save recordUnidentifiedMeal(key, ReportedMealInput(date, title, parsed, unit, occurredAt, eventQuality, notes), accept)
                }
                requireNotNull(selected) { "Artikelversion wählen." }
                val allocations = when (modeValue) {
                    "Aus Charge" -> listOf(Allocation(requireNotNull(selectedBatch) { "Charge wählen." }.batch.id,
                        requireNotNull(parsed) { "Für Lagerentnahmen ist eine genaue Menge erforderlich." }))
                    "Bestand nach FEFO" -> {
                        require(selectedPreview?.complete == true) { "Bestandsvorschlag ist unvollständig. Menge oder Chargen prüfen." }
                        selectedPreview.allocations.map { Allocation(it.batchId, it.amount) }
                    }
                    else -> emptyList()
                }
                val input = ConsumptionInput(selected.id, date, title, parsed, allocations,
                    occurredAt = occurredAt, quality = eventQuality, note = notes)
                if (timedFefo) consumeReviewedTimedMeal(key, input, requireNotNull(selectedPreview?.digest), accept)
                else consume(key, input, accept)
            }
        }
        val canBook = !blocked && !missingSelection && (preview == null || preview.complete)
        if (LocalC09Enabled.current && !useFold) EGSheetFooter {
            C12PrimaryButton("Verzehr speichern", book, Modifier.testTag("Verzehr lokal buchen"),
                enabled = canBook && gestureMatches)
        } else SaveButton("Verzehr lokal buchen", !canBook, book)
    }
    if (useFold) Fold("Tatsächlichen Verzehr erfassen") { content() }
    else content()

}

@Composable
private fun timedMealPreview(model: LocalDataViewModel, versionId: String, amount: String, date: String,
    time: String, offset: String?): MealStockPreview {
    val preview by produceState(MealStockPreview(issue = "Chargen zur Verzehrzeit werden geprüft.")) {
        value = try {
            require(versionId.isNotBlank()) { "Für den Bestandsvorschlag eine Artikelversion auswählen." }
            require(amount.isNotBlank()) { "Für eine Lagerentnahme die tatsächlich gegessene Menge eingeben." }
            val occurredAt = requireNotNull(mealOccurrence(date, time, offset, Instant.now()))
            model.previewTimedMealStock(versionId, Amounts.parse(amount), date, occurredAt)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            MealStockPreview(issue = error.message ?: "Chargen zur Verzehrzeit konnten nicht geprüft werden.")
        }
    }
    return preview
}

@Composable
internal fun NutrientLines(result: NutritionResult, prefix: String, extra: Boolean = false) {
    val nutrients = if (extra) Nutrient.entries.drop(5) else Nutrient.entries.take(5)
    nutrients.forEach { nutrient ->
        val value = result[nutrient]
        Column(Modifier.testTag("${prefix}_${nutrient.name}").semantics(mergeDescendants = true) {}) {
            KV(nutrient.label, nutrientText(nutrient, value))
        }
    }
}
@Composable
internal fun QualityNotes(result: NutritionResult) {
    result.values.values.flatMap { it.gaps }.toSet().forEach { Text(gapLabel(it)) }
    if (result.values.values.any { it.qualities.any { q -> q != Quality.CONFIRMED } }) Text("Berechnung enthält noch nicht vollständig quellenbestätigte Angaben.")
    Text("Werte werden für die Anzeige gerundet. Eine Teilsumme beschreibt nur bekannte Beiträge, keinen vollständig erfassten Nährstoff.")
}
internal fun nutrientText(nutrient: Nutrient, value: NutrientResult): String {
    val known = value.knownAmount ?: return "Unbekannt"
    val places = when (nutrient) { Nutrient.ENERGY -> 1; Nutrient.SALT, Nutrient.IODINE, Nutrient.B12, Nutrient.VITAMIN_D -> 3; else -> 2 }
    val rounded = known.setScale(places, RoundingMode.HALF_UP).stripTrailingZeros()
    val text = if (known.signum() > 0 && rounded.signum() == 0) "< ${BigDecimal.ONE.movePointLeft(places).toPlainString()}" else rounded.toPlainString()
    return (if (value.missingCount > 0) "Teilsumme: " else "") + text.replace('.', ',') + " ${nutrient.unit}"
}
private fun dayStatusLabel(status: DayStatus) = when (status) {
    DayStatus.OPEN -> "Erfassung offen"; DayStatus.PARTIAL -> "Erfassung teilweise"; DayStatus.COMPLETE -> "Erfassung vollständig bestätigt"
}
private fun gapLabel(gap: NutritionGap) = when (gap) {
    NutritionGap.UNIDENTIFIED_FOOD -> "Für mindestens eine Mahlzeit ist kein Artikel zugeordnet."
    NutritionGap.UNKNOWN_AMOUNT -> "Mindestens eine Menge ist ungeklärt."
    NutritionGap.MISSING_VALUE -> "Mindestens ein Nährwert fehlt."
    NutritionGap.MISSING_VERSION -> "Eine benötigte Artikelversion fehlt."
    NutritionGap.UNIT_MISMATCH -> "Eine Einheit passt nicht zur gespeicherten Mengenbasis."
    NutritionGap.INVALID_PRODUCTION -> "Eine Herstellung ist nicht eindeutig auswertbar."
    NutritionGap.REVERSED_PRODUCTION -> "Eine zugrunde liegende Herstellung wurde storniert."
    NutritionGap.CYCLE -> "Widersprüchliche Herstellungsbezüge verhindern eine vollständige Berechnung."
}
