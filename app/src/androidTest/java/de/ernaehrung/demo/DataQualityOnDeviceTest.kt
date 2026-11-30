package de.ernaehrung.demo

import android.content.Context
import android.os.Build
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import android.net.ConnectivityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.Room
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DataQualityOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun unlock() = prepareUnlockedTestDevice()
    private fun waitTag(tag: String) = compose.waitUntil(25_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
    }
    private fun finishEditing() = finishDeviceTextEditing(compose)
    private fun tap(tag: String) {
        finishEditing(); waitTag(tag)
        if (tag.startsWith("workspace_tab_") || tag == "workspace_back") compose.onNodeWithTag(tag).performClick()
        else compose.onNodeWithTag(tag).performScrollTo().performClick()
    }
    private fun tapText(text: String) {
        finishEditing()
        compose.waitUntil(25_000) { compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(text, useUnmergedTree = true).performScrollTo().performClick()
    }

    @Test fun qualityActionCorrectsOnlyTheExactIngredientAfterRoomReopen() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val connectivity = target.getSystemService(ConnectivityManager::class.java)
        assertNull(connectivity.activeNetwork)
        val db = FoodDatabase.localSandbox(target)
        val store = FoodStore(db)
        val dao = db.foodDao()
        val token = "quality-ingredient-${UUID.randomUUID()}"
        val apple = store.rememberProduct("$token-apple", ProductInput("Synthetischer Apfel"))
        val pear = store.rememberProduct("$token-pear", ProductInput("Synthetische Birne"))
        val note = "RAW / PIECE · 3 Stück × 37,125 g/Stück (bestätigt)"
        val input = RecipeInput("Synthetischer Obstsalat", 2_000,
            listOf(RecipeItemInput(apple, 111_375, note), RecipeItemInput(pear, null)),
            "Schneiden", portionWeightGrams = 175_000)
        val other = requireNotNull(dao.recipeVersion(store.saveRecipe("$token-other", input.copy(
            ingredients = listOf(input.ingredients.first(), RecipeItemInput(pear, 80_000))))))
        val original = requireNotNull(dao.recipeVersion(store.saveRecipe("$token-target", input)))
        val before = dao.ingredients(original.id)
        val otherRows = dao.ingredients(other.id)
        val operations = dao.operationCount()
        val ignoreTables = setOf("operations", "recipe_versions", "recipe_ingredients")
        suspend fun otherTables(source: FoodStore) = source.captureBackup(target.packageName, true, true).tables
            .filterNot { it.name in ignoreTables }
        val baseline = otherTables(store)
        try {
            tap("workspace_tab_MORE"); tap("workspace_go_QUALITY"); tap("quality_category_QUANTITY")
            tap("quality_open_ingredient:${original.id}:1")
            waitTag("workspace_page_KITCHEN")
            val amount = compose.onNode(hasSetTextAction() and hasText("Rezeptmenge Zutat 2 in g"))
            compose.waitUntil(15_000) { runCatching { amount.assertIsDisplayed() }.isSuccess }
            amount.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
            assertEquals(operations, dao.operationCount())
            amount.performTextReplacement("35")
            finishEditing()
            val reason = "Zweite Zutat in Gramm neu gewogen"
            compose.onNode(hasSetTextAction() and hasText("Änderungsgrund des Rezepts"))
                .performScrollTo().performTextReplacement(reason)
            tap("Rezept lokal speichern")
            compose.waitUntil(25_000) { runBlocking { dao.latestRecipeVersion(original.recipeId)?.revision == 2 } }
            tap("workspace_back"); waitTag("quality_count_QUANTITY")
            compose.waitUntil(15_000) {
                compose.onAllNodesWithTag("quality_issue_ingredient:${original.id}:1").fetchSemanticsNodes().isEmpty()
            }
            val reopened = Room.databaseBuilder(target, FoodDatabase::class.java, FoodDatabase.TEST_DATABASE_NAME).build()
            try {
                val disk = reopened.foodDao()
                val updated = requireNotNull(disk.latestRecipeVersion(original.recipeId))
                assertEquals(original.copy(id = updated.id, revision = 2, recordedAt = updated.recordedAt, changeReason = reason), updated)
                assertEquals(before.map { it.copy(recipeVersionId = updated.id,
                    amount = if (it.position == 1) 35_000L else it.amount) }, disk.ingredients(updated.id))
                assertEquals(original, disk.recipeVersion(original.id))
                assertEquals(before, disk.ingredients(original.id))
                assertEquals(other, disk.latestRecipeVersion(other.recipeId))
                assertEquals(otherRows, disk.ingredients(other.id))
                assertEquals(operations + 1, disk.operationCount())
                val reopenedStore = FoodStore(reopened)
                assertTrue(reopenedStore.dataQuality().first().issues.none { it.id == "ingredient:${updated.id}:1" })
                assertEquals(baseline, otherTables(reopenedStore))
            } finally { reopened.close() }
            assertNull(connectivity.activeNetwork)
        } catch (failure: Throwable) {
            captureDeviceFailureEvidence("data-quality-recipe-ingredient")
            throw failure
        }
    }

    @Test fun actualQualityActionsCorrectOnlyTheReviewedProductAndRetainHistoricalDiaryGapsWithoutDisplayWrites() = runBlocking {
        assertTrue("Synthetic fixture requires disposable emulator", Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val connectivity = target.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        assertNull("Require actual network absence", connectivity.activeNetwork)
        val db = FoodDatabase.localSandbox(target)
        val store = FoodStore(db)
        val token = "synthetic-quality-${UUID.randomUUID()}"
        val day = "2019-06-19"
        assertTrue("Synthetic diary day must be unoccupied", store.dayNutrition(day).meals.isEmpty())
        val input = ProductInput("Synthetische Qualitätsware").withNutrients(Nutrient.entries.associateWith { if (it == Nutrient.ENERGY) null else 0.0 })
        val old = store.rememberProduct("$token-product", input)
        val identity = db.foodDao().version(old)!!.productId
        store.consume("$token-meal", ConsumptionInput(old, day, "Synthetisch tatsächlich erfasst", 100_000), true)
        store.setDayStatus("$token-day", day, DayStatus.COMPLETE, store.dayNutrition(day).snapshot, true)
        val scan = store.saveReceiptScan("$token-scan", "QUALITAETSTEST\n19.06.2019\nWARE 1,00\nSUMME 1,00", "MANUAL_TEXT")
        val authBefore = db.healthDao().state("com.sec.android.app.shealth")
        val healthBefore = db.healthDao().history("com.sec.android.app.shealth")
        val bodyBefore = db.bodyDao().versions()
        val trainingBefore = db.manualWorkoutDao().versions()
        val batchesBefore = db.foodDao().planningBatches()
        try {
            val before = db.foodDao().operationCount()
            tap("workspace_tab_MORE"); tap("workspace_go_QUALITY")
            waitTag("quality_issue_product:$old")
            compose.onNodeWithTag("quality_issue_product:$old").performScrollTo().assertTextEquals(input.name)
            assertEquals(before, db.foodDao().operationCount())
            tap("quality_category_RECEIPT"); tap("quality_open_scan:$scan")
            waitTag("workspace_page_SCAN")
            compose.waitUntil(25_000) { compose.onAllNodesWithText("Geprüften Bon als bezahlten Einkauf übernehmen", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            assertNull(db.foodDao().scanResolution(scan)); assertEquals(before, db.foodDao().operationCount())
            tap("workspace_back"); tap("quality_category_PRODUCT"); tap("quality_open_product:$old")
            waitTag("workspace_page_CATALOG")
            compose.onNodeWithTag("catalog_search", useUnmergedTree = true).assertTextContains(identity)
            tapText("Produkt speichern / neue Version"); tapText("Produkt")
            val option = "${input.name} · $identity"
            compose.waitUntil(25_000) { compose.onAllNodesWithText(option, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(option, useUnmergedTree = true).performScrollTo().performClick()
            // Address the editable node directly. Merging label descendants
            // during an off-main selector can race Compose's main-thread
            // SnapshotStateObserver while the form is being laid out.
            compose.onNodeWithTag("catalog_nutrient_ENERGY", useUnmergedTree = true).performScrollTo().performTextReplacement("0")
            compose.onNodeWithTag("catalog_change_reason", useUnmergedTree = true).performScrollTo().performTextReplacement("Bekannte Null am Etikett ausdrücklich geprüft")
            tapText("Produkt lokal speichern")
            compose.waitUntil(25_000) { runBlocking { db.foodDao().latestVersion(identity)?.revision == 2 } }
            val fresh = db.foodDao().latestVersion(identity)!!
            assertEquals(0.0, fresh.energyKcal!!, 0.0)
            assertEquals(old, store.dayNutrition(day).meals.single().event.productVersionId)
            assertNull(db.foodDao().version(old)!!.energyKcal)
            assertEquals(2, db.foodDao().versions(identity).size)
            val afterSave = db.foodDao().operationCount()
            assertEquals(before + 1, afterSave)
            tap("workspace_back"); waitTag("quality_count_PRODUCT")
            compose.waitUntil(25_000) { compose.onAllNodesWithTag("quality_issue_product:$old").fetchSemanticsNodes().isEmpty() }
            assertTrue(store.dataQuality().first().issues.none { it.category == DataQualityCategory.PRODUCT && it.argument == identity })
            tap("quality_category_DAY"); tap("quality_open_day:$day")
            waitTag("day_ENERGY")
            compose.onNodeWithTag("day_ENERGY").performScrollTo().assertTextContains("Unbekannt")
            compose.onNodeWithTag("day_status").assertTextEquals("Erfassung vollständig bestätigt")
            assertEquals(day, store.dayNutrition(day).date)
            tap("workspace_back")
            compose.activityRule.scenario.recreate(); waitTag("quality_issue_day:$day")
            assertEquals(afterSave, db.foodDao().operationCount())
            assertEquals(batchesBefore, db.foodDao().planningBatches())
            assertEquals(authBefore, db.healthDao().state("com.sec.android.app.shealth"))
            assertEquals(healthBefore, db.healthDao().history("com.sec.android.app.shealth"))
            assertEquals(bodyBefore, db.bodyDao().versions())
            assertEquals(trainingBefore, db.manualWorkoutDao().versions())
            val reopened = Room.databaseBuilder(target, FoodDatabase::class.java, FoodDatabase.TEST_DATABASE_NAME)
                .addMigrations(FoodMigrations.MIGRATION_11_12, FoodMigrations.MIGRATION_12_13, FoodMigrations.MIGRATION_13_14, FoodMigrations.MIGRATION_14_15, FoodMigrations.MIGRATION_15_16, FoodMigrations.MIGRATION_16_17).build()
            try {
                assertEquals(fresh, reopened.foodDao().latestVersion(identity))
                assertEquals(db.foodDao().version(old), reopened.foodDao().version(old))
                assertEquals(store.dataQuality().first(), FoodStore(reopened).dataQuality().first())
            } finally { reopened.close() }
            assertNull(connectivity.activeNetwork)
        } catch (failure: Throwable) {
            captureDeviceFailureEvidence("data-quality")
            throw failure
        } finally {
            if (db.foodDao().reversal("$token-meal") == null) store.reverse("$token-cleanup", ReversalInput("$token-meal", AppCalendar.today().toString(), "Synthetische Fixture bereinigen"), true)
            if (db.foodDao().scanResolution(scan) == null) store.discardReceiptScan("$token-discard", scan, "Synthetischer Test beendet", true)
        }
    }
}
