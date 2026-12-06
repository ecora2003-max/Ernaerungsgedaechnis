package de.ernaehrung.demo.data.local

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

data class CatalogRow(@Embedded val version: ProductVersionEntity, val stockAmount: Long)
data class BatchRow(@Embedded val batch: BatchEntity, val productName: String, val unit: BaseUnit,
    val locationName: String, val stockAmount: Long, val originReversed: Boolean)
/** Minimal immutable movement evidence for a time-consistent Room stock projection. */
data class StockMovementSnapshotRow(val id: String, val batchId: String, val operationId: String,
    val movementKind: MovementKind, val delta: Long, val recordedAt: Long, val occurredAt: Long?, val occurredOn: String?,
    val operationRecordedAt: Long?, val operationKind: String?, val operationResultId: String?,
    val consumptionId: String?, val consumptionVersionId: String?,
    val consumptionAmount: Long?, val consumptionDate: String?,
    val consumptionOccurredAt: Long?, val allocationAmount: Long?,
    val consumptionAllocatedTotal: Long?, val unmatchedConsumptionAllocations: Int?)
data class MovementRow(@Embedded val movement: StockMovementEntity, val productName: String, val unit: BaseUnit)
data class OperationRow(@Embedded val operation: OperationEntity, val reversedBy: String?)
data class IngredientRow(@Embedded val ingredient: RecipeIngredientEntity, val productName: String)
data class OperationDetails(val operation: OperationEntity, val reversal: OperationReversalEntity?,
    val movements: List<MovementRow>, val consumption: ConsumptionEntity?)

