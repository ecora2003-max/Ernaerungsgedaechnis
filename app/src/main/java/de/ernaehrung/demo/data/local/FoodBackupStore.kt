package de.ernaehrung.demo.data.local

import android.database.Cursor
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import de.ernaehrung.demo.data.backup.*

internal enum class BackupDestination { EMPTY, ALREADY_ACCOUNTED_FOR, CONFLICT }
internal data class BackupTargetCheck(val olderSchema: Boolean, val destination: BackupDestination)
internal class BackupDestinationChanged : IllegalArgumentException("Der lokale Datenbestand hat sich geändert. Bitte die Datei erneut prüfen.")

internal enum class BackupRestoreStatus { RESTORED, ALREADY_PRESENT }
internal data class BackupRestoreResult(val status: BackupRestoreStatus, val digest: String, val rows: Int)

/** Backup SQL is produced only from the exact local schema, never from a file.
 * Restore inserts original IDs in ONE FoodStore transaction. Existing data is
 * never updated/replaced/deleted; a known retry never resurrects later purges.
 */
internal class FoodBackupStore(private val db: FoodDatabase, private val now: () -> Long) {
    companion object {
        private val EXTRA_TABLES = setOf("health_extra_state", "health_extra_runs", "health_extra_versions", "health_extra_samples")
        internal val FITNESS_TABLES = setOf("health_import_state", "health_import_runs", "health_source_record_versions",
            "personal_restrictions", "nutrition_goal_runs", "nutrition_goal_versions", "nutrition_goal_values",
            "body_measurements", "body_measurement_runs", "body_measurement_versions", "training_events", "training_sets",
            "manual_workout_runs", "manual_workout_versions", "manual_workout_sets") + EXTRA_TABLES
        // Deliberately pinned. Adding a domain table must update and test backup coverage.
        internal val TABLES = setOf("c10_shopping_intents", "c10_shopping_reconciliations", "storage_location_reviews", "alias_decisions", "recipe_favorites",
            "personal_restrictions", "nutrition_goal_runs", "nutrition_goal_versions", "nutrition_goal_values",
            "storage_capacity_reviews",
            "batch_reviews",
            "batches",
            "body_measurement_runs",
            "body_measurement_versions",
            "body_measurements",
            "budgets",
            "consumption_allocations",
            "consumption_events",
            "diary_days",
            "expense_status_events",
            "health_import_runs",
            "health_import_state",
            "health_source_record_versions",
            "manual_workout_runs",
            "manual_workout_sets",
            "manual_workout_versions",
            "operation_reversals",
            "operations",
            "paid_price_observations",
            "plan_executions",
            "plan_positions",
            "plan_series",
            "planned_entries",
            "plans",
            "price_observations",
            "product_aliases",
            "product_versions",
            "productions",
            "products",
            "purchase_events",
            "receipt_lines",
            "receipt_scan_resolutions",
            "receipt_scans",
            "receipt_stock_bookings",
            "receipts",
            "recipe_ingredients",
            "recipe_output_products",
            "recipe_versions",
            "recipes",
            "shopping_marks",
            "stock_movements",
            "storage_locations",
            "training_events",
            "training_sets") + EXTRA_TABLES
    }
    private data class Column(val name: String, val type: String, val required: Boolean, val primaryKey: Int)
    private val dao = db.foodDao()

    suspend fun capture(applicationId: String, fitnessIncluded: Boolean, confirmed: Boolean): BackupArchive = db.withTransaction {
        require(confirmed) { "Lokale Sicherung und ihren Datenumfang ausdrücklich bestätigen." }
        val sql = db.openHelper.writableDatabase
        val schema = schema(sql)
        requireConsistent(sql)
        var count = 0
        val tables = schema.entries.sortedBy { it.key }.map { (name, columns) ->
            val rows = if (!fitnessIncluded && name in FITNESS_TABLES) emptyList() else readRows(sql, name, columns)
            count += rows.size; require(count <= 1_000_000) { "Sicherung enthält zu viele Datensätze." }
            BackupTable(name, columns.map { it.name }, rows)
        }
        BackupArchive(applicationId, now(), sql.version, identity(sql), fitnessIncluded, tables).also { validate(it, schema) }
    }

