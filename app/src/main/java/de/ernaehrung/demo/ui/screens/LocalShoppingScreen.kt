package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.math.BigInteger
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.shopping.C09ShoppingOverview
import de.ernaehrung.demo.ui.c09.shopping.comparableC09Quotes
import de.ernaehrung.demo.ui.c09.shopping.c09ShoppingHorizon
import de.ernaehrung.demo.ui.c09.shopping.rememberC10IntentUi
import de.ernaehrung.demo.ui.c09.shopping.c10UnrestrictedPlanReport
import de.ernaehrung.demo.ui.c09.shopping.c10UnrestrictedPrice

/** Preview only: no budget claim without a reconciled expense balance and known other basket lines. */
internal fun shoppingCandidateBudgetAfter(report: ShoppingReport, item: ShoppingLine, candidate: ShoppingQuote): Long? {
    val remaining = report.budget.remainingBudgetCents ?: return null
    if (report.budget.issue != null || report.hasUnresolvedPlanRequirements || item.need.unknownRequirements > 0 ||
        candidate.issues.isNotEmpty() || candidate.exactPackCount == null) return null
    val cost = candidate.costCents ?: return null
    val otherLines = report.items.filter { it.need.versionId != item.need.versionId }
    if (otherLines.any { it.need.unknownRequirements > 0 || it.issues.isNotEmpty() ||
            it.calculatedCostCents == null }) return null
    val otherCosts = otherLines.fold(BigInteger.ZERO) { total, line ->
        total + BigInteger.valueOf(line.calculatedCostCents!!)
    }
    val basketCost = otherCosts + BigInteger.valueOf(cost)
    if (basketCost !in BigInteger.ZERO..BigInteger.valueOf(Money.MAX_CENTS)) return null
    val balance = BigInteger.valueOf(remaining) - basketCost
    return balance.takeIf { it >= BigInteger.valueOf(Long.MIN_VALUE) &&
        it <= BigInteger.valueOf(Long.MAX_VALUE) }?.toLong()
}

