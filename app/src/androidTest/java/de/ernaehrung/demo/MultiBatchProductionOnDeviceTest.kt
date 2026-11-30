package de.ernaehrung.demo

import android.content.Context
import android.os.Build
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.util.UUID
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class MultiBatchProductionOnDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Before fun unlockFixture() = prepareUnlockedTestDevice()
    private fun finishEditing() = finishDeviceTextEditing(rule)
    private fun waitTag(tag: String) = rule.waitUntil(25_000) {
        rule.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
    }
    private fun tap(text: String) {
        finishEditing()
        rule.waitUntil(25_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithText(text).performScrollTo().performClick()
    }
    private fun choose(label: String, id: String) {
        finishEditing()
        waitTag(label)
        rule.onNodeWithTag(label).performScrollTo().performClick()
        waitTag("choose_$id")
        rule.onNodeWithTag("choose_$id").performScrollTo().performClick()
    }
    private fun field(label: String, value: String) =
        rule.onNodeWithText(label).performScrollTo().performTextReplacement(value)
    private fun saved() = rule.waitUntil(25_000) {
        rule.onAllNodesWithText("Neuen Vorgang beginnen").fetchSemanticsNodes().isNotEmpty()
    }

    /** §11: normal app route, planned yield is not an actual booking, and
     * a verified physical capacity basis survives the actual atomic event. */
    @Test fun plannedYieldRemainsSeparateFromActualProductionAndConfirmedContainerCapacity() = runBlocking {
        assertTrue("Requires a disposable emulator", Build.FINGERPRINT.contains("generic") ||
            Build.MODEL.contains("sdk_gphone"))
        val db = FoodDatabase.localSandbox(rule.activity.applicationContext)
        val dao = db.foodDao()
        val store = FoodStore(db)
        val fixture = "meal-prep-capacity-" + UUID.randomUUID()
        val day = AppCalendar.today()
        val date = day.toString()
        val mealsBefore = dao.activeConsumptionCount()
        val version = store.rememberProduct("$fixture-product", ProductInput("Synthetisches Gemüse $fixture",
            source = Source.USER, quality = Quality.CONFIRMED))
        val location = store.addLocation("$fixture-location", "Synthetischer Kühlort $fixture", true)
        val early = store.receive("$fixture-early", BatchInput(version, location, 40_000L, date,
            useBy = day.plusDays(1).toString(), release = ReleaseStatus.RELEASED), true)
        val late = store.receive("$fixture-late", BatchInput(version, location, 110_000L, date,
            useBy = day.plusDays(3).toString(), release = ReleaseStatus.RELEASED), true)
        val recipe = store.saveRecipe("$fixture-recipe", RecipeInput("Synthetischer Ansatz $fixture", 3_000L,
            listOf(RecipeItemInput(version, 150_000L)), "Zubereitung"))
        val capacity = store.reviewStorageCapacity("$fixture-capacity", StorageCapacityInput(location, null,
            2_000L, 500L, "4,000", "Synthetische physische Kapazitätsprüfung"), true)
        val plan = store.savePlan("$fixture-plan", PlanInput("Drei Portionen $fixture", date, date,
            listOf(PlanEntryInput("cook", date, PlanKind.PREPARATION, recipeVersionId = recipe,
                amount = 3_000L, unit = BaseUnit.PORTION, label = "Zwei Behälter am geprüften Kühlort geplant")),
            "Plan ist keine tatsächliche Herstellung"))
        val plannedEntry = dao.allPlannedEntries().single { it.planId == plan }
        val before = dao.operationCount()
        assertEquals(3_000L, plannedEntry.amount)
        assertEquals(40_000L, dao.balance(early))
        assertEquals(110_000L, dao.balance(late))
        assertEquals(mealsBefore, dao.activeConsumptionCount())
        assertTrue(dao.observeOperations().first().none { dao.production(it.operation.id)?.recipeVersionId == recipe })
        val note = "Zwei geschlossene Behälter mit zusammen 700 ml zusätzlichem Außenvolumen; Bedingungen geprüft"
        val deviation = "Tatsächlich zwei statt drei geplante Portionen"
        val expiry = day.plusDays(1).toString()
        try {
            rule.onNodeWithTag("workspace_go_KITCHEN").performScrollTo().performClick()
            tap("Tatsächliche Herstellung buchen")
            choose("Rezept für Herstellung", recipe)
            field("Tatsächlich hergestellte Portionen", "2")
            field("Herstellungsdatum JJJJ-MM-TT", date)
            finishEditing()
            rule.onNodeWithTag("production_source_Chargen nach FEFO vorschlagen").performScrollTo().performClick()
            waitTag("production_fefo_$early")
            waitTag("production_fefo_$late")
            rule.onNodeWithTag("production_fefo_$early").assertTextContains("40 g", substring = true)
            rule.onNodeWithTag("production_fefo_$late").assertTextContains("60 g", substring = true)
            choose("Fertigportionen lagern in", location)
            tap("Platz, Behälter und geeignete Lagerbedingungen tatsächlich geprüft")
            tap("Herstellung an strukturierte physische Kapazitätsprüfung binden")
            waitTag("production_capacity_free")
            rule.onNodeWithTag("production_capacity_free").performScrollTo().assertTextContains("1500 ml", substring = true)
            field("Zusätzliches Behälter-Außenvolumen · ganze ml", "1501")
            tap("Diese Kapazitätsfassung aktuell vor Ort geprüft und zusätzliches Außenvolumen bestätigen")
            // The negative must fail even with the other explicit check set,
            // so a missing capacity comparison cannot hide behind the checkbox.
            rule.onNodeWithText("Zusätzliche Behälter überschreiten den bestätigten freien Platz.")
                .performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Diese Kapazitätsfassung aktuell vor Ort geprüft und zusätzliches Außenvolumen bestätigen")
                .performScrollTo().assertIsOn()
            rule.onNodeWithText("Herstellung buchen").performScrollTo().assertIsNotEnabled()
            assertEquals(before, dao.operationCount())
            assertEquals(capacity, db.storageCapacityDao().latest(location)?.id)
            field("Zusätzliches Behälter-Außenvolumen · ganze ml", "700")
            rule.onNodeWithText("Diese Kapazitätsfassung aktuell vor Ort geprüft und zusätzliches Außenvolumen bestätigen")
                .performScrollTo().assertIsOff()
            field("Geprüfte Lagerbedingungen und Platz beschreiben", note)
            field("Abweichungen von Rezeptmengen oder Ausbeute · falls nötig", deviation)
            field("Verbrauchsdatum der Portionen · optional", expiry)
            tap("Diese Kapazitätsfassung aktuell vor Ort geprüft und zusätzliches Außenvolumen bestätigen")
            tap("Fertigportionen für diesen Test ausdrücklich freigeben")
            tap("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen")
            tap("Herstellung buchen")
            saved()
            val operation = dao.observeOperations().first().single {
                dao.production(it.operation.id)?.recipeVersionId == recipe
            }.operation
            val produced = requireNotNull(dao.production(operation.id))
            val output = produced.outputBatchId
            assertEquals(2_000L, produced.actualPortions)
            assertEquals(date, produced.producedOn)
            assertEquals(note, produced.storageNote)
            assertEquals(deviation, produced.deviationNote)
            assertEquals(expiry, dao.batch(output)?.useBy)
            assertEquals(3_000L, dao.plannedEntry(plannedEntry.id)?.amount)
            assertEquals(mapOf(early to -40_000L, late to -60_000L, output to 2_000L),
                dao.movements(operation.id).associate { it.batchId to it.delta })
            assertEquals(0L, dao.balance(early)); assertEquals(50_000L, dao.balance(late))
            assertEquals(2_000L, dao.balance(output))
            assertEquals(mealsBefore, dao.activeConsumptionCount())
            val current = requireNotNull(db.storageCapacityDao().latest(location))
            assertEquals(capacity, current.previousId)
            assertEquals(1_200L, current.occupiedMl)
            assertEquals(700L, current.addedOuterVolumeMl)
            assertEquals(operation.id, current.operationId)
            val retry = ProductionInput(recipe, 2_000L, listOf(Allocation(early, 40_000L),
                Allocation(late, 60_000L)), location, date, true, note, ReleaseStatus.RELEASED,
                deviationNote = deviation, useBy = expiry,
                capacityEvidence = ProductionCapacityEvidence(capacity, 700L, true))
            assertEquals(output, store.produce(operation.id, retry, true))
            assertEquals(before + 1, dao.operationCount())
            assertEquals(current, db.storageCapacityDao().latest(location))
            rule.activityRule.scenario.recreate()
            assertEquals(2_000L, dao.balance(output))
            assertEquals(plannedEntry, dao.plannedEntry(plannedEntry.id))
            assertEquals(mealsBefore, dao.activeConsumptionCount())
        } catch (failure: Throwable) {
            captureDeviceFailureEvidence("meal-prep-plan-capacity")
            throw failure
        }
    }

    @Test fun fefoRecipeManufacturingRevokesStaleConsentAndEatingRequiresASeparateExplicitEvent() = runBlocking {
        val db = FoodDatabase.localSandbox(rule.activity.applicationContext)
        val fixture = "fefo-production-" + UUID.randomUUID()
        val mealsBefore = db.foodDao().activeConsumptionCount()
        val purchasesBefore = db.foodDao().purchases().size
        val store = FoodStore(db)
        val day = AppCalendar.today()
        val version = store.rememberProduct("$fixture-rice", ProductInput("FEFO Reis",
            source = Source.USER, quality = Quality.CONFIRMED, energyKcal = 100.0))
        val location = store.addLocation("$fixture-pantry", "Vorrat", true)
        val early = store.receive("$fixture-early", BatchInput(version, location, 40_000L,
            day.toString(), useBy = day.plusDays(1).toString(), release = ReleaseStatus.RELEASED), true)
        val later = store.receive("$fixture-later", BatchInput(version, location, 60_000L,
            day.toString(), useBy = day.plusDays(3).toString(), release = ReleaseStatus.RELEASED), true)
        val recipe = store.saveRecipe("$fixture-recipe", RecipeInput("FEFO Testgericht", 2_000L,
            listOf(RecipeItemInput(version, 100_000L)), "Kochen"))
        try {
            rule.onNodeWithTag("workspace_go_KITCHEN").performScrollTo().performClick()
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Tatsächliche Herstellung buchen").fetchSemanticsNodes().isNotEmpty()
            }
            tap("Tatsächliche Herstellung buchen")
            choose("Rezept für Herstellung", recipe)
            field("Tatsächlich hergestellte Portionen", "2")
            finishEditing()
            rule.onNodeWithTag("production_source_Chargen nach FEFO vorschlagen").performScrollTo().performClick()
            rule.onNodeWithTag("production_source_Chargen nach FEFO vorschlagen").assertIsSelected()
            // A source-mode click is not yet a rendered, Room-backed proposal.
            // Await its actual allocations; do not retry a save or consent action.
            waitTag("production_fefo_$early")
            waitTag("production_fefo_$later")
            rule.onNodeWithTag("production_fefo_$early").assertTextContains("40 g", substring = true)
            rule.onNodeWithTag("production_fefo_$later").assertTextContains("60 g", substring = true)
            assertEquals(mealsBefore, db.foodDao().activeConsumptionCount())
            assertTrue(db.foodDao().observeOperations().first().none { db.foodDao().production(it.operation.id)?.recipeVersionId == recipe })
            choose("Fertigportionen lagern in", location)
            tap("Platz, Behälter und geeignete Lagerbedingungen tatsächlich geprüft")
            field("Geprüfte Lagerbedingungen und Platz beschreiben", "Zwei geschlossene Behälter und geeigneter Lagerplatz geprüft")
            tap("Fertigportionen für diesen Test ausdrücklich freigeben")
            tap("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen")
            rule.activityRule.scenario.recreate()
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Tatsächliche Herstellung buchen").fetchSemanticsNodes().isNotEmpty()
            }
            tap("Tatsächliche Herstellung buchen")
            rule.onNodeWithText("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen").assertIsOff()
            // A restart never replays physical storage/release approval. Read
            // the retained facts and perform both real, fresh user gestures.
            rule.onNodeWithText("Platz, Behälter und geeignete Lagerbedingungen tatsächlich geprüft").assertIsOff()
            rule.onNodeWithText("Fertigportionen für diesen Test ausdrücklich freigeben").assertIsOff()
            tap("Platz, Behälter und geeignete Lagerbedingungen tatsächlich geprüft")
            tap("Fertigportionen für diesen Test ausdrücklich freigeben")
            tap("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen")
            val newest = store.receive("$fixture-newest", BatchInput(version, location, 20_000L,
                day.toString(), useBy = day.toString(), release = ReleaseStatus.RELEASED), true)
            rule.waitUntil(25_000) {
                runCatching { rule.onNodeWithText("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen")
                    .assertIsOff(); true }.getOrDefault(false)
            }
            val baseline = db.foodDao().operationCount()
            tap("Herstellung buchen")
            rule.waitUntil(25_000) {
                rule.onAllNodesWithText("Tatsächliche Herstellung ausdrücklich bestätigen.", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(baseline, db.foodDao().operationCount())
            tap("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen")
            tap("Herstellung buchen")
            saved()
            val operation = db.foodDao().observeOperations().first().single { db.foodDao().production(it.operation.id)?.recipeVersionId == recipe }.operation
            val output = operation.resultId
            assertEquals(mealsBefore, db.foodDao().activeConsumptionCount())
            assertEquals(purchasesBefore, db.foodDao().purchases().size)
            assertEquals(2_000L, db.foodDao().balance(output))
            assertEquals(0L, db.foodDao().balance(newest))
            assertEquals(0L, db.foodDao().balance(early))
            assertEquals(20_000L, db.foodDao().balance(later))
            val retry = ProductionInput(recipe, 2_000L,
                listOf(Allocation(newest, 20_000L), Allocation(early, 40_000L), Allocation(later, 40_000L)),
                location, day.toString(), true, "Zwei geschlossene Behälter und geeigneter Lagerplatz geprüft", ReleaseStatus.RELEASED)
            assertEquals(output, store.produce(operation.id, retry, true))
            assertEquals(baseline + 1, db.foodDao().operationCount())
            tap("Neuen Vorgang beginnen")
            tap("Fertigportionen separat verzehren")
            tap("Charge")
            rule.waitUntil(25_000) {
                rule.onAllNodes(hasText("FEFO Testgericht · $output") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().size == 1
            }
            rule.onNode(hasText("FEFO Testgericht · $output") and hasAnyAncestor(isPopup())).performClick()
            field("Verzehrmenge in Portion", "1")
            assertEquals(mealsBefore, db.foodDao().activeConsumptionCount())
            tap("Fertigportionen tatsächlich gegessen · ausdrücklich bestätigen")
            tap("Fertigportionen-Verzehr buchen")
            saved()
            assertEquals(mealsBefore + 1, db.foodDao().activeConsumptionCount())
            assertEquals(1_000L, db.foodDao().balance(output))
            val totals = store.dayNutrition(day.toString()).meals.single {
                it.event.productVersionId == requireNotNull(db.foodDao().batch(output)).versionId
            }.nutrition
            assertEquals(50.0, requireNotNull(totals[Nutrient.ENERGY].knownAmount).toDouble(), 0.0001)
            assertNull(totals[Nutrient.PROTEIN].knownAmount)
            rule.activityRule.scenario.recreate()
            rule.onNodeWithTag("workspace_page_KITCHEN").assertExists()
            assertEquals(mealsBefore + 1, db.foodDao().activeConsumptionCount())
        } catch (failure: Throwable) {
            captureDeviceFailureEvidence("production-fefo-flow")
            throw failure
        }
    }
}
