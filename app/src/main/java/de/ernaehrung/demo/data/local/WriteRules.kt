package de.ernaehrung.demo.data.local

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal data class StockBalanceMovement(val delta: Long, val kind: String, val occurredAt: Long?,
    val recordedAt: Long, val operationRecordedAt: Long) {
    fun effectiveAt(physical: Boolean): Long {
        val committed = maxOf(recordedAt, operationRecordedAt)
        return if (physical && kind == MovementKind.CONSUMPTION.name && delta < 0 && occurredAt != null)
            minOf(occurredAt, committed) else committed
    }
}

/** Keep the v1 fingerprint encoding stable: persisted retry keys must survive upgrades. */
internal object WriteRules {
    fun id(): String = UUID.randomUUID().toString()
    fun fingerprint(vararg parts: Any?): String {
        fun encode(value: Any?): String = when (value) {
            null -> "N"
            is List<*> -> "L${value.size}[${value.joinToString("") { encode(it) }}]"
            else -> value.toString().let { "S${it.length}:$it" }
        }
        return MessageDigest.getInstance("SHA-256").digest(encode(parts.toList()).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
    suspend fun replay(dao: FoodDao, key: String, fingerprint: String): String? {
        require(key.isNotBlank()) { "Vorgangs-ID fehlt." }
        val existing = dao.operation(key) ?: return null
        require(existing.fingerprint == fingerprint) { "Vorgangs-ID wurde bereits mit anderen Angaben verwendet. Bitte Vorgang prüfen." }
        return existing.resultId
    }
    fun date(value: String) {
        require(runCatching { LocalDate.parse(value).toString() == value }.getOrDefault(false)) { "Datum im Format JJJJ-MM-TT angeben." }
    }
    fun actualDate(value: String, now: Long) {
        date(value)
        require(LocalDate.parse(value) <= Instant.ofEpochMilli(now).atZone(ZoneId.of("Europe/Berlin")).toLocalDate()) {
            "Ein tatsächliches Ereignis darf nicht in der Zukunft liegen. Dafür die Planung verwenden."
        }
    }
    suspend fun available(dao: FoodDao, batchId: String, amount: Long, date: String, foodUse: Boolean, at: Long): BatchEntity {
        Amounts.positive(amount)
        val batch = requireNotNull(dao.batch(batchId)) { "Charge nicht gefunden." }
        stockChange(dao, batchId, -amount, at)
        batchDate(dao, batch, date)
        if (foodUse) {
            require(dao.location(batch.locationId)?.confirmed == true) { "Lagerort nicht als vorhanden bestätigt." }
            require(batch.release == ReleaseStatus.RELEASED) { "Charge ist gesperrt oder ungeklärt." }
            require(batch.useBy == null || batch.useBy >= date) { "Verbrauchsdatum überschritten." }
        }
        return batch
    }
    /** Inserting a delta before existing entries shifts every subsequent balance. */
    suspend fun stockChange(dao: FoodDao, batchId: String, delta: Long, at: Long, expectedBefore: Long? = null) {
        val current = dao.balance(batchId)
        require(expectedBefore == null || current == expectedBefore) { "Bestand hat sich geändert. Aktuellen Bestand erneut prüfen." }
        val allowedBefore = maxOf(0L, -delta)..minOf(Amounts.MAX, Amounts.MAX - delta)
        require(current in allowedBefore) { "Unzulässiger Bestand. Es wurde nichts gebucht." }

        val changes = dao.laterStockChanges(batchId, at)
        if (changes.isEmpty()) return
        // Physical stock is the lower bound for debits. Its recorded balance is the upper bound for credits.
        val before = balanceAt(current, changes, at, physical = delta < 0, allowedBefore)
        if (expectedBefore != null) {
            val countedBefore = if (delta < 0) before else balanceAt(current, changes, at, physical = true, allowedBefore)
            require(countedBefore == expectedBefore) { "Gezählter Ausgangsbestand passt nicht zum Buchungszeitpunkt." }
        }
    }

    fun requireStockHistory(movements: List<StockBalanceMovement>) {
        // The archive holds at most one million rows, so summing bounded deltas fits in Long.
        val current = movements.sumOf {
            require(it.delta in -Amounts.MAX..Amounts.MAX) { "Bestandsbewegung außerhalb des zulässigen Mengenbereichs." }
            it.delta
        }
        val allowed = 0L..Amounts.MAX
        require(current in allowed) { "Chargenbestand außerhalb des zulässigen Mengenbereichs." }
        balanceAt(current, movements, null, physical = false, allowed)
        if (movements.any { it.effectiveAt(true) != it.effectiveAt(false) }) {
            balanceAt(current, movements, null, physical = true, allowed)
        }
    }

    /** A debit must fit now, at its physical instant and at every balance between them. */
    fun availableDebitAt(current: Long, movements: List<StockBalanceMovement>, at: Long): Long =
        balances(current, movements, at, physical = true).minOf { balance ->
            require(balance in 0L..Amounts.MAX) { "Unzulässiger Bestand im Buchungsverlauf." }
            balance
        }

    private fun balanceAt(current: Long, movements: List<StockBalanceMovement>, at: Long?, physical: Boolean, allowed: LongRange): Long =
        balances(current, movements, at, physical).onEach {
            require(it in allowed) { "Menge überschreitet die Bestandsgrenzen im Buchungsverlauf." }
        }.last()

    private fun balances(current: Long, movements: List<StockBalanceMovement>, at: Long?, physical: Boolean): Sequence<Long> = sequence {
        // Mutations at the same instant form one step regardless of their row IDs or archive order.
        val changes = java.util.TreeMap<Long, Long>(reverseOrder())
        for (movement in movements) {
            val time = movement.effectiveAt(physical)
            if (at == null || time > at) changes[time] = (changes[time] ?: 0L) + movement.delta
        }
        var balance = current
        yield(balance)
        for (change in changes.values) {
            balance -= change
            yield(balance)
        }
    }

    /**
     * A physical batch is usable only after its own creating operation and
     * concrete product version existed. A different operation's timestamp
     * cannot stand in for the batch's provenance.
     */
    suspend fun batchOriginAt(dao: FoodDao, batch: BatchEntity, recordedAt: Long) {
        val origin = requireNotNull(dao.operation(batch.originOperationId)) {
            "Herkunftsvorgang der Charge fehlt."
        }
        require(origin.kind in setOf("RECEIPT", "TRANSFER", "PRODUCTION") &&
            origin.resultId == batch.id) {
            "Herkunftsvorgang gehört nicht zu dieser Charge."
        }
        require(origin.recordedAt in 0L..recordedAt) {
            "Vorgang liegt vor der tatsächlichen Erfassung der Charge."
        }
        val version = requireNotNull(dao.version(batch.versionId)) {
            "Artikelversion der Charge fehlt."
        }
        require(version.recordedAt in 0L..recordedAt) {
            "Vorgang liegt vor der erfassten Artikelversion der Charge."
        }
    }

    suspend fun batchDate(dao: FoodDao, batch: BatchEntity, date: String) {
        require(dao.reversal(batch.originOperationId) == null) { "Die Herkunft dieser Charge wurde storniert. Einen neuen bestätigten Zugang erfassen." }
        require(batch.acquiredOn == null || batch.acquiredOn <= date) { "Ereignis liegt vor dem Zugang." }
        val latest = dao.latestMovementDate(batch.id)
        require(latest == null || latest <= date) { "Spätere Chargenbuchungen vorhanden. Rückdatierung würde die Chronik verfälschen; als heutige Korrektur erfassen." }
    }
}