@Composable
internal fun LocalShoppingScreen(data: LocalDataState, blocked: Boolean, operationId: String, model: LocalDataViewModel,
    onOpenOffers: ((String?) -> Unit)? = null, onOpenScanner: (() -> Unit)? = null,
    onOpenManualPurchase: ((String?) -> Unit)? = null,
    onOpenPlan: (() -> Unit)? = null, onOpenPurchases: (() -> Unit)? = null,
    onOpenPurchase: ((ShoppingLine,ShoppingScope) -> Unit)? = null) {
    val ui by model.shopping.collectAsStateWithLifecycle()
    val guard = rememberUpdatedState(blocked); val operation = rememberUpdatedState(operationId)
    val c09 = LocalC09Enabled.current
    val horizons = if (c09) PlanningHorizons.daysByLabel + ("14 Tage" to 14L) else PlanningHorizons.daysByLabel
    val applied = remember(model) { model.appliedShoppingScope() }
    var start by rememberSaveable { mutableStateOf(applied.startsOn) }
    var purchase by rememberSaveable { mutableStateOf(applied.purchaseOn) }
    var horizon by rememberSaveable { mutableStateOf((if (c09) c09ShoppingHorizon(applied) else PlanningHorizons.labelForRange(applied.startsOn, applied.endsOn)).orEmpty()) }
    var budget by rememberSaveable { mutableStateOf(applied.budgetId.orEmpty()) }
    val report = ui.report
    val days = horizons[horizon]
    val settings: @Composable () -> Unit = {
        Field("Bedarf ab JJJJ-MM-TT", start, { start = it },modifier = Modifier.testTag("shopping_start_input"))
        WrappingChoices(horizons.keys.toList(), horizon, "shopping_horizon_") { horizon = it }
        Field("Geplanter Einkaufstag JJJJ-MM-TT", purchase, { purchase = it },modifier = Modifier.testTag("shopping_purchase_input"))
        val budgets = report?.budgets.orEmpty()
        val superseded = budgets.mapNotNull { it.supersedesId }.toSet()
        IdPicker("Budget für Einkaufsvergleich", listOf("" to "Kein Budget gewählt") + budgets.filter { it.id !in superseded }.map {
            it.id to "${it.label ?: "Altes Budget"} · ${it.startsOn}–${it.endsOn} · ${it.amountCents?.let { value -> if (it.currency == "EUR") Money.format(value) else "Währung ungeklärt" } ?: "Betrag ungeklärt"}"
        }, budget) { budget = it }
        if (days != null) Action("Einkaufsliste anzeigen", true) {
            model.showShopping(start, days, purchase, budget.takeIf(String::isNotEmpty))
        } else Text("Zeitraum auswählen.")
    }
    if (c09) {
        Heading("Einkauf", "Bedarf, Angebote und Belege")
        val intents = rememberC10IntentUi(model.c10ShoppingIntents)
        if (report != null) {
            C09ShoppingOverview(report, data, onOpenOffers, onOpenScanner, onOpenManualPurchase, !blocked, onChangeHorizon = { label ->
                val scope = report.scope
                if (label != c09ShoppingHorizon(scope)) {
                    start = scope.startsOn
                    purchase = scope.purchaseOn
                    budget = scope.budgetId.orEmpty()
                    horizon = label
                    model.showShopping(scope.startsOn, horizons.getValue(label), scope.purchaseOn, scope.budgetId)
                }
            }, configureScope = settings, intents = intents, onOpenPlan = onOpenPlan, onOpenPurchases = onOpenPurchases) { line ->
                key(operationId, line.need.versionId, report.scope) {
                    ShoppingItem(line, report, guard, operation, model, onOpenPurchase)
                }
            }
        } else if (ui.error != null) settings()
    } else {
        Heading("Einkaufsvorschläge", "Offener Restbedarf · Packungen · Preisangaben")
        Hint("Diese Liste plant einen Einkauf. Auswahl und Abhaken buchen weder Kauf, Ausgabe noch Zugang. Abgehakte Positionen bleiben in Bedarf und Kostenschätzung enthalten.", Sage)
        settings()
    }
    ui.error?.let { Hint(it) }
    val purchaseHandoff by model.shoppingPurchaseHandoffState.collectAsStateWithLifecycle()
    purchaseHandoff.error?.let { Hint(it) }
    if (report == null) { if (ui.error == null) CircularProgressIndicator(); return }
    Text("Angezeigt: Bedarf ${report.scope.startsOn}–${report.scope.endsOn}, Einkauf ${report.scope.purchaseOn}, Bestandsstand ${report.asOf}",Modifier.testTag("shopping_applied_scope"))
    val firstNeed = report.items.mapNotNull { it.firstNeededOn }.minOrNull()
    if (firstNeed != null && firstNeed < report.scope.purchaseOn) {
        Text("Erster offener Bedarf am $firstNeed, vor dem geplanten Einkauf am ${report.scope.purchaseOn}.",
            Modifier.testTag("shopping_early_need"))
        val scope = report.scope
        val appliedForm = start.trim() == scope.startsOn && purchase.trim() == scope.purchaseOn &&
            horizon == (if (c09) c09ShoppingHorizon(scope) else PlanningHorizons.labelForRange(scope.startsOn, scope.endsOn)) && budget == scope.budgetId.orEmpty()
        if (days != null) Action("Einkaufstag auf $firstNeed vorziehen", appliedForm, "shopping_use_first_need") {
            purchase = firstNeed
            model.showShopping(scope.startsOn, days, firstNeed, scope.budgetId)
        }
    }
    androidx.compose.runtime.key(operationId) {
        val current = rememberUpdatedState(report)
        if (c09) Fold("Weitere Preis- und Budgetfunktionen") {
            ShoppingPriceEditor(data, current, guard, operation, model)
            ShoppingBudgetEditor(current, guard, operation, model)
        } else {
            ShoppingPriceEditor(data, current, guard, operation, model)
            ShoppingBudgetEditor(current, guard, operation, model)
        }
    }
    if (c09) Fold("Gespeicherte Kosten und Budget prüfen") {
        Hint("Standardberechnung: nur nachweislich allgemein verfügbare Preise. Andere Preisfassungen bleiben zur manuellen Prüfung gespeichert.")
        ShoppingBudgetSummary(c10UnrestrictedPlanReport(report))
    }
    else ShoppingBudgetSummary(report)
    if (c09) return
    if (report.items.isEmpty()) Text("Keine aktuelle Produktfehlmenge in diesem Ausschnitt. Das bestätigt keine vollständig geplante Ernährung.")
    report.items.forEach { line ->
        androidx.compose.runtime.key(operationId, line.need.versionId, report.scope) {
            ShoppingItem(line, report, guard, operation, model,onOpenPurchase)
        }
    }
    Hint("Vor einem Kauf Haltbarkeit bis zum Bedarfstermin, tatsächlichen Lagerplatz und Überschüsse prüfen. Große Packungen sind nicht automatisch wirtschaftlicher. Keine automatische Bestellung, keine erfundene Umrechnung.", Sage)
}

