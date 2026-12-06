package de.ernaehrung.demo.ui.c09.planning

import de.ernaehrung.demo.data.local.*
import java.time.LocalDate
import java.util.UUID

/** A recipe meal has one cook position and one linked consumption position.
 * Only the former needs raw ingredients, only the latter counts in plan nutrition. */
internal fun c09MealEntries(day: String, portions: Long, name: String, recipeId: String? = null,
    preparedProductVersionId: String? = null, draftKey: String = UUID.randomUUID().toString()): List<PlanEntryInput> {
    require((recipeId == null) != (preparedProductVersionId == null))
    Amounts.positive(portions)
    val mealKey = "$draftKey-meal"
    if (preparedProductVersionId != null) return listOf(PlanEntryInput(
        mealKey, day, PlanKind.PREPARED_PORTION, productVersionId = preparedProductVersionId,
        amount = portions, unit = BaseUnit.PORTION, label = name
    ))
    val prepKey = "$draftKey-preparation"
    return listOf(
        PlanEntryInput(prepKey, day, PlanKind.PREPARATION, recipeVersionId = recipeId,
            amount = portions, unit = BaseUnit.PORTION, label = name),
        PlanEntryInput(mealKey, day, PlanKind.PREPARED_PORTION, preparationKey = prepKey,
            amount = portions, unit = BaseUnit.PORTION, label = name)
    )
}

internal fun c09OpenWeekDates(report: PlanningReport): List<String> {
    val first = LocalDate.parse(report.startsOn)
    if (first.plusDays(6).toString() != report.endsOn) return emptyList()
    val occupied = report.entries.mapTo(mutableSetOf()) { it.entry.date }
    return (0L..6L).map { first.plusDays(it).toString() }.filter { it >= report.asOf && it !in occupied }
}
