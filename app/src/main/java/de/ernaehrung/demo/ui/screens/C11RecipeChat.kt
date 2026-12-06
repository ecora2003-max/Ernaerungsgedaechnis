package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.RestaurantMenu
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import de.ernaehrung.demo.ui.c09.design.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withStarted
import de.ernaehrung.demo.data.ai.GeminiCloudConsent
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as Gate
import de.ernaehrung.demo.data.integration.RecipeDraftV1Import
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import de.ernaehrung.demo.data.local.C11RecipePreferenceStore
import de.ernaehrung.demo.data.local.C11RecipePreferences
import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.local.ProductVersionEntity
import de.ernaehrung.demo.ui.DirectRecipeAiViewModel
import de.ernaehrung.demo.ui.DirectRecipeAiState
import de.ernaehrung.demo.ui.C11_RECIPE_MODEL
import de.ernaehrung.demo.data.ai.DirectModelStatus
import de.ernaehrung.demo.ui.Picker
import de.ernaehrung.demo.ui.Fold
import de.ernaehrung.demo.ui.RecipeTypedContext
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.design.GlassButton
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton
import de.ernaehrung.demo.ui.c09.recipes.RecipeOptionalTools
import de.ernaehrung.demo.ui.c09.recipes.c09RecipeWish
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.time.OffsetDateTime
import java.util.UUID

/** User-visible messages, never SavedState or a durable preference. Prior content is
 * included in a subsequent request only in the displayed, explicitly approved prompt. */
internal class C11RecipeChatSession {
    var turns by mutableStateOf<List<C11RecipeChatTurn>>(emptyList())
        private set
    var composer by mutableStateOf("")
    var selectedIds by mutableStateOf<Set<String>>(emptySet())
    var includeSoft by mutableStateOf(true)
    var useStock by mutableStateOf(true)
    var tool by mutableStateOf<C12RecipeTool?>(null)
    fun submit(turn: C11RecipeChatTurn) {
        if (turns.none { it.request.requestId == turn.request.requestId }) {
            turns = (turns + turn).takeLast(10)
        }
    }
    fun complete(id: String, result: C11RecipeChatResult) {
        turns = turns.map { if (it.request.requestId == id) it.copy(result = result) else it }
    }
    fun clear() { turns = emptyList(); composer = ""; selectedIds = emptySet() }
}

internal data class C11RecipeChatTurn(
    val userText: String, val wish: String, val request: RecipeAiExchange.Prepared,
    val result: C11RecipeChatResult? = null,
    val stockIncluded: Boolean = false, val wishesIncluded: Boolean = false
)

internal data class C11RecipeChatResult(
    val raw: String, val inspected: RecipeDraftV1Import.Imported, val verifiedModel: String?
)

internal enum class C11RecipeChatAction { SAVE, PLAN }
internal enum class C12RecipeTool { OPTIONS, KEY, CONTEXT, PRODUCTS, YIELD, IMPORT, CONSENT, REVIEW, CONFIRM }

/** Legacy tools remain available, but never occupy the visible chat transcript. */
@Composable
internal fun C12ChatAux(session: C11RecipeChatSession?, tool: C12RecipeTool, title: String,
    collapseLegacy: Boolean, content: @Composable () -> Unit) {
    if (session == null) RecipeOptionalTools(collapseLegacy, title, content)
    else if (session.tool == tool) C12FinderDialog(title, { session.tool = if (tool in setOf(C12RecipeTool.REVIEW, C12RecipeTool.CONFIRM)) null else C12RecipeTool.OPTIONS }) {
        content()
    }
}

private fun C11RecipePreferences.asWish(): String = listOfNotNull(
    likes.takeIf(String::isNotBlank)?.let { "Vorlieben: $it" },
    dislikes.takeIf(String::isNotBlank)?.let { "Nichtvorlieben: $it" },
    cuisine.takeIf(String::isNotBlank)?.let { "Küche: $it" },
    maxMinutes?.let { "Gewünschte Höchstdauer: $it Minuten" }
).joinToString("\n")

/** The next request contains actual inspected recipe fields, not fabricated chat text,
 * source approvals, or untrusted nutrition. Never silently shorten the user's message. */
