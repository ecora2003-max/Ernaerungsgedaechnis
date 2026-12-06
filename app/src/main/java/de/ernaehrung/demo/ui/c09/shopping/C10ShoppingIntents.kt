package de.ernaehrung.demo.ui.c09.shopping

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

internal class C10IntentUi(private val store: C10ShoppingIntentStore, private val scope: CoroutineScope) {
    var entries by mutableStateOf<List<C10IntentEntry>?>(null)
        private set
    var readError by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var generation by mutableIntStateOf(0)
        private set

    suspend fun watch() {
        readError = false; entries = null
        try {
            store.watch().collect { entries = it; readError = false }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { entries = null; readError = true }
    }
    fun retry() { generation += 1 }
    fun execute(success: String, action: suspend C10ShoppingIntentStore.() -> Unit) {
        if (busy || entries == null || readError) return
        busy = true; failed = false; message = null
        scope.launch {
            try {
                store.action()
                entries = store.entries()
                message = success
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { failed = true; message = e.message ?: "Einkaufsliste konnte nicht gespeichert werden." }
            finally { busy = false }
        }
    }
}

@Composable
internal fun rememberC10IntentUi(store: C10ShoppingIntentStore): C10IntentUi {
    val scope = rememberCoroutineScope()
    val ui = remember(store, scope) { C10IntentUi(store, scope) }
    LaunchedEffect(ui, ui.generation) { ui.watch() }
    return ui
}

@Composable
internal fun C10ListSync(report: ShoppingReport, ui: C10IntentUi) {
    var preview by remember { mutableStateOf<Pair<ShoppingReport, List<C10IntentEntry>>?>(null) }
    val entries = ui.entries
    val known = report.items.none { it.need.unknownRequirements > 0 } && !report.hasUnresolvedPlanRequirements
    val canSync = known && entries != null && !ui.busy && !ui.readError
    PrimaryAction("Planbedarf mit Einkaufsliste abgleichen",
        { entries?.let { preview = report to it } },
        Modifier.fillMaxWidth().testTag("c10_shopping_sync"), enabled = canSync)
    if (!known) Text("Ungeklärte Planmengen zuerst prüfen.", style = MaterialTheme.typography.bodySmall)
    preview?.let { (reviewed, rows) ->
        GlassAlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Einkaufsliste abgleichen?") },
            text = { Text("Offener Planbedarf vom ${reviewed.scope.startsOn} bis ${reviewed.scope.endsOn} ersetzt die früheren offenen Planpositionen. Manuelle und abgehakte Einträge bleiben erhalten. Abgehakte Mengen sind noch kein Lagerbestand. Es wird nichts gekauft.") },
            confirmButton = {
                PrimaryAction("Bedarf übernehmen", {
                    preview = null
                    ui.execute("Einkaufsliste abgeglichen. Nichts gekauft.") { syncPlan(reviewed, rows) }
                }, Modifier.testTag("c10_shopping_sync_confirm"), enabled = !ui.busy)
            },
            dismissButton = { GlassTextButton({ preview = null }) { Text("Abbrechen") } },
        )
    }
}

internal data class C10AddRequest(val versionId: String? = null, val amount: Long? = null, val restock: Boolean = false)

@Composable
internal fun C10IntentList(
    ui: C10IntentUi,
    data: LocalDataState,
    onOpenOffers: ((String?) -> Unit)?,
    onOpenPurchases: (() -> Unit)?,
    onOpenScanner: (() -> Unit)?,
    onOpenManualPurchase: ((String?) -> Unit)?,
    purchaseEnabled: Boolean,
    openAdd: C10AddRequest?,
    onOpenAdd: (C10AddRequest?) -> Unit,
) {
    val rows = ui.entries
    ui.message?.let { msg -> Hint(msg, if (ui.failed) Amber else Sage) }
    PrototypeCard(tone = CardTone.Highlight) {
        SectionHeading("Bedarfsliste")
        if (rows != null && rows.isNotEmpty()) {
            val done = rows.count { it.intent.checked }
            Text("$done von ${rows.size} abgehakt", style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { done.toFloat() / rows.size }, modifier = Modifier.fillMaxWidth().height(6.dp))
        } else if (ui.readError) Text("Die Einkaufsliste konnte nicht gelesen werden.")
        else if (rows == null) CircularProgressIndicator()
        else Text("Noch keine Einkaufswünsche. Planbedarf übernehmen oder Artikel hinzufügen.")
        if (ui.readError) SecondaryAction("Erneut laden", ui::retry)
        PrimaryAction("Artikel hinzufügen", { onOpenAdd(C10AddRequest()) },
            Modifier.fillMaxWidth().testTag("c10_shopping_add"), enabled = rows != null && !ui.busy)
    }
    if (openAdd != null) key(openAdd) {
        C10AddIntentDialog(data, openAdd, onDismiss = { onOpenAdd(null) }) { version, label, unit, quantity ->
            ui.execute("Artikel auf die Einkaufsliste gesetzt.") { add(version, label, unit, quantity, openAdd.restock) }
            onOpenAdd(null)
        }
    }
    if (rows != null) {
        val (checked, open) = rows.partition { it.intent.checked }
        for ((title, items) in listOf("Noch einkaufen" to open, "Abgehakt, noch kein Lagerbestand" to checked)) {
            if (items.isEmpty()) continue
            SectionHeading(title)
            PrototypeCard(tone = if (title.startsWith("Abgehakt")) CardTone.Subtle else CardTone.Default) {
                items.forEachIndexed { index, row ->
                    if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    key(row.intent.id) {
                        C10IntentRow(row, !ui.busy, onToggle = {
                            ui.execute(if (it) "Auf der Liste abgehakt, nicht gebucht." else "Wieder offen.") {
                                change(row, checked = it)
                            }
                        }, onRemove = {
                            ui.execute("Vorgemerkten Artikel entfernt.") { change(row, remove = true) }
                        }, onCompare = row.intent.versionId?.let { id ->
                            onOpenOffers?.let { callback -> { callback(id) } }
                        })
                    }
                }
            }
        }
        if (checked.isNotEmpty()) {
            var confirmCheckout by rememberSaveable { mutableStateOf(false) }
            SecondaryAction("Einkauf abschließen", { confirmCheckout = true }, Modifier.fillMaxWidth())
            if (confirmCheckout) GlassAlertDialog(
                onDismissRequest = { confirmCheckout = false },
                title = { Text("Einkauf belegen") },
                text = { Text("Abgehakt bedeutet noch nicht bezahlt oder eingelagert. Bon prüfen oder einen tatsächlich bezahlten Einkauf erfassen. Anschließend die Lagerzugänge gesondert bestätigen.") },
                confirmButton = { PrimaryAction(if (onOpenScanner == null) "Bezahlt erfassen" else "Bon scannen", {
                    confirmCheckout = false
                    if (onOpenScanner != null) onOpenScanner() else onOpenManualPurchase?.invoke(null)
                }, enabled = onOpenScanner != null || purchaseEnabled && onOpenManualPurchase != null) },
                dismissButton = { GlassTextButton({ confirmCheckout = false }) { Text("Abbrechen") } }
            )
        }
    }
    if (onOpenPurchases != null || onOpenOffers != null || onOpenManualPurchase != null) {
        SectionHeading("Preise & Ausgaben")
        PrototypeCard {
            if (onOpenOffers != null) PrototypeRow("Angebote", "Geprüfte Marktangebote", onClick = { onOpenOffers(null) })
            if (onOpenPurchases != null) PrototypeRow("Budget & Bons", "Zahlungen, Einlagerungen und Belege", onClick = onOpenPurchases)
            if (onOpenManualPurchase != null) SecondaryAction("Bezahlten Einkauf ohne Planbezug erfassen", {
                onOpenManualPurchase(null)
            }, Modifier.fillMaxWidth().testTag("c09_shopping_manual_purchase"), enabled = purchaseEnabled)
        }
    }
}

@Composable
private fun C10IntentRow(row: C10IntentEntry, enabled: Boolean, onToggle: (Boolean) -> Unit, onRemove: () -> Unit,
    onCompare: (() -> Unit)?) {
    val item = row.intent
    var menu by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().testTag("c10_shopping_intent_${item.id}"), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 56.dp).testTag("c10_shopping_check_${item.id}")
                .toggleable(value = item.checked, enabled = enabled, role = Role.Checkbox, onValueChange = onToggle),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Checkbox(item.checked, onCheckedChange = null, enabled = enabled)
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.titleMedium,
                    textDecoration = if (item.checked) TextDecoration.LineThrough else TextDecoration.None)
                Text("${Amounts.format(row.remaining)} ${item.unit.label} · " + when (item.kind) {
                    "PLAN" -> "Planbedarf"; "RESTOCK" -> "Vorrat ergänzen"; else -> "Manueller Wunsch"
                }, style = MaterialTheme.typography.bodyMedium)
                if (item.versionId == null) Text("Ohne Produktzuordnung", style = MaterialTheme.typography.bodySmall)
            }
        }
        Box {
            GlassIconButton({ menu = true }, enabled = enabled) { Icon(Icons.Filled.MoreVert, contentDescription = "Optionen für ${item.name}") }
            GlassDropdownMenu(menu, { menu = false }) {
                if (onCompare != null) GlassMenuItem({ Text("Preisvergleich") }, { menu = false; onCompare() })
                GlassMenuItem({ Text("Entfernen") }, { menu = false; remove = true })
            }
        }
    }
    if (remove) PrototypeDialog("Artikel entfernen", "${item.name} aus der Einkaufsliste entfernen? Echte Bestände und Zahlungen bleiben unverändert.",
        "Entfernen", onConfirm = { remove = false; onRemove() }, onDismiss = { remove = false })
}