/** Internal write API: application callers must use FoodStore's validated transactions. No replace/upsert of history. */
@Dao
internal interface FoodDao {
    @Query("SELECT * FROM training_events ORDER BY occurredAt DESC,id")
    suspend fun legacyTrainingEvents(): List<TrainingEventEntity>
    @Query("SELECT * FROM training_sets ORDER BY trainingId,position,id")
    suspend fun legacyTrainingSets(): List<TrainingSetEntity>
    @Insert suspend fun insertProduct(value: ProductEntity)
    @Insert suspend fun insertVersion(value: ProductVersionEntity)
    @Insert suspend fun insertAlias(value: ProductAliasEntity)
    @Query("SELECT * FROM storage_location_reviews r WHERE recordedAt<=:at AND revision=(SELECT MAX(revision) FROM storage_location_reviews WHERE locationId=r.locationId AND recordedAt<=:at) ORDER BY locationId")
    suspend fun storageLocationReviewsAt(at: Long): List<StorageLocationReviewEntity>
    @Insert suspend fun insertLocation(value: StorageLocationEntity)
    @Insert suspend fun insertOperation(value: OperationEntity)
    @Insert suspend fun insertBatch(value: BatchEntity)
    @Insert suspend fun insertBatchReview(value: BatchReviewEntity)
    @Query("SELECT * FROM batches WHERE id = :id") suspend fun originalBatch(id: String): BatchEntity?
    @Query("SELECT * FROM batch_reviews WHERE batchId = :id ORDER BY revision") suspend fun batchReviews(id: String): List<BatchReviewEntity>
    @Query("SELECT * FROM batch_reviews WHERE batchId = :id ORDER BY revision DESC LIMIT 1") suspend fun latestBatchReview(id: String): BatchReviewEntity?
    @Query("SELECT * FROM batch_reviews v WHERE recordedAt <= :at AND revision = (SELECT MAX(revision) FROM batch_reviews WHERE batchId=v.batchId AND recordedAt <= :at) ORDER BY batchId")
    suspend fun batchReviewsAt(at: Long): List<BatchReviewEntity>
    @Query("SELECT * FROM storage_capacity_reviews v WHERE recordedAt <= :at AND revision=(SELECT MAX(revision) FROM storage_capacity_reviews WHERE locationId=v.locationId AND recordedAt <= :at) ORDER BY locationId")
    suspend fun storageCapacityReviewsAt(at: Long): List<StorageCapacityReviewEntity>
    @Insert suspend fun insertMovement(value: StockMovementEntity)
    @Insert suspend fun insertConsumption(value: ConsumptionEntity)
    @Insert suspend fun insertAllocation(value: ConsumptionAllocationEntity)
    @Upsert suspend fun saveDay(value: DiaryDayEntity)
    @Insert suspend fun insertPlanSeries(value: PlanSeriesEntity)
    @Insert suspend fun insertPlanPosition(value: PlanPositionEntity)
    @Insert suspend fun insertPlanExecution(value: PlanExecutionEntity)
    @Insert suspend fun insertPlan(value: PlanEntity)
    @Insert suspend fun insertPlannedEntry(value: PlannedEntryEntity)
    @Insert suspend fun insertRecipe(value: RecipeEntity)
    @Insert suspend fun insertRecipeVersion(value: RecipeVersionEntity)
    @Insert suspend fun insertIngredient(value: RecipeIngredientEntity)
    @Insert suspend fun insertReversal(value: OperationReversalEntity)
    @Insert suspend fun insertOutputProduct(value: RecipeOutputProductEntity)
    @Insert suspend fun insertProduction(value: ProductionEntity)
    @Insert suspend fun insertPriceObservation(value: PriceObservationEntity)
    @Insert suspend fun insertBudget(value: BudgetEntity)
    @Insert suspend fun insertShoppingMark(value: ShoppingMarkEntity)
    @Insert suspend fun insertReceipt(value: ReceiptEntity)
    @Insert suspend fun insertReceiptLine(value: ReceiptLineEntity)
    @Insert suspend fun insertPurchase(value: PurchaseEventEntity)
    @Insert suspend fun insertReceiptBooking(value: ReceiptStockBookingEntity)
    @Insert suspend fun insertPaidPrice(value: PaidPriceObservationEntity)
    @Insert suspend fun insertExpenseStatus(value: ExpenseStatusEntity)
    @Insert suspend fun insertAliasDecision(value: AliasDecisionEntity)
    @Insert suspend fun insertReceiptScan(value: ReceiptScanEntity)
    @Insert suspend fun insertScanResolution(value: ReceiptScanResolutionEntity)
    @Query("SELECT * FROM product_aliases ORDER BY id") suspend fun aliases(): List<ProductAliasEntity>
    @Query("SELECT * FROM product_aliases WHERE id=:id") suspend fun alias(id: String): ProductAliasEntity?
    @Query("SELECT * FROM alias_decisions ORDER BY aliasId") suspend fun aliasDecisions(): List<AliasDecisionEntity>
    @Query("SELECT * FROM receipt_scans ORDER BY operationId") suspend fun receiptScans(): List<ReceiptScanEntity>
    @Query("SELECT * FROM receipt_scans WHERE operationId=:id") suspend fun receiptScan(id: String): ReceiptScanEntity?
    @Query("SELECT * FROM receipt_scans WHERE imageHash=:hash") suspend fun scanByImageHash(hash: String): ReceiptScanEntity?
    @Query("SELECT * FROM receipt_scan_resolutions WHERE scanId=:id") suspend fun scanResolution(id: String): ReceiptScanResolutionEntity?
    @Query("SELECT * FROM product_versions ORDER BY id") suspend fun allVersions(): List<ProductVersionEntity>
    @Query("SELECT * FROM receipts ORDER BY id") suspend fun receipts(): List<ReceiptEntity>
    @Query("SELECT * FROM receipts WHERE id=:id") suspend fun receipt(id: String): ReceiptEntity?
    @Query("SELECT * FROM receipt_lines WHERE receiptId=:id ORDER BY id") suspend fun receiptLines(id: String): List<ReceiptLineEntity>
    @Query("SELECT * FROM receipt_lines WHERE id=:id") suspend fun receiptLine(id: String): ReceiptLineEntity?
    @Query("SELECT * FROM purchase_events ORDER BY operationId") suspend fun purchases(): List<PurchaseEventEntity>
    @Query("SELECT * FROM purchase_events WHERE receiptId=:id") suspend fun purchaseForReceipt(id: String): PurchaseEventEntity?
    @Query("SELECT * FROM purchase_events WHERE operationId=:id") suspend fun purchase(id: String): PurchaseEventEntity?
    @Query("SELECT * FROM receipt_stock_bookings WHERE lineId=:id") suspend fun receiptBooking(id: String): ReceiptStockBookingEntity?
    @Query("SELECT * FROM expense_status_events WHERE startsOn=:start AND endsOn=:end ORDER BY revision DESC LIMIT 1")
    suspend fun expenseStatus(start: String, end: String): ExpenseStatusEntity?
    @Query("SELECT * FROM paid_price_observations WHERE receiptLineId=:id") suspend fun paidPriceForLine(id: String): PaidPriceObservationEntity?
    @Query("SELECT * FROM paid_price_observations ORDER BY purchasedOn, id") suspend fun allPaidPrices(): List<PaidPriceObservationEntity>
    @Query("""SELECT p.* FROM paid_price_observations p
        JOIN receipt_lines l ON l.id=p.receiptLineId
        LEFT JOIN operation_reversals r ON r.originalOperationId = p.purchaseOperationId
        LEFT JOIN receipt_stock_bookings s ON s.lineId=l.id
        LEFT JOIN operation_reversals sr ON sr.originalOperationId=s.operationId
        WHERE r.originalOperationId IS NULL
        AND (l.versionId IS NOT NULL OR (s.operationId IS NOT NULL AND sr.originalOperationId IS NULL))
        ORDER BY p.purchasedOn, p.id""")
    suspend fun activePaidPrices(): List<PaidPriceObservationEntity>
    @Query("SELECT * FROM price_observations ORDER BY id") suspend fun prices(): List<PriceObservationEntity>
    @Query("SELECT * FROM budgets ORDER BY id") suspend fun budgets(): List<BudgetEntity>
    @Query("SELECT * FROM shopping_marks WHERE startsOn=:start AND endsOn=:end AND purchaseOn=:purchase ORDER BY versionId,revision")
    suspend fun shoppingMarks(start: String, end: String, purchase: String): List<ShoppingMarkEntity>
    @Query("SELECT id FROM operations WHERE kind != 'SHOPPING_MARK' ORDER BY id") suspend fun shoppingContextOperations(): List<String>