    suspend fun validateForPreview(archive: BackupArchive, applicationId: String, fileDigest: String) = db.withTransaction {
        require(archive.applicationId == applicationId) { "Sicherung gehört zu einer anderen App-Variante." }
        val sql = db.openHelper.readableDatabase
        val schema = schema(sql)
        val compatible = compatibleArchive(archive, sql, schema)
        BackupTargetCheck(archive.databaseVersion != sql.version,
            destination(sql, schema, compatible, restoreFingerprint(applicationId, fileDigest)))
    }

    private fun restoreFingerprint(applicationId: String, digest: String) =
        WriteRules.fingerprint("LOCAL_BACKUP_RESTORE_V1", applicationId, digest)

    private suspend fun destination(sql: SupportSQLiteDatabase, schema: Map<String, List<Column>>,
        archive: BackupArchive, fingerprint: String): BackupDestination {
        if (dao.backupRestoration(fingerprint) != null || archive.tables.all { it.rows.isEmpty() })
            return BackupDestination.ALREADY_ACCOUNTED_FOR
        val populated = schema.keys.any { table -> sql.query("SELECT 1 FROM `${table}` LIMIT 1").use { it.moveToFirst() } }
        if (!populated) return BackupDestination.EMPTY
        return if (archive.tables.all { alreadyPresent(sql, it, schema.getValue(it.name)) })
            BackupDestination.ALREADY_ACCOUNTED_FOR else BackupDestination.CONFLICT
    }

    suspend fun restore(key: String, candidate: BackupArchive, expectedDigest: String,
        applicationId: String, confirmed: Boolean, reviewedDestination: BackupDestination? = null): BackupRestoreResult {
        require(confirmed) { "Diese genaue Sicherung ausdrücklich zur Wiederherstellung bestätigen." }
        // Serialize once to freeze caller-owned collections before dispatch/transaction.
        val frozen = BackupArchiveCodec.encode(candidate)
        val digest = BackupArchiveCodec.digest(frozen)
        require(digest == expectedDigest) { "Sicherungsprüfung geändert. Datei erneut prüfen und bestätigen." }
        val original = BackupArchiveCodec.decode(frozen)
        frozen.fill(0)
        val hash = restoreFingerprint(applicationId, digest)
        return db.withTransaction {
            val sql = db.openHelper.writableDatabase
            val schema = schema(sql)
            require(original.applicationId == applicationId) { "Sicherung gehört zu einer anderen App-Variante." }
            // The approved digest/fingerprint above is ALWAYS the original file.
            // Only pinned, additive schema bridges may add empty new domains.
            val archive = compatibleArchive(original, sql, schema)
            WriteRules.replay(dao, key, hash)?.let { return@withTransaction BackupRestoreResult(BackupRestoreStatus.ALREADY_PRESENT, digest, 0) }
            val current = destination(sql, schema, archive, hash)
            if (reviewedDestination != null && current != reviewedDestination) throw BackupDestinationChanged()
            when (current) {
                BackupDestination.ALREADY_ACCOUNTED_FOR -> return@withTransaction BackupRestoreResult(BackupRestoreStatus.ALREADY_PRESENT, digest, 0)
                BackupDestination.CONFLICT -> throw IllegalArgumentException("Vorhandene lokale Daten bleiben erhalten. Eine abweichende Sicherung kann hier nur in einen leeren Datenbestand übernommen werden.")
                BackupDestination.EMPTY -> Unit
            }
            require(key.isNotBlank()) { "Vorgangskennung fehlt." }
            // Keep all FKs enabled. Defer their checks until all original cross/self references exist.
            sql.execSQL("PRAGMA defer_foreign_keys=ON")
            var count = 0
            archive.tables.forEach { table ->
                val columns = schema.getValue(table.name)
                val insert = "INSERT INTO `${table.name}` (${columns.joinToString { "`${it.name}`" }}) VALUES (${columns.joinToString { "?" }})"
                sql.compileStatement(insert).use { statement ->
                    table.rows.forEach { original ->
                        val row = if (table.name in setOf("health_import_state", "health_extra_state")) quarantineHealthControl(original, columns) else original
                        statement.clearBindings()
                        row.forEachIndexed { index, cell -> when (cell) {
                            BackupCell.Unknown -> statement.bindNull(index + 1)
                            is BackupCell.Integer -> statement.bindLong(index + 1, cell.value)
                            is BackupCell.Real -> statement.bindDouble(index + 1, cell.value)
                            is BackupCell.Text -> statement.bindString(index + 1, cell.value)
                            is BackupCell.Blob -> statement.bindBlob(index + 1, cell.bytes())
                        } }
                        statement.executeInsert(); count++
                    }
                }
            }
            requireConsistent(sql)
            // SQLite may coerce a supplied value (for example NaN to NULL).
            // Verify every original typed field before commit; never accept a lossy restore.
            require(archive.tables.all { table ->
                val expected = if (table.name in setOf("health_import_state", "health_extra_state")) table.copy(rows = table.rows.map {
                    quarantineHealthControl(it, schema.getValue(table.name))
                }) else table
                alreadyPresent(sql, expected, schema.getValue(table.name))
            }) { "Sicherungswerte wurden nicht verlustfrei übernommen. Die gesamte Wiederherstellung wurde zurückgerollt." }
            val at = now(); require(at >= 0)
            dao.insertOperation(OperationEntity(key, "LOCAL_BACKUP_RESTORE_V1", hash, at, digest))
            BackupRestoreResult(BackupRestoreStatus.RESTORED, digest, count)
        }
    }

