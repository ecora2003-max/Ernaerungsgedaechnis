package de.ernaehrung.demo

import de.eg.recipe.JsonOutput
import de.ernaehrung.demo.data.ai.*
import de.ernaehrung.demo.data.integration.*
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as Gate
import de.ernaehrung.demo.data.offers.*
import java.time.OffsetDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Synthetic protocol, not real Google inference or a Nano hardware proof. */
class DirectRecipeModelsTest {
    private val now = OffsetDateTime.parse("2026-11-08T12:00:00Z")
    private val prepared = RecipeAiExchange.prepare(RecipeAiExchange.Input("Ein neues Gericht mit Zitrone", 2,
        emptySet(), RecipeRequestPreferences(), emptyList(), Gate.Flags(false, false, false)), "synthetic-direct-request", now)
    private val id = "models/gemini-synthetic-test"
    private val key = "synthetic-not-a-real-api-key"
    private fun consent(requestId: String = prepared.requestId, inputBinding: String = prepared.inputBinding,
        configurationRevision: String = "revision", model: String = id, approved: Boolean = true) =
        GeminiCloudConsent(requestId, inputBinding, configurationRevision, model, approved)
    private fun cloudClient(http: OfferHttp, clock: () -> OffsetDateTime = { now }) = GeminiCloudClient(http, clock)
    private fun draft() = JsonOutput.encode(prepared.responseTemplate)
    private fun model() = mapOf("name" to id, "displayName" to "Synthetic Gemini", "supportedGenerationMethods" to listOf("generateContent"))
    private class Wire(val answer: String, val status: Int = 200) : OfferHttp {
        val requests = mutableListOf<OfferHttpRequest>()
        override suspend fun execute(request: OfferHttpRequest): OfferHttpReply {
            requests += request
            val body = if (request.method == "GET") JsonOutput.encode(mapOf("name" to "models/gemini-synthetic-test",
                "baseModelId" to "gemini-synthetic-test", "version" to "001",
                "supportedGenerationMethods" to listOf("generateContent"))) else answer
            return OfferHttpReply(if (request.method == "GET") 200 else status, emptyMap(), body)
        }
    }
    private fun envelope(text: String = draft(), finish: String = "STOP", extraPart: Map<String, Any?>? = null) =
        JsonOutput.encode(mapOf("modelVersion" to "gemini-synthetic-test-001", "candidates" to listOf(mapOf(
            "finishReason" to finish, "content" to mapOf("parts" to (extraPart?.let { listOf(it) }.orEmpty() +
                mapOf("text" to text, "thoughtSignature" to "synthetic-opaque-state")))))))
    @Test fun actualVersionFamilyIsRequiredAndPreviewPreferenceDoesNotSilentlyTurnNano3IntoNano4() {
        assertTrue(NanoModelIdentity.matches(DirectRecipeMode.NANO3, "gemini-nano-v3"))
        assertTrue(NanoModelIdentity.matches(DirectRecipeMode.NANO4_FAST, "models/gemini-nano-v4-fast"))
        assertFalse(NanoModelIdentity.matches(DirectRecipeMode.NANO3, "nano-4-fast-3b"))
        assertFalse(NanoModelIdentity.matches(DirectRecipeMode.NANO4_FAST, "nano-3"))
        assertFalse(NanoModelIdentity.matches(DirectRecipeMode.NANO4_FAST, "nano-4-full"))
        assertTrue(NanoModelIdentity.matches(DirectRecipeMode.NANO3, "nano-v3"))
        assertTrue(NanoModelIdentity.matches(DirectRecipeMode.NANO4_FAST, "nano-v4-fast"))
        for (unverified in listOf("nano-v4", "nano-v4-preview", "nano-v4-fastest",
                "nano-v4-preview-fast", "nano-v4-fast-full", "nano-v4-fast\n")) {
            assertFalse(NanoModelIdentity.matches(DirectRecipeMode.NANO4_FAST, unverified))
        }
        assertFalse(NanoModelIdentity.matches(DirectRecipeMode.NANO3, "nano-v3-prototype"))
        assertFalse(NanoModelIdentity.matches(DirectRecipeMode.NANO3, "unknown-3"))
    }
    @Test fun missingOrChangedDataCostKeyModelRequestConsentPerformsNoNetworkIo(): Unit = runBlocking {
        for (approval in listOf(consent(approved = false), consent(configurationRevision = "old"),
            consent(inputBinding = "old"), consent(requestId = "old"), consent(model = "models/gemini-other"))) {
            val wire = Wire(envelope()); val client = cloudClient(wire)
            assertTrue(runCatching { client.generate(key, prepared, prepared.inputBinding, "revision", id, approval) }.isFailure)
            assertEquals(0, wire.requests.size)
        }
    }
    @Test fun oneConsentCannotStartAnotherProviderCallAfterFailureOrCompletion(): Unit = runBlocking {
        for (status in listOf(200, 429)) {
            val wire = Wire(envelope(), status)
            val approval = consent()
            val first = runCatching { cloudClient(wire).generate(key, prepared, prepared.inputBinding, "revision", id, approval) }
            assertEquals(status == 200, first.isSuccess)
            val reused = runCatching { cloudClient(wire).generate(key, prepared, prepared.inputBinding, "revision", id, approval) }
            assertEquals("CLOUD_CONSENT_ALREADY_USED", (reused.exceptionOrNull() as? DirectModelFailure)?.code)
            assertEquals(listOf("GET", "POST"), wire.requests.map { it.method })
        }
    }
    @Test fun actualApiModelVersionMustMatchTheRequestedIdOrItsOfficialReleaseMetadata(): Unit = runBlocking {
        val wrong = Wire(envelope().replace("gemini-synthetic-test-001", "gemini-other-fast"))
        val result = runCatching { cloudClient(wrong).generate(key, prepared, prepared.inputBinding, "revision", id, consent()) }
        assertEquals("CLOUD_MODEL_VERSION_MISMATCH", (result.exceptionOrNull() as? DirectModelFailure)?.code)
        assertEquals(2, wrong.requests.size)
        val exactRelease = GeminiCloudModel("models/gemini-example-001", "Example", "gemini-example", "001")
        assertTrue(exactRelease.matchesReportedVersion("gemini-example-001"))
        assertFalse(exactRelease.matchesReportedVersion("gemini-example"))
        assertFalse(exactRelease.matchesReportedVersion("gemini-example-002"))
    }
    @Test fun officialModelListRequiresRealSupportedGeminiNamesAndDoesNotSendRecipeOrPutKeyInUrl(): Unit = runBlocking {
        val requests = mutableListOf<OfferHttpRequest>()
        val client = cloudClient(OfferHttp { request ->
            requests += request
            OfferHttpReply(200, emptyMap(), JsonOutput.encode(mapOf("models" to listOf(model(),
                model() + ("name" to "models/embedding-synthetic"), model() + ("supportedGenerationMethods" to listOf("countTokens"))))))
        })
        assertEquals(listOf(id), client.listModels(key).map { it.name })
        val sent = requests.single(); assertEquals("GET", sent.method); assertNull(sent.body)
        assertEquals("generativelanguage.googleapis.com", sent.uri.host); assertFalse(sent.uri.toString().contains(key))
        assertEquals(key, sent.headers["x-goog-api-key"]); assertFalse(sent.toString().contains(key))
    }
    @Test fun directActualTextPathPreservesPinnedDraftForIndependentInspectionAndDoesNotTrustThinkingOrNutrition(): Unit = runBlocking {
        val wire = Wire(envelope(extraPart = mapOf("thought" to true, "text" to "Synthetic reasoning never enters draft")))
        val reply = cloudClient(wire).generate(key, prepared, prepared.inputBinding, "revision", id, consent())
        assertEquals(draft(), reply.text); assertTrue(reply.verifiedModel.contains("synthetic-test-001"))
        val inspected = RecipeAiExchange.inspectResponse(prepared, prepared.inputBinding, reply.text, now)
        assertEquals(prepared.requestId, inspected.draftId)
        assertEquals(2, inspected.draft.portions)
        assertEquals(listOf("GET", "POST"), wire.requests.map { it.method })
        val post = OfferJson.read(requireNotNull(wire.requests.last().body).toString(Charsets.UTF_8))
        val contents = post["contents"] as List<*>; val parts = OfferJson.objectValue(contents.single())!!["parts"] as List<*>
        assertEquals(prepared.prompt, OfferJson.objectValue(parts.single())!!["text"])
        assertNull(post["tools"]); assertFalse(reply.toString().contains(prepared.prompt))
    }
    @Test fun incompleteOrToolContentCannotBecomeARecipeAndIsNeverAutomaticallyRepaired(): Unit = runBlocking {
        val replies = listOf(envelope(finish = "MAX_TOKENS"), envelope(extraPart = mapOf("functionCall" to mapOf("name" to "buy"))), "{\"candidates\":[]}")
        for (response in replies) {
            val wire = Wire(response)
            assertTrue(runCatching { cloudClient(wire).generate(key, prepared, prepared.inputBinding, "revision", id, consent()) }.isFailure)
            assertEquals(2, wire.requests.size)
        }
    }
    @Test fun quotaAndAccessFailuresNeverRetryOrFallbackOrExposeRawProviderText(): Unit = runBlocking {
        for (status in listOf(403, 429, 500)) {
            val wire = Wire("$key private synthetic provider error", status)
            val error = runCatching { cloudClient(wire).generate(key, prepared, prepared.inputBinding, "revision", id, consent()) }.exceptionOrNull()
            assertTrue(error is DirectModelFailure); assertFalse(error.toString().contains(key)); assertEquals(2, wire.requests.size)
        }
    }
    @Test fun modelOutputNeverChangesThePinnedPublicContractAndHostRejectsWrongVersionWithoutRepair(): Unit = runBlocking {
        val wrong = draft().replace("1.0.0-draft", "1.1-draft")
        val reply = cloudClient(Wire(envelope(wrong))).generate(key, prepared, prepared.inputBinding, "revision", id, consent())
        assertEquals(wrong, reply.text)
        assertTrue(runCatching { RecipeAiExchange.inspectResponse(prepared, prepared.inputBinding, reply.text, now) }.isFailure)
    }

