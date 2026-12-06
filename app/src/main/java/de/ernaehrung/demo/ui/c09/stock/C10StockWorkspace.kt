package de.ernaehrung.demo.ui.c09.stock

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import de.ernaehrung.demo.ui.screens.*
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class StockTab(val label: String) {
    LOTS("Chargen"), PRODUCTS("Produkte"), HISTORY("Verlauf")
}
private enum class StockTask(val title: String) {
    STORE("Einlagern"), PRODUCT("Produkt anlegen"), LOCATION("Lagerort anlegen"),
    EAT("Verbrauch erfassen"), MOVE("Umlagern"), COUNT("Menge korrigieren"), WASTE("Entsorgen")
}

/**
 * The C09 draft's stock hierarchy, backed by the existing Room projection.
 * Selecting a lot or a tab is read-only. Each physical action opens exactly
 * one task, with its own operation key and the original FoodStore confirmation.
 */
@Composable
internal fun C10StockWorkspace(
    state: LocalDataState,
    blocked: Boolean,
    operationId: String,
    model: LocalDataViewModel,
    onOpenBatchReview: ((String) -> Unit)?,
    onOpenStockHistory: ((String) -> Unit)?,
    onFindRecipe: ((String) -> Unit)?,
    onOpenScanner: (() -> Unit)?,
    onOpenStorageCapacity: ((String?) -> Unit)?,
    onStartOperation: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(StockTab.LOTS) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var locationId by rememberSaveable { mutableStateOf("") }
    var expiryOnly by rememberSaveable { mutableStateOf(false) }
    var selectedLot by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedProduct by rememberSaveable { mutableStateOf<String?>(null) }
    var task by rememberSaveable { mutableStateOf<StockTask?>(null) }
    var taskLot by rememberSaveable { mutableStateOf<String?>(null) }
    var taskProduct by rememberSaveable { mutableStateOf<String?>(null) }
    var taskLocation by rememberSaveable { mutableStateOf<String?>(null) }
    var feedback by rememberSaveable { mutableStateOf<String?>(null) }
    val saved by model.saveState.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Keep midnight expiry transitions live even while the app stays open.
    val date by produceState(AppCalendar.today().toString(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = Instant.now()
                val today = AppCalendar.today(now)
                value = today.toString()
                val untilTomorrow = AppCalendar.startOfDayMillis(today.plusDays(1)) - now.toEpochMilli()
                delay(untilTomorrow.coerceIn(1L, 60_000L))
            }
        }
    }
    val today = remember(date) { LocalDate.parse(date) }
    val entries = remember(state.versions, state.batches, state.locations, date) {
        StockOverviewPreviews.build(state.versions, state.batches, state.locations, date)
    }
    val lots = entries.filter { it.row.stockAmount > 0 && !it.row.originReversed }
    val lot = entries.find { it.row.batch.id == selectedLot }
    val product = state.catalog.find { it.version.productId == selectedProduct }
    val location = state.locations.find { it.id == locationId }
    val productLots = product?.let { row ->
        val versions = state.versions.filter { it.productId == row.version.productId }.map { it.id }.toSet()
        lots.filter { it.row.batch.versionId in versions }
    }.orEmpty()
    fun begin(next: StockTask, batchId: String? = null, versionId: String? = null, at: String? = null) {
        if (model.saveState.value.busy) return
        onStartOperation()
        task = next
        taskLot = batchId
        taskProduct = versionId
        taskLocation = at
        feedback = null
    }
    fun closeDetail() {
        feedback = null
        if (selectedLot != null) selectedLot = null else selectedProduct = null
    }
    BackHandler(enabled = (selectedLot != null || selectedProduct != null) && task == null, onBack = ::closeDetail)

    // Successful writes close this particular task, never another screen's task.
    LaunchedEffect(saved.succeeded, saved.operationId, operationId, task) {
        if (task != null && saved.succeeded && saved.operationId == operationId && model.consumeC10Success(operationId)) {
            feedback = "Gespeichert."
            task = null
        }
    }

    when {
        selectedLot != null -> {
            GlassTextButton(::closeDetail) { Text("‹ Zur Übersicht") }
            if (lot == null) {
                Hint("Diese Charge ist nicht mehr verfügbar.")
            } else {
                val row = lot.row
                val id = row.batch.id
                val positive = row.stockAmount > 0 && !row.originReversed
                Section(row.productName, "Charge · ${row.locationName}")
                feedback?.let { Hint(it, Sage) }
                Panel(Modifier.testTag("c10_stock_lot_detail_$id"), Sage) {
                    Text("Physischer Restbestand", style = MaterialTheme.typography.labelLarge)
                    Text("${Amounts.format(row.stockAmount)} ${row.unit.label}", style = MaterialTheme.typography.headlineLarge)
                    ExpiryStatus(lot, today)
                    lot.reason?.let { Hint("Planung: $it") }
                    GlassButton({ begin(StockTask.EAT, batchId = id) }, Modifier.fillMaxWidth().testTag("c10_stock_consume_$id"),
                        enabled = positive && row.batch.release == ReleaseStatus.RELEASED && !saved.busy) { Text("Verbrauch erfassen") }
                }
                onFindRecipe?.let { find -> Action("Rezept damit finden", true, "c09_stock_recipe_${row.batch.versionId}") { find(row.batch.versionId) } }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassOutlinedButton({ begin(StockTask.MOVE, batchId = id) }, Modifier.weight(1f).testTag("c10_stock_move_$id"),
                        enabled = positive && !saved.busy) { Text("Umlagern") }
                    GlassOutlinedButton({ begin(StockTask.COUNT, batchId = id) }, Modifier.weight(1f).testTag("c10_stock_count_$id"),
                        enabled = !row.originReversed && !saved.busy) { Text("Menge korrigieren") }
                }
                GlassOutlinedButton({ begin(StockTask.WASTE, batchId = id) }, Modifier.fillMaxWidth().testTag("c10_stock_waste_$id"),
                    enabled = positive && !saved.busy) { Text("Entsorgen") }
                onOpenBatchReview?.let { review ->
                    Action("Chargenangaben prüfen", true, "stock_review_$id") { review(id) }
                }
                onOpenStockHistory?.let { history ->
                    Action("Buchungen dieser Charge", true, "stock_history_$id") { history(id) }
                }
                Fold("Chargenangaben und Freigabe") {
                    KV("MHD", row.batch.bestBefore ?: "Unbekannt")
                    KV("Verbrauchsdatum", row.batch.useBy ?: "Unbekannt")
                    KV("Verwendungsstatus", when (row.batch.release) {
                        ReleaseStatus.UNCHECKED -> "Ungeklärt"
                        ReleaseStatus.BLOCKED -> "Gesperrt"
                        ReleaseStatus.RELEASED -> "Ausdrücklich freigegeben"
                    })
                    if (row.originReversed) Hint("Herkunft storniert · nur Historie")
                    Text("Charge $id", style = MaterialTheme.typography.labelSmall)
                    Text("Eine Termin- oder Mengenanzeige ist keine Freigabe zum Verzehr.")
                }
            }
        }
        selectedProduct != null -> {
            GlassTextButton(::closeDetail) { Text("‹ Produktkatalog") }
            if (product == null) {
                Hint("Dieses Produkt ist nicht mehr verfügbar.")
            } else {
                Section(product.version.name, "Produktdetails")
                feedback?.let { Hint(it, Sage) }
                Panel(color = Sage) {
                    Text("${productLots.size} Chargen im Bestand", style = MaterialTheme.typography.titleLarge)
                    Text("Bestandseinheit ${product.version.baseUnit.label}")
                    GlassButton({ begin(StockTask.STORE, versionId = product.version.id) }, Modifier.fillMaxWidth().testTag("c10_stock_store_${product.version.id}"),
                        enabled = !saved.busy && state.locations.any { it.confirmed }) { Text("Einlagern") }
                    onFindRecipe?.let { find ->
                        Action("Rezept damit finden", true, "c09_catalog_recipe_${product.version.id}") { find(product.version.id) }
                    }
                }
                if (state.locations.none { it.confirmed }) Action("Lagerort anlegen", true) { begin(StockTask.LOCATION) }
                if (productLots.isEmpty()) Text("Keine Charge dieses Produkts vorhanden.")
                productLots.forEach { entry -> key(entry.row.batch.id) { StockLotCard(entry, today) { selectedLot = entry.row.batch.id } } }
                C09CatalogProduct(product, state.batches, null)
                Action("Produktdaten bearbeiten", true, "c10_stock_product_edit_${product.version.id}") {
                    begin(StockTask.PRODUCT, versionId = product.version.id)
                }
            }
        }
        else -> {
            Heading("Bestand", "Was zu Hause ist und wo es liegt")
            feedback?.let { Hint(it, Sage) }
            if (tab == StockTab.LOTS) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassButton({ begin(StockTask.STORE, at = location?.id) }, Modifier.weight(1f).testTag("c10_stock_store"),
                        enabled = !saved.busy && state.catalog.isNotEmpty() && state.locations.any { it.confirmed } && (location == null || location.confirmed)) { Text("Einlagern") }
                    onOpenScanner?.let { scan -> GlassOutlinedButton(scan, Modifier.weight(1f).testTag("c09_stock_scan")) { Text("Scannen") } }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StockTab.entries.forEach { option ->
                    GlassFilterChip(tab == option, {
                        tab = option; query = ""; searchOpen = false; feedback = null
                    }, { Text(option.label) }, Modifier.weight(1f).testTag("c10_stock_tab_${option.name.lowercase()}"))
                }
            }
            when (tab) {
                StockTab.LOTS -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Lagerorte", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        if (location != null) GlassTextButton({ locationId = "" }) { Text("Alle anzeigen") }
                    }
                    val counts = lots.groupingBy { it.row.batch.locationId }.eachCount()
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StockLocationChoice(null, counts.values.sum(), location == null) { locationId = "" }
                        state.locations.forEach { row -> key(row.id) {
                            StockLocationChoice(row, counts[row.id] ?: 0, location?.id == row.id) { locationId = row.id }
                        } }
                        GlassChoice(false, { begin(StockTask.LOCATION) }, Modifier.width(102.dp).testTag("c10_stock_new_location"),
                            enabled = !saved.busy, role = Role.Button, contentPadding = PaddingValues(10.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Outlined.Add, null)
                                Text("Lagerort anlegen", textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                        }
                    }
                    StockSearchHeader(location?.name ?: "Alle Chargen", searchOpen) { searchOpen = !searchOpen; if (!searchOpen) query = "" }
                    if (searchOpen) Field("Im Bestand suchen", query, { query = it }, modifier = Modifier.testTag("stock_overview_search"))
                    val atLocation = lots.filter { location == null || it.row.batch.locationId == location.id }
                    val deadlineCount = atLocation.count { nearDeadline(it, today) }
                    if (deadlineCount > 0 || expiryOnly) {
                        GlassFilterChip(expiryOnly, { expiryOnly = !expiryOnly }, { Text("Fristen prüfen · $deadlineCount") }, Modifier.testTag("c09_stock_deadlines"))
                    }
                    val visible = StockOverviewPreviews.select(atLocation.filter { !expiryOnly || nearDeadline(it, today) },
                        query, location?.id, true, false).flatMap { it.entries }.sortedWith(
                        compareBy<StockOverviewEntry> { it.deadline == null }.thenBy { it.deadline }.thenBy { it.row.productName }
                    )
                    Text("${visible.size} Chargen", Modifier.testTag("stock_overview_count"))
                    if (visible.isEmpty()) {
                        Panel {
                            Text(if (lots.isEmpty()) "Dein Bestand ist leer" else "Keine passenden Chargen", style = MaterialTheme.typography.titleLarge)
                            Text(if (lots.isEmpty()) "Erfasse ein Produkt und einen Lagerort, um Lebensmittel einzulagern." else "Ändere die Suche oder den Lagerort.")
                            if (lots.isNotEmpty()) Action("Filter zurücksetzen", true) { query = ""; locationId = ""; expiryOnly = false }
                            if (state.catalog.isEmpty()) Action("Produkt anlegen", true) { begin(StockTask.PRODUCT) }
                        }
                    }
                    visible.forEach { entry -> key(entry.row.batch.id) { StockLotCard(entry, today) { selectedLot = entry.row.batch.id } } }
                    onOpenStorageCapacity?.let { open -> Action("Lagerorte & Kapazität prüfen", true, "stock_open_capacity") { open(location?.id) } }
                }
                StockTab.PRODUCTS -> {
                    StockSearchHeader("Produktkatalog", searchOpen) { searchOpen = !searchOpen; if (!searchOpen) query = "" }
                    if (searchOpen) Field("Name oder Barcode suchen", query, { query = it }, modifier = Modifier.testTag("catalog_search"))
                    GlassButton({ begin(StockTask.PRODUCT) }, Modifier.fillMaxWidth().testTag("c10_stock_new_product"), enabled = !saved.busy) { Text("Produkt anlegen") }
                    val products = state.catalog.filter { row ->
                        listOfNotNull(row.version.name, row.version.brand, row.version.barcode).any { it.contains(query.trim(), true) }
                    }.sortedBy { it.version.name.lowercase(Locale.GERMAN) }
                    if (products.isEmpty()) Text("Keine Produkte gefunden.")
                    products.forEach { row ->
                        val versionIds = state.versions.filter { it.productId == row.version.productId }.map { it.id }.toSet()
                        val count = lots.count { it.row.batch.versionId in versionIds }
                        Link(row.version.name, if (count == 0) "Nicht auf Lager" else "$count ${if (count == 1) "Charge" else "Chargen"}",
                            Icons.Outlined.Inventory2, tag = "c09_catalog_${row.version.id}") { selectedProduct = row.version.productId }
                    }
                }
                StockTab.HISTORY -> StockHistoryScreen(state, blocked, operationId, model, null)
            }
        }
    }
    task?.let { operation ->
        val error = saved.message?.takeIf { !saved.succeeded && !saved.busy && saved.operationId == operationId }?.substringBefore("\nVorgang:")
        StockTaskDialog(operation.title, saved.busy, error, { if (!saved.busy) task = null }) {
            key(operationId, operation) {
                when (operation) {
                    StockTask.STORE -> ReceiptEditor(state, blocked, operationId, model, flat = true,
                        initialVersionId = taskProduct, initialLocationId = taskLocation)
                    StockTask.PRODUCT -> ProductEditor(state, blocked, operationId, model, flat = true, initialVersionId = taskProduct)
                    StockTask.LOCATION -> LocationEditor(blocked, operationId, model, flat = true)
                    StockTask.EAT -> ConsumptionEditor(state, blocked, operationId, model, initialBatchId = taskLot, flat = true)
                    StockTask.MOVE, StockTask.COUNT, StockTask.WASTE -> StockEventEditor(state, blocked, operationId, model,
                        initialBatchId = taskLot, initialKind = when (operation) {
                            StockTask.MOVE -> "Umlagern"
                            StockTask.COUNT -> "Istzählung"
                            else -> "Entsorgen"
                        }, flat = true)
                }
            }
        }
    }
}