@Composable
private fun C10AddIntentDialog(data: LocalDataState, request: C10AddRequest, onDismiss: () -> Unit,
    onSave: (String?, String, BaseUnit, Long) -> Unit) {
    val products = data.catalog.map { it.version }.filter { it.source != Source.DEMO }
    var versionId by rememberSaveable { mutableStateOf(request.versionId.orEmpty()) }
    var name by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf(request.amount?.let(Amounts::format).orEmpty()) }
    var freeUnit by rememberSaveable { mutableStateOf(BaseUnit.GRAM) }
    var picker by rememberSaveable { mutableStateOf(false) }
    val version = products.singleOrNull { it.id == versionId }
    val number = runCatching { Amounts.parse(amount) }.getOrNull()
    val unit = version?.baseUnit ?: freeUnit
    val valid = number != null && (version != null || versionId.isEmpty() && !request.restock && name.trim().isNotBlank() && name.trim().length <= 200)
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (request.restock) "Vorrat ergänzen" else "Artikel hinzufügen") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box {
                SecondaryAction(version?.name ?: if (versionId.isEmpty()) "Freitext / Produkt wählen" else "Produkt nicht mehr verfügbar",
                    { picker = true }, Modifier.fillMaxWidth().testTag("c10_shopping_manual_version"))
                GlassDropdownMenu(picker, { picker = false }) {
                    if (!request.restock) GlassMenuItem({ Text("Freitext ohne Zuordnung") }, { versionId = ""; picker = false })
                    products.sortedBy { it.name }.forEach { p ->
                        GlassMenuItem({ Text(p.name) }, { versionId = p.id; picker = false }, Modifier.testTag("c10_choose_${p.id}"))
                    }
                }
            }
            if (versionId.isEmpty() && !request.restock) {
                Field("Artikelname", name, { name = it }, modifier = Modifier.testTag("c10_shopping_manual_name"))
                if (version == null) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BaseUnit.entries.forEach { option ->
                        GlassFilterChip(freeUnit == option, { freeUnit = option }, { Text(option.label) })
                    }
                }
            }
            OutlinedTextField(amount, { amount = it }, label = { Text("Menge in ${unit.label}") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("c10_shopping_manual_amount"))
            Text("Nur Einkaufswunsch. Es wird nichts bezahlt oder eingelagert.", style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { PrimaryAction("Auf Einkaufsliste setzen", {
            if (number != null && valid) onSave(version?.id, version?.name ?: name, unit, number)
        }, Modifier.testTag("c10_shopping_add_confirm"), enabled = valid) },
        dismissButton = { GlassTextButton(onDismiss) { Text("Abbrechen") } }
    )
}

