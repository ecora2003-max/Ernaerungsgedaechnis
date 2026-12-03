package de.ernaehrung.demo

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.room.withTransaction
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.flow.first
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
class RecipeLibraryUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun waitTag(tag: String) = compose.waitUntil(25_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
    private fun tap(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()
    private fun choose(label: String,id: String) {
        compose.onNodeWithTag(label).performScrollTo().performClick()
        compose.onNodeWithTag("choose_$id").performScrollTo().performClick()
    }

    @Test fun editingOnlyTheStepsPreservesTheMeasuredPortionWeightOfTheLoadedVersion() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val dao = db.foodDao()
        val store = FoodStore(db)
        val token = UUID.randomUUID().toString()
        val product = store.rememberProduct("$token-product", ProductInput("Testzutat"))
        val name = "Portionsgewicht $token"
        val old = store.saveRecipe("$token-recipe", RecipeInput(name, 2_000,
            listOf(RecipeItemInput(product, 100_000)), "Rühren"))
        // Historical databases and backups can already contain this optional weight in thousandths of a gram.
        db.withTransaction {
            db.openHelper.writableDatabase.execSQL("UPDATE recipe_versions SET portionWeightGrams = ? WHERE id = ?",
                arrayOf(312_500L, old))
        }
        val original = requireNotNull(dao.recipeVersion(old))
        assertEquals(312_500L, original.portionWeightGrams)
        val before = dao.operationCount()
        val batches = dao.planningBatches()
        val meals = dao.activeConsumptionCount()

        compose.onNodeWithTag("workspace_tab_MORE").performClick()
        compose.onNodeWithTag("workspace_go_KITCHEN").performScrollTo().performClick()
        waitTag("recipe_library_search")
        tap("Rezept speichern / neue Version")
        choose("Rezept bearbeiten", original.recipeId)
        compose.onNodeWithText("Zubereitungsschritte").performScrollTo().performTextReplacement("Langsam rühren")
        compose.onNodeWithText("Änderungsgrund des Rezepts").performScrollTo().performTextReplacement("Schritt präzisiert")
        compose.onNodeWithTag("Rezept lokal speichern").performScrollTo().performClick()
        compose.waitUntil(25_000) { runBlocking { dao.latestRecipeVersion(original.recipeId)?.revision == 2 } }
        val latest = requireNotNull(dao.latestRecipeVersion(original.recipeId))
        assertEquals("Langsam rühren", latest.steps)
        assertEquals(312_500L, latest.portionWeightGrams)
        assertEquals(original, dao.recipeVersion(old))

        tap("Rezept speichern / neue Version")
        tap("Zeiten und Aufbewahrung · $name")
        compose.onNodeWithTag("recipe_portion_weight_library_${latest.id}").performScrollTo()
            .assertTextContains("312,5 g", substring = true)

        compose.onNodeWithTag("Neuen Vorgang beginnen").performScrollTo().performClick()
        tap("Rezept speichern / neue Version")
        choose("Rezept bearbeiten", "")
        val weight = compose.onNodeWithTag("recipe_editor_portion_weight", useUnmergedTree = true)
        weight.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        choose("Rezept bearbeiten", original.recipeId)
        weight.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("312,5")))
        weight.performScrollTo().performTextReplacement("")
        compose.onNodeWithText("Änderungsgrund des Rezepts").performScrollTo().performTextReplacement("Messwert zurückgenommen")
        compose.onNodeWithTag("Rezept lokal speichern").performScrollTo().performClick()
        compose.waitUntil(25_000) { runBlocking { dao.latestRecipeVersion(original.recipeId)?.revision == 3 } }
        val cleared = requireNotNull(dao.latestRecipeVersion(original.recipeId))
        assertNull(cleared.portionWeightGrams)
        assertEquals(312_500L, dao.recipeVersion(latest.id)!!.portionWeightGrams)
        assertEquals(before + 2, dao.operationCount())
        assertEquals(batches, dao.planningBatches())
        assertEquals(meals, dao.activeConsumptionCount())
    }

    @Test fun currentRecipeSearchFiltersLiveStockAndHandsOffWithoutCookingWhileStaleEditsRequireExplicitReload() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val token = UUID.randomUUID().toString()
        val day = AppCalendar.today().toString()
        val version = store.rememberProduct("$token-p",ProductInput("Suchzutat $token"))
        val place = store.addLocation("$token-loc","Rezeptsuche $token",true)
        val batch = store.receive("$token-stock",BatchInput(version,place,300_000L,day,useBy = AppCalendar.today().plusDays(2).toString(),
            release = ReleaseStatus.RELEASED),true)
        val input = RecipeInput("Suchgericht $token",2000,listOf(RecipeItemInput(version,200_000L)),"Garen",mealPrep = true)
        val old = store.saveRecipe("$token-r1",input)
        val identity = db.foodDao().recipeVersion(old)!!.recipeId
        val current = store.saveRecipe("$token-r2",input.copy(name = "Aktuelles Suchgericht $token"),identity,"Geprüfte neue Fassung",expectedVersionId = old)
        val unknown = store.saveRecipe("$token-unknown",input.copy(name = "Ungeklärtes Suchgericht $token",
            ingredients = listOf(RecipeItemInput(version,null)),mealPrep = false))
        val before = db.foodDao().operationCount()
        val meals = db.foodDao().activeConsumptionCount()
        compose.onNodeWithTag("workspace_tab_MORE").performClick()
        compose.onNodeWithTag("workspace_go_KITCHEN").performScrollTo().performClick()
        waitTag("recipe_library_search")
        compose.onNodeWithTag("recipe_library_search").performScrollTo().performTextReplacement(token)
        compose.onNodeWithTag("recipe_library_count").assertTextEquals("2 von ${db.foodDao().observeRecipes().first().size} Rezepten")
        compose.onNodeWithTag("recipe_library_$old").assertDoesNotExist()
        compose.onNodeWithTag("recipe_library_$current").assertExists()
        compose.onNodeWithTag("recipe_library_$unknown").assertExists()
        val favorite = "recipe_favorite_$current"
        compose.waitUntil(25_000) { runCatching { compose.onNodeWithTag(favorite).assertIsEnabled(); true }.getOrDefault(false) }
        compose.onNodeWithTag(favorite).performScrollTo().performClick()
        compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag(favorite) and hasText("Favorit entfernen")).fetchSemanticsNodes().isNotEmpty() }
        tap("Nur eigene Favoriten")
        compose.onNodeWithTag("recipe_library_$unknown").assertDoesNotExist()
        tap("Nur eigene Favoriten")
        assertEquals(1,store.readRecipeFavorites().history.size)
        tap("Nur mit vollständig vorhandenen Zutaten")
        compose.onNodeWithTag("recipe_library_$unknown").assertDoesNotExist()
        tap("Tatsächliche Herstellung buchen")
        val productionRecipe = compose.onNodeWithTag("Rezept für Herstellung")
        val prepareProduction = compose.onNodeWithTag("recipe_library_prepare_$current")
        prepareProduction.performScrollTo().assertIsDisplayed()
        productionRecipe.assertIsNotDisplayed()
        prepareProduction.performClick()
        productionRecipe.assertIsDisplayed().assertTextContains("Aktuelles Suchgericht",substring = true)
        compose.onNodeWithText("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen").assertIsOff()
        prepareProduction.performScrollTo().assertIsDisplayed()
        productionRecipe.assertIsNotDisplayed()
        assertEquals(before,db.foodDao().operationCount()); assertEquals(300_000L,db.foodDao().balance(batch))
        // A real consumption changes the live library; merely browsing did not.
        store.consume("$token-eat",ConsumptionInput(version,day,"Vorhandenen Reis gegessen",150_000L,listOf(Allocation(batch,150_000L))),true)
        compose.waitUntil(25_000) { compose.onAllNodesWithTag("recipe_library_$current").fetchSemanticsNodes().isEmpty() }
        tap("Nur mit vollständig vorhandenen Zutaten")
        compose.onNodeWithTag("recipe_library_$current").assertExists()
        tap("Rezept speichern / neue Version")
        choose("Rezept bearbeiten",identity)
        compose.onNodeWithTag("recipe_editor_name").performScrollTo().performTextReplacement("Ungespeicherte Bearbeitung")
        val latest = store.saveRecipe("$token-independent",input.copy(name = "Unabhängig geändertes Gericht $token",mealPrep = false),
            identity,"Unabhängige neue Fassung",expectedVersionId = current)
        waitTag("recipe_editor_reload")
        compose.onNodeWithTag("Rezept lokal speichern").assertIsNotEnabled()
        compose.onNodeWithTag("recipe_editor_name").assertTextContains("Ungespeicherte Bearbeitung",substring = true)
        compose.onNodeWithTag("recipe_editor_reload").performScrollTo().performClick()
        compose.onNodeWithTag("recipe_editor_name").assertTextContains("Unabhängig geändertes Gericht",substring = true)
        compose.onNodeWithText("Als Meal-Prep-Rezept kennzeichnen").assertIsOff()
        compose.onNodeWithTag("recipe_favorite_$latest").assertTextContains("Favorit entfernen",substring = true)
        assertEquals(latest,db.foodDao().latestRecipeVersion(identity)!!.id)
        assertEquals(before + 2,db.foodDao().operationCount()); assertEquals(meals + 1,db.foodDao().activeConsumptionCount())
        compose.onNodeWithTag("recipe_library_plan_$latest").performScrollTo().performClick()
        waitTag("workspace_page_PLAN"); waitTag("recipe_plan_prefill_notice")
        compose.onNodeWithTag("Art des Planeintrags").assertTextContains("Zubereitung",substring = true)
        compose.onNodeWithTag("Planbezug").assertTextContains("Unabhängig geändertes Gericht",substring = true)
        assertTrue(db.foodDao().allPlannedEntries().none { it.recipeVersionId == latest })
        assertEquals(before + 2,db.foodDao().operationCount())
        compose.onNodeWithTag("plan_entry_date_input",useUnmergedTree = true).performScrollTo().performTextReplacement(AppCalendar.today().plusDays(1).toString())
        compose.onNodeWithTag("plan_entry_amount_input",useUnmergedTree = true).performScrollTo().performTextReplacement("4")
        compose.onNodeWithTag("Zum Planentwurf hinzufügen").performScrollTo().performClick()
        assertTrue(db.foodDao().allPlannedEntries().none { it.recipeVersionId == latest })
        compose.onNodeWithTag("plan_change_reason_input",useUnmergedTree = true).performScrollTo().performTextReplacement("Eigenen Kochtermin bewusst geplant")
        compose.onNodeWithTag("Planversion lokal speichern").performScrollTo().performClick()
        compose.waitUntil(25_000) { runBlocking { db.foodDao().allPlannedEntries().any { it.recipeVersionId == latest } } }
        val planned = db.foodDao().allPlannedEntries().single { it.recipeVersionId == latest }
        assertEquals(PlanKind.PREPARATION,planned.kind); assertEquals(4000L,planned.amount)
        compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag("shopping_$version") and hasText("250 g",substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before + 3,db.foodDao().operationCount())
        assertEquals(meals + 1,db.foodDao().activeConsumptionCount()); assertEquals(150_000L,db.foodDao().balance(batch))
    }

    @Test fun largeRecipeLibraryRendersPagesButSearchAndFilterStillFindTheLastRecipe() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val dao = db.foodDao()
        val store = FoodStore(db)
        val token = "Rezeptliste ${UUID.randomUUID()}"
        val ingredient = store.rememberProduct("$token-product",ProductInput("Listen-Zutat"))
        val recipes = (1..21).map { number ->
            val ordinal = number.toString().padStart(2,'0')
            store.saveRecipe("$token-$ordinal",RecipeInput("$token $ordinal ${if (number == 21) "Sondertreffer" else "Standard"}",1_000,
                listOf(RecipeItemInput(ingredient,1_000)),"Rühren",mealPrep = number == 21))
        }
        val before = dao.operationCount()
        val balances = dao.planningBatches()
        val meals = dao.activeConsumptionCount()
        compose.onNodeWithTag("workspace_tab_MORE").performClick()
        compose.onNodeWithTag("workspace_go_KITCHEN").performScrollTo().performClick()
        waitTag("recipe_library_search")
        val search = compose.onNodeWithTag("recipe_library_search")
        search.performScrollTo().performTextReplacement(token)
        compose.waitUntil(25_000) {
            compose.onAllNodes(hasTestTag("recipe_library_count") and hasText("21 von ",substring = true))
                .fetchSemanticsNodes().size == 1
        }
        val first = compose.onNodeWithTag("recipe_library_${recipes.first()}")
        val twentieth = compose.onNodeWithTag("recipe_library_${recipes[19]}")
        val last = compose.onNodeWithTag("recipe_library_${recipes.last()}")
        val more = compose.onNodeWithTag("recipe_library_more")
        first.assertExists(); twentieth.assertExists(); last.assertDoesNotExist()
        compose.onNodeWithTag("recipe_library_visible_count").assertTextEquals("20 von 21 Treffern angezeigt")
        more.performScrollTo().performClick()
        last.performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("recipe_library_visible_count").assertTextEquals("21 von 21 Treffern angezeigt")
        more.assertDoesNotExist()
        search.performScrollTo().performTextReplacement("$token Sondertreffer")
        last.assertExists(); first.assertDoesNotExist(); more.assertDoesNotExist()
        search.performScrollTo().performTextReplacement(token)
        first.assertExists(); twentieth.assertExists(); last.assertDoesNotExist()
        compose.onNodeWithText("Nur als Meal Prep gekennzeichnete Rezepte").performScrollTo().performClick()
        last.assertExists(); first.assertDoesNotExist(); more.assertDoesNotExist()
        compose.onNodeWithText("Nur als Meal Prep gekennzeichnete Rezepte").performScrollTo().performClick()
        first.assertExists(); twentieth.assertExists(); last.assertDoesNotExist()
        assertEquals(before,dao.operationCount()); assertEquals(balances,dao.planningBatches())
        assertEquals(meals,dao.activeConsumptionCount())
    }
}
