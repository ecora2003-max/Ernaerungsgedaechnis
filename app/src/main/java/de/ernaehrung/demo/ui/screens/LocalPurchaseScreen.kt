package de.ernaehrung.demo.ui.screens

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.stock.StockDateField
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.receipt.C09PurchaseStatus
import de.ernaehrung.demo.ui.c09.shopping.C10ReceiptReconciliation

@Composable
internal fun LocalPurchaseScreen(data: LocalDataState, blocked: Boolean, operationId: String, model: LocalDataViewModel) {
    val ui by model.expenses.collectAsStateWithLifecycle()
    val guard = rememberUpdatedState(blocked); val operation = rememberUpdatedState(operationId)
    var start by rememberSaveable { mutableStateOf(AppCalendar.today().withDayOfMonth(1).toString()) }
    var end by rememberSaveable { mutableStateOf(AppCalendar.today().toString()) }
    val c09 = LocalC09Enabled.current
    if (c09) {
        val scope = ui.report?.scope
        LaunchedEffect(scope) {
            if (scope != null) { start = scope.startsOn; end = scope.endsOn }
        }
        Heading("Käufe und Belege", "Bezahlte Einkäufe und Lagerzugänge je Position")
    }
    else {
        Heading("Käufe und Ausgaben", "Manuelle Testereignisse · EUR")
        Hint("Ein bestätigter bezahlter Einkauf zählt einmal als Ausgabe. Belegpositionen werden getrennt ins Lager gebucht. Leere Beträge und Kaufdaten bleiben unbekannt.", Sage)
    }
    key(operationId) { PurchaseEditor(data.versions, guard, operation, model) }
    val periodFields: @Composable () -> Unit = {
        Field("Ausgaben ab JJJJ-MM-TT", start, { start = it })
        Field("Ausgaben bis JJJJ-MM-TT", end, { end = it })
        Action("Ausgabenzeitraum anzeigen", true) { model.showExpenses(start, end) }
    }
    if (c09) Fold("Ausgabenzeitraum wählen") { periodFields() } else periodFields()
    ui.error?.let { Hint(it) }
    val report = ui.report
    if (report == null) { if (ui.error == null) CircularProgressIndicator(); return }
    val expenseSummary: @Composable () -> Unit = {
        Section("Ausgabenabgleich", "${report.scope.startsOn}–${report.scope.endsOn}")
        Text("Erfasste Teilsumme: ${report.knownSubtotalCents?.let(Money::format) ?: "Zahlenbereich ungeklärt"}", Modifier.testTag("expense_subtotal"))
        Text("Vollständig abgeglichene Ausgaben: ${report.totalCents?.let(Money::format) ?: "Ungeklärt"}", Modifier.testTag("expense_total"))
        Text("${report.unknownPurchases} Einkäufe mit ungeklärtem Datum/Betrag/Währung; ${report.unconfirmedReceipts.size} Belege ohne Zahlungsbestätigung.")
        if (report.staleConfirmation) Hint("Früherer Ausgabenabgleich ist nach einer Datenänderung veraltet.")
        Hint("Auch 0 € ist erst nach ausdrücklichem vollständigem Abgleich eine Gesamtausgabe. Undatierte Einkäufe bleiben in jedem Zeitraum prüfpflichtig. Nur den Betrag bestätigen, der tatsächlich zu diesem Ausgabenbereich gehört.", Sage)
        key(operationId, report.snapshot) { ExpenseStatusEditor(rememberUpdatedState(report), guard, operation, model) }
    }
    if (!c09) Panel { expenseSummary() }
    else Section("Einkäufe im Zeitraum", "${report.scope.startsOn} – ${report.scope.endsOn}")
    report.unconfirmedReceipts.forEach { receipt -> key(operationId, receipt.id) {
        LegacyPaymentEditor(receipt, guard, operation, model)
    } }
    if (report.purchases.isEmpty()) Text("Keine bestätigten Einkaufsereignisse in diesem Zeitraum erfasst.")
    report.purchases.forEach { purchase -> key(operationId, purchase.event.operationId) {
        PurchaseHistory(purchase, data, guard, operation, model)
    } }
    if (c09) Panel { expenseSummary() }
}

