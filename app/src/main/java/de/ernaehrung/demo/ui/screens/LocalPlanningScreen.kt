package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import de.ernaehrung.demo.ui.c09.design.WorkspaceTextButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.design.GlassAlertDialog
import de.ernaehrung.demo.ui.c09.planning.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable
internal fun LocalPlanningScreen(state: LocalDataState, blocked: Boolean, operationId: String, model: LocalDataViewModel,
    onOpenStorageCapacity: ((String?) -> Unit)? = null, onFindMeal: ((C09MealContext) -> Unit)? = null,
    onOpenShopping: ((String,String) -> Unit)? = null) {
    // The history may be opened after a save/reset. Deferred content must read the current guard/key.
    val currentBlocked = rememberUpdatedState(blocked)
    val currentOperation = rememberUpdatedState(operationId)
    val ui by model.planning.collectAsStateWithLifecycle()
    val shoppingError by model.shoppingNavigationError.collectAsStateWithLifecycle()
    val applied = remember(model) { model.appliedPlanningRange() }
    var starts by rememberSaveable { mutableStateOf(applied.first) }
    var horizon by rememberSaveable { mutableStateOf(PlanningHorizons.labelForRange(applied.first, applied.second).orEmpty()) }
    val c09 = LocalC09Enabled.current
    val handoff by model.recipePlanHandoffState.collectAsStateWithLifecycle()
    val incoming = handoff.request
    LaunchedEffect(incoming?.requestId) {
        incoming?.date?.let { day ->
            starts = day
            horizon = PlanningHorizons.labelForRange(day, day).orEmpty()
        }
    }
    var weekRequest by rememberSaveable { mutableStateOf(false) }
    var selectedMealId by rememberSaveable { mutableStateOf<String?>(null) }
    // Room emits a loading state when its range is re-subscribed. A consumed
    // finder handoff has to survive that gap without resetting the form.
    val editState = key(operationId) { rememberSaveableStateHolder() }
    Heading(if (c09) "Mahlzeitenplan" else "Planung & Bedarf",
        if (c09) null else "Gemeinsame Einträge für einen Tag, eine Woche und vier bis acht Wochen")
    val rangeEditor: @Composable () -> Unit = {
        Field("Ansicht ab JJJJ-MM-TT", starts, { starts = it }, modifier = Modifier.testTag("planning_start_input"))
        WrappingChoices(PlanningHorizons.labels, horizon, "plan_horizon_") { horizon = it }
        val days = PlanningHorizons.daysByLabel[horizon]
        if (days != null) Action("Planungszeitraum anzeigen", true) { model.showPlanning(starts, days) }
        else Text("Zeitraum auswählen.")
    }
    if (!c09) {
        Hint("Planen verändert keinen Bestand und zählt nicht zur Ernährung. Alle aktiven Pläne teilen sich rechnerisch denselben Vorrat. Neue Versionen ersetzen nur die bisherige Planung.", Sage)
        rangeEditor()
    }
    ui.error?.let { Hint(it) }
    val report = ui.report?.takeIf { !c09 || model.appliedPlanningRange() == (it.startsOn to it.endsOn) }
    if (report == null) {
        if (ui.error == null) CircularProgressIndicator()
        return
    }
    if (c09) C09PlanOverview(report, state, onRange = { day, count ->
        starts = day.toString()
        horizon = PlanningHorizons.labelForRange(starts, day.plusDays(count - 1).toString()).orEmpty()
        model.showPlanning(starts, count)
    }, onFindMeal = onFindMeal, onWeekDraft = { weekRequest = true },
        onMealSelected = { selectedMealId = it })
    if (c09 && weekRequest) C10WeekDialog(report, state, model, blocked) { weekRequest = false }
    if (c09) selectedMealId?.let { id ->
        C10PlanMealDetails(id, report, state, model, blocked) { selectedMealId = null }
    }
    if (c09) Panel {
        Section("Einkauf aus deinem Plan")
        Text(if (report.shopping.isEmpty()) "Keine bekannte Fehlmenge in diesem Zeitraum"
            else "${report.shopping.size} Lebensmittel mit offenem Bedarf")
        if (report.hasUnknownRequirements) Text("Weitere Mengen prüfen. Die Liste ist noch nicht vollständig.")
        if (onOpenShopping != null) WorkspaceOutlinedButton({ onOpenShopping(report.startsOn,report.endsOn) },
            Modifier.fillMaxWidth().testTag("plan_open_shopping")) { Text("Einkauf ansehen") }
    } else {
        Text("${report.startsOn} bis ${report.endsOn} · Bestandsstand ${report.asOf}",Modifier.testTag("planning_applied_scope"))
        if (onOpenShopping != null) WorkspaceOutlinedButton({ onOpenShopping(report.startsOn,report.endsOn) },
            Modifier.testTag("plan_open_shopping")) { Text("Einkauf für ${report.startsOn} bis ${report.endsOn} öffnen") }
    }
    if (c09) Text("${report.startsOn} bis ${report.endsOn}", Modifier.testTag("planning_applied_scope"),
        style = MaterialTheme.typography.labelSmall)
    shoppingError?.let { Hint(it) }
    val currentReport = rememberUpdatedState(report)
    val advanced: @Composable () -> Unit = {
        if (c09) Fold("Weitere Zeiträume") { rangeEditor() }
        PlanNutritionPreview(report.startsOn, report.endsOn)
        PlanStorageCapacityPreview(model,onOpenStorageCapacity)
        Hint("Berechnet wird der noch offene Bedarf. Bereits gebuchten Verzehr oder Herstellung ausdrücklich dem Plan zuordnen. Das bucht nichts erneut. Vergangene offene Termine werden nicht mit heutigem Bestand rückgerechnet.")
        androidx.compose.runtime.key(operationId) {
            if (c09) editState.SaveableStateProvider("plan-editor") {
                PlanEditor(state, report, blocked, operationId, model)
            } else PlanEditor(state, report, blocked, operationId, model)
            PlanExecutionEditor(state, currentReport, currentBlocked, currentOperation, model)
        }
        if (report.hasUnknownRequirements) Hint("Teilergebnis: Ungeklärte Mengen oder Bezüge in aktiven Plänen können weiteren Bedarf verursachen. Bekannte Fehlmengen sind keine vollständige Einkaufsliste.")
        Section("Fehlmengen im angezeigten Zeitraum", "Noch keine Packungs-, Preis- oder Budgetvorschläge")
        if (report.shopping.isEmpty()) Text("Keine bekannte Produktfehlmenge. Offene Daten und geplante Portionen gesondert prüfen.")
        report.shopping.forEach { need -> Panel {
            Text(need.name, style = MaterialTheme.typography.titleMedium)
            Text(if (need.unknownRequirements > 0) "Bekannte Fehlmenge: ${Amounts.format(need.knownMissing)} ${need.unit.label} · ${need.unknownRequirements} Mengen ungeklärt"
                else "Fehlmenge: ${Amounts.format(need.knownMissing)} ${need.unit.label}", Modifier.testTag("shopping_${need.versionId}"))
            Text("Artikelversion ${need.versionId.take(8)} · Keine automatische Umrechnung oder Einkaufsbuchung.")
        } }
        Section("Geplante Vorgänge")
        if (report.entries.isEmpty()) Text("Keine aktiven zukünftigen Einträge in diesem Ausschnitt.")
        report.entries.forEach { result -> Panel {
            Section(result.entry.label ?: result.name, "${result.entry.date} · ${planKindLabel(result.entry.kind)}")
            Text("Geplant: ${result.entry.amount?.let(Amounts::format) ?: "Unbekannt"} ${result.entry.unit.label}")
            result.execution?.let { execution ->
                Text("Bestätigt ausgeführt: ${Amounts.format(execution.knownExecuted)} ${result.entry.unit.label}${if (execution.hasUnknownExecuted) " + ungeklärte Beiträge" else ""}", Modifier.testTag("executed_${result.entry.id}"))
                Text("Noch offen: ${execution.remainingAmount?.let(Amounts::format) ?: "Ungeklärt"} ${result.entry.unit.label}", Modifier.testTag("remaining_${result.entry.id}"))
            }
            if (result.entry.preparationEntryId != null) {
                KV("Aus tatsächlich vorhandenen Portionen", "${Amounts.format(result.actualPortionsCovered)} Portion")
                KV("Aus verknüpftem Kochplan", result.projectedPortions?.let { "${Amounts.format(it)} geplante Portionen" } ?: "Ungeklärt")
                KV("Zusätzlich fehlende Portionen", result.missingPortions?.let(Amounts::format) ?: "Ungeklärt")
                if (c09) result.portionAllocations.forEach { allocation ->
                    Text("Charge ${allocation.batchId} · ${Amounts.format(allocation.amount)} Portion",
                        Modifier.testTag("c09-plan-fefo-${result.entry.id}-${allocation.batchId}"))
                }
                result.excludedPortions.forEach { Text("Nicht angerechnet: ${Amounts.format(it.amount)} Portion · ${it.reason.label}") }
            }
            result.demands.forEach { line ->
                Text(line.name, style = MaterialTheme.typography.titleSmall)
                KV("Bedarf", line.required?.let { "${Amounts.format(it)} ${line.unit.label}" } ?: "Menge ungeklärt")
                KV("Aus vorhandenem Vorrat zugeordnet", "${Amounts.format(line.covered)} ${line.unit.label}")
                Text("Fehlmenge: ${line.missing?.let { "${Amounts.format(it)} ${line.unit.label}" } ?: "Ungeklärt"}", Modifier.testTag("demand_${result.entry.id}_${line.versionId}"))
                if (c09) line.allocations.forEach { allocation ->
                    Text("Charge ${allocation.batchId} · ${Amounts.format(allocation.amount)} ${line.unit.label}",
                        Modifier.testTag("c09-plan-fefo-${result.entry.id}-${allocation.batchId}"))
                }
                line.excluded.groupBy { it.reason }.forEach { (reason, stocks) ->
                    Text("Nicht angerechnet: ${Amounts.format(stocks.sumOf { it.amount })} ${line.unit.label} · ${reason.label}", style = MaterialTheme.typography.bodySmall)
                }
                line.issues.forEach { Text(it.label, color = MaterialTheme.colorScheme.error) }
            }
            result.issues.forEach { Text(it.label, color = if (it == PlanningIssue.PLANNED_ONLY || it == PlanningIssue.STORAGE_UNCHECKED) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error) }
        } }
        Hint("Zuordnungen sind Rechenvorschläge, keine physischen Reservierungen oder Sicherheitsfreigaben. Ein überschrittenes MHD verlangt Prüfung und bedeutet nicht automatisch ungenießbar. Vor tatsächlicher Herstellung oder Verzehr erneut prüfen.", Sage)
        Fold("Planversionen und Verwerfen") {
            report.plans.forEach { record ->
                androidx.compose.runtime.key(record.version.id) {
                    PlanHistory(record, report.versions, currentBlocked, currentOperation, model)
                }
            }
        }
    }
    if (c09) Fold("Planung im Detail · Bedarf, Versionen und Ist-Zuordnungen", openRequest = incoming?.requestId) { advanced() }
    else advanced()
}

