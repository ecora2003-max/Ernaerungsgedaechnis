package de.ernaehrung.demo

import de.eg.recipe.JsonOutput
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import java.time.OffsetDateTime
import org.junit.Assert.*
import org.junit.Test

class NanoProbeDraftDiagnosticsTest {
    private val now = OffsetDateTime.parse("2026-12-03T19:00:00.123456Z")
    private val prepared = RecipeAiExchange.prepare(
        RecipeAiExchange.Input("Reis und Erbsen", 1, emptySet(), RecipeRequestPreferences(),
            emptyList(), RecipeDraftHostGate.Flags(false, false, false)),
        "synthetic-nano-probe-fixture", now)

    private fun response(payloadFields: Map<String, Any?> = emptyMap(), metaFields: Map<String, Any?> = emptyMap()): String {
        val template = prepared.responseTemplate
        val payload = template["payload"] as Map<*, *>
        val meta = template["meta"] as Map<*, *>
        val ingredient = mapOf("foodTypeId" to "ingredient-1", "label" to "Reis",
            "sourceStatus" to "UNKNOWN", "quantity" to mapOf("amount" to 75, "unit" to "g",
                "basis" to "NET", "confirmed" to false))
        return JsonOutput.encode(template + mapOf(
            "meta" to (meta + metaFields),
            "payload" to (payload + mapOf("title" to "Reis mit Erbsen", "ingredients" to listOf(ingredient),
                "steps" to listOf("Reis garen und Erbsen hinzufügen.")) + payloadFields)))
    }

    private fun expect(category: NanoProbeDraftFailure, raw: String, binding: String = prepared.inputBinding,
                       inspectedAt: OffsetDateTime = now) {
        val failure = assertThrows(NanoProbeDraftRejected::class.java) {
            NanoProbeDraftDiagnostics.inspect(prepared, binding, raw, inspectedAt)
        }
        assertEquals(category, failure.category)
        assertEquals("NANO_INVALID_PINNED_RECIPE_V1", failure.message)
        assertNull(failure.cause)
    }

    @Test fun exactInspectorStillAcceptsTheSameSyntheticDraft() {
        val raw = response()
        val accepted = NanoProbeDraftDiagnostics.inspect(prepared, prepared.inputBinding, raw, now)
        assertEquals(RecipeAiExchange.inspectResponse(prepared, prepared.inputBinding, raw, now), accepted)
    }

    @Test fun requestBindingAndAgeFailBeforeResponseParsing() {
        expect(NanoProbeDraftFailure.REQUEST_BINDING_OR_AGE, "not JSON", binding = "changed")
        expect(NanoProbeDraftFailure.REQUEST_BINDING_OR_AGE, response(), inspectedAt = now.plusDays(2))
    }

    @Test fun distinguishesBoundedJsonFromSchemaAndTraceRejections() {
        val raw = response()
        expect(NanoProbeDraftFailure.JSON_FORMAT_OR_LIMIT, "Begleittext\n$raw")
        expect(NanoProbeDraftFailure.JSON_FORMAT_OR_LIMIT, """{"meta":null,"meta":null}""")
        expect(NanoProbeDraftFailure.PINNED_V1_SCHEMA, raw.replace("1.0.0-draft", "1.1.0"))
        expect(NanoProbeDraftFailure.RESPONSE_TRACE, response(metaFields = mapOf("traceId" to "another-fixture")))
    }

    @Test fun distinguishesStrictIntegerTokenPolicyFromAChangedRequestEnvelope() {
        val raw = response()
        val decimal = raw.replace("\"amount\":75", "\"amount\":75.0")
        assertNotEquals(raw, decimal)
        expect(NanoProbeDraftFailure.HOST_IMPORT_POLICY, decimal)
        expect(NanoProbeDraftFailure.REQUEST_ENVELOPE, response(payloadFields = mapOf("portionCount" to 2)))
        expect(NanoProbeDraftFailure.REQUEST_ENVELOPE,
            response(metaFields = mapOf("createdAt" to now.withNano(0).toInstant().toString())))
    }
}