    private fun schema(sql: SupportSQLiteDatabase): Map<String, List<Column>> {
        val actual = sql.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('room_master_table','android_metadata')")
            .use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        require(actual == TABLES) { "Lokale Datenbank benötigt eine ausdrücklich unterstützte Sicherungsversion." }
        return TABLES.associateWith { name -> sql.query("PRAGMA table_info(`${name}`)").use { cursor -> buildList {
            while (cursor.moveToNext()) add(Column(cursor.getString(1), cursor.getString(2), cursor.getInt(3) != 0, cursor.getInt(5)))
        } } }
    }
    private fun compatibleArchive(original: BackupArchive, sql: SupportSQLiteDatabase,
        currentSchema: Map<String, List<Column>>): BackupArchive {
        val archive = if (original.databaseVersion == sql.version && original.identityHash == identity(sql)) original
        else {
            val goals = setOf("nutrition_goal_runs", "nutrition_goal_versions", "nutrition_goal_values")
            val missing = when (original.databaseVersion) {
                13 -> goals + setOf("storage_location_reviews", "storage_capacity_reviews", "personal_restrictions", "recipe_favorites")
                14 -> goals + setOf("storage_location_reviews", "personal_restrictions", "recipe_favorites")
                15 -> setOf("storage_location_reviews", "personal_restrictions", "recipe_favorites")
                16 -> setOf("storage_location_reviews", "recipe_favorites")
                17 -> setOf("storage_location_reviews")
                else -> emptySet()
            } + (if (original.databaseVersion < 20) EXTRA_TABLES else emptySet()) +
                setOf("c10_shopping_intents", "c10_shopping_reconciliations")
            val pin = when (original.databaseVersion) {
                13 -> "ddbdbf0fb475ae9d3a5c9a40b4284aa3"
                14 -> "adf43266f88da0de1632891687871124"
                15 -> "f0276403a772111cf77efeaf250b4b2b"
                16 -> "e2d5d92fe1b98be4adaf09fc57288228"
                17 -> "ac53ed935c0fb8f4986777c82f6cdfb5"
                18 -> "ee216143184cd60023a7c45e8dd1db92"
                19 -> "8f344563dbaf81105d195b506157c252"
                20 -> "116f8038c5cdfc021c1a113b53022b17"
                21 -> "d75a7e1cffeffa857724e437e5e4e96c"
                else -> null
            }
            require(sql.version == 22 && pin != null && original.identityHash == pin &&
                original.tables.map { it.name }.toSet() == TABLES - missing && original.tables.size == TABLES.size - missing.size) {
                "Datenbankschema dieser Sicherung wird noch nicht unterstützt. Keine Daten wurden geändert." }
            val metricColumns = listOf("workoutExternalId", "workoutRecordRevision", "workoutRecordFingerprint",
                "workoutDurationMillis", "workoutDurationStatus", "workoutDurationAttempt")
            val bridged = original.tables.map { table ->
                val added = when {
                    table.name == "consumption_events" && original.databaseVersion < 21 -> listOf("reportedUnit")
                    table.name == "health_import_runs" && original.databaseVersion < 19 -> metricColumns
                    else -> return@map table
                }
                val expected = currentSchema.getValue(table.name).map { it.name }
                require(table.columns == expected.dropLast(added.size) && expected.takeLast(added.size) == added &&
                    table.rows.all { it.size == table.columns.size }) { "Sicherung enthält unerwartete Spalten." }
                if (table.name == "consumption_events") {
                    val version = table.columns.indexOf("productVersionId")
                    require(table.rows.all { it[version] is BackupCell.Text }) { "Der ursprüngliche Verzehr erfordert eine Artikelversion." }
                }
                table.copy(columns = expected, rows = table.rows.map { it + List(added.size) { BackupCell.Unknown } })
            }
            original.copy(databaseVersion = 22, identityHash = identity(sql), tables = bridged + missing.sorted().map {
                BackupTable(it, currentSchema.getValue(it).map { column -> column.name }, emptyList())
            })
        }
        validate(archive, currentSchema)
        return archive
    }
    private fun identity(sql: SupportSQLiteDatabase): String = sql.query("SELECT identity_hash FROM room_master_table WHERE id=42")
        .use { require(it.moveToFirst()); it.getString(0) }
    private fun readRows(sql: SupportSQLiteDatabase, table: String, columns: List<Column>): List<List<BackupCell>> {
        val order = columns.filter { it.primaryKey > 0 }.sortedBy { it.primaryKey }
        require(order.isNotEmpty())
        return sql.query("SELECT ${columns.joinToString { "`${it.name}`" }} FROM `${table}` ORDER BY ${order.joinToString { "`${it.name}`" }}")
            .use { cursor -> buildList { while (cursor.moveToNext()) { require(size < 1_000_000); add(row(cursor, columns.size)) } } }
    }
    private fun row(cursor: Cursor, count: Int): List<BackupCell> = List(count) { column -> when (cursor.getType(column)) {
        Cursor.FIELD_TYPE_NULL -> BackupCell.Unknown
        Cursor.FIELD_TYPE_INTEGER -> BackupCell.Integer(cursor.getLong(column))
        Cursor.FIELD_TYPE_FLOAT -> BackupCell.Real(cursor.getDouble(column).toRawBits())
        Cursor.FIELD_TYPE_STRING -> BackupCell.Text(cursor.getString(column))
        Cursor.FIELD_TYPE_BLOB -> BackupCell.Blob(cursor.getBlob(column))
        else -> error("Nicht unterstützter SQLite-Feldtyp.")
    } }
    private fun validate(archive: BackupArchive, schema: Map<String, List<Column>>) {
        require(archive.tables.map { it.name }.toSet() == schema.keys && archive.tables.size == schema.size) { "Sicherung enthält nicht die erwarteten Tabellen." }
        archive.tables.forEach { table ->
            val columns = schema.getValue(table.name)
            require(table.columns == columns.map { it.name }) { "Sicherung enthält unerwartete Spalten." }
            require(archive.fitnessIncluded || table.name !in FITNESS_TABLES || table.rows.isEmpty()) { "Fitnessdaten passen nicht zum bestätigten Sicherungsumfang." }
            val keys = columns.indices.filter { columns[it].primaryKey > 0 }
            require(table.rows.map { row -> keys.map { row[it] } }.toSet().size == table.rows.size) { "Sicherung enthält doppelte Identitäten." }
            table.rows.forEach { cells ->
                require(cells.size == columns.size)
                cells.zip(columns).forEach { (cell, column) ->
                    require(if (cell == BackupCell.Unknown) !column.required else when (column.type.uppercase()) {
                        "INTEGER" -> cell is BackupCell.Integer
                        "REAL" -> cell is BackupCell.Real
                        "TEXT" -> cell is BackupCell.Text
                        "BLOB" -> cell is BackupCell.Blob
                        else -> false
                    }) { "Sicherungsfeld passt nicht verlustfrei zum Datenbankschema." }
                }
            }
            when (table.name) {
                "batches", "batch_reviews" -> requireEnumNames(table, "release", ReleaseStatus.entries)
                "product_versions" -> requireEnumNames(table, "baseUnit", BaseUnit.entries)
            }
        }
        validateUnidentifiedMeals(archive)
        validateStockHistory(archive)
        validateC10Shopping(archive)
    }

