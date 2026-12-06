package de.ernaehrung.demo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.LocalDataState
import de.ernaehrung.demo.ui.c09.diary.C09DiaryPeriod
import de.ernaehrung.demo.ui.c09.planning.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class C09PlanningMealTest {
    private val today = "2026-12-04"
    private lateinit var db: FoodDatabase
    private lateinit var store: FoodStore

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build()
        store = FoodStore(db) { Instant.parse("2026-12-04T12:00:00Z").toEpochMilli() }
    }

    @After fun close() { db.close() }

    @Test fun fractionalHandoffCountsFoodOnceAndReplaysWithoutBookingAnActual() = runBlocking {
        val ingredient = store.rememberProduct("p", ProductInput("Linsen", energyKcal = 50.0))
        val where = store.addLocation("l", "Fach", true)
        val batch = store.receive("stock", BatchInput(ingredient, where, 100_000, today,
            useBy = "2026-12-12", release = ReleaseStatus.RELEASED), true)
        val recipe = store.saveRecipe("r", RecipeInput("Topf", 2000, listOf(RecipeItemInput(ingredient, 200_000)), "Garen"))
        val day = "2026-12-06"
        fun reviewed() = PlanInput("Abendessen", day, day, c09MealEntries(day, 1500, "Topf",
            recipeId = recipe, draftKey = "same-review"), "Eingeplant")
        val version = store.savePlan("plan", reviewed())
        assertEquals(version, store.savePlan("plan", reviewed()))
        val report = store.planningReport(day, day)
        val prep = report.entries.single { it.entry.kind == PlanKind.PREPARATION }
        val meal = report.entries.single { it.entry.kind == PlanKind.PREPARED_PORTION }
        assertEquals(1500L, meal.entry.amount)
        assertEquals(prep.entry.id, meal.entry.preparationEntryId)
        assertEquals(1500L, meal.projectedPortions)
        assertEquals(listOf(PlannedAllocation(batch, 100_000)), prep.demands.single().allocations)
        assertEquals(50_000L, report.shopping.single().knownMissing)
        val nutrients = store.plannedNutrition(day, day)
        assertEquals(1, nutrients.preparationsExcluded)
        assertEquals(1, nutrients.days.single().lines.size)
        assertEquals(0, store.dayNutrition(day).meals.size)
        assertEquals(100_000L, db.foodDao().balance(batch))
    }

    @Test fun weeklyPreviewProtectsOtherPlansAndNeverReusesAProposedLot() = runBlocking {
        val ingredient = store.rememberProduct("p", ProductInput("Linsen"))
        val where = store.addLocation("l", "Fach", true)
        val batch = store.receive("stock", BatchInput(ingredient, where, 120_000, today,
            useBy = "2026-12-30", release = ReleaseStatus.RELEASED), true)
        store.saveRecipe("r", RecipeInput("Topf", 1000, listOf(RecipeItemInput(ingredient, 60_000)), "Garen"))
        val otherDay = "2026-12-12"
        store.savePlan("other", PlanInput("Später", otherDay, otherDay,
            listOf(PlanEntryInput("other-position", otherDay, PlanKind.DIRECT_CONSUMPTION,
                productVersionId = ingredient, amount = 40_000, unit = BaseUnit.GRAM)), "Vorgemerkt"))
        val state = LocalDataState(loading = false, batches = store.batches().first(), locations = store.locations().first(),
            recipes = store.recipes().first(), versions = store.versions().first(), ingredients = store.recipeIngredients().first())
        val week = store.planningReport("2026-12-02", "2026-12-08")
        val free = c09OpenWeekDates(week)
        assertEquals(listOf(today, "2026-12-05", "2026-12-06", "2026-12-07", "2026-12-08"), free)
        val count = db.foodDao().operationCount()
        val proposals = c09WeekSuggestions(state, store.planningReport(today, "9999-12-31"), free, 1000,
            mapOf("2026-12-05" to ""))
        assertNull(proposals[1].choice)
        val missing = proposals.mapNotNull { it.choice }.map { it.stock.ingredients.single().stock.missing }
        assertEquals(listOf(0L, 40_000L, 60_000L, 60_000L), missing)
        assertEquals(count, db.foodDao().operationCount())
        assertEquals(120_000L, db.foodDao().balance(batch))
    }

    @Test fun existingPreparedVersionPlansOnlyItsOwnPortionsAndDiaryUsesCalendarPeriods() {
        val line = c09MealEntries(today, 1250, "Topf", preparedProductVersionId = "exact-version").single()
        assertEquals(PlanKind.PREPARED_PORTION, line.kind)
        assertEquals("exact-version", line.productVersionId)
        assertNull(line.preparationKey)
        assertNull(line.recipeVersionId)
        val date = LocalDate.parse("2024-02-29")
        assertEquals("2024-02-26", C09DiaryPeriod.WEEK.dates(date).first())
        assertEquals("2024-03-03", C09DiaryPeriod.WEEK.dates(date).last())
        assertEquals(29, C09DiaryPeriod.MONTH.dates(date).size)
    }
}