    @Query("SELECT * FROM plans ORDER BY revision DESC, id") suspend fun allPlans(): List<PlanEntity>
    @Query("SELECT * FROM planned_entries ORDER BY date, id") suspend fun allPlannedEntries(): List<PlannedEntryEntity>
    @Query("SELECT * FROM plans WHERE id = :id") suspend fun plan(id: String): PlanEntity?
    @Query("SELECT * FROM plans WHERE seriesId = :id ORDER BY revision DESC LIMIT 1") suspend fun latestPlan(id: String): PlanEntity?
    @Query("SELECT * FROM planned_entries WHERE id = :id") suspend fun plannedEntry(id: String): PlannedEntryEntity?
    @Query("SELECT * FROM plan_executions ORDER BY actualOperationId, revision") suspend fun allPlanExecutions(): List<PlanExecutionEntity>
    @Query("SELECT * FROM plan_executions WHERE actualOperationId = :id ORDER BY revision DESC LIMIT 1") suspend fun latestExecution(id: String): PlanExecutionEntity?
    @Query("SELECT * FROM plan_executions WHERE operationId = :id") suspend fun planExecution(id: String): PlanExecutionEntity?
    @Query("SELECT * FROM operations WHERE kind IN ('CONSUMPTION','PRODUCTION') ORDER BY recordedAt DESC, id") suspend fun actualOperations(): List<OperationEntity>

    @Query("SELECT * FROM operation_reversals WHERE originalOperationId = :id") suspend fun reversal(id: String): OperationReversalEntity?
    @Query("SELECT * FROM recipe_versions WHERE id = :id") suspend fun recipeVersion(id: String): RecipeVersionEntity?
    @Query("SELECT * FROM recipe_versions WHERE recipeId = :id ORDER BY revision DESC LIMIT 1") suspend fun latestRecipeVersion(id: String): RecipeVersionEntity?
    @Query("SELECT * FROM recipe_output_products WHERE recipeId = :id") suspend fun outputProduct(id: String): RecipeOutputProductEntity?
    @Query("SELECT * FROM productions WHERE operationId = :id") suspend fun production(id: String): ProductionEntity?
    @Query("""SELECT p.* FROM productions p JOIN batches b ON b.id = p.outputBatchId
        WHERE b.versionId = :versionId""") suspend fun productionsForVersion(versionId: String): List<ProductionEntity>
    @Query("""SELECT c.* FROM consumption_events c JOIN operations o ON o.id = c.operationId
        LEFT JOIN operation_reversals r ON r.originalOperationId = c.operationId
        WHERE c.date = :date AND r.originalOperationId IS NULL ORDER BY COALESCE(c.occurredAt,o.recordedAt),c.id""")
    suspend fun activeMeals(date: String): List<ConsumptionEntity>
    @Query("""SELECT * FROM operations WHERE resultId = :date AND kind IN ('DAY_OPEN','DAY_PARTIAL','DAY_COMPLETE') ORDER BY id""")
    suspend fun dayStatusEvents(date: String): List<OperationEntity>
    @Query("SELECT * FROM consumption_events WHERE operationId = :id") suspend fun consumptionForOperation(id: String): ConsumptionEntity?
    @Query("""SELECT COUNT(*) FROM consumption_events c LEFT JOIN operation_reversals r
        ON r.originalOperationId = c.operationId WHERE r.originalOperationId IS NULL""") suspend fun activeConsumptionCount(): Int
    @Query("""SELECT EXISTS(SELECT 1 FROM stock_movements m
        WHERE m.batchId = :batchId AND m.operationId != :original
        AND NOT EXISTS(SELECT 1 FROM operation_reversals r WHERE r.originalOperationId = m.operationId OR r.reversalOperationId = m.operationId))""")
    suspend fun hasActiveDependentMovement(batchId: String, original: String): Boolean

