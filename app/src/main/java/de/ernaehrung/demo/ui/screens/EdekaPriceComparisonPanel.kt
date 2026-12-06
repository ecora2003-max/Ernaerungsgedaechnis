package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.Field
import de.ernaehrung.demo.ui.Fold
import de.ernaehrung.demo.ui.LiveOffersUiState
import de.ernaehrung.demo.ui.Section
import de.ernaehrung.demo.ui.c14.C14Action
import de.ernaehrung.demo.ui.c14.C14Field
import de.ernaehrung.demo.ui.c14.C14Heading
import de.ernaehrung.demo.ui.c14.C14Small
import de.ernaehrung.demo.ui.c14.C14Tile
import de.ernaehrung.demo.ui.c09.design.C12PrimaryButton
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun EdekaPriceComparisonPanel(state: LiveOffersUiState, purchaseOn: LocalDate?, glass: Boolean = false) {
    if (glass) {
        var expanded by remember { mutableStateOf(false) }
        Box(Modifier.testTag("edeka_price_panel")) {
            C14Action("EDEKA Minden-Hannover", "Filialpreise · Produktname oder EAN",
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.Storefront) { expanded = !expanded }
        }
        if (expanded) C14Tile { EdekaPriceSelection(state, purchaseOn, glass = true) }
    } else Fold("EDEKA Minden-Hannover · Filialpreise") {
        EdekaPriceSelection(state, purchaseOn, glass = false)
    }
}

@Composable
private fun EdekaPriceSelection(state: LiveOffersUiState, purchaseOn: LocalDate?, glass: Boolean) {
    val context = LocalContext.current.applicationContext
    val locator = remember(context) { EdekaMarketLocator(context) }
    val bridge = remember(context) { EdekaPriceServiceClient(context) }
    val directory by produceState<Result<List<EdekaMarket>>?>(null, context) {
        value = withContext(Dispatchers.IO) { runCatching { EdekaMarketDirectory.load(context) } }
    }
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<EdekaMarket?>(null) }
    var query by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<EdekaPriceSnapshot?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(0) }
    fun clearResult() {
        revision++
        request?.cancel()
        request = null
        result = null
        failure = null
        page = 0
    }

    val markets = directory?.getOrNull()
    if (markets == null) {
        Text(if (directory == null) "Marktliste wird geladen." else "Die Marktliste konnte nicht gelesen werden.")
        return
    }

    EdekaField("Filiale nach Name, Ort oder PLZ suchen", filter, "edeka_market_filter", glass) {
        filter = it.take(100)
        selected = null
        clearResult()
    }
    val term = filter.trim()
    val shown = if (term.isEmpty()) emptyList() else markets.filter {
        it.name.contains(term, ignoreCase = true) || it.city.contains(term, ignoreCase = true) ||
            it.postalCode.startsWith(term)
    }
    if (selected == null && term.isNotEmpty()) {
        if (shown.isEmpty()) Text("Keine Filiale gefunden.")
        if (shown.size > 12) Text("${shown.size} Filialen gefunden. Suche bei Bedarf genauer.")
        shown.take(12).forEach { market ->
            if (glass) Box(Modifier.testTag("edeka_market_${market.id}")) {
                C14Action(market.name, market.address, Icons.Outlined.Storefront) { selected = market; clearResult() }
            } else TextButton(onClick = { selected = market; clearResult() },
                modifier = Modifier.testTag("edeka_market_${market.id}")) {
                Text("${market.name} · ${market.address}")
            }
        }
    }

    val market = selected ?: return
    if (glass) {
        C14Heading(market.name)
        C14Small(market.address)
        TextButton(onClick = { selected = null; clearResult() }) { Text("Andere Filiale auswählen") }
    } else Section(market.name, market.address)
    EdekaField("Produktname oder EAN", query, "edeka_price_query", glass) {
        query = it.take(128)
        clearResult()
    }
    EdekaSmall("Beim Abruf wird die Filialadresse bei Bedarf über den Android-Geocodingdienst aufgelöst. Die Filialkoordinaten und der eingegebene Suchwert gehen an das Express-Shopping-Modul.", glass)
    val today = AppCalendar.today()
    LaunchedEffect(purchaseOn) { clearResult() }
    if (purchaseOn != today) Text("Filialpreise lassen sich für heute abfragen.")
    val input = query.trim()
    val startLookup: () -> Unit = {
        val expected = ++revision
        result = null
        failure = null
        page = 0
        request = scope.launch {
            try {
                val point = locator.locate(market) ?: throw EdekaPriceFailure("ADDRESS_UNRESOLVED")
                val snapshot = bridge.query(market, point, input, hasEdekaGtinLength(input))
                if (revision == expected) result = snapshot
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: EdekaPriceFailure) {
                if (revision == expected) failure = e.code
            } catch (_: Exception) {
                if (revision == expected) failure = "PROVIDER_RESPONSE_INVALID"
            } finally {
                if (revision == expected) request = null
            }
        }
    }
    val canLookup = request == null && purchaseOn == today && input.isNotEmpty() && input.none(Char::isISOControl)
    val lookupLabel = if (request == null) "Filialpreis abfragen" else "Filialpreis wird abgefragt"
    if (glass) C12PrimaryButton(lookupLabel, startLookup, Modifier.testTag("edeka_price_lookup"), enabled = canLookup)
    else OutlinedButton(startLookup, enabled = canLookup, modifier = Modifier.testTag("edeka_price_lookup")) { Text(lookupLabel) }
    failure?.let { Text(edekaError(it), Modifier.testTag("edeka_price_error")) }
    val snapshot = result?.takeIf { it.market.id == market.id && AppCalendar.today(it.observedAt) == purchaseOn }
        ?: return
    Text("Express-Shopping-Sitzung · abgerufen ${snapshot.observedAt}")
    if (snapshot.partial) Text("Das Modul meldet weitere Treffer. Suche bei Bedarf genauer.")
    if (snapshot.products.isEmpty()) Text("Keine passenden Produkte gefunden.")
    snapshot.products.drop(page * 10).take(10).forEachIndexed { index, product ->
        key(snapshot, page, index) {
            if (glass) C14Tile { EdekaComparedProduct(product, state, today, glass = true) }
            else EdekaComparedProduct(product, state, today, glass = false)
        }
    }
    if (page > 0) TextButton(onClick = { page-- }) { Text("Vorige Produkte") }
    if ((page + 1) * 10 < snapshot.products.size) TextButton(onClick = { page++ }) { Text("Weitere Produkte") }
}

