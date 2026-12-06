package de.ernaehrung.demo.ui.c09.shopping

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.local.ShoppingLine
import de.ernaehrung.demo.data.local.ShoppingReport
import de.ernaehrung.demo.data.local.c10AmountSum
import de.ernaehrung.demo.data.local.c10OpenPlanAmount
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import de.ernaehrung.demo.ui.screens.WrappingChoices

@Composable
internal fun C09ShoppingOverview(
    report: ShoppingReport,
    data: LocalDataState,
    onOpenOffers: ((String?) -> Unit)?,
    onOpenScanner: (() -> Unit)?,
    onOpenManualPurchase: ((String?) -> Unit)?,
    purchaseEnabled: Boolean,
    onChangeHorizon: (String) -> Unit,
    configureScope: @Composable () -> Unit,
    intents: C10IntentUi,
    onOpenPlan: (() -> Unit)? = null,
    onOpenPurchases: (() -> Unit)? = null,
    details: @Composable (ShoppingLine) -> Unit
) {
    val items = remember(report) { report.items.sortedWith(compareBy({ it.firstNeededOn == null }, { it.firstNeededOn }, { it.need.name })) }
    val standardPlan = remember(report) { c10UnrestrictedPlanReport(report) }
    val priced = standardPlan.items.count { it.calculatedCostCents != null }
    val entries = intents.entries
    val needs = remember(report, entries) { entries?.let { runCatching { c10BasketNeeds(report, it) }.getOrNull() } }
    var expandedId by rememberSaveable(report.scope) { mutableStateOf<String?>(null) }
    var showComparison by rememberSaveable { mutableStateOf(false) }
    var add by remember { mutableStateOf<C10AddRequest?>(null) }
    PrototypeCard(Modifier.testTag("c09_shopping_overview"), tone = CardTone.Highlight) {
        Text("Dein nächster Einkauf", style = MaterialTheme.typography.titleLarge)
        Text("Aus Mahlzeitenplan und offenen Einkaufswünschen berechnet")
        Text("Bedarf ${report.scope.startsOn} – ${report.scope.endsOn} · Einkauf am ${report.scope.purchaseOn}")
        WrappingChoices(listOf("1 Tag", "7 Tage", "14 Tage"), c09ShoppingHorizon(report.scope).orEmpty(), "c09_shopping_range_", onChangeHorizon)
        Text(when {
            needs != null && needs.isNotEmpty() -> "${needs.size} Lebensmittel benötigt"
            items.isEmpty() && report.hasUnresolvedPlanRequirements -> "Bedarf noch ungeklärt"
            items.isEmpty() -> "Keine bekannte Produktfehlmenge"
            else -> "${items.size} Lebensmittel im Planbedarf"
        }, style = MaterialTheme.typography.titleMedium)
        items.forEach { line ->
            key(line.need.versionId) {
                val need = line.need
                val picked = runCatching { c10AmountSum(entries.orEmpty().filter {
                    it.intent.versionId == need.versionId && it.intent.kind != "RESTOCK" && it.intent.checked
                }.map { it.remaining }) }.getOrNull()
                val manual = runCatching { c10AmountSum(entries.orEmpty().filter {
                    it.intent.versionId == need.versionId && it.intent.kind == "MANUAL" && !it.intent.checked
                }.map { it.remaining }) }.getOrNull()
                val missing = if (need.knownMissing > 0) "${Amounts.format(need.knownMissing)} ${need.unit.label} fehlen" else "Fehlmenge ungeklärt"
                PrototypeRow("${need.name} · Planbedarf", buildString {
                    append(missing)
                    if (need.unknownRequirements > 0) append(" · weitere Menge offen")
                    if (manual == null || picked == null) append(" · zusätzliche Listenmengen ungeklärt")
                    if (manual != null && manual > 0) append(" · ${Amounts.format(manual)} ${need.unit.label} manuell vorgesehen")
                    if (picked != null && picked > 0) append(" · ${Amounts.format(picked)} ${need.unit.label} abgehakt, noch kein Lagerbestand")
                }, modifier = Modifier.testTag("c09_shopping_need_${need.versionId}").semantics(mergeDescendants = true) {})
                GlassOutlinedButton({ expandedId = if (expandedId == need.versionId) null else need.versionId },
                    Modifier.testTag("c09_shopping_detail_${need.versionId}")) {
                    Text(if (expandedId == need.versionId) "Details schließen" else "Bedarf und Packungen prüfen")
                }
                if (onOpenOffers != null) GlassTextButton({ onOpenOffers(need.versionId) },
                    Modifier.testTag("c09_shopping_offer_${need.versionId}")) { Text("Marktangebote für ${need.name} ansehen") }
                if (expandedId == need.versionId) details(line)
            }
        }
        if (report.hasUnresolvedPlanRequirements) Text("Weitere Planmengen sind ungeklärt.")
        // Keep the separately calculated legacy plan-only price evidence as information, not a combined basket total.
        val subtotal = when {
            standardPlan.knownSubtotalCents == null -> "Betrag außerhalb des Zahlenbereichs"
            priced == 0 && (items.isNotEmpty() || report.hasUnresolvedPlanRequirements) -> "Noch keine berechenbare Position"
            else -> Money.format(standardPlan.knownSubtotalCents)
        }
        KV("Bekannte Teilkosten des Plans ohne Zusatzbedingungen · $priced von ${items.size} Positionen", subtotal)
        if (items.any { it.offer != null && !c10UnrestrictedPrice(report, it.offer) })
            Text("Gespeicherte Preiswahlen mit ungeklärten oder bedingten Preisen stehen in den Details, nicht in dieser Summe.")
        if (onOpenPlan != null) SecondaryAction("Mahlzeitenplan ansehen", onOpenPlan, Modifier.fillMaxWidth())
        if (items.isNotEmpty() || entries.orEmpty().any { it.intent.kind == "PLAN" && !it.intent.checked }) {
            val unsynced = entries?.let { rows -> runCatching {
                val expected = items.associate { line -> line.need.versionId to c10OpenPlanAmount(line.need.knownMissing, line.need.versionId, rows) }
                val listed = rows.filter { it.intent.kind == "PLAN" && !it.intent.checked && it.intent.versionId != null }
                    .groupBy { requireNotNull(it.intent.versionId) }.mapValues { (_, rows) -> c10AmountSum(rows.map { it.remaining }) }
                (expected.keys + listed.keys).any { (expected[it] ?: 0L) != (listed[it] ?: 0L) }
            }.getOrDefault(true) }
            if (unsynced == true) Text("Gespeicherte offene Planpositionen weichen vom aktuellen Bedarf ab. Bitte abgleichen.")
            C10ListSync(report, intents)
        }
        SecondaryAction(if (showComparison) "Einkaufsvergleich schließen" else "Einkauf optimieren",
            { showComparison = !showComparison }, Modifier.fillMaxWidth(),
            enabled = entries != null && !needs.isNullOrEmpty())
        if (onOpenScanner != null) GlassTextButton(onOpenScanner, modifier = Modifier.testTag("c09_shopping_scan")) { Text("Bon scannen") }
        if (onOpenOffers != null) GlassTextButton({ onOpenOffers(null) }, modifier = Modifier.testTag("c09_shopping_offers")) { Text("Marktangebote öffnen") }
    }
    if (showComparison && entries != null) C10BasketComparison(report, entries)
    Fold("Vorrat ergänzen") {
        val hints = remember(data, report) { c09RestockHints(data, report) }
        Text("Produkte ohne gebuchten Restbestand, die du in den letzten sieben Tagen mehrfach verwendet hast.")
        if (hints.isEmpty()) Text("In den zuletzt erfassten Vorgängen gibt es dafür keinen belegten Hinweis.")
        for (hint in hints) {
            val version = data.catalog.firstOrNull { it.version.id == hint.versionId }?.version ?: continue
            Section(hint.name, "In mindestens ${hint.usedOn.size} Herstellungen verwendet · zuletzt ${hint.usedOn.first()}")
            hint.suggestedAmount?.let { Text("Belegte zuletzt verwendete Menge: ${Amounts.format(it)} ${version.baseUnit.label}") }
            SecondaryAction("Zusätzlich auf Einkaufsliste setzen", {
                add = C10AddRequest(hint.versionId, hint.suggestedAmount, restock = true)
            }, Modifier.fillMaxWidth().testTag("c10_restock_add_${hint.versionId}"), enabled = entries != null && !intents.busy)
            if (onOpenManualPurchase != null) GlassTextButton({ onOpenManualPurchase(hint.versionId) },
                enabled = purchaseEnabled, modifier = Modifier.testTag("c09_restock_purchase_${hint.versionId}")) {
                Text("Bereits bezahlten Nachkauf erfassen")
            }
        }
        Text("Die letzten 30 Bestandsbewegungen und 30 Vorgänge liefern die Belege. Keine vollständige Prognose. Zielmenge selbst bestätigen.")
    }
    C10IntentList(intents, data, onOpenOffers, onOpenPurchases, onOpenScanner, onOpenManualPurchase, purchaseEnabled, add) { add = it }
    Fold("Zeitraum, Einkaufstag und Budget") { configureScope() }
}