    @Query("""SELECT o.*, r.reversalOperationId AS reversedBy FROM operations o
        LEFT JOIN operation_reversals r ON r.originalOperationId = o.id
        WHERE o.kind IN ('RECEIPT', 'CONSUMPTION', 'TRANSFER', 'WASTE', 'STOCK_COUNT', 'PRODUCTION', 'REVERSAL')
        ORDER BY o.recordedAt DESC, o.id LIMIT 30""") fun observeOperations(): Flow<List<OperationRow>>
    @Query("SELECT * FROM recipe_versions r WHERE r.revision = (SELECT MAX(revision) FROM recipe_versions WHERE recipeId = r.recipeId) ORDER BY r.name")
    fun observeRecipes(): Flow<List<RecipeVersionEntity>>
    @Query("""SELECT DISTINCT r.name FROM recipe_versions r
        JOIN recipe_ingredients i ON i.recipeVersionId = r.id
        WHERE i.productVersionId = :productVersionId AND r.revision = (
            SELECT MAX(v.revision) FROM recipe_versions v WHERE v.recipeId = r.recipeId
        ) ORDER BY r.name COLLATE NOCASE, r.name""")
    fun observeRecipeNamesUsing(productVersionId: String): Flow<List<String>>
    @Query("SELECT i.*, v.name AS productName FROM recipe_ingredients i JOIN product_versions v ON v.id = i.productVersionId ORDER BY i.position")
    fun observeIngredients(): Flow<List<IngredientRow>>
    @Query("SELECT * FROM product_versions ORDER BY name, revision DESC") fun observeVersions(): Flow<List<ProductVersionEntity>>

