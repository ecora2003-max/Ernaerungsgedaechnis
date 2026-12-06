package de.ernaehrung.demo.ui.c09.recipes

import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.LocalDataState
import de.ernaehrung.demo.ui.c09.C09MealContext

internal fun c09RecipeYield(portions: Long): String =
    if (portions in 1000L..1_000_000L && portions % 1000L == 0L) (portions / 1000L).toString() else ""

internal fun c09RecipeWish(wish: String, meal: C09MealContext?): String =
    if (meal == null || wish.isBlank()) wish else
        "Mahlzeit am ${meal.day}, geplant für ${Amounts.format(meal.portions)} Portionen.\n$wish"

/** All existing commitments take priority, including meals after the chosen day. */
internal fun c09FinderStock(state: LocalDataState, report: PlanningReport?, day: String, today: String): List<BatchRow>? {
    if (report == null || report.asOf != today || report.startsOn != today || report.endsOn != "9999-12-31" ||
        day !in today..report.endsOn || report.hasUnknownRequirements) return null
    val allocated = mutableMapOf<String, Long>()
    val rows = state.batches.associateBy { it.batch.id }
    if (rows.size != state.batches.size || state.batches.any { it.stockAmount !in 0L..Amounts.MAX }) return null
    for (entry in report.entries) {
        for (allocation in entry.portionAllocations + entry.demands.flatMap { it.allocations }) {
            val row = rows[allocation.batchId] ?: return null
            val used = allocated[allocation.batchId] ?: 0L
            if (allocation.amount <= 0L || used > row.stockAmount || allocation.amount > row.stockAmount - used) return null
            allocated[allocation.batchId] = used + allocation.amount
        }
    }
    // Eligibility for future dates is stricter than for an actual meal today. Use the planner's policy.
    val locations = state.locations.filter { it.confirmed }.mapTo(mutableSetOf()) { it.id }
    val versionIds = rows.values.mapTo(mutableSetOf()) { it.batch.versionId }
    val excluded = FefoAllocator(state.batches, locations, today).allocate(versionIds, null, day)
        .second.mapTo(mutableSetOf()) { it.batchId }
    return state.batches.filter { it.batch.id !in excluded }.map {
        it.copy(stockAmount = it.stockAmount - (allocated[it.batch.id] ?: 0L))
    }
}

internal fun c09FinderEntries(state: LocalDataState, remaining: List<BatchRow>?, meal: C09MealContext): List<RecipeLibraryEntry> {
    val lines = state.ingredients.groupBy { it.ingredient.recipeVersionId }
    val names = state.versions.associate { it.id to it.name }
    return state.recipes.groupBy { it.recipeId }.values.map { history -> history.maxBy { it.revision } }
        .mapNotNull { recipe ->
            val ingredients = lines[recipe.id].orEmpty().map { it.ingredient }.sortedBy { it.position }
            if (meal.productVersionId != null && ingredients.none { it.productVersionId == meal.productVersionId })
                return@mapNotNull null
            val stock = if (remaining == null) ProductionStockPreview(issue = "Verbleibender Vorrat nach Planung ungeklärt.")
                else ProductionStockPreviews.build(recipe, ingredients, meal.portions, state.versions, remaining,
                    state.locations, meal.day, meal.day)
            RecipeLibraryEntry(recipe, ingredients, ingredients.map { names[it.productVersionId] ?: "Unbekannte Artikelversion" }, stock)
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.recipe.name })
}
