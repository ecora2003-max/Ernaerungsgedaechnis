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
class C10ShoppingReconciliationOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun manualWishAndCheckAreNotPurchasesThenReceiptCreditsPartialStoredQuantity() = runBlocking {
        prepareUnlockedTestDevice()
        val context = compose.activity.applicationContext
        assertEquals("de.ernaehrung.demo.c12functional", context.packageName)
        val evidence = C10DeviceEvidence(compose, "c10-shopping")
        val db = FoodDatabase.localSandbox(context)
        val dao = db.foodDao()
        val store = FoodStore(db)
        val intents = store.c10ShoppingIntents
        val day = AppCalendar.today().toString()
        val version = store.rememberProduct("shopping-details-p", ProductInput("Test-Reis"))
        val location = store.addLocation("shopping-details-location", "Test-Küche", true)
        val before = dao.planningBatches()
        val purchases = dao.purchases()
        val meals = dao.activeConsumptionCount()
        evidence.tab("SHOPPING")
        evidence.tap("c10_shopping_add")
        evidence.glass(1)
        evidence.tap("c10_shopping_manual_version", scroll = false)
        evidence.tap("c10_choose_$version", scroll = false)
        evidence.waitFor("c10_shopping_manual_amount")
        compose.onNodeWithTag("c10_shopping_manual_amount").performTextReplacement("350")
        finishDeviceTextEditing(compose)
        evidence.shot("shopping-add-dialog", "c10_shopping_manual_amount", "Artikel hinzufügen", scroll = false)
        assertTrue(intents.entries().isEmpty())
        evidence.tap("c10_shopping_add_confirm", scroll = false)
        compose.waitUntil(20_000) { runBlocking { intents.entries().size == 1 } }
        val entry = intents.entries().single()
        assertEquals(version, entry.intent.versionId)
        assertEquals(350_000L, entry.remaining)
        evidence.tap("c10_shopping_check_${entry.intent.id}")
        compose.waitUntil(20_000) { runBlocking { intents.entries().single().intent.checked } }
        evidence.shot("shopping-checked", "c10_shopping_check_${entry.intent.id}", "Test-Reis")
        assertEquals(before, dao.planningBatches())
        assertEquals(purchases, dao.purchases())
        assertEquals(meals, dao.activeConsumptionCount())

        // Seed an explicitly paid and separately stored test receipt as an
        // independent fixture. The device test exercises the reconciliation UI,
        // not payment or storage editor (covered by domain tests).
        store.savePurchase("shopping-details-purchase", PurchaseInput("Test-Markt", day, 199, listOf(
            PurchaseLineInput("REIS", "Test-Reis", version, 200_000, BaseUnit.GRAM, 199)
        ), "Lokaler Testbeleg"), true)
        val receipt = dao.receipts().single()
        val line = dao.receiptLines(receipt.id).single()
        assertTrue(intents.previewReceipt(receipt.id).isEmpty())
        store.bookPurchaseLine("shopping-details-book", PurchaseStockInput(line.id,
            BatchInput(version, location, 200_000, day, useBy = day, release = ReleaseStatus.RELEASED),
            true, "Gewogen", "Tatsächlich eingeräumt"), true)
        val paid = dao.purchases()
        val stock = dao.planningBatches()
        evidence.tab("MORE")
        evidence.tap("workspace_go_APP_DATA")
        evidence.tap("workspace_go_PURCHASES")
        evidence.tap("c10_receipt_reconcile_${receipt.id}")
        evidence.glass(1)
        evidence.shot("receipt-reconcile-dialog", "c10_receipt_reconcile_confirm", "Gekaufte Mengen abgleichen?", scroll = false)
        assertEquals(350_000L, intents.entries().single().remaining)
        evidence.tap("c10_receipt_reconcile_confirm", scroll = false)
        compose.waitUntil(20_000) { runBlocking { intents.entries().single().remaining == 150_000L } }
        assertTrue(intents.previewReceipt(receipt.id).isEmpty())
        evidence.tab("SHOPPING")
        evidence.shot("shopping-remainder", "c10_shopping_check_${entry.intent.id}", "150 g")
        assertEquals(paid, dao.purchases())
        assertEquals(stock, dao.planningBatches())
        assertEquals(meals, dao.activeConsumptionCount())
    }
}
