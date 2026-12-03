package de.ernaehrung.demo

import de.eg.recipe.JsonOutput
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import java.time.OffsetDateTime
import org.junit.Assert.*
import org.junit.Test

class NanoRecipeUiEvidenceTest {
    private val now = OffsetDateTime.parse("2026-03-04T15:40:00Z")
    private val id = "ai-11111111-2222-4333-8444-555555555555"
    private val prepared = RecipeAiExchange.prepare(NanoRecipeUiEvidence.input, id, now)
    private val template = JsonOutput.encode(prepared.responseTemplate)
    private val reply = template.replace("Eigener Rezeptvorschlag", "Reis mit Erbsen")
        .replace("Zutat ersetzen", "Reis und Erbsen").replace("Zubereitung beschreiben.", "Reis kochen und Erbsen dazugeben.")

    @Test fun exactRequestAndUnconfirmedImportedDraft() {
        val expected = NanoRecipeUiEvidence.prepared(prepared.prompt, now)
        val draft = NanoRecipeUiEvidence.inspect(expected, reply, now)
        assertEquals(2, draft.portions)
        assertEquals("Reis mit Erbsen", draft.title)
    }
    @Test fun extraContextOrOtherRequestCannotBeSent() {
        val additional = RecipeAiExchange.prepare(NanoRecipeUiEvidence.input.copy(
            products = listOf(RecipeAiExchange.Product("extra-product", "Zusatzprodukt", "g"))), id, now)
        assertThrows(IllegalArgumentException::class.java) { NanoRecipeUiEvidence.prepared(additional.prompt, now) }
    }
    @Test fun echoedTemplateAndStaleOrReplayedResponseCannotPass() {
        for (invalid in listOf(template, reply.replace(id, "ai-11111111-2222-4333-8444-666666666666"))) {
            assertThrows(IllegalArgumentException::class.java) { NanoRecipeUiEvidence.inspect(prepared, invalid, now) }
        }
        assertThrows(IllegalArgumentException::class.java) { NanoRecipeUiEvidence.prepared(prepared.prompt, now.plusDays(2)) }
    }
    @Test fun ingredientExclusionAndRequestRelevanceAreEnforced() {
        for (label in listOf("Reis, Erbsen und Erdnüsse", "Reis ohne weitere Zutaten")) {
            assertThrows(IllegalArgumentException::class.java) {
                NanoRecipeUiEvidence.inspect(prepared, reply.replace("Reis und Erbsen", label), now)
            }
        }
    }
}