@Composable
private fun PlanHistory(record: PlanRecord, versions: List<PlanEntity>, blocked: State<Boolean>, operationId: State<String>, model: LocalDataViewModel) {
    var reason by rememberSaveable { mutableStateOf("") }
    Panel {
        Section(record.version.title ?: "Übernommener Plan", "Version ${record.version.revision} · ${record.version.status}")
        Text("${record.version.startsOn} bis ${record.version.endsOn} · ${record.entries.size} Einträge")
        versions.filter { it.seriesId == record.version.seriesId }.sortedByDescending { it.revision }.forEach {
            Text("v${it.revision} · ${it.status} · ${it.changeReason ?: "Änderungsgrund nicht überliefert"}")
        }
        if (record.version.status != EntryStatus.CANCELLED) {
            Field("Verwerfungsgrund ${record.version.title ?: record.version.id.take(8)}", reason, { reason = it })
            SaveButton("Plan verwerfen ${record.version.id.take(8)}", blocked.value || reason.isBlank()) {
                val version = record.version.id; val note = reason; val key = operationId.value
                model.save(key) { cancelPlan(key, version, note) }
            }
        }
    }
}

private fun planKindLabel(kind: PlanKind) = when (kind) {
    PlanKind.DIRECT_CONSUMPTION -> "Direkter Produktverzehr"
    PlanKind.PREPARATION -> "Zubereitung"
    PlanKind.PREPARED_PORTION -> "Fertigportionen verzehren"
}

