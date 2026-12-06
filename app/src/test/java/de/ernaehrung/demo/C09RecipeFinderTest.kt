package de.ernaehrung.demo

import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.LocalDataState
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.recipes.*
import org.junit.Assert.*
import org.junit.Test
import java.time.OffsetDateTime

class C09RecipeFinderTest {
    private val today = "2026-12-04"
    private val meal = C09MealContext("2026-12-05", 1500L, "rice-v1")
    private val rice = ProductVersionEntity("rice-v1", "rice", 1, "Reis", null, null, null, BaseUnit.GRAM,
        null, 100_000, null, null, null, null, source = Source.USER, sourceDetail = null,
        quality = Quality.CONFIRMED, recordedAt = 1, changeReason = "Test")
    private val recipe = RecipeVersionEntity("recipe-v1", "recipe", 1, "Reistopf", 2000, null,
        "Kochen", null, null, false, null, null, Quality.CONFIRMED, 1, "Test")
    private val ingredient = IngredientRow(RecipeIngredientEntity(recipe.id, 0, rice.id, 200_000, BaseUnit.GRAM, null), "Reis")
    private val place = StorageLocationEntity("pantry", "Küche", true)
    private fun batch(id: String, deadline: String?, release: ReleaseStatus = ReleaseStatus.RELEASED) =
        BatchRow(BatchEntity(id, rice.id, place.id, "origin-$id", today, null, deadline, release = release),
            rice.name, rice.baseUnit, place.name, 250_000, false)

    @Test fun optionsUseExactVersionServingsExpiryAndFutureCommitments() {
        val stock = listOf(batch("usable", "2026-12-07"), batch("expired", today), batch("unknown", null),
            batch("blocked", "2026-12-08", ReleaseStatus.BLOCKED))
        val state = LocalDataState(loading = false, recipes = listOf(recipe), ingredients = listOf(ingredient),
            versions = listOf(rice), locations = listOf(place), batches = stock)
        val booked = PlannedEntryEntity("entry", "plan", "2026-12-07", PlanKind.DIRECT_CONSUMPTION, rice.id,
            null, 85_000, BaseUnit.GRAM)
        val direct = DemandLine(rice.id, rice.name, BaseUnit.GRAM, 85_000, 85_000, 0,
            listOf(PlannedAllocation("usable", 85_000)), emptyList())
        val result = PlannedEntryResult("plan", booked, rice.name, listOf(direct))
        val report = PlanningReport(today, today, "9999-12-31", emptyList(), emptyList(), listOf(result), emptyList(), false)
        val remaining = c09FinderStock(state, report, meal.day, today)
        assertEquals(165_000L, remaining!!.single().stockAmount)
        val option = c09FinderEntries(state, remaining, meal).single()
        assertTrue(option.stock.complete)
        assertEquals(150_000L, option.stock.ingredients.single().amount)
        assertEquals(250_000L, stock.first().stockAmount)
        assertTrue(c09FinderEntries(state, remaining, meal.copy(productVersionId = "rice-v2")).isEmpty())

        val extra = direct.copy(required = 110_000, covered = 110_000, allocations = listOf(PlannedAllocation("usable", 110_000)))
        val reserved = c09FinderStock(state, report.copy(entries = listOf(result.copy(demands = listOf(extra)))), meal.day, today)
        val short = c09FinderEntries(state, reserved, meal).single().stock
        assertFalse(short.complete)
        assertEquals(10_000L, short.ingredients.single().stock.missing)
        assertNull(c09FinderStock(state, report.copy(hasUnknownRequirements = true), meal.day, today))
        assertNull(c09FinderStock(state, report.copy(endsOn = meal.day), meal.day, today))
        assertFalse(c09FinderEntries(state, null, meal).single().stock.complete)
    }

    @Test fun preparedOutputAllocatedToDirectAndLinkedPortionsIsOnlyAvailableOnce() {
        val cooked = rice.copy(id = "cooked-version", productId = "cooked", baseUnit = BaseUnit.PORTION)
        val row = batch("cooked-lot", meal.day).let {
            it.copy(batch = it.batch.copy(versionId = cooked.id, recipeVersionId = recipe.id), unit = BaseUnit.PORTION, stockAmount = 2500L)
        }
        val state = LocalDataState(loading = false, versions = listOf(cooked), locations = listOf(place), batches = listOf(row))
        val direct = PlannedEntryEntity("direct", "plan", meal.day, PlanKind.PREPARED_PORTION, cooked.id,
            null, 1500L, BaseUnit.PORTION)
        val linked = direct.copy(id = "linked", amount = 500L, productVersionId = null, preparationEntryId = "cooking")
        val demand = DemandLine(cooked.id, cooked.name, BaseUnit.PORTION, 1500L, 1500L, 0,
            listOf(PlannedAllocation(row.batch.id, 1500L)), emptyList())
        val entries = listOf(PlannedEntryResult("plan", direct, cooked.name, listOf(demand)),
            PlannedEntryResult("plan", linked, cooked.name, actualPortionsCovered = 500L,
                portionAllocations = listOf(PlannedAllocation(row.batch.id, 500L))))
        val report = PlanningReport(today, today, "9999-12-31", emptyList(), emptyList(), entries, emptyList(), false)
        assertEquals(500L, c09FinderStock(state, report, meal.day, today)!!.single().stockAmount)
        assertEquals(2500L, row.stockAmount)
        assertNull(c09FinderStock(state, report.copy(entries = entries + entries.first()), meal.day, today))
    }

    @Test fun modelRequestBindsTheChosenDayAndExactMealAmountWithoutDisclosingTheFocusProduct() {
        assertEquals("", c09RecipeYield(meal.portions))
        assertEquals("2", c09RecipeYield(2000L))
        assertEquals("", c09RecipeYield(1_001_000L))
        val flags = RecipeDraftHostGate.Flags(false, false, false)
        fun input(context: C09MealContext) = RecipeAiExchange.Input(c09RecipeWish("Ein schnelles Mittagessen", context),
            2, emptySet(), RecipeRequestPreferences(), emptyList(), flags)
        val prepared = RecipeAiExchange.prepare(input(meal), "c09-test", OffsetDateTime.parse("2026-12-04T10:00:00Z"))
        for (prompt in listOf(prepared.prompt, prepared.nanoPrompt, prepared.nano4FastPrompt)) {
            assertTrue(prompt.contains(meal.day))
            assertTrue(prompt.contains("1,5 Portionen"))
            assertFalse(prompt.contains(rice.id))
        }
        assertEquals(2, prepared.portions)
        assertNotEquals(prepared.inputBinding, RecipeAiExchange.inputBinding(input(meal.copy(portions = 1750))))
        assertNotEquals(prepared.inputBinding, RecipeAiExchange.inputBinding(input(meal.copy(day = "2026-12-06"))))
        assertEquals("", c09RecipeWish("", meal))
    }
}
