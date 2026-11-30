package de.ernaehrung.demo

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.screens.LocalDataContent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FefoMealUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun tap(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()

    private fun openEditor(models: ViewModelStore, store: FoodStore): LocalDataViewModel {
        val model = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LocalDataViewModel(store) as T
        })[LocalDataViewModel::class.java]
        rule.runOnUiThread { rule.activity.setContent { DemoTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) { LocalDataContent(model, "Ernährung") }
        } } }
        return model
    }

    @Test fun preciseMealTimeReplacesTheDateOnlyProposalAndRequiresNewConsent() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(rule.activity.applicationContext, FoodDatabase::class.java).build()
        val models = ViewModelStore()
        try {
            val day = AppCalendar.today().minusDays(1)
            fun at(hour: Int) = day.atTime(hour, 0).atZone(java.time.ZoneId.of("Europe/Berlin")).toInstant().toEpochMilli()
            var clock = at(8)
            val store = FoodStore(db) { clock }
            val version = store.rememberProduct("timed-product", ProductInput("Reis"))
            val location = store.addLocation("timed-location", "Speisekammer", true)
            val older = store.receive("older", BatchInput(version, location, 100_000, day.toString(),
                useBy = day.plusDays(2).toString(), release = ReleaseStatus.RELEASED), true)
            val reserve = store.receive("reserve", BatchInput(version, location, 100_000, day.toString(),
                useBy = day.plusDays(4).toString(), release = ReleaseStatus.RELEASED), true)
            clock = at(11)
            val late = store.receive("late", BatchInput(version, location, 100_000, day.toString(),
                useBy = day.plusDays(1).toString(), release = ReleaseStatus.RELEASED), true)
            store.reviewBatch("new-expiry", BatchReviewInput(older, null, day.toString(), null,
                day.plusDays(5).toString(), null, null, ReleaseStatus.RELEASED, "Geprüft", "Spätere Prüfung", true), true)
            store.reviewStorageLocation("new-name", StorageLocationReviewInput(location, null, null,
                "Keller", true, "Spätere Umbenennung"), true)
            clock = at(13)
            val model = openEditor(models, store)
            model.showDay(day.toString())
            rule.waitUntil(25_000) {
                rule.onAllNodesWithTag("nutrition_applied_day_$day").fetchSemanticsNodes().isNotEmpty() &&
                    model.state.value.batches.size == 3
            }
            tap("Tatsächlichen Verzehr erfassen")
            tap("Bestand nach FEFO")
            rule.onNodeWithTag("Verzehr-Artikelversion").performScrollTo().performClick()
            rule.onNodeWithTag("choose_$version").performScrollTo().performClick()
            rule.onNodeWithText("Mahlzeit / Beschreibung").performScrollTo().performTextReplacement("Frühstück")
            rule.onNodeWithText("Gegessene Menge in g").performScrollTo().performTextReplacement("25")
            rule.onNodeWithTag("meal_fefo_$late").assertTextContains("25 g", substring = true)
            tap("Tatsächlich gegessen · lokal speichern")
            tap("Verzehrzeit und Erfassungsqualität")
            val time = rule.onNodeWithTag("meal_time_input")
            time.performScrollTo().performTextReplacement("09:00")
            rule.waitUntil(25_000) { rule.onAllNodesWithTag("meal_fefo_$older").fetchSemanticsNodes().size == 1 }
            rule.onNodeWithTag("meal_fefo_$older").assertTextContains("Speisekammer", substring = true)
            rule.onNodeWithText("Verbrauchsdatum: ${day.plusDays(2)} · MHD: unbekannt").assertExists()
            rule.onNodeWithTag("meal_fefo_$late").assertDoesNotExist()
            rule.onNodeWithTag("meal_fefo_limit_$late").assertTextContains("Zugang erst nach der Verzehrzeit", substring = true)
            rule.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertIsOff()
            tap("Tatsächlich gegessen · lokal speichern")
            time.performScrollTo().performTextReplacement("25:99")
            rule.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertDoesNotExist()
            rule.onNodeWithText("Verzehr lokal buchen").assertIsNotEnabled()
            assertEquals(0, db.foodDao().consumptionCount())
            time.performScrollTo().performTextReplacement("09:00")
            rule.waitUntil(25_000) { rule.onAllNodesWithTag("meal_fefo_$older").fetchSemanticsNodes().size == 1 }
            rule.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertIsOff()
            tap("Tatsächlich gegessen · lokal speichern")
            rule.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertIsOn()
            rule.onNodeWithTag("Verzehr lokal buchen").performScrollTo().assertIsEnabled().performClick()
            rule.waitUntil(25_000) { rule.waitForIdle(); model.saveState.value.message != null }
            assertTrue(model.saveState.value.message, model.saveState.value.succeeded)
            rule.waitUntil(25_000) {
                runCatching { rule.onNodeWithTag("active_meal_count").assertTextContains("1 aktive", substring = true); true }.getOrDefault(false)
            }
            assertEquals(at(9), db.foodDao().activeMeals(day.toString()).single().occurredAt)
            assertEquals(75_000L, db.foodDao().balance(older))
            assertEquals(100_000L, db.foodDao().balance(late))
            assertEquals(100_000L, db.foodDao().balance(reserve))
        } finally {
            rule.runOnUiThread { models.clear() }
            db.close()
        }
    }

    @Test fun changedFefoProposalNeedsFreshConsentThenOneMealConsumesAllAllocationsAtomically() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(rule.activity.applicationContext, FoodDatabase::class.java).build()
        val models = ViewModelStore()
        try {
            val store = FoodStore(db)
            val day = AppCalendar.today()
            val version = store.rememberProduct("fefo-rice", ProductInput("FEFO Reis",
                source = Source.USER, quality = Quality.CONFIRMED, energyKcal = 100.0))
            val location = store.addLocation("fefo-location", "Vorrat", true)
            val early = store.receive("fefo-early", BatchInput(version, location, 40_000L,
                day.toString(), useBy = day.plusDays(1).toString(), release = ReleaseStatus.RELEASED), true)
            val later = store.receive("fefo-later", BatchInput(version, location, 60_000L,
                day.toString(), useBy = day.plusDays(3).toString(), release = ReleaseStatus.RELEASED), true)
            val model = openEditor(models, store)
            rule.waitUntil(25_000) {
                // The independently loaded day panel changes the layout above
                // this fold. Click only after that actual report and the stock
                // snapshot have reached the UI, not during the loading shift.
                rule.onAllNodesWithTag("nutrition_applied_day_$day").fetchSemanticsNodes().isNotEmpty() &&
                    model.state.value.versions.any { it.id == version } &&
                    model.state.value.batches.any { it.batch.id == early } &&
                    model.state.value.batches.any { it.batch.id == later }
            }
            tap("Tatsächlichen Verzehr erfassen")
            rule.waitUntil(25_000) {
                rule.onAllNodesWithTag("meal_source_Bestand nach FEFO").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("meal_source_Bestand nach FEFO").performScrollTo().performClick()
            rule.onNodeWithTag("Verzehr-Artikelversion").performScrollTo().performClick()
            rule.onNodeWithTag("choose_$version").performScrollTo().performClick()
            rule.onNodeWithText("Mahlzeit / Beschreibung").performScrollTo().performTextReplacement("FEFO Mahlzeit")
            rule.onNodeWithText("Gegessene Menge in g").performScrollTo().performTextReplacement("100")
            rule.onNodeWithTag("meal_fefo_$early").assertTextContains("40 g", substring = true)
            rule.onNodeWithTag("meal_fefo_$later").assertTextContains("60 g", substring = true)
            assertEquals(0, db.foodDao().consumptionCount())
            tap("Tatsächlich gegessen · lokal speichern")
            rule.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertIsOn()
            // A newer, earlier-expiring batch changes the actual proposed plan.
            val newest = store.receive("fefo-newest", BatchInput(version, location, 20_000L,
                day.toString(), useBy = day.toString(), release = ReleaseStatus.RELEASED), true)
            rule.waitUntil(25_000) {
                runCatching { rule.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertIsOff(); true }.getOrDefault(false)
            }
            val baseline = db.foodDao().operationCount()
            tap("Verzehr lokal buchen")
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Tatsächlichen Verzehr bestätigen.", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertFalse(model.saveState.value.succeeded)
            assertEquals(baseline, db.foodDao().operationCount())
            assertEquals(0, db.foodDao().consumptionCount())
            tap("Tatsächlich gegessen · lokal speichern")
            tap("Verzehr lokal buchen")
            rule.waitUntil(25_000) {
                runCatching { rule.onNodeWithTag("active_meal_count").assertTextContains("1 aktive", substring = true); true }.getOrDefault(false)
            }
            assertEquals(0L, db.foodDao().balance(newest))
            assertEquals(0L, db.foodDao().balance(early))
            assertEquals(20_000L, db.foodDao().balance(later))
            val meal = db.foodDao().activeMeals(day.toString()).single()
            assertEquals(1, db.foodDao().activeConsumptionCount())
            assertTrue(db.foodDao().purchases().isEmpty())
            val nutrition = store.dayNutrition(day.toString()).totals
            assertEquals(100.0, requireNotNull(nutrition[Nutrient.ENERGY].knownAmount).toDouble(), 0.0001)
            assertNull(nutrition[Nutrient.PROTEIN].knownAmount)
            val input = ConsumptionInput(version, day.toString(), "FEFO Mahlzeit", 100_000L,
                listOf(Allocation(newest, 20_000L), Allocation(early, 40_000L), Allocation(later, 40_000L)))
            assertEquals(meal.id, store.consume(meal.operationId, input, true))
            assertEquals(baseline + 1, db.foodDao().operationCount())
            store.reverse("fefo-undo", ReversalInput(meal.operationId, day.toString(), "Geprüfte Testkorrektur"), true)
            assertEquals(20_000L, db.foodDao().balance(newest))
            assertEquals(40_000L, db.foodDao().balance(early))
            assertEquals(60_000L, db.foodDao().balance(later))
            assertEquals(0, db.foodDao().activeConsumptionCount())
        } finally {
            rule.runOnUiThread { rule.activity.setContent {}; models.clear() }
            db.close()
        }
    }
}