@Composable
private fun PlanEditor(state: LocalDataState, report: PlanningReport, blocked: Boolean, operationId: String, model: LocalDataViewModel) {
    val c09 = LocalC09Enabled.current
    var previousId by if (c09) rememberSaveable { mutableStateOf("") } else remember { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var start by rememberSaveable { mutableStateOf(AppCalendar.today().toString()) }
    var end by rememberSaveable { mutableStateOf(AppCalendar.today().plusDays(6).toString()) }
    var reason by rememberSaveable { mutableStateOf("") }
    var draft by if (c09) rememberSaveable(stateSaver = c09PlanDraftSaver) { mutableStateOf(emptyList<PlanEntryInput>()) }
        else remember { mutableStateOf(emptyList<PlanEntryInput>()) }
    var editedAmounts by if (c09) rememberSaveable { mutableStateOf<Map<String, String>>(emptyMap()) }
        else remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var date by rememberSaveable { mutableStateOf(AppCalendar.today().toString()) }
    var amount by rememberSaveable { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(PlanKind.DIRECT_CONSUMPTION.name) }
    var reference by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf("Vorhandener Artikel") }
    var error by remember { mutableStateOf<String?>(null) }
    var carry by rememberSaveable { mutableStateOf(false) }
    val handoff by model.recipePlanHandoffState.collectAsStateWithLifecycle()
    // Accept a new navigation request even when this destination is retained.
    // The form's saved id keeps the disclosure open after the one-shot is consumed.
    val prefill = handoff.request
    var mealIntent by rememberSaveable { mutableStateOf(false) }
    var acceptedRequestId by rememberSaveable(operationId) { mutableStateOf<String?>(null) }
    LaunchedEffect(prefill?.requestId) {
        if (prefill != null && acceptedRequestId != prefill.requestId) {
            acceptedRequestId = prefill.requestId
            previousId = ""; draft = emptyList(); editedAmounts = emptyMap(); carry = false; reason = ""
            title = prefill.name; amount = ""; label = ""; reference = ""
            prefill.date?.let { day ->
                date = day; start = day; end = day
                reason = "Mahlzeit eingeplant"
                mealIntent = true
            }
            amount = prefill.portions?.let(Amounts::format).orEmpty()
            val prepared = prefill.preparedProductVersionId
            kind = if (prepared == null) PlanKind.PREPARATION.name else PlanKind.PREPARED_PORTION.name
            source = "Vorhandener Artikel"
            error = if (prepared != null) {
                if (state.versions.any { it.id == prepared && it.baseUnit == BaseUnit.PORTION }) {
                    reference = prepared; null
                } else "Übergebene Portionenversion fehlt. Aktuelle Fassung bewusst auswählen."
            } else if (state.recipes.any { it.id == prefill.recipeVersionId }) {
                reference = prefill.recipeVersionId; null
            } else "Übergebene Rezeptfassung inzwischen geändert. Aktuelle Fassung bewusst auswählen."
            model.consumeRecipePlanDraft(prefill.requestId)
        }
    }
    Fold("Plan anlegen oder überarbeiten", openRequest = acceptedRequestId) {
        if (acceptedRequestId != null) Text(if (mealIntent)
            "Datum und Portionen übernommen. Beim Speichern wird die Mahlzeit als Plan erfasst. Herstellung, Lagerentnahme und Verzehr bleiben eigene Vorgänge."
            else "Rezeptauswahl übernommen. Noch kein Plan gespeichert. Geplanten Termin und Portionen selbst eingeben; dies bucht weder Zutaten noch Herstellung oder Verzehr.",
            Modifier.testTag("recipe_plan_prefill_notice"))
        IdPicker("Plan bearbeiten", listOf("" to "Neuer Plan") + report.plans.map {
            it.version.id to "${it.version.title ?: "Übernommener Plan"} · v${it.version.revision} · ${it.version.status}"
        }, previousId) { id ->
            val record = report.plans.find { it.version.id == id }
            mealIntent = false; acceptedRequestId = null
            previousId = id; title = record?.version?.title.orEmpty()
            start = record?.version?.startsOn ?: AppCalendar.today().toString()
            end = record?.version?.endsOn ?: AppCalendar.today().plusDays(6).toString()
            reason = ""; draft = record?.entries?.map(PlanEntryInput::from).orEmpty(); error = null; carry = false; editedAmounts = emptyMap()
        }
        Field("Plantitel", title, { title = it },modifier = Modifier.testTag("plan_title_input"))
        Field("Planbeginn JJJJ-MM-TT", start, { start = it })
        Field("Planende JJJJ-MM-TT", end, { end = it })
        Text("Ein Zeitraum bis 56 Tage. Die Ansichten teilen diese Einträge, ohne zusätzliche Wochen- oder Monatsmengen.")
        draft.forEachIndexed { index, entry ->
            val name = entry.label ?: state.versions.find { it.id == entry.productVersionId }?.name ?:
                state.recipes.find { it.id == entry.recipeVersionId }?.name ?: "Verknüpfte Portionen"
            val shownAmount = if (editedAmounts.containsKey(entry.key)) editedAmounts.getValue(entry.key).ifBlank { "Menge unbekannt" }
                else entry.amount?.let(Amounts::format) ?: "Menge unbekannt"
            Text("${index + 1}. ${entry.date} · $name · $shownAmount ${entry.unit.label}")
            Field("Termin Planposition ${index + 1}", entry.date, { value -> draft = draft.toMutableList().apply { this[index] = entry.copy(date = value) }; carry = false })
            Field("Menge Planposition ${index + 1} · ${entry.unit.label}", editedAmounts[entry.key] ?: entry.amount?.let(Amounts::format).orEmpty(), { value ->
                editedAmounts = editedAmounts + (entry.key to value); carry = false
            })
            SaveButton("Planeintrag ${index + 1} entfernen", blocked) {
                draft = draft.filter { it.key != entry.key && it.preparationKey != entry.key }
            }
        }
        Section("Eintrag zum Entwurf hinzufügen")
        Field("Geplanter Termin JJJJ-MM-TT", date, { day ->
            if (mealIntent && start == date && end == date) { start = day; end = day }
            date = day
        },modifier = Modifier.testTag("plan_entry_date_input"))
        Field("Bezeichnung im Plan · optional", label, { label = it })
        IdPicker("Art des Planeintrags", PlanKind.entries.map { it.name to planKindLabel(it) }, kind) { value ->
            mealIntent = false; kind = value; reference = ""
        }
        val entryKind = PlanKind.valueOf(kind)
        if (entryKind == PlanKind.PREPARED_PORTION) WrappingChoices(listOf("Vorhandener Artikel", "Geplante Zubereitung"), source, "plan_source_") {
            mealIntent = false; source = it; reference = ""
        }
        val fromPreparation = entryKind == PlanKind.PREPARED_PORTION && source == "Geplante Zubereitung"
        val options = when {
            entryKind == PlanKind.PREPARATION -> state.recipes.map { it.id to "${it.name} · v${it.revision}" }
            fromPreparation -> draft.filter { it.kind == PlanKind.PREPARATION }.map { it.key to "${it.label ?: state.recipes.find { recipe -> recipe.id == it.recipeVersionId }?.name ?: "Zubereitung"} · ${it.date}" }
            else -> state.versions.filter { entryKind != PlanKind.PREPARED_PORTION || it.baseUnit == BaseUnit.PORTION }.map {
                it.id to "${it.name} · v${it.revision} · ${it.baseUnit.label} · ${it.id.take(8)}"
            }
        }
        IdPicker("Planbezug", options, reference) { reference = it }
        val unit = if (entryKind == PlanKind.PREPARATION || fromPreparation) BaseUnit.PORTION else state.versions.find { it.id == reference }?.baseUnit
        Field("Geplante Menge · ${unit?.label ?: "Basiseinheit"} · leer bei unbekannt", amount, { amount = it },modifier = Modifier.testTag("plan_entry_amount_input"))
        fun contextualEntries(): List<PlanEntryInput> = c09MealEntries(date, Amounts.parse(amount),
            label.ifBlank { state.recipes.find { it.id == reference }?.name ?: state.versions.find { it.id == reference }?.name ?: title },
            recipeId = reference.takeIf { entryKind == PlanKind.PREPARATION },
            preparedProductVersionId = reference.takeIf { entryKind == PlanKind.PREPARED_PORTION },
            draftKey = requireNotNull(acceptedRequestId))
        if (mealIntent) Text(if (entryKind == PlanKind.PREPARATION)
            "Eine Zubereitung und die zugehörigen Portionen für diesen Tag planen." else
            "Fertigportionen als Verzehr einplanen. Die Bedarfsansicht prüft die verfügbaren Chargen.")
        SaveButton("Zum Planentwurf hinzufügen", blocked || reference.isEmpty() || unit == null) {
            runCatching {
                val parsed = amount.takeIf { it.isNotBlank() }?.let(Amounts::parse)
                val entry = PlanEntryInput(UUID.randomUUID().toString(), date, entryKind,
                    productVersionId = reference.takeIf { entryKind != PlanKind.PREPARATION && !fromPreparation },
                    recipeVersionId = reference.takeIf { entryKind == PlanKind.PREPARATION }, amount = parsed, unit = requireNotNull(unit),
                    preparationKey = reference.takeIf { fromPreparation }, label = label.takeIf { it.isNotBlank() })
                draft = draft + if (mealIntent) contextualEntries() else listOf(entry)
                mealIntent = false; amount = ""; label = ""; error = null
            }.onFailure { error = it.message }
        }
        Text("Der Formularentwurf ist noch nicht gespeichert. Beim Verlassen dieses Bereichs kann er verloren gehen.")
        error?.let { Hint(it) }
        Field("Änderungsgrund des Plans", reason, { reason = it },modifier = Modifier.testTag("plan_change_reason_input"))
        if (previousId.isNotEmpty()) Check("Bestehende Ist-Zuordnungen bei Termin- oder Mengenänderung bewusst übernehmen", carry) { carry = it }
        val missingPosition = c09 && previousId.isEmpty() && !mealIntent && draft.isEmpty()
        SaveButton("Planversion lokal speichern", blocked || missingPosition || mealIntent && (reference.isEmpty() || unit == null)) {
            val name = title; val first = start; val last = end; val items = if (mealIntent) {
                runCatching { contextualEntries() }.getOrElse { error = it.message; return@SaveButton }
            } else draft.toList()
            val changes = editedAmounts.toMap()
            val note = reason; val accepted = carry; val previous = previousId.takeIf { it.isNotEmpty() }
            model.save(operationId) { savePlan(operationId, PlanInput(name, first, last, items.map {
                if (changes.containsKey(it.key)) it.copy(amount = changes.getValue(it.key).takeIf(String::isNotBlank)?.let(Amounts::parse)) else it
            }, note, accepted), previous) }
        }
    }
}