internal fun c11ChatWish(userText: String, meal: C09MealContext?,
    previous: RecipeDraftV1Import.Imported?, softPreferences: String = ""): String {
    val wish = c09RecipeWish(userText.ifBlank { "Entwirf eine passende Mahlzeit." }, meal)
    val preferenceText = softPreferences.takeIf(String::isNotBlank)?.let {
        "\nFreiwillige Rezeptwünsche (bestätigte Ausschlüsse haben Vorrang; keine Eignungsnachweise):\n$it"
    }.orEmpty()
    val base = wish + preferenceText
    if (previous == null) return base
    // Keep at least a small part of the actual prior draft in a follow-up.
    if (base.length > 1_900) return base + "\nLetzter Rezeptentwurf zur Änderung (ungeprüft): " + previous.draft.title
    val draft = previous.draft
    val recipe = buildString {
        append("\nLetzter Rezeptentwurf zur Änderung (ungeprüft): ")
        append(draft.title); append(" · "); append(draft.portions); append(" Portionen.\n")
        draft.lines.forEach { append(it.label); append(": "); append(it.amount ?: "?"); append(" "); append(unitLabel(it.unit)); append("; ") }
        append("\nZubereitung: "); append(draft.steps)
    }
    val space = 2_000 - base.length
    if (recipe.length <= space) return base + recipe
    val suffix = " … (gekürzt)"
    return base + recipe.take((space - suffix.length).coerceAtLeast(0)).trimEnd() + suffix
}

private fun unitLabel(unit: Gate.UnitCode) = when (unit) {
    Gate.UnitCode.G -> "g"
    Gate.UnitCode.ML -> "ml"
    Gate.UnitCode.PIECE -> "Stück"
    Gate.UnitCode.PORTION -> "Portion"
}

@Composable
internal fun C11RecipeChatRecipeCard(
    result: RecipeDraftV1Import.Imported, verifiedModel: String?, active: Boolean,
    planLabel: String?, onAction: (C11RecipeChatAction) -> Unit
) {
    val draft = result.draft
    var details by remember(result.draftId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("c11_chat_recipe_card").c12Glass().padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            // No actual photo is present in imported v1 recipe data. A culinary
            // placeholder is deliberately not presented as a photo of the dish.
            Box(Modifier.size(100.dp).c12Glass(C12Sage, RoundedCornerShape(11.dp), raised = false),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.RestaurantMenu, "Kein Rezeptfoto vorhanden", Modifier.size(43.dp), tint = C12Forest)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(draft.title, color = C12Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("${draft.portions} Portionen · ${draft.lines.size} Zutaten", color = C12Ink, fontSize = 13.sp)
                Text(draft.lines.take(3).joinToString(" · ") { it.label }, fontSize = 13.sp, color = C12Muted)
                Box(Modifier.background(Color(0xFFFFEED7), CircleShape).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text("ⓘ  Vorrat noch prüfen", fontSize = 12.sp, color = Color(0xFF8A520F))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).c12Glass(raised = false).heightIn(min = 45.dp).testTag("c11_chat_recipe_view")
                .clickable(role = Role.Button) { details = !details }.padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.MenuBook, null, Modifier.size(21.dp), tint = C12Forest)
                Spacer(Modifier.width(6.dp))
                Text(if (details) "Einklappen" else "Rezept ansehen", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = C12Ink)
            }
            if (active) Row(Modifier.weight(1f).c12Glass(raised = false).heightIn(min = 45.dp).testTag("c11_chat_recipe_save")
                .clickable(role = Role.Button) { onAction(C11RecipeChatAction.SAVE) }.padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.BookmarkBorder, null, Modifier.size(22.dp), tint = C12Forest)
                Spacer(Modifier.width(6.dp))
                Text("Speichern", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = C12Ink)
            }
        }
        if (details) {
            Text("Zutaten", style = MaterialTheme.typography.titleMedium, color = C12Ink)
            draft.lines.forEach { line -> Text("${line.label} · ${line.amount?.let { "$it ${unitLabel(line.unit)}" } ?: "Menge unbekannt"}") }
            Text("Zubereitung", style = MaterialTheme.typography.titleMedium, color = C12Ink)
            Text(draft.steps)
            Text("KI-Entwurf: Mengen, Vorrat und Allergene vor der Übernahme prüfen.", style = MaterialTheme.typography.bodySmall)
            result.unverifiedWarnings.forEach { Text("Modellhinweis (ungeprüft): $it", style = MaterialTheme.typography.bodySmall) }
        }
        if (active && planLabel != null) C12PrimaryButton(planLabel, { onAction(C11RecipeChatAction.PLAN) },
            Modifier.testTag("c11_chat_recipe_plan"))
        else if (!active) Text("Früherer Entwurf · nur zum Ansehen", style = MaterialTheme.typography.bodySmall)
    }
}

