package de.ernaehrung.demo

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DataQualityIngredientHandoffUiTest {
    @get:Rule(order = 0) val database: TestRule = IsolatedWorkspaceDatabase()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var store: FoodStore
    private lateinit var dao: FoodDao
    private val pieceNote = "RAW / PIECE · 3 Stück × 37,125 g/Stück (bestätigt)"
    private lateinit var input: RecipeInput
    private lateinit var original: RecipeVersionEntity
    private lateinit var other: RecipeVersionEntity

    @Before fun seedTwoRecipesWithTheSameName() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        store = FoodStore(db)
        dao = db.foodDao()
        val apple = store.rememberProduct("apple", ProductInput("Apfel"))
        val pear = store.rememberProduct("pear", ProductInput("Birne"))
        input = RecipeInput("Obstsalat", 2_000, listOf(
            RecipeItemInput(apple, 111_375, pieceNote),
            RecipeItemInput(pear, null)
        ), "Schneiden", "Gekühlt aufbewahren", "Synthetische Quellenangabe", mealPrep = true,
            activeMinutes = 10, totalMinutes = 20, portionWeightGrams = 175_000)
        val otherInput = input.copy(ingredients = listOf(input.ingredients[0], input.ingredients[1].copy(amount = 80_000)))
        other = requireNotNull(dao.recipeVersion(store.saveRecipe("other", otherInput)))
        original = requireNotNull(dao.recipeVersion(store.saveRecipe("target", input)))
    }

    private fun waitTag(tag: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
    }

    private fun tap(tag: String) {
        waitTag(tag)
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun back() = compose.onNodeWithTag("workspace_back").performClick()

    private fun openQuantityIssues() {
        compose.onNodeWithTag("workspace_tab_MORE").performClick()
        tap("workspace_go_QUALITY")
        tap("quality_category_QUANTITY")
    }

    private fun openIngredient(version: String, position: Int) {
        tap("quality_open_ingredient:$version:$position")
        waitTag("workspace_page_KITCHEN")
    }

    private fun amount(position: Int) = compose.onNode(hasSetTextAction() and
        hasText("Rezeptmenge Zutat ${position + 1} in g"))

    private fun assertTargetShown(position: Int) {
        // The handoff itself must expose the requested field without a test-assisted scroll.
        compose.waitUntil(10_000) { runCatching { amount(position).assertIsDisplayed() }.isSuccess }
        amount(position).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }

    private suspend fun tables() = store.captureBackup(compose.activity.packageName,
        fitnessIncluded = true, confirmed = true).tables.associateBy { it.name }

    @Test fun qualityActionChangesOnlyTheTargetQuantityAndPreservesTheSiblingPieceEvidence() = runBlocking {
        val before = tables()
        val previous = dao.ingredients(original.id)
        val otherRows = dao.ingredients(other.id)
        openQuantityIssues()
        openIngredient(original.id, 1)
        assertTargetShown(1)
        amount(1).performTextReplacement("44")
        back()
        waitTag("quality_issue_ingredient:${original.id}:1")
        assertEquals(before, tables())

        openIngredient(original.id, 1)
        assertTargetShown(1)
        amount(1).performTextReplacement("35")
        val reason = "Zweite Zutat abgewogen"
        compose.onNode(hasText("Änderungsgrund des Rezepts") and hasSetTextAction())
            .performScrollTo().performTextReplacement(reason)
        tap("Rezept lokal speichern")
        compose.waitUntil(10_000) { runBlocking { dao.latestRecipeVersion(original.recipeId)?.revision == 2 } }
        val updated = requireNotNull(dao.latestRecipeVersion(original.recipeId))
        assertEquals(original.copy(id = updated.id, revision = 2, recordedAt = updated.recordedAt, changeReason = reason), updated)
        assertEquals(previous.map { row -> row.copy(recipeVersionId = updated.id,
            amount = if (row.position == 1) 35_000L else row.amount) }, dao.ingredients(updated.id))
        assertEquals(original, dao.recipeVersion(original.id))
        assertEquals(previous, dao.ingredients(original.id))
        assertEquals(other, dao.latestRecipeVersion(other.recipeId))
        assertEquals(otherRows, dao.ingredients(other.id))
        val after = tables()
        val added = mapOf("operations" to 1, "recipe_versions" to 1, "recipe_ingredients" to 2)
        assertEquals(before - added.keys, after - added.keys)
        added.forEach { (name, count) ->
            val old = before.getValue(name).rows
            val rows = after.getValue(name).rows
            assertTrue(rows.containsAll(old))
            assertEquals(name, old.size + count, rows.size)
        }
        back()
        waitTag("quality_count_QUANTITY")
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("quality_count_QUANTITY") and hasText("Mengen & Einheiten: 0 offene Prüfpunkte"))
                .fetchSemanticsNodes().size == 1
        }
    }

    @Test fun changingAWeighedSiblingDoesNotReconfirmItsHistoricalPieceConversion() = runBlocking {
        openQuantityIssues()
        openIngredient(original.id, 1)
        assertTargetShown(1)
        amount(0).performScrollTo().performTextReplacement("120")
        amount(1).performScrollTo().performTextReplacement("35")
        compose.onNode(hasText("Änderungsgrund des Rezepts") and hasSetTextAction())
            .performScrollTo().performTextReplacement("Beide Zutaten direkt neu gewogen")
        tap("Rezept lokal speichern")
        compose.waitUntil(10_000) { runBlocking { dao.latestRecipeVersion(original.recipeId)?.revision == 2 } }
        val updated = requireNotNull(dao.latestRecipeVersion(original.recipeId))
        val apple = dao.ingredients(updated.id).single { it.position == 0 }
        assertEquals(120_000L, apple.amount)
        assertFalse("Old piece evidence must not confirm a different weight", apple.note.orEmpty().contains(pieceNote))
        assertEquals(pieceNote, dao.ingredients(original.id).single { it.position == 0 }.note)
        assertEquals(175_000L, updated.portionWeightGrams)
    }

    @Test fun reenteringADeletedIngredientWithTheSameWeightDoesNotInheritItsPieceMeasurement() = runBlocking {
        openQuantityIssues()
        openIngredient(original.id, 1)
        assertTargetShown(1)
        amount(1).performTextReplacement("35")
        tap("Zutat 1 entfernen")
        tap("Weitere Rezeptzutat")
        tap("Artikelversion Zutat 2")
        val apple = input.ingredients.first().versionId
        tap("choose_$apple")
        amount(1).performScrollTo().performTextReplacement("111,375")
        compose.onNode(hasText("Änderungsgrund des Rezepts") and hasSetTextAction())
            .performScrollTo().performTextReplacement("Apfel neu in Gramm erfasst")
        tap("Rezept lokal speichern")
        compose.waitUntil(10_000) { runBlocking { dao.latestRecipeVersion(original.recipeId)?.revision == 2 } }
        val saved = requireNotNull(dao.latestRecipeVersion(original.recipeId))
        val rows = dao.ingredients(saved.id)
        assertEquals(listOf(input.ingredients[1].versionId, apple), rows.map { it.productVersionId })
        assertEquals(listOf(35_000L, 111_375L), rows.map { it.amount })
        assertNull("Manually re-entered grams must not claim the removed row's piece measurement", rows[1].note)
        assertEquals(pieceNote, dao.ingredients(original.id).first().note)
    }

    @Test fun concurrentRevisionMovesTheIngredientAndNeverRetargetsTheOpenQuantityDraft() = runBlocking {
        openQuantityIssues()
        openIngredient(original.id, 1)
        assertTargetShown(1)
        amount(1).performTextReplacement("77")
        val reordered = input.copy(ingredients = input.ingredients.reversed())
        val newer = store.saveRecipe("concurrent", reordered, original.recipeId, "Reihenfolge geändert", original.id)
        val afterConcurrent = tables()
        waitTag("recipe_editor_reload")
        compose.onNodeWithTag("Rezept lokal speichern").assertIsNotEnabled()
        back()
        waitTag("quality_issue_ingredient:$newer:0")
        compose.onNodeWithTag("quality_issue_ingredient:${original.id}:1").assertDoesNotExist()
        openIngredient(newer, 0)
        assertTargetShown(0)
        back()
        back()
        tap("workspace_go_KITCHEN")
        waitTag("workspace_page_KITCHEN")
        if (compose.onAllNodesWithTag("recipe_editor_name").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithText("Rezept speichern / neue Version").performScrollTo().performClick()
        }
        compose.onNodeWithTag("recipe_editor_name").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.EditableText, AnnotatedString("")))
        assertEquals(afterConcurrent, tables())
    }
}
