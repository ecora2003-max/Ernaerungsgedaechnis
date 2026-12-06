package de.ernaehrung.demo.data.local

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID

/** An intention is deliberately not a receipt, purchase, reservation or stock event. */
@Entity(
    tableName = "c10_shopping_intents",
    foreignKeys = [ForeignKey(entity = ProductVersionEntity::class, parentColumns = ["id"],
        childColumns = ["versionId"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index("versionId")]
)
internal data class C10ShoppingIntent(
    @PrimaryKey val id: String,
    val versionId: String?,
    val name: String,
    val unit: BaseUnit,
    val amount: Long,
    val kind: String,
    val checked: Boolean,
    val dismissed: Boolean,
    val createdAt: Long,
    val revision: Long,
    val startsOn: String?,
    val endsOn: String?
)

/** Ledger of actual, separately booked receipt units credited to an intention, never a new stock movement. */
@Entity(
    tableName = "c10_shopping_reconciliations",
    primaryKeys = ["receiptLineId", "intentId"],
    foreignKeys = [
        ForeignKey(entity = ReceiptLineEntity::class, parentColumns = ["id"], childColumns = ["receiptLineId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = C10ShoppingIntent::class, parentColumns = ["id"], childColumns = ["intentId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = OperationEntity::class, parentColumns = ["id"], childColumns = ["purchaseOperationId"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = OperationEntity::class, parentColumns = ["id"], childColumns = ["stockOperationId"], onDelete = ForeignKey.RESTRICT)
    ],
    indices = [Index("intentId"), Index("purchaseOperationId"), Index("stockOperationId")]
)
internal data class C10ShoppingReconciliation(
    val receiptLineId: String,
    val intentId: String,
    val purchaseOperationId: String,
    val stockOperationId: String,
    val amount: Long
)

@Dao
internal interface C10ShoppingIntentDao {
    @Query("SELECT * FROM c10_shopping_intents ORDER BY createdAt, id")
    suspend fun all(): List<C10ShoppingIntent>
    @Insert suspend fun insert(value: C10ShoppingIntent)
    @Update suspend fun update(value: C10ShoppingIntent)
    @Insert suspend fun reconcile(value: C10ShoppingReconciliation)
    @Query("""SELECT r.* FROM c10_shopping_reconciliations r
        LEFT JOIN operation_reversals p ON p.originalOperationId=r.purchaseOperationId
        LEFT JOIN operation_reversals s ON s.originalOperationId=r.stockOperationId
        WHERE p.originalOperationId IS NULL AND s.originalOperationId IS NULL
        ORDER BY r.receiptLineId, r.intentId""")
    suspend fun activeMatches(): List<C10ShoppingReconciliation>
}

internal val C10_SHOPPING_MIGRATION: Migration = object : Migration(21, 22) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS `c10_shopping_intents` (
            `id` TEXT NOT NULL, `versionId` TEXT, `name` TEXT NOT NULL,
            `unit` TEXT NOT NULL, `amount` INTEGER NOT NULL, `kind` TEXT NOT NULL,
            `checked` INTEGER NOT NULL, `dismissed` INTEGER NOT NULL,
            `createdAt` INTEGER NOT NULL, `revision` INTEGER NOT NULL,
            `startsOn` TEXT, `endsOn` TEXT, PRIMARY KEY(`id`),
            FOREIGN KEY(`versionId`) REFERENCES `product_versions`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_c10_shopping_intents_versionId` ON `c10_shopping_intents` (`versionId`)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS `c10_shopping_reconciliations` (
            `receiptLineId` TEXT NOT NULL, `intentId` TEXT NOT NULL, `purchaseOperationId` TEXT NOT NULL,
            `stockOperationId` TEXT NOT NULL, `amount` INTEGER NOT NULL,
            PRIMARY KEY(`receiptLineId`, `intentId`),
            FOREIGN KEY(`receiptLineId`) REFERENCES `receipt_lines`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
            FOREIGN KEY(`intentId`) REFERENCES `c10_shopping_intents`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
            FOREIGN KEY(`purchaseOperationId`) REFERENCES `operations`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT,
            FOREIGN KEY(`stockOperationId`) REFERENCES `operations`(`id`) ON UPDATE NO ACTION ON DELETE RESTRICT)""")
        listOf("intentId", "purchaseOperationId", "stockOperationId").forEach { column ->
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_c10_shopping_reconciliations_$column` ON `c10_shopping_reconciliations` (`$column`)")
        }
    }
}

internal data class C10IntentEntry(val intent: C10ShoppingIntent, val remaining: Long)
internal data class C10ReceiptMatch(val record: C10ShoppingReconciliation, val name: String, val unit: BaseUnit)

internal fun c10AmountSum(values: Iterable<Long>): Long = values.fold(0L) { total, value -> Math.addExact(total, value) }

/** The real planner supplies shortages. Manual wishes cover those shortages; restock adds to them.
 * Checked-but-unbooked intentions reduce the to-pick amount, never the underlying physical shortage.
 */
internal fun c10OpenPlanAmount(missing: Long, versionId: String, entries: List<C10IntentEntry>): Long {
    val same = entries.filter { it.intent.versionId == versionId && it.intent.kind != "RESTOCK" }
    val picked = c10AmountSum(same.filter { it.intent.checked }.map { it.remaining })
    val manual = c10AmountSum(same.filter { !it.intent.checked && it.intent.kind == "MANUAL" }.map { it.remaining })
    return (missing - picked).coerceAtLeast(0L).let { (it - manual).coerceAtLeast(0L) }
}

internal class C10ShoppingIntentStore(private val db: FoodDatabase, private val now: () -> Long) {
    private val dao = db.c10ShoppingIntentDao()
    private val food = db.foodDao()

    fun watch() = db.invalidationTracker.createFlow("c10_shopping_intents", "c10_shopping_reconciliations",
        "operation_reversals").map { entries() }.distinctUntilChanged()

    suspend fun entries(): List<C10IntentEntry> = db.withTransaction { readEntries() }

    private suspend fun readEntries(): List<C10IntentEntry> {
        val totals = dao.activeMatches().groupBy { it.intentId }.mapValues { (_, rows) -> c10AmountSum(rows.map { it.amount }) }
        return dao.all().filterNot { it.dismissed }.mapNotNull { item ->
            val matched = totals[item.id] ?: 0L
            check(matched in 0..item.amount) { "Einkaufslistenabgleich außerhalb seiner Menge." }
            (item.amount - matched).takeIf { it > 0 }?.let { C10IntentEntry(item, it) }
        }
    }

    /** A user-added item can be a named free-text wish, never a guessed catalogue association. */
    suspend fun add(versionId: String?, name: String, unit: BaseUnit, amount: Long, restock: Boolean) = db.withTransaction {
        Amounts.positive(amount)
        val version = versionId?.let { requireNotNull(food.version(it)) { "Produkt nicht mehr vorhanden." } }
        if (version != null) {
            require(version.source != Source.DEMO && version.baseUnit == unit) { "Produkt und Einheit prüfen." }
            require(food.allVersions().none { it.productId == version.productId && it.revision > version.revision }) {
                "Produktfassung wurde geändert. Aktuelle Fassung auswählen."
            }
        }
        require(!restock || version != null) { "Vorratsergänzung benötigt ein zugeordnetes Produkt." }
        val label = (version?.name ?: name.trim()).also { require(it.isNotBlank() && it.length <= 200) { "Artikelname prüfen." } }
        dao.insert(C10ShoppingIntent(UUID.randomUUID().toString(), version?.id, label, unit, amount,
            if (restock) "RESTOCK" else "MANUAL", false, false, now(), 0, null, null))
    }

    suspend fun change(expected: C10IntentEntry, checked: Boolean? = null, remove: Boolean = false) = db.withTransaction {
        val current = readEntries().singleOrNull { it.intent.id == expected.intent.id }
        require(current == expected) { "Einkaufsliste wurde verändert. Aktuelle Position prüfen." }
        val old = expected.intent
        dao.update(old.copy(checked = checked ?: old.checked, dismissed = remove, revision = Math.addExact(old.revision, 1L)))
    }

    /** One visible article may represent several independent intentions. No partial edits. */
    suspend fun c14CheckGroup(expected: List<C10IntentEntry>, checked: Boolean) = db.withTransaction {
        require(expected.isNotEmpty())
        val current = readEntries().associateBy { it.intent.id }
        require(expected.all { current[it.intent.id] == it }) { "Liste geändert. Bitte nochmals versuchen." }
        expected.forEach { row ->
            dao.update(row.intent.copy(checked = checked, revision = Math.addExact(row.intent.revision, 1L)))
        }
    }

    /** Replace the editable manual/restock portion only; plan requirements remain independent. */
    suspend fun c14EditGroup(expected: List<C10IntentEntry>, remaining: Long?) = db.withTransaction {
        require(expected.isNotEmpty() && expected.all { it.intent.kind != "PLAN" })
        val current = readEntries().associateBy { it.intent.id }
        require(expected.all { current[it.intent.id] == it }) { "Liste geändert. Bitte nochmals versuchen." }
        remaining?.let(Amounts::positive)
        val first = expected.first()
        expected.forEach { row ->
            dao.update(row.intent.copy(dismissed = true, revision = Math.addExact(row.intent.revision, 1L)))
        }
        if (remaining != null) {
            // Keep the new wish separate from any already reconciled historical quantity.
            val old = first.intent
            dao.insert(old.copy(id = UUID.randomUUID().toString(), amount = remaining,
                dismissed = false, createdAt = now(), revision = 0))
        }
    }

    /** Bind only the explicitly selected product for a previously free-text wish. */
    suspend fun c14BindFreeText(expected: C10IntentEntry, versionId: String) = db.withTransaction {
        require(readEntries().singleOrNull { it.intent.id == expected.intent.id } == expected)
        val old = expected.intent
        require(old.versionId == null)
        val version = requireNotNull(food.version(versionId))
        require(version.source != Source.DEMO && version.baseUnit == old.unit)
        dao.update(old.copy(versionId = versionId, name = version.name, revision = Math.addExact(old.revision, 1L)))
    }

    /** Explicit whole-list synchronization. The user-reviewed scope, plan snapshots and intentions
     * are checked again in the same Room transaction. Manual and checked rows survive regeneration.
     */
    suspend fun syncPlan(expected: ShoppingReport, expectedEntries: List<C10IntentEntry>) =
        syncPlanInternal(expected, expectedEntries, false)

    /** The new shopping UI shows unknown amounts explicitly and automatically synchronizes
     * only the independently known portion, even when other requirements remain unknown. */
    suspend fun c14SyncPlan(expected: ShoppingReport, expectedEntries: List<C10IntentEntry>) =
        syncPlanInternal(expected, expectedEntries, true)

    private suspend fun syncPlanInternal(expected: ShoppingReport, expectedEntries: List<C10IntentEntry>,
        allowPartial: Boolean) = db.withTransaction {
        val current = ShoppingReader(db, now).report(expected.scope)
        val entries = readEntries()
        require(current == expected && entries == expectedEntries) { "Plan oder Einkaufsliste geändert. Bitte erneut prüfen." }
        require(allowPartial || !current.hasUnresolvedPlanRequirements && current.items.all { it.need.unknownRequirements == 0 }) {
            "Ungeklärte Planmengen zuerst prüfen."
        }
        val quantities = current.items.associate { line -> line.need.versionId to
            c10OpenPlanAmount(line.need.knownMissing, line.need.versionId, entries) }
        val generated = entries.filter { it.intent.kind == "PLAN" && !it.intent.checked }.groupBy { it.intent.versionId }
        for (key in (quantities.keys + generated.keys.filterNotNull()).distinct()) {
            val existing = generated[key].orEmpty()
            val amount = quantities[key] ?: 0L
            if (existing.size == 1 && existing.single().remaining == amount &&
                existing.single().intent.startsOn == current.scope.startsOn &&
                existing.single().intent.endsOn == current.scope.endsOn) continue
            existing.forEach { row ->
                dao.update(row.intent.copy(dismissed = true, revision = Math.addExact(row.intent.revision, 1L)))
            }
            if (amount > 0) {
                val need = current.items.single { it.need.versionId == key }.need
                Amounts.positive(amount)
                val version = requireNotNull(food.version(key))
                require(version.baseUnit == need.unit && version.source != Source.DEMO) { "Planartikel prüfen." }
                dao.insert(C10ShoppingIntent(UUID.randomUUID().toString(), key, need.name, need.unit, amount, "PLAN",
                    false, false, now(), 0, current.scope.startsOn, current.scope.endsOn))
            }
        }
    }

    suspend fun previewReceipt(receiptId: String): List<C10ReceiptMatch> = db.withTransaction { readReceiptMatches(receiptId) }

    /** Only the already separately confirmed inbound quantity is eligible. No guessing product,
     * conversion, payment or storage. Existing matches consume the receipt line at most once.
     */
    private suspend fun readReceiptMatches(receiptId: String): List<C10ReceiptMatch> {
        val receipt = food.receipt(receiptId) ?: return emptyList()
        val purchase = food.purchaseForReceipt(receipt.id) ?: return emptyList()
        val purchaseOp = food.operation(purchase.operationId) ?: return emptyList()
        if (food.reversal(purchase.operationId) != null || receipt.source == Source.DEMO ||
            purchaseOp.kind != "PURCHASE" || purchaseOp.resultId != receipt.id ||
            receipt.recordedAt !in 0L..purchaseOp.recordedAt) return emptyList()
        val matches = dao.activeMatches()
        val alreadyUsed = matches.groupBy { it.receiptLineId }.mapValues { (_, rows) -> c10AmountSum(rows.map { it.amount }) }
        val entries = readEntries().filter { it.intent.versionId != null && it.intent.createdAt <= purchaseOp.recordedAt }
            .sortedWith(compareByDescending<C10IntentEntry> { it.intent.checked }.thenBy { it.intent.createdAt }.thenBy { it.intent.id })
        val left = entries.associate { it.intent.id to it.remaining }.toMutableMap()
        val result = mutableListOf<C10ReceiptMatch>()
        for (line in food.receiptLines(receipt.id)) {
            val stockId = food.receiptBooking(line.id)?.operationId ?: line.stockOperationId ?: continue
            if (food.reversal(stockId) != null) continue
            val op = food.operation(stockId) ?: continue
            val inbound = food.movements(stockId).singleOrNull { it.kind == MovementKind.RECEIPT && it.delta > 0L && it.source != Source.DEMO } ?: continue
            val batch = food.originalBatch(inbound.batchId) ?: continue
            if (op.kind != "RECEIPT" || op.recordedAt < purchaseOp.recordedAt ||
                inbound.recordedAt != op.recordedAt || op.resultId != batch.id || batch.originOperationId != stockId) continue
            val version = food.version(batch.versionId)?.takeIf { it.source != Source.DEMO } ?: continue
            // A known receipt-line unit is independent of whether the catalogue
            // identity was already resolved at payment. Never infer conversion.
            if (line.versionId != null && line.versionId != version.id ||
                line.unit != null && line.unit != version.baseUnit) continue
            val used = alreadyUsed[line.id] ?: 0L
            check(used in 0..inbound.delta)
            var available = inbound.delta - used
            for (entry in entries) {
                val item = entry.intent
                if (item.versionId != version.id || item.unit != version.baseUnit ||
                    matches.any { it.receiptLineId == line.id && it.intentId == item.id }) continue
                val amount = minOf(left.getValue(item.id), available)
                if (amount <= 0L) continue
                val record = C10ShoppingReconciliation(line.id, item.id, purchase.operationId, stockId, amount)
                result += C10ReceiptMatch(record, item.name, item.unit)
                left[item.id] = left.getValue(item.id) - amount
                available -= amount
            }
        }
        return result
    }

    suspend fun reconcileReceipt(receiptId: String, expected: List<C10ReceiptMatch>, confirmed: Boolean) = db.withTransaction {
        require(confirmed && expected.isNotEmpty()) { "Abgleich zuerst prüfen und bestätigen." }
        require(readReceiptMatches(receiptId) == expected) { "Bon oder Einkaufsliste geändert. Bitte erneut prüfen." }
        expected.forEach { dao.reconcile(it.record) }
    }
}
