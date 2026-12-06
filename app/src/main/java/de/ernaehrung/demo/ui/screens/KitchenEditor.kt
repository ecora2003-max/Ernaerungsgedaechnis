package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.design.WorkspaceButton as Button
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import de.ernaehrung.demo.ui.c09.design.C12FinderDialog
import de.ernaehrung.demo.ui.c09.design.GlassButton
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.recipes.C09RecipeWorkspace
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun KitchenEditor(state: LocalDataState, blocked: Boolean, key: String, model: LocalDataViewModel,
    onOpenStorageCapacity: ((String?) -> Unit)? = null, initialIngredient: RecipeIngredientTarget? = null,
    c09MealContext: C09MealContext? = null,
    onPlanRecipeWithContext: ((String, C09MealContext) -> Unit)? = null,
    onPlanPreparedWithContext: ((String, C09MealContext) -> Unit)? = null,
    c09KitchenStart: Boolean = false,
    onPlanRecipe: ((String) -> Unit)? = null) {
    val productionPrefill by model.productionPrefillState.collectAsStateWithLifecycle()
    if (LocalC09Enabled.current) {
        C09RecipeWorkspace(state, blocked, model, c09MealContext, initialIngredient != null,
            productionPrefill?.requestSequence,
            onPlanRecipeWithContext,
            onPlanPreparedWithContext,
            aiEditor = { meal, plan, chat ->
                RecipeSuggestions(state, blocked, model, meal, plan, chat)
            },
            manualEditor = { RecipeEditor(state, blocked, key, model, initialIngredient) },
            kitchen = {
                KitchenActuals(state, blocked, key, model, productionPrefill, onOpenStorageCapacity)
            }, c09KitchenStart = c09KitchenStart)
        return
    }
    Heading("Rezepte & tatsächliche Herstellung", "Kochen ist kein Essen.")
    Hint("Rezept speichern erzeugt keinen Bestand. Erst die bestätigte Herstellung entnimmt Zutaten und legt eine neue Fertigportionencharge an. Portionsnährwerte werden aus tatsächlichen Zutaten und Ausbeuten berechnet; Datenlücken bleiben sichtbar.", Sage)
    RecipeEditor(state, blocked, key, model, initialIngredient)
    RecipeSuggestions(state, blocked, model)
    KitchenActuals(state, blocked, key, model, productionPrefill, onOpenStorageCapacity)
    RecipeLibrary(state,blocked,model,onPlanRecipe)
}

