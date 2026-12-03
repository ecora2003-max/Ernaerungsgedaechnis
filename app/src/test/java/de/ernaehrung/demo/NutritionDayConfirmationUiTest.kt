package de.ernaehrung.demo

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.screens.mealOccurrence
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34],qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NutritionDayConfirmationUiTest {
    @get:Rule(order = 0) val database: org.junit.rules.TestRule = IsolatedWorkspaceDatabase()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private fun waitTag(tag: String) = compose.waitUntil(25_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
    private fun tag(tag: String) {
        waitTag(tag)
        val node = compose.onNodeWithTag(tag)
        if (tag != "confirm_day_status") node.performScrollTo()
        node.performClick()
    }
    private fun text(text: String) {
        compose.waitUntil(25_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(text).performScrollTo().performClick()
    }
    private fun day(date: String) {
        compose.onNodeWithTag("nutrition_day_input",useUnmergedTree = true).performScrollTo().performTextReplacement(date)
        tag("Tag anzeigen")
        waitTag("nutrition_applied_day_$date")
    }
    private fun openNutrition() {
        compose.onNodeWithTag("workspace_tab_MORE").performClick(); tag("workspace_go_NUTRITION"); waitTag("day_status")
    }

    @Test fun unknownRestaurantMealRequiresFreshConsentAndNeverCreatesAnArticleOrQuantity() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val date = "2020-04-13"
        openNutrition(); day(date); text("Tatsächlichen Verzehr erfassen")
        val consent = "Tatsächlich gegessen · lokal speichern"
        text(consent)
        text("Artikel unbekannt · ohne Zuordnung")
        compose.onNodeWithText(consent).assertIsOff()
        compose.onNodeWithText("Mahlzeit / Beschreibung").performScrollTo().performTextReplacement("Mittag im Restaurant")
        text(consent)
        compose.onNodeWithText("Gegessene Menge · optional").performScrollTo().performTextReplacement("125")
        compose.onNodeWithText(consent).assertIsOff()
        compose.onNodeWithTag("Verzehr lokal buchen").assertIsNotEnabled()
        tag("meal_reported_unit_ml")
        text(consent)
        compose.onNodeWithText("Gegessene Menge · optional").performScrollTo().performTextReplacement("")
        compose.onNodeWithText(consent).assertIsOff()
        tag("Verzehr lokal buchen")
        compose.waitUntil(25_000) {
            compose.onAllNodesWithText("Tatsächlichen Verzehr bestätigen.", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, db.foodDao().activeConsumptionCount())
        text(consent); tag("Verzehr lokal buchen")
        waitTag("day_meal_quality")
        val meal = store.dayNutrition(date).meals.single()
        assertNull(meal.event.productVersionId)
        assertNull(meal.event.amount)
        assertNull(meal.unit)
        compose.onNodeWithText("Kein Artikel zugeordnet").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("day_ENERGY").performScrollTo().assertIsDisplayed().assertTextContains("Unbekannt", substring = true)
        text("Weitere Tagesnährwerte & Datenqualität")
        compose.onNodeWithText("Für mindestens eine Mahlzeit ist kein Artikel zugeordnet.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mindestens eine Menge ist ungeklärt.").performScrollTo().assertIsDisplayed()
        assertTrue(db.foodDao().allVersions().isEmpty())
        assertTrue(db.foodDao().movements(meal.event.operationId).isEmpty())
    }

    @Test fun switchingTheActualDayWithdrawsManualMealApprovalAndFreshApprovalBooksOnlyThatDay() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext); val dao = db.foodDao(); val store = FoodStore(db)
        val version = store.rememberProduct("product",ProductInput("Synthetische Tageszutat",energyKcal = 0.0))
        val before = dao.operationCount(); val stock = dao.planningBatches()
        val first = "2020-04-09"; val second = "2020-04-10"
        openNutrition(); day(first); text("Tatsächlichen Verzehr erfassen")
        tag("Verzehr-Artikelversion"); tag("choose_$version")
        compose.onNodeWithText("Mahlzeit / Beschreibung").performScrollTo().performTextReplacement("Tatsächliche eigene Mahlzeit")
        compose.onNodeWithText("Gegessene Menge in g").performScrollTo().performTextReplacement("100")
        val approval = "Tatsächlich gegessen · lokal speichern"
        text(approval); compose.onNodeWithText(approval).assertIsOn()
        day(second)
        compose.waitUntil(25_000) { compose.onAllNodesWithText("Datum: $second. Einen anderen Tag oben auswählen.").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(approval).assertIsOff()
        tag("Verzehr lokal buchen")
        compose.waitUntil(25_000) { compose.onAllNodesWithText("Tatsächlichen Verzehr bestätigen.",substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before,dao.operationCount()); assertTrue(store.dayNutrition(first).meals.isEmpty()); assertTrue(store.dayNutrition(second).meals.isEmpty())
        text(approval)
        compose.activityRule.scenario.recreate(); waitTag("day_status"); text("Tatsächlichen Verzehr erfassen")
        compose.onNodeWithText(approval).assertIsOff()
        compose.onNode(hasText("Gegessene Menge in g") and hasSetTextAction()).assertTextContains("100")
        text(approval); tag("Verzehr lokal buchen")
        compose.waitUntil(25_000) { runBlocking { store.dayNutrition(second).meals.size == 1 } }
        val meal = store.dayNutrition(second).meals.single()
        assertEquals(second,meal.event.date); assertTrue(store.dayNutrition(first).meals.isEmpty())
        assertNull(meal.event.occurredAt); assertEquals(Quality.UNKNOWN, meal.event.quality)
        val untimedSummary = hasTestTag("day_meal_time") and hasText("Mahlzeiten ohne Uhrzeit: 1")
        compose.waitUntil(25_000) { compose.onAllNodes(untimedSummary).fetchSemanticsNodes().size == 1 }
        compose.onNode(untimedSummary).assertExists()
        assertEquals(before + 1,dao.operationCount()); assertEquals(stock,dao.planningBatches())
        assertEquals(meal.event.id,store.consume(meal.event.operationId,ConsumptionInput(version,second,"Tatsächliche eigene Mahlzeit",100_000L),true))
        assertEquals(before + 1,dao.operationCount())
    }

    @Test fun estimatedMealRetainsItsOwnQualityAndChosenBerlinOffsetSeparatelyFromTheProductLabel() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val version = store.rememberProduct("label", ProductInput("Etikettprodukt", energyKcal = 0.0, quality = Quality.CONFIRMED))
        val date = "2020-10-25"
        val approve = "Tatsächlich gegessen · lokal speichern"
        val before = db.foodDao().operationCount()
        openNutrition(); day(date); text("Tatsächlichen Verzehr erfassen")
        tag("Verzehr-Artikelversion"); tag("choose_$version")
        compose.onNodeWithText("Mahlzeit / Beschreibung").performScrollTo().performTextReplacement("Unterwegs")
        compose.onNodeWithText("Gegessene Menge in g").performScrollTo().performTextReplacement("100")
        text("Verzehrzeit und Erfassungsqualität")
        text(approve)
        tag("meal_quality_Geschätzt")
        compose.onNodeWithText(approve).assertIsOff()
        text(approve)
        compose.onNodeWithTag("meal_time_input").performScrollTo().performTextReplacement("02:30")
        compose.onNodeWithText(approve).assertIsOff()
        text(approve); tag("Verzehr lokal buchen")
        compose.waitUntil(25_000) {
            compose.onAllNodesWithText("Diese Uhrzeit kommt zweimal vor. UTC-Versatz ausdrücklich wählen.", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(before, db.foodDao().operationCount())
        tag("meal_offset_+01:00")
        compose.onNodeWithText(approve).assertIsOff()
        text(approve); tag("Verzehr lokal buchen")
        waitTag("day_meal_quality")
        compose.onNodeWithTag("day_meal_quality").assertTextContains("Geschätzt (1)", substring = true)
        compose.onNodeWithTag("day_meal_time").assertTextContains("ohne Uhrzeit: 0", substring = true)
        val report = store.dayNutrition(date)
        val meal = report.meals.single()
        assertEquals(Quality.ESTIMATED, meal.event.quality)
        assertEquals(Instant.parse("2020-10-25T01:30:00Z").toEpochMilli(), meal.event.occurredAt)
        assertEquals(setOf(Quality.CONFIRMED), meal.nutrition[Nutrient.ENERGY].qualities)
        assertEquals(0, report.totals[Nutrient.ENERGY].knownAmount!!.signum())
        assertNull(report.totals[Nutrient.PROTEIN].knownAmount)
        assertEquals(before + 1, db.foodDao().operationCount())
        assertTrue(db.foodDao().movements(meal.event.operationId).isEmpty())
    }

    @Test fun restoredOffsetBelongsToTheReviewedDayWhenTheActivityResumesWithADifferentDay() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val first = "2020-10-25"
        val second = "2021-10-31"
        val before = db.foodDao().operationCount()
        fun openDetails() {
            text("Tatsächlichen Verzehr erfassen")
            text("Verzehrzeit und Erfassungsqualität")
        }
        openNutrition(); day(first); openDetails()
        compose.onNodeWithTag("meal_time_input").performScrollTo().performTextReplacement("02:30")
        tag("meal_offset_+01:00")
        compose.activityRule.scenario.recreate()
        waitTag("nutrition_applied_day_$first"); openDetails()
        compose.onNodeWithTag("meal_offset_+01:00").assertIsSelected()

        // The stopped screen still has the first day's saved form while the
        // activity-owned model selects the second day before the new screen mounts.
        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.onActivity { ViewModelProvider(it)[LocalDataViewModel::class.java].showDay(second) }
        scenario.recreate()
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitTag("nutrition_applied_day_$second"); openDetails()
        compose.onNodeWithTag("meal_time_input").assertTextContains("02:30")
        compose.onNodeWithTag("meal_offset_+01:00").assertIsNotSelected()
        compose.onNodeWithTag("meal_offset_+02:00").assertIsNotSelected()
        compose.onNodeWithText("Tatsächlich gegessen · lokal speichern").assertIsOff()
        assertEquals(before, db.foodDao().operationCount())
    }

    @Test fun missingTimeNormallyStaysUnknownAndTheBerlinBoundaryNeverInventsAnInstant() {
        val now = Instant.parse("2020-10-25T01:45:00Z")
        assertNull(mealOccurrence("2020-10-25", "", null, now))
        assertEquals(Instant.parse("2020-10-25T00:30:00Z").toEpochMilli(),
            mealOccurrence("2020-10-25", "02:30", "+02:00", now))
        assertEquals(Instant.parse("2020-10-24T22:00:00Z").toEpochMilli(),
            mealOccurrence("2020-10-25", "00:00", null, now))
        for ((date, time, offset) in listOf(Triple("2020-03-29", "02:30", null), Triple("2020-10-25", "02:30", null),
                Triple("2020-10-25", "02:30", "+03:00"), Triple("2020-10-25", "02:50", "+01:00"),
                Triple("2020-10-25", "24:00", null), Triple("2020-10-26", "", null))) {
            assertThrows(IllegalArgumentException::class.java) { mealOccurrence(date, time, offset, now) }
        }
    }

    @Test fun pendingDayCompletionIsDiscardedOnRecreationAndEmptyCompleteDaysDoNotAcquireInventedNutrition() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext); val dao = db.foodDao(); val store = FoodStore(db)
        val before = dao.operationCount(); val date = "2020-04-10"
        openNutrition(); day(date); tag("Erfassung als vollständig bestätigen")
        text("Alle Mahlzeiten dieses Tages sind erfasst")
        compose.onNodeWithTag("confirm_day_status").assertIsEnabled()
        compose.activityRule.scenario.recreate(); waitTag("workspace_page_NUTRITION")
        compose.onNodeWithTag("day_status_dialog").assertDoesNotExist()
        waitTag("day_status"); assertEquals(before,dao.operationCount())
        assertEquals(DayStatus.OPEN,store.dayNutrition(date).status)
        tag("Erfassung als vollständig bestätigen")
        compose.onNodeWithText("Alle Mahlzeiten dieses Tages sind erfasst").assertIsOff()
        compose.onNodeWithTag("confirm_day_status").assertIsNotEnabled()
        text("Alle Mahlzeiten dieses Tages sind erfasst"); tag("confirm_day_status")
        compose.waitUntil(25_000) { runBlocking { store.dayNutrition(date).status == DayStatus.COMPLETE } }
        assertTrue(store.dayNutrition(date).meals.isEmpty())
        assertNull(store.dayNutrition(date).totals[Nutrient.ENERGY].knownAmount)
        assertEquals(before + 1,dao.operationCount()); assertTrue(dao.planningBatches().isEmpty())
    }

    @Test fun aNewViewModelCannotShowAFormerDateDraftAlongsideTodaysActualReport() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext); val before = db.foodDao().operationCount()
        openNutrition(); day("2020-04-09")
        compose.onNodeWithTag("nutrition_day_input",useUnmergedTree = true).performScrollTo().performTextReplacement("2020-04-11")
        compose.activityRule.scenario.recreate(); waitTag("nutrition_applied_day_2020-04-09")
        compose.onNodeWithTag("nutrition_day_input",useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText,AnnotatedString("2020-04-11")))
        compose.activityRule.scenario.onActivity { it.viewModelStore.clear() }
        compose.activityRule.scenario.recreate(); waitTag("nutrition_applied_day_${AppCalendar.today()}")
        compose.onNodeWithTag("nutrition_day_input",useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText,AnnotatedString(AppCalendar.today().toString())))
        assertEquals(before,db.foodDao().operationCount())
    }
}