    @Query("SELECT * FROM operations WHERE id = :id") suspend fun operation(id: String): OperationEntity?
    @Query("SELECT * FROM operations WHERE kind='LOCAL_BACKUP_RESTORE_V1' AND fingerprint=:fingerprint ORDER BY recordedAt,id LIMIT 1")
    suspend fun backupRestoration(fingerprint: String): OperationEntity?
    @Query("""SELECT * FROM operations WHERE kind = 'RECIPE_DRAFT_ATTESTED_CONSENT_V1'
        AND resultId = :digest ORDER BY recordedAt, id""")
    suspend fun recipeDraftConsentsForDigest(digest: String): List<OperationEntity>
    @Query("SELECT * FROM product_versions WHERE id = :id") suspend fun version(id: String): ProductVersionEntity?
    @Query("SELECT * FROM product_versions WHERE productId = :id ORDER BY revision DESC LIMIT 1") suspend fun latestVersion(id: String): ProductVersionEntity?
    @Query("SELECT * FROM product_versions WHERE productId = :id ORDER BY revision") suspend fun versions(id: String): List<ProductVersionEntity>
    @Query("SELECT * FROM storage_locations ORDER BY id") suspend fun originalLocations(): List<StorageLocationEntity>
    @Query("SELECT * FROM current_storage_locations WHERE id = :id") suspend fun location(id: String): StorageLocationEntity?
    @Query("SELECT * FROM current_batches WHERE id = :id") suspend fun batch(id: String): BatchEntity?
    @Query("SELECT COUNT(*) FROM batches") suspend fun batchCount(): Int
    @Query("SELECT COALESCE(SUM(delta), 0) FROM stock_movements WHERE batchId = :id") suspend fun balance(id: String): Long
    @Query("""SELECT m.delta, m.kind, m.occurredAt, m.recordedAt, o.recordedAt AS operationRecordedAt
        FROM stock_movements m JOIN operations o ON o.id = m.operationId
        WHERE m.batchId = :batchId AND (m.recordedAt > :at OR o.recordedAt > :at)""")
    suspend fun laterStockChanges(batchId: String, at: Long): List<StockBalanceMovement>
    // v1 movements have no occurredOn; the linked consumption still has its known calendar date.
    @Query("""SELECT MAX(COALESCE(m.occurredOn, c.date)) FROM stock_movements m
        LEFT JOIN consumption_events c ON c.operationId = m.operationId WHERE m.batchId = :id""")
    suspend fun latestMovementDate(id: String): String?
    @Query("SELECT * FROM stock_movements WHERE operationId = :id ORDER BY id") suspend fun movements(id: String): List<StockMovementEntity>
    @Query("SELECT * FROM consumption_events WHERE id = :id") suspend fun consumption(id: String): ConsumptionEntity?
    @Query("SELECT COUNT(*) FROM consumption_events") suspend fun consumptionCount(): Int
    @Query("SELECT COUNT(*) FROM operations") suspend fun operationCount(): Int
    @Query("SELECT * FROM diary_days WHERE date = :date") suspend fun day(date: String): DiaryDayEntity?
    @Query("SELECT date FROM diary_days UNION SELECT c.date FROM consumption_events c LEFT JOIN operation_reversals r ON r.originalOperationId = c.operationId WHERE r.originalOperationId IS NULL ORDER BY date DESC")
    suspend fun knownNutritionDates(): List<String>
    @Query("SELECT * FROM current_storage_locations ORDER BY name, id") suspend fun allLocations(): List<StorageLocationEntity>
    @Query("SELECT * FROM recipe_versions r WHERE r.revision = (SELECT MAX(revision) FROM recipe_versions WHERE recipeId = r.recipeId) ORDER BY r.id")
    suspend fun currentRecipes(): List<RecipeVersionEntity>
    @Query("SELECT * FROM recipe_ingredients WHERE recipeVersionId = :id ORDER BY position") suspend fun ingredients(id: String): List<RecipeIngredientEntity>

    @Query("""SELECT v.*, (SELECT COALESCE(SUM(m.delta), 0) FROM stock_movements m
        JOIN batches b ON b.id = m.batchId JOIN product_versions old ON old.id = b.versionId
        WHERE old.productId = v.productId) AS stockAmount FROM product_versions v
        WHERE v.revision = (SELECT MAX(revision) FROM product_versions WHERE productId = v.productId)
        ORDER BY v.name COLLATE NOCASE, v.id""")
    fun observeCatalog(): Flow<List<CatalogRow>>

    @Query("""SELECT b.*, v.name AS productName, v.baseUnit AS unit, l.name AS locationName,
        (SELECT COALESCE(SUM(delta), 0) FROM stock_movements WHERE batchId = b.id) AS stockAmount,
        EXISTS(SELECT 1 FROM operation_reversals r WHERE r.originalOperationId = b.originOperationId) AS originReversed
        FROM current_batches b JOIN product_versions v ON v.id = b.versionId
        JOIN current_storage_locations l ON l.id = b.locationId ORDER BY b.id""")
    fun observeBatches(): Flow<List<BatchRow>>

