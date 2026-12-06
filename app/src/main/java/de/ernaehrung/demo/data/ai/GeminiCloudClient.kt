package de.ernaehrung.demo.data.ai

import de.eg.recipe.JsonOutput
import de.ernaehrung.demo.data.offers.*
import java.net.URI
import java.time.OffsetDateTime
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicBoolean

internal data class GeminiCloudModel(val name: String, val title: String,
    val baseModelId: String?, val version: String?) {
    fun matchesReportedVersion(reported: String): Boolean {
        val requested = name.removePrefix("models/")
        val actual = reported.removePrefix("models/")
        val release = if (baseModelId != null && version != null) "$baseModelId-$version" else null
        return actual == requested || actual == release || (requested != release && actual == baseModelId)
    }
}
internal class GeminiCloudConsent(val requestId: String, val inputBinding: String, val configurationRevision: String,
    val model: String, val approved: Boolean) {
    private val used = AtomicBoolean()
    fun consume(): Boolean = approved && used.compareAndSet(false, true)
}

/** Optional BYOK, explicit per-request data/cost approval, one bounded request.
 * No key in URL, model guess, tools, automatic retry, cloud fallback or booking.
 * Models come from the actual official API and are rechecked before inference. */
internal class GeminiCloudClient(private val http: OfferHttp = HttpsOfferHttp(),
    private val now: () -> OffsetDateTime = { OffsetDateTime.now() }) {
    companion object {
        private const val ROOT = "https://generativelanguage.googleapis.com/v1beta/"
        fun validModelName(name: String) = name.matches(Regex("models/gemini-[A-Za-z0-9._-]{1,150}"))
    }
    private suspend fun get(path: String, key: String): Map<String, Any?> {
        val reply = execute(OfferHttpRequest(URI(ROOT + path), headers = mapOf("x-goog-api-key" to key)),
            modelRequest = validModelName(path))
        return OfferJson.read(reply.text)
    }

    private suspend fun execute(request: OfferHttpRequest, modelRequest: Boolean): OfferHttpReply {
        val reply = try {
            http.execute(request)
        } catch (failure: OfferSourceFailure) {
            throw DirectModelFailure(when {
                failure.transportDiagnostic == OfferTransportDiagnostic.TIMEOUT -> "MODEL_TIMEOUT"
                failure.code == OfferSourceFailureCode.NETWORK_UNAVAILABLE -> "CLOUD_NETWORK_UNAVAILABLE"
                else -> "CLOUD_UNAVAILABLE"
            })
        }
        if (reply.status in 200..299) return reply
        throw DirectModelFailure(when (reply.status) {
            401, 403 -> "CLOUD_KEY_OR_ACCESS"
            402 -> "CLOUD_BILLING"
            404 -> if (modelRequest) "CLOUD_MODEL_NOT_AVAILABLE" else "CLOUD_UNAVAILABLE"
            429 -> "CLOUD_QUOTA"
            400 -> if (invalidApiKey(reply.text)) "CLOUD_KEY_OR_ACCESS" else "CLOUD_REQUEST_REJECTED"
            else -> "CLOUD_UNAVAILABLE"
        })
    }

    private fun invalidApiKey(text: String): Boolean {
        val error = runCatching { OfferJson.objectValue(OfferJson.read(text)["error"]) }.getOrNull()
        val details = error?.get("details") as? List<*> ?: return false
        return details.mapNotNull(OfferJson::objectValue).any {
            it["@type"] == "type.googleapis.com/google.rpc.ErrorInfo" && it["reason"] == "API_KEY_INVALID"
        }
    }
    private fun model(value: Any?): GeminiCloudModel? {
        val row = OfferJson.objectValue(value) ?: return null
        val name = OfferJson.text(row["name"]) ?: return null
        if (!validModelName(name) || (row["supportedGenerationMethods"] as? List<*>)?.contains("generateContent") != true) return null
        val base = OfferJson.text(row["baseModelId"])?.removePrefix("models/")
            ?.takeIf { validModelName("models/$it") }
        val version = OfferJson.text(row["version"])?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,120}")) }
        return GeminiCloudModel(name, OfferJson.text(row["displayName"]) ?: name, base, version)
    }
    suspend fun listModels(key: String): List<GeminiCloudModel> {
        require(key.isNotBlank())
        var page: String? = null; val result = mutableListOf<GeminiCloudModel>()
        repeat(4) {
            val suffix = page?.let { "&pageToken=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
            val root = get("models?pageSize=100$suffix", key)
            val rows = root["models"] as? List<*> ?: throw DirectModelFailure("CLOUD_MODEL_SCHEMA")
            require(rows.size <= 100)
            result += rows.mapNotNull(::model)
            page = OfferJson.text(root["nextPageToken"])
            if (page == null) {
                if (result.map { it.name }.distinct().size != result.size) throw DirectModelFailure("CLOUD_MODEL_SCHEMA")
                return result
            }
        }
        throw DirectModelFailure("CLOUD_MODEL_LIST_LIMIT")
    }
    /** Exact named metadata lookup; the C11 caller never needs a list of alternative models. */
    suspend fun checkModel(key: String, modelName: String): GeminiCloudModel {
        require(key.isNotBlank())
        if (!validModelName(modelName)) throw DirectModelFailure("CLOUD_MODEL_INVALID")
        return model(get(modelName, key))?.takeIf { it.name == modelName }
            ?: throw DirectModelFailure("CLOUD_MODEL_NOT_AVAILABLE")
    }
    private fun requireFresh(prepared: RecipeAiExchange.Prepared, currentBinding: String) {
        try {
            RecipeAiExchange.requireSendable(prepared, currentBinding, now())
        } catch (_: IllegalArgumentException) {
            throw DirectModelFailure("CLOUD_REQUEST_STALE")
        }
    }

    suspend fun generate(key: String, prepared: RecipeAiExchange.Prepared,
        currentBinding: String, revision: String, modelName: String, consent: GeminiCloudConsent): DirectModelReply {
        if (!consent.approved || consent.requestId != prepared.requestId || consent.inputBinding != prepared.inputBinding ||
            currentBinding != prepared.inputBinding || consent.configurationRevision != revision || consent.model != modelName)
            throw DirectModelFailure("CLOUD_CONSENT_CHANGED") // before ANY network IO
        if (!validModelName(modelName)) throw DirectModelFailure("CLOUD_MODEL_INVALID")
        requireFresh(prepared, currentBinding)
        if (!consent.consume()) throw DirectModelFailure("CLOUD_CONSENT_ALREADY_USED")
        val selected = checkModel(key, modelName)
        // Model discovery can suspend long enough for a context to expire.
        // Re-check at the final data-bearing boundary, not only in the UI.
        currentCoroutineContext().ensureActive()
        requireFresh(prepared, currentBinding)
        val payload = mapOf("contents" to listOf(mapOf("role" to "user", "parts" to listOf(mapOf("text" to prepared.prompt)))),
            "generationConfig" to mapOf("candidateCount" to 1, "maxOutputTokens" to 2048, "responseMimeType" to "application/json"))
        val reply = execute(OfferHttpRequest(URI(ROOT + modelName + ":generateContent"), "POST",
            JsonOutput.encode(payload).toByteArray(), mapOf("Content-Type" to "application/json", "x-goog-api-key" to key)),
            modelRequest = true)
        val response = OfferJson.read(reply.text)
        val version = OfferJson.text(response["modelVersion"])
        if (response["modelVersion"] != null &&
            (version == null || version.length > 160 || !selected.matchesReportedVersion(version)))
            throw DirectModelFailure("CLOUD_MODEL_VERSION_MISMATCH")
        val candidate = (response["candidates"] as? List<*>)?.singleOrNull()?.let(OfferJson::objectValue)
            ?: throw DirectModelFailure("CLOUD_EMPTY_OR_AMBIGUOUS")
        if (candidate["finishReason"] != "STOP") throw DirectModelFailure("INCOMPLETE_REPLY")
        val parts = OfferJson.objectValue(candidate["content"])?.get("parts") as? List<*> ?: throw DirectModelFailure("CLOUD_REPLY_SCHEMA")
        if (parts.isEmpty() || parts.size > 32) throw DirectModelFailure("CLOUD_REPLY_SCHEMA")
        val text = parts.joinToString("") { part ->
            val value = OfferJson.objectValue(part) ?: throw DirectModelFailure("CLOUD_REPLY_SCHEMA")
            if (value.keys.any { it !in setOf("text", "thought", "thoughtSignature", "partMetadata") }) throw DirectModelFailure("CLOUD_NON_TEXT_REPLY")
            if (value["thought"] != null && value["thought"] !is Boolean) throw DirectModelFailure("CLOUD_REPLY_SCHEMA")
            if (value["thought"] == true) return@joinToString "" // only the final answer enters the draft
            if (value["thoughtSignature"] != null && value["thoughtSignature"] !is String) throw DirectModelFailure("CLOUD_REPLY_SCHEMA")
            if (value["partMetadata"] != null && OfferJson.objectValue(value["partMetadata"]) == null) throw DirectModelFailure("CLOUD_REPLY_SCHEMA")
            value["text"] as? String ?: throw DirectModelFailure("CLOUD_NON_TEXT_REPLY")
        }
        if (text.isBlank() || text.length > 262144) throw DirectModelFailure("REPLY_LIMIT")
        return DirectModelReply(text, "$modelName · API-Version ${version ?: "nicht gemeldet"}")
    }
    /** Free conversation; the optional machine-readable recipe is not the response format. */
    suspend fun chat(key: String, modelName: String, context: String, messages: List<C13Message>): String {
        require(modelName == "models/gemini-3.5-flash-lite" && messages.isNotEmpty())
        val selected = checkModel(key, modelName)
        val payload = mapOf(
            "systemInstruction" to mapOf("parts" to listOf(mapOf("text" to C13_SYSTEM + "\nLokaler Kontext:\n" + context))),
            "contents" to messages.takeLast(30).map { message ->
                mapOf("role" to if (message.user) "user" else "model", "parts" to listOf(mapOf("text" to message.raw)))
            },
            "generationConfig" to mapOf("candidateCount" to 1, "maxOutputTokens" to 4096))
        val response = OfferJson.read(execute(OfferHttpRequest(URI(ROOT + modelName + ":generateContent"), "POST",
            JsonOutput.encode(payload).toByteArray(), mapOf("Content-Type" to "application/json", "x-goog-api-key" to key)),
            modelRequest = true).text)
        val version = OfferJson.text(response["modelVersion"])
        if (version != null && !selected.matchesReportedVersion(version)) throw DirectModelFailure("CLOUD_MODEL_VERSION_MISMATCH")
        val candidate = (response["candidates"] as? List<*>)?.firstOrNull()?.let(OfferJson::objectValue)
            ?: throw DirectModelFailure("CLOUD_EMPTY_OR_AMBIGUOUS")
        val parts = OfferJson.objectValue(candidate["content"])?.get("parts") as? List<*>
            ?: throw DirectModelFailure("CLOUD_REPLY_SCHEMA")
        val answer = parts.mapNotNull { part ->
            OfferJson.objectValue(part)?.takeUnless { it["thought"] == true }?.get("text") as? String
        }.joinToString("")
        if (answer.isBlank() || answer.length > 100000) throw DirectModelFailure("REPLY_LIMIT")
        return answer
    }

}
