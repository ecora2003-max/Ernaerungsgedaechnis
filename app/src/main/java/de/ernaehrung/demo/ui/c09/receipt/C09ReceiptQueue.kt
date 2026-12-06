package de.ernaehrung.demo.ui.c09.receipt

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.local.PurchaseView
import de.ernaehrung.demo.data.local.ReceiptScanView
import de.ernaehrung.demo.data.recognition.ReceiptParser
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.screens.WrappingChoices
import de.ernaehrung.demo.ui.screens.captureLabel

@Composable
internal fun C09ReceiptQueue(scans: List<ReceiptScanView>, onReview: (String) -> Unit, onPurchases: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf("Offen") }
    val open = scans.count { it.resolution == null }
    Section("Gespeicherte Bonentwürfe", "$open offen · ${scans.size - open} abgeschlossen")
    WrappingChoices(listOf("Offen", "Abgeschlossen"), filter, "c09_receipt_queue_") { filter = it }
    val visible = scans.filter { (it.resolution == null) == (filter == "Offen") }
    if (visible.isEmpty()) Text(if (filter == "Offen") "Keine offenen Bonentwürfe." else "Keine abgeschlossenen Bonentwürfe.")
    visible.forEach { draft -> key(draft.scan.operationId) {
        val scan = draft.scan
        val proposal = remember(scan.rawText) { runCatching { ReceiptParser.parse(scan.rawText) }.getOrNull() }
        Panel(Modifier.testTag("c09_receipt_draft_${scan.operationId}")) {
            Section(proposal?.merchant ?: "Händler ungeklärt", captureLabel(scan.method))
            Text("${proposal?.purchasedOn ?: "Datum ungeklärt"} · Gelesener Betrag ${proposal?.totalCents?.let(Money::format) ?: "unbekannt"}")
            when {
                draft.resolution == null -> Action("Bonentwurf prüfen", true, "Bonentwurf prüfen ${scan.operationId.take(8)}") { onReview(scan.operationId) }
                draft.resolution.receiptId != null -> {
                    Badge("Als Kauf übernommen", Sage)
                    Action("Käufe und Einlagerungen öffnen", true, "c09_receipt_purchases_${scan.operationId}", onPurchases)
                }
                else -> Badge("Entwurf verworfen", Amber)
            }
        }
    } }
}

@Composable
internal fun C09PurchaseStatus(purchase: PurchaseView) {
    val booked = purchase.lines.count { (it.booking != null || it.line.stockOperationId != null) && it.reversedBy == null }
    val reversed = purchase.lines.count { it.reversedBy != null }
    val open = purchase.lines.size - booked - reversed
    Badge(if (purchase.cancellation == null) "Zahlung bestätigt" else "Zahlung storniert", if (purchase.cancellation == null) Sage else Amber)
    if (purchase.lines.isNotEmpty()) {
        val states = buildList {
            if (booked > 0) add("$booked eingelagert")
            if (open > 0) add(if (purchase.cancellation == null) "$open ohne Lagerzugang" else "$open ohne Buchung")
            if (reversed > 0) add("$reversed Lagerzugänge storniert")
        }
        Text(states.joinToString(" · "), Modifier.testTag("c09_purchase_stock_${purchase.receipt.id}"),
            style = MaterialTheme.typography.bodyMedium)
    }
}