    @Test fun cloudDistinguishesUnavailableModelInvalidKeyAndNetworkFailureWithoutSendingARecipe(): Unit = runBlocking {
        val details = """{"error":{"message":"$key","details":[
            {"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"API_KEY_INVALID"}]}}"""
        for ((status, text, expected) in listOf(Triple(400, details, "CLOUD_KEY_OR_ACCESS"),
            Triple(404, "missing model", "CLOUD_MODEL_NOT_AVAILABLE"))) {
            val requests = mutableListOf<OfferHttpRequest>()
            val client = cloudClient(OfferHttp { request ->
                requests += request
                OfferHttpReply(status, emptyMap(), text)
            })
            val failed = runCatching { client.generate(key, prepared, prepared.inputBinding, "revision", id, consent()) }
            val cause = failed.exceptionOrNull() as DirectModelFailure
            assertEquals(expected, cause.code)
            assertFalse(cause.toString().contains(key))
            assertNull(requests.single().body)
        }
        val offline = cloudClient(OfferHttp {
            throw OfferSourceFailure(OfferSourceFailureCode.NETWORK_UNAVAILABLE, OfferTransportDiagnostic.DNS)
        })
        val result = runCatching { offline.listModels(key) }
        assertEquals("CLOUD_NETWORK_UNAVAILABLE", (result.exceptionOrNull() as DirectModelFailure).code)
    }