@Composable
internal fun StockTaskDialog(title: String, busy: Boolean, error: String?, onClose: () -> Unit, closeLabel: String = "Abbrechen", tag: String = "c10_stock_task_dialog", content: @Composable ColumnScope.() -> Unit) {
    GlassDialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(horizontal = 18.dp)
                .heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * .85f).dp)
                .glassMaterial(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.extraLarge, GlassLevel.Floating)
                .padding(18.dp).testTag(tag),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                error?.let { Hint(it) }
                content()
            }
            GlassOutlinedButton(onClose, Modifier.fillMaxWidth(), enabled = !busy) { Text(closeLabel) }
        }
    }
}

@Composable
private fun StockSearchHeader(title: String, open: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        GlassTextButton(onToggle) { Text(if (open) "Suche schließen" else "Suchen") }
    }
}

@Composable
private fun StockLocationChoice(location: StorageLocationEntity?, count: Int, selected: Boolean, onChoose: () -> Unit) {
    val name = location?.name ?: "Alle Lagerorte"
    val icon = when {
        name.contains("tiefkühl", true) || name.contains("gefrier", true) -> Icons.Outlined.AcUnit
        name.contains("kühl", true) -> Icons.Outlined.Kitchen
        else -> Icons.Outlined.Inventory2
    }
    GlassChoice(selected, onChoose, Modifier.width(122.dp).testTag("c09_stock_location_${location?.id ?: "all"}"), role = Role.Tab) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, null, Modifier.size(24.dp))
            Text(name, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text("$count ${if (count == 1) "Charge" else "Chargen"}", style = MaterialTheme.typography.bodyMedium)
            if (location?.confirmed == false) Text("Unbestätigt", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun StockLotCard(entry: StockOverviewEntry, today: LocalDate, onOpen: () -> Unit) {
    val row = entry.row
    val deadline = entry.deadline?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val kind = if (row.batch.useBy != null && row.batch.useBy == entry.deadline) "Verbrauchsdatum" else "MHD"
    val status = when {
        deadline == null -> "Haltbarkeitsdaten unbekannt"
        deadline < today -> "$kind überschritten"
        deadline == today -> "$kind heute"
        else -> "$kind ${deadline.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))}"
    }
    Link(row.productName, "${Amounts.format(row.stockAmount)} ${row.unit.label} · ${row.locationName}\n$status",
        Icons.Outlined.Inventory2, color = if (nearDeadline(entry, today)) Amber else Sage, tag = "c09_stock_lot_${row.batch.id}", onClick = onOpen)
}

@Composable
private fun ExpiryStatus(entry: StockOverviewEntry, today: LocalDate) {
    val batch = entry.row.batch
    val formatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    fun display(raw: String): String = runCatching { LocalDate.parse(raw).format(formatter) }.getOrDefault(raw)
    val color = if (nearDeadline(entry, today)) Amber else Sage
    batch.useBy?.let { Badge("Verbrauchsdatum ${display(it)}", color) }
    batch.bestBefore?.let { Badge("MHD ${display(it)}", color) }
    if (batch.useBy == null && batch.bestBefore == null) Text("Haltbarkeitsdaten unbekannt", style = MaterialTheme.typography.bodySmall)
}

private fun nearDeadline(entry: StockOverviewEntry, today: LocalDate): Boolean =
    entry.deadline?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.let { it <= today.plusDays(3) } == true
