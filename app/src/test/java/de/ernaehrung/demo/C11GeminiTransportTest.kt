package de.ernaehrung.demo

import de.eg.recipe.JsonOutput
import de.ernaehrung.demo.data.ai.GeminiCloudClient
import de.ernaehrung.demo.data.ai.GeminiCloudConsent
import de.ernaehrung.demo.data.ai.DirectModelFailure
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as Gate
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import de.ernaehrung.demo.data.offers.OfferHttp
import de.ernaehrung.demo.data.offers.OfferHttpRequest
import de.ernaehrung.demo.data.offers.OfferHttpReply
import de.ernaehrung.demo.data.offers.OfferJson
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.screens.c11ChatWish
import java.time.OffsetDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/**
 * Deterministic contract test, NOT live Gemini verification. The HTTP transport is
 * an injected test fake, a fixed dummy test value is not a real credential,
 * and no socket can be opened.
 */
class C11GeminiTransportTest {
    private val now = OffsetDateTime.parse("2026-03-08T12:15:30Z")
    private val model = "models/gemini-3.5-flash-lite"
    private val revision = "test-configuration"
    private val syntheticCredential = "TEST_ONLY_NOT_A_REAL_CREDENTIAL"
    private fun input(wish: String) = RecipeAiExchange.Input(
        wish, 2, emptySet(), RecipeRequestPreferences(maxMinutes = 25),
        emptyList(), Gate.Flags(false, false, false)
    )

    @Test fun explicitApprovalBindsEachTurnAndInspectsStructuredFixture() = runBlocking {
        val prepared = RecipeAiExchange.prepare(input("Kichererbsen kochen"), "test-turn-1", now)
        val template = prepared.responseTemplate
        val payload = (template["payload"] as Map<*, *>).entries
            .associate { it.key.toString() to it.value } + mapOf(
            "title" to "TESTFIXTUR · Kichererbsenpfanne",
            "ingredients" to listOf(mapOf(
                "label" to "Kichererbsen", "foodTypeId" to "ingredient-1",
                "quantity" to mapOf("amount" to 200, "unit" to "g", "basis" to "DRAINED", "confirmed" to false),
                "sourceStatus" to "UNKNOWN"
            )),
            "steps" to listOf("Kichererbsen abspülen und erhitzen."),
            "warnings" to listOf("Ungeprüfte synthetische Testantwort.")
        )
        val fixture = JsonOutput.encode(template + ("payload" to payload))
        val requests = mutableListOf<OfferHttpRequest>()
        val fakeTransport = OfferHttp { req ->
            requests += req
            assertEquals("generativelanguage.googleapis.com", req.uri.host)
            assertEquals(syntheticCredential, req.headers["x-goog-api-key"])
            if (req.method == "GET") {
                assertEquals("/v1beta/$model", req.uri.path)
                OfferHttpReply(200, emptyMap(), JsonOutput.encode(mapOf(
                    "name" to model, "displayName" to "Test fixture",
                    "supportedGenerationMethods" to listOf("generateContent")
                )))
            } else {
                assertEquals("POST", req.method)
                assertEquals("/v1beta/$model:generateContent", req.uri.path)
                val body = OfferJson.read(requireNotNull(req.body).toString(Charsets.UTF_8))
                val content = ((body["contents"] as List<*>).single() as Map<*, *>)
                val part = ((content["parts"] as List<*>).single() as Map<*, *>)
                assertEquals(prepared.prompt, part["text"])
                OfferHttpReply(200, emptyMap(), JsonOutput.encode(mapOf(
                    "modelVersion" to model.removePrefix("models/"),
                    "candidates" to listOf(mapOf(
                        "finishReason" to "STOP", "content" to mapOf(
                            "parts" to listOf(mapOf("text" to fixture))
                        )
                    ))
                )))
            }
        }
        val client = GeminiCloudClient(fakeTransport) { now }
        fun consent(approved: Boolean) = GeminiCloudConsent(
            prepared.requestId, prepared.inputBinding, revision, model, approved
        )
        val unapproved = runCatching { client.generate(syntheticCredential, prepared, prepared.inputBinding, revision, model, consent(false)) }
        assertEquals("CLOUD_CONSENT_CHANGED", (unapproved.exceptionOrNull() as DirectModelFailure).code)
        assertTrue(requests.isEmpty())

        val approved = consent(true)
        val reply = client.generate(syntheticCredential, prepared, prepared.inputBinding, revision, model, approved)
        assertEquals(listOf("GET", "POST"), requests.map { it.method })
        val imported = RecipeAiExchange.inspectResponse(prepared, prepared.inputBinding, reply.text, now)
        assertEquals("TESTFIXTUR · Kichererbsenpfanne", imported.draft.title)
        assertEquals(2, imported.draft.portions)
        assertEquals("Kichererbsen", imported.draft.lines.single().label)
        val repeated = runCatching { client.generate(syntheticCredential, prepared, prepared.inputBinding, revision, model, approved) }
        assertEquals("CLOUD_CONSENT_ALREADY_USED", (repeated.exceptionOrNull() as DirectModelFailure).code)
        assertEquals(2, requests.size)

        val followUpWish = c11ChatWish("Bitte noch mit Tomaten", C09MealContext("2026-03-08", 2_000L, null),
            imported, "Vorliebe: mediterran")
        assertTrue(followUpWish.contains("Bitte noch mit Tomaten"))
        assertTrue(followUpWish.contains(imported.draft.title))
        assertTrue(followUpWish.contains("Kichererbsen"))
        assertTrue(followUpWish.contains("mediterran"))
        assertTrue(followUpWish.contains("2026-03-08"))
        val followUp = RecipeAiExchange.prepare(input(followUpWish), "test-turn-2", now)
        val stale = runCatching { client.generate(syntheticCredential, followUp, followUp.inputBinding, revision, model, approved) }
        assertEquals("CLOUD_CONSENT_CHANGED", (stale.exceptionOrNull() as DirectModelFailure).code)
        assertEquals(2, requests.size)
        assertTrue(runCatching {
            RecipeAiExchange.inspectResponse(followUp, followUp.inputBinding, reply.text, now)
        }.isFailure)
    }
}
