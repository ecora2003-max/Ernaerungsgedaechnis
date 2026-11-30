package de.ernaehrung.demo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.backup.*
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRoomTest {
    private lateinit var source: FoodDatabase
    private lateinit var target: FoodDatabase
    private lateinit var store: FoodStore
    private lateinit var destination: FoodStore
    private lateinit var version: String
    private lateinit var batch: String
    private val appId = "de.ernaehrung.demo"
    private val day = "2026-11-05"
    private val at = HEALTH_AT + 5000
    @Before fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        source = Room.inMemoryDatabaseBuilder(context, FoodDatabase::class.java).build()
        target = Room.inMemoryDatabaseBuilder(context, FoodDatabase::class.java).build()
        store = FoodStore(source) { at }; destination = FoodStore(target) { at }
        version = store.rememberProduct("product", ProductInput("Synthetische Sicherungsware", energyKcal = 0.0))
        val location = store.addLocation("location", "Synthetischer Vorrat", true)
        batch = store.receive("receive", BatchInput(version, location, 100_000, day, release = ReleaseStatus.RELEASED), true)
        store.reviewBatch("review", BatchReviewInput(batch, null, day, "2026-11-07", null, null, null,
            ReleaseStatus.RELEASED, "Geprüfte Bedingungen", "Originale behalten", true), true)
        store.consume("meal", ConsumptionInput(version, day, "Synthetisch tatsächlich erfasst", 10_000, listOf(Allocation(batch, 10_000))), true)
        store.setDayStatus("complete", day, DayStatus.COMPLETE, store.dayNutrition(day).snapshot, true)
        store.savePurchase("paid", PurchaseInput("SICHERUNGSTEST", day, 0, listOf(PurchaseLineInput(
            originalText = "Preis bekannt, Menge unbekannt", versionId = version, totalCents = 0)), "Teilwissen"), true)
        store.saveBodyMeasurement("body", BodyMeasurementInput(BodyMetric.WEIGHT, "73,0400", day), null, true)
        store.beginManualWorkout("training")
        store.saveManualWorkout("training", ManualWorkoutInput("Synthetischer Lauf", FitnessTimestampInput(day), durationMinutes = "0,50"), null, null, true)
        store.enableFitnessImport("enable", true, true)
        store.syncFitness("sync", SyntheticHealthSource(healthSnapshot(records = listOf(healthSteps(0),
            healthWorkout().copy(endAt = HEALTH_AT + 60_000)), aggregate = null)))
        Unit
    }
    @After fun close() { source.close(); target.close() }
    private fun digest(archive: BackupArchive) = BackupArchiveCodec.digest(BackupArchiveCodec.encode(archive))
    private suspend fun capture(fitness: Boolean = true) = store.captureBackup(appId, fitness, true)
    private suspend fun restore(archive: BackupArchive, key: String = "restore") = destination.restoreBackup(key, archive, digest(archive), appId, true)
    private fun emptyTarget() {
        FoodBackupStore.TABLES.forEach { table -> target.openHelper.readableDatabase.query("SELECT COUNT(*) FROM `$table`").use {
            assertTrue(it.moveToFirst()); assertEquals("No partial rows in $table", 0, it.getInt(0))
        } }
    }
    private suspend fun rejected(block: suspend () -> Unit) {
        assertTrue(runCatching { block() }.isFailure); emptyTarget()
    }
    private fun change(archive: BackupArchive, table: String, column: String, value: BackupCell, rowId: String? = null) = archive.copy(tables = archive.tables.map { t ->
        if (t.name != table) t else t.copy(rows = t.rows.mapIndexed { index, row ->
            val selected = if (rowId == null) index == 0 else row[t.columns.indexOf("id")] == BackupCell.Text(rowId)
            if (!selected) row else row.toMutableList().apply { this[t.columns.indexOf(column)] = value }
        })
    })

    @Test fun unidentifiedMealArchiveRequiresItsOwnOperationAndNoAllocationMovementOrPlanLink() = runBlocking {
        val report = ReportedMealInput(day, "Essen außer Haus", 125_000, BaseUnit.MILLILITRE, quality = Quality.ESTIMATED)
        val neutral = store.recordUnidentifiedMeal("neutral", report, true)
        val archive = capture(false)
        val mealTable = "consumption_events"
        suspend fun rejectBeforeWrite(invalid: BackupArchive) {
            rejected { destination.validateBackupForPreview(invalid, appId, digest(invalid)) }
            rejected { restore(invalid) }
        }
        rejectBeforeWrite(change(archive, mealTable, "reportedUnit", BackupCell.Unknown, neutral))
        rejectBeforeWrite(change(archive, mealTable, "amount", BackupCell.Integer(0), neutral))
        rejectBeforeWrite(change(archive, mealTable, "source", BackupCell.Text("LABEL"), neutral))
        val otherMeal = requireNotNull(source.foodDao().consumptionForOperation("meal"))
        rejectBeforeWrite(change(archive, mealTable, "correctsId", BackupCell.Text(otherMeal.id), neutral))
        rejectBeforeWrite(change(archive, "operations", "kind", BackupCell.Text("PRICE"), "neutral"))
        rejectBeforeWrite(change(archive, "operations", "resultId", BackupCell.Text("another"), "neutral"))
        rejectBeforeWrite(change(archive, "operations", "fingerprint", BackupCell.Text("wrong"), "neutral"))
        rejectBeforeWrite(change(archive, "stock_movements", "operationId", BackupCell.Text("neutral")))
        val allocation = change(archive, "consumption_allocations", "consumptionId", BackupCell.Text(neutral))
        rejectBeforeWrite(allocation.copy(tables = allocation.tables.map { if (it.name == "stock_movements") it.copy(rows = emptyList()) else it }))
        val withLink = archive.copy(tables = archive.tables.map { table ->
            if (table.name != "plan_executions") table else table.copy(rows = listOf(table.columns.map { column -> when (column) {
                "actualOperationId" -> BackupCell.Text("neutral")
                "revision", "assigned" -> BackupCell.Integer(1L)
                "previousId" -> BackupCell.Unknown
                else -> BackupCell.Text("synthetic")
            } }))
        })
        rejectBeforeWrite(withLink)
        for (old in 13..20) rejectBeforeWrite(publishedBackupFixture(archive, old))
        assertEquals(BackupRestoreStatus.RESTORED, restore(archive).status)
        assertEquals(BackupRestoreStatus.ALREADY_PRESENT, restore(archive).status)
        assertEquals(neutral, destination.recordUnidentifiedMeal("neutral", report, true))
        assertEquals(store.dayNutrition(day), destination.dayNutrition(day))
        assertTrue(target.foodDao().movements("neutral").isEmpty())
    }

    @Test fun fullEncryptedRestorePreservesOriginalIdsNullZeroDecimalsReviewsAndHistoryButDoesNotEnableAProvider() = runBlocking {
        val before = source.foodDao().operationCount()
        val archive = capture(); assertEquals(56, archive.tables.size)
        assertEquals(FoodBackupStore.TABLES, archive.tables.map { it.name }.toSet())
        assertEquals(before, source.foodDao().operationCount())
        val bytes = BackupArchiveCodec.encode(archive)
        val password = "synthetic-backup-password".toCharArray()
        val decoded = BackupArchiveCodec.decode(BackupEncryption().open(BackupEncryption().seal(bytes, password), password))
        assertEquals(BackupRestoreStatus.RESTORED, restore(decoded).status)
        assertEquals(before + 1, target.foodDao().operationCount())
        assertEquals(source.foodDao().allVersions(), target.foodDao().allVersions())
        assertEquals(source.foodDao().originalBatch(batch), target.foodDao().originalBatch(batch))
        assertEquals(source.foodDao().batchReviews(batch), target.foodDao().batchReviews(batch))
        assertEquals(90_000L, target.foodDao().balance(batch))
        assertEquals(store.dayNutrition(day), destination.dayNutrition(day))
        assertEquals(source.foodDao().purchases(), target.foodDao().purchases())
        val paid = target.foodDao().receipts().single(); assertEquals(0L, paid.totalCents)
        assertNull(target.foodDao().receiptLines(paid.id).single().amount)
        assertEquals(source.bodyDao().versions(), target.bodyDao().versions())
        assertEquals("73,0400", target.bodyDao().versions().single().rawValue)
        assertEquals(source.manualWorkoutDao().versions(), target.manualWorkoutDao().versions())
        val origin = FitnessHealthPolicy.SAMSUNG_PACKAGE
        assertEquals(source.healthDao().history(origin), target.healthDao().history(origin))
        assertEquals(0L, target.healthDao().latest(origin).single { it.kind == "STEPS" }.steps)
        val deferred = target.healthDao().latest(origin).single { it.kind == "WORKOUT" }
        assertFalse(deferred.visible)
        assertEquals(FitnessRecordVisibility.DEFERRED_END_AFTER_CAPTURE, deferred.visibilityReason)
        assertEquals(HEALTH_AT + 60_000, deferred.endAt)
        assertFalse(target.healthDao().state(origin)!!.enabled)
        assertEquals(source.healthDao().state(origin)!!.authorizationRevision + 1, target.healthDao().state(origin)!!.authorizationRevision)
        val count = target.foodDao().operationCount()
        assertEquals(BackupRestoreStatus.ALREADY_PRESENT, restore(decoded).status)
        assertEquals(BackupRestoreStatus.ALREADY_PRESENT, restore(decoded, "different-retry-key").status)
        assertEquals(count, target.foodDao().operationCount()); assertEquals(90_000L, target.foodDao().balance(batch))
        destination.purgeBodyMeasurements("delete-restored-body", true)
        destination.purgeLocalFitnessImport("delete-restored-health", true)
        assertEquals(BackupRestoreStatus.ALREADY_PRESENT, restore(decoded, "late-after-purge").status)
        assertTrue(target.bodyDao().versions().isEmpty()); assertTrue(target.healthDao().history(origin).isEmpty())
    }

    @Test fun foodOnlyScopeExcludesEveryFitnessTableWithoutMutatingTheSourceOrGuessingUnknownValues() = runBlocking {
        val before = source.healthDao().state(FitnessHealthPolicy.SAMSUNG_PACKAGE)
        val archive = capture(false)
        assertFalse(archive.fitnessIncluded)
        assertTrue(archive.tables.filter { it.name in FoodBackupStore.FITNESS_TABLES }.all { it.rows.isEmpty() })
        restore(archive)
        assertEquals(store.dayNutrition(day), destination.dayNutrition(day))
        assertTrue(target.bodyDao().versions().isEmpty()); assertTrue(target.manualWorkoutDao().versions().isEmpty())
        assertNull(target.healthDao().state(FitnessHealthPolicy.SAMSUNG_PACKAGE))
        assertEquals(before, source.healthDao().state(FitnessHealthPolicy.SAMSUNG_PACKAGE))
        assertEquals(90_000L, target.foodDao().balance(batch))
    }

    @Test fun workoutMetricBackupRequiresFitnessScopePreservesKnownZeroAndCannotResurrectAfterPurge(): Unit = runBlocking {
        val provider = SyntheticHealthSource(healthSnapshot(HEALTH_AT + 1, listOf(healthSteps(0), healthWorkout()), aggregate = null))
        store.syncFitness("completed", provider)
        val row = source.healthDao().latest(FitnessHealthPolicy.SAMSUNG_PACKAGE).single { it.kind == "WORKOUT" }
        provider.durationReply = { q -> FitnessWorkoutDurationSnapshot(sourcePackage = FitnessHealthPolicy.SAMSUNG_PACKAGE,
            windowStart = q.startAt, windowEnd = q.endAt, capturedAt = at, records = listOf(healthWorkout()),
            durationMillis = 0, status = FitnessWorkoutDurationStatus.AVAILABLE) }
        val metric = store.readFitnessWorkoutDuration("duration-zero", provider, row.durationTarget())
        val food = capture(false)
        assertTrue(food.tables.filter { it.name in FoodBackupStore.FITNESS_TABLES }.all { it.rows.isEmpty() })
        val archive = capture(true); restore(archive)
        val cache = destination.fitnessCache().first()
        assertFalse(cache.state.enabled); assertEquals(metric, cache.knownDurations.single())
        assertEquals(0L, cache.knownDurations.single().workoutDurationMillis)
        destination.purgeLocalFitnessImport("purge", true)
        assertEquals(BackupDestination.ALREADY_ACCOUNTED_FOR, destination.validateBackupForPreview(archive, appId, digest(archive)).destination)
        assertEquals(BackupRestoreStatus.ALREADY_PRESENT, restore(archive, "retry-after-purge").status)
        assertTrue(destination.fitnessCache().first().knownDurations.isEmpty())
        val marker = target.healthDao().run("duration-zero")!!
        assertNull(marker.workoutExternalId); assertNull(marker.workoutDurationMillis); assertNull(marker.workoutDurationAttempt)
    }

    @Test fun pinnedPublishedThirteenThroughNineteenArchivesGainOnlyEmptyExtraDomainsAndKeepOriginalRetryDigest(): Unit = runBlocking {
        val provider = SyntheticExtraSource()
        store.authorizeHealthExtra("extra-permission", HealthExtraSelection(HealthExtraKind.entries.toSet()), provider, true)
        store.syncHealthExtra("extra-read", provider)
        val extraRows = source.healthExtraDao().latest()
        val extraSamples = source.healthExtraDao().latestSamples()
        assertTrue(extraRows.isNotEmpty() && extraSamples.isNotEmpty())
        val full = capture()
        val pins = mapOf(13 to "ddbdbf0fb475ae9d3a5c9a40b4284aa3", 14 to "adf43266f88da0de1632891687871124",
            15 to "f0276403a772111cf77efeaf250b4b2b", 16 to "e2d5d92fe1b98be4adaf09fc57288228",
            17 to "ac53ed935c0fb8f4986777c82f6cdfb5", 18 to "ee216143184cd60023a7c45e8dd1db92", 19 to "8f344563dbaf81105d195b506157c252",
            20 to "116f8038c5cdfc021c1a113b53022b17")
        for ((version, pin) in pins) {
            target.close(); target = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build()
            destination = FoodStore(target) { at }
            val archive = publishedBackupFixture(full, version)
            assertEquals(pin, archive.identityHash)
            assertTrue(destination.validateBackupForPreview(archive, appId, digest(archive)).olderSchema)
            assertEquals(BackupRestoreStatus.RESTORED, restore(archive).status)
            assertEquals(digest(archive), target.foodDao().operation("restore")!!.resultId)
            assertEquals(BackupRestoreStatus.ALREADY_PRESENT, restore(archive, "same-original").status)
            target.healthDao().runs(FitnessHealthPolicy.SAMSUNG_PACKAGE).forEach {
                assertNull(it.workoutDurationMillis); assertNull(it.workoutExternalId); assertNull(it.workoutDurationStatus); assertNull(it.workoutDurationAttempt)
            }
            if (version == 20) {
                assertEquals(extraRows, target.healthExtraDao().latest())
                assertEquals(extraSamples, target.healthExtraDao().latestSamples())
                assertFalse(target.healthExtraDao().state()!!.enabled)
            } else {
                assertTrue(target.healthExtraDao().latest().isEmpty())
                assertTrue(target.healthExtraDao().latestSamples().isEmpty())
            }
            assertFalse(target.healthDao().state(FitnessHealthPolicy.SAMSUNG_PACKAGE)!!.enabled)
        }
    }

    @Test fun missingConsentChangedDigestApplicationSchemaColumnsOrFitnessScopeNeverWriteAnything() = runBlocking {
        val archive = capture()
        rejected { destination.restoreBackup("unconfirmed", archive, digest(archive), appId, false) }
        rejected { destination.restoreBackup("changed", archive, "wrong", appId, true) }
        rejected { restore(archive.copy(applicationId = "different.app")) }
        rejected { restore(archive.copy(databaseVersion = 999)) }
        rejected { restore(archive.copy(identityHash = "different-schema")) }
        rejected { restore(archive.copy(fitnessIncluded = false)) }
        rejected { restore(archive.copy(tables = archive.tables.drop(1))) }
        val table = archive.tables.first { it.name == "products" }
        rejected { restore(archive.copy(tables = archive.tables.map { if (it.name == table.name) it.copy(columns = it.columns.reversed()) else it })) }
        assertTrue(runCatching { store.captureBackup(appId, true, false) }.isFailure)
    }

    @Test fun brokenReferencesAndNegativeBalancesRollbackTheWholeCopyAndLeaveForeignKeysEnabled() = runBlocking {
        val archive = capture()
        rejected { restore(change(archive, "product_versions", "productId", BackupCell.Text("missing-product"))) }
        rejected { restore(change(archive, "stock_movements", "delta", BackupCell.Integer(-1_000_000))) }
        rejected { restore(change(archive, "product_versions", "energyKcal", BackupCell.Real(Double.NaN.toRawBits()))) }
        target.openHelper.writableDatabase.query("PRAGMA foreign_keys").use { assertTrue(it.moveToFirst()); assertEquals(1, it.getInt(0)) }
        target.openHelper.writableDatabase.query("PRAGMA defer_foreign_keys").use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
        assertEquals(BackupRestoreStatus.RESTORED, restore(archive).status)
    }

    @Test fun stockEnumsMustBeReadableInOriginalAndHistoricalRowsBeforeApprovingOrRestoring() = runBlocking {
        val firstReview = source.foodDao().batchReviews(batch).single().id
        val blocked = BatchReviewInput(batch, firstReview, day, null, null, null, null,
            ReleaseStatus.BLOCKED, null, "Historische Sperre", false)
        val secondReview = store.reviewBatch("block-batch", blocked, true)
        val lastReview = store.reviewBatch("uncheck-batch", blocked.copy(expectedPreviousId = secondReview,
            release = ReleaseStatus.UNCHECKED, reason = "Freigabe offen"), true)
        store.rememberProduct("liquid", ProductInput("Testflüssigkeit", unit = BaseUnit.MILLILITRE))
        store.rememberProduct("portions", ProductInput("Testportion", unit = BaseUnit.PORTION))
        val archive = capture(false)
        val brokenHistory = change(archive, "batch_reviews", "release", BackupCell.Text("released"), firstReview)
        val invalidArchives = listOf(
            change(archive, "batches", "release", BackupCell.Text("NEW_STATUS"), batch),
            brokenHistory,
            change(archive, "batch_reviews", "release", BackupCell.Text("NEW_STATUS"), lastReview),
            change(archive, "product_versions", "baseUnit", BackupCell.Text("g"), version),
            publishedBackupFixture(brokenHistory, 13)
        )
        for (invalid in invalidArchives) {
            val preview = runCatching { destination.validateBackupForPreview(invalid, appId, digest(invalid)) }
            assertTrue("An unreadable archive cannot be approved", preview.exceptionOrNull() is IllegalArgumentException)
            val imported = runCatching { restore(invalid) }
            assertTrue("An unreadable archive cannot be restored", imported.exceptionOrNull() is IllegalArgumentException)
            emptyTarget()
        }

        val older = publishedBackupFixture(archive, 13)
        assertTrue(destination.validateBackupForPreview(older, appId, digest(older)).olderSchema)
        assertEquals(BackupRestoreStatus.RESTORED, restore(older).status)
        assertEquals(ReleaseStatus.RELEASED, target.foodDao().originalBatch(batch)!!.release)
        assertEquals(listOf(ReleaseStatus.RELEASED, ReleaseStatus.BLOCKED, ReleaseStatus.UNCHECKED),
            target.foodDao().batchReviews(batch).map { it.release })
        assertEquals(ReleaseStatus.UNCHECKED, destination.batches().first().single().batch.release)
        assertEquals(BaseUnit.entries.toSet(), target.foodDao().allVersions().map { it.baseUnit }.toSet())
    }

    @Test fun batchBalanceBoundariesRejectDamagedArchivesAndKeepTheTargetReusable() = runBlocking {
        val maximumCorrection = Amounts.MAX - source.foodDao().balance(batch)
        store.correctStock("count-to-max", StockCountInput(batch, 90_000, Amounts.MAX, day, "Gezählt"), true)
        val location = source.foodDao().originalBatch(batch)!!.locationId
        val empty = store.receive("full-batch", BatchInput(version, location, Amounts.MAX, day), true)
        store.waste("empty", WasteInput(empty, Amounts.MAX, day, "Entsorgt"), true)
        val valid = capture(false)

        fun withDeltas(vararg changes: Pair<String, Long>): BackupArchive {
            val replacements = changes.toMap()
            return valid.copy(tables = valid.tables.map { table ->
                if (table.name != "stock_movements") return@map table
                val operation = table.columns.indexOf("operationId")
                val delta = table.columns.indexOf("delta")
                table.copy(rows = table.rows.map mapMovement@{ row ->
                    val key = (row[operation] as BackupCell.Text).value
                    val replacement = replacements[key] ?: return@mapMovement row
                    row.toMutableList().apply { this[delta] = BackupCell.Integer(replacement) }
                })
            })
        }

        suspend fun rejectQuantities(archive: BackupArchive) {
            val error = runCatching { restore(archive) }.exceptionOrNull()
            assertTrue("Expected a quantity validation failure, got $error", error is IllegalArgumentException)
            emptyTarget()
        }
        // Each delta is individually legal, but their batch sum is MAX + 1.
        rejectQuantities(withDeltas("count-to-max" to maximumCorrection + 1))
        // Extreme signed integers must neither overflow SQLite SUM nor cancel into a valid-looking balance.
        rejectQuantities(withDeltas("receive" to Long.MAX_VALUE))
        rejectQuantities(withDeltas("count-to-max" to Long.MIN_VALUE))
        rejectQuantities(withDeltas("receive" to Long.MAX_VALUE, "count-to-max" to -(Long.MAX_VALUE - 10_000)))

        assertEquals(BackupRestoreStatus.RESTORED, restore(valid).status)
        assertEquals(Amounts.MAX, target.foodDao().balance(batch))
        assertEquals(0L, target.foodDao().balance(empty))
        assertEquals(BackupRestoreStatus.ALREADY_PRESENT, restore(valid).status)
    }

    private suspend fun creditedThenSpent(): BackupArchive {
        val location = source.foodDao().originalBatch(batch)!!.locationId
        val extra = store.receive("extra", BatchInput(version, location, 200_000, day, release = ReleaseStatus.RELEASED), true)
        FoodStore(source) { at + 2 }.correctStock("count-up", StockCountInput(extra, 200_000, 300_000, day, "Gezählt"), true)
        FoodStore(source) { at + 3 }.waste("spent", WasteInput(extra, 250_000, day, "Entsorgt"), true)
        return FoodStore(source) { at + 10 }.captureBackup(appId, false, true)
    }

    @Test fun previewRejectsAnIntermediateNegativeBalanceEvenWithAPositiveFinalBalance() = runBlocking {
        val valid = creditedThenSpent()
        val invalid = change(valid, "operations", "recordedAt", BackupCell.Integer(at + 4), "count-up")
        val result = runCatching { destination.validateBackupForPreview(invalid, appId, digest(invalid)) }
        assertTrue("Preview accepted a temporary balance of -50 g", result.exceptionOrNull() is IllegalArgumentException)
        emptyTarget()
    }

    @Test fun directRestoreRejectsAnIntermediateNegativeBalanceAndCanRetryWithAValidHistoricalArchive() = runBlocking {
        val valid = creditedThenSpent()
        val movement = source.foodDao().movements("count-up").single()
        val invalid = publishedBackupFixture(change(valid, "stock_movements", "recordedAt", BackupCell.Integer(at + 4), movement.id), 13)
        val result = runCatching { restore(invalid) }
        assertTrue("Restore accepted a temporary balance of -50 g", result.exceptionOrNull() is IllegalArgumentException)
        emptyTarget()
        val tied = change(valid, "operations", "recordedAt", BackupCell.Integer(at + 3), "count-up")
        val old = publishedBackupFixture(tied, 13)
        assertTrue(destination.validateBackupForPreview(old, appId, digest(old)).olderSchema)
        assertEquals(BackupRestoreStatus.RESTORED, restore(old).status)
        assertEquals(50_000L, target.foodDao().balance(movement.batchId))
        assertEquals(BackupRestoreStatus.ALREADY_PRESENT, restore(old).status)
    }

    @Test fun restoreRejectsAnIntermediateBalanceOverMaximumDespiteALegalFinalBalance() = runBlocking {
        val location = source.foodDao().originalBatch(batch)!!.locationId
        val extra = store.receive("extra", BatchInput(version, location, Amounts.MAX - 1, day, release = ReleaseStatus.RELEASED), true)
        FoodStore(source) { at + 1 }.consume("spent", ConsumptionInput(version, day, "Probe",
            10, listOf(Allocation(extra, 10)), occurredAt = at + 1), true)
        FoodStore(source) { at + 2 }.correctStock("count-up", StockCountInput(extra, Amounts.MAX - 11, Amounts.MAX - 1, day, "Gezählt"), true)
        val valid = FoodStore(source) { at + 10 }.captureBackup(appId, false, true)
        val invalid = change(valid, "operations", "recordedAt", BackupCell.Integer(at + 3), "spent")
        val result = runCatching { restore(invalid) }
        assertTrue("Restore accepted a temporary balance above MAX", result.exceptionOrNull() is IllegalArgumentException)
        emptyTarget()
    }

    @Test fun restoreRespectsPhysicalConsumptionTimeAndPreservesValidRetrospectiveMeals() = runBlocking {
        val later = FoodStore(source) { at + 2 }
        later.correctStock("count-up", StockCountInput(batch, 90_000, 190_000, day, "Gezählt"), true)
        val recorded = FoodStore(source) { at + 4 }
        val meal = recorded.consume("late-meal", ConsumptionInput(version, day, "Mittag",
            180_000, listOf(Allocation(batch, 180_000)), occurredAt = at + 2), true)
        val valid = recorded.captureBackup(appId, false, true)
        val movement = source.foodDao().movements("late-meal").single()
        val invalid = change(change(valid, "stock_movements", "occurredAt", BackupCell.Integer(at + 1), movement.id),
            "consumption_events", "occurredAt", BackupCell.Integer(at + 1), meal)
        val result = runCatching { restore(invalid) }
        assertTrue("Restore spent a later count before it happened", result.exceptionOrNull() is IllegalArgumentException)
        emptyTarget()
        assertEquals(BackupRestoreStatus.RESTORED, restore(valid).status)
        assertEquals(at + 2, target.foodDao().consumption(meal)!!.occurredAt)
        assertEquals(10_000L, target.foodDao().balance(batch))
    }

    @Test fun restoreRejectsADiaryInstantThatWouldSpendStockBeforeItsCount() = runBlocking {
        val location = source.foodDao().originalBatch(batch)!!.locationId
        val other = store.receive("other", BatchInput(version, location, 20_000, day, release = ReleaseStatus.RELEASED), true)
        FoodStore(source) { at + 2 }.correctStock("count-up",
            StockCountInput(batch, 90_000, 190_000, day, "Gezählt"), true)
        val recorded = FoodStore(source) { at + 4 }
        val meal = recorded.consume("late-meal", ConsumptionInput(version, day, "Mittag", 180_000,
            listOf(Allocation(batch, 170_000), Allocation(other, 10_000)), occurredAt = at + 2), true)
        val valid = recorded.captureBackup(appId, false, true)
        val invalid = change(valid, "consumption_events", "occurredAt", BackupCell.Integer(at + 1), meal)
        val result = runCatching { restore(invalid) }
        if (result.isSuccess) fail("Restored diary instant ${target.foodDao().consumption(meal)!!.occurredAt} with movement instants " +
            target.foodDao().movements("late-meal").map { it.occurredAt })
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        emptyTarget()
        val movement = source.foodDao().movements("late-meal").single { it.batchId == other }
        val missingTime = change(valid, "stock_movements", "occurredAt", BackupCell.Unknown, movement.id)
        assertTrue(runCatching { restore(missingTime) }.exceptionOrNull() is IllegalArgumentException)
        emptyTarget()
        val wrongKind = change(valid, "stock_movements", "kind", BackupCell.Text(MovementKind.PRODUCTION_INPUT.name), movement.id)
        assertTrue(runCatching { restore(wrongKind) }.exceptionOrNull() is IllegalArgumentException)
        emptyTarget()
        assertEquals(BackupRestoreStatus.RESTORED, restore(valid).status)
        assertEquals(at + 2, target.foodDao().consumption(meal)!!.occurredAt)
        assertEquals(listOf(at + 2, at + 2), target.foodDao().movements("late-meal").map { it.occurredAt })
    }

    @Test fun historicalDayOnlyMealsPreserveUnknownTimesButCannotAcquireOneOnTheMovementAlone() = runBlocking {
        val originalMeal = source.foodDao().consumptionForOperation("meal")!!
        val movement = source.foodDao().movements("meal").single()
        val unallocated = store.consume("unallocated", ConsumptionInput(version, day, "Ohne Lagerbezug", 10_000, occurredAt = at), true)
        val recipe = store.saveRecipe("recipe", RecipeInput("Zubereitung", 1_000,
            listOf(RecipeItemInput(version, 10_000)), "Garen"))
        store.produce("produce", ProductionInput(recipe, 1_000, listOf(Allocation(batch, 10_000)),
            source.foodDao().originalBatch(batch)!!.locationId, day, true, "Geprüft"), true)
        store.reverse("undo-produce", ReversalInput("produce", day, "Korrektur"), true)
        val valid = publishedBackupFixture(change(capture(false), "stock_movements", "occurredOn", BackupCell.Unknown, movement.id), 13)
        val invalid = change(valid, "stock_movements", "occurredAt", BackupCell.Integer(at), movement.id)
        val preview = runCatching { destination.validateBackupForPreview(invalid, appId, digest(invalid)) }
        assertTrue("An unconfirmed occurrence was approved", preview.exceptionOrNull() is IllegalArgumentException)
        emptyTarget()
        assertTrue(destination.validateBackupForPreview(valid, appId, digest(valid)).olderSchema)
        assertEquals(BackupRestoreStatus.RESTORED, restore(valid).status)
        assertNull(target.foodDao().consumption(originalMeal.id)!!.occurredAt)
        assertNull(target.foodDao().movements("meal").single().occurredAt)
        assertNull(target.foodDao().movements("meal").single().occurredOn)
        assertEquals(at, target.foodDao().consumption(unallocated)!!.occurredAt)
        assertTrue(target.foodDao().movements("unallocated").isEmpty())
        assertEquals(setOf(MovementKind.PRODUCTION_INPUT, MovementKind.PRODUCTION_OUTPUT),
            target.foodDao().movements("produce").map { it.kind }.toSet())
        assertEquals(2, target.foodDao().movements("undo-produce").size)
    }

    @Test fun anExistingOriginalNeedsNoCopyAndDivergentTargetDataIsNeverOverwrittenOrMerged() = runBlocking {
        val archive = capture(); val count = source.foodDao().operationCount()
        val fileDigest = digest(archive)
        assertEquals(BackupDestination.ALREADY_ACCOUNTED_FOR, store.validateBackupForPreview(archive, appId, fileDigest).destination)
        val emptyCheck = destination.validateBackupForPreview(archive, appId, fileDigest)
        assertEquals(BackupDestination.EMPTY, emptyCheck.destination)
        emptyTarget()
        assertEquals(BackupRestoreStatus.ALREADY_PRESENT, store.restoreBackup("same-original", archive, fileDigest, appId, true).status)
        assertEquals(count, source.foodDao().operationCount())
        val own = destination.rememberProduct("own", ProductInput("Vorhandene andere Daten", energyKcal = null))
        val before = destination.captureBackup(appId, true, true)
        assertEquals(BackupDestination.CONFLICT, destination.validateBackupForPreview(archive, appId, fileDigest).destination)
        val stale = runCatching {
            destination.restoreBackup("stale-preview", archive, fileDigest, appId, true, emptyCheck.destination)
        }.exceptionOrNull()
        assertTrue(stale is BackupDestinationChanged)
        assertTrue(runCatching { restore(archive) }.isFailure)
        assertTrue(runCatching { destination.restoreBackup("own", archive, digest(archive), appId, true) }.isFailure)
        assertEquals(before, destination.captureBackup(appId, true, true))
        assertEquals(own, target.foodDao().allVersions().single().id)
        assertEquals(1, target.foodDao().operationCount())
    }
}
