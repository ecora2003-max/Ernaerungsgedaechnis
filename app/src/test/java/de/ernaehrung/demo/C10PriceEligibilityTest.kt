package de.ernaehrung.demo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.backup.BackupArchiveCodec
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.c09.shopping.c10BasketNeeds
import de.ernaehrung.demo.ui.c09.shopping.c10BasketOptions
import de.ernaehrung.demo.ui.c09.shopping.c10UnrestrictedPlanReport
import de.ernaehrung.demo.ui.c09.shopping.compareC09Packs
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class C10PriceEligibilityTest {
    private lateinit var db: FoodDatabase
    private lateinit var store: FoodStore
    private val today = "2026-10-30"
    private val scope = ShoppingScope(today, today, today)
    private val appId = "de.ernaehrung.demo.c12functional"
    private fun database() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build()
    private fun clock() = Instant.parse("2026-10-30T12:00:00Z").toEpochMilli()

    @Before fun init() {
        db = database()
        store = FoodStore(db, ::clock)
    }

    @After fun close() { db.close() }

    private suspend fun plan(): String {
        val version = store.rememberProduct("p", ProductInput("Reis"))
        store.savePlan("plan", PlanInput("Freitag", today, today,
            listOf(PlanEntryInput("need", today, PlanKind.DIRECT_CONSUMPTION, version,
                amount = 350_000, unit = BaseUnit.GRAM)), "Testbedarf"))
        return version
    }

    private fun price(version: String, merchant: String, cents: Long, access: PriceAccess = PriceAccess.UNREVIEWED) =
        PriceInput(version, merchant, today, 400_000, cents, true, true, "Packung",
            today, today, true, "Gelesene Preisauszeichnung", access = access)

    @Test fun cheaperConditionalAndUnknownPricesRemainOutsideStandardComparisonAndPlanSubtotal(): Unit = runBlocking {
        val version = plan()
        val regular = store.savePrice("regular", price(version, "Regulär", 399, PriceAccess.UNCONDITIONAL))
        val app = store.savePrice("app", price(version, "App-Angebot", 1, PriceAccess.CONDITIONAL))
        val unknown = store.savePrice("unknown", price(version, "Ungeprüfte Bedingung", 2))
        val report = store.shoppingReport(scope)
        assertEquals(PriceAccess.UNCONDITIONAL, report.accessOf(regular))
        assertEquals(PriceAccess.CONDITIONAL, report.accessOf(app))
        assertEquals(PriceAccess.UNREVIEWED, report.accessOf(unknown))
        assertEquals(regular, compareC09Packs(report).choices.single().quote.offer!!.id)
        assertEquals(regular, c10BasketOptions(report, c10BasketNeeds(report, emptyList())).last().choices.single().offer.id)
        assertNull(compareC09Packs(report, "App-Angebot").total)
        // The user may inspect/save an old offer as an explicit hypothetical choice.
        // Its raw legacy quote is retained but excluded from the C10 plan and basket cost.
        store.markShopping("mark", ShoppingMarkInput(scope, version, app, false, report.items.single().snapshot))
        val selected = store.shoppingReport(scope)
        assertEquals(1L, selected.items.single().calculatedCostCents)
        assertEquals(app, selected.items.single().offer!!.id)
        val filtered = c10UnrestrictedPlanReport(selected)
        assertNull(filtered.items.single().calculatedCostCents)
        assertNull(filtered.estimatedTotalCents)
        assertTrue(filtered.incomplete)
        assertEquals(regular, compareC09Packs(selected).choices.single().quote.offer!!.id)
        assertTrue(db.foodDao().purchases().isEmpty())
        assertTrue(db.foodDao().planningBatches().isEmpty())
        // A corrected price without renewed review must never inherit the old proof.
        val changed = store.savePrice("corrected", price(version, "Regulär", 99), regular)
        val corrected = store.shoppingReport(scope)
        assertEquals(PriceAccess.UNREVIEWED, corrected.accessOf(changed))
        assertTrue(compareC09Packs(corrected).choices.isEmpty())
        assertTrue(c10BasketOptions(corrected, c10BasketNeeds(corrected, emptyList())).last().choices.isEmpty())
    }

    @Test fun reasonMarkerAloneCannotEstablishEligibilityAndReplayedReviewMustMatch(): Unit = runBlocking {
        val version = plan()
        val input = price(version, "Markt", 199)
        val legacy = store.savePrice("legacy", input)
        val verified = input.copy(access = PriceAccess.UNCONDITIONAL)
        val current = store.savePrice("verified", verified)
        assertEquals(current, store.savePrice("verified", verified))
        assertTrue(runCatching { store.savePrice("verified", input) }.isFailure)
        val forgedReason = PriceAccessEvidence.storedReason(verified)
        assertTrue(runCatching { store.savePrice("fake", input.copy(reason = forgedReason)) }.isFailure)
        val prices = db.foodDao().prices()
        val old = prices.single { it.id == legacy }
        val checked = prices.single { it.id == current }
        val oldOp = db.foodDao().operation("legacy")
        val verifiedOp = db.foodDao().operation("verified")
        assertEquals(PriceAccess.UNREVIEWED, PriceAccessEvidence.review(old.copy(reason = forgedReason), oldOp))
        assertEquals(PriceAccess.UNREVIEWED, PriceAccessEvidence.review(checked, oldOp))
        assertEquals(PriceAccess.UNREVIEWED, PriceAccessEvidence.review(checked.copy(totalCents = 1L), verifiedOp))
        assertEquals(PriceAccess.UNREVIEWED, PriceAccessEvidence.review(checked.copy(reason = checked.reason + " verändert"), verifiedOp))
        assertEquals(PriceAccess.UNCONDITIONAL, PriceAccessEvidence.review(checked, verifiedOp))
    }

    @Test fun backupRoundTripPreservesRealReviewedPriceOperationAndLegacyRemainsUnreviewed(): Unit = runBlocking {
        val version = plan()
        val verified = store.savePrice("verified", price(version, "Regulär", 299, PriceAccess.UNCONDITIONAL))
        val conditional = store.savePrice("conditional", price(version, "Coupon", 19, PriceAccess.CONDITIONAL))
        val legacy = store.savePrice("legacy", price(version, "Ungeklärt", 9))
        val original = store.captureBackup(appId, false, true)
        val bytes = BackupArchiveCodec.encode(original)
        val archive = BackupArchiveCodec.decode(bytes)
        val digest = BackupArchiveCodec.digest(bytes)
        val targetDb = database()
        try {
            val target = FoodStore(targetDb, ::clock)
            val preview = target.validateBackupForPreview(archive, appId, digest)
            assertEquals(BackupDestination.EMPTY, preview.destination)
            assertEquals(BackupRestoreStatus.RESTORED, target.restoreBackup("restore", archive, digest, appId, true,
                preview.destination).status)
            assertEquals(db.foodDao().prices(), targetDb.foodDao().prices())
            assertEquals(db.foodDao().operation("verified"), targetDb.foodDao().operation("verified"))
            assertEquals(db.foodDao().operation("conditional"), targetDb.foodDao().operation("conditional"))
            val report = target.shoppingReport(scope)
            assertEquals(PriceAccess.UNCONDITIONAL, report.accessOf(verified))
            assertEquals(PriceAccess.CONDITIONAL, report.accessOf(conditional))
            assertEquals(PriceAccess.UNREVIEWED, report.accessOf(legacy))
            assertEquals(verified, compareC09Packs(report).choices.single().quote.offer!!.id)
            assertEquals(verified, c10BasketOptions(report, c10BasketNeeds(report, emptyList())).last().choices.single().offer.id)
        } finally { targetDb.close() }
    }
}
