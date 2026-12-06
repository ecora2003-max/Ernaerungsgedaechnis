package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.stock.C09CatalogProduct
import de.ernaehrung.demo.ui.c09.stock.C10StockWorkspace
import de.ernaehrung.demo.ui.c09.stock.StockDateField
import de.ernaehrung.demo.ui.c09.design.GlassDialog
import de.ernaehrung.demo.ui.c09.design.PrototypeCard
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton
import de.ernaehrung.demo.ui.c09.design.GlassFilterChip
import de.ernaehrung.demo.ui.c09.design.GlassButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton
import java.util.UUID

@Composable
fun LocalDataScreen(initialSection: String = "Katalog", initialRecognitionMode: String = "Barcode & Produkt") {
    val model = rememberLocalDataViewModel()
    LocalDataContent(model, initialSection, initialRecognitionMode)
}

/** One Activity-owned instance can connect the actual primary navigation. */
@Composable
internal fun rememberLocalDataViewModel(): LocalDataViewModel {
    val context = LocalContext.current.applicationContext
    val factory = remember(context) { object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = LocalDataViewModel(
            FoodStore(FoodDatabase.localSandbox(context)),
            pendingKeyStore = PrivateRecipeDraftPendingKeyStore(context),
            personalIntentCacheInvalidator = {
                PrivateRecipeDraftEncryptedImportCheckpoint(context).discard()
                PrivateRecipeDraftEncryptedEvidenceCheckpoint(context).discard()
            }
        ) as T
    } }
    val model: LocalDataViewModel = viewModel(factory = factory)
    return model
}

