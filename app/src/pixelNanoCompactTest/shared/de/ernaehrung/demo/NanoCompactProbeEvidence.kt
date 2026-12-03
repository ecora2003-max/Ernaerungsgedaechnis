package de.ernaehrung.demo

import de.ernaehrung.demo.data.ai.DirectModelStatus

internal enum class NanoProbeStage {
    PREFLIGHT, LAUNCH, READINESS, REQUEST, GENERATION, COMPACT_RESPONSE, V1_RESPONSE, CLEANUP
}

internal enum class NanoProbeReason {
    INVALID_ARGUMENTS, PACKAGE_IDENTITY, DEVICE_IDENTITY, LOCK_OR_OWNER, NETWORK_PRESENT, WINDOW_FOCUS,
    TIMEOUT, UNAVAILABLE, DOWNLOADABLE, DOWNLOADING, UNVERIFIED_MODEL, READINESS_ERROR,
    MODEL_NOT_READY, UNKNOWN_TOKEN_LIMIT, REQUEST_TOO_LARGE, REQUEST_STALE, INCOMPLETE_REPLY,
    REPLY_LIMIT, AMBIGUOUS_REPLY, MODEL_CHANGED, SDK_FAILURE, MODEL_FAILURE,
    JSON_FORMAT_OR_LIMIT, REQUEST_MISMATCH, CONTENT_SHAPE, V1_REJECTED, UNCHANGED_EXAMPLE, UNEXPECTED_FAILURE
}

internal data class NanoProbeFailure(val stage: NanoProbeStage, val reason: NanoProbeReason)

internal class NanoCompactProbeRejected(val failure: NanoProbeFailure) : AssertionError("NANO_COMPACT_PROBE_FAILED")

internal object NanoCompactProbeEvidence {
    fun readiness(status: DirectModelStatus): NanoProbeReason? = when (status) {
        DirectModelStatus.READY -> null
        DirectModelStatus.UNAVAILABLE -> NanoProbeReason.UNAVAILABLE
        DirectModelStatus.DOWNLOADABLE -> NanoProbeReason.DOWNLOADABLE
        DirectModelStatus.DOWNLOADING -> NanoProbeReason.DOWNLOADING
        DirectModelStatus.VERSION_MISMATCH -> NanoProbeReason.UNVERIFIED_MODEL
        DirectModelStatus.ERROR, DirectModelStatus.NOT_CHECKED -> NanoProbeReason.READINESS_ERROR
    }

    fun directFailure(stage: NanoProbeStage, code: String): NanoProbeFailure {
        val reason = when (code) {
            "MODEL_NOT_READY" -> NanoProbeReason.MODEL_NOT_READY
            "MODEL_VERSION_UNVERIFIED" -> NanoProbeReason.UNVERIFIED_MODEL
            "UNKNOWN_TOKEN_LIMIT" -> NanoProbeReason.UNKNOWN_TOKEN_LIMIT
            "REQUEST_TOO_LARGE" -> NanoProbeReason.REQUEST_TOO_LARGE
            "NANO_REQUEST_STALE" -> return NanoProbeFailure(NanoProbeStage.REQUEST, NanoProbeReason.REQUEST_STALE)
            "INCOMPLETE_REPLY" -> NanoProbeReason.INCOMPLETE_REPLY
            "REPLY_LIMIT" -> NanoProbeReason.REPLY_LIMIT
            "AMBIGUOUS_REPLY" -> NanoProbeReason.AMBIGUOUS_REPLY
            "MODEL_CHANGED" -> NanoProbeReason.MODEL_CHANGED
            "NANO_REPLY_JSON_FORMAT_OR_LIMIT" -> return compactFailure(NanoProbeReason.JSON_FORMAT_OR_LIMIT)
            "NANO_REPLY_REQUEST_MISMATCH" -> return compactFailure(NanoProbeReason.REQUEST_MISMATCH)
            "NANO_REPLY_CONTENT_SHAPE" -> return compactFailure(NanoProbeReason.CONTENT_SHAPE)
            "NANO_REPLY_V1_REJECTED" -> return compactFailure(NanoProbeReason.V1_REJECTED)
            else -> if (code == "SDK_UNAVAILABLE" || Regex("SDK_[0-9]{1,4}").matches(code))
                NanoProbeReason.SDK_FAILURE else NanoProbeReason.MODEL_FAILURE
        }
        return NanoProbeFailure(stage, reason)
    }

    private fun compactFailure(reason: NanoProbeReason) = NanoProbeFailure(NanoProbeStage.COMPACT_RESPONSE, reason)

    fun unchangedExample(title: String, ingredients: List<String>, steps: String): Boolean =
        title.trim() == "Rezepttitel ersetzen" ||
            ingredients.any { it.trim() == "Zutat ersetzen" } ||
            steps.lineSequence().any { it.trim() == "Zubereitung beschreiben." }
}
