package de.ernaehrung.demo

import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftBoundedJson
import de.ernaehrung.demo.data.integration.RecipeDraftContractV1
import de.ernaehrung.demo.data.integration.RecipeDraftV1Import
import java.time.OffsetDateTime

internal enum class NanoProbeDraftFailure {
    REQUEST_BINDING_OR_AGE,
    JSON_FORMAT_OR_LIMIT,
    PINNED_V1_SCHEMA,
    RESPONSE_TRACE,
    HOST_IMPORT_POLICY,
    REQUEST_ENVELOPE
}

internal class NanoProbeDraftRejected(val category: NanoProbeDraftFailure) :
    AssertionError("NANO_INVALID_PINNED_RECIPE_V1")

/** The original inspector alone can accept a draft. After rejection the probe
 * replays bounded validation stages to report a fixed category, never input,
 * output, parser exceptions, identities, or timestamps. */
internal object NanoProbeDraftDiagnostics {
    fun inspect(prepared: RecipeAiExchange.Prepared, binding: String, json: String,
                now: OffsetDateTime): RecipeDraftV1Import.Imported =
        try {
            RecipeAiExchange.inspectResponse(prepared, binding, json, now)
        } catch (_: IllegalArgumentException) {
            throw NanoProbeDraftRejected(category(prepared, binding, json, now))
        }

    private fun category(prepared: RecipeAiExchange.Prepared, binding: String, json: String,
                         now: OffsetDateTime): NanoProbeDraftFailure {
        try {
            RecipeAiExchange.requireSendable(prepared, binding, now)
        } catch (_: IllegalArgumentException) {
            return NanoProbeDraftFailure.REQUEST_BINDING_OR_AGE
        }
        val message = try {
            RecipeDraftBoundedJson.decode(json)
        } catch (_: IllegalArgumentException) {
            return NanoProbeDraftFailure.JSON_FORMAT_OR_LIMIT
        }
        try {
            RecipeDraftContractV1.requireValid(message)
        } catch (_: IllegalArgumentException) {
            return NanoProbeDraftFailure.PINNED_V1_SCHEMA
        }
        if ((message["meta"] as? Map<*, *>)?.get("traceId") != prepared.requestId)
            return NanoProbeDraftFailure.RESPONSE_TRACE
        try {
            RecipeDraftV1Import.readResponse(json, prepared.requestId, now)
        } catch (_: IllegalArgumentException) {
            return NanoProbeDraftFailure.HOST_IMPORT_POLICY
        }
        // The rejected inspector reaches only the request-envelope equality
        // check after the same import succeeds.
        return NanoProbeDraftFailure.REQUEST_ENVELOPE
    }
}
