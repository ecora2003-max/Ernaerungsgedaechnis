package de.ernaehrung.demo

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class StockOverviewOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun unlock() = prepareUnlockedTestDevice()
    private fun waitTag(tag: String) = compose.waitUntil(25_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
    private fun tag(tag: String) {
        finishDeviceTextEditing(compose); waitTag(tag)
        val node = compose.onNodeWithTag(tag)
        if (tag != "workspace_back") node.performScrollTo()
        node.performClick()
    }
    private fun text(text: String) {
        finishDeviceTextEditing(compose)
        compose.waitUntil(25_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(text).performScrollTo().performClick()
    }
    private fun search(value: String) = compose.onNodeWithTag("stock_overview_search",useUnmergedTree = true).performScrollTo().performTextReplacement(value)

    @Test fun offlineVersionedStockFiltersReviewNavigationAndExplicitConsumptionPreserveHistoryAndRetryAcrossRestart() = runBlocking {
        assertTrue("Synthetic stock only on disposable emulator",Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        val target = compose.activity.applicationContext
        val connectivity = target.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        assertNull(connectivity.activeNetwork)
        val db = FoodDatabase.localSandbox(target); val dao = db.foodDao(); val store = FoodStore(db)
        val token = UUID.randomUUID().toString(); val date = AppCalendar.today().toString()
        val name = "Geräte-Vorratsware $token"
        val first = store.rememberProduct("$token-v1",ProductInput(name))
        val identity = dao.version(first)!!.productId
        val a = store.addLocation("$token-place-a","Geräte-Schrank $token",true)
        val b = store.addLocation("$token-place-b","Geräte-Kühlraum $token",true)
        val used = store.receive("$token-received-a",BatchInput(first,a,100_000L,date,release = ReleaseStatus.RELEASED),true)
        val unchecked = store.receive("$token-received-b",BatchInput(first,b,50_000L,date),true)
        val second = store.rememberProduct("$token-v2",ProductInput("Neue Geräte-Vorratsware $token"),identity,"Neue Rezeptur",first)
        val other = store.receive("$token-received-c",BatchInput(second,b,200_000L,date,release = ReleaseStatus.RELEASED),true)
        val before = dao.operationCount(); val meals = dao.activeConsumptionCount(); val prices = dao.prices()
        val bodies = db.bodyDao().versions(); val health = db.healthDao().history("com.sec.android.app.shealth")
        try {
            compose.onNodeWithTag("workspace_tab_STOCK").performClick(); waitTag("stock_overview_search"); search(token)
            waitTag("stock_overview_physical_$first")
            compose.onNodeWithTag("stock_overview_physical_$first").assertTextContains("150 g",substring = true)
            compose.onNodeWithTag("stock_overview_usable_$first").assertTextContains("100 g",substring = true)
            compose.onNodeWithTag("stock_overview_physical_$second").assertTextContains("200 g",substring = true)
            text("Nur heute nach Bestandsregeln angerechnete Chargen")
            compose.onNodeWithTag("stock_batch_$unchecked").assertDoesNotExist()
            compose.onNodeWithTag("stock_overview_physical_$first").assertTextContains("100 g",substring = true)
            text("Nur heute nach Bestandsregeln angerechnete Chargen")
            tag("Lagerort der Übersicht"); tag("choose_$a")
            compose.onNodeWithTag("stock_overview_group_$second").assertDoesNotExist()
            tag("Lagerort der Übersicht"); tag("choose_")
            tag("stock_review_$unchecked"); waitTag("workspace_page_BATCH_REVIEW"); waitTag("batch_review_balance")
            compose.onNodeWithTag("batch_review_product").assertTextEquals(name)
            compose.onNodeWithTag("batch_review_balance").assertTextContains("50 g",substring = true)
            assertEquals(before,dao.operationCount())
            tag("workspace_back"); waitTag("stock_overview_search")
            compose.onNodeWithTag("stock_overview_search",useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText,AnnotatedString(token)))
            text("Testverzehr aus einer Charge"); text("Charge"); text("$name · $used")
            compose.onNode(hasText("Verzehrmenge in g") and hasSetTextAction()).performScrollTo().performTextReplacement("10")
            val approval = "Tatsächlich gegessen · als Testereignis bestätigen"
            text(approval); compose.onNodeWithText(approval).assertIsOn()
            compose.activityRule.scenario.recreate(); waitTag("stock_overview_search")
            text("Testverzehr aus einer Charge"); compose.onNodeWithText(approval).assertIsOff()
            compose.onNode(hasText("Verzehrmenge in g") and hasSetTextAction()).assertTextContains("10")
            text(approval); tag("Testverzehr buchen")
            compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag("stock_overview_physical_$first") and hasText("140 g",substring = true)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("stock_overview_usable_$first").assertTextContains("90 g",substring = true)
            assertEquals(before + 1,dao.operationCount()); assertEquals(meals + 1,dao.activeConsumptionCount())
            val meal = store.dayNutrition(date).meals.single { it.event.productVersionId == first }
            assertEquals(meal.event.id,store.consume(meal.event.operationId,ConsumptionInput(first,date,"Testmahlzeit",10_000L,
                listOf(Allocation(used,10_000L))),true))
            compose.activityRule.scenario.recreate(); waitTag("stock_overview_search")
            val reopened = Room.databaseBuilder(target,FoodDatabase::class.java,FoodDatabase.TEST_DATABASE_NAME).build()
            try {
                assertEquals(90_000L,reopened.foodDao().balance(used)); assertEquals(50_000L,reopened.foodDao().balance(unchecked))
                assertEquals(200_000L,reopened.foodDao().balance(other)); assertEquals(2,reopened.foodDao().versions(identity).size)
                assertEquals(meal.event,reopened.foodDao().consumption(meal.event.id))
                assertEquals(before + 1,reopened.foodDao().operationCount())
                reopened.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertEquals(0,it.count) }
            } finally { reopened.close() }
            assertEquals(prices,dao.prices()); assertEquals(bodies,db.bodyDao().versions())
            assertEquals(health,db.healthDao().history("com.sec.android.app.shealth")); assertNull(connectivity.activeNetwork)
        } catch (failure: Throwable) { captureDeviceFailureEvidence("stock-overview-flow"); throw failure }
    }

    @Test fun exhaustedLastBatchLeavesCorrectedCatalogHistoricalAliasAndOriginalMealAfterRoomReopen() = runBlocking {
        assertTrue("Synthetic fixture requires disposable emulator", Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        val target = compose.activity.applicationContext
        val connectivity = target.getSystemService(ConnectivityManager::class.java)
        assertNull("Require actual network absence", connectivity.activeNetwork)
        val db = FoodDatabase.localSandbox(target); val dao = db.foodDao(); val store = FoodStore(db)
        val token = UUID.randomUUID().toString()
        val day = AppCalendar.today().toString()
        val name = "Synthetischer §4-Artikel $token"
        val aliasText = "SYNTHETISCH $token"
        val merchant = "Synthetischer Markt"
        val first = store.rememberProduct("$token-v1", ProductInput(name, proteinGrams = 10.0,
            packageAmount = 100_000L, quality = Quality.CONFIRMED, sourceDetail = "Synthetisches Originaletikett",
            metadata = ProductMetadataInput(null, "Testkategorie", "Synthetische Zutaten", "Synthetischer Allergenhinweis")))
        val original = requireNotNull(dao.version(first))
        val identity = original.productId
        val aliasId = store.saveAlias("$token-alias", AliasInput(first, aliasText, merchant, AliasKind.RECEIPT,
            100_000L, "Synthetischen Bonalias geprüft"), confirmed = true)
        val alias = requireNotNull(dao.alias(aliasId))
        assertEquals(first, store.matchAlias(aliasText, merchant, AliasKind.RECEIPT).reusableVersionId)
        val location = store.addLocation("$token-lager", "Synthetischer Lagerort $token", true)
        val batch = store.receive("$token-zugang", BatchInput(first, location, 100_000L, day, release = ReleaseStatus.RELEASED), true)
        val operations = dao.operationCount(); val meals = dao.activeConsumptionCount()
        val prices = dao.prices(); val purchases = dao.purchases()
        suspend fun assertHistoricalAlias(source: FoodStore) {
            val match = source.matchAlias(aliasText, merchant, AliasKind.RECEIPT)
            assertEquals(AliasMatchStatus.REVIEW, match.status)
            assertNull(match.reusableVersionId)
            assertTrue(match.candidates.any { it.alias?.id == aliasId && it.version.id == first && !it.currentVersion })
        }
        fun assertOriginalMeal(meal: MealNutrition) {
            assertEquals(first, meal.event.productVersionId)
            assertEquals(100_000L, meal.event.amount)
            assertEquals(1, meal.revision)
            assertEquals(10.0, meal.nutrition[Nutrient.PROTEIN].knownAmount!!.toDouble(), 0.0)
            assertNull(meal.nutrition[Nutrient.ENERGY].knownAmount)
            assertEquals(1, meal.nutrition[Nutrient.ENERGY].missingCount)
            assertTrue(NutritionGap.MISSING_VALUE in meal.nutrition[Nutrient.ENERGY].gaps)
        }
        try {
            compose.onNodeWithTag("workspace_tab_MORE").performClick(); tag("workspace_go_CATALOG")
            waitTag("workspace_page_CATALOG")
            compose.onNodeWithTag("catalog_search", useUnmergedTree = true).performScrollTo().performTextReplacement(identity)
            text("Produkt speichern / neue Version"); text("Produkt"); text("$name · $identity")
            compose.onNodeWithTag("catalog_nutrient_PROTEIN", useUnmergedTree = true).performScrollTo().performTextReplacement("20")
            compose.onNodeWithTag("catalog_change_reason", useUnmergedTree = true).performScrollTo().performTextReplacement("Synthetisches korrigiertes Etikett")
            text("Produkt lokal speichern")
            compose.waitUntil(25_000) { runBlocking { dao.latestVersion(identity)?.revision == 2 } }
            val fresh = requireNotNull(dao.latestVersion(identity))
            assertNotEquals(first, fresh.id)
            assertEquals(20.0, fresh.proteinGrams!!, 0.0)
            assertNull(fresh.energyKcal)
            assertEquals(original.category, fresh.category)
            assertEquals(original.ingredients, fresh.ingredients)
            assertEquals(original.allergens, fresh.allergens)
            assertEquals(original.packageAmount, fresh.packageAmount)
            assertEquals(original, dao.version(first))
            assertEquals(alias, dao.alias(aliasId)); assertHistoricalAlias(store)
            assertEquals(100_000L, dao.balance(batch))
            assertEquals(operations + 1, dao.operationCount())
            compose.onNodeWithTag("workspace_tab_STOCK").performClick(); waitTag("stock_overview_search"); search(token)
            waitTag("stock_overview_physical_$first")
            compose.onNodeWithTag("stock_overview_physical_$first").assertTextEquals("Physische Summe der angezeigten Chargen: 100 g")
            text("Testverzehr aus einer Charge"); text("Charge"); text("$name · $batch")
            compose.onNode(hasText("Verzehrmenge in g") and hasSetTextAction()).performScrollTo().performTextReplacement("100")
            val approval = "Tatsächlich gegessen · als Testereignis bestätigen"
            finishDeviceTextEditing(compose)
            compose.onNodeWithText(approval).performScrollTo().assertIsOff()
            val bookConsumption = compose.onNodeWithTag("Testverzehr buchen")
            bookConsumption.performScrollTo().assertIsNotEnabled()
            assertEquals(operations + 1, dao.operationCount())

            // The shared workspace still holds the successful catalog operation after navigation.
            text("Neuen Vorgang beginnen")
            compose.onNodeWithText(approval).performScrollTo().assertIsOff()
            assertEquals(operations + 1, dao.operationCount())
            text(approval); compose.onNodeWithText(approval).assertIsOn()
            bookConsumption.performScrollTo().assertIsEnabled().performClick()
            val exhausted = hasTestTag("stock_overview_physical_$first") and hasText("Physische Summe der angezeigten Chargen: 0 g")
            compose.waitUntil(25_000) { compose.onAllNodes(exhausted).fetchSemanticsNodes().size == 1 }
            assertEquals(0L, dao.balance(batch))
            assertEquals(operations + 2, dao.operationCount()); assertEquals(meals + 1, dao.activeConsumptionCount())
            val meal = store.dayNutrition(day).meals.single { it.event.productVersionId == first }
            assertOriginalMeal(meal)
            assertEquals(meal.event.id, store.consume(meal.event.operationId, ConsumptionInput(first, day, "Testmahlzeit", 100_000L,
                listOf(Allocation(batch, 100_000L))), true))
            assertEquals(operations + 2, dao.operationCount())
            compose.onNodeWithTag("workspace_tab_MORE").performClick(); tag("workspace_go_CATALOG"); waitTag("workspace_page_CATALOG")
            compose.onNodeWithTag("catalog_search", useUnmergedTree = true).performScrollTo().performTextReplacement(identity)
            finishDeviceTextEditing(compose)
            val currentIdText = "Produkt: $identity\nVersion: ${fresh.id}"
            compose.waitUntil(25_000) { compose.onAllNodesWithText(currentIdText).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(currentIdText).performScrollTo().assertIsDisplayed()
            compose.onNode(hasText("0 g") and hasAnySibling(hasText("Physischer Bestand"))).performScrollTo().assertIsDisplayed()
            compose.onNode(hasText("Unbekannt") and hasAnySibling(hasText("Energie"))).performScrollTo().assertIsDisplayed()
            compose.activityRule.scenario.recreate(); waitTag("workspace_page_CATALOG")
            compose.onNodeWithTag("catalog_search", useUnmergedTree = true).assertTextContains(identity)
            compose.onNodeWithText(currentIdText).performScrollTo().assertIsDisplayed()
            val reopened = Room.databaseBuilder(target, FoodDatabase::class.java, FoodDatabase.TEST_DATABASE_NAME).build()
            try {
                val disk = reopened.foodDao(); val restored = FoodStore(reopened)
                assertEquals(fresh, disk.latestVersion(identity)); assertEquals(original, disk.version(first))
                assertEquals(alias, disk.alias(aliasId)); assertHistoricalAlias(restored)
                assertEquals(0L, disk.balance(batch)); assertEquals(operations + 2, disk.operationCount())
                assertEquals(prices, disk.prices()); assertEquals(purchases, disk.purchases())
                val catalog = restored.catalog().first().single { it.version.productId == identity }
                assertEquals(fresh, catalog.version); assertEquals(0L, catalog.stockAmount)
                val restoredMeal = restored.dayNutrition(day).meals.single { it.event.id == meal.event.id }
                assertEquals(meal, restoredMeal); assertOriginalMeal(restoredMeal)
                reopened.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
            } finally { reopened.close() }
            assertNull(connectivity.activeNetwork)
        } catch (failure: Throwable) { captureDeviceFailureEvidence("stock-last-batch-catalog-history"); throw failure }
    }
}