@Composable
private fun RecipeSuggestions(state: LocalDataState, blocked: Boolean, model: LocalDataViewModel,
    mealContext: C09MealContext? = null, onPlanSaved: ((String) -> Unit)? = null,
    chatSession: C11RecipeChatSession? = null) {
    val draftConsent by model.recipeDraftConsentState.collectAsStateWithLifecycle()
    // Intent is deliberately RAM-only and bound to the exact reviewed digest and current meal.
    // Recipe persistence and plan persistence stay separate verified transactions.
    var planAfterSaveDigest by remember(mealContext) { mutableStateOf<String?>(null) }
    var planAfterSaveVersion by remember(mealContext) { mutableStateOf<String?>(null) }
    val latestPlan by rememberUpdatedState(onPlanSaved)
    LaunchedEffect(draftConsent, state.recipes, blocked, planAfterSaveDigest) {
        val digest = planAfterSaveDigest ?: return@LaunchedEffect
        if (draftConsent.recordedDigest != digest || (!draftConsent.busy && draftConsent.error != null)) {
            planAfterSaveDigest = null
            return@LaunchedEffect
        }
        val version = draftConsent.savedRecipeVersionId ?: return@LaunchedEffect
        if (!draftConsent.busy && !blocked && state.recipes.any { it.id == version } && planAfterSaveVersion != version) {
            planAfterSaveVersion = version
            planAfterSaveDigest = null
            latestPlan?.invoke(version)
        }
    }
    val recipeContext by model.recipeContextState.collectAsStateWithLifecycle()
    val personal by model.personalRestrictionState.collectAsStateWithLifecycle()
    val personalReady = personal.snapshot != null && !personal.readError
    if (personalReady && chatSession == null) {
        Text(if (personal.snapshot!!.tokens.isEmpty()) {
            if (mealContext == null) "Keine eigenen bestätigten Rezeptausschlüsse. Das ist kein Nachweis von Allergenfreiheit."
            else "Keine Ausschlüsse hinterlegt · Allergenfreiheit ungeprüft."
        } else "Eigene bestätigte Rezeptvorgaben: ${personal.snapshot!!.tokens.sorted().joinToString(", ")}",
            Modifier.testTag("recipe_personal_restrictions"))
    } else if (personal.readError) {
        Hint("Eigene Vorgaben gerade nicht lesbar. Vor einer neuen Rezeptprüfung erneut lesen.")
        OutlinedButton(model::retryPersonalRestrictions) { Text("Eigene Vorgaben neu lesen") }
    }
    RecipeDraftImportPanel(
        catalog = state.versions,
        mealContext = mealContext,
        chatSession = chatSession,
        canPlanChat = mealContext != null && onPlanSaved != null,
        editingEnabled = !draftConsent.busy && personalReady,
        personalRestrictions = personal.snapshot?.tokens.orEmpty(),
        personalRestrictionsBinding = personal.snapshot?.binding,
        personalRestrictionsReady = personalReady,
        recordedDigest = draftConsent.recordedDigest,
        contextState = recipeContext,
        onRequestContext = model::requestRecipeDraftContext,
        onClearContext = model::clearRecipeDraftContext,
        onInvalidate = { model.clearRecipeDraftConsent() },
        onDiscardPending = { model.discardPendingRecipeDraftConsent() },
        onReview = { json, request, facts, states ->
            model.prepareRecipeDraftConsent(json, request, facts, states)
        }
    )
    // This panel appears only after a separately host-reviewed draft was supplied
    // to the ViewModel. No untrusted generator output can activate it on its own.
    if (personalReady && (draftConsent.review != null || draftConsent.error != null || (chatSession?.tool == C12RecipeTool.CONFIRM && draftConsent.busy))) {
        val confirmationContent: @Composable () -> Unit = {
        Panel {
            draftConsent.previewNutrition?.let { nutrition ->
                Section("Nährwerte der geprüften Vorschau", "Je Soll-Portion aus den zugeordneten Produktversionen")
                NutrientLines(nutrition, "recipe_draft_preview")
                Fold("Weitere Nährwerte der Vorschau") {
                    NutrientLines(nutrition, "recipe_draft_preview", extra = true)
                }
                QualityNotes(nutrition)
                Text("Rezeptvorschau, keine tatsächliche Mahlzeit. Herstellung und Verzehr werden getrennt bestätigt.")
            }
            draftConsent.review?.let { review ->
                RecipeDraftDeviceCredentialReview(review,
                    sessionKey = draftConsent.sessionId,
                    operationKey = draftConsent.operationKey,
                    requestNonce = model::beginRecipeDraftCredentialAction,
                    resetVersion = draftConsent.attemptVersion,
                    actionEnabled = !draftConsent.busy && draftConsent.recordedDigest == null &&
                        draftConsent.sessionId != null && draftConsent.operationKey != null) { digest, renderedSessionId, proof ->
                    model.confirmRecipeDraftConsent(digest, renderedSessionId, proof)
                }
            }
            if (draftConsent.busy) CircularProgressIndicator()
            draftConsent.error?.let { Hint(it) }
            draftConsent.recordedDigest?.let { digest ->
                if (draftConsent.savedRecipeVersionId == null) {
                    Text("Rezeptvorschau ausdrücklich bestätigt und lokal protokolliert. Noch kein Rezept gespeichert.")
                    if (mealContext != null && onPlanSaved != null) {
                        GlassButton(
                            onClick = {
                                planAfterSaveDigest = digest
                                model.saveConfirmedRecipeDraft(digest)
                            },
                            enabled = !blocked && !draftConsent.busy,
                            modifier = Modifier.fillMaxWidth().testTag("c10_recipe_save_and_plan")
                        ) { Text("Rezept speichern und einplanen") }
                        GlassOutlinedButton(
                            onClick = {
                                planAfterSaveDigest = null
                                model.saveConfirmedRecipeDraft(digest)
                            },
                            enabled = !draftConsent.busy,
                            modifier = Modifier.fillMaxWidth().testTag("recipe_draft_save_confirmed")
                        ) { Text("Nur in Rezepte speichern") }
                    } else Button(
                        onClick = { model.saveConfirmedRecipeDraft(digest) },
                        enabled = !draftConsent.busy,
                        modifier = Modifier.testTag("recipe_draft_save_confirmed")
                    ) { Text("Geprüfte Rezeptversion jetzt speichern") }
                }
            }
            draftConsent.savedRecipeVersionId?.let { version ->
                Text(if (mealContext == null) "Rezeptversion lokal gespeichert: $version. Keine Herstellung oder Verzehrbuchung."
                    else "Rezept gespeichert. Herstellung und Verzehr wurden nicht gebucht.")
                if (mealContext != null && onPlanSaved != null) {
                    GlassButton({
                        planAfterSaveDigest = null
                        onPlanSaved(version)
                    }, enabled = !blocked && !draftConsent.busy && state.recipes.any { it.id == version },
                        modifier = Modifier.fillMaxWidth().testTag("c09_recipe_ai_plan_saved")) {
                        Text("Gespeichertes Rezept für den ${mealContext.day} einplanen")
                    }
                }
                Button(
                    onClick = { model.prepareProductionForSavedRecipe(version) },
                    enabled = !draftConsent.busy && state.recipes.any { it.id == version },
                    modifier = Modifier.testTag("recipe_production_prepare")
                ) { Text("Herstellung mit dieser Rezeptversion vorbereiten") }
            }
        }
        }
        if (chatSession == null) confirmationContent()
        else if (chatSession.tool == C12RecipeTool.CONFIRM) {
            C12FinderDialog("Rezept bestätigen", { if (!draftConsent.busy) chatSession.tool = C12RecipeTool.REVIEW }) {
                confirmationContent()
            }
        }
    }
}

