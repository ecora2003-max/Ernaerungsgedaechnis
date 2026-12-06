package de.ernaehrung.demo.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.local.ShoppingReport
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.offers.C09OfferCoverage
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.delay

@Composable
internal fun LiveOffersScreen(providedModel: LiveOffersViewModel? = null, onOpenShopping: (() -> Unit)? = null,
    shopping: ShoppingReport? = null, onOpenCatalog: (() -> Unit)? = null, initialNeedVersionId: String? = null) {
    val context = LocalContext.current
    val factory = remember(context.applicationContext) { object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>) = LiveOffersViewModel(context.applicationContext) as T
    } }
    val model = providedModel ?: viewModel<LiveOffersViewModel>(key = "live-offers", factory = factory)
    val state by model.state.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf(model.configuredSources.firstOrNull()?.retailer?.name ?: LiveRetailer.ALDI_NORD.name) }
    var store by rememberSaveable { mutableStateOf("") }
    var region by rememberSaveable { mutableStateOf("") }
    var delivery by rememberSaveable { mutableStateOf("") }
    var purchaseOn by rememberSaveable { mutableStateOf(shopping?.scope?.purchaseOn ?: AppCalendar.today().toString()) }
    val c09 = LocalC09Enabled.current
    val requestedNeedId = initialNeedVersionId.takeIf { c09 }
    val requestedLine = shopping?.items?.singleOrNull { it.need.versionId == requestedNeedId }
    var filter by remember(requestedNeedId, requestedLine?.need?.name) { mutableStateOf(requestedLine?.need?.name.orEmpty()) }
    var connectionConsent by remember { mutableStateOf(false) }
    var selectionError by remember { mutableStateOf<String?>(null) }
    var selectedProfile by rememberSaveable { mutableStateOf("") }
    val retailer = LiveRetailer.valueOf(selected)
    val source = LiveSourceCatalogue.sources.single { it.retailer == retailer }
    val profiles = model.configuredSources.filter { it.retailer == retailer }
    val searching = profiles.singleOrNull { it.id == selectedProfile }?.interactiveSearch == true
    var searchTerm by remember(retailer, selectedProfile) { mutableStateOf("") }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(state.selectionLoaded) {
        if (state.selectionLoaded) state.scope?.let {
            selected = it.retailer.name; store = it.storeId.orEmpty(); region = it.regionId.orEmpty()
            delivery = it.deliveryAreaId.orEmpty(); purchaseOn = shopping?.scope?.purchaseOn ?: it.purchaseOn.toString()
            selectedProfile = model.configuredSources.singleOrNull { profile ->
                profile.retailer == it.retailer && profile.storeId == it.storeId && profile.regionId == it.regionId
            }?.id.orEmpty()
        }
    }
    val requestedPurchaseDay = shopping?.scope?.purchaseOn
    LaunchedEffect(requestedNeedId, requestedPurchaseDay, state.selectionLoaded) {
        if (requestedNeedId != null && requestedPurchaseDay != null && state.selectionLoaded) purchaseOn = requestedPurchaseDay
    }
    LaunchedEffect(owner, model, requestedNeedId) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { model.automaticTick(allowNetworkRefresh = requestedNeedId == null); delay(30_000) }
        }
    }
    DisposableEffect(owner, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) model.readConnection() }
        owner.lifecycle.addObserver(observer); model.readConnection()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            model.leaveOfferPage()
        }
    }
    LaunchedEffect(state.authorizationUrl) {
        state.authorizationUrl?.let { uri ->
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri.toString()))) }
                .onFailure { model.cancel() }
            model.authorizationOpened()
        }
    }
    Column(Modifier.fillMaxWidth().testTag("live_offers_screen").semantics {
        stateDescription = if (state.selectionLoaded && !state.busy) "Bereit" else "Wird geladen"
    }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("Angebote & Preisvergleich", "Quelle, Gültigkeit und Filiale getrennt prüfen")
        EdekaPriceComparisonPanel(state, OfferJson.date(purchaseOn))
        if (c09) C09OfferCoverage(state, shopping, requestedNeedId, requestedLine)
        else Text("Angebote sind keine Einkäufe. Es wird nichts bestellt, bezahlt oder in den Vorrat gebucht. Unbekannte Preise und fehlende Mengen bleiben unbekannt.")
        if (shopping != null) Fold("Aktueller Einkaufsbedarf · nur lokaler Abgleich") {
            Text("Bedarf ${shopping.scope.startsOn}–${shopping.scope.endsOn} · Einkaufstag ${shopping.scope.purchaseOn}")
            shopping.items.forEach { line ->
                Text("${line.need.name}: ${Amounts.format(line.need.knownMissing)} ${line.need.unit.label} bekannt fehlend · weitere Bedarfe ${line.need.unknownRequirements}")
                OutlinedButton({ filter = line.need.name }) { Text("${line.need.name} in geladener Liste filtern") }
            }
            Text("Produktnamen werden dabei nicht übertragen. Ein Namensfilter belegt keine Artikelgleichheit und übernimmt keinen Preis in einen Kauf.")
        }
        IdPicker("Angebotsanbieter", LiveRetailer.entries.map { it.name to it.title }, selected) {
            model.selectProvider(); selected = it; store = ""; region = ""; delivery = ""
            selectedProfile = ""
            connectionConsent = false; selectionError = null
        }
        val appliedEvidence = state.authorizedEvidenceRef.takeIf { state.scope?.retailer == retailer }
        Section(retailer.title, if (appliedEvidence != null) "Quellenprofil für die angewendete Auswahl geprüft" else if (profiles.isNotEmpty()) "Konkrete Quellenprofile eingerichtet" else when (source.status) {
            LiveSourceStatus.RIGHTS_UNVERIFIED -> "Automatischer Abruf noch nicht freigegeben"
            LiveSourceStatus.RIGHTS_RESTRICTED -> "Fortlaufende Nutzung dieser Quelle eingeschränkt"
            LiveSourceStatus.CONNECTION_REQUIRED -> if (state.connected) "Anmeldung gespeichert · Preisanschluss separat prüfen" else "Offizieller Zugang muss verbunden werden"
            LiveSourceStatus.READY -> "Quelle eingerichtet"
            LiveSourceStatus.BLOCKED -> "Noch kein konkretes Quellenprofil eingerichtet"
            LiveSourceStatus.DEFERRED -> "Für später zurückgestellt"
        })
        Text(if (appliedEvidence != null) "Quellenbeleg: $appliedEvidence · gilt ausschließlich für den angewendeten Geltungsbereich. Keine vollständige Marktabdeckung." else if (profiles.isNotEmpty()) "Konkrete Quelle eingerichtet. Filiale und Zeitraum auswählen; kein Beweis vollständiger Preisabdeckung oder gesetzlicher Nutzungsrechte." else source.explanation,
            Modifier.testTag("live_source_status"))
        OutlinedButton({ context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(source.evidenceRef))) }) { Text("Beleg zur Quelle öffnen") }
        if (model.invalidSourceProfiles > 0) Text("Ein Quellenprofil konnte nicht sicher geladen werden. Andere bestätigte Filialprofile bleiben auswählbar.")
        LiveSourceCatalogue.officialWebsite(retailer)?.let { website ->
            OutlinedButton({
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(website.toString()))) }
                    .onFailure { selectionError = "Die Händlerseite konnte nicht geöffnet werden." }
            }, modifier = Modifier.testTag("live_official_website")) { Text("Offizielle Händlerseite öffnen") }
            Text("Öffnet den Browser. Angebote und Filiale dort prüfen; daraus werden keine Preise in die App übernommen.")
        }
        if (retailer == LiveRetailer.KNUSPR) {
            state.connection?.let { connection ->
                Text(when {
                    connection.expired -> "Gespeicherte Knuspr-Anmeldung abgelaufen. Erneuern oder erneut verbinden."
                    connection.expiresAt == null -> "Knuspr-Anmeldung gespeichert. Ablaufzeit unbekannt; der Anbieter kann die Anmeldung widerrufen."
                    else -> "Knuspr-Anmeldung gespeichert. Gemeldeter Ablauf: ${java.time.Instant.ofEpochMilli(connection.expiresAt)}."
                }, Modifier.testTag("knuspr_connection_status"))
                if (connection.renewable) OutlinedButton({ model.renewConnection(true) }, enabled = !state.busy,
                    modifier = Modifier.testTag("knuspr_renew")) { Text("Gespeicherte Anmeldung erneuern") }
            }
            Text("Anmeldung über den offiziellen Knuspr-OAuth-Zugang im Browser. Nur Verbindungsmetadaten und ausdrücklich gewählte Suchdaten sind vorgesehen; keine Ernährungs-, Körper- oder Trainingshistorie. Kein Warenkorb und keine Bestellung.")
            Check("Diese Knuspr-Verbindung ausdrücklich beginnen", connectionConsent) { connectionConsent = it }
            Button({ model.connect(connectionConsent); connectionConsent = false }, enabled = connectionConsent && !state.busy,
                modifier = Modifier.testTag("knuspr_connect")) { Text("Knuspr verbinden") }
            if (state.connected) OutlinedButton(model::discoverTools, enabled = !state.busy && state.connection?.expired != true,
                modifier = Modifier.testTag("knuspr_discover")) { Text("Verfügbare Lesefunktionen prüfen") }
            OutlinedButton(model::disconnect, enabled = !state.busy, modifier = Modifier.testTag("knuspr_disconnect")) { Text("Verbindung verwerfen") }
            state.discovery?.let { discovery ->
                Text("${discovery.tools.size} bestätigte Suchfunktionen · ${discovery.unsupportedCount} weitere/ungeklärte Funktionen")
                Fold("Technische Verbindungsdetails") {
                    Text("MCP ${discovery.protocol}"); discovery.tools.forEach { Text(it.title) }
                    Text("Die tatsächlich empfangenen Toolnamen und Schemas können für die Anschlussprüfung lokal kopiert werden. Keine Zugangstokens, Sitzungskennung oder privaten Verläufe. Weitere Tools werden dadurch nicht ausgeführt.")
                    var copyError by remember { mutableStateOf(false) }
                    OutlinedButton({
                        copyError = runCatching {
                            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Knuspr-Toolschema", discovery.schemaDocument()))
                        }.isFailure
                    }) { Text("Empfangene Tool-Schemas lokal kopieren") }
                    if (copyError) Text("Schemaumfang zu groß oder Zwischenablage nicht verfügbar. Keine Preise oder Zugangsdaten exportiert.")
                }
                Text("Eine Anmeldung oder gefundene Funktion bestätigt noch keine Angebotsquelle, Artikelzuordnung, Preisbedingungen oder Liefergebietsabdeckung.")
            }
            Field("Liefergebiet-Kennung · falls unabhängig bestätigt", delivery, { delivery = it }, modifier = Modifier.testTag("live_delivery_input"))
        } else if (profiles.isNotEmpty()) {
            IdPicker("Bestätigte Filiale oder Angebotsregion", profiles.map { it.id to it.label }, selectedProfile) { id ->
                model.selectProvider(); selectedProfile = id
                val profile = profiles.single { it.id == id }
                store = profile.storeId.orEmpty(); region = profile.regionId.orEmpty(); selectionError = null
            }
            profiles.singleOrNull { it.id == selectedProfile }?.let { profile ->
                Text("${profile.label} · Quellenprofil ${profile.permittedFrom} bis ${profile.permittedUntil}; Artikelgültigkeit jeweils am Angebot prüfen.", Modifier.testTag("live_profile_details"))
                Text("${profile.storeId ?: "keine Filialkennung"} · ${profile.regionId ?: "keine Regionskennung"}")
            }
        } else {
            Field("Filialkennung · falls unabhängig bestätigt", store, { store = it }, modifier = Modifier.testTag("live_store_input"))
            Field("Regionskennung · optional", region, { region = it }, modifier = Modifier.testTag("live_region_input"))
        }
        Text("Eine eingegebene Kennung allein ist kein Filial- oder Liefergebietsbeleg. Kettenweite und nationale Ersatzangebote gelten nicht automatisch für diese Filiale.")
        Field("Einkaufstag JJJJ-MM-TT", purchaseOn, { purchaseOn = it }, modifier = Modifier.testTag("live_purchase_day"))
        if (searching) {
            Field("Produktname für ${retailer.title}", searchTerm, { if (it.length <= 200) searchTerm = it },
                modifier = Modifier.testTag("live_search_term"))
            Text("Der eingegebene Suchbegriff wird erst mit deiner Abfrage an ${retailer.title} gesendet. Die Ergebnisse zeigen beobachtete Preise dieses Markts für heute.")
        }
        Button({
            runCatching { LiveOfferScope(retailer, store.takeIf { retailer != LiveRetailer.KNUSPR && it.isNotBlank() },
                region.takeIf { retailer != LiveRetailer.KNUSPR && it.isNotBlank() },
                delivery.takeIf { retailer == LiveRetailer.KNUSPR && it.isNotBlank() }, LocalDate.parse(purchaseOn),
                searchTerm.trim().takeIf { searching })
                .also { require(it.purchaseOn.toString() == purchaseOn); it.validate() } }
                .onSuccess { selectionError = null; model.refresh(it) }
                .onFailure { selectionError = "Datum und Anbieter-/Filialauswahl prüfen." }
        }, enabled = state.selectionLoaded && !state.busy && (profiles.isEmpty() || selectedProfile.isNotBlank()) &&
            (!searching || searchTerm.isNotBlank() && purchaseOn == AppCalendar.today().toString()),
            modifier = Modifier.testTag("live_offers_refresh")) {
            Text(if (searching) "Suchbegriff an ${retailer.title} senden" else "Auswahl anwenden und aktualisieren")
        }
        if (searching && purchaseOn != AppCalendar.today().toString()) Text("Wähle das heutige Datum, um Produktpreise abzufragen.")
        selectionError?.let { Hint(it) }
        state.scope?.searchTerm?.takeIf { state.result?.status == LiveRefreshStatus.LOADED }?.let {
            Text("Geladene Suche · $it", Modifier.testTag("live_applied_search"))
        }
        state.scope?.let { applied -> Text("Angewendet: ${applied.retailer.title} · ${applied.purchaseOn} · ${applied.storeId ?: applied.deliveryAreaId ?: applied.regionId ?: "kein bestätigter Filial-/Liefergebietsbezug"}", Modifier.testTag("live_applied_scope")) }
        if (requestedNeedId != null) Text("Aktualisiere eine Quelle hier bei Bedarf ausdrücklich. Die Automatik pausiert in dieser Artikelansicht.")
        else if (state.scope?.let { it.searchTerm == null } == true) {
            Text(if (state.automatic) "Automatik für diese angewendete Auswahl eingeschaltet" else "Automatik ausgeschaltet", Modifier.testTag("live_automatic_status"))
            OutlinedButton({ model.setAutomatic(!state.automatic) }, enabled = !state.busy,
                modifier = Modifier.testTag("live_automatic_toggle")) {
                Text(if (state.automatic) "Automatik ausschalten" else "Automatik für diese Auswahl einschalten")
            }
        }
        if (state.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); OutlinedButton(model::cancel) { Text("Abbrechen") } }
        state.message?.let { Hint(it) }
        state.reference?.let { reference ->
            val offer = reference.offer
            val location = when (offer.applicability) {
                LiveOfferApplicability.STORE_CONFIRMED -> offer.storeId?.let { id ->
                    listOfNotNull("Filiale $id", offer.storeEvidence?.address).joinToString(" · ")
                }
                LiveOfferApplicability.REGION_CONFIRMED -> offer.regionId?.let { "Region $it" }
                LiveOfferApplicability.DELIVERY_CONFIRMED -> offer.deliveryAreaId?.let { "Liefergebiet $it" }
                LiveOfferApplicability.CHAIN_REPORTED -> "Kettenweite Angabe"
                LiveOfferApplicability.UNKNOWN -> null
            }
            Text("Sitzungsreferenz: ${offer.title} · ${offer.retailer.title} · ${location ?: "Geltungsbereich ungeklärt"} · ${reference.scope.purchaseOn}",
                Modifier.testTag("live_session_reference"))
            OutlinedButton(model::forgetReference) { Text("Vergleichsreferenz verwerfen") }
        }
        state.result?.let { result ->
            if (result.code != null && result.code != "REFRESH_INTERVAL") Text(when (result.code) {
                "SOURCE_NOT_CONFIGURED" -> "Für diesen Anbieter ist noch kein konkretes Quellen-/Filialprofil eingerichtet."
                "SOURCE_CONFIGURATION_INVALID" -> "Das Quellenprofil konnte nicht sicher angewendet werden. Kein Netzabruf gestartet."
                "APP_DISPLAY_UNVERIFIED" -> "Quellenprofil oder geltender Abrufkontext fehlt. Keine pauschale Händlergenehmigung erforderlich."
                "SOURCE_SCOPE_OR_PERMISSION_CHANGED" -> "Quellenfreigabe oder gewählter Geltungsbereich ist nicht mehr bestätigt."
                "CAPABILITY_NOT_PERMITTED" -> "Diese Quelle unterstützt die gewählte Abfrage nicht."
                "LOGIN_REQUIRED" -> "Anmeldung erforderlich oder abgelaufen; Verbindung erneut prüfen."
                "ACCESS_BLOCKED" -> "Anbieter sperrt den Zugriff. Kein automatischer Wiederholungsversuch."
                "RATE_LIMITED" -> "Anbieter begrenzt die Abfragen. Später ausdrücklich erneut versuchen."
                "NETWORK_UNAVAILABLE" -> "Netzabruf konnte nicht abgeschlossen werden."
                "SCOPE_UNAVAILABLE" -> "Für diese Filiale oder Angebotswoche ist keine belastbare Zuordnung verfügbar. Keine Preisübernahme."
                "UNSUPPORTED_SOURCE_SCHEMA", "SOURCE_READ_OR_CONTRACT_FAILED" -> "Antwort nicht zuverlässig als Angebot auswertbar; keine neue Preisübernahme."
                "REFRESH_JOURNAL_UNAVAILABLE" -> "Lokale Abrufsteuerung nicht sicher lesbar oder speicherbar. Kein Netzabruf gestartet."
                "AUTOMATIC_REFRESH_NOT_PERMITTED" -> "Automatischer Abruf ist nicht freigegeben oder nach einem Fehler pausiert."
                else -> "Quelle derzeit nicht nutzbar."
            })
            if (result.status == LiveRefreshStatus.BLOCKED) Text("Kein freigegebener Liveabruf. Fehlende Angebote bedeuten keine vollständige Marktprüfung.", Modifier.testTag("live_offers_blocked"))
            result.transportDiagnostic?.let { diagnostic ->
                Fold("Verbindungsdetails") { Text("NETWORK_${diagnostic.name} · Keine Zugangsdaten oder Antwortinhalte in dieser Diagnose.") }
            }
            result.batch?.let { batch ->
                Text("${if (result.fromCache) "Letzter Sitzungsstand" else "Abgerufen"} ${batch.fetchedAt} · Quelle ${batch.sourceId} · Abdeckung unvollständig")
                batch.offers.mapNotNull { it.storeEvidence }.distinct().forEach { evidence ->
                    Text("Markt: ${evidence.marketName} · ${evidence.address}", Modifier.testTag("live_canonical_market"))
                    evidence.sourceRegionId?.let { Text("Offizielle Verkaufsregion $it") }
                    evidence.weekStartsOn?.let { Text("Angebotswoche ab $it. Einzelne Artikelzeiträume sind damit nicht bestätigt.") }
                    Text("Marktzuordnung geprüft ${evidence.checkedAt} · ${evidence.scopeSourceUrl}")
                    evidence.availabilitySourceUrl?.let { Text("Filialgültigkeit aus $it") }
                }
                Field("Geladene Angebote filtern · bleibt lokal", filter, { filter = it }, modifier = Modifier.testTag("live_offer_filter"))
                val rows = batch.offers.filter { it.title.contains(filter, ignoreCase = true) }
                var page by remember(batch, filter) { mutableIntStateOf(0) }
                var recipeOfferId by remember(batch, result.authorization, filter, page) { mutableStateOf<String?>(null) }
                val pageCount = (rows.size + 24) / 25
                Text("${rows.size} geladene Treffer · Seite ${if (rows.isEmpty()) 0 else page + 1}/$pageCount", Modifier.testTag("live_offer_page"))
                if (pageCount > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ page-- }, enabled = page > 0, modifier = Modifier.testTag("live_offer_previous")) { Text("Vorherige Angebote") }
                    OutlinedButton({ page++ }, enabled = page + 1 < pageCount, modifier = Modifier.testTag("live_offer_next")) { Text("Weitere Angebote") }
                }
                var target by remember(batch) { mutableStateOf("") }
                var alternative by remember(batch) { mutableStateOf("") }
                var articleToReview by remember(batch, state.comparisonSource?.result?.batch) {
                    mutableStateOf<Pair<String, Boolean>?>(null)
                }
                LaunchedEffect(articleToReview) { if (articleToReview != null) model.loadArticleCatalog() }
                if (result.status == LiveRefreshStatus.LOADED) LiveOfferMarketComparison(
                    model, state, batch, shopping, onOpenCatalog,
                    articleToReview?.first?.takeIf { articleToReview?.second == true },
                    onReview = { id -> articleToReview = id?.let { it to true } })
                val comparable = batch.offers.filter { it.isComparisonCandidate(batch.scope) }
                if (comparable.size > 1) {
                    IdPicker("Referenzangebot dieser Liste", comparable.map { it.id to it.title }, target) { target = it }
                    IdPicker("Alternativangebot dieser Liste", comparable.map { it.id to it.title }, alternative) { alternative = it }
                    OutlinedButton({ model.compare(target, alternative) }, enabled = target.isNotBlank() && alternative.isNotBlank() && !state.busy) { Text("Waren-Grundpreise geprüft vergleichen") }
                }
                val ids = state.comparedOfferIds
                val acrossSources = state.comparisonSource?.result?.batch?.offers.orEmpty().any { it.id == ids?.second }
                if (!acrossSources && ids != null && (ids == (target to alternative) || state.reference?.offer?.id == ids.first)) {
                    state.comparison?.let { result ->
                        LiveOfferPriceComparison(result) {
                            val left = comparable.singleOrNull { it.id == ids.first }
                                ?: state.retainedReference()?.offer?.takeIf { it.id == ids.first }
                            val right = comparable.singleOrNull { it.id == ids.second }
                            if (left != null && right != null && shopping != null)
                                LiveComparedShoppingNeed(model, state, shopping, left, right)
                        }
                    }
                }
                if (rows.isEmpty()) Text("Keine passenden geladenen Angebote. Keine Aussage über das gesamte Sortiment.")
                if (batch.offers.any { it.priceDetails?.appCents != null && it.merchandiseCents == null })
                    Text("Reine Apppreise bleiben von Einkaufsbedarf und Warenpreisvergleich getrennt.", Modifier.testTag("live_app_price_only"))
                rows.drop(page * 25).take(25).forEach { offer -> Panel {
                    val rowTag = offer.sourceProductId ?: offer.id
                    Section(offer.title, when (offer.kind) { LiveOfferKind.PROMOTION -> "Aktionsangabe"; LiveOfferKind.REGULAR -> "Normalpreisangabe"; else -> "Preisart ungeklärt" })
                    fun cents(value: Long?) = value?.let { BigDecimal.valueOf(it, 2).toPlainString().replace('.', ',') + " €" } ?: "unbekannt"
                    Text("Warenpreis: ${cents(offer.merchandiseCents)} · Pfand: ${cents(offer.depositCents)} · zusammen: ${cents(offer.checkoutCents)}")
                    offer.priceDetails?.let { detail ->
                        detail.brand?.let { Text("Markenangabe der Quelle: $it") }
                        Text("Normalpreisangabe der Quelle: ${cents(detail.regularCents)}",
                            Modifier.testTag("live_regular_$rowTag"))
                        detail.previousDisplay?.let { Text("Vergleichsangabe der Quelle: $it",
                            Modifier.testTag("live_previous_$rowTag")) }
                        detail.appCents?.let { Text("Bedingter Apppreis der Quelle: ${cents(it)} · getrennt vom allgemeinen Warenpreis",
                            Modifier.testTag("live_app_price_$rowTag")) }
                        detail.unitPriceDisplay?.let { Text("Veröffentlichte Grundpreisangabe: $it · Packungsmenge und Mengenbasis ungeprüft",
                            Modifier.testTag("live_unit_text_$rowTag")) }
                        detail.wishlistUntilLocal?.let { Text("Zusätzliche lokale Zeitangabe der Quelle: $it · Bedeutung als Angebotsende ungeprüft") }
                    }
                    Text("Menge: ${offer.quantityMilli?.let(Amounts::format) ?: "unbekannt"} ${offer.unit?.label.orEmpty()} · Basis ${offer.quantityBasis?.name ?: "unbekannt"}")
                    offer.packageDescription?.let { Text("Packungsangabe der Quelle: $it · keine bestätigte Mengenbasis daraus abgeleitet") }
                    Text("Grundpreis: ${offer.unitPriceText()?.replace('.', ',') ?: "unbekannt"}")
                    Text("Gültigkeit: ${offer.validFrom ?: "unbekannt"} bis ${offer.validUntil ?: "unbekannt"} · Preisstand Quelle ${offer.sourceObservedAt ?: "unbekannt"}")
                    Text("${when (offer.applicability) {
                        LiveOfferApplicability.STORE_CONFIRMED -> "Filialbezug bestätigt"
                        LiveOfferApplicability.REGION_CONFIRMED -> "Regionsbezug bestätigt"
                        LiveOfferApplicability.CHAIN_REPORTED -> "Kettenweite Angabe · Filiale ungeprüft"
                        LiveOfferApplicability.DELIVERY_CONFIRMED -> "Liefergebiet bestätigt"
                        LiveOfferApplicability.UNKNOWN -> "Geltungsbereich ungeklärt"
                    }} · ${offer.storeId ?: offer.deliveryAreaId ?: offer.regionId ?: "keine genaue Zuordnung"}")
                    if (!offer.conditionsConfirmed) Text("Diese Quellangabe allein bestätigt keine Preisbedingungen. Ein Vergleich benötigt zusätzlich einen unabhängigen Nachweis.")
                    offer.conditions?.let { Text(it) }
                    Text(offer.sourceProductId?.let { "Quellenartikel $it · ${offer.sourceUrl}" } ?: "Quelle ${offer.sourceUrl}")
                    offer.productPageUrl?.let { page ->
                        OutlinedButton({
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
                                .onFailure { selectionError = "Originalangebot konnte nicht geöffnet werden." }
                        }, modifier = Modifier.testTag("live_product_page_$rowTag")) { Text("Originalangebot öffnen") }
                    }
                    if (offer.merchandiseCents != null) {
                        Text(if (offer.id in state.reviewedOffers) "Artikel und Gebinde für diese Sitzung gerätegebunden bestätigt. Bei jeder Aktion erneut geprüft."
                            else "Produktfassung und Gebinde noch nicht unabhängig bestätigt.", Modifier.testTag("live_article_status_$rowTag"))
                        val eligible = offer.isComparisonCandidate(batch.scope)
                        if (!offer.matchesLocation(batch.scope)) Text("Für den Filialpreisvergleich fehlt eine bestätigte Zuordnung dieser Angabe zu einer Filiale oder Region.")
                        else if (!eligible) Text("Die veröffentlichte Gültigkeit schließt den gewählten Einkaufstag aus.")
                        OutlinedButton({ articleToReview = offer.id to false }, enabled = !state.busy && eligible,
                            modifier = Modifier.testTag("live_review_$rowTag")) { Text("Mit eigenem Produkt abgleichen") }
                        if (articleToReview == (offer.id to false)) OfferArticleReviewPanel(model, offer, batch.scope,
                            state.articleCatalog, !state.busy, onOpenCatalog) { articleToReview = null }
                        if (result.status == LiveRefreshStatus.LOADED && !result.fromCache && offer.id in state.reviewedOffers) {
                            val expanded = recipeOfferId == offer.id
                            OutlinedButton({ recipeOfferId = if (expanded) null else offer.id }, enabled = !state.busy,
                                modifier = Modifier.testTag("live_recipe_$rowTag")) {
                                Text(if (expanded) "Rezeptnamen ausblenden" else "Eigene Rezepte mit diesem Artikel")
                            }
                            if (expanded && !state.busy) {
                                val lookup = remember(model, offer, batch.scope) { model.recipeNamesForOffer(offer, batch.scope) }
                                val matches = lookup.collectAsStateWithLifecycle(initialValue = null).value
                                when {
                                    matches == null -> Text("Rezeptzuordnung derzeit nicht bestätigt.")
                                    matches.isEmpty() -> Text("Kein aktuelles eigenes Rezept enthält diese Produktfassung.")
                                    else -> Column {
                                        Text("Eigene Rezepte mit genau dieser Produktfassung")
                                        matches.forEach { Text(it) }
                                    }
                                }
                            }
                        }
                        if (shopping != null) OutlinedButton({ model.previewShoppingNeed(offer.id, shopping) },
                            enabled = !state.busy && offer.id in state.reviewedOffers,
                            modifier = Modifier.testTag("live_need_$rowTag")) { Text("Livepreis auf bekannten Einkaufsbedarf anwenden") }
                        OutlinedButton({ model.rememberReference(offer.id) }, enabled = !state.busy && eligible,
                            modifier = Modifier.testTag("live_remember_${offer.id}")) { Text("Als Vergleichsreferenz wählen") }
                        if (state.reference != null) OutlinedButton({ model.compareWithReference(offer.id) }, enabled = !state.busy && eligible,
                            modifier = Modifier.testTag("live_reference_compare_${offer.id}")) { Text("Mit Sitzungsreferenz vergleichen") }
                    }
                } }
            }
        }
        state.needPreviews.filter { it.alternative == null && it.report == shopping }.forEach { preview ->
            val offer = state.batches.asSequence().flatMap { it.offers.asSequence() }.firstOrNull { it.id == preview.offerId }
            if (offer != null) Panel {
                Section("Livepreis für ${preview.line.need.name}", "Nur bekannte Bedarfsmenge · keine Buchung")
                Text("${offer.retailer.title} · ${offer.title}")
                val need = preview.line.need; val quote = preview.quote.packs
                Text("${Amounts.format(need.knownMissing)} ${need.unit.label} bekannt fehlend · ${quote.count} Angebotsgebinde", Modifier.testTag("live_need_quantity"))
                Text("Kaufmenge ${Amounts.format(quote.amount)} ${need.unit.label} · Überschuss ${Amounts.format(quote.surplus)} ${need.unit.label}")
                Text("Warenkosten für diesen Bedarf: ${quote.costCents?.let(Money::format) ?: "unbekannt"}", Modifier.testTag("live_need_cost"))
                Text("Pfand für ${quote.count} Angebotsgebinde: ${preview.quote.depositCents?.let(Money::format) ?: "unbekannt"}",
                    Modifier.testTag("live_need_deposit"))
                Text("Warenwert mit Pfand: ${preview.quote.goodsWithDepositCents?.let(Money::format) ?: "unbekannt"}",
                    Modifier.testTag("live_need_with_deposit"))
                if (need.unknownRequirements > 0) Text("${need.unknownRequirements} weitere Bedarfsmenge(n) unbekannt; kein vollständiger Einkaufsbetrag.")
                if (preview.line.firstNeededOn?.let { it < preview.report.scope.purchaseOn } == true) Text("Einkauf liegt nach dem ersten Bedarfstermin ${preview.line.firstNeededOn}.")
                Text("Bekannter Budgetrest vor dieser Live-Vorschau: ${preview.report.budget.remainingBudgetCents?.let(Money::format) ?: "unbekannt"}")
                Text("Die Vorschau umfasst nur den bekannten Bedarf für diesen Artikel. Keine Budgetreservierung, kein Marktbestpreis und keine Übernahme als bezahlter historischer Preis.")
            }
        }
        if (onOpenShopping != null) OutlinedButton(onOpenShopping, modifier = Modifier.testTag("live_open_shopping")) { Text("Zu den Einkaufsvorschlägen") }
        Text("Automatik prüft ausschließlich bei sichtbarer Angebotsseite und respektiert den belegten Quellenrhythmus, auch nach Neustart. Nach Fehlern ist eine erfolgreiche ausdrückliche neue Abfrage nötig. Preise werden nicht dauerhaft gespeichert. Gesperrte Quellen starten keinen Abruf. Knuspr und Picnic sind vorläufig zurückgestellt.")
    }
}
