package de.ernaehrung.demo.ui.c09.planning

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** A simple meal is a standalone entry or a same-day, exactly paired
 * preparation/meal. Complex legacy meal-prep plans and any actual execution
 * history stay in the expert revision/assignment workflow. */
internal fun c10MealEditGroup(record: PlanRecord, selectedId: String): Set<String>? {
    val selected = record.entries.singleOrNull { it.id == selectedId } ?: return null
    val cookId = selected.preparationEntryId ?: selected.id.takeIf { selected.kind == PlanKind.PREPARATION }
    if (cookId == null) return setOf(selected.id)
    val cooking = record.entries.singleOrNull { it.id == cookId && it.kind == PlanKind.PREPARATION } ?: return null
    val meals = record.entries.filter { it.preparationEntryId == cookId }
    if (meals.isEmpty() && selected.id == cookId) return setOf(cookId)
    val meal = meals.singleOrNull() ?: return null
    if (meal.date != cooking.date || meal.amount != cooking.amount || meal.unit != cooking.unit) return null
    return setOf(cooking.id, meal.id)
}

@Composable
internal fun C10PlanMealDetails(id: String, report: PlanningReport, state: LocalDataState,
    model: LocalDataViewModel, blocked: Boolean, onDismiss: () -> Unit) {
    val save by model.saveState.collectAsStateWithLifecycle()
    var operation by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var returnDay by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val dismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(save, operation) {
        val key = operation ?: return@LaunchedEffect
        val current = model.saveState.value
        if (current.operationId == key && !current.busy) {
            operation = null
            if (current.succeeded && model.consumeC10Success(key)) {
                returnDay?.let { model.showPlanning(it, 1L) }
                dismiss()
            } else error = current.message ?: "Änderung nicht gespeichert."
        } else if (current.operationId != key && !current.busy) {
            operation = null
            error = "Planstand nachsehen. Keine automatische Wiederholung."
        }
    }
    val result = report.entries.singleOrNull { it.entry.id == id }
    val record = report.plans.singleOrNull { p -> p.entries.any { it.id == id } }
    val pending = operation != null || save.busy
    if (result == null || record == null) {
        GlassAlertDialog(onDismissRequest = { if (!pending) onDismiss() }, title = { Text("Mahlzeit") },
            text = { if (pending) CircularProgressIndicator() else Text("Dieser Eintrag ist nicht mehr aktuell.") },
            confirmButton = { GlassTextButton(onDismiss, enabled = !pending) { Text("Schließen") } })
        return
    }
    val group = c10MealEditGroup(record, id)
    val related = report.entries.filter { it.entry.id in group.orEmpty() }
    val simple = group != null && related.size == group.size &&
        related.all { it.execution?.history?.isEmpty() == true } &&
        record.version.status != EntryStatus.CANCELLED
    val entry = result.entry
    val ready = entry.kind == PlanKind.PREPARED_PORTION && entry.preparationEntryId == null
    val selectedDate = LocalDate.parse(entry.date)
    val today = AppCalendar.today()
    var day by rememberSaveable(id) { mutableStateOf(entry.date) }
    var amount by rememberSaveable(id) { mutableStateOf(entry.amount?.let(Amounts::format).orEmpty()) }
    var calendar by rememberSaveable(id) { mutableStateOf(false) }
    var remove by rememberSaveable(id) { mutableStateOf(false) }
    val quantity = runCatching { Amounts.parse(amount) }.getOrNull()?.takeIf { it in 1..Amounts.MAX }
    val date = runCatching { LocalDate.parse(day) }.getOrNull()
    val canChange = simple && !blocked && !pending && selectedDate >= today
    val canSave = canChange && date != null && date >= today && quantity != null &&
        (!ready || day == entry.date && entry.amount != null && quantity <= entry.amount)
    val name = entry.label ?: state.versions.find { it.id == entry.productVersionId }?.name ?: result.name

    fun commit(deleting: Boolean) {
        if (!simple || blocked || model.saveState.value.busy || operation != null) return
        val ids = requireNotNull(group)
        val old = record.version
        val chosenDay = day
        val chosenAmount = quantity
        val key = UUID.randomUUID().toString()
        operation = key; returnDay = if (deleting) entry.date else chosenDay; error = null
        model.saveC10(key) {
            val fresh = planningReport(old.startsOn, old.endsOn)
            val actual = requireNotNull(fresh.plans.singleOrNull { it.version.id == old.id }) {
                "Plan inzwischen geändert. Mahlzeit erneut öffnen."
            }
            require(c10MealEditGroup(actual, id) == ids &&
                fresh.entries.filter { it.entry.id in ids }.let { matching ->
                    matching.size == ids.size && matching.all { it.execution?.history?.isEmpty() == true }
                }) { "Plan oder Ist-Zuordnungen wurden geändert. Im Detail prüfen." }
            val items = if (deleting) actual.entries.filterNot { it.id in ids }.map(PlanEntryInput::from)
                else actual.entries.map {
                    val item = PlanEntryInput.from(it)
                    if (it.id in ids) item.copy(date = chosenDay, amount = requireNotNull(chosenAmount)) else item
                }
            val reason = if (deleting) "Mahlzeit aus Planung entfernt" else "Mahlzeit bearbeitet"
            if (items.isEmpty()) cancelPlan(key, old.id, reason) else {
                val first = minOf(old.startsOn, items.minOf { it.date })
                val last = maxOf(old.endsOn, items.maxOf { it.date })
                require(ChronoUnit.DAYS.between(LocalDate.parse(first), LocalDate.parse(last)) < 56) {
                    "Der Plan darf höchstens 56 Tage umfassen. Mahlzeit separat neu planen."
                }
                savePlan(key, PlanInput(old.title?.takeIf { it.isNotBlank() } ?: "Mahlzeiten", first, last, items, reason, false), old.id)
            }
        }
    }

    GlassAlertDialog(onDismissRequest = { if (!pending) onDismiss() }, title = { Text(name) },
        text = {
            Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * .55f).dp)
                .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (pending) CircularProgressIndicator()
                error?.let { Hint(it) }
                Text("Mahlzeit am ${selectedDate.format(c09DayLabel)}", style = MaterialTheme.typography.titleMedium)
                val lines = related.ifEmpty { listOf(result) }.flatMap { it.demands }
                lines.forEach { need ->
                    KV(need.name, need.required?.let { "${Amounts.format(it)} ${need.unit.label}" } ?: "Menge ungeklärt")
                    val missing = need.missing
                    if (missing == null) Text("Vorratsbedarf ungeklärt")
                    else if (missing > 0) Text("${Amounts.format(missing)} ${need.unit.label} fehlen")
                    else Badge("Vorrat reicht nach Planung")
                }
                if (!simple) {
                    Hint("Diese Mahlzeit hat komplexe Kochbezüge oder Ist-Zuordnungen. Änderungen in „Planung im Detail“ vornehmen.")
                } else {
                    if (selectedDate >= today) {
                        GlassOutlinedButton({ calendar = true }, Modifier.fillMaxWidth().testTag("c10-meal-edit-day"),
                            enabled = canChange && !ready) { Text(date?.format(c09DayLabel) ?: day) }
                        if (entry.unit == BaseUnit.PORTION) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            GlassIconButton({ amount = Amounts.format(requireNotNull(quantity) - 1000L) },
                                Modifier.testTag("c10-meal-edit-minus"), enabled = canChange && quantity != null && quantity > 1000L) {
                                Icon(Icons.Filled.Remove, "Eine Portion weniger")
                            }
                            Text("${quantity?.let(Amounts::format) ?: "–"} Portionen", Modifier.weight(1f))
                            GlassIconButton({ amount = Amounts.format((quantity ?: 0L) + 1000L) },
                                Modifier.testTag("c10-meal-edit-plus"), enabled = canChange && !ready && (quantity ?: 0L) <= Amounts.MAX - 1000L) {
                                Icon(Icons.Filled.Add, "Eine Portion mehr")
                            }
                        } else Field("Menge · ${entry.unit.label}", amount, { if (canChange) amount = it })
                        if (ready) Text("Vorbereitete Portionen nur für den bereits gewählten Tag reduzieren. Zusätzliche freie Portionen über Mahlzeit finden einplanen.")
                    }
                    if (remove) {
                        Text("Nur die geplante Mahlzeit entfernen? Tatsächliche Vorgänge bleiben unverändert.")
                        GlassButton({ commit(true) }, Modifier.fillMaxWidth().testTag("c10-meal-remove-confirm"),
                            enabled = simple && !blocked && !pending) { Text("Aus Planung entfernen") }
                    } else GlassOutlinedButton({ remove = true }, Modifier.fillMaxWidth().testTag("c10-meal-remove"),
                        enabled = simple && !blocked && !pending) { Text("Mahlzeit entfernen") }
                }
            }
        },
        confirmButton = {
            if (canSave && !remove) GlassButton({ commit(false) }, Modifier.testTag("c10-meal-edit-save")) { Text("Änderung speichern") }
            else GlassTextButton(onDismiss, enabled = !pending) { Text("Schließen") }
        },
        dismissButton = { if (canSave && !remove) GlassTextButton(onDismiss, enabled = !pending) { Text("Abbrechen") } })
    if (calendar) C09DateDialog(date ?: selectedDate, { calendar = false }, {
        day = it.toString(); calendar = false
    }, title = "Mahlzeit verschieben", minDate = today)
}
