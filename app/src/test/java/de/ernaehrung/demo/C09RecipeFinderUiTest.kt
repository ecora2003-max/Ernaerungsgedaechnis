package de.ernaehrung.demo

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import de.ernaehrung.demo.ui.c09.design.C12FinderFrame
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.screens.KitchenEditor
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
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class C09RecipeFinderUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun node(tag: String) = rule.onNodeWithTag(tag)
    private fun waitFor(tag: String) = rule.waitUntil(20_000) {
        rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
    private fun prompt() = node("recipe_ai_prompt").fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun closeDialog() = rule.onNodeWithContentDescription("Schließen").performClick()
    private fun openOptions() = node("c12_chat_context_info").performClick()
    private fun assertLocalOnlyPreview() {
        waitFor("c11_chat_cloud_consent")
        rule.onNodeWithText("Übermittelte Daten anzeigen").performScrollTo().performClick()
        waitFor("recipe_ai_prompt")
        node("c11_chat_cloud_consent").assertExists()
        node("direct_ai_generate").assertIsNotEnabled()
        node("recipe_ai_share").assertDoesNotExist()
    }

    @Test fun kitchenHandsOffRealRecipeAndPreparesBoundRequestOnlyAfterTheUserChoosesYieldAndProduct() = runBlocking {
        val db = FoodDatabase.localSandbox(rule.activity.applicationContext)
        val store = FoodStore(db)
        val key = UUID.randomUUID().toString()
        val food = store.rememberProduct("$key-product", ProductInput("Testreis $key", quality = Quality.CONFIRMED))
        val recipe = store.saveRecipe("$key-recipe", RecipeInput("Testtopf $key", 2000L, listOf(RecipeItemInput(food, 150_000L)), "Garen"))
        val before = db.foodDao().operationCount()
        val stockBefore = db.foodDao().planningBatches()
        val paidBefore = db.foodDao().purchases()
        val consumedBefore = db.foodDao().activeConsumptionCount()
        val meal = C09MealContext(AppCalendar.today().plusDays(1).toString(), 1500L, food)
        var handoff: Pair<String, C09MealContext>? = null
        rule.runOnUiThread {
            val model = LocalDataViewModel(store)
            rule.activity.setContent {
                CompositionLocalProvider(LocalC09Enabled provides true) {
                    DemoTheme {
                        val state by model.state.collectAsStateWithLifecycle()
                        C12FinderFrame(Modifier.fillMaxSize()) {
                            KitchenEditor(state, false, key, model, c09MealContext = meal,
                                onPlanRecipeWithContext = { id, context -> handoff = id to context })
                        }
                    }
                }
            }
        }
        waitFor("c11_recipe_card_$recipe")
        node("c11_recipes_tab").assertIsSelected()
        node("c11_recipe_card_$recipe").performScrollTo().performClick()
        waitFor("recipe_library_plan_$recipe")
        assertEquals(before, db.foodDao().operationCount())
        assertFalse(store.planningReport(meal.day, meal.day).entries.any { it.entry.recipeVersionId == recipe })
        node("recipe_library_plan_$recipe").performScrollTo().performClick()
        rule.waitUntil(20_000) { rule.runOnIdle { handoff != null } }
        rule.runOnIdle { assertEquals(recipe to meal, handoff) }
        val afterPlan = db.foodDao().operationCount()
        assertEquals(before + 1, afterPlan)
        assertTrue(store.planningReport(meal.day, meal.day).entries.any {
            it.entry.recipeVersionId == recipe && it.entry.amount == meal.portions
        })
        node("c11_chat_tab").performClick()
        node("c11_chat_tab").assertIsSelected()
        waitFor("recipe_ai_wish")
        node("recipe_ai_wish").assertIsDisplayed().performTextInput("Ein warmes Mittagessen")
        node("recipe_ai_prepare").assertIsNotEnabled()
        node("recipe_offline_portions").assertDoesNotExist()
        node("recipe_context_stock").assertDoesNotExist()
        // The entire technical form is deliberately absent from the conversation.
        openOptions()
        rule.onNodeWithText("Rezept-Ausbeute ändern").performScrollTo().performClick()
        node("recipe_offline_portions").performScrollTo().performTextReplacement("2")
        closeDialog(); closeDialog()
        // Exercise the explicit no-stock request before selecting a specific product.
        openOptions()
        rule.onNodeWithText("Vorrat und weitere Kontextangaben").performScrollTo().performClick()
        node("recipe_context_stock").performScrollTo().assertIsOn().performClick()
        closeDialog(); closeDialog()
        node("recipe_ai_prepare").performClick()
        assertLocalOnlyPreview()
        assertTrue(prompt().contains(meal.day))
        assertTrue(prompt().contains("1,5 Portionen"))
        assertFalse(prompt().contains(food))
        node("recipe_ai_share").assertDoesNotExist()
        closeDialog()
        openOptions()
        rule.onNodeWithText("Vorrat, weitere Zutaten und Budget teilen").performScrollTo().performClick()
        node("c09_recipe_include_focus").performScrollTo().performClick()
        closeDialog(); closeDialog()
        // The current preview must disappear, revoking the old cloud approval.
        node("c11_chat_cloud_consent").assertDoesNotExist()
        node("recipe_ai_prompt").assertDoesNotExist()
        node("recipe_ai_share").assertDoesNotExist()
        node("recipe_ai_prepare").performClick()
        assertLocalOnlyPreview()
        assertTrue(prompt().contains(food))
        node("recipe_ai_share").assertDoesNotExist()
        closeDialog()
        node("recipe_ai_wish").assertIsDisplayed()
        node("recipe_draft_save_confirmed").assertDoesNotExist()
        node("c09_recipe_ai_plan_saved").assertDoesNotExist()
        assertEquals(afterPlan, db.foodDao().operationCount())
        assertEquals(stockBefore, db.foodDao().planningBatches())
        assertEquals(paidBefore, db.foodDao().purchases())
        assertEquals(consumedBefore, db.foodDao().activeConsumptionCount())
    }
}
