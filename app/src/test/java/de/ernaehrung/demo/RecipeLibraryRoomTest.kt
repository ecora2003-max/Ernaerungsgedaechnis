package de.ernaehrung.demo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.backup.BackupArchiveCodec
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecipeLibraryRoomTest {
    private lateinit var db: FoodDatabase
    private lateinit var store: FoodStore
    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),FoodDatabase::class.java).build()
        store = FoodStore(db)
    }
    @After fun close() = db.close()
    private suspend fun reject(block: suspend () -> Unit) {
        try { block(); fail("Expected atomic recipe rejection") } catch (_: IllegalArgumentException) { }
    }
    private suspend fun input(): RecipeInput {
        val rice = store.rememberProduct("rice",ProductInput("Synthetischer Reis"))
        return RecipeInput("Reistopf",2000,listOf(RecipeItemInput(rice,200_000)),"Garen")
    }

    @Test fun localOfferLookupMatchesOnlyExactIngredientVersionsInCurrentRecipes() = runBlocking {
        val rice = input()
        val riceId = rice.ingredients.single().versionId
        val otherId = store.rememberProduct("other-rice", ProductInput("Synthetischer Reis"))
        val original = store.saveRecipe("rice-old", rice)
        val identity = requireNotNull(db.foodDao().recipeVersion(original)).recipeId
        store.saveRecipe("rice-current", rice.copy(name = "Neuer Topf",
            ingredients = listOf(RecipeItemInput(otherId, 200_000))), identity,
            "Zutat geändert", expectedVersionId = original)
        store.saveRecipe("side", rice.copy(name = "Beilage"))
        val before = db.foodDao().operationCount()
        assertEquals(listOf("Beilage"), db.foodDao().observeRecipeNamesUsing(riceId).first())
        assertEquals(listOf("Neuer Topf"), db.foodDao().observeRecipeNamesUsing(otherId).first())
        assertTrue(db.foodDao().observeRecipeNamesUsing("unbekannte-fassung").first().isEmpty())
        assertEquals(before, db.foodDao().operationCount())
    }

    @Test fun legacyHashesAndRetriesStayExactWhileExplicitMealPrepFlagIsVersionedAndCannotReuseAnotherPayload() = runBlocking {
        val old = input()
        val original = store.saveRecipe("legacy",old)
        val expectedHash = WriteRules.fingerprint("RECIPE",null,"Erste Fassung",old.name,old.yieldPortions,old.steps,
            old.storageInstructions,old.safetySource,old.ingredients.map { listOf(it.versionId,it.amount,it.note) })
        assertEquals(expectedHash,db.foodDao().operation("legacy")!!.fingerprint)
        assertEquals(original,store.saveRecipe("legacy",old))
        assertTrue(db.foodDao().recipeVersion(original)!!.mealPrep)
        val manual = store.saveRecipe("ordinary",old.copy(mealPrep = false))
        assertFalse(db.foodDao().recipeVersion(manual)!!.mealPrep)
        val before = db.foodDao().operationCount()
        reject { store.saveRecipe("ordinary",old.copy(mealPrep = true)) }
        assertEquals(before,db.foodDao().operationCount())
        assertTrue(db.foodDao().planningBatches().isEmpty()); assertEquals(0,db.foodDao().activeConsumptionCount())
    }

    @Test fun measuredPortionWeightIsVersionedBoundToTheRetryAndNeverInheritedFromThePreviousVersion() = runBlocking {
        val dao = db.foodDao()
        val plain = input()
        val first = store.saveRecipe("unknown", plain)
        val recipeId = requireNotNull(dao.recipeVersion(first)).recipeId
        assertNull(dao.recipeVersion(first)!!.portionWeightGrams)
        val known = plain.copy(portionWeightGrams = 312_500L)
        val weighed = store.saveRecipe("weighed", known, recipeId, "Portion gewogen", expectedVersionId = first)
        assertEquals(312_500L, dao.recipeVersion(weighed)!!.portionWeightGrams)
        reject { store.saveRecipe("weighed", plain, recipeId, "Portion gewogen", expectedVersionId = first) }
        reject { store.saveRecipe("weighed", known.copy(portionWeightGrams = 312_501L), recipeId,
            "Portion gewogen", expectedVersionId = first) }
        val count = dao.operationCount()
        for (invalid in listOf(0L, -1L, Amounts.MAX + 1)) {
            reject { store.saveRecipe("clear", plain.copy(portionWeightGrams = invalid), recipeId,
                "Messwert zurückgenommen", expectedVersionId = weighed) }
        }
        assertNull(dao.operation("clear"))
        assertEquals(weighed, dao.latestRecipeVersion(recipeId)!!.id)
        assertEquals(count, dao.operationCount())
        val cleared = store.saveRecipe("clear", plain, recipeId, "Messwert zurückgenommen", expectedVersionId = weighed)
        assertNull(dao.recipeVersion(cleared)!!.portionWeightGrams)
        assertEquals(weighed, store.saveRecipe("weighed", known, recipeId, "Portion gewogen", expectedVersionId = first))
        assertEquals(312_500L, dao.recipeVersion(weighed)!!.portionWeightGrams)
        assertEquals(first, store.saveRecipe("unknown", plain))
        assertEquals(count + 1, dao.operationCount())
        assertTrue(dao.planningBatches().isEmpty())
        assertEquals(0, dao.activeConsumptionCount())
    }

    @Test fun backupRestoresTheRecordedWeightAndTheHistoricalRetryWithoutRoundingOrSubstitution() = runBlocking {
        val plain = input()
        val known = plain.copy(portionWeightGrams = 312_501L)
        val first = store.saveRecipe("measured", known)
        val id = requireNotNull(db.foodDao().recipeVersion(first)).recipeId
        val next = store.saveRecipe("unmeasured", plain, id, "Unbekannt", expectedVersionId = first)
        val appId = "de.ernaehrung.demo"
        val archive = store.captureBackup(appId, false, true)
        val bytes = BackupArchiveCodec.encode(archive)
        val target = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build()
        try {
            val restored = FoodStore(target)
            assertEquals(BackupRestoreStatus.RESTORED,
                restored.restoreBackup("restore", BackupArchiveCodec.decode(bytes), BackupArchiveCodec.digest(bytes), appId, true).status)
            assertEquals(312_501L, target.foodDao().recipeVersion(first)!!.portionWeightGrams)
            assertNull(target.foodDao().recipeVersion(next)!!.portionWeightGrams)
            assertEquals(next, target.foodDao().latestRecipeVersion(id)!!.id)
            assertEquals(first, restored.saveRecipe("measured", known))
        } finally {
            target.close()
        }
    }

    @Test fun exactLoadedVersionProtectsEditsAndSuccessfulRetryReturnsItsOwnHistoricalResultAfterFurtherChanges() = runBlocking {
        val source = input().copy(mealPrep = false)
        val v1 = store.saveRecipe("v1",source)
        val identity = db.foodDao().recipeVersion(v1)!!.recipeId
        val correction = source.copy(name = "Aktueller Topf",mealPrep = true)
        val v2 = store.saveRecipe("v2",correction,identity,"Erster bewusster Ersatz",expectedVersionId = v1)
        val count = db.foodDao().operationCount()
        reject { store.saveRecipe("stale",source,identity,"Veraltetes Formular",expectedVersionId = v1) }
        assertNull(db.foodDao().operation("stale")); assertEquals(count,db.foodDao().operationCount())
        assertEquals(v2,db.foodDao().latestRecipeVersion(identity)!!.id)
        val v3 = store.saveRecipe("v3",source,identity,"Neue bewusste Fassung",expectedVersionId = v2)
        assertEquals(v2,store.saveRecipe("v2",correction,identity,"Erster bewusster Ersatz",expectedVersionId = v1))
        assertEquals(v3,db.foodDao().latestRecipeVersion(identity)!!.id)
        assertFalse(db.foodDao().recipeVersion(v1)!!.mealPrep); assertTrue(db.foodDao().recipeVersion(v2)!!.mealPrep)
        assertEquals(db.foodDao().ingredients(v1).map { it.productVersionId to it.amount },
            db.foodDao().ingredients(v3).map { it.productVersionId to it.amount })
        reject { store.saveRecipe("invalid",source,expectedVersionId = v3) }
        assertNull(db.foodDao().operation("invalid"))
        assertTrue(db.foodDao().planningBatches().isEmpty()); assertEquals(0,db.foodDao().activeConsumptionCount())
    }
}
