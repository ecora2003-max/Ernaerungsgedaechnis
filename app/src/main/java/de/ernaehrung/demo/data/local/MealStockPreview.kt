package de.ernaehrung.demo.data.local

import java.time.Instant
import java.time.LocalDate

/** Derived UI proposal, not authorization or a persisted actual event. */
internal data class MealStockPreview(
    val allocations: List<PlannedAllocation> = emptyList(),
    val excluded: List<ExcludedStock> = emptyList(),
    val missing: Long? = null,
    val issue: String? = null,
    val digest: String? = null,
    val timeLimits: List<MealStockTimeLimit> = emptyList(),
    val reviewedBatches: List<BatchRow> = emptyList()
) {
    val complete get() = issue == null && missing == 0L && allocations.isNotEmpty() && digest != null
}

internal object MealStockPreviews {
    /** All amounts stay in the selected version's milli-base-unit. The caller
     * must bind its explicit gesture to digest and FoodStore rechecks every
     * physical allocation atomically at commit. Unknown data is never zero.
     */
    fun build(
        versions: List<ProductVersionEntity>, batches: List<BatchRow>,
        locations: List<StorageLocationEntity>, versionId: String, amount: Long?,
        date: String, asOf: String
    ): MealStockPreview {
        fun issue(text: String) = MealStockPreview(issue = text)
        val version = versions.singleOrNull { it.id == versionId }
            ?: return issue("Für den Bestandsvorschlag eine eindeutige Artikelversion auswählen.")
        val dates = runCatching { LocalDate.parse(date) to LocalDate.parse(asOf) }.getOrNull()
            ?: return issue("Für den Bestandsvorschlag ein gültiges Verzehrdatum eingeben.")
        if (dates.first.isAfter(dates.second)) return issue("Geplantes Essen ist noch kein Verzehr. Einen tatsächlichen Ereignistag wählen.")
        if (amount == null) return issue("Für eine Lagerentnahme die tatsächlich gegessene Menge eingeben.")
        if (amount !in 1..Amounts.MAX) return issue("Die Verzehrmenge muss positiv und innerhalb des Mengenbereichs liegen.")
        val rows = batches.filter { it.batch.versionId == version.id }
        if (rows.map { it.batch.id }.toSet().size != rows.size || rows.any { row ->
                row.stockAmount !in 0..Amounts.MAX || row.unit != version.baseUnit ||
                    listOfNotNull(row.batch.acquiredOn, row.batch.useBy, row.batch.bestBefore)
                        .any { runCatching { LocalDate.parse(it) }.isFailure }
            }) return issue("Bestandsdaten oder Einheiten sind widersprüchlich. Chargen vor einer Entnahme prüfen.")
        val confirmed = locations.filter { it.confirmed }.mapTo(mutableSetOf()) { it.id }
        val (allocations, excluded) = FefoAllocator(rows, confirmed, asOf).allocate(setOf(version.id), amount, date)
        val missing = amount - allocations.sumOf { it.amount }
        val digest = WriteRules.fingerprint("MEAL_STOCK_PREVIEW_1", version.id, version.baseUnit.name,
            version.recordedAt, amount, date, asOf, confirmed.sorted(), rows.sortedBy { it.batch.id }.map { row ->
                listOf(row.batch.id, row.batch.versionId, row.stockAmount, row.unit.name,
                    row.batch.locationId, row.batch.acquiredOn, row.batch.bestBefore, row.batch.useBy,
                    row.batch.release.name, row.originReversed)
            }, allocations.map { listOf(it.batchId, it.amount) })
        return MealStockPreview(allocations, excluded, missing, digest = digest)
    }
}

/** Current stock can exceed the maximum debit that was possible when the meal occurred. */
internal data class MealStockTimeLimit(val batchId: String, val available: Long, val reason: String)