@Composable
private fun PurchaseEditor(versions: List<ProductVersionEntity>, blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel) {
    var merchant by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var total by rememberSaveable { mutableStateOf("") }
    var originals by rememberSaveable { mutableStateOf(listOf("")) }
    var names by rememberSaveable { mutableStateOf(listOf("")) }
    var prices by rememberSaveable { mutableStateOf(listOf("")) }
    var versionIds by rememberSaveable { mutableStateOf(listOf("")) }
    var reason by rememberSaveable { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    var draftOperationId by rememberSaveable { mutableStateOf(operation.value) }
    var appliedRequestId by remember { mutableStateOf<String?>(null) }
    val handoff by model.shoppingPurchaseHandoffState.collectAsStateWithLifecycle()
    val request = handoff.request
    val versionAvailable = request?.versionId?.let { id -> versions.any { it.id == id } } ?: true
    LaunchedEffect(request?.requestId, versionAvailable) {
        if (request != null && versionAvailable) {
            merchant = ""; date = ""; total = ""; reason = ""
            originals = listOf(""); names = listOf(request.name); prices = listOf(""); versionIds = listOf(request.versionId.orEmpty())
            confirmed = false
            draftOperationId = request.requestId
            appliedRequestId = request.requestId
            model.consumeShoppingPurchase(request.requestId)
        }
    }
    Fold("Bezahlten Einkauf erfassen",openRequest = appliedRequestId) {
        Text("Übernommene Artikel sind eigene Zuordnungsvorschläge. Tatsächliche Angaben selbst prüfen; geplante Mengen, Preise, Händler und Einkaufstage werden nicht als Kaufdaten übernommen.")
        Field("Händler · optional", merchant, { merchant = it; confirmed = false },modifier = Modifier.testTag("purchase_merchant_input"))
        Field("Tatsächliches Kaufdatum JJJJ-MM-TT · optional", date, { date = it; confirmed = false },modifier = Modifier.testTag("purchase_date_input"))
        Field("Tatsächlich bezahlt in EUR · optional", total, { total = it; confirmed = false },modifier = Modifier.testTag("purchase_paid_input"))
        Text("Betrag für diesen Ausgabenbereich eingeben. Nicht aus Positionspreisen oder geschätzten Einkaufskosten ableiten.")
        originals.indices.forEach { index ->
            Text("Belegposition ${index + 1}")
            Field("Originalbontext ${index + 1} · nur wenn lesbar", originals[index], { text -> originals = originals.toMutableList().apply { this[index] = text }; confirmed = false },modifier = Modifier.testTag("purchase_original_$index"))
            Field("Eigene Bezeichnung ${index + 1} · optional", names[index], { text -> names = names.toMutableList().apply { this[index] = text }; confirmed = false },modifier = Modifier.testTag("purchase_name_$index"))
            Field("Positionsbetrag ${index + 1} in EUR · optional", prices[index], { text -> prices = prices.toMutableList().apply { this[index] = text }; confirmed = false },modifier = Modifier.testTag("purchase_price_$index"))
            IdPicker("Produktversion Belegposition ${index + 1}",
                listOf("" to "Produktversion noch ungeklärt") + versions.map {
                    it.id to "${it.name} · v${it.revision} · ${it.id.take(8)}"
                }, versionIds[index]) { selected ->
                versionIds = versionIds.toMutableList().apply { this[index] = selected }
                confirmed = false
            }
        }
        Action("Weitere Belegposition", true) {
            if (originals.size < 200) { originals = originals + ""; names = names + ""; prices = prices + ""; versionIds = versionIds + ""; confirmed = false }
        }
        Text("Leere Positionsfelder erzeugen keine Position. Produkt, nutzbare Menge und Lagerort können später geklärt werden.")
        Field("Grund / Herkunft der Kauferfassung", reason, { reason = it; confirmed = false },modifier = Modifier.testTag("purchase_reason_input"))
        Check("Tatsächlich bezahlten Einkauf mit diesen Angaben bestätigen · noch kein Lagerzugang", confirmed) { confirmed = it }
        SaveButton("Bezahlten Einkauf speichern", blocked.value) {
            val key = draftOperationId; val accepted = confirmed
            val shop = merchant.trim().takeIf(String::isNotEmpty); val day = date.trim().takeIf(String::isNotEmpty)
            val paid = total; val why = reason; val raw = originals.toList(); val labels = names.toList(); val costs = prices.toList(); val chosenVersions = versionIds.toList()
            model.save(key) {
                val lines = raw.indices.filter {
                    raw[it].isNotBlank() || labels[it].isNotBlank() || costs[it].isNotBlank() || chosenVersions[it].isNotEmpty()
                }.map {
                    PurchaseLineInput(raw[it].takeIf(String::isNotBlank), labels[it].takeIf(String::isNotBlank), chosenVersions[it].takeIf(String::isNotEmpty), totalCents = optionalCents(costs[it]))
                }
                savePurchase(key, PurchaseInput(shop, day, optionalCents(paid), lines, why), accepted)
            }
        }
    }
}

@Composable
private fun ExpenseStatusEditor(report: State<ExpenseReport>, blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel) {
    var complete by rememberSaveable { mutableStateOf(false) }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    Fold("Ausgaben vollständig abgleichen / wieder öffnen") {
        Check("Alle Ausgaben im angezeigten Zeitraum vollständig erfasst und geprüft", complete) { complete = it; confirmed = false }
        Text("Ohne Vollständigkeit bleibt der Zeitraum offen. Beim Budgetvergleich gilt der Budgetbeginn bis zum heutigen Tag beziehungsweise Budgetende.")
        Field("Grund des Ausgabenabgleichs", reason, { reason = it; confirmed = false })
        Check("Diesen Erfassungsstatus ausdrücklich bestätigen", confirmed) { confirmed = it }
        SaveButton("Ausgabenstatus speichern", blocked.value) {
            val current = report.value; val key = operation.value; val accepted = confirmed
            val input = ExpenseStatusInput(current.scope, complete, current.snapshot, reason)
            model.save(key) { setExpenseStatus(key, input, accepted) }
        }
    }
}

@Composable
private fun LegacyPaymentEditor(receipt: ReceiptEntity, blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel) {
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    Fold("Alten Beleg prüfen · ${receipt.id.take(8)}") {
        Text("${receipt.merchant ?: "Händler unbekannt"} · ${receipt.purchasedOn ?: "Kaufdatum unbekannt"} · ${receipt.totalCents?.let(Money::format) ?: "Betrag unbekannt"}")
        Text("Dieser Altbeleg wurde bisher nicht als bezahlter Einkauf bestätigt. Alte Originaldaten bleiben erhalten.")
        Field("Grund der Zahlungsbestätigung", reason, { reason = it; confirmed = false })
        Check("Dieser Beleg beschreibt einen tatsächlich bezahlten Einkauf in EUR", confirmed) { confirmed = it }
        SaveButton("Alten Beleg als bezahlt bestätigen ${receipt.id.take(8)}", blocked.value) {
            val key = operation.value; val accepted = confirmed; val why = reason
            model.save(key) { confirmReceiptPayment(key, receipt.id, why, accepted) }
        }
    }
}

@Composable
private fun PurchaseHistory(purchase: PurchaseView, data: LocalDataState, blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel) {
    val current = rememberUpdatedState(purchase)
    Panel {
        val value = current.value
        Section(value.receipt.merchant ?: "Händler unbekannt", value.receipt.purchasedOn ?: "Kaufdatum unbekannt")
        if (LocalC09Enabled.current) C09PurchaseStatus(value)
        Text("Bezahlter Betrag: ${value.receipt.totalCents?.let(Money::format) ?: "Ungeklärt"}")
        val provenance = "Quelle: ${value.receipt.source} · Beleg ${value.receipt.id}\nKaufvorgang: ${value.event.operationId}"
        if (LocalC09Enabled.current) Fold("Buchungsnachweis ${value.receipt.id.take(8)}") { Text(provenance) }
        else Text(provenance)
        if (value.cancellation != null) Text("Fehlerhafte Kaufbuchung storniert · bleibt in Historie")
        if (value.lines.isEmpty()) Text("Keine einzelnen Belegpositionen erfasst.")
        value.lines.forEach { line -> key(line.line.id) {
            val productName = data.versions.firstOrNull { it.id == line.line.versionId }?.name
            val label = line.line.interpretedName ?: productName?.let { "Zugeordnet: $it" } ?: "Bezeichnung unbekannt"
            Text("$label · Position ${line.line.id.take(8)}")
            line.line.originalText?.let { Text("Original: $it") }
            Text("Positionsbetrag: ${line.line.totalCents?.let(Money::format) ?: "Ungeklärt"} · wird nicht zusätzlich als Ausgabe gezählt")
            val stockVersion = line.batch?.versionId?.takeIf { line.booking != null && line.reversedBy == null }
            val priceVersion = line.line.versionId ?: stockVersion
            if (value.cancellation == null && priceVersion != null) key(priceVersion) {
                HistoricalPaidPriceEditor(value.event.operationId, line.line, priceVersion, blocked, operation, model)
            }
            val stockId = line.booking?.operationId ?: line.line.stockOperationId
            if (stockId != null) {
                Text("Lagerzugang: $stockId${if (line.reversedBy != null) " · storniert, keine erneute Buchung dieser Position" else " · bereits gebucht"}")
                if (line.reversedBy == null) PurchaseReversalEditor(stockId, false, blocked, operation, model)
            } else if (value.cancellation == null) PurchaseStockEditor(line.line, value.receipt.purchasedOn, data, blocked, operation, model)
        } }
        if (LocalC09Enabled.current) C10ReceiptReconciliation(value, model.c10ShoppingIntents, !blocked.value)
        if (value.cancellation == null) PurchaseReversalEditor(value.event.operationId, true, blocked, operation, model)
    }
}

/** A separately confirmed private receipt-line price, never a live offer or stock event. */
@Composable
private fun HistoricalPaidPriceEditor(purchaseOperationId: String, line: ReceiptLineEntity, versionId: String,
    blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel) {
    var units by rememberSaveable { mutableStateOf("") }
    var discount by rememberSaveable { mutableStateOf("") }
    var deposit by rememberSaveable { mutableStateOf("") }
    var discountChecked by rememberSaveable { mutableStateOf(false) }
    var excludesDeposit by rememberSaveable { mutableStateOf(false) }
    var unitsChecked by rememberSaveable { mutableStateOf(false) }
    var productChecked by rememberSaveable { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    val suffix = line.id.take(8)
    Fold("Privaten Bezahlpreis prüfen $suffix") {
        Text("Belegposition $suffix · Produktversion ${versionId.take(8)} · Positionsbetrag ${line.totalCents?.let(Money::format) ?: "unbekannt"}")
        if (line.versionId == null) Text("Produktzuordnung aus dem bestätigten Lagerzugang")
        Hint("Nur tatsächlich bezahlte Lebensmittelpositionen. Stückzahl, Rabatte und Pfand getrennt am Originalbeleg prüfen. Dies ist kein aktuelles Händlerangebot.")
        Field("Bezahlte Einheiten $suffix", units, { units = it; confirmed = false })
        Field("Zugeordneter Rabatt in EUR $suffix", discount, { discount = it; confirmed = false })
        Field("Pfand je Einheit in EUR · optional $suffix", deposit, { deposit = it; confirmed = false })
        Check("Rabattzuordnung vollständig geprüft $suffix", discountChecked) { discountChecked = it; confirmed = false }
        Check("Positionsbetrag ohne Pfand geprüft $suffix", excludesDeposit) { excludesDeposit = it; confirmed = false }
        Check("Bezahlte Einheiten geprüft $suffix", unitsChecked) { unitsChecked = it; confirmed = false }
        Check("Lebensmittel und Produktversion geprüft $suffix", productChecked) { productChecked = it; confirmed = false }
        Field("Grund der privaten Preisbestätigung $suffix", reason, { reason = it; confirmed = false })
        Check("Privaten historischen Preis ausdrücklich bestätigen $suffix", confirmed) { confirmed = it }
        SaveButton("Privaten Bezahlpreis speichern $suffix", blocked.value) {
            val key = operation.value
            val input = PaidPriceBasisReview(
                purchaseOperationId = purchaseOperationId,
                receiptLineId = line.id,
                expectedProductVersionId = versionId,
                purchaseUnits = units.trim().toLongOrNull(),
                allocatedDiscountCents = optionalCents(discount),
                depositPerUnitCents = optionalCents(deposit),
                discountReconciled = discountChecked,
                amountExcludesDeposit = excludesDeposit,
                unitsConfirmed = unitsChecked,
                foodAndProductConfirmed = productChecked,
                basisReason = reason.trim()
            )
            val accepted = confirmed
            model.save(key) { saveHistoricalPaidPrice(key, input, accepted) }
        }
    }
}

@Composable
private fun PurchaseStockEditor(line: ReceiptLineEntity, purchasedOn: String?, data: LocalDataState,
    blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel) {
    var version by rememberSaveable { mutableStateOf(line.versionId.orEmpty()) }
    var location by rememberSaveable { mutableStateOf("") }
    var amount by rememberSaveable { mutableStateOf(line.amount?.let(Amounts::format).orEmpty()) }
    var inPacks by rememberSaveable { mutableStateOf(false) }
    var basis by rememberSaveable { mutableStateOf("") }
    var bestBefore by rememberSaveable { mutableStateOf("") }
    var useBy by rememberSaveable { mutableStateOf("") }
    var released by rememberSaveable { mutableStateOf(false) }
    var basisConfirmed by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    val dataState = rememberUpdatedState(data)
    Fold("Position ins Lager buchen ${line.id.take(8)}") {
        if (purchasedOn == null) Hint("Kaufdatum fehlt. Einkauf bleibt gespeichert; für einen Lagerzugang zuerst eine korrekte datierte Kaufbuchung erstellen.")
        val versions = dataState.value.versions
        val selected = versions.find { it.id == version }
        val packSize = selected?.packageAmount?.takeIf { it in 1..Amounts.MAX }
        val packAmount = if (inPacks && selected != null && packSize != null && amount.isNotBlank())
            runCatching { Amounts.convert(amount, "Packung", selected.baseUnit, packSize) }.getOrNull()
        else null
        val packCalculation = if (packAmount != null && packSize != null && selected != null)
            "${amount.trim()} × ${Amounts.format(packSize)} ${selected.baseUnit.label} = ${Amounts.format(packAmount)} ${selected.baseUnit.label}"
        else null
        IdPicker("Kauf-Produktversion ${line.id.take(8)}", versions.map { it.id to "${it.name} · v${it.revision} · ${it.baseUnit.label} · ${it.id.take(8)}" }, version) {
            version = it; amount = ""; inPacks = false; basis = ""; basisConfirmed = false; confirmed = false; released = false
        }
        IdPicker("Kauf-Lagerort ${line.id.take(8)}", dataState.value.locations.filter { it.confirmed }.map { it.id to it.name }, location) { location = it; confirmed = false; released = false }
        if (packSize != null) {
            Check("Menge in Packungen erfassen ${line.id.take(8)}", inPacks) {
                inPacks = it; amount = ""; basis = ""; basisConfirmed = false; confirmed = false; released = false
            }
        }
        val amountLabel = if (inPacks) "Anzahl Packungen" else "Nutzbarer Zugang in ${selected?.baseUnit?.label ?: "Basiseinheiten"}"
        Field("$amountLabel ${line.id.take(8)}", amount, { amount = it; basisConfirmed = false; confirmed = false; released = false })
        if (inPacks) {
            if (packSize != null && selected != null) {
                Text("Hinterlegter Inhalt: ${Amounts.format(packSize)} ${selected.baseUnit.label} je Packung. Den nutzbaren Inhalt am tatsächlichen Gebinde prüfen.")
            }
            if (packCalculation != null) {
                Text("Nutzbarer Zugang: $packCalculation", Modifier.testTag("purchase_pack_amount_${line.id}"))
            } else if (amount.isNotBlank()) {
                Hint("Für diese Eingabe lässt sich keine exakte Zugangsmenge berechnen.")
            }
        } else {
            Field("Mengenbasis der Position ${line.id.take(8)}", basis, { basis = it; basisConfirmed = false; confirmed = false })
        }
        Text("Nutzbare Gramm, Milliliter oder Portionen klären. Brutto-, Abtropf- und Stückgewicht sind nicht automatisch gleich. Zugang am ${purchasedOn ?: "ungeklärten Kaufdatum"}.")
        StockDateField("MHD der Kaufposition ${line.id.take(8)} · optional", bestBefore, { bestBefore = it; confirmed = false; released = false })
        StockDateField("Verbrauchsdatum der Kaufposition ${line.id.take(8)} · optional", useBy, { useBy = it; confirmed = false; released = false })
        val basisLabel = if (inPacks) "Nutzbaren Inhalt je Packung und Packungsanzahl geprüft" else "Nutzbare Menge und Einheit dieser Position geprüft"
        Check("$basisLabel ${line.id.take(8)}", basisConfirmed) { basisConfirmed = it; confirmed = false }
        Check("Charge dieser Kaufposition ausdrücklich freigeben ${line.id.take(8)}", released) { released = it; confirmed = false }
        Field("Grund des Positionszugangs ${line.id.take(8)}", reason, { reason = it; confirmed = false })
        Check("Diesen tatsächlichen Lagerzugang bestätigen ${line.id.take(8)}", confirmed) { confirmed = it }
        SaveButton("Kaufposition buchen ${line.id.take(8)}", blocked.value) {
            val key = operation.value; val accepted = confirmed; val quantity = amount
            val batch = BatchInput(version, location, 1, purchasedOn, bestBefore.trim().takeIf(String::isNotEmpty),
                useBy.trim().takeIf(String::isNotEmpty), if (released) ReleaseStatus.RELEASED else ReleaseStatus.UNCHECKED)
            val checked = basisConfirmed; val description = basis; val why = reason; val usePacks = inPacks
            model.save(key) {
                val usable = if (usePacks) requireNotNull(packAmount) { "Packungsanzahl und Packungsinhalt der gewählten Produktversion prüfen." }
                    else Amounts.parse(quantity)
                val verifiedBasis = if (usePacks) "Geprüfte Packungen: ${requireNotNull(packCalculation)}" else description
                bookPurchaseLine(key, PurchaseStockInput(line.id, batch.copy(amount = usable), checked, verifiedBasis, why), accepted)
            }
        }
    }
}

@Composable
private fun PurchaseReversalEditor(original: String, payment: Boolean, blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel) {
    var day by rememberSaveable { mutableStateOf(AppCalendar.today().toString()) }
    var reason by rememberSaveable { mutableStateOf("") }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    val name = if (payment) "Kaufbuchung" else "Positionszugang"
    Fold("Fehlerhafte Buchung prüfen · $name ${original.take(8)}") {
        Text(if (payment) "Korrigiert eine fehlerhafte Erfassung. Tatsächliche Rückgaben/Rückerstattungen werden hier nicht erfasst. Aktive Lagerzugänge samt abhängigen Vorgängen zuerst stornieren. Danach gegebenenfalls korrekt neu erfassen."
            else "Der ursprüngliche Zugang bleibt erhalten; eine Gegenbewegung hebt ihn auf. Abhängige Verbräuche/Umlagerungen zuerst prüfen. Diese Position bleibt gegen erneutes Buchen gesperrt.")
        Field("Stornodatum $original", day, { day = it; confirmed = false })
        Field("Stornogrund $original", reason, { reason = it; confirmed = false })
        Check("Fehlerhafte Buchung ausdrücklich stornieren $original", confirmed) { confirmed = it }
        SaveButton("$name stornieren $original", blocked.value) {
            val key = operation.value; val input = ReversalInput(original, day.trim(), reason); val accepted = confirmed
            model.save(key) { if (payment) cancelPurchase(key, input, accepted) else reverse(key, input, accepted) }
        }
    }
}

private fun optionalCents(text: String): Long? = text.takeIf(String::isNotBlank)?.let(Money::parse)
