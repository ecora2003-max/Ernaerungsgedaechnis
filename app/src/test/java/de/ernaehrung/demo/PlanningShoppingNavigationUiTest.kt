package de.ernaehrung.demo

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34],qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlanningShoppingNavigationUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun waitTag(tag: String) = compose.waitUntil(25_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
    private fun tag(tag: String) = compose.onNodeWithTag(tag).performScrollTo().performClick()
    private fun input(tag: String,value: String) = compose.onNodeWithTag(tag,useUnmergedTree = true).performScrollTo().performTextReplacement(value)
    @Test fun rollingWindowsKeepTheirBoundaryNeedsWhenHandedOffAndReopened() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val token = UUID.randomUUID().toString()
        val first = AppCalendar.today().plusDays(1)
        val lengths = listOf(1L, 7L, 28L, 35L, 42L, 49L, 56L)
        val version = store.rememberProduct("$token-version", ProductInput("Wochenbedarf $token"))
        val entries = lengths.map { days ->
            PlanEntryInput("day-$days", first.plusDays(days - 1).toString(), PlanKind.DIRECT_CONSUMPTION,
                version, amount = 1_000L, unit = BaseUnit.GRAM)
        }
        store.savePlan("$token-plan", PlanInput("Rollierender Bedarf", first.toString(),
            first.plusDays(55).toString(), entries, "Je ein Gramm am letzten Tag jedes Ausschnitts"))
        val operations = db.foodDao().operationCount()
        val meals = db.foodDao().activeConsumptionCount()
        val stock = db.foodDao().planningBatches()
        fun expectText(node: String, value: String) = compose.waitUntil(25_000) {
            compose.onAllNodes(hasTestTag(node) and hasText(value, substring = true)).fetchSemanticsNodes().size == 1
        }
        fun expectStart(node: String) = compose.onNodeWithTag(node, useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(first.toString())))
        val planTab = compose.onNodeWithTag("workspace_tab_PLAN")
        planTab.performClick()
        waitTag("planning_start_input")
        input("planning_start_input", first.toString())
        for ((index, days) in lengths.withIndex()) {
            val label = if (days == 1L) "1 Tag" else "$days Tage"
            val last = first.plusDays(days - 1).toString()
            val expected = "${index + 1} g"
            tag("plan_horizon_$label")
            tag("Planungszeitraum anzeigen")
            expectText("planning_applied_scope", "$first bis $last")
            expectText("shopping_$version", expected)
            if (days == 35L) {
                input("planning_start_input", first.plusDays(8).toString())
                tag("plan_horizon_7 Tage")
            }
            tag("plan_open_shopping")
            waitTag("workspace_page_SHOPPING")
            expectText("shopping_applied_scope", "$first–$last")
            expectText("shopping_need_$version", expected)
            compose.onNodeWithTag("shopping_horizon_$label").assertIsSelected()
            expectStart("shopping_start_input")
            if (days == 35L) {
                compose.activityRule.scenario.recreate()
                expectText("shopping_applied_scope", "$first–$last")
                compose.onNodeWithTag("shopping_horizon_$label").assertIsSelected()
                tag("shopping_horizon_28 Tage")
                tag("Einkaufsliste anzeigen")
                expectText("shopping_applied_scope", "$first–${first.plusDays(27)}")
                expectText("shopping_need_$version", "3 g")
            }
            planTab.performClick()
            expectText("planning_applied_scope", "$first bis $last")
            compose.onNodeWithTag("plan_horizon_$label").assertIsSelected()
            expectStart("planning_start_input")
        }
        assertEquals(operations, db.foodDao().operationCount())
        assertEquals(meals, db.foodDao().activeConsumptionCount())
        assertEquals(stock, db.foodDao().planningBatches())
    }

    @Test fun appliedPlanningPeriodOpensTheSameShoppingPeriodKeepsExplicitPurchaseAndBudgetAndWritesNothing() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val token = UUID.randomUUID().toString()
        val first = AppCalendar.today().plusDays(1)
        val last = first.plusDays(55)
        val latePurchase = first.plusDays(2)
        val version = store.rememberProduct("$token-product",ProductInput("Zeitraumzutat $token"))
        val location = store.addLocation("$token-location", "Bestätigter Vorrat", true)
        store.receive("$token-stock", BatchInput(version, location, 50_000L, AppCalendar.today().toString(),
            useBy = last.toString(), release = ReleaseStatus.RELEASED), true)
        store.savePlan("$token-plan",PlanInput("Acht Wochen $token",first.toString(),last.toString(),listOf(
            PlanEntryInput("first",first.toString(),PlanKind.DIRECT_CONSUMPTION,version,amount = 100_000L,unit = BaseUnit.GRAM,label = "Frühes Essen"),
            PlanEntryInput("later",first.plusDays(30).toString(),PlanKind.DIRECT_CONSUMPTION,version,amount = 300_000L,unit = BaseUnit.GRAM)),"Eigene belegte Planung"))
        val budget = store.saveBudget("$token-budget",BudgetInput("Zeitraumbudget $token",first.toString(),last.toString(),1234L,true,"Eigene Budgetgrenze"))
        val before = db.foodDao().operationCount()
        val batches = db.foodDao().planningBatches()
        val meals = db.foodDao().activeConsumptionCount()
        compose.onNodeWithTag("workspace_tab_MORE").performClick(); tag("workspace_go_SHOPPING")
        waitTag("shopping_start_input")
        input("shopping_start_input",first.toString()); input("shopping_purchase_input",latePurchase.toString())
        waitTag("Budget für Einkaufsvergleich"); tag("Budget für Einkaufsvergleich"); waitTag("choose_$budget"); tag("choose_$budget")
        compose.onNodeWithTag("Einkaufsliste anzeigen").performScrollTo().performClick()
        compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag("shopping_need_$version") and hasText("50 g",substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("workspace_tab_PLAN").performClick()
        waitTag("planning_start_input"); input("planning_start_input",first.toString()); tag("plan_horizon_56 Tage")
        tag("Planungszeitraum anzeigen")
        compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag("planning_applied_scope") and hasText(last.toString(),substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag("shopping_$version") and hasText("350 g",substring = true)).fetchSemanticsNodes().isNotEmpty() }
        // Unapplied editing must not silently replace the displayed scope.
        input("planning_start_input",first.plusDays(90).toString())
        tag("plan_open_shopping"); waitTag("workspace_page_SHOPPING")
        compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag("shopping_applied_scope") and hasText(last.toString(),substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("shopping_horizon_56 Tage").assertIsSelected()
        compose.onNodeWithTag("shopping_start_input",useUnmergedTree = true).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText,AnnotatedString(first.toString())))
        compose.onNodeWithTag("shopping_purchase_input",useUnmergedTree = true).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText,AnnotatedString(latePurchase.toString())))
        compose.onNodeWithTag("Budget für Einkaufsvergleich").assertTextContains("Zeitraumbudget $token",substring = true)
        compose.onNodeWithTag("shopping_need_$version").assertTextContains("350 g",substring = true)
        compose.onNodeWithTag("shopping_total").assertTextContains("Ungeklärt",substring = true)
        compose.onNodeWithTag("shopping_early_need").assertTextContains(first.toString(), substring = true)
        tag("shopping_demand_dates_$version")
        compose.onNodeWithText("$first · Frühes Essen").assertExists()
        compose.onNodeWithText("Bedarf 100 g · aus Vorrat 50 g · fehlen 50 g").assertExists()
        compose.onNodeWithText("Bedarf 300 g · aus Vorrat 0 g · fehlen 300 g").assertExists()
        compose.onNodeWithText("Vor dem geplanten Einkauf fällig").assertExists()
        tag("shopping_use_first_need")
        compose.waitUntil(25_000) {
            compose.onAllNodes(hasTestTag("shopping_applied_scope") and
                hasText("Bedarf $first–$last, Einkauf $first,", substring = true)).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("shopping_early_need").assertDoesNotExist()
        compose.onNodeWithTag("shopping_purchase_input", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(first.toString())))
        compose.onNodeWithTag("Budget für Einkaufsvergleich").assertTextContains("Zeitraumbudget $token", substring = true)
        assertEquals(before,db.foodDao().operationCount()); assertEquals(batches,db.foodDao().planningBatches())
        assertEquals(meals,db.foodDao().activeConsumptionCount())
    }
}
