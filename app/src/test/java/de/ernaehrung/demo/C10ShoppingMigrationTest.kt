package de.ernaehrung.demo

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.backup.BackupArchive
import de.ernaehrung.demo.data.backup.BackupArchiveCodec
import de.ernaehrung.demo.data.backup.BackupCell
import de.ernaehrung.demo.data.backup.BackupTable
import de.ernaehrung.demo.data.local.BackupDestination
import de.ernaehrung.demo.data.local.BackupRestoreStatus
import de.ernaehrung.demo.data.local.C10_SHOPPING_MIGRATION
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** Uses the original pinned exported v21 schema, not a new schema mislabeled as old. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class C10ShoppingMigrationTest {
    @Test fun v21MigrationPreservesPaidPurchaseStockAndShoppingHistory(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "c10-migration-" + UUID.randomUUID() + ".db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        var migrated: FoodDatabase? = null
        var restored: FoodDatabase? = null
        val appId = "de.ernaehrung.demo.c12functional"
        try {
            val schemaResource = "de.ernaehrung.demo.data.local.FoodDatabase/21.json"
            val schema = requireNotNull(javaClass.classLoader?.getResourceAsStream(schemaResource)) {
                "Missing checked-in historical Room schema"
            }.bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
            assertEquals(21, schema.getInt("version"))
            assertEquals("d75a7e1cffeffa857724e437e5e4e96c", schema.getString("identityHash"))

            val archiveV21 = SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = entity.optJSONArray("indices")
                    for (j in 0 until (indices?.length() ?: 0)) {
                        old.execSQL(requireNotNull(indices).getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                }
                val views = schema.getJSONArray("views")
                for (i in 0 until views.length()) {
                    val view = views.getJSONObject(i)
                    old.execSQL(view.getString("createSql").replace("\${VIEW_NAME}", view.getString("viewName")))
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
                old.version = 21

                // Historical independent facts: product, paid receipt, already received lot,
                // and an old shopping mark. They must survive the additive migration.
                old.execSQL("INSERT INTO products(id,createdAt) VALUES('p1',1)")
                old.execSQL("""INSERT INTO product_versions(id,productId,revision,name,baseUnit,nutritionBasis,source,quality,recordedAt,changeReason)
                    VALUES('v1','p1',1,'Testreis','GRAM',100000,'USER','CONFIRMED',1,'synthetic v21 fixture')""")
                old.execSQL("INSERT INTO storage_locations(id,name,confirmed) VALUES('l1','Küche',1)")
                old.execSQL("""INSERT INTO operations(id,kind,fingerprint,recordedAt,resultId)
                    VALUES('pay','PURCHASE','old-pay',2,'r1'),('receive','RECEIPT','old-receive',3,'b1'),('mark','SHOPPING_MARK','old-mark',4,'mark')""")
                old.execSQL("""INSERT INTO receipts(id,merchant,purchasedOn,totalCents,source,quality,recordedAt)
                    VALUES('r1','Testladen','2026-10-30',249,'USER','CONFIRMED',2)""")
                old.execSQL("INSERT INTO purchase_events(operationId,receiptId,currency,reason) VALUES('pay','r1','EUR','confirmed historical payment')")
                old.execSQL("""INSERT INTO batches(id,versionId,locationId,originOperationId,acquiredOn,release)
                    VALUES('b1','v1','l1','receive','2026-10-30','RELEASED')""")
                old.execSQL("""INSERT INTO stock_movements(id,batchId,operationId,delta,kind,source,reason,recordedAt,occurredOn)
                    VALUES('m1','b1','receive',250000,'RECEIPT','USER','confirmed historical storage',3,'2026-10-30')""")
                old.execSQL("""INSERT INTO shopping_marks(operationId,versionId,startsOn,endsOn,purchaseOn,checked,itemToken,revision)
                    VALUES('mark','v1','2026-10-30','2026-10-30','2026-10-30',1,'old-token',1)""")
                old.rawQuery("PRAGMA foreign_key_check", null).use { assertFalse(it.moveToFirst()) }
                snapshotV21(old, appId)
            }

            val db = Room.databaseBuilder(context, FoodDatabase::class.java, name)
                .addMigrations(C10_SHOPPING_MIGRATION)
                .allowMainThreadQueries()
                .build()
            migrated = db
            // This forces generated Room schema validation and the real v21->v22 migration.
            val sql = db.openHelper.writableDatabase
            assertEquals(22, sql.version)
            assertEquals("Testreis", db.foodDao().version("v1")?.name)
            assertEquals(3, db.foodDao().operationCount())
            assertEquals(1, db.foodDao().purchases().size)
            sql.query("SELECT totalCents FROM receipts WHERE id='r1'").use {
                assertTrue(it.moveToFirst()); assertEquals(249L, it.getLong(0))
            }
            sql.query("SELECT delta FROM stock_movements WHERE id='m1'").use {
                assertTrue(it.moveToFirst()); assertEquals(250000L, it.getLong(0))
            }
            sql.query("SELECT checked,itemToken FROM shopping_marks WHERE operationId='mark'").use {
                assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)); assertEquals("old-token", it.getString(1))
            }
            assertTrue(FoodStore(db).c10ShoppingIntents.entries().isEmpty())
            sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }

            // Restore an archive of the actual historical SQLite snapshot on a
            // separate, empty v22 Room database. No generated table is relabeled old.
            val bytes = BackupArchiveCodec.encode(archiveV21)
            val archived = BackupArchiveCodec.decode(bytes)
            assertEquals(archiveV21, archived)
            val digest = BackupArchiveCodec.digest(bytes)
            val target = Room.inMemoryDatabaseBuilder(context, FoodDatabase::class.java).build()
            restored = target
            val targetStore = FoodStore(target)
            val preview = targetStore.validateBackupForPreview(archived, appId, digest)
            assertTrue(preview.olderSchema)
            assertEquals(BackupDestination.EMPTY, preview.destination)
            val result = targetStore.restoreBackup("old-restore", archived, digest, appId, true, preview.destination)
            assertEquals(BackupRestoreStatus.RESTORED, result.status)
            assertEquals(archiveV21.tables.sumOf { it.rows.size }, result.rows)
            assertTrue(targetStore.c10ShoppingIntents.entries().isEmpty())
            val migratedArchive = FoodStore(db).captureBackup(appId, false, true)
            val restoredArchive = targetStore.captureBackup(appId, false, true)
            val originalTables = migratedArchive.tables.associateBy { it.name }
            assertEquals(22, restoredArchive.databaseVersion)
            assertEquals(migratedArchive.identityHash, restoredArchive.identityHash)
            restoredArchive.tables.forEach { table ->
                val expected = originalTables.getValue(table.name)
                assertEquals(expected.columns, table.columns)
                if (table.name == "operations") {
                    assertEquals(expected.rows.size + 1, table.rows.size)
                    assertTrue(table.rows.containsAll(expected.rows))
                } else assertEquals("Changed table: ${table.name}", expected.rows, table.rows)
            }
            assertTrue(restoredArchive.tables.single { it.name == "c10_shopping_intents" }.rows.isEmpty())
            assertTrue(restoredArchive.tables.single { it.name == "c10_shopping_reconciliations" }.rows.isEmpty())
            assertTrue(runCatching {
                val wrongPin = archiveV21.copy(identityHash = "not-a-supported-v21-schema")
                targetStore.validateBackupForPreview(wrongPin, appId, BackupArchiveCodec.digest(BackupArchiveCodec.encode(wrongPin)))
            }.isFailure)
        } finally {
            restored?.close()
            migrated?.close()
            context.deleteDatabase(name)
        }
    }

    /** Read actual historical field types and primary-key order from the original schema. */
    private fun snapshotV21(db: SQLiteDatabase, appId: String): BackupArchive {
        val names = db.rawQuery("""SELECT name FROM sqlite_master WHERE type='table'
            AND name NOT LIKE 'sqlite_%' AND name NOT IN ('room_master_table','android_metadata') ORDER BY name""", null)
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        assertFalse("c10_shopping_intents" in names)
        assertFalse("c10_shopping_reconciliations" in names)
        val tables = names.map { name ->
            val columns = db.rawQuery("PRAGMA table_info(`${name}`)", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(1) to cursor.getInt(5)) }
            }
            val order = columns.filter { it.second > 0 }.sortedBy { it.second }
            require(order.isNotEmpty())
            val rows = db.rawQuery("SELECT ${columns.joinToString { "`${it.first}`" }} FROM `${name}` ORDER BY ${order.joinToString { "`${it.first}`" }}", null)
                .use { cursor -> buildList {
                    while (cursor.moveToNext()) add(List(columns.size) { i -> when (cursor.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> BackupCell.Unknown
                        Cursor.FIELD_TYPE_INTEGER -> BackupCell.Integer(cursor.getLong(i))
                        Cursor.FIELD_TYPE_FLOAT -> BackupCell.Real(cursor.getDouble(i).toRawBits())
                        Cursor.FIELD_TYPE_STRING -> BackupCell.Text(cursor.getString(i))
                        Cursor.FIELD_TYPE_BLOB -> BackupCell.Blob(cursor.getBlob(i))
                        else -> error("Unknown historical SQLite field")
                    } })
                } }
            BackupTable(name, columns.map { it.first }, rows)
        }
        val pin = db.rawQuery("SELECT identity_hash FROM room_master_table WHERE id=42", null).use {
            require(it.moveToFirst()); it.getString(0)
        }
        assertEquals(21, db.version)
        assertEquals("d75a7e1cffeffa857724e437e5e4e96c", pin)
        return BackupArchive(appId, System.currentTimeMillis(), db.version, pin, false, tables)
    }
}