    @Query("""SELECT b.*, v.name AS productName, v.baseUnit AS unit, l.name AS locationName,
        (SELECT COALESCE(SUM(delta), 0) FROM stock_movements WHERE batchId = b.id) AS stockAmount,
        EXISTS(SELECT 1 FROM operation_reversals r WHERE r.originalOperationId = b.originOperationId) AS originReversed
        FROM current_batches b JOIN product_versions v ON v.id = b.versionId
        JOIN current_storage_locations l ON l.id = b.locationId ORDER BY b.id""")
    suspend fun planningBatches(): List<BatchRow>
    @Query("""SELECT b.*, v.name AS productName, v.baseUnit AS unit, l.name AS locationName,
        (SELECT COALESCE(SUM(delta), 0) FROM stock_movements WHERE batchId = b.id) AS stockAmount,
        EXISTS(SELECT 1 FROM operation_reversals r WHERE r.originalOperationId = b.originOperationId) AS originReversed
        FROM batches b JOIN product_versions v ON v.id = b.versionId
        JOIN current_storage_locations l ON l.id = b.locationId ORDER BY b.id""")
    suspend fun originalPlanningBatches(): List<BatchRow>
    /** Effective movement day falls back to the linked legacy consumption date. */
    @Query("""SELECT m.id, m.batchId, m.operationId, m.kind AS movementKind,
        m.delta, m.recordedAt, m.occurredAt,
        COALESCE(m.occurredOn, c.date) AS occurredOn,
        o.recordedAt AS operationRecordedAt, o.kind AS operationKind,
        o.resultId AS operationResultId, c.id AS consumptionId,
        c.productVersionId AS consumptionVersionId, c.amount AS consumptionAmount,
        c.date AS consumptionDate, c.occurredAt AS consumptionOccurredAt,
        a.amount AS allocationAmount,
        (SELECT SUM(a2.amount) FROM consumption_allocations a2
            WHERE a2.consumptionId = c.id) AS consumptionAllocatedTotal,
        (SELECT COUNT(*) FROM consumption_allocations a3
            WHERE a3.consumptionId = c.id AND
            (SELECT COUNT(*) FROM stock_movements m2
                WHERE m2.operationId = m.operationId AND m2.batchId = a3.batchId
                AND m2.kind = 'CONSUMPTION' AND m2.delta = -a3.amount) <> 1
        ) AS unmatchedConsumptionAllocations
        FROM stock_movements m
        LEFT JOIN consumption_events c ON c.operationId = m.operationId
        LEFT JOIN consumption_allocations a ON a.consumptionId = c.id AND a.batchId = m.batchId
        LEFT JOIN operations o ON o.id = m.operationId ORDER BY m.id""")
    suspend fun stockMovementSnapshotRows(): List<StockMovementSnapshotRow>

    @Query("SELECT * FROM current_storage_locations ORDER BY name,id") fun observeLocations(): Flow<List<StorageLocationEntity>>
    @Query("""SELECT m.*, v.name AS productName, v.baseUnit AS unit FROM stock_movements m
        JOIN batches b ON b.id = m.batchId JOIN product_versions v ON v.id = b.versionId
        ORDER BY m.recordedAt DESC, m.id DESC LIMIT 30""")
    fun observeMovements(): Flow<List<MovementRow>>
    @Query("""SELECT o.* FROM operations o
        WHERE o.kind IN ('RECEIPT', 'CONSUMPTION', 'TRANSFER', 'WASTE', 'STOCK_COUNT', 'PRODUCTION', 'REVERSAL')
        AND (:batchId IS NULL OR EXISTS (SELECT 1 FROM stock_movements m WHERE m.operationId=o.id AND m.batchId=:batchId))
        AND (:operationId IS NULL OR o.id=:operationId)
        AND (:beforeAt IS NULL OR o.recordedAt<:beforeAt OR (o.recordedAt=:beforeAt AND o.id<:beforeId))
        ORDER BY o.recordedAt DESC,o.id DESC LIMIT :limit""")
    suspend fun historyOperations(batchId: String?, operationId: String?, beforeAt: Long?, beforeId: String?,limit: Int): List<OperationEntity>
    @Query("""SELECT m.*, v.name AS productName, v.baseUnit AS unit FROM stock_movements m
        JOIN batches b ON b.id = m.batchId JOIN product_versions v ON v.id = b.versionId
        WHERE m.operationId = :id ORDER BY m.id""") suspend fun movementDetails(id: String): List<MovementRow>
}