internal suspend fun timedMealStockPreview(dao: FoodDao, versionId: String, amount: Long?, date: String,
    occurredAt: Long, now: Long): MealStockPreview {
    require(occurredAt in 0L..now && AppCalendar.today(Instant.ofEpochMilli(occurredAt)).toString() == date) {
        "Ereigniszeit und Berliner Verzehrtag müssen zu einem tatsächlichen Verzehr passen."
    }
    val version = requireNotNull(dao.version(versionId)) { "Artikelversion fehlt." }
    require(version.recordedAt in 0L..now) { "Erfassung der Artikelversion ist unplausibel." }
    val rows = dao.planningBatches().filter { it.batch.versionId == versionId }
    val locations = rows.mapTo(mutableSetOf()) { it.batch.locationId }
    val currentLocations = dao.allLocations().filter { it.id in locations }
    val today = AppCalendar.today(Instant.ofEpochMilli(now)).toString()
    val current = MealStockPreviews.build(listOf(version), rows, currentLocations, versionId, amount, date, today)
    if (current.issue != null) return current

    val batchReviews = dao.batchReviewsAt(occurredAt).associateBy { it.batchId }
    val locationReviews = dao.storageLocationReviewsAt(occurredAt).associateBy { it.locationId }
    val currentLocationReviews = dao.storageLocationReviewsAt(Long.MAX_VALUE).filter { it.locationId in locations }.associateBy { it.locationId }
    require(currentLocationReviews.values.all { it.recordedAt in 0L..now }) { "Unplausible Zeit der Lagerortprüfung." }
    val oldLocations = dao.originalLocations().filter { it.id in locations }.map { it.withReview(locationReviews[it.id]) }
    val oldRows = rows.map { row ->
        val original = requireNotNull(dao.originalBatch(row.batch.id)) { "Ursprüngliche Charge fehlt." }
        row.copy(batch = original.withReview(batchReviews[original.id]))
    }
    val historical = MealStockPreviews.build(listOf(version), oldRows, oldLocations, versionId, amount, date, date)
    if (historical.issue != null) return historical
    val excluded = (current.excluded + historical.excluded).distinct()
    val excludedIds = excluded.mapTo(mutableSetOf()) { it.batchId }
    val limits = mutableListOf<MealStockTimeLimit>()
    val provenance = mutableListOf<List<Any?>>()
    val available = oldRows.sortedBy { it.batch.id }.map { row ->
        val batch = row.batch
        val origin = requireNotNull(dao.operation(batch.originOperationId)) { "Herkunftsvorgang der Charge fehlt." }
        val kind = when (origin.kind) {
            "RECEIPT" -> MovementKind.RECEIPT
            "TRANSFER" -> MovementKind.TRANSFER
            "PRODUCTION" -> MovementKind.PRODUCTION_OUTPUT
            else -> throw IllegalArgumentException("Unzulässiger Herkunftsvorgang der Charge.")
        }
        val entry = dao.movements(origin.id).singleOrNull { it.batchId == batch.id }
        require(origin.resultId == batch.id && origin.recordedAt in version.recordedAt..now &&
            entry != null && entry.kind == kind && entry.delta in 1L..Amounts.MAX && entry.recordedAt in origin.recordedAt..now &&
            (entry.occurredAt == null || entry.occurredAt == origin.recordedAt)) {
            "Herkunftszeitpunkt, Vorgang und ursprünglicher Chargenzugang passen nicht zusammen."
        }
        val latestDay = dao.latestMovementDate(batch.id)
        val presentReview = dao.latestBatchReview(batch.id)
        require(presentReview == null || presentReview.recordedAt in 0L..now) { "Unplausible Zeit der Chargenprüfung." }
        provenance += listOf(batch.id, origin.id, origin.kind, origin.recordedAt, entry.id, entry.delta, entry.recordedAt, entry.occurredAt,
            batchReviews[batch.id]?.id, presentReview?.id, locationReviews[batch.locationId]?.id,
            currentLocationReviews[batch.locationId]?.id, latestDay)
        val limit = when {
            batch.id in excludedIds || row.stockAmount == 0L -> 0L
            entry.recordedAt > occurredAt -> {
                limits += MealStockTimeLimit(batch.id, 0, "Zugang erst nach der Verzehrzeit")
                0L
            }
            latestDay != null && latestDay > date -> {
                limits += MealStockTimeLimit(batch.id, 0, "Spätere Chargenbuchung an einem anderen Tag")
                0L
            }
            else -> {
                val changes = dao.laterStockChanges(batch.id, occurredAt)
                require(changes.all { it.operationRecordedAt in 0L..it.recordedAt && it.recordedAt <= now &&
                    it.delta in -Amounts.MAX..Amounts.MAX &&
                    (it.occurredAt == null || it.occurredAt in origin.recordedAt..it.operationRecordedAt) }) {
                    "Unplausible Bewegungszeiten im Chargenverlauf."
                }
                val orderedChanges = changes.sortedWith(compareBy({ it.operationRecordedAt }, { it.recordedAt }, { it.occurredAt }, { it.kind }, { it.delta }))
                provenance += listOf(batch.id, orderedChanges.map { listOf(it.operationRecordedAt, it.recordedAt, it.occurredAt, it.kind, it.delta) })
                val capacity = WriteRules.availableDebitAt(row.stockAmount, changes, occurredAt)
                if (capacity < row.stockAmount) limits += MealStockTimeLimit(batch.id, capacity, "Bestand im weiteren Buchungsverlauf begrenzt")
                capacity
            }
        }
        row.copy(stockAmount = limit)
    }
    val preview = MealStockPreviews.build(listOf(version), available, oldLocations, versionId, amount, date, date)
    val digest = WriteRules.fingerprint("TIMED_MEAL_STOCK_V1", occurredAt, current.digest, historical.digest, preview.digest, provenance)
    val allocatedIds = preview.allocations.mapTo(mutableSetOf()) { it.batchId }
    val historicalLocations = oldLocations.associateBy { it.id }
    return preview.copy(excluded = excluded, digest = digest, timeLimits = limits,
        reviewedBatches = available.filter { it.batch.id in allocatedIds }.map { row ->
            row.copy(locationName = historicalLocations.getValue(row.batch.locationId).name)
        })
}