@Composable
internal fun C10BasketComparison(report: ShoppingReport, entries: List<C10IntentEntry>) {
    val choices = remember(report, entries) { runCatching { c10BasketOptions(report, c10BasketNeeds(report, entries)) }.getOrNull() }
    SectionHeading("Einkaufsstrategien")
    if (choices == null) { Hint("Mengen oder Preise überschreiten den zulässigen Bereich."); return }
    if (choices.isEmpty()) { Text("Keine offenen Einkaufspositionen berechnet."); return }
    Text("Nur bestätigte lokale Packungspreise, die am Einkaufstag nachweislich für alle ohne Zusatzbedingungen gelten. Kundenkarten-, App-, Coupon- und sonstige bedingte oder ungeprüfte Preise werden ausgeschlossen. Preisbedingungen unter „Weitere Preis- und Budgetfunktionen“ prüfen.")
    choices.forEach { basket ->
        PrototypeCard {
            Text(basket.merchant?.let { "Ein Geschäft: $it" } ?: "Je Artikel günstigste Packung", style = MaterialTheme.typography.titleMedium)
            Text(basket.total?.let(Money::format) ?: basket.subtotal?.let { "${Money.format(it)} bekannte Teilkosten" } ?: "Preise ungeklärt",
                style = MaterialTheme.typography.headlineSmall)
            Text("${basket.choices.size} von ${basket.choices.size + basket.unpriced.size} Positionen mit vergleichbarem Angebot",
                modifier = Modifier.testTag(if (basket.merchant == null) "c10_compare_all_coverage" else "c10_compare_single_coverage"))
            basket.choices.forEach { choice ->
                val pack = choice.calculation
                PrototypeRow(choice.need.name, "${choice.offer.merchant ?: "Händler unbekannt"} · ${pack.count} × ${Amounts.format(requireNotNull(choice.offer.amount))} ${choice.need.unit.label} · ${Money.format(requireNotNull(pack.costCents))}")
                Text("Übrige Menge: ${Amounts.format(pack.surplus)} ${choice.need.unit.label}", style = MaterialTheme.typography.bodySmall)
            }
            if (basket.unpriced.isNotEmpty()) Text("Preis oder Angebot offen: " + basket.unpriced.joinToString { it.name })
            val remainingBudget = report.budget.remainingBudgetCents
            val subtotal = basket.subtotal
            val total = basket.total
            if (remainingBudget != null && subtotal != null && subtotal > remainingBudget) Hint("Bekannte Teilkosten überschreiten das abgeglichene Restbudget.")
            else if (remainingBudget != null && total != null) Text("Rechnerisches Restbudget danach: ${Money.format(remainingBudget - total)}")
        }
    }
}

