package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate

/**
 * Explicit UI gesture for a previously host-bound, read-only recipe preview.
 *
 * This component does not write FoodStore or attest the identity of a person.
 * Its callback must be wired to a separately revalidating, durable consent
 * checkpoint by the host. Never pass model-provided consent to that checkpoint.
 */
@Composable
internal fun RecipeDraftConsentReview(
    review: RecipeDraftHostGate.Review,
    sessionKey: String? = null,
    resetVersion: Int = 0,
    actionEnabled: Boolean = true,
    onConfirm: (approvalBasisDigest: String, sessionId: String?) -> Unit
) {
    val digest = review.approvalBasisDigest
    val input = review.input
    val ready = review.status == RecipeDraftHostGate.Status.READY_FOR_EXPLICIT_SAVE &&
        input != null && digest != null && Regex("[0-9a-f]{64}").matches(digest)
    // Any change to the host-issued approval basis invalidates the gesture.
    // A pending/recorded host action must invalidate an old checked gesture.
    var checked by remember(sessionKey, resetVersion, digest, input, ready, actionEnabled) { mutableStateOf(false) }
    var submitted by remember(sessionKey, resetVersion, digest, input, ready, actionEnabled) { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().testTag("recipe_draft_consent_review")) {
        Text("Rezeptentwurf prüfen · keine Herstellung oder Verzehrbuchung")
        if (!ready) {
            Text("Nicht freigegeben: aktuelle geprüfte Rezeptvorschau erforderlich.")
            (review.blockers + review.gaps).sorted().forEach { issue -> Text(when (issue) {
                "UNCONFIRMED_PIECE_SIZE" -> "Das gewogene Gewicht je Stück fehlt für die geprüfte Produktversion."
                "DIET_STATUS_UNKNOWN" -> "Ernährungsform noch unbekannt: jede gewählte Produktversion unabhängig prüfen."
                "CONFIRMED_DIET_CONFLICT", "REFERENCE_DIET_CONFLICT" -> "Mindestens eine Zutat ist für die bestätigte Ernährungsform ungeeignet."
                "FOREIGN_DIET_EVIDENCE" -> "Die Ernährungsform-Prüfung gehört nicht zu den aktuellen Vorgaben. Erneut prüfen."
                else -> issue
            }) }
            return@Column
        }
        val recipe = requireNotNull(input)
        Text(recipe.name)
        Text("Soll-Portionen: ${Amounts.format(recipe.yieldPortions)}")
        recipe.ingredients.forEach { ingredient ->
            Text("Artikelversion ${ingredient.versionId} · Menge in bestätigter Basiseinheit: ${ingredient.amount?.let(Amounts::format) ?: "unbekannt"}")
            ingredient.note?.takeIf(String::isNotBlank)?.let { Text("Mengenbasis · $it") }
        }
        Text(recipe.steps)
        review.referenceReport?.let { report ->
            val preferences = report.preferences
            Text("Eigene Rezeptvorgaben: ${preferences.mealType ?: "Mahlzeitenart offen"} · Zeitgrenze ${preferences.maxMinutes?.let { "$it Minuten" } ?: "offen"}")
            Text("Verfügbare Geräte: ${preferences.equipment?.sorted()?.joinToString()?.ifEmpty { "ausdrücklich keine" } ?: "unbekannt"}")
            Text("Rezeptbudget: ${preferences.budgetCents?.let(de.ernaehrung.demo.data.local.Money::format) ?: "unbekannt"}; Kosteneinhaltung nicht belegt.")
            if (preferences.freezePortions > 0) Text("Einfrieren: ${preferences.freezePortions} Portionen · geprüfte freie Kapazität ${preferences.freezerCapacityPortions ?: "unbekannt"}. Lagerbedingungen separat prüfen.")
            report.targets.forEach { target ->
                val label = de.ernaehrung.demo.data.integration.RecipeRequestPreferences.nutrientLabels[target["nutrient"]] ?: target["nutrient"]
                val state = when (target["status"]) { "IN_RANGE" -> "im eingegebenen Bereich"; "BELOW" -> "unter dem Bereich"; "ABOVE" -> "über dem Bereich"; else -> "Einhaltung unbekannt" }
                Text("$label je Portion: $state", Modifier.testTag("recipe_target_${target["nutrient"]}"))
            }
            if ("FREEZER_UNKNOWN" in report.findings) Text("Die freie Gefrierkapazität ist unbekannt.")
            if ("ALLERGEN_DATA_GAP" in report.findings) {
                Text("Die vollständige Allergenkennzeichnung ist nicht belegt. Geprüft sind nur die einzeln bestätigten Ausschlüsse; daraus folgt keine Allergenfreiheit.")
            }
            if ("TIME_UNKNOWN" in report.findings) Text("Die tatsächliche Zubereitungsdauer ist unbekannt.")
            if (report.contextNotes.isNotEmpty()) Text("Der berücksichtigte Vorrats-, Einkaufs- oder Angebotskontext enthält noch unbekannte Mengen oder fehlende Belege.")
        }
        Row {
            Checkbox(
                checked = checked,
                onCheckedChange = { if (actionEnabled && !submitted) checked = it },
                enabled = actionEnabled && !submitted,
                modifier = Modifier.testTag("recipe_draft_consent_checkbox")
            )
            Text("Diese konkrete Rezeptvorschau und die geprüften Zutaten ausdrücklich übernehmen.",
                Modifier.padding(top = 12.dp))
        }
        Button(
            onClick = {
                if (actionEnabled && checked && !submitted) {
                    submitted = true
                    // Bind the exact session rendered for this gesture, never a later UI state.
                    onConfirm(requireNotNull(digest), sessionKey)
                }
            },
            enabled = actionEnabled && checked && !submitted,
            modifier = Modifier.testTag("recipe_draft_consent_confirm")
        ) { Text("Rezeptentwurf bestätigen") }
    }
}
