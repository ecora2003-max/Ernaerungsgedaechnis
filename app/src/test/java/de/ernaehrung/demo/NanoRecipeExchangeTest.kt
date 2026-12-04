package de.ernaehrung.demo

import de.ernaehrung.demo.data.integration.NanoRecipeExchange
import de.ernaehrung.demo.data.integration.NanoRecipeExchange.Reason
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftBoundedJson
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as Gate
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import java.time.OffsetDateTime
import org.junit.Assert.*
import org.junit.Test

class NanoRecipeExchangeTest {
    private val now = OffsetDateTime.parse("2026-12-03T19:00:00Z")
    private val prepared = RecipeAiExchange.prepare(
        RecipeAiExchange.Input("Eine Linsenpfanne", 2, emptySet(), RecipeRequestPreferences(),
            emptyList(), Gate.Flags(false, false, false)),
        "ai-local-synthetic", now
    )
    private val valid = """
        {"requestId":"ai-local-synthetic","title":"Linsenpfanne","ingredients":[
        {"label":"Linsen","amount":75,"unit":"g","basis":"NET"},
        {"label":"Brühe","amount":null,"unit":"ml","basis":"UNKNOWN"}],
        "steps":["Linsen garen."],"warnings":["Allergene prüfen."]}
    """.trimIndent()

    private fun reject(raw: String, reason: Reason, time: OffsetDateTime = now) {
        val failure = assertThrows(NanoRecipeExchange.Rejected::class.java) {
            NanoRecipeExchange.response(prepared, raw, time)
        }
        assertEquals(reason, failure.reason)
        assertEquals(reason.name, failure.message)
    }

    @Test fun directFastTemplateContainsOnlyRecipeContentAndCannotBePastedAsAnExternalReply() {
        val fast = prepared.nano4FastPrompt
        assertTrue(fast.contains("EG_RECIPE_NANO4_FAST_CONTENT_V1"))
        assertFalse(fast.contains(prepared.requestId))
        val content = fast.substringAfter("ANTWORTVORLAGE:\n")
        assertEquals(setOf("title", "ingredients", "steps", "warnings"), RecipeDraftBoundedJson.decode(content).keys)
        assertThrows(IllegalArgumentException::class.java) {
            RecipeAiExchange.inspectResponse(prepared, prepared.inputBinding, content, now)
        }
        reject(content, Reason.CONTENT_SHAPE)
        assertTrue(prepared.nanoPrompt.contains(prepared.requestId))
        assertTrue(prepared.prompt.contains(prepared.requestId))
    }

    @Test fun compactReplyProjectsOnlyContentIntoTheCurrentPinnedDraft() {
        val template = RecipeDraftBoundedJson.decode(prepared.nanoPrompt.substringAfter("ANTWORTVORLAGE:\n"))
        val placeholder = (template["ingredients"] as List<*>).single() as Map<*, *>
        assertTrue(placeholder.containsKey("amount"))
        assertNull(placeholder["amount"])
        assertEquals("UNKNOWN", placeholder["basis"])
        val rawV1 = NanoRecipeExchange.response(prepared, valid, now)
        val v1 = RecipeDraftBoundedJson.decode(rawV1)
        val meta = v1["meta"] as Map<*, *>
        val payload = v1["payload"] as Map<*, *>
        assertEquals(prepared.responseTemplate.keys, v1.keys)
        assertEquals(prepared.responseTemplate["contractVersion"], v1["contractVersion"])
        assertEquals(prepared.responseTemplate["messageType"], v1["messageType"])
        assertEquals((prepared.responseTemplate["meta"] as Map<*, *>) + ("producer" to "Lokales Gemini Nano"), meta)
        val fixedFields = setOf("draftId", "portionCount", "flags", "status", "nutrition")
        assertEquals((prepared.responseTemplate["payload"] as Map<*, *>).filterKeys { it in fixedFields },
            payload.filterKeys { it in fixedFields })
        assertEquals(listOf("Allergene prüfen."), payload["warnings"])
        val rows = (payload["ingredients"] as List<*>).map { it as Map<*, *> }
        assertTrue(rows.all { it["sourceStatus"] == "UNKNOWN" && (it["quantity"] as Map<*, *>)["confirmed"] == false })
        val inspected = RecipeAiExchange.inspectResponse(prepared, prepared.inputBinding, rawV1, now)
        assertEquals("Linsenpfanne", inspected.draft.title)
        assertEquals("Linsen garen.", inspected.draft.steps)
        assertEquals(listOf("ingredient-1", "ingredient-2"), inspected.draft.lines.map { it.foodTypeId })
        assertEquals(listOf(75L, null), inspected.draft.lines.map { it.amount })
        assertTrue(inspected.draft.lines.all { it.state == Gate.State.UNKNOWN })
        val emptyWarnings = valid.replace("[\"Allergene prüfen.\"]", "[]")
        NanoRecipeExchange.response(prepared, emptyWarnings, now)
    }

    @Test fun rejectsMalformedNonObjectDuplicateAndOversizedJsonWithoutRepair() {
        listOf("[]", "```json\n$valid\n```", "$valid {}", valid.dropLast(1),
            valid.replace("\"amount\":75", "\"amount\":75,\"amount\":75"),
            valid.replace("\"requestId\":", "\"requestId\":\"ai-local-synthetic\",\"requestId\":"),
            " ".repeat(32_769) + valid).forEach { reject(it, Reason.JSON_FORMAT_OR_LIMIT) }
        reject(valid.replace("\"Linsen\"", "\"\\u+041\""), Reason.JSON_FORMAT_OR_LIMIT)
        val escapedLiteral = NanoRecipeExchange.response(
            prepared, valid.replace("\"Linsen\"", "\"\\\\u+041\""), now
        )
        val inspected = RecipeAiExchange.inspectResponse(prepared, prepared.inputBinding, escapedLiteral, now)
        assertEquals("\\u+041", inspected.draft.lines.first().label)
    }

    @Test fun rejectsStaleOrUnboundRepliesAndUnexpectedKeysAtAnyDepth() {
        reject(valid.replace("ai-local-synthetic", "ai-previous-request"), Reason.REQUEST_MISMATCH)
        reject(valid, Reason.V1_REJECTED, now.plusDays(2))
        listOf(valid.replace("\"requestId\":\"ai-local-synthetic\",", ""),
            valid.replace(",\"warnings\":[\"Allergene prüfen.\"]", ""),
            valid.replace("\"title\":", "\"flags\":{},\"title\":"),
            valid.replace("\"label\":\"Linsen\"", "\"label\":\"Linsen\",\"productRef\":\"other-id\""),
            valid.replace("\"steps\":[\"Linsen garen.\"]", "\"steps\":true"))
            .forEach { reject(it, Reason.CONTENT_SHAPE) }
    }

    @Test fun refusesLossyQuantityConversionAndChecksTheFullPinnedV1Rules() {
        listOf("75.0", "7e1", "\"75\"", "0", "-1", "9223372036854775808").forEach { invalid ->
            reject(valid.replace("\"amount\":75", "\"amount\":$invalid"), Reason.CONTENT_SHAPE)
        }
        reject(valid.replace("\"basis\":\"NET\"", "\"basis\":\"PIECE\""), Reason.V1_REJECTED)
        reject(valid.replace("\"steps\":[\"Linsen garen.\"]", "\"steps\":[]"), Reason.V1_REJECTED)
    }
}