/** Optional dependency injection for deterministic instrumented tests; default production
 * creates the real pinned client. A supplied view model must enforce the same fixed model. */
internal val LocalC11RecipeAiModel = staticCompositionLocalOf<DirectRecipeAiViewModel?> { null }

@Composable
private fun C11ModelConfiguration(model: DirectRecipeAiViewModel, state: DirectRecipeAiState, enabled: Boolean) {
    var apiKey by remember { mutableStateOf("") }
    Text("Gemini 3.5 Flash-Lite", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("c11_chat_fixed_model"))
    Text(C11_RECIPE_MODEL.removePrefix("models/"), style = MaterialTheme.typography.bodySmall)
    Text("Festes Cloud-Modell · kein automatischer Wechsel zu einem anderen Dienst oder Modell.")
    Text("Status: " + when (state.info.status) {
        DirectModelStatus.READY -> "Gemini 3.5 Flash-Lite bereit"
        DirectModelStatus.NOT_CHECKED -> "Noch nicht geprüft"
        else -> "Nicht verfügbar oder Prüfung erforderlich"
    }, Modifier.testTag("direct_ai_status"))
    state.info.modelName?.let { Text("API-Modellname: $it", Modifier.testTag("direct_ai_model_name")) }
    Text(if (state.keyConfigured) "Eigener Schlüssel geschützt lokal eingerichtet" else "Gemini API nicht eingerichtet")
    OutlinedTextField(apiKey, { if (it.length <= 512) apiKey = it }, label = { Text("Eigener Gemini-API-Schlüssel") },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        enabled = enabled && state.loaded, modifier = Modifier.fillMaxWidth().testTag("direct_ai_key"))
    GlassOutlinedButton({ model.saveKey(apiKey); apiKey = "" }, enabled = apiKey.isNotBlank() && enabled && state.loaded,
        modifier = Modifier.fillMaxWidth()) { Text("Schlüssel privat speichern") }
    GlassOutlinedButton(model::check, enabled = state.loaded && enabled && state.keyConfigured,
        modifier = Modifier.fillMaxWidth().testTag("direct_ai_check")) { Text("Gemini 3.5 Flash-Lite prüfen") }
    GlassOutlinedButton(model::clearConfiguration, enabled = state.loaded && enabled,
        modifier = Modifier.fillMaxWidth().testTag("direct_ai_forget")) { Text("Privaten Schlüssel entfernen") }
    Text("Die Modellprüfung sendet nur den Schlüssel zur API, noch keinen Rezeptwunsch. Rezepte und gewählten Kontext sendet die App ausschließlich nach deiner ausdrücklichen Freigabe. API-Kosten gemäß deinem eigenen Tarif sind möglich.",
        style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun C11RecipeChatPanel(
    catalog: List<ProductVersionEntity>, portions: Int?, restrictions: Set<String>,
    preferences: RecipeRequestPreferences?, flags: Gate.Flags, typedContext: RecipeTypedContext?,
    editingEnabled: Boolean, session: C11RecipeChatSession, meal: C09MealContext,
    onResponse: (String, RecipeDraftV1Import.Imported) -> Unit,
    onAction: (C11RecipeChatAction, String, RecipeDraftV1Import.Imported) -> Unit,
    onClear: () -> Unit, canPlan: Boolean, canReview: Boolean,
    providedDirectModel: DirectRecipeAiViewModel?, recheckForReply: (suspend () -> Boolean)?
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val factory = remember(context.applicationContext) { object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
            DirectRecipeAiViewModel(context.applicationContext, fixedC11Model = true) as T
    } }
    val model = providedDirectModel ?: LocalC11RecipeAiModel.current ?: viewModel<DirectRecipeAiViewModel>(key = "c11-flash-lite", factory = factory)
    require(model.fixedC11Model) { "C11 requires fixed Gemini 3.5 Flash-Lite" }
    val state by model.state.collectAsStateWithLifecycle()
    val chrome = LocalC12FinderChrome.current
    // Product selection is explicit and RAM-only across the two recipe tabs.
    val selectedIds = session.selectedIds
    var includeBudget by remember(preferences?.budgetCents) { mutableStateOf(false) }
    val includeSoft = session.includeSoft
    var softText by remember { mutableStateOf("") }
    var prepared by remember { mutableStateOf<C11RecipeChatTurn?>(null) }
    var approved by remember(prepared?.request?.requestId, state.binding) { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var verifying by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingC11Reply?>(null) }
    var destination by remember { mutableStateOf<((String, RecipeDraftV1Import.Imported) -> Unit)?>(null) }
    var selectedAction by remember { mutableStateOf<C11RecipeChatAction?>(null) }
    var actionDestination by remember { mutableStateOf<((C11RecipeChatAction, String, RecipeDraftV1Import.Imported) -> Unit)?>(null) }
    val products = catalog.filter { it.id in selectedIds }.sortedBy { it.id }
    fun input(wish: String): RecipeAiExchange.Input? = if (portions != null && preferences != null && products.size == selectedIds.size)
        RecipeAiExchange.Input(wish, portions, restrictions, preferences,
            products.map { RecipeAiExchange.Product(it.id, it.name, it.baseUnit.label) }, flags, typedContext, includeBudget)
        else null
    fun inputKey(wish: String): String? = runCatching { RecipeAiExchange.inputBinding(requireNotNull(input(wish))) }.getOrNull()
    val currentKey = prepared?.let { inputKey(it.wish) }
    val latestKey by rememberUpdatedState(currentKey)
    val latestPrepared by rememberUpdatedState(prepared)
    val latestEditing by rememberUpdatedState(editingEnabled)
    val latestResponse by rememberUpdatedState(onResponse)
    val latestInputKey by rememberUpdatedState<(String) -> String?>({ wish -> inputKey(wish) })
    val latestCanReview by rememberUpdatedState(canReview)
    val latestRecheck by rememberUpdatedState(recheckForReply)
    val busy = state.busy || verifying || pending != null || selectedAction != null
    val resultTurn = session.turns.lastOrNull { it.result != null }

    fun resetPrepared() {
        model.cancelRequest()
        prepared = null; destination = null; pending = null; selectedAction = null; actionDestination = null
        approved = false
    }
    // Changing independently bound inputs or the configured service revokes all approval.
    LaunchedEffect(currentKey, prepared?.request?.requestId) {
        if (prepared != null && currentKey != prepared?.request?.inputBinding) {
            resetPrepared()
            feedback = "Anfrage geändert. Erneut vorbereiten und freigeben."
        }
    }
    DisposableEffect(state.binding, editingEnabled) { onDispose { model.cancelRequest() } }

    fun markSubmitted(turn: C11RecipeChatTurn) {
        session.submit(turn)
        session.composer = ""
        chrome?.revealLatest()
    }
    fun generate(turn: C11RecipeChatTurn, cloudApproved: Boolean) {
        val current = model.state.value
        val binding = inputKey(turn.wish)
        if (!editingEnabled || !current.ready || binding != turn.request.inputBinding) return
        if (!cloudApproved || current.selectedCloudModel != C11_RECIPE_MODEL) return
        val consent = GeminiCloudConsent(turn.request.requestId, turn.request.inputBinding, current.revision,
            C11_RECIPE_MODEL, true)
        try {
            RecipeAiExchange.requireSendable(turn.request, binding, OffsetDateTime.now())
            destination = latestResponse
            markSubmitted(turn)
            feedback = null
            model.generate(turn.request, requireNotNull(binding), consent)
        } catch (_: IllegalArgumentException) {
            feedback = "Anfrage abgelaufen. Bitte neu vorbereiten."
        }
    }
    fun prepare() {
        if (!editingEnabled || busy) return
        val user = session.composer.trim().ifBlank { "Entwirf eine passende Mahlzeit." }
        try {
            val soft = if (includeSoft) C11RecipePreferenceStore(context).read().asWish() else ""
            // A changed persistent preference must be displayed again before transmission.
            softText = soft
            val wish = c11ChatWish(user, meal, resultTurn?.result?.inspected, soft)
            val request = RecipeAiExchange.prepare(requireNotNull(input(wish)) { "Portionen und Vorgaben prüfen." },
                "ai-" + UUID.randomUUID(), OffsetDateTime.now())
            val turn = C11RecipeChatTurn(user, wish, request, stockIncluded = flags.considerStock && typedContext != null,
                wishesIncluded = includeSoft && soft.isNotBlank())
            prepared = turn
            approved = false; feedback = null; selectedAction = null
            session.tool = C12RecipeTool.CONSENT
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: IllegalArgumentException) { feedback = failure.message ?: "Anfrage nicht verfügbar." }
        catch (_: Exception) { feedback = "Ausgewählte Vorlieben konnten nicht gelesen werden; keine Anfrage gesendet." }
    }

    val completion = state.completed
    LaunchedEffect(completion?.id) {
        completion?.let { done ->
            val turn = latestPrepared
            if (model.state.value.completed?.id != done.id) return@LaunchedEffect
            if (turn != null && latestEditing && latestKey == done.inputBinding &&
                turn.request.requestId == done.requestId && model.state.value.binding == done.configurationBinding) {
                destination?.let { pending = PendingC11Reply(turn, done.reply.verifiedModel, it) { done.reply.text } }
            }
            destination = null
            model.consume()
        }
    }
    LaunchedEffect(pending, lifecycle) {
        val reply = pending ?: return@LaunchedEffect
        val binding = latestKey ?: return@LaunchedEffect
        val configuration = state.binding
        fun current() = pending === reply && latestEditing && latestKey == binding &&
            latestPrepared?.request?.requestId == reply.turn.request.requestId && model.state.value.binding == configuration
        try {
            verifying = true
            val raw = reply.read()
            if (!current()) return@LaunchedEffect
            val checked = withContext(Dispatchers.Default) {
                RecipeAiExchange.inspectResponse(reply.turn.request, binding, raw, OffsetDateTime.now())
            }
            // Reverify typed Room provenance after any stop/start, just as the C10 exchange does.
            flow {
                val sourcesMatch = reply.turn.request.snapshotAt == null || (current() && latestRecheck?.invoke() == true)
                if (current()) {
                    RecipeAiExchange.requireSendable(reply.turn.request, latestKey, OffsetDateTime.now())
                    if (sourcesMatch) {
                        try {
                            reply.destination(raw, checked)
                        } catch (cancelled: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            feedback = "Antwort nicht übernommen. Der Entwurf wurde inzwischen geändert."
                            emit(Unit)
                            return@flow
                        }
                        session.submit(reply.turn)
                        session.complete(reply.turn.request.requestId, C11RecipeChatResult(raw, checked, reply.verifiedModel))
                        chrome?.revealLatest()
                        feedback = null
                        prepared = null
                        session.composer = ""
                    } else feedback = "Der lokale Kontext hat sich geändert. Neue Anfrage vorbereiten."
                }
                emit(Unit)
            }.flowWithLifecycle(lifecycle).firstOrNull()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            lifecycle.withStarted {
                if (current()) feedback = "Antwort nicht übernommen. Sie passt nicht zum aktuellen v1-Auftrag; keine Mengen, IDs oder Nährwerte wurden repariert."
            }
        } finally {
            verifying = false
            if (pending === reply) pending = null
        }
    }
    // Re-check the active latest draft every time the user wants to enter the save path.
    // After leaving this tab, context/selection may have changed; never inherit approval.
    val actionTurn = resultTurn
    LaunchedEffect(selectedAction, actionTurn?.request?.requestId) {
        val action = selectedAction ?: return@LaunchedEffect
        val actionCallback = actionDestination ?: return@LaunchedEffect
        val turn = actionTurn ?: return@LaunchedEffect
        val result = turn.result ?: return@LaunchedEffect
        try {
            verifying = true
            val binding = inputKey(turn.wish)
            RecipeAiExchange.requireSendable(turn.request, binding, OffsetDateTime.now())
            val checked = withContext(Dispatchers.Default) {
                RecipeAiExchange.inspectResponse(turn.request, requireNotNull(binding), result.raw, OffsetDateTime.now())
            }
            flow {
                val sourcesMatch = turn.request.snapshotAt == null || latestRecheck?.invoke() == true
                RecipeAiExchange.requireSendable(turn.request, latestInputKey(turn.wish), OffsetDateTime.now())
                if (latestEditing && latestCanReview && sourcesMatch && latestInputKey(turn.wish) == binding &&
                    session.turns.lastOrNull { it.result != null }?.request?.requestId == turn.request.requestId) {
                    actionCallback(action, result.raw, checked)
                    feedback = null
                } else feedback = "Kontext geändert. Bitte einen neuen Entwurf erzeugen."
                emit(Unit)
            }.flowWithLifecycle(lifecycle).firstOrNull()
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            feedback = "Der Rezeptentwurf wurde inzwischen geändert."
        } catch (_: Exception) { feedback = "Dieser Entwurf passt nicht mehr zur aktuellen Auswahl. Bitte erneut anfragen." }
        finally { verifying = false; selectedAction = null; actionDestination = null }
    }

    val contextReady = flags.considerStock && typedContext != null
    val statusText = when {
        resultTurn?.stockIncluded == true && resultTurn.wishesIncluded && contextReady && includeSoft ->
            "Vorrat & Vorlieben berücksichtigt"
        resultTurn?.stockIncluded == true && contextReady -> "Vorrat berücksichtigt"
        flags.considerStock && typedContext == null -> "Vorrat noch prüfen"
        contextReady && includeSoft -> "Vorrat & Vorlieben bereit"
        contextReady -> "Vorrat bereit"
        includeSoft -> "Vorlieben einbeziehen"
        else -> "Kontext freiwillig einbeziehen"
    }
    C12ChatStatusSlot {
        Row(Modifier.fillMaxWidth().c12Glass(raised = false).heightIn(min = 37.dp)
            .testTag("c12_chat_context_info").clickable(role = Role.Button) { session.tool = C12RecipeTool.OPTIONS }
            .padding(start = 11.dp, end = 9.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (contextReady) Icons.Filled.CheckCircle else Icons.Outlined.Info, null, Modifier.size(20.dp),
                tint = if (contextReady) Color(0xFF639A42) else C12Muted)
            Text(statusText, Modifier.weight(1f), fontSize = 13.sp, color = C12Ink)
            Icon(Icons.Outlined.Info, "Chat-Einstellungen", Modifier.size(20.dp), tint = C12Ink)
        }
    }

    if (session.tool == C12RecipeTool.OPTIONS) C12FinderDialog("Rezeptchat", { session.tool = null }) {
        Text("Gemini 3.5 Flash-Lite · fest eingestellt", color = C12Forest, style = MaterialTheme.typography.labelLarge)
        Text("Vorrat und Vorlieben werden lokal vorbereitet und erst nach deiner Bestätigung an Google übertragen. Allergene sind nicht automatisch geprüft.")
        Row(Modifier.fillMaxWidth().toggleable(includeSoft, enabled = editingEnabled && !busy, role = Role.Checkbox,
            onValueChange = { session.includeSoft = it; resetPrepared(); softText = "" })
            .testTag("c11_chat_include_preferences"), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(includeSoft, null); Text("Meine Rezeptvorlieben berücksichtigen")
        }
        Text("Vorlieben und Unverträglichkeiten verwaltest du unter Mehr → Vorlieben & Unverträglichkeiten.", style = MaterialTheme.typography.bodySmall)
        GlassOutlinedButton({ session.tool = C12RecipeTool.KEY }, Modifier.fillMaxWidth()) { Text("Gemini 3.5 Flash-Lite einrichten") }
        GlassOutlinedButton({ session.tool = C12RecipeTool.CONTEXT }, Modifier.fillMaxWidth()) { Text("Vorrat und weitere Kontextangaben") }
        GlassOutlinedButton({ session.tool = C12RecipeTool.PRODUCTS }, Modifier.fillMaxWidth()) { Text("Vorrat, weitere Zutaten und Budget teilen") }
        GlassOutlinedButton({ session.tool = C12RecipeTool.YIELD }, Modifier.fillMaxWidth()) { Text("Rezept-Ausbeute ändern") }
        GlassOutlinedButton({ session.tool = C12RecipeTool.IMPORT }, Modifier.fillMaxWidth()) { Text("JSON-Import und Offline-Vorschläge") }
        GlassOutlinedButton({
            resetPrepared(); session.clear(); session.selectedIds = emptySet(); includeBudget = false
            softText = ""; onClear(); feedback = null; session.tool = null
        }, Modifier.fillMaxWidth().testTag("c11_chat_clear"), enabled = editingEnabled && !busy) { Text("Neuer Chat") }
    }
    if (session.tool == C12RecipeTool.KEY) C12FinderDialog("Gemini 3.5 Flash-Lite", { session.tool = C12RecipeTool.OPTIONS }) {
        C11ModelConfiguration(model, state, editingEnabled && !busy)
        DirectRecipeAiFeedback(model, state)
    }
    if (session.tool == C12RecipeTool.PRODUCTS) C12FinderDialog("Zutaten und Budget", { session.tool = C12RecipeTool.OPTIONS }) {
        Text("Nur ausgewählte Produktversionen und ausdrücklich gewählter Kontext. Kein vollständiger Katalog, keine Bons oder Gesundheitsdaten.")
        val focusProduct = meal.productVersionId?.let { id -> catalog.singleOrNull { it.id == id } }
        if (focusProduct != null && focusProduct.id !in selectedIds)
            GlassOutlinedButton({ session.selectedIds = selectedIds + focusProduct.id; resetPrepared() },
                enabled = editingEnabled && !busy && selectedIds.size < 32,
                modifier = Modifier.testTag("c09_recipe_include_focus")) { Text("${focusProduct.name} in die KI-Anfrage aufnehmen") }
        if (editingEnabled && !busy) Picker("Produktversion für KI-Anfrage hinzufügen",
            listOf("Keine weitere Auswahl") + catalog.filter { it.id !in selectedIds }.map { "${it.name} · ${it.id}" },
            "Keine weitere Auswahl") { label ->
            catalog.firstOrNull { "${it.name} · ${it.id}" == label }?.let {
                if (selectedIds.size < 32) { session.selectedIds = selectedIds + it.id; resetPrepared() }
            }
        }
        products.forEach { product ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(true, { session.selectedIds = selectedIds - product.id; resetPrepared() }, enabled = editingEnabled && !busy,
                    modifier = Modifier.testTag("recipe_ai_product_${product.id}"))
                Text(product.name)
            }
        }
        if (products.size != selectedIds.size) GlassOutlinedButton({ session.selectedIds = emptySet(); resetPrepared() }, enabled = !busy) {
            Text("Veraltete Produktauswahl entfernen")
        }
        preferences?.budgetCents?.let { amount ->
            Row(Modifier.fillMaxWidth().testTag("recipe_ai_include_budget").toggleable(
                includeBudget, enabled = editingEnabled && !busy, role = Role.Checkbox,
                onValueChange = { includeBudget = it; resetPrepared() }), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(includeBudget, null); Text("Rezeptbudget von ${Money.format(amount)} teilen")
            }
        }
    }
    if (session.turns.isEmpty()) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Text("Was möchtest du kochen?", Modifier.c12Glass(raised = false).padding(horizontal = 14.dp, vertical = 11.dp),
            fontSize = 16.sp, color = C12Ink)
    }
    session.turns.forEach { turn -> key(turn.request.requestId) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Text(turn.userText, Modifier.widthIn(max = 320.dp).c12Glass(C12Sage, opacity = .72f)
                .testTag("c11_chat_user_message").padding(horizontal = 13.dp, vertical = 10.dp), color = C12Ink, fontSize = 15.sp)
        }
        turn.result?.let { result ->
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                Text("Wie wäre es damit?", Modifier.c12Glass().testTag("c11_chat_assistant_message")
                    .padding(horizontal = 13.dp, vertical = 10.dp), color = C12Ink, fontSize = 15.sp)
            }
            val current = turn === resultTurn && !busy && editingEnabled && canReview && prepared == null
            C11RecipeChatRecipeCard(result.inspected, result.verifiedModel, current,
                if (canPlan) if (meal.day == de.ernaehrung.demo.data.local.AppCalendar.today().toString()) "Heute einplanen" else "Für ${meal.day} einplanen" else null) {
                actionDestination = onAction
                selectedAction = it
            }
        }
        if (turn.result == null && turn.request.requestId != prepared?.request?.requestId)
            Text("Keine geprüfte Antwort erhalten.", style = MaterialTheme.typography.bodySmall, color = C12Muted)
    } }
    val currentTurn = prepared
    if (currentTurn != null && session.tool == C12RecipeTool.CONSENT) {
        val request = currentTurn.request
        C12FinderDialog("Rezept anfragen", {
            resetPrepared(); session.tool = null
        }) {
            Text("Dein Wunsch wird zusammen mit den ausgewählten Angaben an Gemini 3.5 Flash-Lite gesendet. Je nach Tarif können API-Kosten entstehen.",
                Modifier.testTag("c11_chat_cloud_consent"))
            Fold("Übermittelte Daten anzeigen") {
                OutlinedTextField(request.prompt, {}, readOnly = true,
                    modifier = Modifier.fillMaxWidth().testTag("recipe_ai_prompt"),
                    label = { Text("Vorbereitete KI-Anfrage") }, minLines = 4, maxLines = 8)
            }
            if (!state.ready) {
                Text("Gemini zuerst privat einrichten und prüfen.")
                GlassOutlinedButton({ resetPrepared(); session.tool = C12RecipeTool.KEY }, Modifier.fillMaxWidth()) { Text("Gemini einrichten") }
            }
            C12PrimaryButton("An Gemini senden", {
                if (!busy && editingEnabled) {
                    session.tool = null
                    generate(currentTurn, true)
                }
            }, Modifier.testTag("direct_ai_generate"),
                !busy && editingEnabled && state.ready && currentKey == request.inputBinding)
        }
    }
    if (busy) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp)
            Text(if (verifying || pending != null) "Rezept wird geprüft …" else "Gemini antwortet …", color = C12Muted, fontSize = 13.sp)
        }
        if (!state.configurationBusy && state.busy) TextButton({ resetPrepared(); feedback = "Anfrage abgebrochen." }) { Text("Abbrechen") }
    }
    val message = feedback ?: state.message?.takeUnless { it.startsWith("Antwort vom ausgewählten Modell erhalten") }
    message?.let {
        Text(it, Modifier.c12Glass(raised = false).testTag("recipe_ai_result").padding(12.dp), color = C12Muted,
            style = MaterialTheme.typography.bodySmall)
    }

    C12FinderSlot(header = false) {
        val composerKey = inputKey(c11ChatWish(session.composer.trim(), meal, resultTurn?.result?.inspected))
        Row(Modifier.fillMaxWidth().c12Glass(opacity = .86f).padding(start = 14.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BasicTextField(session.composer, { next ->
                if (next.length <= 1_600 && !busy && editingEnabled) {
                    if (prepared != null) resetPrepared()
                    session.composer = next
                }
            }, enabled = editingEnabled && !busy, modifier = Modifier.weight(1f).testTag("recipe_ai_wish"),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = C12Ink), cursorBrush = SolidColor(C12Forest),
                minLines = 1, maxLines = 4, decorationBox = { inner ->
                    Box(Modifier.padding(vertical = 8.dp)) {
                        if (session.composer.isBlank()) Text(if (resultTurn != null) "Rezept ändern …" else "Dein Rezeptwunsch …",
                            color = C12Muted, style = MaterialTheme.typography.bodyLarge)
                        inner()
                    }
                })
            val enabled = editingEnabled && !busy && portions != null && preferences != null &&
                session.composer.isNotBlank() && composerKey != null
            IconButton({ prepare() }, Modifier.size(43.dp).background(if (enabled) C12Forest else C12Forest.copy(alpha = .38f), CircleShape)
                .testTag("recipe_ai_prepare"), enabled = enabled) {
                Icon(Icons.Outlined.Send, "Rezeptwunsch senden", tint = Color.White, modifier = Modifier.size(23.dp))
            }
        }
    }
}
private class PendingC11Reply(
    val turn: C11RecipeChatTurn, val verifiedModel: String?,
    val destination: (String, RecipeDraftV1Import.Imported) -> Unit,
    val read: suspend () -> String
)
