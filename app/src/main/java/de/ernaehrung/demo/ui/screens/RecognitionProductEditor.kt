package de.ernaehrung.demo.ui.screens

import androidx.compose.material3.*
import androidx.activity.compose.BackHandler
import de.ernaehrung.demo.ui.c09.design.GlassTextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.recognition.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.LocalC09Enabled

@Composable
internal fun BarcodeProductEditor(data: LocalDataState, blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel,
    onStartOperation: () -> Unit = {}) {
    var code by rememberSaveable { mutableStateOf("") }
    var review by rememberSaveable { mutableStateOf("") }
    var matchedBarcode by rememberSaveable { mutableStateOf("") }
    val photo by model.photo.collectAsStateWithLifecycle()
    val alias by model.aliasLookup.collectAsStateWithLifecycle()
    val external by model.externalLookup.collectAsStateWithLifecycle()
    val save by model.saveState.collectAsStateWithLifecycle()
    val c09 = LocalC09Enabled.current
    val focused = c09 && review.isNotEmpty()
    fun changeCode(value: String) { code = value; review = ""; model.clearAliasResult(); model.clearProductLookup() }
    fun openReview(next: String) {
        if (model.saveState.value.busy) return
        if (c09) onStartOperation()
        review = next
    }
    fun closeReview() {
        if (!model.saveState.value.busy) {
            if (c09) onStartOperation()
            review = ""
        }
    }
    BackHandler(enabled = focused, onBack = ::closeReview)
    val displayedLookup = external.result?.takeIf { result ->
        val lookedUp = when (result) { is ProductLookup.Found -> result.draft.barcode; is ProductLookup.NotFound -> result.barcode }
        runCatching { Gtin.parse(lookedUp).canonical == Gtin.parse(code).canonical }.getOrDefault(false)
    }
    if (focused) {
        GlassTextButton(::closeReview, Modifier.testTag("c10_recognition_back"), enabled = !save.busy) { Text("‹ Zurück zum Scanner") }
        if (save.succeeded && save.operationId == operation.value) {
            Hint("Produktangaben gespeichert. Ein Lagerzugang wurde nicht gebucht.", Sage)
            Action("Weiter scannen", false, "c10_recognition_done", ::closeReview)
            return
        }
    } else {
    PhotoControls(false, blocked, model)
    photo.codes.forEach { value -> Action("Erkannten Barcode wählen: $value", true) { changeCode(value) } }
    if (LocalC09Enabled.current) Section("Im Produktkatalog suchen", "Erkannten Code wählen oder Ziffern eingeben.")
    Field("EAN / GTIN · führende Nullen erhalten", code, { changeCode(it) })
    SaveButton("Barcode im lokalen Katalog prüfen", alias.busy || blocked.value) { model.checkAlias(code, null, AliasKind.BARCODE) }
    alias.error?.let { Hint(it) }
    alias.match?.takeIf { alias.queryText == code.trim() }?.let { match ->
        if (LocalC09Enabled.current) Section(when (match.status) {
            AliasMatchStatus.CONFIRMED -> "Produkt gefunden"
            AliasMatchStatus.AMBIGUOUS -> "Welche Variante hast du vor dir?"
            AliasMatchStatus.REVIEW, AliasMatchStatus.SUGGESTED -> "Produktzuordnung prüfen"
            AliasMatchStatus.UNKNOWN -> "Kein lokaler Treffer"
        })
        Text(matchLabel(match.status), Modifier.testTag("barcode_match_status"))
        match.candidates.forEach { candidate -> Panel {
            Section(candidate.version.name, "Version ${candidate.version.revision} · ${candidate.version.brand ?: "Marke unbekannt"}")
            Text("Quelle ${candidate.version.source.label} · ${candidate.version.quality.label}")
            Text("${candidate.version.id} · ${if (candidate.currentVersion) "aktuelle" else "historische"} Version")
            Text("Nährwertbasis: ${Amounts.format(candidate.version.nutritionBasis)} ${candidate.version.baseUnit.label}")
            Action("Katalogprodukt prüfen ${candidate.version.id.take(8)}", true) {
                matchedBarcode = code
                openReview(candidate.version.id)
            }
        } }
    }
    Text("Optional: Nur dieser Barcode wird zur kostenlosen Produktdatenquelle Open Food Facts gesendet. Keine Fotos, Bons, Vorräte oder persönlichen Angaben. Gespeicherte Produkte bleiben offline nutzbar.")
    SaveButton("Produktdaten bei Open Food Facts abfragen", external.busy || blocked.value) { review = ""; model.lookupProduct(code) }
    if (external.busy) CircularProgressIndicator()
    external.error?.let { Hint(it) }
    when (val result = displayedLookup) {
        is ProductLookup.NotFound -> Hint("Barcode ${result.barcode}: Produkt nicht gefunden. Manuell anlegen oder offline im Katalog suchen.")
        is ProductLookup.Found -> Panel {
            Section(result.draft.name ?: "Produktname unbekannt", result.draft.brand ?: "Marke unbekannt")
            Text("Open Food Facts · ${result.draft.sourceUrl}")
            Text("Packungsangabe: ${result.draft.quantityText ?: "Unbekannt"}")
            result.draft.warnings.forEach { Text(it) }
            Action("Quellenwerte prüfen und bearbeiten", true) { openReview("EXTERNAL") }
        }
        null -> Unit
    }
    Action("Produkt manuell erfassen", true) { openReview("MANUAL") }
    }
    val draft = (displayedLookup as? ProductLookup.Found)?.draft.takeIf { review == "EXTERNAL" }
    val existing = data.versions.find { it.id == review }
    val current = existing?.let { selected -> data.catalog.find { it.version.productId == selected.productId }?.version }
    if (existing != null && existing.id != current?.id) {
        Panel {
            val status = if (current != null) "Historische Produktfassung" else "Gespeicherte Produktfassung"
            Section(existing.name, "$status v${existing.revision} · ${existing.id}")
            Text("Marke · ${existing.brand ?: "unbekannt"}")
            Text("Packungsmenge · ${existing.packageAmount?.let { "${Amounts.format(it)} ${existing.baseUnit.label}" } ?: "unbekannt"}")
            Text("Barcode im Produktdatensatz · ${existing.barcode ?: "unbekannt"}")
            Text("Quelle ${existing.source.label} · ${existing.quality.label}")
            existing.sourceDetail?.let { Text(it) }
            Fold("Nährwerte und weitere Angaben dieser Fassung") {
                Text("Bezugsmenge · ${Amounts.format(existing.nutritionBasis)} ${existing.baseUnit.label}")
                Nutrient.entries.forEach { nutrient ->
                    KV(nutrient.label, existing.nutrient(nutrient)?.takeIf { it.isFinite() && it >= 0 }?.let {
                        "${java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString().replace('.', ',')} ${nutrient.unit}"
                    } ?: "unbekannt")
                }
                KV("Kategorie", existing.category ?: "unbekannt")
                KV("Zutaten", existing.ingredients ?: "unbekannt")
                KV("Allergene", existing.allergens ?: "unbekannt")
                Text("Erfasst · ${java.time.Instant.ofEpochMilli(existing.recordedAt)}")
                Text("Änderungsgrund · ${existing.changeReason}")
            }
            if (current != null) Action("Aktuelle Fassung v${current.revision} prüfen · ${current.name}", true) {
                matchedBarcode = ""
                openReview(current.id)
            }
        }
    } else if (review == "MANUAL" || draft != null || existing != null) key(operation.value, review, draft?.fetchedAt, matchedBarcode) {
        RecognitionProductReview(data, draft, existing, if (existing == null) code else matchedBarcode, blocked, operation, model)
    }
    Text("Produktdaten: Open Food Facts und Mitwirkende, Open Database License (ODbL). Die Quelle liefert Vorschläge; Lebensmittel-/Allergenfreigaben werden daraus nicht abgeleitet.", style = MaterialTheme.typography.bodySmall)
}

