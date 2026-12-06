package de.ernaehrung.demo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.ui.c09.stock.StockTaskDialog
import de.ernaehrung.demo.ui.c09.stock.StockDateField
import de.ernaehrung.demo.ui.c09.design.GlassTextButton
import androidx.compose.material3.*
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.integration.ProductReceiptClassifier
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.recognition.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.receipt.C09ReceiptQueue

@Composable
internal fun ReceiptRecognitionEditor(data: LocalDataState, recognition: RecognitionData, blocked: State<Boolean>,
    operation: State<String>, model: LocalDataViewModel, onStartOperation: () -> Unit = {}, onShowPurchases: () -> Unit = {}) {
    val photo by model.photo.collectAsStateWithLifecycle()
    val reviewUi by model.receiptReview.collectAsStateWithLifecycle()
    var manual by rememberSaveable { mutableStateOf("") }
    val c09 = LocalC09Enabled.current
    val save by model.saveState.collectAsStateWithLifecycle()
    var scanOperation by rememberSaveable { mutableStateOf<String?>(null) }
    // A scan only stages a draft. Confirmation must use a separate idempotent
    // operation after the scan commit succeeds, even after configuration restore.
    LaunchedEffect(c09, save.succeeded, save.operationId, scanOperation, operation.value) {
        val scannerKey = scanOperation
        if (c09 && scannerKey != null && save.succeeded && save.operationId == scannerKey && operation.value == scannerKey &&
            model.consumeC10Success(scannerKey)) {
            scanOperation = null
            manual = ""
            onStartOperation()
        }
    }
    fun openReview(id: String) {
        if (model.saveState.value.busy) return
        if (c09) onStartOperation()
        model.showReceiptReview(id)
    }
    if (c09) {
        val selected by model.selectedReceiptScan.collectAsStateWithLifecycle()
        if (selected.isNotEmpty()) {
            var confirmedPurchaseDay by rememberSaveable(selected) { mutableStateOf<String?>(null) }
            val back = {
                if (!model.saveState.value.busy) {
                    onStartOperation()
                    model.showReceiptReview("")
                }
            }
            BackHandler(onBack = back)
            GlassTextButton(back, Modifier.testTag("c09_receipt_back"), enabled = !save.busy) { Text("‹ Zurück zu den Bonentwürfen") }
            val resolution = recognition.scans.firstOrNull { it.scan.operationId == selected }?.resolution
            val report = reviewUi.review?.takeIf { it.draft.scan.operationId == selected }
            when {
                resolution?.receiptId != null -> {
                    Section("Bon als Kauf übernommen", "Die Einlagerung erfolgt je Belegposition unter Käufe.")
                    Action("Käufe und Einlagerungen öffnen", false, "c09_receipt_open_purchases") {
                        confirmedPurchaseDay?.let { model.showExpenses(it, it) }
                        onStartOperation()
                        onShowPurchases()
                    }
                }
                resolution != null -> Section("Bonentwurf verworfen")
                reviewUi.error != null -> Hint(requireNotNull(reviewUi.error))
                report != null -> key(operation.value, selected, report.snapshot) {
                    ReceiptReviewEditor(report, data, blocked, operation, model) { confirmedPurchaseDay = it }
                }
                else -> CircularProgressIndicator()
            }
            return
        }
    }
    PhotoControls(true, blocked, model)
    photo.text?.let { result ->
        Fold("Erkannten Bontext ansehen") { SelectionContainer { Text(result.text) } }
        SaveButton("Erkannten Text als Bonentwurf speichern", blocked.value || photo.busy) {
            val key = operation.value; val method = photo.method ?: "GALLERY_OCR"
            if (c09) scanOperation = key
            model.save(key) { saveReceiptScan(key, result.text, method, result.imageHash).also(model::showReceiptReview) }
        }
    }
    Fold("Bontext manuell eingeben / einfügen") {
        Text("Ohne Foto oder bei schlechter Erkennung: tatsächlich lesbaren Bontext eingeben. Es wird zunächst nur ein Entwurf gespeichert.")
        OutlinedTextField(manual, { manual = it }, Modifier.fillMaxWidth().testTag("receipt_manual_text"),
            label = { Text("Lesbarer Bontext · mehrere Zeilen möglich") }, minLines = 4, maxLines = 12)
        SaveButton("Manuellen Bonentwurf speichern", blocked.value) {
            val key = operation.value; val text = manual
            if (c09) scanOperation = key
            model.save(key) { saveReceiptScan(key, text, "MANUAL_TEXT").also(model::showReceiptReview) }
        }
    }
    if (c09) {
        C09ReceiptQueue(recognition.scans, ::openReview, { onStartOperation(); onShowPurchases() })
        return
    }
    Text("Bonentwürfe sind keine Zahlungen. Derselbe Bildinhalt wird über seinen Prüfwert wiedergefunden; ein bereits übernommener Entwurf erzeugt keinen zweiten Kauf.")
    recognition.scans.forEach { draft -> Panel {
        val parsed = runCatching { ReceiptParser.parse(draft.scan.rawText) }.getOrNull()
        Section(parsed?.merchant ?: "Händler ungeklärt", "${captureLabel(draft.scan.method)} · ${draft.scan.operationId.take(8)}")
        Text("${parsed?.purchasedOn ?: "Datum ungeklärt"} · Vorschlag ${parsed?.totalCents?.let(Money::format) ?: "Betrag ungeklärt"}")
        if (draft.resolution == null) Action("Bonentwurf prüfen ${draft.scan.operationId.take(8)}", true) { model.showReceiptReview(draft.scan.operationId) }
        else Text(if (draft.resolution.receiptId != null) "Bereits als Kauf übernommen · ${draft.resolution.receiptId}" else "Verworfen · keine Zahlung")
        if (draft.resolution?.receiptId != null) {
            Action("Kauf und private Preisprüfung öffnen ${draft.scan.operationId.take(8)}", true) { onShowPurchases() }
        }
    } }
    reviewUi.error?.let { Hint(it) }
    if (reviewUi.resolved) Hint("Dieser Bonentwurf wurde bereits übernommen oder verworfen. Gespeicherte Käufe stehen unter Käufe; Lagerzugänge dort separat bestätigen.", Sage)
    reviewUi.review?.let { report -> key(operation.value, report.draft.scan.operationId, report.snapshot) {
        ReceiptReviewEditor(report, data, blocked, operation, model)
    } }
}

