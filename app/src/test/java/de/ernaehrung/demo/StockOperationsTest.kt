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

    @Test fun rolledBackClockCannotSpendALaterStockCount() = runBlocking {
        val origin = dao.operation("buy")!!.recordedAt
        val countTime = origin + 60_000
        val counted = FoodStore(db) { countTime }
        val eventDay = "2026-10-30"
        counted.correctStock("count-300", StockCountInput(batch, 200_000, 300_000, eventDay, "Gewogen"), true)
        val input = WasteInput(batch, 250_000, eventDay, "Entsorgt")
        val operations = dao.operationCount()
        rejects { FoodStore(db) { countTime - 1 }.waste("waste-250", input, true) }
        assertEquals(operations, dao.operationCount())
        assertTrue(dao.movements("waste-250").isEmpty())
        assertEquals(300_000L, dao.balance(batch))
        assertEquals(batch, counted.waste("waste-250", input, true))
        assertEquals(batch, FoodStore(db) { error("Committed retry read the clock") }.waste("waste-250", input, true))
        assertEquals(50_000L, dao.balance(batch))
    }

    @Test fun earlierTransferMustLeaveEveryLaterBalanceCoveredOnlyOnItsOwnBatch() = runBlocking {
        val origin = dao.operation("buy")!!.recordedAt
        val day = "2026-10-30"
        val other = store.receive("other", BatchInput(version, source, 200_000, day), true)
        FoodStore(db) { origin + 2 }.waste("later-waste", WasteInput(batch, 150_000, day, "Entsorgt"), true)
        FoodStore(db) { origin + 3 }.correctStock("count", StockCountInput(batch, 50_000, 300_000, day, "Gewogen"), true)
        val early = FoodStore(db) { origin + 1 }
        val transfer = TransferInput(batch, target, 100_000, day, "Umlagern")
        val operations = dao.operationCount()
        val batches = dao.batchCount()
        rejects { early.transfer("uncovered", transfer, true) }
        assertEquals(operations, dao.operationCount())
        assertEquals(batches, dao.batchCount())
        assertTrue(dao.movements("uncovered").isEmpty())
        assertEquals(300_000L, dao.balance(batch))
        val covered = early.transfer("covered", transfer.copy(amount = 50_000), true)
        assertEquals(50_000L, dao.balance(covered))
        assertEquals(250_000L, dao.balance(batch))
        early.transfer("independent", transfer.copy(batchId = other), true)
        assertEquals(100_000L, dao.balance(other))
    }

    @Test fun earlierReversalCannotPushAnIntermediateBalancePastTheMaximum() = runBlocking {
        val origin = dao.operation("buy")!!.recordedAt
        val day = "2026-10-30"
        store.waste("original", WasteInput(batch, 100_000, day, "Entsorgt"), true)
        FoodStore(db) { origin + 2 }.correctStock("max", StockCountInput(batch, 100_000, Amounts.MAX, day, "Gewogen"), true)
        val later = FoodStore(db) { origin + 3 }
        later.waste("later", WasteInput(batch, 150_000, day, "Entsorgt"), true)
        val reversal = ReversalInput("original", day, "Fehlbuchung")
        rejects { FoodStore(db) { origin + 1 }.reverse("undo", reversal, true) }
        assertNull(dao.reversal("original"))
        assertNull(dao.operation("undo"))
        assertEquals(Amounts.MAX - 150_000, dao.balance(batch))
        assertEquals("original", later.reverse("undo", reversal, true))
        assertEquals(Amounts.MAX - 50_000, dao.balance(batch))
    }

    @Test fun countChecksTheConfirmedStartingQuantityAtItsOwnInstant() = runBlocking {
        val origin = dao.operation("buy")!!.recordedAt
        val later = FoodStore(db) { origin + 2 }
        val day = "2026-10-30"
        later.correctStock("later-count", StockCountInput(batch, 200_000, 300_000, day, "Gewogen"), true)
        val count = StockCountInput(batch, 300_000, 280_000, day, "Nachgezählt")
        rejects { FoodStore(db) { origin + 1 }.correctStock("retry-count", count, true) }
        assertNull(dao.operation("retry-count"))
        assertTrue(dao.movements("retry-count").isEmpty())
        assertEquals(300_000L, dao.balance(batch))
        assertEquals(batch, later.correctStock("retry-count", count, true))
        assertEquals(280_000L, dao.balance(batch))
    }

    @Test fun retrospectivelyRecordedConsumptionRequiresStockAtTheConfirmedPhysicalInstant() = runBlocking {
        val origin = dao.operation("buy")!!.recordedAt
        val day = Instant.ofEpochMilli(origin).atZone(java.time.ZoneId.of("Europe/Berlin")).toLocalDate().toString()
        val fresh = store.receive("fresh", BatchInput(version, source, 200_000, day, release = ReleaseStatus.RELEASED), true)
        val later = FoodStore(db) { origin + 2 }
        later.correctStock("later-count", StockCountInput(fresh, 200_000, 300_000, day, "Gewogen"), true)
        val input = ConsumptionInput(version, day, "Mittag", 250_000, listOf(Allocation(fresh, 250_000)), occurredAt = origin + 1)
        val recordedLater = FoodStore(db) { origin + 3 }
        rejects { recordedLater.consume("meal", input, true) }
        assertNull(dao.operation("meal"))
        assertNull(dao.day(day))
        assertEquals(0, dao.consumptionCount())
        assertEquals(300_000L, dao.balance(fresh))
        recordedLater.consume("meal", input.copy(occurredAt = origin + 2), true)
        assertEquals(1, dao.consumptionCount())
        assertEquals(50_000L, dao.balance(fresh))
    }

    @Test fun laterRecordedMealsCannotSpendTheSameHistoricalQuantityTwice() = runBlocking {
        val origin = dao.operation("buy")!!.recordedAt
        val day = Instant.ofEpochMilli(origin).atZone(java.time.ZoneId.of("Europe/Berlin")).toLocalDate().toString()
        val fresh = store.receive("fresh", BatchInput(version, source, 200_000, day, release = ReleaseStatus.RELEASED), true)
        val later = FoodStore(db) { origin + 3 }
        later.correctStock("later-count", StockCountInput(fresh, 200_000, 300_000, day, "Gewogen"), true)
        val input = ConsumptionInput(version, day, "Mittag", 150_000, listOf(Allocation(fresh, 150_000)), occurredAt = origin + 1)
        val recordedLater = FoodStore(db) { origin + 4 }
        recordedLater.consume("first", input, true)
        val second = input.copy(amount = 100_000, allocations = listOf(Allocation(fresh, 100_000)), occurredAt = origin + 2)
        rejects { recordedLater.consume("second", second, true) }
        assertNull(dao.operation("second"))
        assertEquals(1, dao.consumptionCount())
        assertEquals(150_000L, dao.balance(fresh))
        recordedLater.consume("second", second.copy(occurredAt = origin + 3), true)
        assertEquals(50_000L, dao.balance(fresh))
    }

    @Test fun productionRollsBackOutputAndPriorIngredientsWhenALaterCountCannotCoverTheLastIngredient() = runBlocking {
        val origin = dao.operation("buy")!!.recordedAt
        val day = "2026-10-30"
        val other = store.receive("other", BatchInput(version, source, 100_000, day, release = ReleaseStatus.RELEASED), true)
        val recipe = store.saveRecipe("recipe", RecipeInput("Tofu", 1_000, listOf(RecipeItemInput(version, 300_000)), "Garen"))
        val later = FoodStore(db) { origin + 2 }
        later.correctStock("count", StockCountInput(batch, 200_000, 300_000, day, "Gewogen"), true)
        val cook = ProductionInput(recipe, 1_000, listOf(Allocation(other, 50_000), Allocation(batch, 250_000)),
            target, day, true, "Gekühlt")
        val batches = dao.batchCount()
        val operations = dao.operationCount()
        rejects { FoodStore(db) { origin + 1 }.produce("cook", cook, true) }
        assertEquals(operations, dao.operationCount())
        assertEquals(batches, dao.batchCount())
        assertNull(dao.production("cook"))
        assertTrue(dao.movements("cook").isEmpty())
        assertEquals(100_000L, dao.balance(other))
        assertEquals(300_000L, dao.balance(batch))
        val output = later.produce("cook", cook, true)
        assertEquals(1_000L, dao.balance(output))
        assertEquals(50_000L, dao.balance(other))
        assertEquals(50_000L, dao.balance(batch))
    }

    @Test fun legacyCreditRequiresBothItsMovementAndItsAuthorAndAllowsEqualTime() = runBlocking {
        val origin = dao.operation("buy")!!.recordedAt
        val later = FoodStore(db) { origin + 2 }
        val earlier = FoodStore(db) { origin + 1 }
        val day = "2026-10-30"
        later.correctStock("count", StockCountInput(batch, 200_000, 300_000, day, "Gewogen"), true)
        val waste = WasteInput(batch, 250_000, day, "Entsorgt")
        val sql = db.openHelper.writableDatabase
        sql.execSQL("UPDATE stock_movements SET recordedAt = ? WHERE operationId = 'count'", arrayOf(origin + 1))
        rejects { earlier.waste("waste", waste, true) }
        sql.execSQL("UPDATE stock_movements SET recordedAt = ? WHERE operationId = 'count'", arrayOf(origin + 2))
        sql.execSQL("UPDATE operations SET recordedAt = ? WHERE id = 'count'", arrayOf(origin + 1))
        rejects { earlier.waste("waste", waste, true) }
        assertNull(dao.operation("waste"))
        later.waste("waste", waste, true)
        assertEquals(50_000L, dao.balance(batch))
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