/** Compare the reviewed row with the retrieved values, including their units and original GTIN. */
private fun ExternalProductDraft.matchesReviewedProduct(product: ProductInput, reviewedNutrients: Map<Nutrient, Double?>): Boolean {
    val metadata = requireNotNull(product.metadata)
    return product.name.trim() == name && product.brand?.trim() == brand &&
        metadata.barcode?.let { Gtin.parse(it).canonical } == Gtin.parse(barcode).canonical &&
        product.unit == suggestedUnit && product.nutritionBasis == 100_000L && product.packageAmount == packageAmount &&
        metadata.category == null && metadata.ingredients?.trim() == ingredients && metadata.allergens?.trim() == allergens &&
        Nutrient.entries.all { reviewedNutrients[it] == nutrients[it] }
}

@Composable
private fun RecognitionProductReview(data: LocalDataState, draft: ExternalProductDraft?, existing: ProductVersionEntity?,
    scannedCode: String, blocked: State<Boolean>, operation: State<String>, model: LocalDataViewModel) {
    var target by rememberSaveable { mutableStateOf(existing?.productId.orEmpty()) }
    var expected by rememberSaveable { mutableStateOf(existing?.id.orEmpty()) }
    var name by rememberSaveable { mutableStateOf(draft?.name ?: existing?.name.orEmpty()) }
    var brand by rememberSaveable { mutableStateOf(draft?.brand ?: existing?.brand.orEmpty()) }
    var barcode by rememberSaveable { mutableStateOf(draft?.barcode ?: existing?.barcode ?: scannedCode) }
    var unit by rememberSaveable { mutableStateOf((draft?.suggestedUnit ?: existing?.baseUnit)?.name.orEmpty()) }
    var basis by rememberSaveable { mutableStateOf(existing?.nutritionBasis?.let(Amounts::format) ?: "100") }
    var pack by rememberSaveable { mutableStateOf((draft?.packageAmount ?: existing?.packageAmount)?.let(Amounts::format).orEmpty()) }
    var category by rememberSaveable { mutableStateOf(existing?.category.orEmpty()) }
    var ingredients by rememberSaveable { mutableStateOf(draft?.ingredients ?: existing?.ingredients.orEmpty()) }
    var allergens by rememberSaveable { mutableStateOf(draft?.allergens ?: existing?.allergens.orEmpty()) }
    var values by rememberSaveable { mutableStateOf(Nutrient.entries.map { n -> (draft?.nutrients?.get(n) ?: existing?.nutrient(n))?.toString()?.replace('.', ',').orEmpty() }) }
    var basisConfirmed by rememberSaveable { mutableStateOf(false) }
    var barcodeConfirmed by rememberSaveable { mutableStateOf(false) }
    var labelChecked by rememberSaveable { mutableStateOf(false) }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var reason by rememberSaveable { mutableStateOf("") }
    val current = rememberUpdatedState(data)
    fun revokeVariantReview() {
        basisConfirmed = false
        barcodeConfirmed = false
        labelChecked = false
        confirmed = false
    }
    Panel {
        Section("Produktangaben prüfen", when {
            draft != null -> "Externe Vorschläge · noch nicht gespeichert"
            existing != null -> "Aktuelle Katalogfassung v${existing.revision} · ${existing.id}"
            else -> "Manuelle Angaben"
        })
        IdPicker("Produktidentität für geprüfte Angaben", listOf("" to "Neues Produkt") + current.value.catalog.map { it.version.productId to "${it.version.name} · v${it.version.revision}" }, target) {
            target = it; expected = current.value.catalog.find { row -> row.version.productId == it }?.version?.id.orEmpty()
            revokeVariantReview()
        }
        Field("Geprüfter Produktname", name, { name = it; revokeVariantReview() })
        Field("Geprüfte Marke · optional", brand, { brand = it; revokeVariantReview() })
        Field("Geprüfter Barcode · optional", barcode, { barcode = it; revokeVariantReview() })
        IdPicker("Geprüfte Basiseinheit", BaseUnit.entries.map { it.name to it.label }, unit) { next ->
            if (unit != next) { unit = next; revokeVariantReview() }
        }
        Field("Nährwert-Bezugsmenge in Basiseinheiten", basis, { basis = it; basisConfirmed = false; labelChecked = false; confirmed = false })
        Field("Katalog-Packungsmenge · optional", pack, { next ->
            if (next != pack) {
                val unchanged = pack.isBlank() && next.isBlank() ||
                    (pack.length <= 32 && next.length <= 32 &&
                        runCatching { Amounts.parse(pack) == Amounts.parse(next) }.getOrDefault(false))
                pack = next
                if (!unchanged) revokeVariantReview()
            }
        })
        Text("Quellenwerte unten gelten für die dort genannte Basis. Ein Wechsel zwischen g, ml oder Portion erfordert geklärte Werte; keine automatische Dichte-/Portionsumrechnung. Die Katalogmenge beweist keine nutzbare Kaufpackung.")
        Nutrient.entries.take(4).forEach { nutrient ->
            Field("Geprüft: ${nutrient.label} in ${nutrient.unit} · optional", values[nutrient.ordinal], { value ->
                values = values.toMutableList().apply { this[nutrient.ordinal] = value }; labelChecked = false; confirmed = false
            })
        }
        Fold("Weitere geprüfte Nährstoffe und Zutaten") {
            Nutrient.entries.drop(4).forEach { nutrient ->
                Field("Geprüft: ${nutrient.label} in ${nutrient.unit} · optional", values[nutrient.ordinal], { value ->
                    values = values.toMutableList().apply { this[nutrient.ordinal] = value }; labelChecked = false; confirmed = false
                })
            }
            Field("Geprüfte Kategorie · optional", category, { category = it; labelChecked = false; confirmed = false })
            Field("Geprüfte Zutatenliste · optional", ingredients, { ingredients = it; labelChecked = false; confirmed = false })
            Field("Geprüfte Allergene · optional", allergens, { allergens = it; labelChecked = false; confirmed = false })
        }
        Check("Produktvariante und Bezugsmenge/Einheit ausdrücklich geprüft", basisConfirmed) { basisConfirmed = it; confirmed = false }
        if (barcode.isNotBlank()) Check("Diesen Barcode ausdrücklich dieser Artikelversion zuordnen", barcodeConfirmed) { barcodeConfirmed = it; confirmed = false }
        Check("Angaben zusätzlich am tatsächlichen Etikett geprüft", labelChecked) { labelChecked = it; confirmed = false }
        Field("Grund / Quelle der geprüften Produktangaben", reason, { reason = it; confirmed = false })
        Check("Diese Produktangaben speichern · kein Einkauf und kein Lagerzugang", confirmed) { confirmed = it }
        SaveButton("Geprüftes Produkt speichern", blocked.value) {
            val key = operation.value; val accepted = confirmed; val old = target.takeIf(String::isNotEmpty); val previous = expected.takeIf(String::isNotEmpty)
            val rawValues = values.toList(); val baseText = basis; val packText = pack; val chosenUnit = unit
            val enteredProduct = ProductInput(name, brand.takeIf(String::isNotBlank), metadata = ProductMetadataInput(
                barcode.trim().takeIf(String::isNotEmpty), category.takeIf(String::isNotBlank),
                ingredients.takeIf(String::isNotBlank), allergens.takeIf(String::isNotBlank)))
            val why = reason; val checkedBasis = basisConfirmed; val checkedBarcode = barcodeConfirmed
            val checkedLabel = labelChecked
            model.save(key) {
                require(chosenUnit.isNotEmpty()) { "Basiseinheit ausdrücklich wählen." }
                val parsed = Nutrient.entries.associateWith { nutrient -> rawValues[nutrient.ordinal].takeIf(String::isNotBlank)?.let { raw ->
                    raw.trim().replace(',', '.').toDoubleOrNull()?.also { require(it.isFinite() && it >= 0) { "Ungültiger Nährwert." } }
                        ?: throw IllegalArgumentException("Nährwert als Zahl eingeben oder leer lassen.")
                } }
                val product = enteredProduct.copy(unit = BaseUnit.valueOf(chosenUnit), nutritionBasis = Amounts.parse(baseText),
                    packageAmount = packText.takeIf(String::isNotBlank)?.let(Amounts::parse)).withNutrients(parsed)
                val (source, quality) = when {
                    checkedLabel -> Source.LABEL to Quality.CONFIRMED
                    draft?.matchesReviewedProduct(product, parsed) == true -> Source.OPEN_FOOD_FACTS to Quality.SOURCED
                    else -> Source.USER to Quality.UNKNOWN
                }
                val original = draft?.let(OpenFoodFactsClient::sourceDetail)
                val detail = when {
                    checkedLabel && original != null -> "Am tatsächlichen Etikett geprüft · Abfragevorlage · $original"
                    checkedLabel -> "Am tatsächlichen Etikett geprüft${existing?.let { " · vorige Version ${it.id}" }.orEmpty()}"
                    original != null && source == Source.USER -> "Manuell bearbeitete Angaben · Abfragevorlage · $original"
                    original != null -> original
                    else -> "Manuell geprüft${existing?.let { "; vorige Version ${it.id}" }.orEmpty()}"
                }
                rememberRecognizedProduct(key, RecognizedProductInput(product.copy(source = source, quality = quality,
                    sourceDetail = detail), old, previous, checkedBasis, checkedBarcode, why), accepted)
            }
        }
    }
}