@Composable
private fun ReceiptReviewEditor(report: ReceiptReview, data: LocalDataState, blocked: State<Boolean>, operation: State<String>,
    model: LocalDataViewModel, onPaymentSaved: ((String?) -> Unit)? = null) {
    val current = rememberUpdatedState(report); val catalog = rememberUpdatedState(data)
    var merchant by rememberSaveable { mutableStateOf(report.parsed.merchant.orEmpty()) }
    var day by rememberSaveable { mutableStateOf(report.parsed.purchasedOn.orEmpty()) }
    var total by rememberSaveable { mutableStateOf(report.parsed.totalCents.asPriceInput()) }
    var originals by rememberSaveable { mutableStateOf(report.parsed.lines.map { it.originalText }) }
    var names by rememberSaveable { mutableStateOf(report.parsed.lines.map { it.name }) }
    var prices by rememberSaveable { mutableStateOf(report.parsed.lines.map { it.totalCents.asPriceInput() }) }
    var unitPrices by rememberSaveable { mutableStateOf(report.parsed.lines.map { line ->
        line.printedUnitPrice?.cents.asPriceInput()
    }) }
    var versions by rememberSaveable { mutableStateOf(report.matches.map { it.reusableVersionId.orEmpty() }) }
    var manualVersions by rememberSaveable { mutableStateOf(report.matches.map { false }) }
    var include by rememberSaveable { mutableStateOf(report.parsed.lines.map { true }) }
    var confirmed by remember(operation.value, report.snapshot) { mutableStateOf(false) }
    var distinct by remember(operation.value, report.snapshot) { mutableStateOf(false) }
    var discard by remember(operation.value, report.snapshot) { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    val c09 = LocalC09Enabled.current
    var editHeader by rememberSaveable { mutableStateOf(false) }
    var editLine by rememberSaveable { mutableStateOf<Int?>(null) }
    fun clearLineIdentity(index: Int) {
        versions = versions.toMutableList().apply { this[index] = "" }
        manualVersions = manualVersions.toMutableList().apply { this[index] = false }
        confirmed = false
    }
    Panel {
        Section("Bonvorschläge prüfen", if (c09) captureLabel(report.draft.scan.method) else "Entwurf ${report.draft.scan.operationId.take(8)} · ${captureLabel(report.draft.scan.method)}")
        if (LocalC09Enabled.current) {
            val kept = include.indices.filter { include[it] }
            val missing = kept.count { versions[it].isBlank() }
            Text("${kept.size} Positionen ausgewählt · $missing ohne Produktzuordnung", Modifier.testTag("c09_receipt_review_counts"))
        }
        report.parsed.warnings.forEach { Hint(it) }
        Text("Vorbefüllte Angaben sind Vorschläge. Leere Felder bleiben unbekannt. Ändern sich Alias-/Produktdaten, wird diese Prüfung aus dem Originaltext neu aufgebaut.")
        Fold("Unveränderten Ausgangstext ansehen") { SelectionContainer { Text(current.value.draft.scan.rawText) } }
        val headerEditor: @Composable ColumnScope.() -> Unit = {
        Field("Geprüfter Bon-Händler · optional", merchant, {
            merchant = it; confirmed = false; distinct = false
            versions = versions.mapIndexed { i, value -> if (manualVersions[i]) value else "" }
        })
        if (c09) StockDateField("Kaufdatum · optional", day, { day = it; confirmed = false; distinct = false }, calendarOnly = true, optional = true)
        else Field("Geprüftes Kaufdatum JJJJ-MM-TT · optional", day, { day = it; confirmed = false; distinct = false })
        Field("Geprüfter bezahlter Gesamtbetrag in EUR · optional", total, { total = it; confirmed = false; distinct = false })
        Text("Den wirklich bezahlten Betrag prüfen. Bar gegeben, Rückgeld, Steuer und Positionssumme ersetzen ihn nicht. Eine abfotografierte Rechnung beweist noch keine Zahlung.")
        }
        if (c09) {
            Section(merchant.ifBlank { "Händler ungeklärt" }, day.ifBlank { "Datum ungeklärt" })
            Text(total.takeIf { it.isNotBlank() }?.let { runCatching { Money.parse(it) }.getOrNull()?.let(Money::format) }
                ?: "Betrag ungeklärt", style = MaterialTheme.typography.headlineSmall)
            Action("Bondaten bearbeiten", true, "c10_receipt_header_edit") { editHeader = true }
            if (editHeader) StockTaskDialog("Bondaten prüfen", false, null, { editHeader = false },
                closeLabel = "Fertig", tag = "c10_receipt_header_dialog", content = headerEditor)
            Section("Bonpositionen")
        } else headerEditor()
        originals.indices.forEach { index ->
            val match = current.value.matches.getOrNull(index)
            val lineEditor: @Composable ColumnScope.() -> Unit = {
                Check("Position ${index + 1} übernehmen", include[index]) { enabled -> include = include.toMutableList().apply { this[index] = enabled }; confirmed = false }
                val rawLine = originals[index]
                val scannedProposal = current.value.lineClassifications.getOrNull(index)
                val classification = remember(rawLine, scannedProposal) {
                    if (scannedProposal?.rawText == rawLine) scannedProposal
                    else if (rawLine.isEmpty()) null
                    else try {
                        ProductReceiptClassifier.propose(rawLine)
                    } catch (_: IllegalArgumentException) {
                        null // An unclassifiable edit still leaves the line available for manual review.
                    }
                }
                classification?.let { proposal ->
                    when (proposal.kind) {
                        ProductReceiptClassifier.Kind.NON_FOOD -> Hint("Automatische Prüfung: möglicherweise Non-Food; vor Übernahme als Lebensmittel gesondert prüfen.")
                        ProductReceiptClassifier.Kind.DEPOSIT -> Hint("Automatische Prüfung: Pfand ist kein Warenpreis. Position und Zahlungsbetrag gesondert prüfen.")
                        ProductReceiptClassifier.Kind.DISCOUNT -> Hint("Automatische Prüfung: Rabatt nicht als eigenständiges Lebensmittel übernehmen.")
                        ProductReceiptClassifier.Kind.RETURN -> Hint("Automatische Prüfung: Retoure/Storno nicht als neuer Einkauf übernehmen.")
                        ProductReceiptClassifier.Kind.FOOD, ProductReceiptClassifier.Kind.UNKNOWN -> Unit
                    }
                }
                val sourceLine = current.value.parsed.lines.getOrNull(index)
                Text(when {
                    sourceLine == null || match == null -> "Manuell ergänzte Position"
                    originals[index] != sourceLine.originalText || names[index] != sourceLine.name ->
                        if (manualVersions[index] && versions[index].isNotEmpty()) "Produktversion zur korrigierten Position manuell gewählt"
                        else "Aliasgrundlage geändert · Produktzuordnung neu prüfen"
                    AliasText.merchant(merchant) != AliasText.merchant(current.value.parsed.merchant) ->
                        "Aliasgrundlage geändert · Produktzuordnung neu prüfen"
                    match.reusableVersionId != null && versions[index].isEmpty() && !manualVersions[index] ->
                        "Produktzuordnung erneut prüfen"
                    else -> matchLabel(match.status)
                })
                Field("Gelesener Originaltext ${index + 1} · optional", originals[index], { text ->
                    if (text != originals[index]) {
                        originals = originals.toMutableList().apply { this[index] = text }
                        clearLineIdentity(index)
                        if (sourceLine?.printedUnitPrice != null) unitPrices = unitPrices.toMutableList().apply {
                            this[index] = sourceLine.printedUnitPrice.cents.asPriceInput()
                        }
                    }
                })
                Field("Geprüfte Positionsbezeichnung ${index + 1}", names[index], { text ->
                    if (text != names[index]) {
                        names = names.toMutableList().apply { this[index] = text }
                        clearLineIdentity(index)
                    }
                })
                Field("Geprüfter Positionsbetrag ${index + 1} in EUR · optional", prices[index], { text -> prices = prices.toMutableList().apply { this[index] = text }; confirmed = false })
                val printed = sourceLine?.takeIf { it.originalText == originals[index] }?.printedUnitPrice
                if (printed != null) {
                    Field("Einzelpreis zur Prüfung ${index + 1} in EUR", unitPrices[index], { text ->
                        unitPrices = unitPrices.toMutableList().apply { this[index] = text }; confirmed = false
                    }, modifier = Modifier.testTag("receipt_unit_price_$index"))
                    val calculated = runCatching { Money.parse(unitPrices[index]) }.getOrNull()?.let(printed::extended)
                    val currentLine = runCatching { Money.parse(prices[index]) }.getOrNull()
                    Text("Gedruckte Anzahl ${printed.count} · Rechenwert ${calculated?.let(Money::format) ?: "unbekannt"}. Für den Kauf gilt der geprüfte Positionsbetrag.")
                    if (calculated != null && calculated != currentLine) OutlinedButton({
                        prices = prices.toMutableList().apply { this[index] = calculated.asPriceInput() }
                        confirmed = false
                    }, modifier = Modifier.testTag("receipt_apply_unit_$index")) { Text("Rechenwert als Positionsvorschlag übernehmen") }
                } else if (sourceLine != null) {
                    Text("Einzelpreis aus der Bonzeile ungeklärt.")
                }
                IdPicker("Produktvorschlag der Bonposition ${index + 1}", listOf("" to "Produktversion ungeklärt") + catalog.value.versions.map {
                    it.id to "${it.name} · v${it.revision} · ${it.id.take(8)}"
                }, versions[index]) { id ->
                    versions = versions.toMutableList().apply { this[index] = id }
                    manualVersions = manualVersions.toMutableList().apply { this[index] = true }; confirmed = false
                }
                val oldMatch = current.value.matches.getOrNull(index)?.reusableVersionId
                if (manualVersions[index] && oldMatch != null && versions[index] != oldMatch) Text("Automatischen Aliasvorschlag manuell geändert. Neue dauerhafte Aliasentscheidung getrennt unter Aliase bestätigen.")
                sourceLine?.takeIf { it.originalText == originals[index] }?.quantityText?.let { Text("Gedruckte Mengenangabe: $it · Lagerbasis bleibt ungeklärt") }
                Text("Die Produktzuordnung erzeugt hier keinen Lagerzugang. Nutzbare Menge, Einheit, Haltbarkeit und Ort später unter Käufe prüfen.")
            }
            if (c09) {
                val name = names[index].ifBlank { "Position ${index + 1}" }
                val price = prices[index].takeIf(String::isNotBlank)?.let { runCatching { Money.parse(it) }.getOrNull()?.let(Money::format) } ?: "Betrag offen"
                val linkedProduct = data.versions.find { it.id == versions[index] }
                val status = when {
                    !include[index] -> "Nicht übernehmen"
                    linkedProduct != null -> linkedProduct.name
                    else -> "Zuordnung offen"
                }
                Panel(Modifier.testTag("c10_receipt_position_$index")) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleMedium)
                            Text("$price · $status", style = MaterialTheme.typography.bodyMedium)
                        }
                        GlassTextButton({ editLine = index }, Modifier.testTag("c10_receipt_edit_$index"), enabled = !blocked.value) {
                            Text("Prüfen")
                        }
                    }
                }
                if (editLine == index) StockTaskDialog("Bonposition ${index + 1} prüfen", false, null, { editLine = null },
                    closeLabel = "Fertig", tag = "c10_receipt_line_dialog", content = lineEditor)
            } else Fold("Bonposition ${index + 1} prüfen", content = lineEditor)
        }
        Action("Geprüfte Bonposition ergänzen", true) {
            if (originals.size < 200) {
                originals = originals + ""; names = names + ""; prices = prices + ""; unitPrices = unitPrices + ""; versions = versions + ""; manualVersions = manualVersions + false; include = include + true; confirmed = false
            }
        }
        Field("Grund / Herkunft der Bonbestätigung", reason, { reason = it; confirmed = false; discard = false })
        val duplicateConfirmation: @Composable ColumnScope.() -> Unit = {
            Check("Falls ein passender Kauf existiert: eigenständigen weiteren realen Einkauf bestätigen", distinct) { distinct = it; confirmed = false }
        }
        if (c09) Fold("Falls der Bon einem vorhandenen Kauf ähnelt", content = duplicateConfirmation)
        else duplicateConfirmation()
        Check("Bonangaben geprüft und diesen Einkauf tatsächlich bezahlt · kein Lagerzugang", confirmed) { confirmed = it }
        SaveButton("Geprüften Bon als bezahlten Einkauf übernehmen", blocked.value || (c09 && (!confirmed || reason.isBlank()))) {
            val key = operation.value; val raw = originals.toList(); val labels = names.toList(); val costs = prices.toList()
            val selected = versions.toList(); val kept = include.toList(); val shop = merchant.trim().takeIf(String::isNotEmpty)
            val purchasedOn = day.trim().takeIf(String::isNotEmpty); val paid = total; val why = reason; val accepted = confirmed; val separate = distinct
            val source = current.value
            model.save(key) {
                val lines = raw.indices.filter { kept[it] }.map { index -> PurchaseLineInput(raw[index].takeIf(String::isNotBlank),
                    labels[index].takeIf(String::isNotBlank), selected[index].takeIf(String::isNotEmpty),
                    totalCents = costs[index].takeIf(String::isNotBlank)?.let(Money::parse)) }
                acceptReceiptScan(key, source.draft.scan.operationId, PurchaseInput(shop, purchasedOn,
                    paid.takeIf(String::isNotBlank)?.let(Money::parse), lines, why, Source.USER), source.snapshot, accepted, separate).also { onPaymentSaved?.invoke(purchasedOn) }
            }
        }
        Fold("Diesen Bonentwurf verwerfen") {
            Text("Nur den Entwurf schließen. Keine Zahlung stornieren und keine Bestandsbewegung erzeugen.")
            Check("Bonentwurf ausdrücklich verwerfen", discard) { discard = it }
            SaveButton("Bonentwurf verwerfen", blocked.value) {
                val key = operation.value; val id = current.value.draft.scan.operationId; val why = reason; val accepted = discard
                model.save(key) { discardReceiptScan(key, id, why, accepted) }
            }
        }
    }
}

private fun Long?.asPriceInput(): String = this?.let { java.math.BigDecimal.valueOf(it, 2).toPlainString().replace('.', ',') }.orEmpty()

internal fun captureLabel(method: String) = when (method) {
    "CAMERA_OCR" -> "Kamerafoto · Texterkennung"
    "GALLERY_OCR" -> "Ausgewähltes Bild · Texterkennung"
    "MANUAL_TEXT" -> "Manuelle Texteingabe"
    else -> "Herkunft ungeklärt"
}
