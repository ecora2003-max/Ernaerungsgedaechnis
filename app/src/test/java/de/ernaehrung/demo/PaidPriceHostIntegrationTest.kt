package de.ernaehrung.demo

import android.content.Context
import de.ernaehrung.demo.data.backup.BackupArchiveCodec
import de.ernaehrung.demo.data.integration.RetailerPolicy as Policy
import de.ernaehrung.demo.data.integration.ExternalPriceBridge as Price
import de.ernaehrung.demo.data.integration.ShoppingOfferGate as OfferGate
import de.ernaehrung.demo.data.integration.ShoppingPriceComparisonGate as CompareGate
import de.ernaehrung.demo.data.integration.ShoppingPurchaseSuggestionGate as SuggestGate
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import de.ernaehrung.demo.data.integration.ShoppingNeedsKernel
import de.ernaehrung.demo.data.integration.ShoppingPurchaseSuggestionGate

/** Synthetic multi-module integration without retailer feeds, live user data or write side-effects from price previews. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PaidPriceHostIntegrationTest {
    private lateinit var db: FoodDatabase
    private lateinit var store: FoodStore
    private val dao get() = db.foodDao()
    private val day = "2026-10-30"
    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build()
        store = FoodStore(db) { Instant.parse("2026-10-30T12:00:00Z").toEpochMilli() }
    }
    @After fun close() { db.close() }
    private suspend fun tofu() = store.rememberProduct("tofu", ProductInput("Tofu", unit = BaseUnit.GRAM))
    private fun review(key: String, lineId: String, version: String) = PaidPriceBasisReview(
        key, lineId, version, 2, 0, null, true, true, true, true
    )
    private fun purchase(v: String, date: String = day, nonFood: Boolean = false) = PurchaseInput(
        "Testmarkt", date, 398,
        listOf(PurchaseLineInput(if (nonFood) "TASCHE 3,98" else "TOFU 2x 1,99",
            if (nonFood) "Tragetasche" else "Tofu", v, totalCents = 398)),
        "Echte Zahlung anhand des Testbelegs bestätigt"
    )

    @Test fun scanToPaidLineToReadOnlyHistoryPreviewRequiresSeparateLineAndBasisConfirmation() = runBlocking {
        val v = tofu()
        val original = "TESTMARKT\n30.10.2026\nTOFU 2x 1,99\nSUMME 3,98"
        val scan = store.saveReceiptScan("scan", original, "MANUAL_TEXT")
        val draft = store.reviewReceiptScan(scan)
        assertEquals(0, dao.purchases().size)
        assertTrue(dao.receipts().isEmpty())
        assertEquals(0, dao.consumptionCount())
        val receiptId = store.acceptReceiptScan("paid", scan, purchase(v), draft.snapshot, true)
        assertEquals(receiptId, store.acceptReceiptScan("paid", scan, purchase(v), draft.snapshot, true))
        val line = dao.receiptLines(receiptId).single()
        val request = review("paid", line.id, v)
        assertEquals("UNCONFIRMED_PURCHASE_OR_LINE",
            store.previewHistoricalPaidPrice(request.copy(foodAndProductConfirmed = false)).rejectionReason)
        assertEquals("UNKNOWN_PURCHASE_UNITS",
            store.previewHistoricalPaidPrice(request.copy(purchaseUnits = null)).rejectionReason)
        assertEquals("DISCOUNT_ACCOUNTING_UNKNOWN",
            store.previewHistoricalPaidPrice(request.copy(allocatedDiscountCents = null)).rejectionReason)
        assertEquals("DEPOSIT_ACCOUNTING_UNKNOWN",
            store.previewHistoricalPaidPrice(request.copy(amountExcludesDeposit = false)).rejectionReason)
        val first = store.previewHistoricalPaidPrice(request)
        assertTrue(first.eligible)
        assertEquals(199L, first.unitPriceCents)
        assertEquals(398L, first.linePaidCents)
        assertEquals("HISTORICAL_PAID", first.priceKind)
        assertEquals(first, store.previewHistoricalPaidPrice(request))
        assertEquals(1, dao.purchases().size)
        assertEquals(0, dao.consumptionCount())
        assertTrue(dao.planningBatches().isEmpty())
        assertTrue(dao.prices().isEmpty()) // Crucial: history is NOT accidentally a current offer.
    }

    @Test fun twoRealPurchasesGetDistinctEvidenceAndCancellationTombstonesOldPurchase() = runBlocking {
        val v = tofu()
        val first = store.savePurchase("buy-one", purchase(v, "2026-10-29"), true)
        val second = store.savePurchase("buy-two", purchase(v), true)
        val firstReq = review("buy-one", dao.receiptLines(first).single().id, v)
        val secondReq = review("buy-two", dao.receiptLines(second).single().id, v)
        val a = store.previewHistoricalPaidPrice(firstReq)
        val b = store.previewHistoricalPaidPrice(secondReq)
        assertTrue(a.eligible && b.eligible)
        assertNotEquals(a.observationId, b.observationId)
        assertEquals("2026-10-29", a.purchasedOn)
        assertEquals(day, b.purchasedOn)
        assertEquals(first, store.savePurchase("buy-one", purchase(v, "2026-10-29"), true))
        assertEquals(2, dao.purchases().size)
        store.cancelPurchase("undo-one", ReversalInput("buy-one", day, "Testkauf fälschlich erfasst"), true)
        assertEquals("REVERSED_PURCHASE_OR_LINE", store.previewHistoricalPaidPrice(firstReq).rejectionReason)
        assertEquals(b, store.previewHistoricalPaidPrice(secondReq))
        assertEquals(2, dao.purchases().size)
        assertTrue(dao.prices().isEmpty())
    }

    @Test fun nonFoodAndWrongVersionCannotBePromotedToPaidFoodPrice() = runBlocking {
        val v = tofu()
        val other = store.rememberProduct("other", ProductInput("Bohnen"))
        val receipt = store.savePurchase("bag", purchase(v, nonFood = true), true)
        val id = dao.receiptLines(receipt).single().id
        assertEquals("NON_FOOD_DISCOUNT_DEPOSIT_OR_RETURN",
            store.previewHistoricalPaidPrice(review("bag", id, v)).rejectionReason)
        assertEquals("PRODUCT_VERSION_MISMATCH",
            store.previewHistoricalPaidPrice(review("bag", id, other)).rejectionReason)
        assertEquals("PURCHASE_NOT_CONFIRMED",
            store.previewHistoricalPaidPrice(review("not-a-payment", id, v)).rejectionReason)
    }

    @Test fun separatePaymentOrTotalRowsCannotBecomePrivateArticlePrices() = runBlocking {
        val version = tofu()
        val merchandise = purchase(version).lines.single()
        val evidence = listOf("SUMME 3,98" to 398L, "RÜCKGELD 2,00" to 200L,
            "KARTENZAHLUNG 3,98" to 398L, "MWST 0,26" to 26L)
        val receipt = store.savePurchase("mixed", purchase(version).copy(lines = listOf(merchandise) +
            evidence.map { (raw, cents) -> merchandise.copy(originalText = raw, totalCents = cents) }), true)
        val lines = dao.receiptLines(receipt)
        val before = dao.operationCount()
        for ((raw, _) in evidence) {
            val line = lines.single { it.originalText == raw }
            val basis = review("mixed", line.id, version).copy(basisReason = "Position separat geprüft")
            assertEquals(raw, "PAYMENT_OR_TOTAL_ROW", store.previewHistoricalPaidPrice(basis).rejectionReason)
            val key = "reject-${line.id}"
            try {
                store.saveHistoricalPaidPrice(key, basis, true)
                fail("A payment, change or tax row became an article price: $raw")
            } catch (_: IllegalArgumentException) { }
            assertNull(dao.operation(key))
        }
        assertEquals(before, dao.operationCount())
        assertTrue(store.historicalPaidPriceAudit().isEmpty())
        val item = lines.single { it.originalText == merchandise.originalText }
        val good = review("mixed", item.id, version).copy(basisReason = "Zwei bezahlte Packungen")
        val id = store.saveHistoricalPaidPrice("article-price", good, true)
        assertEquals(id, store.saveHistoricalPaidPrice("article-price", good, true))
        assertEquals(listOf(id), store.activeHistoricalPaidPrices().map { it.id })
        assertEquals(398L, dao.receipt(receipt)?.totalCents)
        assertEquals(lines, dao.receiptLines(receipt))
        assertTrue(dao.stockMovementSnapshotRows().isEmpty())
    }

    @Test fun legacyPaymentRowPriceSurvivesInAuditButCannotLowerHistoricalComparison() = runBlocking {
        val version = tofu()
        val paid = purchase(version)
        val merchandise = paid.lines.single()
        val receipt = store.savePurchase("paid", paid.copy(lines = listOf(merchandise,
            merchandise.copy(originalText = null, totalCents = 0))), true)
        val rows = dao.receiptLines(receipt)
        val item = rows.single { it.originalText != null }
        val legacyLine = rows.single { it.originalText == null }
        val kept = store.saveHistoricalPaidPrice("item", review("paid", item.id, version)
            .copy(basisReason = "Ware und Einzelpreis bestätigt"), true)
        val basis = review("paid", legacyLine.id, version).copy(basisReason = "Historische Bestätigung")
        val old = store.saveHistoricalPaidPrice("old", basis, true)
        // Reconstruct the older ledger row. Its observation ID and replay fingerprint both
        // predate this guard and are independent of the receipt's original text.
        db.openHelper.writableDatabase.execSQL("UPDATE receipt_lines SET originalText = ? WHERE id = ?",
            arrayOf("RÜCKGELD 0,00", legacyLine.id))
        val before = dao.operationCount()
        val audit = store.historicalPaidPriceAudit()
        assertEquals(setOf(kept, old), audit.map { it.id }.toSet())
        assertEquals(old, store.saveHistoricalPaidPrice("old", basis, true))
        assertEquals(listOf(kept), store.activeHistoricalPaidPrices().map { it.id })
        val scope = HistoricalPaidComparisonScope(version, day, requireNotNull(dao.operation("item")).recordedAt)
        val comparison = store.historicalPaidComparison(scope)
        assertEquals(listOf(kept), comparison.references.map { it.observationId })
        assertEquals(199L, comparison.lowestHistoricalUnitPriceCents)
        assertEquals(audit, store.historicalPaidPriceAudit())
        assertEquals(before, dao.operationCount())
        assertEquals("RÜCKGELD 0,00", dao.receiptLine(legacyLine.id)?.originalText)
        assertTrue(dao.prices().isEmpty())
    }
    @Test fun manualReceiptDescriptionsWithoutOriginalTextGatePrivatePricesAndPreserveOriginalPriority() = runBlocking {
        val version = tofu()
        data class Case(val raw: String?, val name: String, val rejection: String?)
        val cases = listOf(
            Case(null, "PFAND", "NON_FOOD_DISCOUNT_DEPOSIT_OR_RETURN"),
            Case(null, "KARTENZAHLUNG", "PAYMENT_OR_TOTAL_ROW"),
            Case(null, "Tofu Natur", null),
            Case("PFAND 3,98", "Tofu Natur", "NON_FOOD_DISCOUNT_DEPOSIT_OR_RETURN"),
            Case("TOFU 3,98", "PFAND", null)
        )
        val kept = mutableSetOf<String>()
        for ((index, case) in cases.withIndex()) {
            val purchaseKey = "manual-$index"
            val paid = purchase(version)
            val input = paid.lines.single().copy(originalText = case.raw, interpretedName = case.name)
            val id = store.savePurchase(purchaseKey, paid.copy(lines = listOf(input)), true)
            val line = dao.receiptLines(id).single()
            val request = review(purchaseKey, line.id, version).copy(basisReason = "Zwei Stück geprüft")
            val preview = store.previewHistoricalPaidPrice(request)
            val key = "price-$index"
            assertEquals(case.rejection, preview.rejectionReason)
            if (case.rejection == null) {
                assertEquals(199L, preview.unitPriceCents)
                kept += store.saveHistoricalPaidPrice(key, request, true)
            } else {
                val before = dao.operationCount()
                assertTrue(runCatching { store.saveHistoricalPaidPrice(key, request, true) }.exceptionOrNull() is IllegalArgumentException)
                assertNull(dao.operation(key))
                assertEquals(before, dao.operationCount())
            }
            assertEquals(case.raw, line.originalText)
            assertEquals(case.name, line.interpretedName)
            assertEquals(line, dao.receiptLine(line.id))
            assertEquals(398L, dao.receipt(id)?.totalCents)
        }
        assertEquals(2, kept.size)
        assertEquals(kept, store.activeHistoricalPaidPrices().map { it.id }.toSet())
        assertTrue(dao.prices().isEmpty())
        assertTrue(dao.stockMovementSnapshotRows().isEmpty())
    }

    @Test fun legacyManualPaymentDescriptionsStayAuditableButCannotEnterActiveOrComparedPrices() = runBlocking {
        val version = tofu()
        val paid = purchase(version)
        val names = listOf("Tofu Natur", "Altposition A", "Altposition B")
        val receipt = store.savePurchase("manual", paid.copy(paidCents = 1194, lines = names.map { name ->
            paid.lines.single().copy(originalText = null, interpretedName = name)
        }), true)
        val rows = dao.receiptLines(receipt).associateBy { it.interpretedName }
        val requests = names.associateWith { review("manual", rows.getValue(it).id, version)
            .copy(basisReason = "Synthetischer historischer Preisbeleg") }
        val ids = requests.mapValues { (name, request) -> store.saveHistoricalPaidPrice("price-$name", request, true) }
        // Reconstruct two source descriptions admitted by the older classifier; their price ledger stays intact.
        for ((old, name) in listOf("Altposition A" to "PFAND", "Altposition B" to "KARTENZAHLUNG")) {
            db.openHelper.writableDatabase.execSQL("UPDATE receipt_lines SET interpretedName = ? WHERE id = ?",
                arrayOf(name, rows.getValue(old).id))
        }
        val originalLines = dao.receiptLines(receipt)
        val audit = store.historicalPaidPriceAudit()
        val before = dao.operationCount()
        assertEquals(ids.values.toSet(), audit.map { it.id }.toSet())
        for ((name, request) in requests) {
            assertEquals(ids.getValue(name), store.saveHistoricalPaidPrice("price-$name", request, true))
        }
        val kept = ids.getValue("Tofu Natur")
        assertEquals(listOf(kept), store.activeHistoricalPaidPrices().map { it.id })
        val at = requireNotNull(dao.operation("manual")).recordedAt
        val comparison = store.historicalPaidComparison(HistoricalPaidComparisonScope(version, day, at))
        assertEquals(listOf(kept), comparison.references.map { it.observationId })
        assertEquals(199L, comparison.lowestHistoricalUnitPriceCents)
        assertEquals(audit, store.historicalPaidPriceAudit())
        assertEquals(originalLines, dao.receiptLines(receipt))
        assertEquals(before, dao.operationCount())
        assertTrue(dao.prices().isEmpty())
        assertTrue(dao.stockMovementSnapshotRows().isEmpty())
    }

    @Test fun blankReceiptOriginalsSurviveBackupRestoreAndUseTheReviewedDescriptionForPriceChecks() = runBlocking {
        val version = tofu()
        val paid = purchase(version)
        val originalTexts = mapOf("PFAND" to "", "KARTENZAHLUNG" to " \t", "Tofu Natur" to "  ")
        val receipt = store.savePurchase("blank", paid.copy(paidCents = 1194, lines = originalTexts.map { (name, raw) ->
            paid.lines.single().copy(originalText = raw, interpretedName = name)
        }), true)
        val lines = dao.receiptLines(receipt)
        assertEquals(originalTexts, lines.associate { it.interpretedName to it.originalText })
        val appId = "de.ernaehrung.demo"
        val bytes = BackupArchiveCodec.encode(store.captureBackup(appId, false, true))
        val context = ApplicationProvider.getApplicationContext<Context>()
        val restored = Room.inMemoryDatabaseBuilder(context, FoodDatabase::class.java).build()
        try {
            val target = FoodStore(restored) { Instant.parse("2026-10-30T12:00:00Z").toEpochMilli() }
            val restoredDao = restored.foodDao()
            assertEquals(BackupRestoreStatus.RESTORED, target.restoreBackup("restore", BackupArchiveCodec.decode(bytes),
                BackupArchiveCodec.digest(bytes), appId, true).status)
            assertEquals(lines, restoredDao.receiptLines(receipt))
            val before = restoredDao.operationCount()
            for (line in lines) {
                val request = review("blank", line.id, version).copy(basisReason = "Wiederhergestellte Position geprüft")
                val preview = target.previewHistoricalPaidPrice(request)
                val key = "restored-price-${line.id}"
                when (line.interpretedName) {
                    "Tofu Natur" -> {
                        assertEquals(199L, preview.unitPriceCents)
                        target.saveHistoricalPaidPrice(key, request, true)
                    }
                    else -> {
                        val reason = if (line.interpretedName == "PFAND") "NON_FOOD_DISCOUNT_DEPOSIT_OR_RETURN" else "PAYMENT_OR_TOTAL_ROW"
                        assertEquals(reason, preview.rejectionReason)
                        assertTrue(runCatching { target.saveHistoricalPaidPrice(key, request, true) }.exceptionOrNull() is IllegalArgumentException)
                        assertNull(restoredDao.operation(key))
                    }
                }
            }
            assertEquals(before + 1, restoredDao.operationCount())
            assertEquals(199L, target.activeHistoricalPaidPrices().single().unitPriceCents)
            assertEquals(lines, restoredDao.receiptLines(receipt))
            assertTrue(restoredDao.prices().isEmpty())
            assertTrue(restoredDao.stockMovementSnapshotRows().isEmpty())
        } finally {
            restored.close()
        }
        assertEquals(lines, dao.receiptLines(receipt))
        assertTrue(store.historicalPaidPriceAudit().isEmpty())
    }

    @Test fun explicitHistoricalPriceWriteIsAtomicIdempotentAndPurchaseReversalIsTombstone() = runBlocking {
        val v = tofu()
        val first = store.savePurchase("paid-one", purchase(v), true)
        val second = store.savePurchase("paid-two", purchase(v, "2026-10-29"), true)
        val request1 = review("paid-one", dao.receiptLines(first).single().id, v)
            .copy(basisReason = "Zwei Stück, Warenbetrag und Rabatte manuell geprüft")
        val request2 = review("paid-two", dao.receiptLines(second).single().id, v)
            .copy(basisReason = "Zweiter eigenständiger Kassenbon geprüft")
        try {
            store.saveHistoricalPaidPrice("price-unconfirmed", request1, false)
            fail("An unconfirmed review cannot create an observation")
        } catch (_: IllegalArgumentException) { }
        assertNull(dao.operation("price-unconfirmed"))
        assertTrue(dao.allPaidPrices().isEmpty())
        val id1 = store.saveHistoricalPaidPrice("price-one", request1, true)
        assertEquals(id1, store.saveHistoricalPaidPrice("price-one", request1, true))
        assertEquals(199L, dao.allPaidPrices().single().unitPriceCents)
        assertEquals(1, dao.activePaidPrices().size)
        try {
            store.saveHistoricalPaidPrice("price-duplicate", request1.copy(basisReason = "Andere Deutung"), true)
            fail("No second historical price for the same receipt line")
        } catch (_: IllegalArgumentException) { }
        assertNull(dao.operation("price-duplicate"))
        assertEquals(1, dao.allPaidPrices().size)
        val id2 = store.saveHistoricalPaidPrice("price-two", request2, true)
        assertNotEquals(id1, id2)
        assertEquals(2, dao.activePaidPrices().size)
        assertTrue(dao.prices().isEmpty()) // No historical price is silently a current offer.
        assertEquals(0, dao.consumptionCount())
        store.cancelPurchase("undo-one", ReversalInput("paid-one", day, "Testkauf zurückgenommen"), true)
        assertEquals(listOf(id2), store.activeHistoricalPaidPrices().map { it.id })
        assertEquals(2, store.historicalPaidPriceAudit().size)
        assertEquals(id1, store.saveHistoricalPaidPrice("price-one", request1, true)) // replay of immutable fact
        assertEquals(2, dao.allPaidPrices().size)
    }

    @Test fun invalidHistoricalPriceReviewRollsBackOperationAndNeverCreatesObservation() = runBlocking {
        val v = tofu()
        val receipt = store.savePurchase("paid-invalid", purchase(v), true)
        val lineId = dao.receiptLines(receipt).single().id
        val base = review("paid-invalid", lineId, v).copy(basisReason = "Mengenbasis geprüft")
        for ((index, bad) in listOf(
            base.copy(purchaseUnits = null), base.copy(allocatedDiscountCents = null),
            base.copy(amountExcludesDeposit = false), base.copy(foodAndProductConfirmed = false),
            base.copy(basisReason = ""), base.copy(purchaseUnits = 3)
        ).withIndex()) {
            val key = "bad-price-$index"
            try {
                store.saveHistoricalPaidPrice(key, bad, true)
                fail("Unsafe price review must fail: $index")
            } catch (_: IllegalArgumentException) { }
            assertNull(dao.operation(key))
            assertTrue(dao.allPaidPrices().isEmpty())
        }
    }

    @Test fun receiptToPrivatePriceToUnbookedShoppingNeedNeverPromotesHistoryToLiveOffer() = runBlocking {
        val version = tofu()
        val scan = store.saveReceiptScan("chain-scan", "TESTMARKT\n30.10.2026\nTOFU 2x 1,99\nSUMME 3,98", "MANUAL_TEXT")
        val draft = store.reviewReceiptScan(scan)
        assertTrue(dao.purchases().isEmpty())
        assertTrue(dao.allPaidPrices().isEmpty())
        val receipt = store.acceptReceiptScan("chain-payment", scan, purchase(version), draft.snapshot, true)
        val line = dao.receiptLines(receipt).single()
        val paid = store.saveHistoricalPaidPrice("chain-price",
            review("chain-payment", line.id, version).copy(basisReason = "Zwei Stück und Kassenbetrag geprüft"), true)
        assertEquals(paid, store.saveHistoricalPaidPrice("chain-price",
            review("chain-payment", line.id, version).copy(basisReason = "Zwei Stück und Kassenbetrag geprüft"), true))
        val historical = HistoricalPaidComparisonReader(db).compare(
            HistoricalPaidComparisonScope(version, day, Instant.parse("2026-10-30T12:00:00Z").toEpochMilli()))
        assertEquals(listOf(paid), historical.references.map { it.observationId })
        assertEquals(199L, historical.lowestHistoricalUnitPriceCents)
        assertEquals("HISTORICAL_PAID", historical.priceKind)
        assertFalse(historical.isCurrentOffer)

        val need = ShoppingNeedsKernel.project(ShoppingNeedsKernel.Snapshot(day, emptyList(),
            listOf(ShoppingNeedsKernel.Demand("tomorrow-tofu", "tofu", "2026-10-31",
                ShoppingNeedsKernel.Quantity(10, "g", "NET", 1, true)))), listOf(7))
        assertEquals(10L, need.horizons.getValue(7).totals.single().quantityToBuy.toLong())
        val beforeOperations = dao.operationCount()
        val suggestion = ShoppingPurchaseSuggestionGate.suggest(need, 7, LocalDate.parse(day),
            OffsetDateTime.parse("2026-10-30T11:00:00Z"), emptyList(),
            ShoppingPurchaseSuggestionGate.Budget(500, LocalDate.parse(day), LocalDate.parse(day).plusDays(6)),
            mapOf("DRY" to 1000L))
        assertEquals("REVIEW", suggestion.rows.single().status)
        assertNull(suggestion.totalCheckoutCents)
        assertTrue(suggestion.rows.single().lines.isEmpty())
        assertTrue(suggestion.sideEffects.isEmpty())
        assertEquals(beforeOperations, dao.operationCount())
        assertEquals(1, dao.purchases().size)
        assertEquals(1, dao.allPaidPrices().size)
        assertTrue(dao.prices().isEmpty())
        assertEquals(0, dao.consumptionCount())

        store.cancelPurchase("chain-reversal", ReversalInput("chain-payment", day, "Testkauf storniert"), true)
        val afterReversal = HistoricalPaidComparisonReader(db).compare(
            HistoricalPaidComparisonScope(version, day, Instant.parse("2026-10-30T12:00:00Z").toEpochMilli()))
        assertTrue(afterReversal.references.isEmpty())
        assertEquals(1, dao.allPaidPrices().size) // Immutable audit retained, not a current offer.
    }


    @Test fun authorizedPriceAlternativeAndShoppingProposalRemainReadOnlyAfterPaidReceipt() = runBlocking {
        // A positive synthetic cross-module chain. Trust registries are supplied by
        // the test host, not by a feed; this does not enable a real retailer.
        val version = tofu()
        val scan = store.saveReceiptScan("positive-scan",
            "TESTMARKT\n30.10.2026\nTOFU 2x 1,99\nSUMME 3,98", "MANUAL_TEXT")
        val draft = store.reviewReceiptScan(scan)
        assertTrue(dao.purchases().isEmpty())
        assertTrue(dao.allPaidPrices().isEmpty())
        val receipt = store.acceptReceiptScan("positive-payment", scan,
            purchase(version), draft.snapshot, true)
        assertEquals(receipt, store.acceptReceiptScan("positive-payment", scan,
            purchase(version), draft.snapshot, true))
        val lineId = dao.receiptLines(receipt).single().id
        val basis = review("positive-payment", lineId, version).copy(
            basisReason = "Zwei Einheiten und Warenbetrag gesondert bestätigt")
        val historicalId = store.saveHistoricalPaidPrice("positive-paid-price", basis, true)
        assertEquals(historicalId,
            store.saveHistoricalPaidPrice("positive-paid-price", basis, true))
        val historical = HistoricalPaidComparisonReader(db).compare(
            HistoricalPaidComparisonScope(version, day,
                Instant.parse("2026-10-30T12:00:00Z").toEpochMilli()))
        assertEquals(listOf(historicalId), historical.references.map { it.observationId })
        assertFalse(historical.isCurrentOffer)
        assertTrue(dao.prices().isEmpty())

        val shoppingDay = LocalDate.parse(day)
        val cutoff = OffsetDateTime.parse("2026-10-30T11:00:00Z")
        val article = de.ernaehrung.demo.data.integration.ShoppingComparabilityKernel.Article(
            foodTypeId = "tofu", attributes = mapOf("state" to "raw"),
            quantity = de.ernaehrung.demo.data.integration.ShoppingUnitRateKernel.Quantity(
                10, "g", "NET", 1, true))
        val rights = Price.DisplayPermissionRegistry { source, ref, capability, on ->
            source == "synthetic-licensed-source" && ref == "synthetic-host-grant" &&
                capability == Policy.Capability.PUBLISHED_OFFER_COLLECTION && on == shoppingDay
        }
        val stores = OfferGate.ConfirmedStoreRegistry { retailer, storeId, region, _ ->
            retailer == Policy.Retailer.LIDL && storeId == "canonical-test-store" &&
                region == "berlin"
        }
        val articles = CompareGate.ConfirmedArticleRegistry { productVersion, checked, _, _ ->
            productVersion == version && checked.foodTypeId == "tofu" &&
                checked.quantity == article.quantity
        }
        fun observed(id: String, cents: Long, deposit: Long? = 0) : CompareGate.Input {
            val request = Price.Request(Policy.Retailer.LIDL,
                Policy.Capability.PUBLISHED_OFFER_COLLECTION, version, shoppingDay,
                cutoff, "canonical-test-store", "berlin")
            val candidate = Price.Candidate(id, version, true, Policy.Retailer.LIDL,
                Policy.Capability.PUBLISHED_OFFER_COLLECTION, "synthetic-licensed-source",
                Price.Origin.EXTERNAL, Price.RightsStatus.PERMITTED, "synthetic-host-grant",
                cutoff.minusHours(1), shoppingDay, shoppingDay.plusDays(2),
                "canonical-test-store", "berlin", cents, deposit, 10_000,
                Price.Unit.GRAM, conditionsVerified = true)
            return CompareGate.Input(request, candidate,
                OfferGate.HostFacts("SALE", "CONFIRMED", "AVAILABLE", false,
                    "STORE_CONFIRMED", true), article, false)
        }
        val target = observed("synthetic-target", 250)
        val cheaper = observed("synthetic-cheaper", 100, 25)
        val beforeProposals = dao.operationCount()
        val comparison = CompareGate.compare(target, listOf(cheaper),
            permissions = rights, stores = stores, articles = articles)
        assertTrue(comparison.targetEligible)
        assertEquals(listOf("synthetic-cheaper"),
            comparison.cheaper.map { it.observationId })
        assertTrue(comparison.signals.signals.contains("RED_SAME_BIO_CHEAPER"))
        assertFalse(comparison.marketWideBestPriceProven)

        val needs = ShoppingNeedsKernel.project(ShoppingNeedsKernel.Snapshot(
            day, emptyList(), listOf(ShoppingNeedsKernel.Demand(
                "synthetic-need", "tofu", "2026-10-31",
                ShoppingNeedsKernel.Quantity(10, "g", "NET", 1, true)))),
            listOf(7))
        val pack = SuggestGate.Offer(cheaper, shelfLifeDays = 5,
            storageClass = "DRY", packageVolumeMl = 100)
        fun propose(
            offer: SuggestGate.Offer = pack,
            permissions: Price.DisplayPermissionRegistry = rights,
            storeRegistry: OfferGate.ConfirmedStoreRegistry = stores,
            articleRegistry: CompareGate.ConfirmedArticleRegistry = articles
        ) = SuggestGate.suggest(needs, 7, shoppingDay, cutoff, listOf(offer),
            SuggestGate.Budget(500, shoppingDay, shoppingDay.plusDays(6)),
            mapOf("DRY" to 1000L), permissions, storeRegistry, articleRegistry)
        val positive = propose()
        assertEquals("FEASIBLE_NOT_PURCHASED", positive.rows.single().status)
        assertEquals("synthetic-cheaper", positive.rows.single().lines.single().observationId)
        assertEquals(java.math.BigInteger.valueOf(100), positive.totalMerchandiseCents)
        assertEquals(java.math.BigInteger.valueOf(125), positive.totalCheckoutCents)
        assertEquals(java.math.BigInteger.valueOf(375), positive.budgetRemainingCents)
        assertTrue(positive.sideEffects.isEmpty())
        assertFalse(positive.marketWideBestPriceProven)

        // Independent gates: source permission, canonical store, product version,
        // null deposit, future observation and a different physical store.
        assertEquals("REVIEW", propose(permissions = Price.denyAll).rows.single().status)
        assertNull(propose(permissions = Price.denyAll).totalCheckoutCents)
        assertEquals("REVIEW",
            propose(storeRegistry = OfferGate.denyAllStores).rows.single().status)
        assertEquals("REVIEW",
            propose(articleRegistry = CompareGate.denyAllArticles).rows.single().status)
        assertNull(propose(offer = pack.copy(input = cheaper.copy(
            candidate = cheaper.candidate.copy(depositCents = null)))).totalCheckoutCents)
        assertNull(propose(offer = pack.copy(input = cheaper.copy(
            candidate = cheaper.candidate.copy(observedAt = cutoff.plusMinutes(1)))))
            .totalCheckoutCents)
        assertNull(propose(offer = pack.copy(input = cheaper.copy(
            request = cheaper.request.copy(storeId = "unconfirmed-store"),
            candidate = cheaper.candidate.copy(storeId = "unconfirmed-store"))))
            .totalCheckoutCents)
        assertEquals(beforeProposals, dao.operationCount())
        assertEquals(1, dao.purchases().size)
        assertEquals(1, dao.allPaidPrices().size)
        assertTrue(dao.prices().isEmpty())
        assertEquals(0, dao.consumptionCount())

        store.cancelPurchase("positive-reversal", ReversalInput(
            "positive-payment", day, "Synthetischer Kauf storniert"), true)
        val afterReversal = HistoricalPaidComparisonReader(db).compare(
            HistoricalPaidComparisonScope(version, day,
                Instant.parse("2026-10-30T12:00:00Z").toEpochMilli()))
        assertTrue(afterReversal.references.isEmpty())
        assertEquals(1, dao.allPaidPrices().size) // Tombstone keeps the audit.
        assertEquals(beforeProposals + 1, dao.operationCount())
    }


    @Test fun paidPriceOperationAndObservationShareOneClockInstantAcrossMidnight() = runBlocking {
        val version = tofu()
        val receipt = store.savePurchase("paid-clock-buy", purchase(version), true)
        val line = dao.receiptLines(receipt).single()
        val basis = review("paid-clock-buy", line.id, version)
            .copy(basisReason = "Bezahlte Menge und Warenpreis separat geprüft")
        val instant = Instant.parse("2026-10-30T23:59:59Z").toEpochMilli()
        var clockReads = 0
        val writer = FoodStore(db) {
            clockReads++
            if (clockReads == 1) instant else instant + 86_400_000L
        }

        val evidenceId = writer.saveHistoricalPaidPrice("paid-clock-evidence", basis, true)
        val observation = dao.allPaidPrices().single()
        assertEquals(evidenceId, observation.id)
        assertEquals(1, clockReads)
        assertEquals(instant, observation.recordedAt)
        assertEquals(instant, dao.operation("paid-clock-evidence")?.recordedAt)
        assertEquals(evidenceId, writer.saveHistoricalPaidPrice("paid-clock-evidence", basis, true))
        assertEquals(1, clockReads) // Idempotent retry does not consult the clock.
        assertTrue(dao.prices().isEmpty())
        assertEquals(0, dao.consumptionCount())
    }

    @Test fun invalidPaidPriceClockRollsBackLedgerAndObservationBeforeValidRetry() = runBlocking {
        val version = tofu()
        val receipt = store.savePurchase("paid-negative-buy", purchase(version), true)
        val line = dao.receiptLines(receipt).single()
        val basis = review("paid-negative-buy", line.id, version)
            .copy(basisReason = "Bestätigte bezahlte Einheiten")
        val before = dao.operationCount()
        val invalidClockStore = FoodStore(db) { -1L }
        try {
            invalidClockStore.saveHistoricalPaidPrice("paid-negative-evidence", basis, true)
            fail("Negative physical time must not create immutable price evidence")
        } catch (_: IllegalArgumentException) { }
        assertEquals(before, dao.operationCount())
        assertNull(dao.operation("paid-negative-evidence"))
        assertTrue(dao.allPaidPrices().isEmpty())

        val evidenceId = store.saveHistoricalPaidPrice("paid-negative-evidence", basis, true)
        assertEquals(evidenceId, dao.allPaidPrices().single().id)
        assertEquals(before + 1, dao.operationCount())
        assertTrue(dao.prices().isEmpty())
    }
}
