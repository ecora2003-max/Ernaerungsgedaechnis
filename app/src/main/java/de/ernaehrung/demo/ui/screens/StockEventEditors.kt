package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceDropdownMenu as DropdownMenu
import de.ernaehrung.demo.ui.c09.design.WorkspaceMenuItem as DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.design.GlassTextButton
import de.ernaehrung.demo.ui.c09.stock.StockDateField
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect

@Composable
internal fun StockEventEditor(state: LocalDataState, blocked: Boolean, key: String, model: LocalDataViewModel,
    initialBatchId: String? = null, initialKind: String = "Umlagern", flat: Boolean = false) {
    var kind by rememberSaveable { mutableStateOf(initialKind) }
    var selected by rememberSaveable { mutableStateOf(initialBatchId.orEmpty()) }
    var target by rememberSaveable { mutableStateOf("") }
    var quantity by rememberSaveable { mutableStateOf("") }
    var expected by rememberSaveable { mutableStateOf(state.batches.find { it.batch.id == initialBatchId }?.stockAmount?.toString().orEmpty()) }
    var date by rememberSaveable { mutableStateOf(AppCalendar.today().toString()) }
    var reason by rememberSaveable { mutableStateOf("") }
    val batches = state.batches.filter { !it.originReversed }
    val batch = batches.find { it.batch.id == selected }
    // Fields can be restored; actual-event and destination-safety gestures
    // belong only to this operation and the currently reviewed batch snapshot.
    var conditions by remember(key,kind,selected,target,batch) { mutableStateOf(false) }
    var confirmed by remember(key,kind,selected,target,quantity,expected,date,reason,conditions,batch) { mutableStateOf(false) }
    val body: @Composable ColumnScope.() -> Unit = {
        if (!flat) WrappingChoices(listOf("Umlagern", "Entsorgen", "Istzählung"), kind, "stock_action_") { kind = it; confirmed = false }
        if (initialBatchId == null) IdPicker("Quellcharge", batches.map { it.batch.id to "${it.productName} · ${it.locationName} · ${Amounts.format(it.stockAmount)} ${it.unit.label} · ${it.batch.id.take(8)}" }, selected) {
            selected = it; expected = batches.first { row -> row.batch.id == it }.stockAmount.toString(); confirmed = false
        }
        batch?.let {
            if (flat) Section(it.productName, it.locationName)
            KV("Aktueller physischer Bestand", "${Amounts.format(it.stockAmount)} ${it.unit.label}")
        }
        if (kind == "Istzählung") {
            expected.toLongOrNull()?.let { KV("Beim Auswählen geprüfter Bestand", "${Amounts.format(it)} ${batch?.unit?.label.orEmpty()}") }
            if (batch != null && expected.toLongOrNull() != batch.stockAmount) {
                Hint("Bestand inzwischen geändert. Die Zählung anhand des aktuellen Bestands erneut prüfen.")
                if (flat) GlassTextButton({ expected = batch.stockAmount.toString(); confirmed = false }) {
                    Text("Aktuellen Bestand zur Prüfung übernehmen")
                }
            }
        }
        Field(if (kind == "Istzählung") "Tatsächlich gezählter Restbestand · 0 erlaubt" else "Menge für Bestandsvorgang", quantity, { quantity = it; confirmed = false })
        if (LocalC09Enabled.current && kind != "Istzählung" && batch != null && batch.stockAmount in 1L..Amounts.MAX) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (batch.stockAmount % 2L == 0L) GlassTextButton(onClick = {
                    quantity = Amounts.format(batch.stockAmount / 2L); confirmed = false
                }) { Text("Hälfte") }
                GlassTextButton(onClick = { quantity = Amounts.format(batch.stockAmount); confirmed = false }) { Text("Ganze Charge") }
            }
        }
        if (kind == "Umlagern") {
            IdPicker("Ziellager", state.locations.filter { it.confirmed && it.id != batch?.batch?.locationId }.map { it.id to it.name }, target) { target = it; confirmed = false }
            Check("Geeignete Zielbedingungen geprüft · bestehende Freigabe beibehalten", conditions) { conditions = it; confirmed = false }
            Text("Ohne diese Prüfung wird eine bestehende Freigabe nicht übernommen. Gesperrte/ungeklärte Chargen bleiben gesperrt/ungeklärt.")
        }
        StockDateField("Datum des Bestandsvorgangs", date, { date = it; confirmed = false }, calendarOnly = flat)
        Field("Begründung des Bestandsvorgangs", reason, { reason = it; confirmed = false })
        if (LocalC09Enabled.current && batch != null && quantity.isNotBlank()) {
            val amount = runCatching { if (kind == "Istzählung") Amounts.parseCount(quantity) else Amounts.parse(quantity) }.getOrNull()
            val remaining = amount?.let { if (kind == "Istzählung") it else batch.stockAmount - it }
            if (remaining != null && remaining >= 0) {
                KV("Restbestand nach Bestätigung", "${Amounts.format(remaining)} ${batch.unit.label}", true)
            } else if (remaining != null) Hint("Die Menge überschreitet den vorhandenen Bestand.")
        }
        Check("Diesen tatsächlichen Bestandsvorgang bestätigen", confirmed) { confirmed = it }
        val validAmount = runCatching { if (kind == "Istzählung") Amounts.parseCount(quantity) else Amounts.parse(quantity) }.getOrNull()
        val invalidTask = flat && (!confirmed || reason.isBlank() || validAmount == null ||
            (kind != "Istzählung" && (batch == null || validAmount > batch.stockAmount)) ||
            (kind == "Istzählung" && expected.toLongOrNull() != batch?.stockAmount) ||
            (kind == "Umlagern" && state.locations.none { it.id == target && it.confirmed && it.id != batch?.batch?.locationId }))
        SaveButton("Bestandsvorgang buchen", blocked || batch == null || invalidTask) {
            val source = selected; val location = target; val amount = quantity; val day = date
            val note = reason; val accept = confirmed; val check = conditions; val action = kind; val before = expected.toLongOrNull()
            model.save(key) { when (action) {
                "Umlagern" -> transfer(key, TransferInput(source, location, Amounts.parse(amount), day, note, check), accept)
                "Entsorgen" -> waste(key, WasteInput(source, Amounts.parse(amount), day, note), accept)
                else -> correctStock(key, StockCountInput(source, requireNotNull(before) { "Charge erneut wählen." }, Amounts.parseCount(amount), day, note), accept)
            } }
        }
    }
    if (flat) Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = body)
    else Fold("Umlagern, entsorgen oder zählen", content = body)
}