@Composable
private fun ShoppingBudgetSummary(report: ShoppingReport) {
    Panel {
        Section("Kosten der gespeicherten Auswahl", "Geschätzte Einkaufskosten, keine bezahlten Ausgaben")
        Text("Berechnete Teilsumme: ${report.knownSubtotalCents?.let(Money::format) ?: "Zahlenbereich ungeklärt"}", Modifier.testTag("shopping_subtotal"))
        Text("Voraussichtliche Gesamtkosten: ${report.estimatedTotalCents?.let(Money::format) ?: "Ungeklärt"}", Modifier.testTag("shopping_total"))
        if (report.incomplete) Hint("Unvollständige Schätzung: fehlende Mengen, Preis-/Packungsangaben oder Terminprobleme bleiben offen.")
        KV("Bestätigte Budgetobergrenze", report.budget.usableLimitCents?.let(Money::format) ?: "Ungeklärt")
        report.budget.issue?.let { Text(it) }
        val excess = report.budget.knownCostsOverLimitCents
        val expenseStatus = when {
            report.budget.issue != null -> "Ausgabenabgleich: gültiges Budget erforderlich."
            report.budget.expensesThroughOn == null -> "Für diese Budgetfassung liegt kein auswertbarer Ausgabenzeitraum bis heute vor."
            report.budget.paidTotalCents != null -> "Ausgaben bis ${report.budget.expensesThroughOn} vollständig abgeglichen."
            else -> "Ausgaben bis ${report.budget.expensesThroughOn} nicht vollständig abgeglichen."
        }
        if (excess != null && excess > 0) {
            val exactInputs = report.estimatedTotalCents != null && report.budget.paidTotalCents != null
            val amount = Money.format(excess)
            val warning = if (exactInputs)
                "Voraussichtlicher Einkauf und vollständig abgeglichene Ausgaben überschreiten die Budgetobergrenze um $amount."
            else "Bekannte Einkaufskosten und erfasste Ausgaben überschreiten die Budgetobergrenze um mindestens $amount."
            Box(Modifier.testTag("shopping_budget_excess").semantics(mergeDescendants = true) {}) { Hint(warning) }
        }
        KV("Erfasste Ausgaben im Budgetzeitraum bis ${report.budget.expensesThroughOn ?: "ungeklärt"}", report.budget.knownPaidCents?.let(Money::format) ?: "Ungeklärt")
        Text(expenseStatus, Modifier.testTag("shopping_budget_expense_status"))
        val remaining = report.budget.remainingBudgetCents?.let(Money::format) ?: if (
            report.budget.issue == null && report.budget.expensesThroughOn != null
        ) "ungeklärt. Ausgaben unter Käufe für den Budgetzeitraum bis heute vollständig abgleichen." else "ungeklärt."
        Text("Verbleibendes Budget: $remaining", Modifier.testTag("shopping_budget_remaining"))
        KV("Nach offenem geplantem Einkauf", report.budget.afterPlannedCents?.let(Money::format) ?: "Ungeklärt")
    }
}

