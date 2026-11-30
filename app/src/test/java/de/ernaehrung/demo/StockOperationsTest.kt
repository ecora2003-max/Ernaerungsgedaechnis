package de.ernaehrung.demo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StockOperationsTest {
    private lateinit var db: FoodDatabase
    private lateinit var store: FoodStore
    private lateinit var version: String
    private lateinit var source: String
    private lateinit var target: String
    private lateinit var batch: String
    private val dao get() = db.foodDao()
    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build()
        store = FoodStore(db) { 1_800_000_000_000L }
        version = store.rememberProduct("p", ProductInput("Tofu"))
        source = store.addLocation("s", "Kühlschrank", true)
        target = store.addLocation("t", "Zweiter Kühlschrank", true)
        batch = store.receive("buy", BatchInput(version, source, 200_000, "2026-10-30", "2026-11-01", "2026-11-02", ReleaseStatus.RELEASED, "Etikett geprüft"), true)
    }
    @After fun close() { db.close() }
    private suspend fun rejects(action: suspend () -> Unit) {
        try { action(); fail("Transaction should be rejected") } catch (_: IllegalArgumentException) { }
    }
    @Test fun transferConservesStockAndProvenanceAndDoesNotSilentlyGrantSafety() = runBlocking {
        val input = TransferInput(batch, target, 75_000, "2026-10-30", "Aufteilen")
        val moved = store.transfer("move", input, true)
        assertEquals(moved, store.transfer("move", input, true))
        assertEquals(125_000L, dao.balance(batch)); assertEquals(75_000L, dao.balance(moved))
        val before = dao.batch(batch)!!; val after = dao.batch(moved)!!
        assertEquals(batch, after.parentBatchId)
        assertEquals(before.versionId, after.versionId); assertEquals(before.acquiredOn, after.acquiredOn)
        assertEquals(before.bestBefore, after.bestBefore); assertEquals(before.useBy, after.useBy)
        assertEquals(ReleaseStatus.UNCHECKED, after.release)
        assertEquals(0L, dao.movements("move").sumOf { it.delta })
        assertEquals(200_000L, store.catalog().first().single().stockAmount)
        assertEquals(0, dao.consumptionCount())
    }
    @Test fun invalidOrUnconfirmedTransferLeavesNoTargetOrMovement() = runBlocking {
        val before = store.batches().first().size
        rejects { store.transfer("missing", TransferInput(batch, "missing", 50_000, "2026-10-30", "Umräumen"), true) }
        rejects { store.transfer("too-much", TransferInput(batch, target, 201_000, "2026-10-30", "Umräumen"), true) }
        rejects { store.transfer("same", TransferInput(batch, source, 50_000, "2026-10-30", "Umräumen"), true) }
        rejects { store.transfer("no", TransferInput(batch, target, 50_000, "2026-10-30", "Umräumen"), false) }
        assertEquals(before, store.batches().first().size)
        assertEquals(200_000L, dao.balance(batch)); assertNull(dao.operation("too-much"))
    }
    @Test fun wasteAndCountCorrectionsPreserveTheOriginalAndProtectAgainstStaleCounts() = runBlocking {
        val original = dao.movements("buy").single()
        val waste = WasteInput(batch, 30_000, "2026-10-30", "Verdorben")
        store.waste("waste", waste, true); store.waste("waste", waste, true)
        assertEquals(170_000L, dao.balance(batch)); assertEquals(0, dao.consumptionCount())
        rejects { store.correctStock("stale", StockCountInput(batch, 200_000, 160_000, "2026-10-30", "Gewogen"), true) }
        store.correctStock("count", StockCountInput(batch, 170_000, 160_000, "2026-10-30", "Gewogen"), true)
        assertEquals(-10_000L, dao.movements("count").single().delta)
        assertEquals(original, dao.movements("buy").single())
        store.correctStock("empty", StockCountInput(batch, 160_000, 0, "2026-10-30", "Leer"), true)
        assertEquals(0L, dao.balance(batch)); assertNull(dao.operation("stale"))
    }
    @Test fun reversalIsLinkedIdempotentAndNeverReversesAReversal() = runBlocking {
        store.waste("waste", WasteInput(batch, 50_000, "2026-10-30", "Irrtum"), true)
        val original = dao.movements("waste").single()
        val first = store.reverse("undo", ReversalInput("waste", "2026-10-30", "Nicht entsorgt"), true)
        assertEquals(first, store.reverse("undo", ReversalInput("waste", "2026-10-30", "Nicht entsorgt"), true))
        assertEquals(200_000L, dao.balance(batch))
        assertEquals(original.id, dao.movements("undo").single().reversesId)
        assertEquals(original, dao.movements("waste").single())
        rejects { store.reverse("twice", ReversalInput("waste", "2026-10-30", "Nochmal"), true) }
        rejects { store.reverse("undo-undo", ReversalInput("undo", "2026-10-30", "Nochmal"), true) }
    }
    @Test fun reversingConsumptionRestoresStockAndRemovesItOnlyFromActiveNutrition() = runBlocking {
        val meal = store.consume("eat", ConsumptionInput(version, "2026-10-30", "Mittag", 50_000, listOf(Allocation(batch, 50_000))), true)
        assertEquals(1, dao.activeConsumptionCount())
        store.reverse("undo", ReversalInput("eat", "2026-10-30", "Nicht gegessen"), true)
        assertEquals(200_000L, dao.balance(batch)); assertEquals(0, dao.activeConsumptionCount())
        assertNotNull(dao.consumption(meal)); assertEquals(1, dao.consumptionCount())
        assertEquals(DayStatus.PARTIAL, dao.day("2026-10-30")!!.status)
    }
    @Test fun dependentEventsMustBeReversedBeforeTheirSourceAndTransferUndoesBothSides() = runBlocking {
        val moved = store.transfer("move", TransferInput(batch, target, 100_000, "2026-10-30", "Umräumen", true), true)
        store.consume("eat", ConsumptionInput(version, "2026-10-30", "Mittag", 10_000, listOf(Allocation(moved, 10_000))), true)
        rejects { store.reverse("undo-buy", ReversalInput("buy", "2026-10-30", "Irrtum"), true) }
        rejects { store.reverse("undo-move", ReversalInput("move", "2026-10-30", "Irrtum"), true) }
        assertNull(dao.operation("undo-move"))
        store.reverse("undo-eat", ReversalInput("eat", "2026-10-30", "Irrtum"), true)
        store.reverse("undo-move", ReversalInput("move", "2026-10-30", "Irrtum"), true)
        assertEquals(200_000L, dao.balance(batch)); assertEquals(0L, dao.balance(moved))
        store.reverse("undo-buy", ReversalInput("buy", "2026-10-30", "Irrtum"), true)
        assertEquals(0L, dao.balance(batch))
    }
    @Test fun concurrentWasteAndTransferCannotOverdraw() = runBlocking {
        val outcomes = coroutineScope { listOf(
            async(Dispatchers.IO) { try { store.waste("w", WasteInput(batch, 150_000, "2026-10-30", "Entsorgt"), true); true } catch (_: IllegalArgumentException) { false } },
            async(Dispatchers.IO) { try { store.transfer("m", TransferInput(batch, target, 150_000, "2026-10-30", "Umräumen"), true); true } catch (_: IllegalArgumentException) { false } }
        ).awaitAll() }
        assertEquals(1, outcomes.count { it }); assertEquals(50_000L, dao.balance(batch))
    }

    @Test fun backdatedCorrectionsAndResurrectingCancelledBatchAreRejected() = runBlocking {
        store.waste("later", WasteInput(batch, 10_000, "2026-10-31", "Entsorgt"), true)
        rejects { store.correctStock("backdated", StockCountInput(batch, 190_000, 180_000, "2026-10-30", "Rückdatiert"), true) }
        store.reverse("undo-waste", ReversalInput("later", "2026-10-31", "Irrtum"), true)
        store.reverse("undo-buy", ReversalInput("buy", "2026-10-31", "Irrtum"), true)
        rejects { store.correctStock("resurrect", StockCountInput(batch, 0, 100_000, "2026-10-31", "Doch vorhanden"), true) }
        assertEquals(0L, dao.balance(batch)); assertNull(dao.operation("resurrect"))
    }

    @Test fun stockLedgerUsesOnePhysicalTimeAcrossBerlinMidnightForEveryMovement() = runBlocking {
        val beforeMidnight = Instant.parse("2026-10-30T22:59:59.999Z").toEpochMilli()
        val afterMidnight = beforeMidnight + 1L // Berlin changes from 30 to 31 October.
        // The shared fixture was created later; this source must physically exist
        // before the moving-clock transfer, not just on the same calendar date.
        val sourceStore = FoodStore(db) { beforeMidnight - 60_000L }
        val sourceVersion = sourceStore.rememberProduct("midnight-product", ProductInput("Tofu vor Mitternacht"))
        batch = sourceStore.receive("midnight-receipt",
            BatchInput(sourceVersion, source, 200_000, "2026-10-30", release = ReleaseStatus.RELEASED), true)
        suspend fun verify(key: String, action: suspend () -> Unit) {
            var clockReads = 0
            store = FoodStore(db) {
                clockReads++
                if (clockReads == 1) beforeMidnight else afterMidnight
            }
            action()
            assertEquals("One clock read for $key", 1, clockReads)
            assertEquals(beforeMidnight, dao.operation(key)!!.recordedAt)
            val movements = dao.movements(key)
            assertTrue("Expected stock movements for $key", movements.isNotEmpty())
            assertTrue("Operation and movements must share the same time", movements.all { it.recordedAt == beforeMidnight })
        }
        verify("move") {
            store.transfer("move", TransferInput(batch, target, 20_000, "2026-10-30", "Umräumen"), true)
        }
        verify("waste") {
            store.waste("waste", WasteInput(batch, 10_000, "2026-10-30", "Verdorben"), true)
        }
        verify("count") {
            store.correctStock("count", StockCountInput(batch, 170_000, 160_000, "2026-10-30", "Nachgezählt"), true)
        }
        verify("undo") {
            store.reverse("undo", ReversalInput("waste", "2026-10-30", "Doch nicht entsorgt"), true)
        }
        assertEquals(170_000L, dao.balance(batch))
        assertEquals(20_000L, dao.movements("move").filter { it.delta > 0 }.single().delta)
    }

    @Test fun transferRejectsFutureSourceOriginButAllowsLaterTransferAndClockFreeReplay() = runBlocking {
        val base = 1_800_000_000_000L
        val late = FoodStore(db) { base + 120_000L }
        val futureBatch = late.receive("future-receipt",
            BatchInput(version, source, 40_000, "2026-10-30", release = ReleaseStatus.RELEASED), true)
        val input = TransferInput(futureBatch, target, 10_000, "2026-10-30", "Später umräumen")
        val count = dao.operationCount()
        rejects { FoodStore(db) { base }.transfer("before-receipt", input, true) }
        assertNull(dao.operation("before-receipt"))
        assertTrue(dao.movements("before-receipt").isEmpty())
        assertEquals(count, dao.operationCount())
        assertEquals(40_000L, dao.balance(futureBatch))

        val moved = late.transfer("after-receipt", input, true)
        assertEquals(30_000L, dao.balance(futureBatch))
        assertEquals(10_000L, dao.balance(moved))
        assertEquals(moved, FoodStore(db) {
            error("Idempotent transfer replay must not consult the clock")
        }.transfer("after-receipt", input, true))
    }

    @Test fun wasteAndCountsRespectBatchCreationTimeAndReplayCommittedHistoricalDates() = runBlocking {
        val recordedAt = dao.operation("buy")!!.recordedAt
        val tooEarly = FoodStore(db) { recordedAt - 1 }
        val waste = WasteInput(batch, 30_000, "2026-10-30", "Verdorben")
        val count = StockCountInput(batch, 170_000, 150_000, "2026-10-30", "Gewogen")
        val operations = dao.operationCount()
        rejects { tooEarly.waste("early-waste", waste, true) }
        rejects { tooEarly.correctStock("early-count", count.copy(expectedBefore = 200_000), true) }
        assertEquals(operations, dao.operationCount())
        assertTrue(dao.movements("early-waste").isEmpty())
        assertTrue(dao.movements("early-count").isEmpty())
        assertEquals(200_000L, dao.balance(batch))

        val sameTime = FoodStore(db) { recordedAt }
        sameTime.waste("waste", waste, true)
        sameTime.correctStock("count", count, true)
        val retry = FoodStore(db) { error("Committed writes must replay before reading the clock") }
        assertEquals(batch, retry.waste("waste", waste, true))
        assertEquals(batch, retry.correctStock("count", count, true))
        assertEquals(150_000L, dao.balance(batch))
        assertEquals(operations + 2, dao.operationCount())
    }

    @Test fun reversalCannotPrecedeItsOriginalOperationEvenWithoutStockMovements() = runBlocking {
        val recordedAt = dao.operation("buy")!!.recordedAt + 1_000
        val later = FoodStore(db) { recordedAt }
        val earlier = FoodStore(db) { recordedAt - 1 }
        val eventDay = "2026-10-30"
        later.consume("meal", ConsumptionInput(version, eventDay, "Ohne Lagerbezug", 50_000), true)
        assertTrue(dao.movements("meal").isEmpty())
        val reversal = ReversalInput("meal", eventDay, "Irrtum")
        val operations = dao.operationCount()
        rejects { earlier.reverse("undo", reversal, true) }
        assertNull(dao.reversal("meal"))
        assertNull(dao.operation("undo"))
        assertEquals(operations, dao.operationCount())
        assertEquals(1, dao.activeConsumptionCount())

        assertEquals("meal", later.reverse("undo", reversal, true))
        assertEquals("meal", FoodStore(db) { error("Committed reversal replay read the clock") }
            .reverse("undo", reversal, true))
        assertEquals(0, dao.activeConsumptionCount())
        assertEquals(operations + 1, dao.operationCount())
    }

    @Test fun reversalChecksEverySourceMovementBeforeApplyingEitherSideOfATransfer() = runBlocking {
        val recordedAt = dao.operation("buy")!!.recordedAt
        val moved = store.transfer("move", TransferInput(batch, target, 25_000, "2026-10-30", "Umräumen"), true)
        // Older writers could sample the clock separately for a movement and its parent operation.
        db.openHelper.writableDatabase.execSQL("UPDATE stock_movements SET recordedAt = ? WHERE operationId = ? AND batchId = ?",
            arrayOf(recordedAt + 1, "move", moved))
        val operations = dao.operationCount()
        val reversal = ReversalInput("move", "2026-10-30", "Korrektur")
        rejects { store.reverse("undo", reversal, true) }
        assertEquals(operations, dao.operationCount())
        assertNull(dao.reversal("move"))
        assertTrue(dao.movements("undo").isEmpty())
        assertEquals(175_000L, dao.balance(batch))
        assertEquals(25_000L, dao.balance(moved))
        assertEquals("move", FoodStore(db) { recordedAt + 1 }.reverse("undo", reversal, true))
        assertEquals(200_000L, dao.balance(batch))
        assertEquals(0L, dao.balance(moved))
    }

    @Test fun transferRejectsUnrelatedOriginEvenWhenTimestampIsValid() = runBlocking {
        val other = store.receive("other-receipt",
            BatchInput(version, source, 20_000, "2026-10-30", release = ReleaseStatus.RELEASED), true)
        assertNotEquals(batch, other)
        db.openHelper.writableDatabase.execSQL(
            "UPDATE batches SET originOperationId = 'other-receipt' WHERE id = ?", arrayOf(batch))
        val before = dao.operationCount()
        rejects { store.transfer("forged-origin", TransferInput(batch, target,
            10_000, "2026-10-30", "Umräumen"), true) }
        assertEquals(before, dao.operationCount())
        assertNull(dao.operation("forged-origin"))
        assertTrue(dao.movements("forged-origin").isEmpty())
        assertEquals(200_000L, dao.balance(batch))
        db.openHelper.writableDatabase.execSQL(
            "UPDATE batches SET originOperationId = 'buy' WHERE id = ?", arrayOf(batch))
        assertNotNull(store.transfer("valid-origin", TransferInput(batch, target,
            10_000, "2026-10-30", "Umräumen"), true))
    }

    @Test fun invalidStockClockRollsBackAllKindsButCommittedRetryDoesNotReadClock() = runBlocking {
        val input = TransferInput(batch, target, 20_000, "2026-10-30", "Umräumen")
        val moved = store.transfer("good", input, true)
        val originalCount = dao.operationCount()
        val originalBalance = dao.balance(batch)
        var clockReads = 0
        store = FoodStore(db) { clockReads++; -1L }
        rejects { store.transfer("invalid-transfer", TransferInput(batch, target, 5_000, "2026-10-30", "Nochmals"), true) }
        rejects { store.waste("invalid-waste", WasteInput(batch, 5_000, "2026-10-30", "Verdorben"), true) }
        rejects { store.correctStock("invalid-count", StockCountInput(batch, 180_000, 175_000, "2026-10-30", "Nachgezählt"), true) }
        rejects { store.reverse("invalid-undo", ReversalInput("good", "2026-10-30", "Irrtum"), true) }
        assertEquals(4, clockReads)
        assertEquals(originalCount, dao.operationCount())
        assertEquals(originalBalance, dao.balance(batch))
        assertEquals(20_000L, dao.balance(moved))
        assertNull(dao.reversal("good"))
        for (key in listOf("invalid-transfer", "invalid-waste", "invalid-count", "invalid-undo")) {
            assertNull(dao.operation(key))
            assertTrue(dao.movements(key).isEmpty())
        }
        assertEquals(moved, store.transfer("good", input, true))
        assertEquals("Idempotent replay must not consult the invalid clock", 4, clockReads)
    }
}
