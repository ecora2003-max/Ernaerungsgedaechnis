package de.ernaehrung.demo

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.ernaehrung.demo.data.local.FoodStore
import de.ernaehrung.demo.data.local.ProductInput
import de.ernaehrung.demo.data.local.RecipeInput
import de.ernaehrung.demo.data.local.RecipeItemInput
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualRecipePaginationOnDeviceTest {
    @Test fun openTheLastRecipeFromTheFirstPage() = runBlocking {
        val ui = VisualPaginationJourney("recipe_paging")
        val database = ui.freshDatabase()
        val store = FoodStore(database)
        val dao = database.foodDao()
        val ingredient = store.rememberProduct("visual-paging-product", ProductInput("Synthetische Testzutat"))
        val names = (1..21).map { "Testrezept " + it.toString().padStart(2, '0') }
        names.forEachIndexed { index, name ->
            store.saveRecipe("visual-paging-recipe-$index", RecipeInput(name, 1_000,
                listOf(RecipeItemInput(ingredient, 1_000)), "Rühren"))
        }
        val recipes = dao.observeRecipes().first()
        assertEquals(21, recipes.size)
        val operations = dao.operationCount()
        val batches = dao.planningBatches()
        val meals = dao.activeConsumptionCount()

        ui.record(1, "Rezepte & Küche", "Rezepte & tatsächliche Herstellung") {
            ui.inspect("count", "20 von 21 Treffern angezeigt")
            ui.expand("library", "Weitere Rezepte anzeigen", names.last())
        }

        assertEquals(recipes, dao.observeRecipes().first())
        assertEquals(operations, dao.operationCount())
        assertEquals(batches, dao.planningBatches())
        assertEquals(meals, dao.activeConsumptionCount())
    }
}
