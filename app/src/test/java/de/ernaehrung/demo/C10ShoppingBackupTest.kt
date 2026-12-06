package de.ernaehrung.demo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.backup.BackupArchive
import de.ernaehrung.demo.data.backup.BackupArchiveCodec
import de.ernaehrung.demo.data.backup.BackupCell
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** Exercise the real typed backup and Room restoration, not a reconstruction of list entries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class C10ShoppingBackupTest {
    private lateinit var sourceDb: FoodDatabase
    private lateinit var targetDb: FoodDatabase
    private lateinit var source: FoodStore
    private lateinit var target: FoodStore
    private val today = "2026-10-30"
    private val appId = "de.ernaehrung.demo.c12functional"
    private var now = Instant.parse("2026-10-30T12:00:00Z").toEpochMilli()

    @Before fun init() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        sourceDb = Room.inMemoryDatabaseBuilder(context, FoodDatabase::class.java).build()
        targetDb = Room.inMemoryDatabaseBuilder(context, FoodDatabase::class.java).build()
        source = FoodStore(sourceDb) { now }
        target = FoodStore(targetDb) { now }
    }

    @After fun close() {
        targetDb.close()
        sourceDb.close()
    }

    private data class Fixture(val receiptId: String, val archive: BackupArchive, val digest: String)

    private suspend fun fixture(): Fixture {
        val version = source.rememberProduct("p", ProductInput("Reis"))
        val location = source.addLocation("place", "Küche", true)
        val intents = source.c10ShoppingIntents
        intents.add(version, "", BaseUnit.GRAM, 350_000, false)
        val first = intents.entries().single()
        intents.change(first, checked = true)
        // Free text without an inferred product and a separate, manually confirmed refill.
        intents.add(null, "Hafer unbekannt", BaseUnit.GRAM, 500_000, false)
        intents.add(version, "", BaseUnit.GRAM, 100_000, true)
        intents.add(null, "Diesen Wunsch entfernt", BaseUnit.GRAM, 20_000, false)
        intents.change(intents.entries().single { it.intent.name == "Diesen Wunsch entfernt" }, remove = true)
        now += 1_000
        source.savePurchase("purchase", PurchaseInput("Markt", today, 199, listOf(
            PurchaseLineInput("REIS", "Reis", version, 200_000, BaseUnit.GRAM, 199)
        ), "Tatsächlich bezahlt"), true)
        val receipt = sourceDb.foodDao().receipts().single()
        val line = sourceDb.foodDao().receiptLines(receipt.id).single()
        assertTrue(intents.previewReceipt(receipt.id).isEmpty())
        source.bookPurchaseLine("storage", PurchaseStockInput(line.id,
            BatchInput(version, location, 200_000, today, useBy = today, release = ReleaseStatus.RELEASED),
            true, "Gewogen", "Tatsächlich eingeräumt"), true)
        val matches = intents.previewReceipt(receipt.id)
        assertEquals(1, matches.size)
        assertEquals(first.intent.id, matches.single().record.intentId)
        assertEquals(200_000L, matches.single().record.amount)
        intents.reconcileReceipt(receipt.id, matches, true)
        assertEquals(150_000L, intents.entries().single { it.intent.id == first.intent.id }.remaining)
        assertTrue(intents.previewReceipt(receipt.id).isEmpty())

        val captured = source.captureBackup(appId, false, true)
        val bytes = BackupArchiveCodec.encode(captured)
        val decoded = BackupArchiveCodec.decode(bytes)
        assertEquals(captured, decoded)
        assertEquals(22, decoded.databaseVersion)
        assertEquals(4, decoded.tables.single { it.name == "c10_shopping_intents" }.rows.size)
        assertEquals(1, decoded.tables.single { it.name == "c10_shopping_reconciliations" }.rows.size)
        return Fixture(receipt.id, decoded, BackupArchiveCodec.digest(bytes))
    }

    @Test fun v22RestorePreservesPartiallyReconciledReceiptAndIntentAndCannotReplay() : Unit = runBlocking {
        val fixture = fixture()
        val before = target.validateBackupForPreview(fixture.archive, appId, fixture.digest)
        assertFalse(before.olderSchema)
        assertEquals(BackupDestination.EMPTY, before.destination)
        assertTrue(runCatching {
            target.restoreBackup("unconfirmed", fixture.archive, fixture.digest, appId, false, before.destination)
        }.isFailure)
        assertTrue(runCatching {
            target.restoreBackup("wrong-digest", fixture.archive, "changed", appId, true, before.destination)
        }.isFailure)
        assertEquals(0, targetDb.foodDao().operationCount())
        assertTrue(target.c10ShoppingIntents.entries().isEmpty())

        val restored = target.restoreBackup("restore", fixture.archive, fixture.digest, appId, true, before.destination)
        assertEquals(BackupRestoreStatus.RESTORED, restored.status)
        assertEquals(fixture.digest, restored.digest)
        assertEquals(fixture.archive.tables.sumOf { it.rows.size }, restored.rows)
        // Compare all persisted typed cells exactly; only the real restore operation is new.
        val after = target.captureBackup(appId, false, true)
        val oldTables = fixture.archive.tables.associateBy { it.name }
        after.tables.forEach { table ->
            val old = oldTables.getValue(table.name)
            assertEquals(old.columns, table.columns)
            if (table.name == "operations") {
                assertEquals(old.rows.size + 1, table.rows.size)
                assertTrue(table.rows.containsAll(old.rows))
            } else assertEquals("Changed table: ${table.name}", old.rows, table.rows)
        }

        assertEquals(source.c10ShoppingIntents.entries(), target.c10ShoppingIntents.entries())
        assertEquals(sourceDb.foodDao().purchases(), targetDb.foodDao().purchases())
        assertEquals(sourceDb.foodDao().planningBatches(), targetDb.foodDao().planningBatches())
        assertTrue(target.c10ShoppingIntents.previewReceipt(fixture.receiptId).isEmpty())
        assertEquals(BackupDestination.ALREADY_ACCOUNTED_FOR,
            target.validateBackupForPreview(fixture.archive, appId, fixture.digest).destination)
        val count = targetDb.foodDao().operationCount()
        val oldIntentRows = target.c10ShoppingIntents.entries()
        // A later list change must not be overwritten by reopening the old file.
        val editable = oldIntentRows.single { it.intent.kind == "MANUAL" && it.intent.versionId != null }
        target.c10ShoppingIntents.change(editable, checked = false)
        val changed = target.c10ShoppingIntents.entries()
        assertNotEquals(oldIntentRows, changed)
        for (key in listOf("restore", "second-attempt")) {
            val result = target.restoreBackup(key, fixture.archive, fixture.digest, appId, true)
            assertEquals(BackupRestoreStatus.ALREADY_PRESENT, result.status)
            assertEquals(0, result.rows)
        }
        assertEquals(count, targetDb.foodDao().operationCount())
        assertEquals(changed, target.c10ShoppingIntents.entries())
        assertTrue(target.c10ShoppingIntents.previewReceipt(fixture.receiptId).isEmpty())
    }

    @Test fun malformedC10EvidenceRejectedBeforeAnyRestoreWrite() : Unit = runBlocking {
        val valid = fixture().archive
        val match = valid.tables.single { it.name == "c10_shopping_reconciliations" }
        val intentId = match.rows.single()[match.columns.indexOf("intentId")]
        // Every tampered archive is correctly encoded with its *own* digest; these are
        // domain-validation failures, not simply a digest/envelope mismatch.
        val badArchives = listOf(
            changeCell(valid, "c10_shopping_reconciliations", "amount", BackupCell.Integer(200_001)),
            changeCell(valid, "c10_shopping_reconciliations", "purchaseOperationId", BackupCell.Text("storage")),
            changeCell(valid, "c10_shopping_reconciliations", "stockOperationId", BackupCell.Text("purchase")),
            changeCell(valid, "c10_shopping_reconciliations", "intentId", BackupCell.Text("missing")),
            changeCell(valid, "c10_shopping_intents", "checked", BackupCell.Integer(2)),
            changeCell(valid, "c10_shopping_intents", "kind", BackupCell.Text("INVALID")),
            changeCell(valid, "c10_shopping_intents", "amount", BackupCell.Integer(0)),
            changeCell(valid, "c10_shopping_intents", "amount", BackupCell.Integer(199_999), "id" to intentId),
            changeCell(valid, "c10_shopping_intents", "unit", BackupCell.Text(BaseUnit.MILLILITRE.name), "id" to intentId),
            changeCell(valid, "c10_shopping_intents", "createdAt", BackupCell.Integer(now + 1), "id" to intentId),
            changeCell(valid, "operations", "kind", BackupCell.Text("PRICE"), "id" to BackupCell.Text("purchase")),
            changeCell(valid, "operations", "kind", BackupCell.Text("PRICE"), "id" to BackupCell.Text("storage"))
        )
        for ((index, archive) in badArchives.withIndex()) {
            val decoded = BackupArchiveCodec.decode(BackupArchiveCodec.encode(archive))
            val digest = BackupArchiveCodec.digest(BackupArchiveCodec.encode(decoded))
            assertTrue("Preview accepted malformed case $index", runCatching {
                target.validateBackupForPreview(decoded, appId, digest)
            }.isFailure)
            assertTrue("Restore accepted malformed case $index", runCatching {
                target.restoreBackup("bad-$index", decoded, digest, appId, true)
            }.isFailure)
            assertEquals(0, targetDb.foodDao().operationCount())
            assertTrue(target.c10ShoppingIntents.entries().isEmpty())
            assertTrue(targetDb.foodDao().purchases().isEmpty())
            assertTrue(targetDb.foodDao().planningBatches().isEmpty())
        }
        // A valid subsequent restore proves the rejected writes didn't poison the target.
        val digest = BackupArchiveCodec.digest(BackupArchiveCodec.encode(valid))
        assertEquals(BackupDestination.EMPTY, target.validateBackupForPreview(valid, appId, digest).destination)
        assertEquals(BackupRestoreStatus.RESTORED, target.restoreBackup("valid", valid, digest, appId, true).status)
    }

    @Test fun conflictingTargetNeverOverwritesExistingLocalFacts() : Unit = runBlocking {
        val fixture = fixture()
        val previouslyEmpty = target.validateBackupForPreview(fixture.archive, appId, fixture.digest)
        target.rememberProduct("other", ProductInput("Unabhängiger Artikel"))
        val local = target.captureBackup(appId, false, true)
        val conflict = target.validateBackupForPreview(fixture.archive, appId, fixture.digest)
        assertEquals(BackupDestination.CONFLICT, conflict.destination)
        assertTrue(runCatching {
            target.restoreBackup("stale-review", fixture.archive, fixture.digest, appId, true, previouslyEmpty.destination)
        }.exceptionOrNull() is BackupDestinationChanged)
        assertTrue(runCatching {
            target.restoreBackup("no-clearing", fixture.archive, fixture.digest, appId, true, conflict.destination)
        }.isFailure)
        assertEquals(local.tables, target.captureBackup(appId, false, true).tables)
        assertTrue(target.c10ShoppingIntents.entries().isEmpty())
        assertTrue(targetDb.foodDao().purchases().isEmpty())
        assertTrue(targetDb.foodDao().planningBatches().isEmpty())
    }

    @Test fun unresolvedPurchaseIdentityCannotBypassKnownUnitMismatch() : Unit = runBlocking {
        val version = source.rememberProduct("p", ProductInput("Reis"))
        val location = source.addLocation("place", "Küche", true)
        val intents = source.c10ShoppingIntents
        intents.add(version, "", BaseUnit.GRAM, 350_000, false)
        val initial = intents.entries().single()
        now += 1_000
        // The user can explicitly identify and weigh a not-yet-associated line
        // on storage, but the shopping matcher must not convert its known unit.
        source.savePurchase("purchase", PurchaseInput("Markt", today, 199, listOf(
            PurchaseLineInput("REIS", "Reis", null, 200_000, BaseUnit.MILLILITRE, 199)
        ), "Tatsächlich bezahlt"), true)
        val receipt = sourceDb.foodDao().receipts().single()
        val line = sourceDb.foodDao().receiptLines(receipt.id).single()
        source.bookPurchaseLine("storage", PurchaseStockInput(line.id,
            BatchInput(version, location, 200_000, today, useBy = today, release = ReleaseStatus.RELEASED),
            true, "Tatsächlich nachgewogen", "Tatsächlich eingeräumt"), true)
        assertTrue(intents.previewReceipt(receipt.id).isEmpty())
        assertEquals(initial, intents.entries().single())
        assertEquals(1, sourceDb.foodDao().purchases().size)
        assertEquals(1, sourceDb.foodDao().planningBatches().size)
        val archive = source.captureBackup(appId, false, true)
        assertTrue(archive.tables.single { it.name == "c10_shopping_reconciliations" }.rows.isEmpty())
    }

    private fun changeCell(archive: BackupArchive, tableName: String, column: String, bad: BackupCell,
        key: Pair<String, BackupCell>? = null): BackupArchive = archive.copy(tables = archive.tables.map { table ->
        if (table.name != tableName) table else {
            val selected = if (key == null) 0 else table.rows.indexOfFirst { row ->
                row[table.columns.indexOf(key.first)] == key.second
            }
            require(selected in table.rows.indices)
            table.copy(rows = table.rows.mapIndexed { index, cells ->
                if (index != selected) cells
                else cells.toMutableList().apply { this[table.columns.indexOf(column)] = bad }
            })
        }
    })
}
