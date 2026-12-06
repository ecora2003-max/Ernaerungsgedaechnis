package de.ernaehrung.demo

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import de.ernaehrung.demo.data.local.*
import java.io.File
import java.util.UUID
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Activity with the isolated package and genuine Room records. Never a real purchase. */
@RunWith(AndroidJUnit4::class)
class C09WorkspaceJourneyOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun prepare() = prepareUnlockedTestDevice()
    private fun waitFor(tag: String) {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun tap(tag: String, scroll: Boolean = true) {
        waitFor(tag)
        val node = compose.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        compose.waitUntil(20_000) { runCatching { node.assertIsEnabled(); true }.getOrDefault(false) }
        node.performClick()
    }
    private fun chooseDay(from: LocalDate, target: LocalDate) {
        tap("c09_recipe_day", scroll = false)
        if (from.month != target.month || from.year != target.year)
            compose.onNodeWithContentDescription("Nächster Monat").performClick()
        tap("glass-date-$target", scroll = false)
        tap("c09-calendar-confirm", scroll = false)
    }
    private fun shot(name: String, tag: String, visibleText: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        waitFor(tag)
        compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        val marker = By.pkg(target.packageName).textContains(visibleText)
        assertTrue("Missing visible $name content: $visibleText", device.wait(Until.hasObject(marker), 10_000))
        device.waitForIdle(1_500)

        // A newly composed destination can precede its frame on the device display.
        // Save the actual verified frame after the native window and compositor settle.
        val directory = File(requireNotNull(target.getExternalFilesDir(null)), "c09-journey")
        assertTrue(directory.isDirectory || directory.mkdirs())
        val file = File(directory, "$name.png")
        var previous: Bitmap? = null
        try {
            compose.waitUntil(12_000) {
                SystemClock.sleep(200)
                val captured = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                val frame = if (captured.config == Bitmap.Config.HARDWARE) {
                    requireNotNull(captured.copy(Bitmap.Config.ARGB_8888, false)).also { captured.recycle() }
                } else captured
                val stable = previous?.sameAs(frame) == true
                previous?.recycle()
                previous = frame
                stable && device.currentPackageName == target.packageName && device.hasObject(marker)
            }
            file.outputStream().use { assertTrue(requireNotNull(previous).compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            previous?.recycle()
        }
        assertTrue(file.length() > 0)
    }

    @Test fun contextualRecipeToPlanToShoppingToReceiptNoActualBooking() = runBlocking {
        val context = compose.activity.applicationContext
        assertEquals("de.ernaehrung.demo.c12functional", context.packageName)
        assertTrue(context.resources.getBoolean(R.bool.c09_functional_enabled))
        val db = FoodDatabase.localSandbox(context)
        val store = FoodStore(db)
        val prefix = "c09-journey-" + UUID.randomUUID()
        val today = AppCalendar.today()
        val firstDay = today.plusDays(1)
        val secondDay = today.plusDays(2)
        val date = firstDay.toString()
        val item = store.rememberProduct("$prefix-product", ProductInput("C09 Test-Kichererbsen",
            source = Source.USER, quality = Quality.CONFIRMED))
        val recipe = store.saveRecipe("$prefix-recipe", RecipeInput("C09 Test-Eintopf", 1000L,
            listOf(RecipeItemInput(item, 100_000L)), "Zutaten kochen"))
        val beforePurchases = db.foodDao().purchases().size
        val beforeMeals = db.foodDao().activeConsumptionCount()
        val beforeStock = db.foodDao().planningBatches()
        shot("start", "c09_home_find_meal", "Mahlzeit finden")
        tap("c09_home_find_meal")
        waitFor("c09_recipe_portions_plus")
        chooseDay(today, firstDay)
        tap("c09_recipe_portions_plus", scroll = false)
        compose.onNodeWithTag("c11_recipes_tab").assertIsSelected()
        tap("c11_chat_tab", scroll = false)
        compose.onNodeWithTag("c11_chat_tab").assertIsSelected()
        val wish = "Ein Eintopf mit Kichererbsen"
        waitFor("recipe_ai_wish")
        compose.onNodeWithTag("recipe_ai_wish").performTextReplacement(wish)
        finishDeviceTextEditing(compose)
        // This is the real local UI before a request is sent, not cloud evidence.
        shot("rezept-ki", "recipe_ai_wish", wish, scroll = false)
        tap("c11_recipes_tab", scroll = false)
        compose.onNodeWithTag("c11_recipes_tab").assertIsSelected()
        tap("c11_recipe_card_$recipe")
        waitFor("recipe_library_plan_$recipe")
        shot("rezept-finden", "recipe_library_plan_$recipe", "Für den $date einplanen")
        // A displayed candidate or AI request must never create a plan.
        assertFalse(store.planningReport(date, date).entries.any { it.entry.recipeVersionId == recipe })
        tap("recipe_library_plan_$recipe")
        waitFor("workspace_page_PLAN")
        waitFor("c09-plan-day-$date")
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("C09 Test-Eintopf", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        // The finder performs the single explicit commit, then restores exactly the selected day.
        shot("plan-entwurf", "c09-plan-find-$date", "Mahlzeit einplanen")
        val planning = store.planningReport(date, date)
        assertTrue(planning.entries.any { it.entry.recipeVersionId == recipe && it.entry.amount == 2000L })
        assertEquals(200_000L, planning.shopping.single { it.versionId == item }.knownMissing)
        assertFalse(store.planningReport(today.toString(), today.toString()).entries.any { it.entry.recipeVersionId == recipe })
        // Re-use the same actual recipe from the retained plan, but a new date and operation key.
        tap("c09-plan-find-$date")
        chooseDay(firstDay, secondDay)
        assertFalse(store.planningReport(secondDay.toString(), secondDay.toString()).entries.any { it.entry.recipeVersionId == recipe })
        // A fresh meal starts with one portion; no global "new operation" reset needed.
        tap("c11_recipe_card_$recipe")
        tap("recipe_library_plan_$recipe")
        waitFor("workspace_page_PLAN")
        waitFor("c09-plan-day-$secondDay")
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("C09 Test-Eintopf", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(store.planningReport(secondDay.toString(), secondDay.toString()).entries.any {
            it.entry.recipeVersionId == recipe && it.entry.amount == 1000L
        })
        assertEquals(100_000L, store.planningReport(secondDay.toString(), secondDay.toString()).shopping.single { it.versionId == item }.knownMissing)
        assertEquals(200_000L, store.planningReport(date, date).shopping.single { it.versionId == item }.knownMissing)
        tap("plan_open_shopping")
        waitFor("c09_shopping_overview")
        shot("einkauf-fehlmenge", "c09_shopping_need_$item", "g fehlen")
        assertTrue(store.c10ShoppingIntents.entries().isEmpty())
        tap("c10_shopping_sync")
        // Opening the exact scope preview does not itself persist a wish.
        assertTrue(store.c10ShoppingIntents.entries().isEmpty())
        tap("c10_shopping_sync_confirm", scroll = false)
        compose.waitUntil(30_000) {
            runBlocking { store.c10ShoppingIntents.entries().any { it.intent.versionId == item } }
        }
        val intent = store.c10ShoppingIntents.entries().single { it.intent.versionId == item }
        assertEquals("PLAN", intent.intent.kind)
        assertEquals(100_000L, intent.remaining)
        assertFalse(intent.intent.checked)
        shot("einkauf-liste", "c10_shopping_intent_${intent.intent.id}", "C09 Test-Kichererbsen")
        tap("c09_shopping_scan")
        waitFor("workspace_page_SCAN")
        shot("bon-erfassung", "Bon fotografieren · lokal", "Bon fotografieren · lokal")
        assertEquals(beforePurchases, db.foodDao().purchases().size)
        assertEquals(beforeMeals, db.foodDao().activeConsumptionCount())
        assertEquals(beforeStock, db.foodDao().planningBatches())
    }
}
