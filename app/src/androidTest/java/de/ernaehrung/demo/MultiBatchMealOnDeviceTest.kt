package de.ernaehrung.demo

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.ernaehrung.demo.data.local.*
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Default app UI, live FEFO proposal invalidation, atomic stock meal, restart. */
@RunWith(AndroidJUnit4::class)
class MultiBatchMealOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun unlockFixture() = prepareUnlockedTestDevice()
    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    @Test fun preciseMealUsesHistoricallyReviewedBatchAndLocationAfterAClockEdit() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val fixture = timedFefoFixture(db)
        val day = fixture.day.toString()
        val dao = db.foodDao()
        val before = dao.operationCount()
        val mealsBefore = dao.activeMeals(day).size
        compose.onNodeWithTag("workspace_go_NUTRITION").performScrollTo().performClick()
        val dayInput = compose.onNodeWithTag("nutrition_day_input", useUnmergedTree = true)
        dayInput.performScrollTo().performTextReplacement(day)
        finishDeviceTextEditing(compose)
        dayInput.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(day)))
        tap("Tag anzeigen")
        compose.waitUntil(25_000) { compose.onAllNodesWithTag("nutrition_applied_day_$day").fetchSemanticsNodes().size == 1 }
        tap("Tatsächlichen Verzehr erfassen")
        tap("Bestand nach FEFO")
        compose.onNodeWithTag("Verzehr-Artikelversion").performScrollTo().performClick()
        compose.onNodeWithTag("choose_${fixture.version}").performScrollTo().performClick()
        compose.onNodeWithText("Mahlzeit / Beschreibung").performScrollTo().performTextReplacement("Frühstück")
        compose.onNodeWithText("Gegessene Menge in g").performScrollTo().performTextReplacement("25")
        compose.onNodeWithTag("meal_fefo_${fixture.late}").assertTextContains("25 g", substring = true)
        tap("Tatsächlich gegessen · lokal speichern")
        tap("Verzehrzeit und Erfassungsqualität")
        val time = compose.onNodeWithTag("meal_time_input")
        time.performScrollTo().performTextReplacement("09:00")
        compose.waitUntil(25_000) { compose.onAllNodesWithTag("meal_fefo_${fixture.older}").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("meal_fefo_${fixture.older}").assertTextContains("Speisekammer", substring = true)
        compose.onNodeWithText("Verbrauchsdatum: ${fixture.day.plusDays(3)} · MHD: unbekannt").assertExists()
        compose.onNodeWithTag("meal_fefo_limit_${fixture.late}").assertTextContains("Zugang erst nach der Verzehrzeit", substring = true)
        compose.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertIsOff()
        time.performScrollTo().performTextReplacement("25:99")
        compose.onNodeWithTag("Verzehr lokal buchen").assertIsNotEnabled()
        assertEquals(before, dao.operationCount())
        time.performScrollTo().performTextReplacement("09:00")
        compose.waitUntil(25_000) { compose.onAllNodesWithTag("meal_fefo_${fixture.older}").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertIsOff()
        tap("Tatsächlich gegessen · lokal speichern")
        tap("Verzehr lokal buchen")
        compose.waitUntil(25_000) {
            runCatching { compose.onNodeWithTag("active_meal_count").assertTextContains("${mealsBefore + 1} aktive", substring = true); true }.getOrDefault(false)
        }
        fixture.assertRecorded(db, before)
    }

    @Test fun changedFefoAllocationsNeedNewGestureAndCommitOnlyOneMealAcrossThreeBatches() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val key = "fefo-device-" + UUID.randomUUID()
        val day = AppCalendar.today()
        val activeBefore = db.foodDao().activeConsumptionCount()
        val dayBefore = store.dayNutrition(day.toString()).meals.size
        val purchasesBefore = db.foodDao().purchases().size
        val version = store.rememberProduct(key, ProductInput("Gerätetest FEFO Reis",
            source = Source.USER, quality = Quality.CONFIRMED, energyKcal = 100.0))
        val location = store.addLocation("$key-location", "FEFO Vorrat", true)
        val early = store.receive("$key-early", BatchInput(version, location, 40_000L,
            day.toString(), useBy = day.plusDays(1).toString(), release = ReleaseStatus.RELEASED), true)
        val later = store.receive("$key-later", BatchInput(version, location, 60_000L,
            day.toString(), useBy = day.plusDays(3).toString(), release = ReleaseStatus.RELEASED), true)
        compose.onNodeWithTag("workspace_go_NUTRITION").performScrollTo().performClick()
        compose.waitUntil(25_000) {
            compose.onAllNodesWithText("Tatsächlichen Verzehr erfassen").fetchSemanticsNodes().isNotEmpty()
        }
        tap("Tatsächlichen Verzehr erfassen")
        compose.onNodeWithTag("meal_source_Bestand nach FEFO").performScrollTo().performClick()
        compose.onNodeWithTag("Verzehr-Artikelversion").performScrollTo().performClick()
        compose.waitUntil(25_000) {
            compose.onAllNodesWithTag("choose_$version").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("choose_$version").performScrollTo().performClick()
        compose.onNodeWithText("Mahlzeit / Beschreibung").performScrollTo().performTextReplacement("FEFO Gerätemahlzeit")
        compose.onNodeWithText("Gegessene Menge in g").performScrollTo().performTextReplacement("100")
        compose.onNodeWithTag("meal_fefo_$early").assertTextContains("40 g", substring = true)
        compose.onNodeWithTag("meal_fefo_$later").assertTextContains("60 g", substring = true)
        assertEquals(activeBefore, db.foodDao().activeConsumptionCount())
        tap("Tatsächlich gegessen · lokal speichern")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("workspace_page_NUTRITION").assertExists()
        tap("Tatsächlichen Verzehr erfassen")
        compose.onNodeWithText("Tatsächlich gegessen · lokal speichern").performScrollTo().assertIsOff()
        tap("Tatsächlich gegessen · lokal speichern")
        val newest = store.receive("$key-newest", BatchInput(version, location, 20_000L,
            day.toString(), useBy = day.toString(), release = ReleaseStatus.RELEASED), true)
        compose.waitUntil(25_000) {
            runCatching { compose.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertIsOff(); true }.getOrDefault(false)
        }
        val operations = db.foodDao().operationCount()
        tap("Verzehr lokal buchen")
        compose.waitUntil(25_000) {
            compose.onAllNodesWithText("Tatsächlichen Verzehr bestätigen.", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(operations, db.foodDao().operationCount())
        tap("Tatsächlich gegessen · lokal speichern")
        tap("Verzehr lokal buchen")
        compose.waitUntil(25_000) {
            runCatching { compose.onNodeWithTag("active_meal_count")
                .assertTextContains("${dayBefore + 1} aktive", substring = true); true }.getOrDefault(false)
        }
        assertEquals(activeBefore + 1, db.foodDao().activeConsumptionCount())
        assertEquals(purchasesBefore, db.foodDao().purchases().size)
        assertEquals(0L, db.foodDao().balance(newest))
        assertEquals(0L, db.foodDao().balance(early))
        assertEquals(20_000L, db.foodDao().balance(later))
        val meal = store.dayNutrition(day.toString()).meals.single { it.event.productVersionId == version }
        assertEquals(100.0, requireNotNull(meal.nutrition[Nutrient.ENERGY].knownAmount).toDouble(), 0.0001)
        assertNull(meal.nutrition[Nutrient.PROTEIN].knownAmount)
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("workspace_page_NUTRITION").assertExists()
        assertEquals(meal.event.id, store.consume(meal.event.operationId,
            ConsumptionInput(version, day.toString(), "FEFO Gerätemahlzeit", 100_000L,
                listOf(Allocation(newest, 20_000L), Allocation(early, 40_000L), Allocation(later, 40_000L))), true))
        assertEquals(operations + 1, db.foodDao().operationCount())
        assertEquals(activeBefore + 1, db.foodDao().activeConsumptionCount())
    }
}

internal data class TimedFefoFixture(val day: LocalDate, val product: String, val version: String, val older: String,
    val late: String, val reserve: String) {
    suspend fun assertRecorded(db: FoodDatabase, operationsBefore: Int) {
        val dao = db.foodDao()
        val meal = dao.activeMeals(day.toString()).single { it.productVersionId == version }
        assertEquals(day.atTime(9, 0).atZone(ZoneId.of("Europe/Berlin")).toInstant().toEpochMilli(), meal.occurredAt)
        assertEquals(25_000L, meal.amount)
        assertEquals(operationsBefore + 1, dao.operationCount())
        val movement = dao.movements(meal.operationId).single()
        assertEquals(older, movement.batchId)
        assertEquals(-25_000L, movement.delta)
        assertEquals(75_000L, dao.balance(older))
        assertEquals(100_000L, dao.balance(late))
        assertEquals(100_000L, dao.balance(reserve))
    }
}

internal suspend fun timedFefoFixture(db: FoodDatabase): TimedFefoFixture {
    val day = AppCalendar.today().minusDays(1)
    fun at(hour: Int) = day.atTime(hour, 0).atZone(ZoneId.of("Europe/Berlin")).toInstant().toEpochMilli()
    val key = "timed-fefo-${UUID.randomUUID()}"
    var clock = at(8)
    val store = FoodStore(db) { clock }
    val name = "Zeitgeprüfter Reis"
    val version = store.rememberProduct(key, ProductInput(name))
    val location = store.addLocation("$key-location", "Speisekammer", true)
    suspend fun receive(id: String, days: Long) = store.receive("$key-$id", BatchInput(version, location, 100_000,
        day.toString(), useBy = day.plusDays(days).toString(), release = ReleaseStatus.RELEASED), true)
    val older = receive("older", 3)
    val reserve = receive("reserve", 5)
    clock = at(11)
    val late = receive("late", 2)
    store.reviewBatch("$key-expiry", BatchReviewInput(older, null, day.toString(), null, day.plusDays(6).toString(),
        null, null, ReleaseStatus.RELEASED, "Geprüft", "Spätere Prüfung", true), true)
    store.reviewStorageLocation("$key-name", StorageLocationReviewInput(location, null, null, "Keller", true,
        "Spätere Umbenennung"), true)
    return TimedFefoFixture(day, name, version, older, late, reserve)
}
