package de.ernaehrung.demo

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import de.ernaehrung.demo.data.local.*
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
class RecipeIngredientUnitChangeUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun choose(label: String, id: String) {
        compose.onNodeWithTag(label).performScrollTo().performClick()
        compose.onNodeWithTag("choose_$id").performScrollTo().performClick()
    }

    private fun assertAmount(position: Int, unit: BaseUnit, amount: String) {
        compose.onNodeWithText("Rezeptmenge Zutat $position in ${unit.label}").performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(amount)))
    }

    @Test fun changingTheIngredientUnitLeavesTheNewQuantityUnknownAndPreservesTheOriginal() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val dao = db.foodDao()
        val rice = store.rememberProduct("unit-rice", ProductInput("Reis", unit = BaseUnit.GRAM))
        val oats = store.rememberProduct("unit-oats", ProductInput("Hafer", unit = BaseUnit.GRAM))
        val broth = store.rememberProduct("unit-broth", ProductInput("Brühe", unit = BaseUnit.MILLILITRE))
        val salt = store.rememberProduct("unit-salt", ProductInput("Salz", unit = BaseUnit.GRAM))
        val originalId = store.saveRecipe("unit-recipe", RecipeInput("Testrezept", 1_000,
            listOf(RecipeItemInput(rice, 200_000), RecipeItemInput(salt, 5_000)), "Verrühren"))
        val original = requireNotNull(dao.recipeVersion(originalId))
        val originalIngredients = dao.ingredients(originalId)
        val operations = dao.operationCount()
        val batches = dao.planningBatches()
        val meals = dao.activeConsumptionCount()

        compose.onNodeWithTag("workspace_tab_MORE").performClick()
        compose.onNodeWithTag("workspace_go_KITCHEN").performScrollTo().performClick()
        compose.waitUntil(25_000) {
            compose.onAllNodesWithTag("recipe_library_search").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Rezept speichern / neue Version").performScrollTo().performClick()
        choose("Rezept bearbeiten", original.recipeId)
        assertAmount(1, BaseUnit.GRAM, "200")
        choose("Artikelversion Zutat 1", oats)
        assertAmount(1, BaseUnit.GRAM, "200")
        choose("Artikelversion Zutat 1", broth)
        assertAmount(1, BaseUnit.MILLILITRE, "")
        assertAmount(2, BaseUnit.GRAM, "5")
        compose.onNodeWithText("Änderungsgrund des Rezepts").performScrollTo()
            .performTextReplacement("Zutat gewechselt, Volumen bisher unbekannt")
        compose.onNodeWithTag("Rezept lokal speichern").performScrollTo().performClick()
        compose.waitUntil(25_000) { runBlocking { dao.latestRecipeVersion(original.recipeId)?.revision == 2 } }

        val latest = requireNotNull(dao.latestRecipeVersion(original.recipeId))
        val rows = dao.ingredients(latest.id)
        assertEquals(2, rows.size)
        assertEquals(broth, rows[0].productVersionId)
        assertEquals(BaseUnit.MILLILITRE, rows[0].unit)
        assertNull(rows[0].amount)
        assertEquals(salt, rows[1].productVersionId)
        assertEquals(5_000L, rows[1].amount)
        assertEquals(original, dao.recipeVersion(originalId))
        assertEquals(originalIngredients, dao.ingredients(originalId))
        assertEquals(operations + 1, dao.operationCount())
        assertEquals(batches, dao.planningBatches())
        assertEquals(meals, dao.activeConsumptionCount())
    }
}