@Composable
internal fun ReversalEditor(state: LocalDataState, blocked: Boolean, key: String, model: LocalDataViewModel,
    reviewRequest: OperationReviewRequest? = null) {
    var selected by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf(AppCalendar.today().toString()) }
    var reason by rememberSaveable { mutableStateOf("") }
    val preview by produceState<Pair<OperationDetails?,String?>>(null to null,selected,key) {
        value = null to null
        if (selected.isNotEmpty()) try { model.watchOperationDetails(selected).collect { value = it to null } }
        catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { value = null to (failure.message ?: "Vorschau konnte nicht geladen werden.") }
    }
    val details = preview.first?.takeIf { it.operation.id == selected }
    var confirmed by remember(key,selected,date,reason,details) { mutableStateOf(false) }
    LaunchedEffect(reviewRequest?.requestKey) {
        reviewRequest?.let { selected = it.operationId; confirmed = false }
    }
    Fold("Vorgang prüfen und stornieren",openRequest = reviewRequest?.requestKey) {
        val options = state.operations.filter { it.operation.kind != "REVERSAL" && it.reversedBy == null }
            .map { it.operation.id to "${operationLabel(it.operation.kind)} · ${it.operation.id}" }.toMutableList()
        details?.takeIf { selected.isNotEmpty() && options.none { option -> option.first == selected } }?.let {
            options.add(selected to "${operationLabel(it.operation.kind)} · $selected")
        }
        IdPicker("Ursprungsvorgang", options, selected) { selected = it }
        if (selected.isNotEmpty()) Text("Ausgewählter Ursprungsvorgang: $selected",Modifier.testTag("reversal_selected_operation"))
        preview.second?.let { Hint(it) }
        details?.let { preview ->
            Section("Vorgesehene Gegenbuchungen", operationLabel(preview.operation.kind))
            if (preview.reversal != null) Hint("Dieser Vorgang ist bereits storniert.")
            preview.movements.forEach { movement -> KV(movement.productName, "${Amounts.format(-movement.movement.delta)} ${movement.unit.label}") }
            if (preview.consumption != null) Text("Der ursprüngliche Verzehr bleibt historisch erhalten, zählt nach dem Storno aber nicht mehr zur aktiven Ernährung.")
            if (preview.movements.isEmpty()) Text("Kein Lagerbezug: Es wird kein Bestand verändert.")
            Text("Ursprüngliche Einträge werden nicht gelöscht. Abhängige Buchungen müssen zuerst storniert werden.")
        }
        Field("Stornodatum JJJJ-MM-TT", date, { date = it; confirmed = false })
        Field("Stornogrund", reason, { reason = it; confirmed = false })
        Check("Diese vollständige Gegenbuchung ausdrücklich bestätigen", confirmed) { confirmed = it }
        SaveButton("Vorgang stornieren", blocked || details == null || details?.reversal != null) {
            val original = selected; val day = date; val note = reason; val accepted = confirmed
            model.save(key) { reverse(key, ReversalInput(original, day, note), accepted) }
        }
    }
}

@Composable
internal fun IdPicker(label: String, items: List<Pair<String, String>>, selected: String, onChoose: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth().testTag(label)) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelSmall)
                Text(items.find { it.first == selected }?.second ?: "Bitte wählen")
            }
        }
        DropdownMenu(open, { open = false }) { items.forEach { item ->
            DropdownMenuItem(text = { Text(item.second) }, onClick = { onChoose(item.first); open = false }, modifier = Modifier.testTag("choose_${item.first}"))
        } }
    }
}
internal fun operationLabel(kind: String): String = when (kind) {
    "RECEIPT" -> "Zugang"; "CONSUMPTION" -> "Verzehr"; "TRANSFER" -> "Umlagerung"
    "WASTE" -> "Entsorgung"; "STOCK_COUNT" -> "Istzählung"; "PRODUCTION" -> "Herstellung"; "REVERSAL" -> "Storno"
    "STORAGE_CAPACITY_CHECK_V1" -> "Physische Lagerkapazität geprüft"
    else -> kind
}
internal fun movementLabel(kind: MovementKind): String = when (kind) {
    MovementKind.RECEIPT -> "Zugang"; MovementKind.CONSUMPTION -> "Verzehr"; MovementKind.WASTE -> "Entsorgung"
    MovementKind.PRODUCTION_INPUT -> "Zutat für Herstellung"; MovementKind.PRODUCTION_OUTPUT -> "Hergestellte Portionen"
    MovementKind.TRANSFER -> "Umlagerung"; MovementKind.CORRECTION -> "Korrektur / Gegenbuchung"
}
