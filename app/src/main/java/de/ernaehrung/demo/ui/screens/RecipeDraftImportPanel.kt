package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.design.WorkspaceButton as Button
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withStarted
import de.ernaehrung.demo.data.integration.RecipeOfflineDraftGenerator
import de.ernaehrung.demo.data.integration.RecipeOfflineContextRanking
import de.ernaehrung.demo.data.integration.RecipeOfflineAllergenEvidence
import de.ernaehrung.demo.data.integration.RecipeDraftManualReview
import de.ernaehrung.demo.data.integration.RecipeDraftV1Import
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as Gate
import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.BaseUnit
import de.ernaehrung.demo.data.local.ProductVersionEntity
import de.ernaehrung.demo.data.local.RecipeDraftEvidenceForm
import de.ernaehrung.demo.data.local.RecipeDraftEncryptedEvidenceCheckpoint
import de.ernaehrung.demo.data.local.PrivateRecipeDraftEncryptedEvidenceCheckpoint
import de.ernaehrung.demo.data.local.recipeDraftEvidenceDigest
import de.ernaehrung.demo.data.local.RecipeDraftEncryptedImportCheckpoint
import de.ernaehrung.demo.data.local.PrivateRecipeDraftEncryptedImportCheckpoint
import de.ernaehrung.demo.data.local.Quality
import de.ernaehrung.demo.data.local.Source
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.recipes.c09RecipeYield
import de.ernaehrung.demo.ui.c09.recipes.RecipeOptionalTools
import de.ernaehrung.demo.ui.c09.design.C12FinderDialog
import de.ernaehrung.demo.ui.RecipeDraftContextUiState
import de.ernaehrung.demo.ui.Fold
import de.ernaehrung.demo.ui.Picker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private sealed class CheckpointRestore(val revision: Long) {
    class Json(revision: Long) : CheckpointRestore(revision)
    class Evidence(revision: Long, val catalog: List<ProductVersionEntity>) : CheckpointRestore(revision)
}

@Composable
private fun DraftWarnings(warnings: List<String>) {
    if (warnings.isEmpty()) return
    var index by remember(warnings) { mutableStateOf(0) }
    // Show one scrollable, read-only message at a time, including long v1 warnings.
    key(warnings, index) {
        OutlinedTextField(value = warnings[index], onValueChange = {}, readOnly = true,
            label = { Text("Ungeprüfter Hinweis aus dem Entwurf") },
            modifier = Modifier.fillMaxWidth().testTag("recipe_draft_warning"), maxLines = 4)
    }
    if (warnings.size > 1) {
        Text("Hinweis ${index + 1} von ${warnings.size}")
        Row {
            TextButton(onClick = { index = (index - 1).coerceAtLeast(0) }, enabled = index > 0,
                modifier = Modifier.weight(1f)) { Text("Vorheriger Hinweis") }
            TextButton(onClick = { index = (index + 1).coerceAtMost(warnings.lastIndex) },
                enabled = index < warnings.lastIndex, modifier = Modifier.weight(1f)) { Text("Nächster Hinweis") }
        }
    }
}

