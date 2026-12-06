package de.ernaehrung.demo

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class C10StockDetailsOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun lotAndCatalogOpenContextualTasksWithoutUnconfirmedWrites() = runBlocking {
        prepareUnlockedTestDevice()
        val context = compose.activity.applicationContext
        assertEquals("de.ernaehrung.demo.c12functional", context.packageName)
        val evidence = C10DeviceEvidence(compose, "c10-stock")
        val dao = FoodDatabase.localSandbox(context).foodDao()
        val store = FoodStore(FoodDatabase.localSandbox(context))
        val today = AppCalendar.today()
        val location = store.addLocation("stock-detail-place", "Test-Vorratsschrank", true)
        val version = store.rememberProduct("stock-detail-product", ProductInput("Test-Linsen"))
        val batch = store.receive("stock-detail-lot", BatchInput(version, location, 450_000,
            acquiredOn = today.toString(), bestBefore = today.plusDays(2).toString()), true)
        val stock = dao.planningBatches()
        val count = dao.operationCount()
        val purchases = dao.purchases()
        val meals = dao.activeConsumptionCount()

        evidence.tab("STOCK")
        evidence.tap("c09_stock_lot_$batch")
        evidence.shot("stock-detail", "c10_stock_lot_detail_$batch", "Physischer Restbestand")
        // Unchecked food does not silently become released by opening a detail.
        compose.onNodeWithTag("c10_stock_consume_$batch").assertIsNotEnabled()
        evidence.tap("c10_stock_count_$batch")
        evidence.glass(1)
        evidence.shot("stock-count-dialog", "c10_stock_task_dialog", "Tatsächlich gezählter Restbestand", scroll = false)
        compose.onNodeWithText("Abbrechen").performClick()
        evidence.glass(0)
        evidence.waitFor("c10_stock_lot_detail_$batch")
        evidence.device.pressBack()
        evidence.waitFor("c09_stock_lot_$batch")
        evidence.tap("c10_stock_tab_products")
        evidence.tap("c09_catalog_$version")
        evidence.shot("stock-product-detail", "c10_stock_store_$version", "Produktdetails")
        assertEquals(stock, dao.planningBatches())
        assertEquals(count, dao.operationCount())
        assertEquals(purchases, dao.purchases())
        assertEquals(meals, dao.activeConsumptionCount())
    }
}
