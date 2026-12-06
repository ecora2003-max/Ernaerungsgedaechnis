package de.ernaehrung.demo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.c09.shopping.c10BasketNeeds
import de.ernaehrung.demo.ui.c09.shopping.c10BasketOptions
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class C10ShoppingIntentTest {
    private lateinit var db: FoodDatabase
    private lateinit var store: FoodStore
    private val today = "2026-10-30"
    private val scope = ShoppingScope(today, today, today)
    private var now = Instant.parse("2026-10-30T12:00:00Z").toEpochMilli()

    @Before fun init() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build()
        store = FoodStore(db) { now }
    }
    @After fun close() { db.close() }

    @Test fun syncKeepsManualAndCheckedAndDoesNotBookAnything() = runBlocking {
        val version = store.rememberProduct("p", ProductInput("Tofu"))
        store.savePlan("plan", PlanInput("Heute", today, today, listOf(
            PlanEntryInput("p1", today, PlanKind.DIRECT_CONSUMPTION, version, amount = 350_000, unit = BaseUnit.GRAM)
        ), "Testbedarf"))
        val intents = store.c10ShoppingIntents
        intents.add(version, "", BaseUnit.GRAM, 100_000, false)
        intents.add(version, "", BaseUnit.GRAM, 50_000, true)
        val before = db.foodDao().operationCount()
        val report = store.shoppingReport(scope)
        assertEquals(400_000L, c10BasketNeeds(report, intents.entries()).single().amount)
        intents.syncPlan(report, intents.entries())
        val rows = intents.entries()
        assertEquals(250_000L, rows.single { it.intent.kind == "PLAN" }.remaining)
        assertEquals(100_000L, rows.single { it.intent.kind == "MANUAL" }.remaining)
        assertEquals(50_000L, rows.single { it.intent.kind == "RESTOCK" }.remaining)
        intents.syncPlan(report, rows)
        assertEquals(rows, intents.entries())
        val plan = rows.single { it.intent.kind == "PLAN" }
        intents.change(plan, checked = true)
        assertEquals(150_000L, c10BasketNeeds(report, intents.entries()).single().amount)
        assertTrue(runCatching { intents.syncPlan(report, rows) }.isFailure)
        intents.syncPlan(report, intents.entries())
        assertEquals(3, intents.entries().size)
        assertEquals(before, db.foodDao().operationCount())
        assertTrue(db.foodDao().purchases().isEmpty())
        assertTrue(db.foodDao().planningBatches().isEmpty())
        val backup = store.captureBackup("de.ernaehrung.demo", false, true)
        assertEquals(22, backup.databaseVersion)
        assertEquals(3, backup.tables.single { it.name == "c10_shopping_intents" }.rows.size)
        assertTrue(backup.tables.single { it.name == "c10_shopping_reconciliations" }.rows.isEmpty())
    }

    @Test fun matchedReceiptCreditsOnlySeparatelyStoredQuantityOnceAndKeepsPartialRemainder() = runBlocking {
        val version = store.rememberProduct("p", ProductInput("Reis"))
        val location = store.addLocation("place", "Küche", true)
        val intents = store.c10ShoppingIntents
        intents.add(version, "", BaseUnit.GRAM, 350_000, false)
        val intent = intents.entries().single()
        intents.change(intent, checked = true)
        now += 1_000
        store.savePurchase("purchase", PurchaseInput("Markt", today, 199, listOf(
            PurchaseLineInput("REIS", "Reis", version, 200_000, BaseUnit.GRAM, 199)
        ), "Tatsächlich bezahlt"), true)
        val receipt = db.foodDao().receipts().single()
        val line = db.foodDao().receiptLines(receipt.id).single()
        assertTrue(intents.previewReceipt(receipt.id).isEmpty())
        store.bookPurchaseLine("storage", PurchaseStockInput(line.id,
            BatchInput(version, location, 200_000, today, useBy = today, release = ReleaseStatus.RELEASED),
            true, "Gewogen", "Tatsächlich eingeräumt"), true)
        val paidBefore = db.foodDao().purchases()
        val physicalBefore = db.foodDao().planningBatches()
        val preview = intents.previewReceipt(receipt.id)
        assertEquals(200_000L, preview.single().record.amount)
        assertTrue(runCatching { intents.reconcileReceipt(receipt.id, preview, false) }.isFailure)
        assertEquals(350_000L, intents.entries().single().remaining)
        intents.reconcileReceipt(receipt.id, preview, true)
        assertEquals(150_000L, intents.entries().single().remaining)
        assertTrue(intents.previewReceipt(receipt.id).isEmpty())
        assertTrue(runCatching { intents.reconcileReceipt(receipt.id, preview, true) }.isFailure)
        assertEquals(paidBefore, db.foodDao().purchases())
        assertEquals(physicalBefore, db.foodDao().planningBatches())
        val archive = store.captureBackup("de.ernaehrung.demo", false, true)
        assertEquals(1, archive.tables.single { it.name == "c10_shopping_reconciliations" }.rows.size)
    }

    @Test fun additionalWishesUseActualPackPricesAndUnknownPricesStayUnknown() = runBlocking {
        val version = store.rememberProduct("p", ProductInput("Reis"))
        val intents = store.c10ShoppingIntents
        intents.add(version, "", BaseUnit.GRAM, 400_000, false)
        intents.add(null, "Hafer unbekannt", BaseUnit.GRAM, 500_000, false)
        store.savePrice("price", PriceInput(version, "Markt", today, 250_000, 100, true, true, "Packung",
            today, today, true, "Geprüft", access = PriceAccess.UNCONDITIONAL))
        val report = store.shoppingReport(scope)
        val needs = c10BasketNeeds(report, intents.entries())
        val basket = c10BasketOptions(report, needs).last()
        assertEquals(2L, basket.choices.single().calculation.count)
        assertEquals(100_000L, basket.choices.single().calculation.surplus)
        assertEquals(200L, basket.subtotal)
        assertNull(basket.total)
        assertEquals("Hafer unbekannt", basket.unpriced.single().name)
    }
}
