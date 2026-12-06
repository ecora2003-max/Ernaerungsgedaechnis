package de.ernaehrung.demo.data.local

/**
 * No schema migration: retain the user's source note in the existing reason column.
 * A versioned header is generated exclusively by the typed price writer. The header
 * alone never counts as evidence: readers recheck PRICE_2's operation fingerprint
 * against the exact normalized observation, state and original note. Existing
 * PRICE_1 operations and old/imported unverified rows remain unreviewed.
 */
internal object PriceAccessEvidence {
    private const val PREFIX = "EG_PRICE_ACCESS_V1:"

    fun validate(input: PriceInput) {
        require(PREFIX !in input.reason) { "Die Preisbedingung über die Auswahl bestätigen, nicht als technischen Vermerk eingeben." }
        if (input.access == PriceAccess.UNCONDITIONAL) {
            require(input.source == Source.USER && input.priceConfirmed && input.basisConfirmed && input.wholePack &&
                input.amount != null && !input.merchant.isNullOrBlank() &&
                !input.basisDescription.isNullOrBlank() && input.totalCents != null &&
                input.validFrom != null && input.validUntil != null) {
                "Allgemeine Verfügbarkeit nur mit ausdrücklich geprüfter Packungsbasis, Preis, Händler und Gültigkeit bestätigen."
            }
        }
    }

    private fun note(value: String) = value.trim()
    private fun normalizedText(value: String?) = value?.trim()?.takeIf(String::isNotBlank)

    fun storedReason(input: PriceInput): String =
        if (input.access == PriceAccess.UNREVIEWED) note(input.reason)
        else "$PREFIX${input.access.name}\n${note(input.reason)}"

    /** Only reviewed observations use the new fingerprint protocol. */
    fun fingerprint(input: PriceInput, previousId: String?): String =
        WriteRules.fingerprint("PRICE_2", previousId, input.versionId, normalizedText(input.merchant), input.observedOn,
            input.amount, input.totalCents, input.wholePack, input.basisConfirmed, normalizedText(input.basisDescription),
            input.validFrom, input.validUntil, input.priceConfirmed, note(input.reason), input.source, input.access.name)

    fun hasHeader(reason: String?): Boolean = reason?.startsWith(PREFIX) == true

    fun review(price: PriceObservationEntity, operation: OperationEntity?): PriceAccess {
        val raw = price.reason ?: return PriceAccess.UNREVIEWED
        val separator = raw.indexOf('\n')
        if (!hasHeader(raw) || separator < 0 || price.currency != "EUR" ||
            price.wholePack == null || price.basisConfirmed == null ||
            price.quality !in setOf(Quality.CONFIRMED, Quality.UNKNOWN)) return PriceAccess.UNREVIEWED
        val access = PriceAccess.entries.firstOrNull {
            it != PriceAccess.UNREVIEWED && raw.substring(0, separator) == "$PREFIX${it.name}"
        } ?: return PriceAccess.UNREVIEWED
        val userNote = raw.substring(separator + 1)
        if (userNote.isBlank() || userNote != userNote.trim() || PREFIX in userNote ||
            operation == null || operation.id != price.operationId || operation.kind != "PRICE" ||
            operation.resultId != price.id || operation.recordedAt != price.recordedAt) return PriceAccess.UNREVIEWED
        val input = PriceInput(price.versionId, price.merchant, price.observedOn, price.amount, price.totalCents,
            price.wholePack, price.basisConfirmed, price.basisDescription, price.validFrom, price.validUntil,
            price.quality == Quality.CONFIRMED, userNote, price.source, access)
        // Enforce the writer's invariants also on restored evidence.
        if (runCatching { validate(input) }.isFailure || operation.fingerprint != fingerprint(input, price.supersedesId))
            return PriceAccess.UNREVIEWED
        return access
    }
}