@Composable
private fun KitchenActuals(state: LocalDataState, blocked: Boolean, key: String, model: LocalDataViewModel,
    productionPrefill: ProductionPrefillUiState?, onOpenStorageCapacity: ((String?) -> Unit)?) {
    if (state.recipes.isNotEmpty()) ProductionEditor(state, blocked, key, model, productionPrefill, onOpenStorageCapacity)
    // Consumption is a distinct user gesture and FoodStore transaction, never a side effect
    // of recipe save or production. Only released output batches are offered here.
    if (eligibleConsumptionBatches(state.batches, preparedOnly = true).isNotEmpty()) {
        ConsumptionEditor(state, blocked, key, model, preparedOnly = true)
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun RecipeEditor(state: LocalDataState, blocked: Boolean, key: String, model: LocalDataViewModel,
    initialIngredient: RecipeIngredientTarget?) {
    var recipeId by rememberSaveable { mutableStateOf("") }
    var expectedVersionId by rememberSaveable { mutableStateOf<String?>(null) }
    var mealPrep by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var portions by rememberSaveable { mutableStateOf("") }
    var portionWeight by rememberSaveable { mutableStateOf("") }
    var steps by rememberSaveable { mutableStateOf("") }
    var activeMinutes by rememberSaveable { mutableStateOf("") }
    var totalMinutes by rememberSaveable { mutableStateOf("") }
    var storageInstructions by rememberSaveable { mutableStateOf("") }
    var safetySource by rememberSaveable { mutableStateOf("") }
    var reason by rememberSaveable { mutableStateOf("") }
    var versions by rememberSaveable { mutableStateOf<List<String>>(listOf("")) }
    var quantities by rememberSaveable { mutableStateOf<List<String>>(listOf("")) }
    // A newly entered row has no measurement from the loaded recipe, even if its numbers match.
    var sourcePositions by rememberSaveable { mutableStateOf<List<Int?>>(listOf(null)) }
    var targetApplied by rememberSaveable { mutableStateOf(false) }
    var scrollToTarget by rememberSaveable { mutableStateOf(false) }
    val amountPosition = remember { BringIntoViewRequester() }
    fun loadRecipe(chosen: String) {
        recipeId = chosen
        val previous = state.recipes.find { it.recipeId == chosen }
        expectedVersionId = previous?.id
        mealPrep = previous?.mealPrep ?: false
        name = previous?.name.orEmpty(); portions = previous?.yieldPortions?.let(Amounts::format).orEmpty()
        portionWeight = previous?.portionWeightGrams?.let(Amounts::format).orEmpty()
        steps = previous?.steps.orEmpty(); reason = ""
        activeMinutes = previous?.activeMinutes?.toString().orEmpty()
        totalMinutes = previous?.totalMinutes?.toString().orEmpty()
        storageInstructions = previous?.storageInstructions.orEmpty(); safetySource = previous?.safetySource.orEmpty()
        val items = state.ingredients.filter { it.ingredient.recipeVersionId == previous?.id }
        versions = ArrayList(items.map { it.ingredient.productVersionId }.ifEmpty { listOf("") })
        quantities = ArrayList(items.map { it.ingredient.amount?.let(Amounts::format).orEmpty() }.ifEmpty { listOf("") })
        sourcePositions = ArrayList(items.map { it.ingredient.position }.ifEmpty { listOf(null) })
    }
    if (initialIngredient != null && !targetApplied) {
        val version = state.recipes.find { it.id == initialIngredient.recipeVersionId }
        val rows = state.ingredients.filter { it.ingredient.recipeVersionId == initialIngredient.recipeVersionId }
        if (version == null || rows.getOrNull(initialIngredient.position)?.ingredient?.position != initialIngredient.position ||
            rows.indices.any { rows[it].ingredient.position != it }) {
            Hint("Die Rezeptfassung mit dieser Zutatenposition ist gerade nicht zur Bearbeitung verfügbar. Bitte die Datenqualität erneut prüfen.")
            return
        }
        LaunchedEffect(initialIngredient) {
            loadRecipe(version.recipeId)
            targetApplied = true
            scrollToTarget = true
        }
    }
    val stale = recipeId.isNotEmpty() && (expectedVersionId == null ||
        state.recipes.find { it.recipeId == recipeId }?.id != expectedVersionId)
    Fold("Rezept speichern / neue Version", openRequest = initialIngredient?.recipeVersionId) {
        IdPicker("Rezept bearbeiten", listOf("" to "Neues Rezept") + state.recipes.map { it.recipeId to "${it.name} · v${it.revision}" }, recipeId,::loadRecipe)
        if (stale) {
            Hint("Rezeptfassung inzwischen geändert. Aktuelle Fassung neu laden; offene Änderungen werden dabei verworfen.")
            OutlinedButton({ loadRecipe(recipeId) },Modifier.testTag("recipe_editor_reload")) { Text("Aktuelle Rezeptfassung neu laden") }
        }
        Field("Rezeptname", name, { name = it }, modifier = Modifier.testTag("recipe_editor_name"))
        Field("Soll-Portionen des ganzen Rezepts", portions, { portions = it })
        Field("Gemessenes Gewicht pro Portion in g · optional", portionWeight, { portionWeight = it },
            modifier = Modifier.testTag("recipe_editor_portion_weight"))
        Check("Als Meal-Prep-Rezept kennzeichnen",mealPrep) { mealPrep = it }
        Text("Die Kennzeichnung ist keine Prüfung von Haltbarkeit, Lagerraum oder Eignung zum Einfrieren.")
        Text("Zeiten für den gesamten Rezeptansatz in ganzen Minuten. Leere Felder bleiben unbekannt; ausdrücklich 0 bleibt 0.")
        Field("Aktive Zubereitungszeit in Minuten · optional",activeMinutes,{ activeMinutes = it },modifier = Modifier.testTag("recipe_editor_active_minutes"))
        Field("Gesamte Zubereitungszeit in Minuten · optional",totalMinutes,{ totalMinutes = it },modifier = Modifier.testTag("recipe_editor_total_minutes"))
        Text("Zutaten für den gesamten Ansatz. Leere Mengen bleiben unbekannt.")
        versions.indices.forEach { position ->
            val product = state.versions.find { it.id == versions[position] }
            IdPicker("Artikelversion Zutat ${position + 1}", state.versions.map { it.id to "${it.name} · v${it.revision} · ${it.baseUnit.label} · ${it.id.take(8)}" }, versions[position]) { chosen ->
                if (versions[position] != chosen) {
                    sourcePositions = ArrayList(sourcePositions.mapIndexed { index, source -> if (index == position) null else source })
                }
                versions = ArrayList(versions).apply { this[position] = chosen }
            }
            val isTarget = initialIngredient != null && initialIngredient.position == position &&
                initialIngredient.recipeVersionId == expectedVersionId
            Field("Rezeptmenge Zutat ${position + 1} in ${product?.baseUnit?.label ?: "Basiseinheit"}", quantities[position],
                { text -> quantities = ArrayList(quantities).apply { this[position] = text } },
                modifier = if (isTarget) Modifier.bringIntoViewRequester(amountPosition) else Modifier)
            if (isTarget && scrollToTarget) LaunchedEffect(amountPosition) {
                withFrameNanos { }
                amountPosition.bringIntoView()
                scrollToTarget = false
            }
            if (versions.size > 1) Action("Zutat ${position + 1} entfernen", true) {
                versions = ArrayList(versions).apply { removeAt(position) }; quantities = ArrayList(quantities).apply { removeAt(position) }
                sourcePositions = ArrayList(sourcePositions.filterIndexed { index, _ -> index != position })
            }
        }
        Action("Weitere Rezeptzutat", true) {
            versions = ArrayList(versions).apply { add("") }; quantities = ArrayList(quantities).apply { add("") }
            sourcePositions = ArrayList(sourcePositions).apply { add(null) }
        }
        OutlinedTextField(steps, { steps = it }, Modifier.fillMaxWidth(), label = { Text("Zubereitungsschritte") }, minLines = 3)
        OutlinedTextField(storageInstructions,{ storageInstructions = it },Modifier.fillMaxWidth().testTag("recipe_editor_storage"),
            label = { Text("Aufbewahrungshinweise des Rezepts · optional") },minLines = 2)
        OutlinedTextField(safetySource,{ safetySource = it },Modifier.fillMaxWidth().testTag("recipe_editor_safety_source"),
            label = { Text("Quelle der Aufbewahrungs- und Haltbarkeitshinweise · optional") },minLines = 2)
        Text("Gespeicherte Hinweise sind keine aktuelle Freigabe von Lebensmitteln oder Lagerbedingungen. Fehlende Quelle bleibt unbekannt.")
        Field("Änderungsgrund des Rezepts", reason, { reason = it })
        SaveButton("Rezept lokal speichern", blocked || stale) {
            val recipeName = name; val yield = portions; val description = steps; val change = reason
            val prepFlag = mealPrep; val expected = expectedVersionId
            val activeText = activeMinutes; val totalText = totalMinutes
            val weightText = portionWeight
            val storageText = storageInstructions; val safetyText = safetySource
            val ingredients = versions.zip(quantities).toList(); val identity = recipeId.takeIf { it.isNotEmpty() }
            val origins = sourcePositions.toList()
            val previous = state.ingredients.map { it.ingredient }.filter { it.recipeVersionId == expected }
                .associateBy { it.position }
            val baseUnits = state.versions.associate { it.id to it.baseUnit }
            model.save(key) { saveRecipe(key, RecipeInput(recipeName, Amounts.parse(yield),
                ingredients.mapIndexed { position, (id, text) ->
                    val amount = text.takeIf(String::isNotBlank)?.let(Amounts::parse)
                    val evidence = origins.getOrNull(position)?.let(previous::get)?.takeIf {
                        it.productVersionId == id && it.amount == amount && it.unit == baseUnits[id]
                    }?.note
                    RecipeItemInput(id, amount, evidence)
                },
                description,storageText.takeIf(String::isNotBlank),safetyText.takeIf(String::isNotBlank),mealPrep = prepFlag,
                activeMinutes = optionalRecipeMinutes(activeText),totalMinutes = optionalRecipeMinutes(totalText),
                portionWeightGrams = weightText.takeIf(String::isNotBlank)?.let(Amounts::parse)), identity, change,expectedVersionId = expected) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProductionEditor(state: LocalDataState, blocked: Boolean, key: String, model: LocalDataViewModel,
    preselected: ProductionPrefillUiState?, onOpenStorageCapacity: ((String?) -> Unit)?) {
    var allocationMode by rememberSaveable { mutableStateOf("Chargen selbst eintragen") }
    var selected by rememberSaveable { mutableStateOf("") }
    var batches by rememberSaveable { mutableStateOf<List<String>>(listOf("")) }
    var quantities by rememberSaveable { mutableStateOf<List<String>>(listOf("")) }
    var portions by rememberSaveable { mutableStateOf("") }
    var location by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(AppCalendar.today().toString()) }
    var storageNote by rememberSaveable { mutableStateOf("") }
    var deviation by rememberSaveable { mutableStateOf("") }
    var useBy by rememberSaveable { mutableStateOf("") }
    // Each newly confirmed manufacturing event has its own physical checks.
    // Keep draft fields, never reuse a previous event's actual-action gestures.
    val locationFacts = state.locations.find { it.id == location }
    var checked by remember(key,selected,locationFacts) { mutableStateOf(false) }
    var released by remember(key,selected,locationFacts,date,useBy,portions) { mutableStateOf(false) }
    var confirmed by remember(key,selected,allocationMode,batches,quantities,portions,locationFacts,date,
        storageNote,deviation,useBy,checked,released) { mutableStateOf(false) }
    val capacityState by model.storageCapacity.collectAsStateWithLifecycle()
    var useCapacity by remember { mutableStateOf(false) }
    var outerVolume by remember { mutableStateOf("") }
    var capacityConfirmed by remember { mutableStateOf(false) }
    var capacityBasis by remember { mutableStateOf<String?>(null) }
    val capacityData = capacityState.snapshot
    val currentCapacity = capacityData?.history?.filter { it.locationId == location }?.maxByOrNull { it.revision }
    val freeCapacity = if (currentCapacity == null) null
        else capacityData.trustedFree(currentCapacity)
    val parsedOuterVolume = outerVolume.trim().toLongOrNull()?.takeIf { it >= 0L }
    var appliedPrefillSequence by remember { mutableStateOf<Int?>(null) }
    var scrolledPrefillSequence by remember { mutableStateOf<Int?>(null) }
    val recipePickerPosition = remember { BringIntoViewRequester() }
    LaunchedEffect(useCapacity, location, currentCapacity?.id, capacityState.readError, capacityData?.reversedOperationIds, capacityData?.locationHistory) {
        capacityBasis = if (useCapacity) currentCapacity?.id else null
        capacityConfirmed = false
        if (useCapacity) confirmed = false
    }
    LaunchedEffect(preselected?.requestSequence) {
        if (preselected != null && state.recipes.any { it.id == preselected.recipeVersionId }) {
            selected = preselected.recipeVersionId
            val count = state.ingredients.count { it.ingredient.recipeVersionId == selected }.coerceAtLeast(1)
            batches = ArrayList(List(count) { "" })
            quantities = ArrayList(List(count) { "" })
            portions = ""; location = ""; storageNote = ""; deviation = ""; useBy = ""
            checked = false; released = false; confirmed = false
            appliedPrefillSequence = preselected.requestSequence
            model.consumeProductionPrefill(preselected.requestSequence)
        }
    }
    Fold("Tatsächliche Herstellung buchen", openRequest = appliedPrefillSequence?.toString()) {
        val recipe = state.recipes.find { it.id == selected }
        val ingredients = state.ingredients.filter { it.ingredient.recipeVersionId == selected }
        val versions = ingredients.map { it.ingredient.productVersionId }.toSet()
        Box(Modifier.fillMaxWidth().bringIntoViewRequester(recipePickerPosition)) {
            IdPicker("Rezept für Herstellung", state.recipes.map { it.id to "${it.name} · v${it.revision}" }, selected) { chosen ->
                selected = chosen; confirmed = false
                val count = state.ingredients.count { it.ingredient.recipeVersionId == chosen }.coerceAtLeast(1)
                batches = ArrayList(List(count) { "" }); quantities = ArrayList(List(count) { "" })
            }
        }
        val requestSequence = appliedPrefillSequence
        LaunchedEffect(requestSequence) {
            if (requestSequence != null && requestSequence != scrolledPrefillSequence) {
                scrolledPrefillSequence = requestSequence
                withFrameNanos { }
                recipePickerPosition.bringIntoView()
            }
        }
        recipe?.let {
            Text("Rezeptbezug: ${Amounts.format(it.yieldPortions)} Soll-Portionen. Tatsächliche Mengen und Ausbeute separat eintragen.")
            RecipePreparationNotes(it,"production")
        }
        Field("Tatsächlich hergestellte Portionen", portions, { portions = it; confirmed = false },modifier = Modifier.testTag("production_portions_input"))
        Field("Herstellungsdatum JJJJ-MM-TT", date, { date = it; confirmed = false })
        WrappingChoices(listOf("Chargen selbst eintragen", "Chargen nach FEFO vorschlagen"), allocationMode, "production_source_") {
            allocationMode = it; confirmed = false
        }
        val asOf = AppCalendar.today().toString()
        val proposal = if (allocationMode == "Chargen nach FEFO vorschlagen") remember(
            recipe, ingredients, portions, state.versions, state.batches, state.locations, date, asOf
        ) {
            ProductionStockPreviews.build(recipe, ingredients.map { it.ingredient },
                portions.takeIf(String::isNotBlank)?.let { runCatching { Amounts.parse(it) }.getOrNull() },
                state.versions, state.batches, state.locations, date, asOf)
        } else null
        if (proposal != null) {
            Panel {
                Section("Chargenvorschlag für diese Herstellung", "Rezeptmengen exakt auf tatsächliche Portionen skaliert · noch keine Buchung")
                proposal.issue?.let { Text(it) }
                proposal.ingredients.forEach { ingredient ->
                    val name = state.versions.single { it.id == ingredient.versionId }.name
                    Text("$name: benötigt ${Amounts.format(ingredient.amount)} ${ingredient.unit.label}")
                    ingredient.stock.issue?.let { Text(it) }
                    ingredient.stock.allocations.forEach { allocation ->
                        val row = state.batches.single { it.batch.id == allocation.batchId }
                        Text("${Amounts.format(allocation.amount)} ${row.unit.label} · ${row.locationName} · ${row.batch.id}",
                            Modifier.testTag("production_fefo_${row.batch.id}"))
                    }
                    ingredient.stock.missing?.let {
                        Text("$name: nicht gedeckt ${Amounts.format(it)} ${ingredient.unit.label}",
                            Modifier.testTag("production_fefo_missing_${ingredient.versionId}"))
                    }
                    ingredient.stock.excluded.forEach { Text("${it.batchId}: ${it.reason.label}") }
                }
                Text("Nur übernehmen, wenn diese Mengen und Chargen tatsächlich verwendet wurden. Für abweichende Mengen die Chargen selbst eintragen. Änderungen erfordern eine neue Bestätigung.")
            }
        } else {
            val available = state.batches.filter { !it.originReversed && it.stockAmount > 0 && it.batch.versionId in versions }
            batches.indices.forEach { position ->
                val batch = state.batches.find { it.batch.id == batches[position] }
                IdPicker("Zutatencharge ${position + 1}", available.map { it.batch.id to "${it.productName} · ${it.locationName} · ${Amounts.format(it.stockAmount)} ${it.unit.label} · ${it.batch.id.take(8)}" }, batches[position]) { chosen ->
                    batches = ArrayList(batches).apply { this[position] = chosen }; confirmed = false
                }
                Field("Tatsächliche Zutatmenge ${position + 1} in ${batch?.unit?.label ?: "Basiseinheit"}", quantities[position], { text -> quantities = ArrayList(quantities).apply { this[position] = text }; confirmed = false })
                if (batches.size > 1) Action("Chargenzeile ${position + 1} entfernen", true) {
                    batches = ArrayList(batches).apply { removeAt(position) }; quantities = ArrayList(quantities).apply { removeAt(position) }; confirmed = false
                }
            }
            Action("Weitere Zutatencharge", true) { batches = ArrayList(batches).apply { add("") }; quantities = ArrayList(quantities).apply { add("") }; confirmed = false }
        }
        IdPicker("Fertigportionen lagern in", state.locations.filter { it.confirmed }.map { it.id to it.name }, location) { location = it; confirmed = false; checked = false }
        Check("Platz, Behälter und geeignete Lagerbedingungen tatsächlich geprüft", checked) { checked = it; confirmed = false }
        if (onOpenStorageCapacity != null) OutlinedButton({ onOpenStorageCapacity(location.takeIf { it.isNotBlank() }) },
            enabled = !blocked, modifier = Modifier.testTag("production_open_capacity")) { Text("Lagerkapazität vor Ort prüfen") }
        Check("Herstellung an strukturierte physische Kapazitätsprüfung binden", useCapacity) {
            useCapacity = it; capacityConfirmed = false; confirmed = false
        }
        if (useCapacity) {
            Text("Freier Platz der aktuellen Prüfgrundlage: ${freeCapacity?.let { "$it ml" } ?: "unbekannt"}",
                Modifier.testTag("production_capacity_free"))
            if (capacityState.readError) Text("Kapazitätsangaben nicht lesbar; strukturierte Herstellung bleibt gesperrt.")
            if (currentCapacity == null) Text("Zuerst für diesen tatsächlich vorhandenen Lagerort eine physische Kapazitätsprüfung speichern.")
            Field("Zusätzliches Behälter-Außenvolumen · ganze ml", outerVolume, {
                outerVolume = it; capacityConfirmed = false; confirmed = false
            }, modifier = Modifier.testTag("production_capacity_volume"))
            Text("Leer bleibt unbekannt. 0 ist erlaubt, wenn bereits im belegten Platz enthaltene Behälter weiterverwendet werden. Keine Umrechnung aus Lebensmittelmasse oder Portionszahl.")
            Check("Diese Kapazitätsfassung aktuell vor Ort geprüft und zusätzliches Außenvolumen bestätigen", capacityConfirmed) {
                capacityConfirmed = it; confirmed = false
            }
            if (freeCapacity != null && parsedOuterVolume != null && parsedOuterVolume > freeCapacity)
                Text("Zusätzliche Behälter überschreiten den bestätigten freien Platz.")
        } else Text("Keine rechnerische Kapazitätsbindung gewählt. Tatsächlich verfügbaren Platz, Behälter und geeignete Bedingungen selbst prüfen und beschreiben; unbekannter Platz wird nicht als frei berechnet.")
        Field("Geprüfte Lagerbedingungen und Platz beschreiben", storageNote, { storageNote = it; confirmed = false },modifier = Modifier.testTag("production_storage_note_input"))
        Field("Abweichungen von Rezeptmengen oder Ausbeute · falls nötig", deviation, { deviation = it; confirmed = false })
        Field("Verbrauchsdatum der Portionen · optional", useBy, { useBy = it; confirmed = false })
        Check("Fertigportionen für diesen Test ausdrücklich freigeben", released) { released = it; confirmed = false }
        Hint("Unbekannte Haltbarkeit wird nicht berechnet. Keine automatische Sicherheitsfreigabe. Nährwerte entstehen aus den tatsächlich verwendeten Chargen; fehlende Werte bleiben offen.")
        var proposalApproved by remember(proposal?.digest, allocationMode, selected, portions, date,
            location, checked, storageNote, deviation, useBy, released, key) { mutableStateOf(false) }
        val acceptedProposal = confirmed && (proposal == null || proposal.complete && proposalApproved)
        if (proposal == null || proposal.complete) {
            Check("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen", acceptedProposal) {
                confirmed = it
                if (proposal != null) proposalApproved = it
            }
        }
        val capacityReady = !useCapacity || (!capacityState.readError && currentCapacity != null &&
            currentCapacity.id == capacityBasis && freeCapacity != null && parsedOuterVolume != null &&
            parsedOuterVolume <= freeCapacity && capacityConfirmed)
        SaveButton("Herstellung buchen", blocked || selected.isEmpty() || proposal != null && !proposal.complete || !capacityReady) {
            val recipeVersion = selected; val yield = portions; val day = date; val target = location
            val inputs = batches.zip(quantities).toList(); val storage = storageNote; val deviations = deviation.takeIf { it.isNotBlank() }
            val conditions = checked
            // Read confirmation state at this gesture, not an earlier composition.
            val accepted = confirmed && (proposal == null || proposal.complete && proposalApproved) && (!useCapacity || capacityConfirmed)
            val release = if (released) ReleaseStatus.RELEASED else ReleaseStatus.UNCHECKED
            val expiry = useBy.takeIf { it.isNotBlank() }
            val stockProposal = proposal
            val bindCapacity = useCapacity; val basisToUse = capacityBasis
            val volumeToUse = parsedOuterVolume; val spaceConfirmed = capacityConfirmed
            model.save(key) {
                val capacityProof = if (bindCapacity) ProductionCapacityEvidence(
                    requireNotNull(basisToUse) { "Kapazitätsfassung zuerst prüfen." },
                    requireNotNull(volumeToUse) { "Zusätzliches Außenvolumen zuerst prüfen." }, spaceConfirmed) else null
                val allocations = if (stockProposal == null) inputs.map { (id, amount) -> Allocation(id, Amounts.parse(amount)) }
                    else {
                        require(stockProposal.complete) { "Chargenvorschlag unvollständig. Tatsächliche Zutaten prüfen." }
                        stockProposal.allocations.map { Allocation(it.batchId, it.amount) }
                    }
                produce(key, ProductionInput(recipeVersion, Amounts.parse(yield), allocations,
                    target, day, conditions, storage, release, deviations, useBy = expiry, capacityEvidence = capacityProof), accepted)
            }
        }
    }
}
