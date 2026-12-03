package de.ernaehrung.demo

import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftBoundedJson
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as Gate
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import java.time.OffsetDateTime
import java.util.UUID

/** Test-only oracle for the displayed request and the actual imported response. */
internal object NanoRecipeUiEvidence {
    const val WISH = "Ein kurzes Rezept aus Reis und Erbsen. Keine Erdnüsse. Unbekannte Nährwerte offenlassen."
    const val EXCLUSION = "ALLERGEN:peanut"
    val input = RecipeAiExchange.Input(WISH, 2, setOf(EXCLUSION), RecipeRequestPreferences(),
        emptyList(), Gate.Flags(false, false, false))

    fun prepared(prompt: String, now: OffsetDateTime): RecipeAiExchange.Prepared {
        val template = RecipeDraftBoundedJson.decode(prompt.substringAfter("ANTWORTVORLAGE:\n", ""))
        val meta = template["meta"] as Map<*, *>
        val nonce = meta["traceId"] as String
        require(nonce == "ai-" + UUID.fromString(nonce.removePrefix("ai-")))
        val issued = OffsetDateTime.parse(meta["createdAt"] as String)
        val expected = RecipeAiExchange.prepare(input, nonce, issued)
        require(expected.prompt == prompt) { "UNEXPECTED_REQUEST_CONTENT" }
        RecipeAiExchange.requireSendable(expected, expected.inputBinding, now)
        return expected
    }

    fun inspect(prepared: RecipeAiExchange.Prepared, raw: String, now: OffsetDateTime): Gate.Draft {
        val draft = RecipeAiExchange.inspectResponse(prepared, prepared.inputBinding, raw, now).draft
        val payload = RecipeDraftBoundedJson.decode(raw)["payload"] as Map<*, *>
        require(payload["nutrition"] == null) { "UNVERIFIED_NUTRITION" }
        require(draft.title != "Eigener Rezeptvorschlag" && !draft.steps.contains("Zubereitung beschreiben.") &&
            draft.lines.none { it.label == "Zutat ersetzen" }) { "UNCHANGED_TEMPLATE" }
        val labels = draft.lines.map { it.label.lowercase(java.util.Locale.ROOT) }
        require(labels.any { "reis" in it || "rice" in it } &&
            labels.any { "erbse" in it || Regex("\\bpeas?\\b").containsMatchIn(it) }) { "REQUESTED_INGREDIENTS_MISSING" }
        require(labels.none { "erdnus" in it || "erdnüs" in it || "peanut" in it }) { "EXPLICITLY_EXCLUDED_INGREDIENT" }
        require(draft.lines.all { it.state == Gate.State.UNKNOWN })
        val review = Gate.review(draft, Gate.Request(input.flags, input.portions, input.restrictions), emptyMap())
        require(review.input == null && review.status != Gate.Status.READY_FOR_EXPLICIT_SAVE &&
            review.gaps.containsAll(setOf("EXPLICIT_RECIPE_CONFIRMATION_REQUIRED",
                "UNRESOLVED_PRODUCT_VERSION", "UNKNOWN_PREPARATION_STATE"))) { "INDEPENDENT_REVIEW_REQUIRED" }
        return draft
    }
}