    /** New domains are covered by the same encrypted backup and validated before any restore. */
    private fun validateC10Shopping(archive: BackupArchive) {
        val tables = archive.tables.associateBy { it.name }
        fun rows(name: String): List<Map<String, BackupCell>> = tables.getValue(name).let { table ->
            table.rows.map { table.columns.zip(it).toMap() }
        }
        fun Map<String, BackupCell>.text(column: String) = (getValue(column) as? BackupCell.Text)?.value
        fun Map<String, BackupCell>.number(column: String) = (getValue(column) as BackupCell.Integer).value
        val products = rows("product_versions").associateBy { it.text("id") }
        val intents = rows("c10_shopping_intents").associateBy { it.text("id") }
        for (intent in intents.values) {
            Amounts.positive(intent.number("amount"))
            require(intent.text("name")?.let { it.isNotBlank() && it.length <= 200 } == true)
            require(intent.text("unit") in BaseUnit.entries.map { it.name })
            require(intent.text("kind") in setOf("MANUAL", "PLAN", "RESTOCK"))
            require(intent.number("checked") in 0L..1L && intent.number("dismissed") in 0L..1L &&
                intent.number("createdAt") >= 0L && intent.number("revision") >= 0L)
            val versionId = intent.text("versionId")
            if (versionId == null) require(intent.text("kind") == "MANUAL")
            else {
                val product = products.getValue(versionId)
                require(product.text("baseUnit") == intent.text("unit") && product.text("source") != "DEMO")
            }
            if (intent.text("kind") == "PLAN") {
                val start = requireNotNull(intent.text("startsOn")); val end = requireNotNull(intent.text("endsOn"))
                WriteRules.date(start); WriteRules.date(end); require(start <= end)
            } else require(intent.text("startsOn") == null && intent.text("endsOn") == null)
        }
        val receipts = rows("receipts").associateBy { it.text("id") }
        val receiptLines = rows("receipt_lines").associateBy { it.text("id") }
        val purchases = rows("purchase_events").associateBy { it.text("operationId") }
        val operations = rows("operations").associateBy { it.text("id") }
        val bookings = rows("receipt_stock_bookings").associateBy { it.text("lineId") }
        val movements = rows("stock_movements").groupBy { it.text("operationId") }
        val batches = rows("batches").associateBy { it.text("id") }
        val reconciliations = rows("c10_shopping_reconciliations")
        val inboundByLine = mutableMapOf<String?, Long>()
        for (match in reconciliations) {
            Amounts.positive(match.number("amount"))
            val intent = intents.getValue(match.text("intentId"))
            val line = receiptLines.getValue(match.text("receiptLineId"))
            val purchase = purchases.getValue(match.text("purchaseOperationId"))
            val receipt = receipts.getValue(line.text("receiptId"))
            val stock = match.text("stockOperationId")
            val purchaseOp = operations.getValue(match.text("purchaseOperationId"))
            require(purchase.text("receiptId") == line.text("receiptId") &&
                purchaseOp.text("kind") == "PURCHASE" &&
                purchaseOp.text("resultId") == line.text("receiptId") &&
                receipt.text("source") != "DEMO" &&
                receipt.number("recordedAt") in 0L..purchaseOp.number("recordedAt") &&
                intent.number("createdAt") <= purchaseOp.number("recordedAt")) {
                "Der Einkaufsabgleich belegt keine passende, tatsächlich bestätigte Zahlung."
            }
            require(stock != null && stock == (bookings[line.text("id")]?.text("operationId") ?: line.text("stockOperationId")))
            val inbound = movements[stock].orEmpty().single { it.text("kind") == "RECEIPT" &&
                it.number("delta") > 0L && it.text("source") != "DEMO" }
            val batch = batches.getValue(inbound.text("batchId"))
            val stockOp = operations.getValue(stock)
            require(stockOp.text("kind") == "RECEIPT" &&
                stockOp.number("recordedAt") >= purchaseOp.number("recordedAt") &&
                stockOp.number("recordedAt") == inbound.number("recordedAt") &&
                batch.text("originOperationId") == stock && stockOp.text("resultId") == batch.text("id") &&
                batch.text("versionId") == intent.text("versionId") && intent.text("versionId") != null) {
                "Der Einkaufsabgleich belegt keinen passenden, tatsächlich bestätigten Lagerzugang."
            }
            require(line.text("versionId") == null || line.text("versionId") == intent.text("versionId"))
            require(line.text("unit") == null || line.text("unit") == intent.text("unit"))
            inboundByLine[line.text("id")] = inbound.number("delta")
        }
        reconciliations.groupBy { it.text("receiptLineId") }.forEach { (line, records) ->
            require(c10AmountSum(records.map { it.number("amount") }) <= inboundByLine.getValue(line))
        }
        val reversed = rows("operation_reversals").map { it.text("originalOperationId") }.toSet()
        reconciliations.filter { it.text("purchaseOperationId") !in reversed && it.text("stockOperationId") !in reversed }
            .groupBy { it.text("intentId") }.forEach { (id, records) ->
                require(c10AmountSum(records.map { it.number("amount") }) <= intents.getValue(id).number("amount"))
            }
    }