// Room 2.7.2 clearAllTables uses a partial FK comparator (DatabaseWriter).
// A deterministic child-before-parent order avoids its TimSort contract failure
// and keeps generated deletion order consistent. Self-edges do not order entities.
@Database(entities = [C10ShoppingReconciliation::class, C10ShoppingIntent::class, RecipeFavoriteEntity::class, PersonalRestrictionEntity::class, NutritionGoalRunEntity::class, NutritionGoalVersionEntity::class, NutritionGoalValueEntity::class,
    StorageLocationReviewEntity::class, StorageCapacityReviewEntity::class, BatchReviewEntity::class,
    StockMovementEntity::class,
    RecipeIngredientEntity::class,
    ConsumptionAllocationEntity::class,
    DiaryDayEntity::class,
    BudgetEntity::class,
    TrainingSetEntity::class,
    OperationReversalEntity::class,
    RecipeOutputProductEntity::class,
    ProductionEntity::class,
    PlanExecutionEntity::class,
    ShoppingMarkEntity::class,
    ReceiptStockBookingEntity::class,
    ExpenseStatusEntity::class,
    AliasDecisionEntity::class,
    ReceiptScanResolutionEntity::class,
    PaidPriceObservationEntity::class,
    HealthImportStateEntity::class,
    HealthRecordVersionEntity::class,
    HealthExtraStateEntity::class,
    HealthExtraRunEntity::class,
    HealthExtraVersionEntity::class,
    HealthExtraSampleEntity::class,
    BodyMeasurementVersionEntity::class,
    ManualWorkoutSetEntity::class,
    ProductAliasEntity::class,
    BatchEntity::class,
    ConsumptionEntity::class,
    PlannedEntryEntity::class,
    ReceiptLineEntity::class,
    PriceObservationEntity::class,
    BodyMeasurementEntity::class,
    PurchaseEventEntity::class,
    ReceiptScanEntity::class,
    HealthImportRunEntity::class,
    BodyMeasurementRunEntity::class,
    ManualWorkoutVersionEntity::class,
    ProductVersionEntity::class,
    StorageLocationEntity::class,
    OperationEntity::class,
    RecipeVersionEntity::class,
    PlanEntity::class,
    ReceiptEntity::class,
    TrainingEventEntity::class,
    PlanPositionEntity::class,
    ManualWorkoutRunEntity::class,
    ProductEntity::class,
    RecipeEntity::class,
    PlanSeriesEntity::class],
    views = [CurrentBatchView::class, CurrentStorageLocationView::class], version = 22, exportSchema = true)
@TypeConverters(ValueConverters::class)
abstract class FoodDatabase : RoomDatabase() {
    internal abstract fun foodDao(): FoodDao
    internal abstract fun c10ShoppingIntentDao(): C10ShoppingIntentDao
    internal abstract fun healthDao(): HealthImportDao
    internal abstract fun healthExtraDao(): HealthExtraDao
    internal abstract fun bodyDao(): BodyMeasurementDao
    internal abstract fun manualWorkoutDao(): ManualWorkoutDao
    internal abstract fun storageLocationReviewDao(): StorageLocationReviewDao
    internal abstract fun storageCapacityDao(): StorageCapacityDao
    internal abstract fun nutritionGoalDao(): NutritionGoalDao
    internal abstract fun personalRestrictionDao(): PersonalRestrictionDao
    internal abstract fun recipeFavoriteDao(): RecipeFavoriteDao

    companion object {
        // Separate from future production storage and from immutable UI fixtures. Never seed personal data.
        const val TEST_DATABASE_NAME = "food-local-sandbox.db"
        @Volatile private var instance: FoodDatabase? = null
        fun localSandbox(context: Context): FoodDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, FoodDatabase::class.java, TEST_DATABASE_NAME)
                .addMigrations(FoodMigrations.MIGRATION_1_2, FoodMigrations.MIGRATION_2_3, FoodMigrations.MIGRATION_3_4, FoodMigrations.MIGRATION_4_5, FoodMigrations.MIGRATION_5_6, FoodMigrations.MIGRATION_6_7, FoodMigrations.MIGRATION_7_8, FoodMigrations.MIGRATION_8_9, FoodMigrations.MIGRATION_9_10, FoodMigrations.MIGRATION_10_11, FoodMigrations.MIGRATION_11_12, FoodMigrations.MIGRATION_12_13, FoodMigrations.MIGRATION_13_14, FoodMigrations.MIGRATION_14_15, FoodMigrations.MIGRATION_15_16, FoodMigrations.MIGRATION_16_17, FoodMigrations.MIGRATION_17_18, FoodMigrations.MIGRATION_18_19, FoodMigrations.MIGRATION_19_20, FoodMigrations.MIGRATION_20_21, C10_SHOPPING_MIGRATION)
                // No fallbackToDestructiveMigration: future versions require explicit preserving migrations.
                .build().also { instance = it }
        }
    }
}