/** A real receipt's separate stock booking must be complete before credits are shown.
 * Reconciliation is a user-confirmed list operation using a fresh Room preview.
 */
@Composable
internal fun C10ReceiptReconciliation(purchase: PurchaseView, store: C10ShoppingIntentStore, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    val receiptId = purchase.receipt.id
    var preview by remember(receiptId) { mutableStateOf<List<C10ReceiptMatch>?>(null) }
    var feedback by rememberSaveable(receiptId) { mutableStateOf<String?>(null) }
    var busy by remember(receiptId) { mutableStateOf(false) }
    val hasStored = purchase.cancellation == null && purchase.lines.any { (it.booking != null || it.line.stockOperationId != null) && it.reversedBy == null }
    if (!hasStored) return
    SecondaryAction("Einkaufsliste abgleichen", {
        busy = true; feedback = null
        scope.launch {
            try {
                val matches = store.previewReceipt(receiptId)
                if (matches.isEmpty()) feedback = "Keine offenen Einkaufspositionen mit exakt zugeordneten, eingelagerten Mengen."
                else preview = matches
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) { feedback = e.message ?: "Abgleich konnte nicht geprüft werden." }
            finally { busy = false }
        }
    }, Modifier.fillMaxWidth().testTag("c10_receipt_reconcile_$receiptId"), enabled = enabled && !busy)
    feedback?.let { Text(it) }
    preview?.let { matches ->
        GlassAlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Gekaufte Mengen abgleichen?") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Nur passende, bereits eingelagerte Mengen werden zugeordnet. Restmengen bleiben offen. Es entsteht keine zweite Zahlung oder Einlagerung.")
                matches.forEach { match -> PrototypeRow(match.name, "${Amounts.format(match.record.amount)} ${match.unit.label}") }
            } },
            confirmButton = { PrimaryAction("Abgleich bestätigen", {
                preview = null; busy = true
                scope.launch {
                    try {
                        store.reconcileReceipt(receiptId, matches, true)
                        feedback = "Einkaufsliste abgeglichen. Vorrat und Zahlung unverändert."
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (e: Exception) { feedback = e.message ?: "Abgleich fehlgeschlagen." }
                    finally { busy = false }
                }
            }, Modifier.testTag("c10_receipt_reconcile_confirm"), enabled = enabled && !busy) },
            dismissButton = { GlassTextButton({ preview = null }) { Text("Abbrechen") } }
        )
    }
}
