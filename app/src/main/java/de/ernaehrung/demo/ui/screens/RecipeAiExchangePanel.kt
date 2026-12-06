package de.ernaehrung.demo.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import de.ernaehrung.demo.ui.c09.design.WorkspaceButton as Button
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withStarted
import de.ernaehrung.demo.data.ai.DirectRecipeMode
import de.ernaehrung.demo.ui.DirectRecipeAiViewModel
import de.ernaehrung.demo.data.integration.RecipeAiDocuments
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftV1Import
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as Gate
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.local.ProductVersionEntity
import de.ernaehrung.demo.ui.Fold
import de.ernaehrung.demo.ui.Picker
import de.ernaehrung.demo.ui.RecipeTypedContext
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.recipes.c09RecipeWish
import de.ernaehrung.demo.ui.c09.recipes.RecipeOptionalTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.util.UUID

private class PendingRecipeReply(
    // Keep the destination revision that was current when this inspection was requested.
    val applyToDraft: (String, RecipeDraftV1Import.Imported) -> Unit,
    val errorMessage: String,
    val model: String? = null,
    val read: suspend () -> String
)

/** Only the opaque outstanding document request ID survives recreation.
 * Prompt, preferences, products, reply and export approval remain in RAM.
 */
@Composable
internal fun RecipeAiExchangePanel(
    catalog: List<ProductVersionEntity>, portions: Int?, restrictions: Set<String>,
    preferences: RecipeRequestPreferences?, flags: Gate.Flags, typedContext: RecipeTypedContext?,
    editingEnabled: Boolean, onResponse: (String, RecipeDraftV1Import.Imported) -> Unit,
    providedDirectModel: DirectRecipeAiViewModel? = null,
    recheckForReply: (suspend () -> Boolean)? = null,
    mealContext: C09MealContext? = null,
    chatSession: C11RecipeChatSession? = null,
    onChatAction: (C11RecipeChatAction, String, RecipeDraftV1Import.Imported) -> Unit = { _, _, _ -> },
    onChatClear: () -> Unit = {},
    canPlan: Boolean = false,
    canReviewChat: Boolean = true
) {
    if (chatSession != null && mealContext != null) {
        C11RecipeChatPanel(catalog, portions, restrictions, preferences, flags, typedContext,
            editingEnabled, chatSession, mealContext, onResponse, onChatAction, onChatClear, canPlan, canReviewChat,
            providedDirectModel, recheckForReply)
        return
    }
    val androidContext = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val directFactory = remember(androidContext.applicationContext) { object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
            DirectRecipeAiViewModel(androidContext.applicationContext) as T
    } }
    val directModel = providedDirectModel ?: viewModel<DirectRecipeAiViewModel>(key = "direct-recipe-ai", factory = directFactory)
    val directState by directModel.state.collectAsStateWithLifecycle()
    var wish by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val selected = catalog.filter { it.id in selectedIds }.sortedBy { it.id }
    val localInput = if (portions != null && preferences != null && selected.size == selectedIds.size)
        RecipeAiExchange.Input(c09RecipeWish(if (mealContext == null) wish else wish.ifBlank { "Entwirf eine passende Mahlzeit." }, mealContext), portions, restrictions, preferences,
            selected.map { RecipeAiExchange.Product(it.id, it.name, it.baseUnit.label) }, flags, typedContext)
    else null
    var includeBudget by remember(localInput, directState.binding, editingEnabled) { mutableStateOf(false) }
    val input = localInput?.copy(includeBudget = includeBudget)
    val inputResult = runCatching { RecipeAiExchange.inputBinding(requireNotNull(input) {
        "Portionen, Vorgaben und aktuelle Produktversionen prüfen."
    }) }
    val inputKey = inputResult.getOrNull()
    var prepared by remember(inputKey, editingEnabled, directState.binding) { mutableStateOf<RecipeAiExchange.Prepared?>(null) }
    var approved by remember(inputKey, editingEnabled, directState.binding) { mutableStateOf(false) }
    var reply by remember(inputKey) { mutableStateOf("") }
    var error by remember(inputKey) { mutableStateOf<String?>(null) }
    var pending by remember(prepared?.requestId, inputKey, editingEnabled, directState.binding) {
        mutableStateOf<PendingRecipeReply?>(null)
    }
    val busy = pending != null
    var pendingDocumentId by rememberSaveable { mutableStateOf<String?>(null) }
    var documentDestination by remember {
        mutableStateOf<((String, RecipeDraftV1Import.Imported) -> Unit)?>(null)
    }
    val latestPrepared by rememberUpdatedState(prepared)
    val latestKey by rememberUpdatedState(inputKey)
    val latestEnabled by rememberUpdatedState(editingEnabled)
    val latestResponse by rememberUpdatedState(onResponse)
    // A manual edit can change the destination without changing the prepared model request.
    var directDestination by remember(prepared?.requestId, editingEnabled, directState.binding) {
        mutableStateOf<((String, RecipeDraftV1Import.Imported) -> Unit)?>(null)
    }
    LaunchedEffect(pending, lifecycle) {
        val candidate = pending ?: return@LaunchedEffect
        val request = prepared ?: return@LaunchedEffect
        val key = inputKey ?: return@LaunchedEffect
        val configuration = directState.binding
        fun isCurrent() = pending === candidate && latestEnabled && latestKey == key &&
            latestPrepared?.requestId == request.requestId && directModel.state.value.binding == configuration
        try {
            val raw = candidate.read()
            if (!isCurrent()) return@LaunchedEffect
            val checked = withContext(Dispatchers.Default) {
                RecipeAiExchange.inspectResponse(request, key, raw, OffsetDateTime.now())
            }
            // Stopping cancels the Room read. A pending reply must recheck the sources after returning to the form.
            flow {
                val sourcesMatch = request.snapshotAt == null || (isCurrent() && recheckForReply?.invoke() == true)
                if (isCurrent()) {
                    RecipeAiExchange.requireSendable(request, latestKey, OffsetDateTime.now())
                    if (sourcesMatch) {
                        try {
                            candidate.applyToDraft(raw, checked)
                        } catch (cancelled: CancellationException) {
                            // A superseded destination declines the reply without cancelling this lifecycle collection.
                            currentCoroutineContext().ensureActive()
                            error = "Antwort nicht übernommen. Der Rezeptentwurf wurde inzwischen geändert."
                            emit(Unit)
                            return@flow
                        }
                        if (candidate.model != null) reply = raw
                        val origin = candidate.model?.let { "Direkte Antwort von $it" } ?: "Antwort"
                        error = "$origin lokal eingelesen. Jede Zutat jetzt unabhängig prüfen; es wurde nichts gespeichert oder gebucht."
                    } else {
                        error = "Antwort nicht übernommen. Den gewählten Bestand oder Einkaufsbedarf erneut prüfen und eine neue KI-Anfrage vorbereiten."
                    }
                }
                emit(Unit)
            }.flowWithLifecycle(lifecycle).firstOrNull()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            lifecycle.withStarted {
                if (isCurrent()) error = candidate.errorMessage
            }
        } finally {
            if (pending === candidate) pending = null
        }
    }
    DisposableEffect(inputKey, editingEnabled, directState.binding) {
        onDispose { directModel.cancelRequest() }
    }
    val completed = directState.completed
    LaunchedEffect(completed?.id) {
        completed?.let { completion ->
            if (directModel.state.value.completed?.id != completion.id) return@LaunchedEffect
            val destination = directDestination
            directDestination = null
            val current = latestPrepared; val key = latestKey
            if (destination != null && latestEnabled && current?.requestId == completion.requestId && key == completion.inputBinding &&
                directModel.state.value.binding == completion.configurationBinding) {
                pending = PendingRecipeReply(destination,
                    "Modellantwort passt nicht zum aktuellen v1-Auftrag. Keine Übernahme; keine Mengen, IDs oder Nährwerte automatisch repariert.",
                    completion.reply.verifiedModel) { completion.reply.text }
            }
            directModel.consume()
        }
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val requested = pendingDocumentId
        val destination = documentDestination
        pendingDocumentId = null
        documentDestination = null
        val current = latestPrepared
        val key = latestKey
        if (uri != null && destination != null && requested != null && current?.requestId == requested &&
            key == current.inputBinding && latestEnabled) {
            pending = PendingRecipeReply(destination,
                "Antwortdatei nicht übernommen. UTF-8, Größe, aktuellen Anfragebezug und v1-JSON prüfen.") {
                withContext(Dispatchers.IO) { RecipeAiDocuments.read(androidContext.contentResolver, uri) }
            }
        } else if (uri != null) {
            error = "Anfrage nicht mehr vorhanden oder geändert. Neue Anfrage vorbereiten; keine alte Antwort übernommen."
        }
    }
    RecipeOptionalTools(mealContext == null, "Rezept mit ChatGPT oder anderer KI entwerfen") {
        if (mealContext == null) Text("Freier Rezeptwunsch statt fester Vorlage: direkt mit einer gewählten Gemini-Variante generieren oder die vorbereitete Anfrage gezielt mit einer KI-App teilen. Nano arbeitet auf dem Gerät; Cloud bleibt ausdrücklich optional. Kein kostenpflichtiger Pflichtdienst oder automatisches Cloud-Ausweichen. Der Offline-Generator bleibt weiter unten verfügbar.")
        else Text("Lokal mit Nano · Cloud und Weitergabe nur nach eigener Freigabe.")
        if (mealContext == null) Text("Portionen, Ausschlüsse und Vorgaben oben einstellen. Anfragen und Antworten bleiben hier nur im Arbeitsspeicher; nach Neustart oder Prozessverlust neu beginnen.")
        OutlinedTextField(wish, { if (c09RecipeWish(it, mealContext).length <= 2_000 && !busy) wish = it },
            enabled = editingEnabled && !busy, modifier = Modifier.fillMaxWidth().testTag("recipe_ai_wish"),
            label = { Text(if (mealContext == null) "Was möchtest du kochen?" else "Rezeptwunsch (optional)") }, minLines = 2, maxLines = 4)
        val focusProduct = mealContext?.productVersionId?.let { id -> catalog.singleOrNull { it.id == id } }
        if (focusProduct != null && focusProduct.id !in selectedIds) {
            Button({ selectedIds = selectedIds + focusProduct.id },
                enabled = editingEnabled && !busy && selectedIds.size < 32,
                modifier = Modifier.testTag("c09_recipe_include_focus")) {
                Text("${focusProduct.name} in die KI-Anfrage aufnehmen")
            }
        }
        RecipeOptionalTools(mealContext != null, "Vorrat, weitere Zutaten und Budget teilen") {
        preferences?.budgetCents?.let { amount ->
            Row(Modifier.fillMaxWidth().testTag("recipe_ai_include_budget").toggleable(
                value = includeBudget, enabled = editingEnabled && !busy, role = Role.Checkbox,
                onValueChange = { includeBudget = it }), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(includeBudget, onCheckedChange = null, enabled = editingEnabled && !busy)
                Text("Rezeptbudget von ${Money.format(amount)} in diese KI-Anfrage aufnehmen")
            }
            Text("Für die lokale Rezeptprüfung gilt dein eingetragenes Budget weiterhin.")
        }
        Text("Optional nur benötigte Produktversionen auswählen. Standardmäßig werden weder Katalog noch Bestandsdaten geteilt. Bei gewähltem Bestand/Einkaufsbedarf werden ausschließlich Zeilen der hier ausgewählten Versionen übermittelt; ausgelassene Zeilen bleiben unbekannt. Bons, Preise, Gesundheitsdaten und Zugangsdaten werden nicht angehängt.")
        if (editingEnabled && !busy) Picker("Produktversion für KI-Anfrage hinzufügen",
            listOf("Keine weitere Auswahl") + catalog.filter { it.id !in selectedIds }.map { "${it.name} · ${it.id}" },
            "Keine weitere Auswahl") { label ->
            catalog.firstOrNull { "${it.name} · ${it.id}" == label }?.let {
                if (selectedIds.size < 32) selectedIds = selectedIds + it.id
            }
        }
        selected.forEach { product ->
            Row {
                Checkbox(true, { selectedIds = selectedIds - product.id }, enabled = editingEnabled && !busy,
                    modifier = Modifier.testTag("recipe_ai_product_${product.id}"))
                Text("${product.name} · ${product.id}")
            }
        }
        if (selected.size != selectedIds.size) Button(onClick = { selectedIds = emptySet() }, enabled = !busy) {
            Text("Veraltete Produktauswahl entfernen")
        }
        }
        RecipeOptionalTools(mealContext != null, "Modell prüfen und einrichten · ${directState.mode.title}") {
            DirectRecipeAiControls(directModel, directState, editingEnabled && !busy)
        }
        if (prepared == null) DirectRecipeAiFeedback(directModel, directState)
        Button(enabled = editingEnabled && !busy && inputKey != null,
            modifier = Modifier.testTag("recipe_ai_prepare"), onClick = {
                try {
                    prepared = RecipeAiExchange.prepare(requireNotNull(input), "ai-" + UUID.randomUUID(), OffsetDateTime.now())
                    approved = false; reply = ""; error = null
                } catch (failure: IllegalArgumentException) { error = failure.message ?: "Anfrage nicht verfügbar." }
            }) { Text(if (mealContext == null) "KI-Anfrage lokal vorbereiten" else "Rezeptvorschlag vorbereiten") }
        if (wish.isNotBlank() && inputResult.isFailure) Text(inputResult.exceptionOrNull()?.message ?: "Vorgaben prüfen.",
            Modifier.testTag("recipe_ai_request_error"))
        prepared?.let { request ->
            val localNano = directState.mode != DirectRecipeMode.CLOUD
            if (localNano) {
                Text("Diesen Auftrag verarbeitet die gewählte Nano-Variante auf dem Gerät.")
                val nanoPrompt = if (directState.mode == DirectRecipeMode.NANO4_FAST) request.nano4FastPrompt else request.nanoPrompt
                RecipeOptionalTools(mealContext != null, "Anfragetext ansehen") {
                    OutlinedTextField(nanoPrompt, {}, readOnly = true,
                        modifier = Modifier.fillMaxWidth().testTag("recipe_ai_nano_prompt"),
                        label = { Text("Vorbereitete Nano-Anfrage prüfen") }, minLines = 4, maxLines = 10)
                }
            } else {
                ExternalRecipeAiPrompt(request.prompt, includesCloud = true)
            }
            DirectRecipeGenerationControls(directModel, directState, request, inputKey, editingEnabled && !busy) {
                directDestination = latestResponse
            }
            RecipeOptionalTools(mealContext != null, "Andere KI-App oder Antwortdatei") {
            if (localNano) ExternalRecipeAiPrompt(request.prompt, includesCloud = false)
            Row {
                Checkbox(approved, { approved = it }, enabled = editingEnabled && !busy,
                    modifier = Modifier.testTag("recipe_ai_export_approval"))
                Text("Ich möchte diesen geprüften Text über Android an die von mir gewählte App weitergeben.")
            }
            Button(enabled = editingEnabled && !busy && approved,
                modifier = Modifier.testTag("recipe_ai_share"), onClick = {
                    try {
                        RecipeAiExchange.requireSendable(request, latestKey, OffsetDateTime.now())
                        androidContext.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, request.prompt)
                        }, "Rezeptanfrage teilen"))
                        error = "Freigabeauswahl geöffnet. Das bestätigt weder eine Übertragung noch eine erzeugte Antwort."
                    } catch (_: IllegalArgumentException) {
                        approved = false
                        error = "Anfrage oder Kontext erneut prüfen und die KI-Anfrage neu vorbereiten."
                    } catch (_: Exception) { error = "Keine passende App zum Teilen verfügbar. Anfrage bleibt lokal." }
                }) { Text("Anfrage mit KI-App teilen") }
            Text("Lass die KI ausschließlich das Antwort-JSON liefern. Füge es unten ein oder wähle eine selbst gespeicherte UTF-8-JSON-Datei. Anfragenummer, Zeitpunkt, Portionen und Kontext müssen unverändert bleiben. Eine Antwort ist immer ein ungeprüfter Entwurf.")
            OutlinedTextField(reply, { if (it.length <= RecipeAiDocuments.MAX_BYTES && !busy) reply = it },
                enabled = editingEnabled && !busy, modifier = Modifier.fillMaxWidth().testTag("recipe_ai_reply"),
                label = { Text("Antwort-JSON der KI einfügen") }, minLines = 3, maxLines = 6)
            Button(enabled = editingEnabled && !busy && reply.isNotBlank(),
                modifier = Modifier.testTag("recipe_ai_inspect"), onClick = {
                    val raw = reply
                    pending = PendingRecipeReply(latestResponse,
                        "Antwort nicht übernommen. Nur gültiges v1-JSON zur aktuellen Anfrage ohne Markdown einfügen.") { raw }
                }) { Text("KI-Antwort lokal prüfen") }
            Button(enabled = editingEnabled && !busy && pendingDocumentId == null,
                modifier = Modifier.testTag("recipe_ai_open_document"), onClick = {
                    try {
                        pendingDocumentId = request.requestId
                        documentDestination = latestResponse
                        documentPicker.launch(arrayOf("application/json", "text/plain"))
                    } catch (_: Exception) {
                        pendingDocumentId = null
                        documentDestination = null
                        error = "Android-Dateiauswahl nicht verfügbar."
                    }
                }) { Text("KI-Antwortdatei auswählen") }
            }
        }
        if (busy) Text("KI-Antwort wird lokal geprüft.")
        error?.let { Text(it, Modifier.testTag("recipe_ai_result")) }
    }
}
@Composable
private fun ExternalRecipeAiPrompt(prompt: String, includesCloud: Boolean) {
    val handoff = if (includesCloud) "Genau dieser Text wird bei direkter Generierung oder beim Teilen übergeben."
        else "Genau dieser Text wird beim Teilen an die gewählte Android-App übergeben."
    Text("$handoff Rezeptwunsch und Ausschlüsse können persönliche Angaben enthalten. Für Cloud und Teilen gelten jeweils eigene ausdrückliche Freigaben. Keine Freigabe ist eine Rezept- oder Kaufbestätigung.")
    OutlinedTextField(prompt, {}, readOnly = true,
        modifier = Modifier.fillMaxWidth().testTag("recipe_ai_prompt"), label = { Text("Vorbereitete KI-Anfrage prüfen") },
        minLines = 4, maxLines = 10)
}