/** An explicit week preview confirmation creates one real plan. It does not
 * route to an additional generic editor. Reject newly occupied days rather
 * than silently filling a day that changed since the preview. */
@Composable
private fun C10WeekDialog(report: PlanningReport, state: LocalDataState, model: LocalDataViewModel,
    blocked: Boolean, onDismiss: () -> Unit) {
    val latest = rememberUpdatedState(onDismiss)
    val save by model.saveState.collectAsStateWithLifecycle()
    var operation by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(save, operation) {
        val id = operation ?: return@LaunchedEffect
        val current = model.saveState.value
        if (current.operationId == id && !current.busy) {
            operation = null
            if (current.succeeded && model.consumeC10Success(id)) latest.value()
            else error = current.message ?: "Woche nicht gespeichert."
        } else if (current.operationId != id && !current.busy) {
            operation = null
            error = "Planstand nachsehen. Keine automatische Wiederholung."
        }
    }
    val pending = operation != null || save.busy
    GlassAlertDialog(onDismissRequest = { if (!pending) onDismiss() }, title = { Text("Freie Tage gemeinsam planen") },
        text = {
            Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * .55f).dp)
                .verticalScroll(rememberScrollState())) {
                error?.let { Hint(it) }
                if (pending) CircularProgressIndicator()
                C09WeekDraft(report, state, model, blocked = blocked || pending) { entries ->
                    if (blocked || model.saveState.value.busy || operation != null) return@C09WeekDraft
                    val key = UUID.randomUUID().toString()
                    val first = report.startsOn
                    val last = report.endsOn
                    operation = key
                    error = null
                    model.saveC10(key) {
                        val fresh = planningReport(first, last)
                        val free = c09OpenWeekDates(fresh).toSet()
                        require(entries.isNotEmpty() && entries.all { it.date in free }) {
                            "Mindestens ein Tag ist inzwischen belegt. Wochenvorschlag erneut prüfen."
                        }
                        savePlan(key, PlanInput("Mahlzeiten ab $first", first, last, entries, "Freie Tage eingeplant", false), null)
                    }
                }
            }
        },
        confirmButton = { WorkspaceTextButton({ if (!pending) onDismiss() }, enabled = !pending) { Text("Schließen") } })
}