@Composable
private fun ShoppingItem(line: ShoppingLine, report: ShoppingReport, blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel,
    onOpenPurchase: ((ShoppingLine,ShoppingScope) -> Unit)?) {
    val scope = report.scope
    val c10 = LocalC09Enabled.current
    val budgetReport = if (c10) remember(report) { c10UnrestrictedPlanReport(report) } else report
    var selected by rememberSaveable(line.snapshot) { mutableStateOf(line.offer?.id.orEmpty()) }
    var checked by rememberSaveable(line.snapshot) { mutableStateOf(line.checked) }
    val current = rememberUpdatedState(line)
    Panel {
        val item = current.value
        Section(item.need.name, "${item.firstNeededOn ?: "Termin ungeklärt"} bis ${item.lastNeededOn ?: "Termin ungeklärt"}")
        Text("Bekannte Fehlmenge: ${Amounts.format(item.need.knownMissing)} ${item.need.unit.label}${if (item.need.unknownRequirements > 0) " + weitere Menge ungeklärt" else ""}",Modifier.testTag("shopping_need_${item.need.versionId}"))
        ShoppingDemandSchedule(item, scope.purchaseOn)
        if (onOpenPurchase != null) Action("Neuen bezahlten Einkauf mit diesem Artikel erfassen",!blocked.value,
            "shopping_record_purchase_${item.need.versionId}") { onOpenPurchase(item,scope) }
        Text(if (item.checked) "Gespeichert: auf Liste abgehakt · kein Kauf" else "Gespeichert: nicht abgehakt", Modifier.testTag("shopping_checked_${item.need.versionId}"))
        if (item.staleCheck) Hint("Frühere Markierung ist nach Datenänderung veraltet. Mengen und Preis erneut prüfen.")
        val paidHistory by model.historicalPaid.collectAsStateWithLifecycle()
        Action("Eigene vergangene Bezahlpreise ansehen", true) {
            model.showHistoricalPaidForShopping(item.need.versionId, scope.purchaseOn)
        }
        if (paidHistory.scope?.productVersionId == item.need.versionId &&
            paidHistory.scope?.targetPurchaseOn == scope.purchaseOn) {
            if (paidHistory.busy) Text("Private Bezahlpreishistorie wird gelesen.")
            paidHistory.error?.let { Hint(it) }
            paidHistory.report?.let { history ->
                Text(
                    "Private historische Bezahlpreise: ${history.references.size} belegte Positionen; " +
                        "niedrigster Preis je bestätigter Kaufeinheit: " +
                        (history.lowestHistoricalUnitPriceCents?.let(Money::format) ?: "unbekannt"),
                    Modifier.testTag("shopping_paid_history_${item.need.versionId}")
                )
                Hint("Nur früher tatsächlich bezahlte eigene Preise bis zum gewählten Kaufdatum. " +
                    "Kein aktuelles Angebot, keine bestätigte Filiale, kein automatischer Einkauf.")
            }
        }
        // Only locally entered, already validated pack quotes are candidates. Private paid
        // history has no confirmed matching physical pack basis and is never a live offer.
        val comparable = if (c10) comparableC09Quotes(item, report) else if (item.need.unknownRequirements == 0) item.quotes.filter { quote ->
            quote.offer != null && quote.costCents != null && quote.costCents >= 0L &&
                quote.exactPackCount != null && quote.issues.isEmpty()
        }.sortedWith(compareBy({ it.costCents!! }, { it.offer!!.id })) else emptyList()
        Section("Offline-Packungsvergleich", "Nur lokal erfasste, berechenbare Preisfassungen für denselben bekannten Bedarf")
        if (item.need.unknownRequirements > 0) {
            Hint("Weitere Bedarfsmengen sind unbekannt. Kein belastbarer günstigster Gesamtvorschlag.")
        } else if (comparable.size < 2) {
            Hint("Weniger als zwei vollständig berechenbare Packungsalternativen. Kein belastbarer Preisvergleich.")
        } else {
            val best = comparable.first()
            Text(
                "Günstigste bekannte Packungskosten für diese Fehlmenge: ${Money.format(best.costCents!!)} " +
                    "(${best.offer?.merchant ?: "Händler unbekannt"}). Kein Marktbestpreis.",
                Modifier.testTag("shopping_cheapest_${item.need.versionId}")
            )
        }
        if (comparable.isNotEmpty() && comparable.none { shoppingCandidateBudgetAfter(budgetReport, item, it) != null }) {
            Hint("Budgetwirkung nicht berechenbar: Budgetausgaben müssen vollständig abgeglichen, Planbedarf geklärt, alle Listenpositionen bepreist und der Gesamtbetrag darstellbar sein.")
        }
        comparable.forEach { candidate ->
            val offer = candidate.offer!!
            val packCount = if (candidate.exactPackCount == 1L) "1 Packung" else "${candidate.exactPackCount} Packungen"
            Text(
                "${offer.merchant ?: "Händler unbekannt"} · $packCount · " +
                    "${Money.format(candidate.costCents!!)} für die bekannte Fehlmenge" +
                    " · Überschuss ${candidate.surplus?.let(Amounts::format) ?: "ungeklärt"} ${item.need.unit.label}" +
                    if (offer.id == selected) " · zur Prüfung ausgewählt" else "",
                Modifier.testTag("shopping_comparison_${offer.id}")
            )
            shoppingCandidateBudgetAfter(budgetReport, item, candidate)?.let { balance ->
                Text(
                    "Rechnerischer Budgetrest nach dieser Wahl: ${Money.format(balance)} · nur vollständig bekannte Positionen, keine Kauf- oder Budgetfreigabe.",
                    Modifier.testTag("shopping_budget_candidate_${offer.id}")
                )
                if (balance < 0L) Hint("Bekannte Einkaufskosten überschreiten mit dieser Packungswahl das abgeglichene Restbudget.")
            }
            Action("Packungsalternative prüfen ${offer.id.take(8)}", true) {
                selected = offer.id; checked = false
            }
        }
        Hint("Private Bezahlpreishistorie ist nur ein Rückblick pro bestätigter Kaufeinheit; " +
            "ohne geprüfte gleiche Mengenbasis kein numerischer Vergleich mit Packungspreisen. " +
            "Die Auswahl wird erst nach gesondertem Speichern zum Einkaufsvorschlag, niemals zum Kauf.", Sage)
        IdPicker("Packungs-/Preisfassung ${item.need.versionId.take(8)}", listOf("" to "Keine Preisfassung") + item.alternatives.map {
            it.id to "${it.merchant ?: "Händler unbekannt"} · ${it.amount?.let(Amounts::format) ?: "Menge ungeklärt"} ${item.need.unit.label} · ${it.totalCents?.let { cents -> if (it.currency == "EUR") Money.format(cents) else "Währung ungeklärt" } ?: "Preis unbekannt"} · ${it.id.take(8)}" +
                if (c10) " · ${report.accessOf(it.id).label}" else ""
        }, selected) { selected = it; checked = false }
        val quote = item.quotes.find { it.offer?.id == selected }
        if (quote != null) {
            if (c10 && quote.offer?.let { !c10UnrestrictedPrice(report, it) } == true) {
                Hint("Nur hypothetische Kosten dieser manuell gewählten Preisfassung. Sie bleibt auch nach dem Speichern außerhalb der Standardsumme und des automatischen Vergleichs.")
            } else Text("Vorschau der Auswahl · erst Speichern übernimmt sie in die Gesamtsumme.")
            Text("${if (quote.exactPackCount == null) "Mindestens bekannte Packungen" else "Ganze Packungen"}: ${quote.packsForKnownNeed?.toString() ?: "Ungeklärt"}", Modifier.testTag("shopping_packs_${item.need.versionId}"))
            KV("Kaufmenge für bekannte Fehlmenge", quote.purchasedAmount?.let { "${Amounts.format(it)} ${item.need.unit.label}" } ?: "Ungeklärt")
            KV("Überschuss gegenüber bekannter Fehlmenge", quote.surplus?.let { "${Amounts.format(it)} ${item.need.unit.label}" } ?: "Ungeklärt")
            Text("Kosten dieser Auswahl: ${quote.costCents?.let(Money::format) ?: "Ungeklärt"}", Modifier.testTag("shopping_cost_${item.need.versionId}"))
            Text("Grundlage: ${quote.offer?.basisDescription ?: "Unbekannt"}; beobachtet ${quote.offer?.observedOn ?: "Unbekannt"}")
            Text("Preis gültig ${quote.offer?.validFrom ?: "Ungeklärt"} bis ${quote.offer?.validUntil ?: "Ungeklärt"}")
            quote.issues.forEach { Text(it.label, color = MaterialTheme.colorScheme.error) }
            ShoppingPackFeasibility(model, scope, item, quote)
        } else Text("Packungs-/Preisfassung auswählen oder die fehlenden Angaben unten erfassen.")
        Check("Auf Einkaufsliste abhaken ${item.need.versionId.take(8)} · kein Kauf", checked) { checked = it }
        SaveButton("Auswahl / Markierung speichern ${item.need.versionId.take(8)}", blocked.value) {
            val key = operation.value
            val input = ShoppingMarkInput(scope, item.need.versionId, selected.takeIf(String::isNotEmpty), checked, item.snapshot)
            model.save(key) { markShopping(key, input) }
        }
    }
}

@Composable
private fun ShoppingDemandSchedule(item: ShoppingLine, purchaseOn: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("shopping_demand_dates_${item.need.versionId}")) {
        Text(if (expanded) "Bedarf je Plantermin ausblenden" else "Bedarf je Plantermin anzeigen")
    }
    if (!expanded) return
    for (demand in item.demands) {
        val unit = item.need.unit.label
        Text("${demand.date} · ${demand.label}", style = MaterialTheme.typography.titleSmall)
        if (demand.required == null || demand.missing == null) {
            Text("Bedarf und Fehlmenge ungeklärt")
        } else {
            Text("Bedarf ${Amounts.format(demand.required)} $unit · aus Vorrat ${Amounts.format(demand.covered)} $unit · " +
                "fehlen ${Amounts.format(demand.missing)} $unit")
        }
        if (demand.date < purchaseOn) Text("Vor dem geplanten Einkauf fällig")
    }
}
