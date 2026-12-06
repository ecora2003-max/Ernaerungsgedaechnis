package de.ernaehrung.demo

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.c09.planning.c09MealEntries
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class C10MealDiaryOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun portionsChangePlanOnlyAndDiaryAndKitchenRemainActualOnly() = runBlocking {
        prepareUnlockedTestDevice()
        val context = compose.activity.applicationContext
        assertEquals("de.ernaehrung.demo.c12functional", context.packageName)
        val evidence = C10DeviceEvidence(compose, "c10-meal-diary")
        val db = FoodDatabase.localSandbox(context)
        val dao = db.foodDao()
        val store = FoodStore(db)
        val day = AppCalendar.today().toString()
        val version = store.rememberProduct("meal-details-p", ProductInput("Test-Kichererbsen"))
        val recipe = store.saveRecipe("meal-details-r", RecipeInput("Test-Gemüseeintopf", 1000L,
            listOf(RecipeItemInput(version, 100_000L)), "Zutaten kochen"))
        store.savePlan("meal-details-plan", PlanInput("Test-Gemüseeintopf", day, day,
            c09MealEntries(day, 1000L, "Test-Gemüseeintopf", recipeId = recipe),
            "Lokale Testplanung", false), null)
        val original = store.planningReport(day, day)
        val meal = original.entries.single { it.entry.kind == PlanKind.PREPARED_PORTION }
        val stock = dao.planningBatches()
        val purchases = dao.purchases()
        val actualMeals = dao.activeConsumptionCount()
        evidence.tab("PLAN")
        evidence.tap("c10-plan-detail-${meal.entry.id}")
        evidence.glass(1)
        evidence.tap("c10-meal-edit-plus")
        compose.onNodeWithText("2 Portionen").assertIsDisplayed()
        evidence.tap("c10-meal-edit-minus")
        compose.onNodeWithText("1 Portionen").assertIsDisplayed()
        evidence.tap("c10-meal-edit-plus")
        evidence.shot("meal-portions-dialog", "c10-meal-edit-plus", "2 Portionen")
        assertEquals(1000L, store.planningReport(day, day).entries.single { it.entry.kind == PlanKind.PREPARED_PORTION }.entry.amount)
        evidence.tap("c10-meal-edit-save", scroll = false)
        evidence.glass(0)
        compose.waitUntil(20_000) {
            runBlocking { store.planningReport(day, day).entries.any { it.entry.kind == PlanKind.PREPARED_PORTION && it.entry.amount == 2000L } }
        }
        val revised = store.planningReport(day, day)
        assertEquals(200_000L, revised.shopping.single { it.versionId == version }.knownMissing)
        assertEquals(2, revised.entries.size)
        val updated = revised.entries.single { it.entry.kind == PlanKind.PREPARED_PORTION }
        evidence.shot("meal-edit-result", "c10-plan-detail-${updated.entry.id}", "2 Portion")

        evidence.tab("MORE")
        evidence.tap("workspace_go_NUTRITION")
        evidence.shot("diary", "c10-diary-add-meal", "Keine Mahlzeiten erfasst")
        evidence.tap("c10-diary-add-meal")
        evidence.glass(1)
        evidence.shot("diary-meal-dialog", "c10-diary-meal-dialog", "Mahlzeit erfassen", scroll = false)
        evidence.device.pressBack()
        evidence.glass(0)
        evidence.tap("c09-diary-kitchen")
        evidence.waitFor("workspace_page_KITCHEN")
        evidence.shot("kitchen", "workspace_page_KITCHEN", "Herstellen und verzehren", scroll = false)
        assertEquals(stock, dao.planningBatches())
        assertEquals(purchases, dao.purchases())
        assertEquals(actualMeals, dao.activeConsumptionCount())
    }
}
