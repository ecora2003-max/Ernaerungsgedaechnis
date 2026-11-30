package de.ernaehrung.demo

import android.content.Context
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TimedMealStockRoomTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val file = "meal-time-${UUID.randomUUID()}.db"
    private lateinit var db: FoodDatabase
    private lateinit var store: FoodStore
    private val dao get() = db.foodDao()
    private val day = "2026-10-30"
    private val morning = Instant.parse("2026-10-30T08:00:00Z").toEpochMilli()
    private val noon = morning + 4 * 3_600_000
    private var now = morning
    private lateinit var product: String
    private lateinit var shelf: String

    private fun open() {
        db = Room.databaseBuilder(context, FoodDatabase::class.java, file).build()
        store = FoodStore(db) { now }
    }
    @Before fun setup() = runBlocking {
        open()
        product = store.rememberProduct("product", ProductInput("Reis", energyKcal = 0.0))
        shelf = store.addLocation("shelf", "Fach", true)
    }
    @After fun close() { db.close(); context.deleteDatabase(file) }
    private suspend fun receive(key: String, expiry: String, release: ReleaseStatus = ReleaseStatus.RELEASED) =
        store.receive(key, BatchInput(product, shelf, 100_000, day, useBy = expiry, release = release), true)
    private suspend fun preview(amount: Long) = store.previewTimedMealStock(product, amount, day, noon)
    private suspend fun reject(action: suspend () -> Unit) {
        try { action(); fail("A stale or impossible timed meal was accepted") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun earlierExpiryReceivedAfterTheMealCannotDisplaceAnOlderBatchAndRetriesSurviveReopening() = runBlocking {
        val old = receive("old", "2026-11-05")
        now = noon + 1
        val late = receive("late", "2026-10-31")
        val operations = dao.operationCount()
        val ordinary = MealStockPreviews.build(dao.allVersions(), dao.planningBatches(), dao.allLocations(), product, 50_000, day, day)
        assertEquals(late, ordinary.allocations.single().batchId)
        val timed = preview(50_000)
        assertEquals(listOf(PlannedAllocation(old, 50_000)), timed.allocations)
        assertEquals(late, timed.timeLimits.single().batchId)
        assertTrue(timed.complete)
        assertEquals(operations, dao.operationCount())
        val input = ConsumptionInput(product, day, "Mittag", 50_000, listOf(Allocation(old, 50_000)), occurredAt = noon)
        val proof = requireNotNull(timed.digest)
        reject { store.consumeReviewedTimedMeal("meal", input.copy(allocations = listOf(Allocation(late, 50_000))), proof, true) }
        reject { store.consumeReviewedTimedMeal("meal", input, proof, false) }
        assertEquals(operations, dao.operationCount())
        val meal = store.consumeReviewedTimedMeal("meal", input, proof, true)
        db.close(); open()
        assertEquals(meal, store.consumeReviewedTimedMeal("meal", input, proof, true))
        reject { store.consumeReviewedTimedMeal("meal", input.copy(quality = Quality.ESTIMATED), proof, true) }
        assertEquals(50_000L, dao.balance(old)); assertEquals(100_000L, dao.balance(late))
        assertEquals(noon, dao.consumption(meal)!!.occurredAt)
        assertEquals(operations + 1, dao.operationCount())
    }

    @Test fun reviewedMealAndItsMovementsShareOneCommitInstantAndRetryNeverReadsTheClock() = runBlocking {
        val hour = 3_600_000L
        val mealAt = morning // 09:00 in Berlin on the fixture day
        val reviewAt = mealAt + 2 * hour
        val committed = mealAt + 3 * hour
        val regressedClock = mealAt + hour
        val batch = receive("received", "2026-11-02")
        now = reviewAt
        store.reviewBatch("review", BatchReviewInput(batch, null, day, null, "2026-11-02", null, null,
            ReleaseStatus.RELEASED, "Geprüft", "Sichtprüfung", true), true)
        val expected = requireNotNull(store.previewTimedMealStock(product, 10_000, day, mealAt).digest)
        val input = ConsumptionInput(product, day, "Frühstück", 10_000, listOf(Allocation(batch, 10_000)), occurredAt = mealAt)
        var reads = 0
        val stepping = FoodStore(db) { if (reads++ == 0) committed else regressedClock }
        val meal = stepping.consumeReviewedTimedMeal("reviewed", input, expected, true)
        assertEquals(committed, dao.operation("reviewed")!!.recordedAt)
        assertEquals(committed, dao.movements("reviewed").single().recordedAt)
        assertEquals(1, reads)
        assertEquals(meal, stepping.consumeReviewedTimedMeal("reviewed", input, expected, true))
        assertEquals(1, reads)
        assertEquals(1, dao.consumptionCount())
        assertEquals(90_000L, dao.balance(batch))
    }

    @Test fun laterRecordedEarlyDebitAndSubsequentRestockBoundEveryIntermediateBalance() = runBlocking {
        val first = receive("first", "2026-10-31")
        val reserve = receive("reserve", "2026-11-10")
        now = noon + 2_000
        store.correctStock("restock", StockCountInput(first, 100_000, 200_000, day, "Nachgezählt"), true)
        now = noon + 3_000
        store.consume("earlier", ConsumptionInput(product, day, "Frühere Mahlzeit", 90_000,
            listOf(Allocation(first, 90_000)), occurredAt = noon + 1_000), true)
        assertEquals(110_000L, dao.balance(first))
        val timed = preview(80_000)
        assertEquals(listOf(PlannedAllocation(first, 10_000), PlannedAllocation(reserve, 70_000)), timed.allocations)
        assertEquals(10_000L, timed.timeLimits.single().available)
        val input = ConsumptionInput(product, day, "Mittag", 80_000, timed.allocations.map { Allocation(it.batchId, it.amount) },
            occurredAt = noon)
        store.consumeReviewedTimedMeal("reviewed", input, requireNotNull(timed.digest), true)
        assertEquals(100_000L, dao.balance(first)); assertEquals(30_000L, dao.balance(reserve))
    }

    @Test fun laterReleaseCannotRewriteHistoricalSafetyAndANewReviewWithdrawsAPreviousDigest() = runBlocking {
        val safe = receive("safe", "2026-11-07")
        val unclear = receive("unclear", "2026-10-31", ReleaseStatus.UNCHECKED)
        now = noon + 10
        val initial = preview(10_000)
        assertEquals(safe, initial.allocations.single().batchId)
        val input = ConsumptionInput(product, day, "Mittag", 10_000, listOf(Allocation(safe, 10_000)), occurredAt = noon)
        store.reviewBatch("release", BatchReviewInput(unclear, null, day, null, "2026-10-31", null, null,
            ReleaseStatus.RELEASED, "Heute geprüft", "Spätere Freigabe", true), true)
        val changed = preview(10_000)
        assertEquals(safe, changed.allocations.single().batchId)
        assertEquals(StockExclusionReason.NOT_RELEASED, changed.excluded.single { it.batchId == unclear }.reason)
        assertNotEquals(initial.digest, changed.digest)
        val operations = dao.operationCount()
        reject { store.consumeReviewedTimedMeal("stale", input, requireNotNull(initial.digest), true) }
        assertEquals(operations, dao.operationCount()); assertEquals(0, dao.consumptionCount())
    }

    @Test fun equalCurrentAndHistoricalAmountsStillRequireANewReviewAfterTwoCompensatingCounts() = runBlocking {
        val batch = receive("counted", "2026-11-04")
        now = noon + 1000
        val before = preview(10_000)
        store.correctStock("more", StockCountInput(batch, 100_000, 110_000, day, "Nachgezählt"), true)
        now++
        store.correctStock("less", StockCountInput(batch, 110_000, 100_000, day, "Erneut nachgezählt"), true)
        val after = preview(10_000)
        assertEquals(before.allocations, after.allocations)
        assertEquals(before.timeLimits, after.timeLimits)
        assertNotEquals(before.digest, after.digest)
        val input = ConsumptionInput(product, day, "Mittag", 10_000, listOf(Allocation(batch, 10_000)), occurredAt = noon)
        val operations = dao.operationCount()
        reject { store.consumeReviewedTimedMeal("meal", input, requireNotNull(before.digest), true) }
        assertEquals(operations, dao.operationCount())
        assertEquals(100_000L, dao.balance(batch))
    }

    @Test fun invalidOriginsFutureInstantsAndLaterCalendarBookingsNeverProduceBookableReview() = runBlocking {
        val batch = receive("origin", "2026-11-04")
        now = noon + 1000
        reject { store.previewTimedMealStock(product, 10_000, day, now + 1) }
        reject { store.previewTimedMealStock(product, 10_000, "2026-10-29", noon) }
        db.openHelper.writableDatabase.execSQL("UPDATE stock_movements SET occurredAt=? WHERE operationId='origin'", arrayOf(noon + 1000))
        reject { preview(10_000) }
        db.openHelper.writableDatabase.execSQL("UPDATE stock_movements SET occurredAt=NULL WHERE operationId='origin'")
        now += 86_400_000
        store.waste("later-day", WasteInput(batch, 10_000, "2026-10-31", "Verderb"), true)
        val blocked = preview(10_000)
        assertFalse(blocked.complete)
        assertEquals(batch, blocked.timeLimits.single().batchId)
        db.openHelper.writableDatabase.execSQL("UPDATE operations SET resultId='wrong-batch' WHERE id='origin'")
        val count = dao.operationCount()
        reject { preview(10_000) }
        assertEquals(count, dao.operationCount()); assertEquals(90_000L, dao.balance(batch))
    }
}