/**
 * Manual UI acquisition of independent catalog/mapping/state/basis/allergen facts.
 * JSON remains untrusted and in memory. No model flag can create consent or a booking.
 * The final consent is a separate gesture in RecipeDraftConsentReview.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RecipeDraftImportPanel(
    catalog: List<ProductVersionEntity>,
    editingEnabled: Boolean = true,
    personalRestrictions: Set<String> = emptySet(),
    personalRestrictionsBinding: String? = null,
    personalRestrictionsReady: Boolean = true,
    recordedDigest: String? = null,
    contextState: RecipeDraftContextUiState = RecipeDraftContextUiState(),
    onRequestContext: (Gate.Flags) -> Unit = {},
    onClearContext: () -> Unit = {},
    checkpointStore: RecipeDraftEncryptedImportCheckpoint? = null,
    evidenceCheckpointStore: RecipeDraftEncryptedEvidenceCheckpoint? = null,
    mealContext: C09MealContext? = null,
    chatSession: C11RecipeChatSession? = null,
    canPlanChat: Boolean = false,
    onChatAction: (C11RecipeChatAction) -> Unit = {},
    onInvalidate: () -> Unit,
    onDiscardPending: () -> Unit,
    onReview: (String, Gate.Request,
        Map<String, de.ernaehrung.demo.data.integration.RecipeCatalogEvidence.ConfirmedLine>,
        Map<String, Gate.State>) -> Unit
) {
    val context = LocalContext.current
    val checkpoint = checkpointStore ?: remember(context) {
        PrivateRecipeDraftEncryptedImportCheckpoint(context)
    }
    val evidenceCheckpoint = evidenceCheckpointStore ?: remember(context) {
        PrivateRecipeDraftEncryptedEvidenceCheckpoint(context)
    }
    // Durable consent supersedes both unconfirmed local checkpoints.
    LaunchedEffect(recordedDigest) {
        if (recordedDigest != null) {
            checkpoint.discard()
            evidenceCheckpoint.discard()
        }
    }
    var json by remember { mutableStateOf("") }
    var offlinePortions by remember { mutableStateOf(if (mealContext == null) "2" else c09RecipeYield(mealContext.portions)) }
    var offlineRestrictionsText by remember { mutableStateOf("") }
    var offlineAllergenVersions by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var offlineAllergenAbsent by remember { mutableStateOf<Set<Pair<String, String>>>(emptySet()) }
    var offlineVariant by remember { mutableStateOf(0) }
    var useStock by remember { mutableStateOf(chatSession?.useStock ?: false) }
    var useShopping by remember { mutableStateOf(false) }
    var useOffers by remember { mutableStateOf(false) }
    var rankingVersionIds by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var rankingReviewed by remember { mutableStateOf(false) }
    var rankingHint by remember { mutableStateOf<String?>(null) }
    val selectedFlags = Gate.Flags(useStock, useShopping, useOffers)
    val effectiveOfflineRestrictions = offlineRestrictionsText.split(",").map(String::trim).filter(String::isNotEmpty).toSet() + personalRestrictions
    val offlineAllergens = effectiveOfflineRestrictions
        .filter { it.startsWith("ALLERGEN:") && Gate.isSupportedRestriction(it) }
        .map { it.removePrefix("ALLERGEN:") }.distinct()
    val selectedNeedsContext = useStock || useShopping || useOffers
    val boundContext = contextState.context?.takeIf {
        contextState.flags == selectedFlags && !contextState.busy &&
            it.projectedFlags == selectedFlags && it.gaps.isEmpty() &&
            it.contentBindingRequired && it.contentBinding != null
    }
    // Read local stock context automatically; cloud transmission still needs explicit consent.
    LaunchedEffect(chatSession, selectedFlags, personalRestrictionsReady) {
        if (chatSession != null && selectedNeedsContext && personalRestrictionsReady && boundContext == null) {
            onRequestContext(selectedFlags)
        }
    }
    var imported by remember { mutableStateOf<RecipeDraftV1Import.Imported?>(null) }
    var manualReviewVisible by remember { mutableStateOf(true) }
    var chatReviewAction by remember { mutableStateOf<C11RecipeChatAction?>(null) }
    var chatReviewSequence by remember { mutableStateOf(0) }
    val reviewPosition = remember { BringIntoViewRequester() }
    var error by remember { mutableStateOf<String?>(null) }
    var versionIds by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var bases by remember { mutableStateOf<Map<String, Gate.Basis>>(emptyMap()) }
    var states by remember { mutableStateOf<Map<String, Gate.State>>(emptyMap()) }
    var pieceMassText by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var allergenAnswers by remember { mutableStateOf<Map<Pair<String, String>, Boolean?>>(emptyMap()) }
    var dietAnswers by remember { mutableStateOf<Map<Pair<String, String>, Boolean?>>(emptyMap()) }
    var restrictionsText by remember { mutableStateOf("") }
    var reviewed by remember { mutableStateOf(false) }
    var preferenceForm by remember { mutableStateOf(RecipePreferenceForm()) }
    var aiDiscardVersion by remember { mutableStateOf(0) }
    var draftRevision by remember { mutableStateOf(0L) }
    fun invalidate() {
        draftRevision++
        reviewed = false
        onInvalidate()
    }
    fun clearProductChoices() {
        versionIds = emptyMap()
        bases = emptyMap()
        states = emptyMap()
        pieceMassText = emptyMap()
    }
    fun invalidateGeneratedDraft() {
        // A new serving count or exclusion must not retain an old JSON
        // preview, evidence checkpoint or pending FoodStore consent.
        invalidate()
        checkpoint.discard()
        evidenceCheckpoint.discard()
        json = ""
        imported = null
        reviewed = false
        clearProductChoices()
        allergenAnswers = emptyMap(); dietAnswers = emptyMap(); restrictionsText = ""
        rankingHint = null
        error = null
    }
    var personalSourceSeen by remember { mutableStateOf(false) }
    var lastPersonalBinding by remember { mutableStateOf(personalRestrictionsBinding) }
    LaunchedEffect(personalRestrictionsReady, personalRestrictionsBinding) {
        if (personalRestrictionsReady) {
            if (personalSourceSeen && lastPersonalBinding != personalRestrictionsBinding) {
                invalidateGeneratedDraft()
                chatSession?.clear()
                aiDiscardVersion++
            }
            personalSourceSeen = true; lastPersonalBinding = personalRestrictionsBinding
        }
    }
    val eligible = catalog.filter {
        it.source != Source.DEMO && it.quality in setOf(Quality.CONFIRMED, Quality.SOURCED)
    }
    val labels = eligible.associate { it.id to "${it.name} · v${it.revision} · ${it.id}" }

    RecipeOptionalTools(mealContext == null, "Rezeptvorschläge und JSON-Import") {
        if (!editingEnabled) {
            Text("Eine Rezeptbestätigung wird gerade verarbeitet. Änderungen erst nach Abschluss möglich.")
            return@RecipeOptionalTools
        }
        val requestPreferences = runCatching {
            preferenceForm.preferences().also { it.validate(imported?.draft?.portions ?: offlinePortions.toIntOrNull() ?: 2) }
        }
        val preferencesEditor: @Composable () -> Unit = {
            RecipeRequestPreferencesEditor(preferenceForm) {
                invalidateGeneratedDraft()
                preferenceForm = it
            }
        }
        if (mealContext == null) preferencesEditor()
        if (requestPreferences.isFailure) Text("Rezeptvorgaben prüfen: ${requestPreferences.exceptionOrNull()?.message}",
            Modifier.testTag("recipe_preferences_error"))
        if (chatSession == null) {
            Text("Nur lokale Vorschau. Modellangaben sind keine Produkt-, Mengen-, Zustands- oder Allergennachweise. Es wird nichts gebucht.")
        }
        C12ChatAux(chatSession, C12RecipeTool.YIELD, "Rezept-Ausbeute ändern",
            mealContext != null && c09RecipeYield(mealContext.portions).isNotBlank()) {
        OutlinedTextField(
            value = offlinePortions,
            onValueChange = { next ->
                if (next.length <= 4 && next.all(Char::isDigit) &&
                    next != offlinePortions) {
                    invalidateGeneratedDraft()
                    offlinePortions = next
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("recipe_offline_portions"),
            label = { Text("Portionen für Rezeptvorschlag (1–1000)") },
            singleLine = true
        )
        }
        C12ChatAux(chatSession, C12RecipeTool.CONTEXT, "Vorrat und Kontext", mealContext != null) {
            if (mealContext != null) {
                Text("Modellangaben sind keine Produkt-, Mengen-, Zustands- oder Allergennachweise.")
                preferencesEditor()
            }
        OutlinedTextField(
            value = offlineRestrictionsText,
            onValueChange = { next ->
                if (next.length <= 512 && next != offlineRestrictionsText) {
                    invalidateGeneratedDraft()
                    offlineAllergenAbsent = emptySet()
                    offlineAllergenVersions = emptyMap()
                    offlineRestrictionsText = next
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("recipe_offline_restrictions"),
            label = { Text("Ausschlüsse vor dem Vorschlag (z. B. FOOD:tomato)") },
            maxLines = 2
        )
        fun contextChanged() {
            invalidate()
            onClearContext()
            rankingVersionIds = emptyMap()
            offlineAllergenVersions = emptyMap()
            offlineAllergenAbsent = emptySet()
            rankingReviewed = false
            rankingHint = null
            imported = null
            clearProductChoices()
            allergenAnswers = emptyMap(); dietAnswers = emptyMap(); restrictionsText = ""; reviewed = false
            evidenceCheckpoint.discard()
        }
        Row {
            Checkbox(useStock, { if (it != useStock) { contextChanged(); useStock = it; chatSession?.useStock = it } },
                modifier = Modifier.testTag("recipe_context_stock"))
            Text("Bestand für Prüfung einbeziehen", Modifier.padding(top = 12.dp))
        }
        Row {
            Checkbox(useShopping, { if (it != useShopping) { contextChanged(); useShopping = it } },
                modifier = Modifier.testTag("recipe_context_shopping"))
            Text("Einkaufsbedarf für Prüfung einbeziehen", Modifier.padding(top = 12.dp))
        }
        Row {
            Checkbox(useOffers, { if (it != useOffers) { contextChanged(); useOffers = it } },
                modifier = Modifier.testTag("recipe_context_offers"))
            Text("Angebote prüfen (noch gesperrt)", Modifier.padding(top = 12.dp))
        }
        if (selectedNeedsContext) {
            Button(
                enabled = !contextState.busy,
                onClick = {
                    invalidate()
                    rankingReviewed = false
                    rankingHint = null
                    onRequestContext(selectedFlags)
                },
                modifier = Modifier.testTag("recipe_context_refresh")
            ) { Text("Aktuellen lokalen Kontext prüfen") }
            if (contextState.busy) Text("Lokale Kontextprüfung läuft.")
            contextState.error?.let { Text(it) }
            val binding = boundContext?.contentBinding
            if (binding != null) {
                Text("Room-Kontext gebunden: Bestand ${boundContext.stock?.lines?.size ?: 0}, Einkauf ${boundContext.shopping?.lines?.size ?: 0} Zeilen. Vorschlag bleibt unbestätigt.")
            } else if (!contextState.busy) {
                Text("Kontext nicht vollständig freigegeben. Unbekannte Quellen sind nicht leer oder null Bestand.")
                contextState.context?.gaps?.forEach { Text(it) }
            }
        }
        }
        val replyRevision = draftRevision
        fun applyAiDraft(raw: String, inspected: RecipeDraftV1Import.Imported) {
            checkpoint.discard()
            evidenceCheckpoint.discard()
            invalidate()
            clearProductChoices()
            allergenAnswers = emptyMap(); dietAnswers = emptyMap()
            restrictionsText = offlineRestrictionsText
            json = raw; imported = inspected; error = null
        }
        key(aiDiscardVersion, recordedDigest) { RecipeAiExchangePanel(
            catalog = eligible, portions = offlinePortions.toIntOrNull(),
            restrictions = effectiveOfflineRestrictions,
            preferences = requestPreferences.getOrNull(), flags = selectedFlags,
            typedContext = if (selectedNeedsContext) boundContext else null,
            mealContext = mealContext,
            recheckForReply = contextState.recheckForReply,
            editingEnabled = editingEnabled,
            onResponse = { raw, inspected ->
                // A discard or edit can precede the frame that disposes or updates the AI panel.
                if (replyRevision != draftRevision) throw CancellationException("Draft review superseded")
                applyAiDraft(raw, inspected)
                manualReviewVisible = chatSession == null
                chatReviewAction = null
            },
            chatSession = chatSession,
            canPlan = canPlanChat,
            canReviewChat = recordedDigest == null,
            onChatAction = { action, raw, inspected ->
                if (replyRevision != draftRevision || recordedDigest != null) throw CancellationException("Draft review superseded")
                // Reopen only this inspected recipe through the exact existing host review.
                // Already reviewed drafts keep the independent evidence; a different draft cannot inherit it.
                if (json != raw || imported?.draftId != inspected.draftId) applyAiDraft(raw, inspected)
                manualReviewVisible = true
                chatReviewAction = action
                chatReviewSequence++
                chatSession?.tool = C12RecipeTool.REVIEW
                onChatAction(action)
            },
            onChatClear = {
                invalidateGeneratedDraft()
                onDiscardPending()
                manualReviewVisible = true
                chatReviewAction = null
            }
        ) }

        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var pendingRestore by remember(checkpoint, evidenceCheckpoint, lifecycle, recordedDigest, personalRestrictionsBinding, personalRestrictionsReady) {
            mutableStateOf<CheckpointRestore?>(null)
        }
        val activeRestore = pendingRestore?.takeIf { it.revision == draftRevision }
        val restore = activeRestore as? CheckpointRestore.Json
        val latestCatalog by rememberUpdatedState(catalog)
        fun isRestoreCurrent(request: CheckpointRestore) = pendingRestore === request &&
            draftRevision == request.revision && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
            (request !is CheckpointRestore.Evidence || latestCatalog == request.catalog)
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
            if (pendingRestore?.revision == draftRevision) {
                pendingRestore = null
                error = "Laden unterbrochen. Zur Wiederherstellung erneut laden."
            }
        }
        if (restore != null) LaunchedEffect(restore) {
            try {
                if (!isRestoreCurrent(restore)) return@LaunchedEffect
                val saved = try {
                    withContext(Dispatchers.IO) { checkpoint.load() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (!isRestoreCurrent(restore)) return@LaunchedEffect
                if (saved == null) {
                    error = "Kein gültiger verschlüsselter Entwurf vorhanden."
                } else {
                    invalidate()
                    json = saved
                    imported = null
                    clearProductChoices()
                    allergenAnswers = emptyMap(); dietAnswers = emptyMap(); restrictionsText = ""; reviewed = false
                    error = "JSON wiederhergestellt. Alle Nachweise neu prüfen und erneut ausdrücklich bestätigen."
                }
            } finally {
                if (pendingRestore === restore) pendingRestore = null
            }
        }
        C12ChatAux(chatSession, C12RecipeTool.IMPORT, "JSON-Import, Wiederherstellung und Offline-Vorschläge", mealContext != null) {
        error?.let { Text(it, Modifier.testTag("recipe_draft_import_error")) }
        Text("Ohne ausdrückliche Aktion wird kein JSON gespeichert. Optional nur JSON für 24 Stunden verschlüsselt im privaten No-Backup-Speicher ablegen; Katalog-, Zustands- und Allergennachweise werden nie übernommen und müssen erneut geprüft werden.")
        Column {
            Button(
                enabled = json.isNotBlank(),
                modifier = Modifier.testTag("recipe_draft_encrypted_save"),
                onClick = {
                    pendingRestore = null
                    try {
                        checkpoint.save(json)
                        error = "JSON verschlüsselt vorgemerkt (maximal 24 Stunden). Kein Prüfbeleg und keine Bestätigung."
                    } catch (_: Exception) {
                        error = "Verschlüsselte Speicherung nicht möglich. Kein unverschlüsselter Ersatz."
                    }
                }
            ) { Text("JSON verschlüsselt merken") }
            Button(
                enabled = restore == null,
                modifier = Modifier.testTag("recipe_draft_encrypted_restore"),
                onClick = {
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        error = null
                        pendingRestore = CheckpointRestore.Json(draftRevision)
                    }
                }
            ) { Text(if (restore != null) "Gemerkter JSON-Entwurf wird geladen …" else "Gemerkten JSON-Entwurf laden") }
        }
        Button(
            onClick = {
                invalidate()
                json = ""
                imported = null
                error = null
                clearProductChoices()
                allergenAnswers = emptyMap(); dietAnswers = emptyMap(); restrictionsText = ""
                checkpoint.discard()
                evidenceCheckpoint.discard()
                onDiscardPending()
                aiDiscardVersion++
                chatSession?.clear()
                manualReviewVisible = true
            },
            modifier = Modifier.testTag("recipe_draft_discard_pending")
        ) { Text("Unbestätigten Rezeptvorgang verwerfen") }
        OutlinedTextField(
            value = json,
            onValueChange = { next ->
                // Reject oversized input without changing the current draft, revoking
                // its pending review or deleting an explicitly saved checkpoint.
                if (next.length > 262_144) {
                    pendingRestore = null
                    error = "JSON zu groß (maximal 262144 Zeichen)."
                } else if (next != json) {
                    checkpoint.discard()
                    // Initial re-entry after process loss must not erase an opt-in
                    // form for the same JSON. Subsequent edits revoke it.
                    if (json.isNotBlank()) evidenceCheckpoint.discard()
                    invalidate()
                    imported = null
                    error = null
                    clearProductChoices()
                    allergenAnswers = emptyMap(); dietAnswers = emptyMap(); restrictionsText = ""
                    json = next
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("recipe_draft_json"),
            label = { Text("recipe.draft v1 JSON einfügen") },
            minLines = 3, maxLines = 6
        )
        var manualInspection by remember(lifecycle, recordedDigest, personalRestrictionsBinding, personalRestrictionsReady) {
            mutableStateOf<Long?>(null)
        }
        val revision = manualInspection?.takeIf { it == draftRevision }
        if (revision != null) LaunchedEffect(revision) {
            fun isCurrent() = manualInspection == revision && draftRevision == revision
            try {
                if (!isCurrent()) return@LaunchedEffect
                val raw = json
                val checked = withContext(Dispatchers.Default) {
                    RecipeDraftV1Import.read(raw, emptyMap(), OffsetDateTime.now())
                }
                lifecycle.withStarted {
                    if (isCurrent()) {
                        RecipeDraftV1Import.requireDraftTimes(checked.createdAt.toInstant(),
                            checked.snapshotAt?.toInstant(), OffsetDateTime.now().toInstant())
                        imported = checked
                        manualReviewVisible = true
                        chatReviewAction = null
                        chatSession?.tool = C12RecipeTool.REVIEW
                    }
                }
            } catch (_: IllegalArgumentException) {
                lifecycle.withStarted {
                    if (isCurrent()) error = "Ungültiger, veralteter oder nicht unterstützter Rezeptentwurf."
                }
            } finally {
                if (manualInspection == revision) manualInspection = null
            }
        }
        Button(
            onClick = {
                invalidate()
                imported = null
                error = null
                manualInspection = draftRevision
            },
            enabled = json.isNotBlank() && revision == null,
            modifier = Modifier.testTag("recipe_draft_json_inspect")
        ) { Text(if (revision != null) "JSON-Entwurf wird geprüft …" else "JSON-Entwurf lokal prüfen") }
        Text("Offline-Vorschlag: 27 deterministische Kombinationen und drei geprüfte Referenzvorlagen einschließlich Frühstück mit Millilitermengen. Bei geprüftem Room-Kontext werden nur ausdrücklich zugeordnete Produktversionen nach potenziellen Gramm-Mengen in Bestand und Einkaufsbedarf sortiert. Keine Allergen-, Abtropfgewichts- oder Garzustandsfreigabe; die spätere Einzelprüfung bleibt Pflicht. Angebote ohne Rechtequelle bleiben gesperrt.")
        if (selectedNeedsContext && !useOffers) {
            Text("Kontextauswahl: Mindestens drei passende Zutaten selbst einer aktuellen Katalogversion zuordnen. Keine automatische Gleichsetzung von FoodType und Produkt. Nur Gramm-Versionen werden verglichen.")
            RecipeOfflineDraftGenerator.ingredientTypes.forEach { ingredient ->
                Picker(
                    "Produktversion für ${ingredient.label} (${ingredient.foodTypeId})",
                    listOf("Nicht zugeordnet") + labels.values,
                    rankingVersionIds[ingredient.foodTypeId]?.let { labels[it] }
                        ?: "Nicht zugeordnet"
                ) { selected ->
                    invalidate()
                    rankingReviewed = false
                    rankingHint = null
                    val version = labels.entries.firstOrNull { it.value == selected }?.key
                    rankingVersionIds = if (version == null)
                        rankingVersionIds - ingredient.foodTypeId
                    else rankingVersionIds + (ingredient.foodTypeId to version)
                    offlineAllergenAbsent = offlineAllergenAbsent.filterNot {
                        it.first == ingredient.foodTypeId
                    }.toSet()
                }
            }
            Row {
                Checkbox(
                    checked = rankingReviewed,
                    onCheckedChange = { rankingReviewed = it; rankingHint = null; invalidate() },
                    modifier = Modifier.testTag("recipe_context_mapping_reviewed")
                )
                Text("Ich habe die ausgewählten FoodType-Produktversionen unabhängig zugeordnet. Die Mengenwertung ist nur ein Planungshinweis.", Modifier.padding(top = 10.dp))
            }
        }
        rankingHint?.let { Text(it, Modifier.testTag("recipe_context_ranking_hint")) }
        Text("Lebensmittel-Ausschlüsse filtern nur Vorschläge. Bei Allergenen ohne unabhängig bestätigte Abwesenheit wird kein Vorschlag erzeugt. DIET:VEGAN oder andere Ernährungsformen sind erst nach unabhängiger Einzelprüfung jeder Produktversion freigegeben; der Vorschlag garantiert keine Eignung.")
        if (offlineAllergens.isNotEmpty()) {
            Fold("Allergennachweise für Offline-Vorschläge") {
                Text("Nur für die Vorschlagsauswahl: Jede Allergen-Abwesenheit muss für eine aktuell zugeordnete Produktversion separat anhand unabhängiger Angaben geprüft werden. Diese Vorprüfung wird nicht in den Entwurf übernommen und ersetzt niemals die spätere vollständige Rezeptprüfung.")
                RecipeOfflineDraftGenerator.ingredientTypes.forEach { ingredient ->
                    val food = ingredient.foodTypeId
                    val selectedVersion = if (selectedNeedsContext)
                        rankingVersionIds[food] else offlineAllergenVersions[food]
                    if (!selectedNeedsContext) {
                        Picker(
                            "Produktversion für Allergen-Vorprüfung: ${ingredient.label} ($food)",
                            listOf("Nicht zugeordnet") + labels.values,
                            selectedVersion?.let { labels[it] } ?: "Nicht zugeordnet"
                        ) { selected ->
                            invalidateGeneratedDraft()
                            val version = labels.entries.firstOrNull {
                                it.value == selected
                            }?.key
                            offlineAllergenVersions = if (version == null)
                                offlineAllergenVersions - food
                            else offlineAllergenVersions + (food to version)
                            offlineAllergenAbsent = offlineAllergenAbsent.filterNot {
                                it.first == food
                            }.toSet()
                        }
                    }
                    offlineAllergens.forEach { allergen ->
                        val key = food to allergen
                        Row {
                            Checkbox(
                                checked = key in offlineAllergenAbsent,
                                enabled = selectedVersion != null,
                                onCheckedChange = { checked ->
                                    invalidateGeneratedDraft()
                                    offlineAllergenAbsent = if (checked)
                                        offlineAllergenAbsent + key
                                    else offlineAllergenAbsent - key
                                },
                                modifier = Modifier.testTag(
                                    "recipe_offline_allergen_absent_${food}_${allergen}"
                                )
                            )
                            Text("${ingredient.label}: ${allergen} für die ausgewählte Produktversion unabhängig als nicht enthalten geprüft",
                                Modifier.padding(top = 10.dp))
                        }
                    }
                }
            }
        }
        Button(
            enabled = requestPreferences.isSuccess && (offlinePortions.toIntOrNull() ?: 0) in 1..1000 &&
                (!selectedNeedsContext || (boundContext != null && !useOffers &&
                    rankingReviewed && rankingVersionIds.size >= 3)),
            modifier = Modifier.testTag("recipe_offline_generate"),
            onClick = {
                try {
                    val issuedAt = OffsetDateTime.now()
                    val snapshotAt = boundContext?.contentBinding?.snapshotAt?.let {
                        OffsetDateTime.ofInstant(it, ZoneOffset.UTC)
                    }
                    val requestedRestrictions = effectiveOfflineRestrictions
                    require(requestedRestrictions.all(Gate::isSupportedRestriction)) {
                        "unsupported offline restriction"
                    }
                    val confirmedAllergenAbsences = RecipeOfflineAllergenEvidence.confirmedAbsent(
                        catalog,
                        if (selectedNeedsContext) rankingVersionIds else offlineAllergenVersions,
                        offlineAllergenAbsent, requestedRestrictions,
                        issuedAt.toInstant().toEpochMilli()
                    )
                    val chosenVariant = if (selectedNeedsContext) {
                        val ranked = RecipeOfflineContextRanking.rank(
                            offlinePortions.toInt(), selectedFlags,
                            requireNotNull(boundContext), catalog,
                            rankingVersionIds, rankingReviewed,
                            requestedRestrictions, confirmedAllergenAbsences, requestPreferences.getOrThrow(),
                            localStock = contextState.localStock
                        )
                        require(ranked.isNotEmpty()) { "no independently safe recipe candidate" }
                        val first = ranked.first()
                        rankingHint = "Kontext-Hinweis: potenziell ${first.stockCoveredMilliGrams / 1000} g im Bestand; ${first.shoppingNeedMilliGrams / 1000} g vorgemerkter Einkaufsbedarf. Mengenbasis, Zustand und Allergene weiterhin einzeln prüfen."
                        first.variant
                    } else requireNotNull(RecipeOfflineDraftGenerator.nextAllowedVariant(
                        offlineVariant, requestedRestrictions, confirmedAllergenAbsences,
                        requestPreferences.getOrThrow(), offlinePortions.toInt()
                    )) { "no independently safe recipe candidate" }
                    val generated = RecipeOfflineDraftGenerator.generate(
                        offlinePortions.toInt(), chosenVariant,
                        issuedAt, "offline-" + UUID.randomUUID().toString(),
                        selectedFlags, snapshotAt, requestedRestrictions,
                        confirmedAllergenAbsences, requestPreferences.getOrThrow()
                    )
                    // Use the identical bounded v1 import boundary as pasted JSON.
                    val checked = RecipeDraftV1Import.read(
                        generated, emptyMap(), OffsetDateTime.now()
                    )
                    checkpoint.discard()
                    evidenceCheckpoint.discard()
                    invalidate()
                    clearProductChoices()
                    allergenAnswers = emptyMap(); dietAnswers = emptyMap(); restrictionsText = offlineRestrictionsText; reviewed = false
                    json = generated
                    imported = checked
                    manualReviewVisible = true
                    chatReviewAction = null
                    chatSession?.tool = C12RecipeTool.REVIEW
                    error = null
                    if (!selectedNeedsContext) offlineVariant =
                        (chosenVariant + 1) % RecipeOfflineDraftGenerator.VARIANT_COUNT
                } catch (_: IllegalArgumentException) {
                    rankingHint = null
                    error = "Offline-Entwurf nicht verfügbar: Ausschlüsse, Allergennachweise, Produktzuordnung, Kontext und Mengen prüfen."
                }
            }
        ) { Text("Offline-Rezeptvorschlag erzeugen") }
        }
        if (chatSession == null || chatSession.tool == C12RecipeTool.REVIEW) {
        imported?.takeIf { manualReviewVisible }?.let { parsed ->
            val reviewContent: @Composable () -> Unit = {
            error?.let { Text(it, Modifier.testTag("recipe_draft_import_error")) }
            if (chatReviewAction != null) {
                Text(if (chatReviewAction == C11RecipeChatAction.PLAN)
                    "Rezept heute bzw. am gewählten Tag einplanen: jede Zutat prüfen, Vorschau bestätigen und anschließend speichern und einplanen."
                    else "Rezept speichern: jede Zutat unabhängig prüfen und die Vorschau separat bestätigen.",
                    Modifier.testTag("c11_chat_review_open").bringIntoViewRequester(reviewPosition))
                LaunchedEffect(chatReviewSequence) {
                    withFrameNanos { }
                    reviewPosition.bringIntoView()
                }
            }
            val draft = parsed.draft
            Text("Entwurf: ${draft.title} · ${draft.portions} Soll-Portionen")
            val ingredientCount = if (draft.lines.size == 1) "1 Zutat" else "${draft.lines.size} Zutaten"
            Text(if (mealContext == null) "Entwurfs-ID: ${parsed.draftId} · $ingredientCount" else ingredientCount)
            DraftWarnings(parsed.unverifiedWarnings)
            val contextRequested = draft.flags.considerStock || draft.flags.considerShopping ||
                draft.flags.considerOffers
            val verifiedContext = contextState.context?.takeIf {
                contextRequested && !contextState.busy &&
                    contextState.flags == draft.flags &&
                    it.projectedFlags == draft.flags && it.gaps.isEmpty() &&
                    it.contentBindingRequired &&
                    it.contentBinding?.snapshotAt == parsed.snapshotAt?.toInstant()
            }?.contentBinding != null
            if (contextRequested) {
                Text(if (verifiedContext)
                    "Unabhängig gebundener Kontext vorhanden; FoodStore prüft alle Quellen vor Bestätigung und Speichern erneut."
                else "Kontextflags aktiv: Fehlender, veralteter oder abweichender Host-Snapshot sperrt die Übernahme.")
            }
            OutlinedTextField(
                restrictionsText, { evidenceCheckpoint.discard(); invalidate(); restrictionsText = it },
                Modifier.fillMaxWidth().testTag("recipe_draft_restrictions"),
                label = { Text("Bestätigte Vorgaben, z. B. ALLERGEN:SOY, FOOD:milk, DIET:VEGAN") },
                singleLine = false, maxLines = 2
            )
            val restrictions = restrictionsText.split(",").map { it.trim() }
                .filter { it.isNotEmpty() }.toSet() + personalRestrictions
            val allergens = restrictions.filter { it.startsWith("ALLERGEN:") && it.length > 9 }
                .map { it.removePrefix("ALLERGEN:") }.toSet()
            val diets = restrictions.filter { it.startsWith("DIET:") }
                .map { it.removePrefix("DIET:").uppercase() }.toSet()
            Text("Leeres Ausschlussfeld bedeutet keine erfassten Ausschlüsse, nicht geprüfte Allergenfreiheit.")
            Text("Unbestätigte Formulareingaben nur auf ausdrücklichen Wunsch für maximal 24 Stunden verschlüsselt merken. Wiederherstellung ist KEIN Nachweis: aktuelle Katalogversionen und Room werden vor einer Buchung erneut geprüft; die Prüfbestätigung bleibt immer aus.")
            Button(
                modifier = Modifier.testTag("recipe_draft_evidence_save"),
                onClick = {
                    pendingRestore = null
                    try {
                        evidenceCheckpoint.save(RecipeDraftEvidenceForm(
                            recipeDraftEvidenceDigest(json), versionIds,
                            bases.mapValues { it.value.name },
                            states.mapValues { it.value.name },
                            allergenAnswers, restrictionsText, dietAnswers
                        ))
                        error = "Unbestätigte Formulareingaben verschlüsselt gemerkt (maximal 24 Stunden)."
                    } catch (_: Exception) {
                        error = "Verschlüsselte Formularspeicherung nicht möglich."
                    }
                }
            ) { Text("Unbestätigtes Prüf-Formular verschlüsselt merken") }
            val evidenceRestore = (activeRestore as? CheckpointRestore.Evidence)?.takeIf { it.catalog == catalog }
            if (evidenceRestore != null) LaunchedEffect(evidenceRestore) {
                try {
                    if (!isRestoreCurrent(evidenceRestore)) return@LaunchedEffect
                    val raw = json
                    val catalogSnapshot = evidenceRestore.catalog
                    val saved = withContext(Dispatchers.IO) {
                        val form = evidenceCheckpoint.load()?.takeIf { it.draftHash == recipeDraftEvidenceDigest(raw) }
                            ?: return@withContext null
                        val latest = RecipeDraftManualReview.latestKnownVersionIds(catalogSnapshot, System.currentTimeMillis())
                        val byId = catalogSnapshot.groupBy { it.id }
                        val foods = draft.lines.map { it.foodTypeId }.toSet()
                        val versions = form.versionIds.filter { (food, id) ->
                            val row = byId[id]?.singleOrNull()
                            food in foods && row != null && row.productId.isNotBlank() && row.revision > 0 &&
                                latest[row.productId] == id && row.source != Source.DEMO &&
                                row.quality in setOf(Quality.CONFIRMED, Quality.SOURCED)
                        }
                        // Product-specific answers must not outlive the version for which they were entered.
                        val obsolete = form.versionIds.keys - versions.keys
                        form.copy(versionIds = versions, bases = form.bases - obsolete, states = form.states - obsolete,
                            allergens = form.allergens.filterKeys { it.first !in obsolete },
                            diets = form.diets.filterKeys { it.first !in obsolete })
                    }
                    if (!isRestoreCurrent(evidenceRestore)) return@LaunchedEffect
                    if (saved == null) {
                        error = "Kein gültiges Formular für genau diesen JSON-Entwurf vorhanden."
                    } else {
                        val ids = draft.lines.map { it.foodTypeId }.toSet()
                        pieceMassText = emptyMap()
                        versionIds = saved.versionIds
                        bases = saved.bases.mapNotNull { (food, basis) ->
                            val line = draft.lines.singleOrNull { it.foodTypeId == food }
                            if (line != null && basis == line.basis.name &&
                                line.basis != Gate.Basis.UNKNOWN) food to line.basis else null
                        }.toMap()
                        states = saved.states.mapNotNull { (food, state) ->
                            if (food in ids && state in setOf("RAW", "COOKED"))
                                food to Gate.State.valueOf(state) else null
                        }.toMap()
                        val restoredAllergens = saved.restrictionsText.split(",")
                            .map { it.trim() }.filter { it.startsWith("ALLERGEN:") }
                            .map { it.removePrefix("ALLERGEN:") }.toSet()
                        allergenAnswers = saved.allergens.filterKeys {
                            it.first in ids && it.second in restoredAllergens
                        }
                        val restoredDiets = saved.restrictionsText.split(",").map { it.trim() }
                            .filter { it.startsWith("DIET:") }
                            .map { it.removePrefix("DIET:").uppercase() }.toSet()
                        dietAnswers = saved.diets.filterKeys {
                            it.first in ids && it.second in restoredDiets
                        }
                        restrictionsText = saved.restrictionsText
                        reviewed = false
                        invalidate()
                        error = "Formular nur als unbestätigte Eingabe geladen. Alle Nachweise und aktuellen Versionen erneut prüfen; neue Bestätigung erforderlich."
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (isRestoreCurrent(evidenceRestore)) error = "Formular konnte nicht geladen werden."
                } finally {
                    if (pendingRestore === evidenceRestore) pendingRestore = null
                }
            }
            Button(
                enabled = evidenceRestore == null,
                modifier = Modifier.testTag("recipe_draft_evidence_restore"),
                onClick = {
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        error = null
                        pendingRestore = CheckpointRestore.Evidence(draftRevision, catalog)
                    }
                }
            ) { Text(if (evidenceRestore != null) "Prüf-Formular wird geladen …" else "Unbestätigtes Prüf-Formular laden") }
            draft.lines.forEach { line ->
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    .testTag("recipe_draft_line_${line.foodTypeId}")) {
                    Text("${line.label} (${line.foodTypeId}) · ${line.amount ?: "Menge unbekannt"} ${line.unit} · Modellbasis ${line.basis}")
                    Picker(
                        "Unabhängig geprüfte Katalogversion",
                        listOf("Nicht zugeordnet") + labels.values,
                        versionIds[line.foodTypeId]?.let { labels[it] } ?: "Nicht zugeordnet"
                    ) { selected ->
                        evidenceCheckpoint.discard()
                        invalidate()
                        val version = labels.entries.firstOrNull { it.value == selected }?.key ?: ""
                        if (versionIds[line.foodTypeId] != version) {
                            // Evidence for one immutable product version cannot
                            // silently follow a different catalog selection.
                            bases = bases - line.foodTypeId
                            states = states - line.foodTypeId
                            pieceMassText = pieceMassText - line.foodTypeId
                            allergenAnswers = allergenAnswers.filterKeys { it.first != line.foodTypeId }
                            dietAnswers = dietAnswers.filterKeys { it.first != line.foodTypeId }
                        }
                        versionIds = versionIds + (line.foodTypeId to version)
                    }
                    Text("Mengenbasis separat am Produkt prüfen")
                    WrappingChoices(listOf("Ungeprüft", line.basis.name),
                        bases[line.foodTypeId]?.name ?: "Ungeprüft",
                        "recipe_draft_basis_${line.foodTypeId}_") { selected ->
                        evidenceCheckpoint.discard()
                        invalidate()
                        if (selected != bases[line.foodTypeId]?.name) pieceMassText = pieceMassText - line.foodTypeId
                        bases = if (selected == "Ungeprüft") bases - line.foodTypeId
                        else bases + (line.foodTypeId to line.basis)
                    }
                    Text("Zubereitungszustand separat prüfen")
                    WrappingChoices(listOf("Ungeprüft", "RAW", "COOKED"),
                        states[line.foodTypeId]?.name ?: "Ungeprüft",
                        "recipe_draft_state_${line.foodTypeId}_") { selected ->
                        evidenceCheckpoint.discard()
                        invalidate()
                        if (selected != states[line.foodTypeId]?.name) pieceMassText = pieceMassText - line.foodTypeId
                        states = if (selected == "Ungeprüft") states - line.foodTypeId
                        else states + (line.foodTypeId to Gate.State.valueOf(selected))
                    }
                    if (line.unit == Gate.UnitCode.PIECE) {
                        val food = line.foodTypeId
                        val text = pieceMassText[food].orEmpty()
                        val gramVersion = eligible.any { it.id == versionIds[food] && it.baseUnit == BaseUnit.GRAM }
                        val invalid = text.isNotEmpty() && runCatching { Amounts.parse(text) }.isFailure
                        OutlinedTextField(
                            value = text, onValueChange = { next ->
                                evidenceCheckpoint.discard()
                                invalidate()
                                if (next.length > 32) {
                                    pieceMassText = pieceMassText - food
                                    error = "Stückgewicht zu lang. Bitte die gewogene Grammzahl erneut eingeben."
                                } else {
                                    pieceMassText = pieceMassText + (food to next)
                                }
                            },
                            enabled = gramVersion && bases[food] == Gate.Basis.PIECE && states[food] != null,
                            label = { Text("Gewogenes Gewicht je Stück (g)") },
                            supportingText = { Text(if (invalid) "Positive Grammzahl mit höchstens drei Nachkommastellen eingeben."
                                else "Für die gewählte Produktversion und den geprüften Zustand wiegen. Bei unbekanntem Gewicht leer lassen. Nach dem Laden erneut eingeben.") },
                            singleLine = true, isError = invalid,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth().testTag("recipe_draft_piece_mass_$food")
                        )
                    }
                    allergens.forEach { allergen ->
                        val key = line.foodTypeId to allergen
                        val selected = when (allergenAnswers[key]) {
                            true -> "Nachweislich enthalten"
                            false -> "Nachweislich nicht enthalten"
                            null -> "Unbekannt"
                        }
                        Text("Allergen ${allergen}: unabhängige Prüfung dieser Zutat")
                        WrappingChoices(listOf("Unbekannt", "Nachweislich enthalten",
                            "Nachweislich nicht enthalten"), selected,
                            "recipe_draft_allergen_${line.foodTypeId}_${allergen}_") { answer ->
                            evidenceCheckpoint.discard()
                            invalidate()
                            allergenAnswers = allergenAnswers + (key to when (answer) {
                                "Nachweislich enthalten" -> true
                                "Nachweislich nicht enthalten" -> false
                                else -> null
                            })
                        }
                    }
                    diets.forEach { diet ->
                        val key = line.foodTypeId to diet
                        val selected = when (dietAnswers[key]) {
                            true -> "Nachweislich geeignet"
                            false -> "Nachweislich ungeeignet"
                            null -> "Unbekannt"
                        }
                        Text("Ernährungsform $diet: diese Produktversion unabhängig prüfen")
                        WrappingChoices(listOf("Unbekannt", "Nachweislich geeignet",
                            "Nachweislich ungeeignet"), selected,
                            "recipe_draft_diet_${line.foodTypeId}_${diet}_") { answer ->
                            evidenceCheckpoint.discard()
                            invalidate()
                            dietAnswers = dietAnswers + (key to when (answer) {
                                "Nachweislich geeignet" -> true
                                "Nachweislich ungeeignet" -> false
                                else -> null
                            })
                        }
                    }
                }
            }
            Row {
                Checkbox(checked = reviewed, onCheckedChange = {
                    draftRevision++
                    reviewed = it
                },
                    modifier = Modifier.testTag("recipe_draft_manual_review_checkbox"))
                Text("Ich habe Katalogzuordnung, Basis, Zustand und angegebene Ausschlüsse unabhängig vom JSON geprüft.",
                    Modifier.padding(top = 10.dp))
            }
            Button(
                enabled = reviewed && requestPreferences.isSuccess && (!contextRequested || verifiedContext),
                modifier = Modifier.testTag("recipe_draft_manual_review"),
                onClick = {
                    try {
                        val choices = draft.lines.associate { line ->
                            line.foodTypeId to RecipeDraftManualReview.Choice(
                                versionIds[line.foodTypeId].orEmpty(),
                                bases[line.foodTypeId], states[line.foodTypeId],
                                allergens.associateWith { allergen ->
                                    allergenAnswers[line.foodTypeId to allergen]
                                },
                                diets.associateWith { diet ->
                                    dietAnswers[line.foodTypeId to diet]
                                },
                                measuredPieceMass = pieceMassText[line.foodTypeId]?.takeIf(String::isNotEmpty)?.let { raw ->
                                    val mass = runCatching { Amounts.parse(raw) }.getOrNull()
                                        ?: throw IllegalArgumentException("invalid measured piece mass")
                                    RecipeDraftManualReview.MeasuredPieceMass(versionIds.getValue(line.foodTypeId),
                                        requireNotNull(states[line.foodTypeId]), mass)
                                }
                            )
                        }
                        val prepared = RecipeDraftManualReview.prepare(
                            parsed, catalog, choices, restrictions, reviewed,
                            System.currentTimeMillis(), independentlyBoundContext = verifiedContext,
                            preferences = requestPreferences.getOrThrow()
                        )
                        error = null
                        draftRevision++
                        reviewed = false
                        onReview(json, prepared.request, prepared.confirmations,
                            prepared.reviewedStates)
                        chatSession?.tool = C12RecipeTool.CONFIRM
                    } catch (failure: IllegalArgumentException) {
                        error = when (failure.message) {
                            "missing or duplicate catalog version", "catalog version not independently current and sourced" ->
                                "Produktzuordnung unvollständig oder veraltet. Für jede Zutat eine aktuelle geprüfte Katalogversion auswählen."
                            "basis and preparation state must be manually reviewed consistently" ->
                                "Mengenbasis oder Zubereitungszustand unvollständig. Für jede Zutat beides separat prüfen und auswählen."
                            "all restricted allergens need explicit per-line answers (unknown allowed)" ->
                                "Allergenprüfung unvollständig. Jeden erfassten Ausschluss für jede Zutat separat beantworten."
                            "all confirmed diets need explicit per-line answers (unknown allowed)" ->
                                "Ernährungsform unvollständig geprüft. Jede Vorgabe für jede Produktversion separat beantworten."
                            "invalid measured piece mass", "piece mass must match the reviewed version and state" ->
                                "Stückgewicht prüfen. Die gewogene Grammzahl muss zur gewählten Produktversion und zum Zustand passen."
                            "duplicate product version" ->
                                "Dieselbe Produktversion wurde mehreren unterschiedlichen Zutaten zugeordnet. Zuordnung korrigieren."
                            "manual review of stale draft", "manual review predates draft creation" ->
                                "Entwurfszeitpunkt nicht mehr aktuell. Einen neuen Entwurf erzeugen oder erneut importieren und prüfen."
                            else -> "Manuelle Prüfung unvollständig oder widersprüchlich: Version, Mengenbasis, Zustand und Ausschlüsse prüfen."
                        }
                    }
                }
            ) { Text("Geprüfte Vorschau zur separaten Bestätigung") }
            Text("Die nächste Gerätebestätigung gilt nur für diese Vorschau. Erst eine weitere ausdrückliche Aktion speichert das Rezept; Herstellung und Verzehr bleiben getrennte Schritte.")
            }
            if (chatSession == null) reviewContent()
            else C12FinderDialog("Rezept prüfen", { chatSession.tool = null }) { reviewContent() }
        }
        if (chatSession == null && imported == null) error?.let { Text(it, Modifier.testTag("recipe_draft_import_error")) }
        }
    }
}