    @Test fun staleRequestCannotSendEvenWhenTheCallerBypassesTheUiCheck(): Unit = runBlocking {
        val wire = Wire(envelope())
        val result = runCatching { cloudClient(wire) { now.plusDays(1).plusSeconds(1) }
            .generate(key, prepared, prepared.inputBinding, "revision", id, consent()) }
        assertEquals("CLOUD_REQUEST_STALE", (result.exceptionOrNull() as DirectModelFailure).code)
        assertTrue(wire.requests.isEmpty())
    }

    @Test fun contextExpiryDuringModelLookupPreventsTheDataBearingRequestAndConsumesConsent(): Unit = runBlocking {
        var clock = now.plusDays(1).minusSeconds(1)
        val requests = mutableListOf<OfferHttpRequest>()
        val transport = OfferHttp { request ->
            requests += request
            clock = now.plusDays(1).plusSeconds(1)
            OfferHttpReply(200, emptyMap(), JsonOutput.encode(model()))
        }
        val approval = consent()
        val client = cloudClient(transport) { clock }
        val result = runCatching { client.generate(key, prepared, prepared.inputBinding, "revision", id, approval) }
        assertEquals("CLOUD_REQUEST_STALE", (result.exceptionOrNull() as DirectModelFailure).code)
        assertEquals(listOf("GET"), requests.map { it.method })
        assertNull(requests.single().body)
        clock = now
        val retry = runCatching { client.generate(key, prepared, prepared.inputBinding, "revision", id, approval) }
        assertEquals("CLOUD_CONSENT_ALREADY_USED", (retry.exceptionOrNull() as DirectModelFailure).code)
        assertEquals(1, requests.size)
    }

}