/** Shared actual editors for the primary workspace and the explicit design tour. */
@Composable
fun LocalDataContent(model: LocalDataViewModel, initialSection: String = "Katalog", initialRecognitionMode: String = "Barcode & Produkt",
    showSectionNavigation: Boolean = true, onOpenPurchases: (() -> Unit)? = null, initialCatalogQuery: String = "",
    onOpenBatchReview: ((String) -> Unit)? = null, onOpenStorageCapacity: ((String?) -> Unit)? = null,
    recognitionModeState: MutableState<String>? = null,onOpenPlanning: (() -> Unit)? = null,
    onOpenShopping: (() -> Unit)? = null,onOpenStockHistory: ((String) -> Unit)? = null,
    initialHistoryBatchId: String? = null, initialIngredient: RecipeIngredientTarget? = null,
    onFindMeal: ((C09MealContext) -> Unit)? = null, c09MealContext: C09MealContext? = null,
    onPlanRecipeWithContext: ((String, C09MealContext) -> Unit)? = null,
    onPlanPreparedWithContext: ((String, C09MealContext) -> Unit)? = null,
    onFindRecipe: ((String) -> Unit)? = null, onOpenScanner: (() -> Unit)? = null,
    onOpenOffers: ((String?) -> Unit)? = null,
    onOpenKitchen: (() -> Unit)? = null, c09KitchenStart: Boolean = false) {
    val state by model.state.collectAsStateWithLifecycle()
    val save by model.saveState.collectAsStateWithLifecycle()
    var mode by rememberSaveable { mutableStateOf(initialSection) }
    var catalogQuery by rememberSaveable(initialCatalogQuery) { mutableStateOf(initialCatalogQuery) }
    var operationId by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    // Navigation state belongs above loading/error returns and outside the
    // disposable recognition editor. The primary workspace supplies its one
    // Activity-restored owner; the design tour keeps the same lifetime here.
    val localRecognitionMode = rememberSaveable { mutableStateOf(initialRecognitionMode) }
    val recognitionMode = recognitionModeState ?: localRecognitionMode
    val blocked = save.busy || save.succeeded

    val c09 = LocalC09Enabled.current && !showSectionNavigation
    if (!c09) {
    Heading(if (showSectionNavigation) "Lokaler Testbereich" else mode, "Produkte und tatsächliche Ereignisse lokal speichern")
    Hint(if (showSectionNavigation)
        "Nur Testdaten eingeben. Diese Daten bleiben auf diesem Gerät und nach App-Neustart erhalten. Die übrigen Ansichten des Rundgangs zeigen feste Demodaten. Keine Verbindung zu Sheets oder persönlichen Daten."
        else "Entwicklungsversion: nur Testdaten eingeben. Sie bleiben auf diesem Gerät und nach App-Neustart erhalten. Keine Verbindung zu Sheets oder persönlichen Daten.", Sage)
    }
    state.error?.let { Hint(it); return }
    if (state.loading) { CircularProgressIndicator(); return }
    fun startOperation() {
        if (!model.saveState.value.busy) {
            operationId = UUID.randomUUID().toString()
            model.newOperation()
        }
    }
    // C10 does not expose database references or test-operation lifecycle as a task.
    // Keep an explicit boundary for repeat writes and rotate the key only after
    // a completed task is acknowledged, not when a composable recomposes.
    save.message?.let { message ->
        Hint(if (c09) {
            if (save.succeeded) "Gespeichert." else message.substringBefore("\nVorgang:")
        } else message, if (save.succeeded) Sage else Amber)
    }
    // If a task was left during a pending save, a subsequent screen can
    // acknowledge the completed result without resubmitting the old request.
    if (save.succeeded && (!c09 || mode != "Erkennung" ||
        recognitionMode.value == "Aliase" || save.operationId != operationId)) {
        Action(if (c09) "Fertig" else "Neuen Vorgang beginnen", true,
            if (c09) "c10_finish_operation" else "Neuen Vorgang beginnen") { startOperation() }
    }
    if (showSectionNavigation) LocalSections(mode) { mode = it }

    key(if (c09 && mode !in setOf("Lager", "Erkennung")) operationId else mode) {
    when (mode) {
        "Katalog" -> {
            Text("${state.catalog.size} gespeicherte Produkte · unabhängig vom Bestand")
            Field("Lokalen Produktkatalog durchsuchen", catalogQuery, { catalogQuery = it }, modifier = Modifier.testTag("catalog_search"))
            if (c09) {
                var productDialog by rememberSaveable { mutableStateOf(false) }
                GlassOutlinedButton({ productDialog = true }, Modifier.fillMaxWidth().testTag("c10_catalog_add"), enabled = !blocked) {
                    Text("Produkt hinzufügen oder bearbeiten")
                }
                if (productDialog) {
                    LaunchedEffect(save.succeeded, save.operationId) {
                        if (save.succeeded && model.consumeC10Success(operationId)) {
                            productDialog = false
                            startOperation()
                        }
                    }
                    GlassDialog(onDismissRequest = { if (!save.busy) productDialog = false },
                        properties = DialogProperties(dismissOnBackPress = !save.busy, dismissOnClickOutside = !save.busy)) {
                        PrototypeCard {
                            Text("Produkt erfassen", style = MaterialTheme.typography.titleLarge)
                            Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ProductEditor(state, blocked, operationId, model, flat = true)
                                if (!save.succeeded && save.operationId == operationId) save.message?.let {
                                    Hint(it.substringBefore("\nVorgang:"))
                                }
                            }
                            GlassOutlinedButton({ productDialog = false }, Modifier.fillMaxWidth(), enabled = !save.busy) { Text("Schließen") }
                        }
                    }
                }
            } else ProductEditor(state, blocked, operationId, model)
            if (state.catalog.isEmpty()) Hint("Noch keine Produkte gespeichert. Der Katalog startet bewusst leer.", Sage)
            val filtered = state.catalog.filter { row -> listOfNotNull(row.version.name, row.version.brand, row.version.barcode,
                row.version.category, row.version.productId).joinToString(" ").contains(catalogQuery.trim(), ignoreCase = true) }
            if (catalogQuery.isNotBlank() && filtered.isEmpty()) Text("Keine passenden Produkte im lokalen Katalog.")
            filtered.forEach { row ->
                if (c09) C09CatalogProduct(row, state.batches, onFindRecipe) else Panel {
                    Section(row.version.name, "Version ${row.version.revision} · ${row.version.brand ?: "Marke unbekannt"}")
                    KV("Physischer Bestand", "${Amounts.format(row.stockAmount)} ${row.version.baseUnit.label}")
                    KV("Energie", row.version.energyKcal?.let { "$it kcal" } ?: "Unbekannt")
                    KV("Nährwertbasis", "${Amounts.format(row.version.nutritionBasis)} ${row.version.baseUnit.label}")
                    KV("Qualität / Quelle", "${row.version.quality.label} / ${row.version.source.label}")
                    row.version.barcode?.let { KV("Produktbarcode", it) }
                    if (row.version.ingredients != null || row.version.allergens != null) Fold("Zutaten / Allergene ${row.version.id.take(8)}") {
                        KV("Zutaten laut Quelle", row.version.ingredients ?: "Unbekannt")
                        KV("Allergene laut Quelle", row.version.allergens ?: "Unbekannt")
                        Text("Keine automatische Allergie- oder Lebensmittelfreigabe.")
                    }
                    Text("Produkt: ${row.version.productId}\nVersion: ${row.version.id}", style = MaterialTheme.typography.labelSmall)
                    Text("Speichern oder Korrigieren erzeugt keinen Zugang.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        "Lager" -> {
            if (c09) {
                C10StockWorkspace(state, blocked, operationId, model,
                    onOpenBatchReview, onOpenStockHistory, onFindRecipe, onOpenScanner,
                    onOpenStorageCapacity, onStartOperation = ::startOperation)
            } else {
                if (onOpenStorageCapacity != null) WorkspaceOutlinedButton({ onOpenStorageCapacity(null) },
                    Modifier.testTag("stock_open_capacity")) { Text("Lagerorte & Kapazität prüfen") }
                LocationEditor(blocked, operationId, model)
                if (state.locations.isNotEmpty() && state.catalog.isNotEmpty()) ReceiptEditor(state, blocked, operationId, model)
                else Hint("Für einen Zugang zuerst ein Produkt im Katalog und einen bestätigten Lagerort anlegen.", Sage)
                StockOverviewScreen(state,onOpenBatchReview,onOpenStockHistory)
                if (state.batches.any { it.stockAmount > 0 }) ConsumptionEditor(state, blocked, operationId, model)
                StockEventEditor(state, blocked, operationId, model)
            }
        }
        "Ernährung" -> NutritionScreen(state, blocked, operationId, model, onOpenKitchen = onOpenKitchen)
        "Planung" -> LocalPlanningScreen(state, blocked, operationId, model, onOpenStorageCapacity, onFindMeal = onFindMeal) { first,last ->
            if (model.prepareShoppingForPlanning(first,last)) {
                if (onOpenShopping != null) onOpenShopping() else mode = "Einkauf"
            }
        }
        "Einkauf" -> {
            fun openPurchase() {
                if (onOpenPurchases != null) onOpenPurchases() else mode = "Käufe"
            }
            LocalShoppingScreen(state, blocked, operationId, model, onOpenOffers = onOpenOffers, onOpenScanner = onOpenScanner,
                onOpenPlan = onOpenPlanning, onOpenPurchases = onOpenPurchases,
                onOpenManualPurchase = { id -> if (model.prepareManualPurchase(id)) openPurchase() }) { line, scope ->
                if (model.preparePurchaseForShopping(line.need.versionId, scope, line.snapshot)) openPurchase()
            }
        }
        "Käufe" -> LocalPurchaseScreen(state, blocked, operationId, model)
        "Erkennung" -> LocalRecognitionScreen(state, blocked, operationId, model, recognitionMode.value,
            onModeChange = { recognitionMode.value = it }, onStartOperation = ::startOperation) {
            if (onOpenPurchases != null) onOpenPurchases() else mode = "Käufe"
        }
        "Küche" -> KitchenEditor(state, blocked, operationId, model, onOpenStorageCapacity, initialIngredient,
            c09MealContext, onPlanRecipeWithContext, onPlanPreparedWithContext, c09KitchenStart = c09KitchenStart) { recipeVersionId ->
            if (model.prepareRecipePlanDraft(recipeVersionId)) {
                if (onOpenPlanning != null) onOpenPlanning() else mode = "Planung"
            }
        }
        "Chronik" -> StockHistoryScreen(state,blocked,operationId,model,initialHistoryBatchId)
    }
    }
}

@Composable
private fun LocalSections(selected: String, onSelect: (String) -> Unit) =
    WrappingChoices(listOf("Katalog", "Lager", "Ernährung", "Küche", "Planung", "Einkauf", "Käufe", "Erkennung", "Chronik"), selected, "local_section_", onSelect)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WrappingChoices(options: List<String>, selected: String, tagPrefix: String, onSelect: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { section ->
            if (LocalC09Enabled.current) GlassFilterChip(selected == section, { onSelect(section) }, label = { Text(section) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("$tagPrefix$section"))
            else FilterChip(selected == section, { onSelect(section) }, label = { Text(section) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("$tagPrefix$section"),
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Forest, selectedLabelColor = Color.White))
        }
    }
}

@Composable
internal fun ProductEditor(state: LocalDataState, busy: Boolean, operationId: String, model: LocalDataViewModel,
    flat: Boolean = false, initialVersionId: String? = null) {
    val initial = state.catalog.singleOrNull { it.version.id == initialVersionId }?.version
    var selected by rememberSaveable(initialVersionId) { mutableStateOf(initial?.productId.orEmpty()) }
    var selectedVersion by rememberSaveable(initialVersionId) { mutableStateOf(initial?.id.orEmpty()) }
    var name by rememberSaveable(initialVersionId) { mutableStateOf(initial?.name.orEmpty()) }
    var brand by rememberSaveable(initialVersionId) { mutableStateOf(initial?.brand.orEmpty()) }
    var unitName by rememberSaveable(initialVersionId) { mutableStateOf((initial?.baseUnit ?: BaseUnit.GRAM).name) }
    var nutrientTexts by rememberSaveable(initialVersionId) { mutableStateOf<List<String>>(Nutrient.entries.map { initial?.nutrient(it)?.toString()?.replace('.', ',').orEmpty() }) }
    var reason by rememberSaveable { mutableStateOf("") }
    ContextEditor("Produkt speichern / neue Version", flat) {
        fun select(row: CatalogRow?) {
            selected = row?.version?.productId.orEmpty(); name = row?.version?.name.orEmpty()
            selectedVersion = row?.version?.id.orEmpty()
            brand = row?.version?.brand.orEmpty(); unitName = (row?.version?.baseUnit ?: BaseUnit.GRAM).name
            nutrientTexts = Nutrient.entries.map { nutrient -> row?.version?.nutrient(nutrient)?.toString()?.replace('.', ',').orEmpty() }
            reason = ""
        }
        if (flat) {
            IdPicker("Produkt", listOf("" to "Neues Produkt") + state.catalog.map { row ->
                row.version.productId to listOfNotNull(row.version.name, row.version.brand, "v${row.version.revision}").joinToString(" · ")
            }, selected) { id -> select(state.catalog.singleOrNull { it.version.productId == id }) }
        } else Picker("Produkt", listOf("Neues Produkt") + state.catalog.map { it.version.name + " · " + it.version.productId },
            state.catalog.find { it.version.productId == selected }?.version?.name ?: "Neues Produkt") { choice ->
            select(state.catalog.find { it.version.name + " · " + it.version.productId == choice })
        }
        Field("Produktname · lokal", name, { name = it })
        Field("Marke · optional", brand, { brand = it })
        if (selected.isEmpty()) Picker("Basiseinheit", BaseUnit.entries.map { it.label }, BaseUnit.valueOf(unitName).label) { label -> unitName = BaseUnit.entries.first { it.label == label }.name }
        val unit = BaseUnit.valueOf(unitName)
        val previous = state.versions.find { it.id == selectedVersion }
        val stale = selected.isNotEmpty() && (previous == null || state.catalog.find { it.version.productId == selected }?.version?.id != selectedVersion)
        if (stale) Hint("Produktfassung inzwischen geändert. Aktuelle Fassung erneut auswählen und Angaben prüfen.")
        val basis = previous?.nutritionBasis ?: if (unit == BaseUnit.PORTION) 1000L else 100_000L
        Text("Nährwerte je ${Amounts.format(basis)} ${unit.label}. Leer bedeutet unbekannt, 0 bedeutet bekannte Null.")
        Nutrient.entries.take(5).forEach { nutrient ->
            Field("${nutrient.label} in ${nutrient.unit} · optional", nutrientTexts[nutrient.ordinal], { text ->
                nutrientTexts = nutrientTexts.toMutableList().apply { this[nutrient.ordinal] = text }
            }, modifier = Modifier.testTag("catalog_nutrient_${nutrient.name}"))
        }
        Fold("Weitere Produktnährstoffe") {
            Nutrient.entries.drop(5).forEach { nutrient ->
                Field("${nutrient.label} in ${nutrient.unit} · optional", nutrientTexts[nutrient.ordinal], { text ->
                    nutrientTexts = nutrientTexts.toMutableList().apply { this[nutrient.ordinal] = text }
                })
            }
        }
        Field("Änderungsgrund", reason, { reason = it }, modifier = Modifier.testTag("catalog_change_reason"))
        SaveButton("Produkt lokal speichern", busy || stale) {
            // Capture this form before launching; edits during a save cannot change its request.
            val productName = name; val productBrand = brand; val values = nutrientTexts.toList()
            val productId = selected.takeIf { it.isNotEmpty() }; val change = reason
            val base = previous?.let(ProductInput::from) ?: ProductInput(productName, unit = unit, nutritionBasis = basis)
            model.save(operationId) {
                val parsed = Nutrient.entries.associateWith { optionalNutrient(values[it.ordinal]) }
                rememberProduct(operationId, base.copy(name = productName, brand = productBrand, source = Source.USER,
                    quality = Quality.UNKNOWN, sourceDetail = previous?.let { "Manuelle Bearbeitung; vorige Version ${it.id}" })
                    .withNutrients(parsed), productId, change, expectedVersionId = previous?.id)
            }
        }
    }
}

@Composable
internal fun LocationEditor(busy: Boolean, operationId: String, model: LocalDataViewModel, flat: Boolean = false) {
    var name by rememberSaveable { mutableStateOf("") }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    ContextEditor("Lagerort anlegen", flat) {
        Field("Lagername", name, { name = it })
        Check("Ort ist tatsächlich vorhanden · keine Kapazitätsfreigabe", confirmed) { confirmed = it }
        SaveButton("Lagerort lokal speichern", busy) {
            val locationName = name; val exists = confirmed
            model.save(operationId) { addLocation(operationId, locationName, exists) }
        }
    }
}

@Composable
internal fun ReceiptEditor(state: LocalDataState, busy: Boolean, operationId: String, model: LocalDataViewModel,
    flat: Boolean = false, initialVersionId: String? = null, initialLocationId: String? = null) {
    var versionId by rememberSaveable(initialVersionId) { mutableStateOf(initialVersionId.orEmpty()) }
    var locationId by rememberSaveable(initialLocationId) { mutableStateOf(initialLocationId.orEmpty()) }
    var quantity by rememberSaveable(versionId) { mutableStateOf("") }
    var largerUnitSelected by rememberSaveable(versionId) { mutableStateOf(false) }
    var acquired by rememberSaveable { mutableStateOf("") }
    var bestBefore by rememberSaveable { mutableStateOf("") }
    var useBy by rememberSaveable { mutableStateOf("") }
    var packSelected by rememberSaveable(versionId) { mutableStateOf(false) }
    val selectedVersion = state.versions.firstOrNull { it.id == versionId }
    val selectedLocation = state.locations.firstOrNull { it.id == locationId }
    val baseUnit = selectedVersion?.baseUnit
    val product = state.catalog.find { it.version.id == versionId }
    val packSize = product?.version?.packageAmount?.takeIf { it in 1..Amounts.MAX }
    val largerUnit = when (baseUnit) {
        BaseUnit.GRAM -> "kg"
        BaseUnit.MILLILITRE -> "l"
        else -> null
    }
    val inputUnit = when {
        packSelected -> "Packung"
        largerUnitSelected && largerUnit != null -> largerUnit
        else -> baseUnit?.label
    }
    var packReviewed by remember(operationId, versionId, inputUnit, packSize) { mutableStateOf(false) }
    val missingPackBasis = when {
        product == null -> "Produktversion für die Packungsmenge erneut wählen."
        packSize == null -> "Für diese Produktversion ist kein Packungsinhalt hinterlegt."
        else -> null
    }
    var released by remember(operationId,versionId,locationId,quantity,inputUnit,packReviewed,acquired,bestBefore,useBy,selectedVersion,selectedLocation) { mutableStateOf(false) }
    var confirmed by remember(operationId,versionId,locationId,quantity,inputUnit,packReviewed,acquired,bestBefore,useBy,selectedVersion,selectedLocation,released) { mutableStateOf(false) }
    ContextEditor("Testzugang bestätigen", flat) {
        if (flat) {
            if (initialVersionId != null) KV("Produkt", selectedVersion?.name ?: "Nicht mehr vorhanden")
            else IdPicker("Produktversion", state.catalog.map { row ->
                row.version.id to listOfNotNull(row.version.name, row.version.brand, "v${row.version.revision}").joinToString(" · ")
            }, versionId) { versionId = it }
            if (initialLocationId != null) KV("Lagerort", selectedLocation?.name ?: "Nicht mehr vorhanden")
            else IdPicker("Lagerort", state.locations.filter { it.confirmed }.map { it.id to it.name }, locationId) { locationId = it }
        } else {
        Picker("Produktversion", state.catalog.map { "${it.version.name} · ${it.version.id}" }, product?.version?.name ?: "Bitte wählen") { label -> versionId = state.catalog.first { label.endsWith(it.version.id) }.version.id }
        Picker("Lagerort", state.locations.map { "${it.name} · ${it.id}" }, state.locations.find { it.id == locationId }?.name ?: "Bitte wählen") { label -> locationId = state.locations.first { label.endsWith(it.id) }.id }
        }
        if (baseUnit != null && inputUnit != null) {
            Picker("Einheit der Zugangsmenge", listOfNotNull(baseUnit.label, largerUnit, "Packung"), inputUnit) { unit ->
                if (unit != inputUnit) {
                    quantity = ""
                    largerUnitSelected = unit == largerUnit
                    packSelected = unit == "Packung"
                }
            }
        }
        if (inputUnit == "Packung") {
            if (missingPackBasis != null) Hint(missingPackBasis)
            else if (packSize != null && baseUnit != null) {
                Check("Packungsinhalt dieser Produktversion geprüft · ${Amounts.format(packSize)} ${baseUnit.label} je Packung",
                    packReviewed) { packReviewed = it }
            }
        }
        Field("Zugangsmenge in ${if (inputUnit == "Packung") "Packungen" else inputUnit ?: "Basiseinheiten"}", quantity, { quantity = it })
        if (flat && LocalC09Enabled.current) {
            StockDateField("Zugangsdatum · optional", acquired, { acquired = it }, calendarOnly = true, optional = true)
            StockDateField("Mindesthaltbarkeit · optional", bestBefore, { bestBefore = it }, calendarOnly = true, optional = true)
            StockDateField("Verbrauchsdatum · optional", useBy, { useBy = it }, calendarOnly = true, optional = true)
        } else {
            Field("Zugangsdatum JJJJ-MM-TT · optional", acquired, { acquired = it })
            Field("Verbrauchsdatum JJJJ-MM-TT · optional", useBy, { useBy = it })
        }
        Check("Charge für diesen Test ausdrücklich freigeben", released) { released = it }
        Hint("Ohne Freigabe bleibt die Charge ungeklärt. Aus Lagerort oder Datum folgt keine automatische Lebensmittelsicherheit.")
        Check("Diesen Testzugang buchen · keine Ausgabe erfassen", confirmed) { confirmed = it }
        SaveButton("Testzugang buchen", busy || (flat && (!confirmed || product == null || selectedLocation?.confirmed != true || quantity.isBlank()))) {
            val version = versionId; val location = locationId; val amount = quantity
            val day = acquired.takeIf { it.isNotBlank() }; val expiry = useBy.takeIf { it.isNotBlank() }
            val mhd = bestBefore.takeIf { it.isNotBlank() }
            val release = if (released) ReleaseStatus.RELEASED else ReleaseStatus.UNCHECKED; val accepted = confirmed
            val reviewedPackSize = packSize.takeIf { packReviewed }
            model.save(operationId) {
                require(baseUnit != null && inputUnit != null) { "Produktversion für die Zugangsmenge wählen." }
                if (inputUnit == "Packung") {
                    require(missingPackBasis == null) { missingPackBasis.orEmpty() }
                    require(reviewedPackSize != null) { "Packungsinhalt dieser Produktversion ausdrücklich bestätigen." }
                }
                val converted = Amounts.convert(amount, inputUnit, baseUnit, reviewedPackSize)
                receive(operationId, BatchInput(version, location, converted, day, bestBefore = mhd, useBy = expiry, release = release), accepted)
            }
        }
    }
}

/** Only real, released production output batches are selectable in the kitchen's separate eating action. */
internal fun eligibleConsumptionBatches(batches: List<BatchRow>, preparedOnly: Boolean): List<BatchRow> =
    batches.filter { row ->
        row.stockAmount > 0 && (!preparedOnly ||
            (row.batch.recipeVersionId != null && !row.originReversed &&
                row.batch.release == ReleaseStatus.RELEASED))
    }

@Composable
internal fun ConsumptionEditor(state: LocalDataState, busy: Boolean, operationId: String,
    model: LocalDataViewModel, preparedOnly: Boolean = false, initialBatchId: String? = null, flat: Boolean = false) {
    var batchId by rememberSaveable(initialBatchId) { mutableStateOf(initialBatchId.orEmpty()) }
    var amount by rememberSaveable { mutableStateOf("") }
    var day by rememberSaveable { mutableStateOf(AppCalendar.today().toString()) }
    val batches = eligibleConsumptionBatches(state.batches, preparedOnly)
    val batch = batches.find { it.batch.id == batchId }
    var confirmed by remember(operationId,batch?.batch,batch?.stockAmount,batch?.originReversed) { mutableStateOf(false) }
    ContextEditor(if (preparedOnly) "Fertigportionen separat verzehren" else "Testverzehr aus einer Charge", flat) {
        if (preparedOnly) Text("Nur tatsächlich hergestellte und ausdrücklich freigegebene Fertigportionen. Herstellung allein ist kein Verzehr.")
        if (flat && initialBatchId != null) {
            KV("Charge", batch?.let { "${it.productName} · ${it.locationName}" } ?: "Nicht mehr verfügbar")
        } else if (flat) {
            IdPicker("Charge", batches.map { it.batch.id to "${it.productName} · ${it.locationName} · ${Amounts.format(it.stockAmount)} ${it.unit.label}" }, batchId) {
                batchId = it; confirmed = false
            }
        } else {
        Picker("Charge", batches.map { "${it.productName} · ${it.batch.id}" }, batch?.productName ?: "Bitte wählen") { label ->
            batchId = batches.first { label.endsWith(it.batch.id) }.batch.id
            confirmed = false
        }
        }
        Field("Verzehrmenge in ${batch?.unit?.label ?: "Basiseinheiten"}", amount, {
            amount = it
            confirmed = false
        })
        if (flat && batch != null) {
            KV("Physischer Restbestand", "${Amounts.format(batch.stockAmount)} ${batch.unit.label}")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassOutlinedButton({ amount = Amounts.format(batch.stockAmount / 2L); confirmed = false },
                    Modifier.weight(1f), enabled = !busy && batch.stockAmount >= 2L) { Text("Hälfte") }
                GlassOutlinedButton({ amount = Amounts.format(batch.stockAmount); confirmed = false },
                    Modifier.weight(1f), enabled = !busy) { Text("Alles") }
            }
        }
        if (flat && LocalC09Enabled.current) StockDateField("Verzehrdatum", day, {
            day = it; confirmed = false
        }, calendarOnly = true) else Field("Verzehrdatum JJJJ-MM-TT", day, {
            day = it
            confirmed = false
        })
        Check(if (preparedOnly) "Fertigportionen tatsächlich gegessen · ausdrücklich bestätigen"
            else "Tatsächlich gegessen · als Testereignis bestätigen", confirmed) { confirmed = it }
        SaveButton(if (preparedOnly) "Fertigportionen-Verzehr buchen" else "Testverzehr buchen", busy || batches.isEmpty() || (flat && (!confirmed || batch == null || amount.isBlank()))) {
            val selected = batch; val quantity = amount; val date = day; val accepted = confirmed
            model.save(operationId) {
                requireNotNull(selected) { "Charge wählen." }
                val parsed = Amounts.parse(quantity)
                consume(operationId, ConsumptionInput(selected.batch.versionId, date,
                    if (preparedOnly) "Fertigportionen" else "Testmahlzeit", parsed,
                    listOf(Allocation(selected.batch.id, parsed))), accepted)
            }
        }
    }
}

@Composable
private fun ContextEditor(title: String, flat: Boolean, content: @Composable ColumnScope.() -> Unit) {
    if (flat) Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    else Fold(title, content = content)
}

@Composable internal fun Check(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange)) {
        Checkbox(checked, null); Text(label, Modifier.weight(1f))
    }
}
@Composable internal fun SaveButton(label: String, busy: Boolean, onClick: () -> Unit) {
    if (LocalC09Enabled.current) GlassButton(onClick, Modifier.fillMaxWidth().testTag(label), enabled = !busy) { Text(label) }
    else Button(onClick, Modifier.fillMaxWidth().testTag(label), enabled = !busy) { Text(label) }
}
private fun optionalNutrient(value: String): Double? {
    if (value.isBlank()) return null
    return value.trim().replace(',', '.').toDoubleOrNull()?.also { require(it.isFinite() && it >= 0) { "Nährwert ungültig." } }
        ?: throw IllegalArgumentException("Nährwert als Zahl eingeben oder leer lassen.")
}