    private fun validateUnidentifiedMeals(archive: BackupArchive) {
        val tables = archive.tables.associateBy { it.name }
        val meals = tables.getValue("consumption_events")
        val version = meals.columns.indexOf("productVersionId")
        val amount = meals.columns.indexOf("amount")
        val unit = meals.columns.indexOf("reportedUnit")
        val id = meals.columns.indexOf("id")
        val operation = meals.columns.indexOf("operationId")
        val neutralIds = mutableSetOf<BackupCell>()
        val neutralOperations = mutableSetOf<BackupCell>()
        val ops = tables.getValue("operations")
        val byId by lazy { ops.rows.associateBy { it[ops.columns.indexOf("id")] } }
        for (row in meals.rows) {
            if (row[version] == BackupCell.Unknown) {
                fun text(column: String) = (row[meals.columns.indexOf(column)] as? BackupCell.Text)?.value
                val origin = requireNotNull(byId[row[operation]]) { "Ursprungsvorgang der Mahlzeit fehlt." }
                require(origin[ops.columns.indexOf("kind")] == BackupCell.Text("CONSUMPTION") &&
                    origin[ops.columns.indexOf("resultId")] == row[id] && text("source") == Source.USER.name &&
                    row[meals.columns.indexOf("correctsId")] == BackupCell.Unknown) {
                    "Unzugeordneter Verzehr gehört nicht zum eigenen bestätigten Verzehrvorgang."
                }
                val input = ReportedMealInput(requireNotNull(text("date")), requireNotNull(text("meal")),
                    (row[amount] as? BackupCell.Integer)?.value, (row[unit] as? BackupCell.Text)?.value?.let(BaseUnit::valueOf),
                    (row[meals.columns.indexOf("occurredAt")] as? BackupCell.Integer)?.value,
                    Quality.valueOf(requireNotNull(text("quality"))), text("note"))
                input.requireRecordedTime((origin[ops.columns.indexOf("recordedAt")] as BackupCell.Integer).value)
                require(input.meal == input.meal.trim() &&
                    origin[ops.columns.indexOf("fingerprint")] == BackupCell.Text(input.unidentifiedFingerprint())) {
                    "Unzugeordnete Mahlzeit stimmt nicht mit ihrem gespeicherten Verzehrvorgang überein."
                }
                neutralIds += row[id]
                neutralOperations += row[operation]
            } else require(row[unit] == BackupCell.Unknown) { "Einheit einer zugeordneten Mahlzeit folgt ihrer Artikelversion." }
        }
        if (neutralIds.isEmpty()) return
        fun unrelated(table: String, column: String, disallowed: Set<BackupCell>): Boolean {
            val rows = tables.getValue(table)
            val index = rows.columns.indexOf(column)
            return rows.rows.none { it[index] in disallowed }
        }
        require(unrelated("consumption_allocations", "consumptionId", neutralIds) &&
            unrelated("stock_movements", "operationId", neutralOperations) &&
            unrelated("plan_executions", "actualOperationId", neutralOperations)) {
            "Unzugeordneter Verzehr enthält einen unzulässigen Bestands- oder Planbezug."
        }
    }

