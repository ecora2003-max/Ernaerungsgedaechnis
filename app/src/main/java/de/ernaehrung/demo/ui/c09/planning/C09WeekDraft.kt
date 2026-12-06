package de.ernaehrung.demo.ui.c09.planning

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.recipes.c09FinderEntries
import de.ernaehrung.demo.ui.c09.recipes.c09FinderStock
import de.ernaehrung.demo.ui.screens.IdPicker
import de.ernaehrung.demo.ui.screens.SaveButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class C09SuggestedDay(val day: String, val choice: RecipeLibraryEntry?)

/** The finder first protects existing plan allocations. Each proposed day then
 * takes from the remaining physical lots before the next day is ranked. */
internal fun c09WeekSuggestions(state: LocalDataState, report: PlanningReport, free: List<String>,
    portions: Long, choices: Map<String, String>): List<C09SuggestedDay> {
    var available = state
    val usedRecipes = mutableMapOf<String, Int>()
    return free.map { day ->
        val stock = c09FinderStock(available, report, day, report.asOf)
        val candidates = c09FinderEntries(available, stock, C09MealContext(day, portions))
        val selected = if (choices.containsKey(day)) candidates.find { it.recipe.id == choices[day] }
            else candidates.filter { it.stock.issue == null && it.stock.ingredients.isNotEmpty() &&
                it.stock.ingredients.all { ingredient -> ingredient.stock.missing != null } }
                .minWithOrNull(compareBy({ it.stock.ingredients.count { ingredient -> ingredient.stock.missing != 0L } },
                    { usedRecipes[it.recipe.id] ?: 0 }, { it.recipe.name }, { it.recipe.id }))
        if (selected != null) {
            usedRecipes[selected.recipe.id] = (usedRecipes[selected.recipe.id] ?: 0) + 1
            val used = selected.stock.allocations.groupBy { it.batchId }.mapValues { (_, rows) -> rows.sumOf { it.amount } }
            available = available.copy(batches = available.batches.map { row ->
                row.copy(stockAmount = row.stockAmount - (used[row.batch.id] ?: 0L))
            })
        }
        C09SuggestedDay(day, selected)
    }
}

@Composable
internal fun C09WeekDraft(report: PlanningReport, state: LocalDataState, model: LocalDataViewModel,
    blocked: Boolean = false, onAdd: (List<PlanEntryInput>) -> Unit) {
    val free = remember(report) { c09OpenWeekDates(report) }
    val recipes = remember(state.recipes) { state.recipes.sortedWith(compareBy({ it.name }, { it.id })) }
    val scope = report.startsOn
    var portions by rememberSaveable(scope) { mutableStateOf("1") }
    val quantity = runCatching { Amounts.parse(portions) }.getOrNull()
    val choices = remember(scope) { mutableStateMapOf<String, String>() }
    val options = listOf("" to "Tag frei lassen") + recipes.map { it.id to "${it.name} · v${it.revision}" }
    val flow = remember(model, report.asOf) { model.watchFinderPlanning(report.asOf, "9999-12-31") }
    val projection by flow.collectAsStateWithLifecycle(initialValue = PlanningUiState())
    Panel(Modifier.testTag("c09-week-preview")) {
        Section("Wochenvorschlag", "Je freiem Tag ein gespeichertes Rezept. Du kannst Rezepte austauschen oder Tage auslassen.")
        if (free.isEmpty()) Text("In dieser Woche sind keine offenen künftigen Tage übrig.")
        if (recipes.isEmpty()) Text("Für einen Wochenvorschlag zuerst ein Rezept speichern.")
        if (free.isNotEmpty() && recipes.isNotEmpty()) {
            Field("Portionen je Mahlzeit", portions, { portions = it }, modifier = Modifier.testTag("c09-week-portions"))
            val snapshot = projection.report
            when {
                quantity == null -> Text("Eine positive Portionsmenge mit höchstens drei Nachkommastellen eingeben.")
                projection.error != null -> Text(requireNotNull(projection.error))
                snapshot == null -> CircularProgressIndicator()
                else -> key(state, snapshot, free, quantity, choices.toMap()) {
                    val reviewedChoices = choices.toMap()
                    val preview by produceState<List<C09SuggestedDay>?>(null) {
                        value = withContext(Dispatchers.Default) { c09WeekSuggestions(state, snapshot, free, quantity, reviewedChoices) }
                    }
                    val days = preview
                    if (days == null) CircularProgressIndicator() else {
                        days.forEach { (day, choice) ->
                            IdPicker(day, options, choice?.recipe?.id.orEmpty()) { choices[day] = it }
                            if (choice != null) {
                                val stock = choice.stock
                                Text(when {
                                    stock.complete -> "Zutaten rechnerisch gedeckt"
                                    stock.issue != null -> stock.issue
                                    stock.ingredients.any { it.stock.missing == null } -> "Zutatenbedarf ungeklärt"
                                    else -> stock.ingredients.filter { it.stock.missing != 0L }.joinToString(" · ") { line ->
                                        "${state.versions.find { it.id == line.versionId }?.name ?: "Zutat"}: ${Amounts.format(requireNotNull(line.stock.missing))} ${line.unit.label} fehlen"
                                    }
                                })
                            }
                        }
                        val selected = days.filter { it.choice != null }
                        if (selected.isEmpty()) Text("Bei ungeklärtem Bedarf bitte ein Rezept selbst auswählen.")
                        Text("Die Vorschau berücksichtigt bereits verplante Chargen und die vorherigen Vorschlagstage. Die Bestätigung speichert die Mahlzeiten im Plan, ohne Entnahme.")
                        SaveButton("Woche übernehmen", blocked || selected.isEmpty()) {
                            onAdd(selected.flatMap { proposal ->
                                val recipe = requireNotNull(proposal.choice).recipe
                                c09MealEntries(proposal.day, quantity, recipe.name, recipeId = recipe.id)
                            })
                        }
                    }
                }
            }
        }
    }
}