@Composable
private fun EdekaComparedProduct(product: EdekaPriceProduct, state: LiveOffersUiState, today: LocalDate, glass: Boolean) {
    var samePack by remember(product) { mutableStateOf(false) }
    val price = product.priceCents
    val productLabel = listOfNotNull(product.name, product.brand, product.gtin?.let { "EAN $it" }).joinToString(" · ")
    if (glass) C14Heading(productLabel) else Text(productLabel)
    EdekaSmall("Warenpreis ${price?.let(Money::format) ?: "unbekannt"} · Pfand ${product.depositCents?.let(Money::format) ?: "unbekannt"}", glass)
    EdekaSmall("Preisart ${product.priceType ?: "unbekannt"}", glass)
    val references = state.batches.flatMap { batch ->
        batch.offers.filter { offer ->
            batch.scope.purchaseOn == today && AppCalendar.today(offer.fetchedAt) == today &&
                offer.id in state.reviewedOffers && offer.retailer != LiveRetailer.EDEKA &&
                offer.kind == LiveOfferKind.REGULAR && offer.applicable(batch.scope) &&
                offer.applicability == LiveOfferApplicability.STORE_CONFIRMED &&
                offer.gtin != null && offer.gtin == product.gtin && offer.merchandiseCents != null
        }
    }
    if (references.isEmpty() || price == null) return
    if (!samePack) {
        OutlinedButton(onClick = { samePack = true }) { Text("Gleiche Produktfassung und Packung bestätigen") }
        return
    }
    references.forEach { reference ->
        val referenceCents = requireNotNull(reference.merchandiseCents)
        val difference = price - referenceCents
        val label = when {
            product.priceType != "REGULAR" -> "EDEKA-Preisart für Preisabstand nicht bestätigt"
            difference > 0 -> "EDEKA ${Money.format(difference)} teurer"
            difference < 0 -> "EDEKA ${Money.format(-difference)} günstiger"
            else -> "Gleicher Warenpreis"
        }
        Text("${reference.retailer.title} · ${reference.storeEvidence?.address ?: reference.storeId} · ${Money.format(referenceCents)} · $label",
            Modifier.testTag("edeka_compared_pack_price"))
    }
}

@Composable
private fun EdekaField(label: String, value: String, tag: String, glass: Boolean, change: (String) -> Unit) {
    if (glass) Box(Modifier.fillMaxWidth().testTag(tag)) { C14Field(label, value, change) }
    else Field(label, value, change, modifier = Modifier.testTag(tag))
}
@Composable
private fun EdekaSmall(message: String, glass: Boolean) {
    if (glass) C14Small(message) else Text(message)
}

private fun edekaError(code: String): String = when (code) {
    "SERVICE_UNAVAILABLE" -> "Das EDEKA-Preismodul ist auf diesem Gerät nicht erreichbar."
    "SIGNATURE_REQUIRED" -> "Ernährungsgedächtnis und EDEKA-Preismodul benötigen dieselbe App-Signatur."
    "ADDRESS_UNRESOLVED" -> "Die Filialadresse ließ sich nicht eindeutig in Koordinaten auflösen."
    "AUTH_REQUIRED", "MARKET_LOOKUP_AUTH_REQUIRED" -> "Bitte zuerst regulär bei Express Shopping anmelden."
    "NO_NEARBY_MARKET", "MARKET_UNVERIFIED", "MARKET_LOCATION_MISMATCH", "MARKET_CONTEXT_MISMATCH",
    "LOCATION_CHANGED", "SESSION_CHANGED" -> "Die Antwort lässt sich der gewählten Filiale nicht eindeutig zuordnen."
    "SESSION_CLEANUP_REQUIRED", "SESSION_SWITCH_REQUIRED" -> "Express Shopping konnte die Marktsitzung nicht sicher wechseln."
    "PRODUCT_NOT_FOUND" -> "Für diese EAN wurde in der gewählten Filiale kein Produkt gefunden."
    "BUSY", "TIMEOUT" -> "Das Preismodul hat nicht rechtzeitig geantwortet."
    else -> "Die Filialpreisabfrage konnte nicht abgeschlossen werden ($code)."
}