    private fun validateStockHistory(archive: BackupArchive) {
        val movements = archive.tables.single { it.name == "stock_movements" }
        if (movements.rows.isEmpty()) return
        val operations = archive.tables.single { it.name == "operations" }
        val id = operations.columns.indexOf("id")
        val time = operations.columns.indexOf("recordedAt")
        val operationTimes = operations.rows.associate { it[id] to (it[time] as BackupCell.Integer).value }

        val meals = archive.tables.single { it.name == "consumption_events" }
        val mealOperation = meals.columns.indexOf("operationId")
        val mealInstant = meals.columns.indexOf("occurredAt")
        val mealTimes = meals.rows.associate { it[mealOperation] to it[mealInstant] }

        val batch = movements.columns.indexOf("batchId")
        val operation = movements.columns.indexOf("operationId")
        val delta = movements.columns.indexOf("delta")
        val kind = movements.columns.indexOf("kind")
        val occurred = movements.columns.indexOf("occurredAt")
        val recorded = movements.columns.indexOf("recordedAt")
        val batches = mutableMapOf<String, MutableList<StockBalanceMovement>>()
        for (row in movements.rows) {
            val authorTime = requireNotNull(operationTimes[row[operation]]) {
                "Ursprungsvorgang einer Bestandsbewegung fehlt."
            }
            val mealTime = mealTimes[row[operation]]
            val movementKind = (row[kind] as BackupCell.Text).value
            if (movementKind == MovementKind.CONSUMPTION.name || mealTime != null) {
                // Unknown is a stored value. A missing meal (null here) cannot prove a day-only consumption.
                require(movementKind == MovementKind.CONSUMPTION.name && mealTime == row[occurred]) {
                    "Verzehr und zugehörige Lagerbewegung haben keinen übereinstimmenden Verzehrzeitpunkt."
                }
            }
            val entries = batches.getOrPut((row[batch] as BackupCell.Text).value) { mutableListOf() }
            entries += StockBalanceMovement((row[delta] as BackupCell.Integer).value, movementKind,
                (row[occurred] as? BackupCell.Integer)?.value, (row[recorded] as BackupCell.Integer).value, authorTime)
        }
        batches.values.forEach(WriteRules::requireStockHistory)
    }
    private fun requireEnumNames(table: BackupTable, column: String, values: List<Enum<*>>) {
        val index = table.columns.indexOf(column)
        val names = values.mapTo(mutableSetOf()) { it.name }
        require(table.rows.all { (it[index] as? BackupCell.Text)?.value in names }) {
            "Sicherungsfeld ${table.name}.$column enthält einen nicht unterstützten Wert."
        }
    }
    private fun alreadyPresent(sql: SupportSQLiteDatabase, table: BackupTable, columns: List<Column>): Boolean {
        if (table.rows.isEmpty()) return true
        val pending = table.rows.toMutableSet()
        sql.query("SELECT ${columns.joinToString { "`${it.name}`" }} FROM `${table.name}`").use { cursor ->
            while (cursor.moveToNext()) pending.remove(row(cursor, columns.size))
        }
        return pending.isEmpty()
    }
    private fun quarantineHealthControl(original: List<BackupCell>, columns: List<Column>): List<BackupCell> = original.toMutableList().apply {
        val enabled = columns.indexOfFirst { it.name == "enabled" }
        val revision = columns.indexOfFirst { it.name == "authorizationRevision" }
        require(enabled >= 0 && revision >= 0)
        this[enabled] = BackupCell.Integer(0)
        this[revision] = BackupCell.Integer(Math.addExact((this[revision] as BackupCell.Integer).value, 1L))
        if (columns.any { it.name == "kinds" }) {
            listOf("lastAttemptAt", "lastErrorCode").forEach { name ->
                this[columns.indexOfFirst { it.name == name }] = BackupCell.Unknown
            }
        }
    }
    private suspend fun requireConsistent(sql: SupportSQLiteDatabase) {
        sql.query("PRAGMA foreign_key_check").use { require(!it.moveToFirst()) { "Fremdschlüssel der Sicherung sind nicht vollständig erhalten." } }
        NutritionGoalSnapshot(db.nutritionGoalDao().versions(), db.nutritionGoalDao().values())
        PersonalRestrictionSnapshot(db.personalRestrictionDao().history())
        RecipeFavoriteOperations(db,now).snapshot()
        StorageLocationReviewOperations(db,now).validateHistory()
        HealthExtraOperations(db,now).validateHistory()
    }
}
