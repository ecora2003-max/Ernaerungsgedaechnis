package de.ernaehrung.demo.ui.c09.planning

import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.recipes.c09FinderStock
import kotlinx.coroutines.flow.first
import java.math.BigInteger
import java.time.LocalDate

/** Explicit planning gestures persist only a plan, never physical stock or consumption.
 * Re-read the current allocation before booking prepared portions; stale cards cannot
 * silently re-plan already committed portions. One active save per ViewModel. */
internal fun LocalDataViewModel.saveC10Meal(
    operationId: String,
    versionId: String,
    context: C09MealContext,
    prepared: Boolean
) {
    saveC10(operationId) {
        val today = AppCalendar.today()
        require(LocalDate.parse(context.day) >= today) { "Bitte einen heutigen oder späteren Tag wählen." }
        Amounts.positive(context.portions)
        val uiSnapshot = this@saveC10Meal.state.value
        require(!uiSnapshot.loading && uiSnapshot.error == null) { "Aktuelle Rezepte und Vorräte erneut laden." }
        val current = uiSnapshot.copy(
            recipes = recipes().first(), batches = batches().first(),
            locations = locations().first(), versions = versions().first())
        val name = if (prepared) {
            require(context.day == today.toString()) { "Vorbereitete Portionen bitte für heute einplanen." }
            val version = requireNotNull(current.versions.singleOrNull { it.id == versionId && it.baseUnit == BaseUnit.PORTION }) {
                "Fertigportion inzwischen geändert."
            }
            val report = planningReport(today.toString(), "9999-12-31")
            val remaining = requireNotNull(c09FinderStock(current, report, context.day, today.toString())) {
                "Verfügbarer Vorrat nach aktueller Planung nicht eindeutig."
            }
            val candidates = remaining.filter { it.batch.versionId == versionId && it.batch.recipeVersionId != null }
            val groups = StockOverviewPreviews.select(
                StockOverviewPreviews.build(current.versions, candidates, current.locations, context.day), usableOnly = true)
            val usable = groups.singleOrNull { it.versionId == versionId }?.usableKnownAmount
            require(usable != null && usable >= BigInteger.valueOf(context.portions)) {
                "Nicht mehr genügend frei verfügbare Portionen. Bitte Auswahl aktualisieren."
            }
            version.name
        } else {
            requireNotNull(current.recipes.singleOrNull { it.id == versionId }) {
                "Rezeptversion inzwischen geändert. Bitte erneut auswählen."
            }.name
        }
        val entries = c09MealEntries(context.day, context.portions, name,
            recipeId = versionId.takeUnless { prepared }, preparedProductVersionId = versionId.takeIf { prepared },
            draftKey = operationId)
        savePlan(operationId, PlanInput(name, context.day, context.day, entries, "Mahlzeit eingeplant", false), null)
    }
}
