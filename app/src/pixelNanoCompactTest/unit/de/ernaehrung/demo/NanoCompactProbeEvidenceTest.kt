package de.ernaehrung.demo

import de.ernaehrung.demo.data.ai.DirectModelStatus
import de.ernaehrung.demo.data.integration.NanoRecipeExchange
import de.ernaehrung.demo.NanoProbeReason as Reason
import de.ernaehrung.demo.NanoProbeStage as Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NanoCompactProbeEvidenceTest {
    @Test fun handlesEveryCompactProductRejectionBeforeV1Inspection() {
        val reasons = mapOf(
            NanoRecipeExchange.Reason.JSON_FORMAT_OR_LIMIT to Reason.JSON_FORMAT_OR_LIMIT,
            NanoRecipeExchange.Reason.REQUEST_MISMATCH to Reason.REQUEST_MISMATCH,
            NanoRecipeExchange.Reason.CONTENT_SHAPE to Reason.CONTENT_SHAPE,
            NanoRecipeExchange.Reason.V1_REJECTED to Reason.V1_REJECTED
        )
        assertEquals(NanoRecipeExchange.Reason.entries.toSet(), reasons.keys)
        reasons.forEach { (product, probe) ->
            assertEquals(NanoProbeFailure(Stage.COMPACT_RESPONSE, probe),
                NanoCompactProbeEvidence.directFailure(Stage.GENERATION, "NANO_REPLY_${product.name}"))
        }
    }

    @Test fun distinguishesStaleRequestsFromKnownGenerationFailures() {
        assertEquals(NanoProbeFailure(Stage.REQUEST, Reason.REQUEST_STALE),
            NanoCompactProbeEvidence.directFailure(Stage.GENERATION, "NANO_REQUEST_STALE"))
        mapOf("MODEL_NOT_READY" to Reason.MODEL_NOT_READY,
            "MODEL_VERSION_UNVERIFIED" to Reason.UNVERIFIED_MODEL,
            "UNKNOWN_TOKEN_LIMIT" to Reason.UNKNOWN_TOKEN_LIMIT, "REQUEST_TOO_LARGE" to Reason.REQUEST_TOO_LARGE,
            "INCOMPLETE_REPLY" to Reason.INCOMPLETE_REPLY, "REPLY_LIMIT" to Reason.REPLY_LIMIT,
            "AMBIGUOUS_REPLY" to Reason.AMBIGUOUS_REPLY, "MODEL_CHANGED" to Reason.MODEL_CHANGED).forEach { (code, reason) ->
            assertEquals(NanoProbeFailure(Stage.GENERATION, reason),
                NanoCompactProbeEvidence.directFailure(Stage.GENERATION, code))
        }
    }

    @Test fun keepsSdkIdentifiersAndArbitraryCodesOutOfInstrumentationEvidence() {
        for (code in listOf("SDK_48", "SDK_UNAVAILABLE")) {
            assertEquals(NanoProbeFailure(Stage.READINESS, Reason.SDK_FAILURE),
                NanoCompactProbeEvidence.directFailure(Stage.READINESS, code))
        }
        for (code in listOf("SDK_48: private", " NANO_REPLY_CONTENT_SHAPE", "SDK_12345",
            "NANO_REPLY_CONTENT_SHAPE\nprivate", "MODEL_REQUEST_FAILED")) {
            val failure = NanoCompactProbeEvidence.directFailure(Stage.GENERATION, code)
            assertEquals(NanoProbeFailure(Stage.GENERATION, Reason.MODEL_FAILURE), failure)
            val rejection = NanoCompactProbeRejected(failure)
            assertEquals("NANO_COMPACT_PROBE_FAILED", rejection.message)
            assertNull(rejection.cause)
        }
    }

    @Test fun onlyReadyAdvancesBeyondTheSdkReadinessStage() {
        assertNull(NanoCompactProbeEvidence.readiness(DirectModelStatus.READY))
        mapOf(DirectModelStatus.UNAVAILABLE to Reason.UNAVAILABLE, DirectModelStatus.DOWNLOADABLE to Reason.DOWNLOADABLE,
            DirectModelStatus.DOWNLOADING to Reason.DOWNLOADING, DirectModelStatus.VERSION_MISMATCH to Reason.UNVERIFIED_MODEL,
            DirectModelStatus.ERROR to Reason.READINESS_ERROR, DirectModelStatus.NOT_CHECKED to Reason.READINESS_ERROR)
            .forEach { (status, reason) -> assertEquals(reason, NanoCompactProbeEvidence.readiness(status)) }
    }

    @Test fun detectsAnUnchangedExampleInAnyProjectedRecipeField() {
        val ingredients = listOf("Reis", "Erbsen")
        val steps = "Reis kochen.\nErbsen hinzufügen."
        assertFalse(NanoCompactProbeEvidence.unchangedExample("Reis mit Erbsen", ingredients, steps))
        assertTrue(NanoCompactProbeEvidence.unchangedExample("Rezepttitel ersetzen", ingredients, steps))
        assertTrue(NanoCompactProbeEvidence.unchangedExample("Reis mit Erbsen", ingredients + "Zutat ersetzen", steps))
        assertTrue(NanoCompactProbeEvidence.unchangedExample("Reis mit Erbsen", ingredients,
            "$steps\nZubereitung beschreiben."))
    }
}
