package de.ernaehrung.demo.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.data.local.*
import java.time.Instant
import java.time.LocalDate
import java.net.URI
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest

internal data class C14LiveCard(val offer: LiveOffer, val scope: LiveOfferScope, val versionId: String?)
internal data class LiveOfferSelection(val offer: LiveOffer, val scope: LiveOfferScope, val authorization: LiveSourceGrant)
internal data class LiveNeedAlternative(val offerId: String, val quote: LiveNeedQuote)
internal data class LiveNeedPreview(val offerId: String, val report: ShoppingReport,
    val line: ShoppingLine, val quote: LiveNeedQuote, val alternative: LiveNeedAlternative? = null) {
    fun usesOnly(ids: Set<String>): Boolean = offerId in ids && (alternative == null || alternative.offerId in ids)
}
internal data class LiveComparisonSource(val scope: LiveOfferScope, val result: LiveRefreshResult? = null)
internal data class NearbyPriceSearchState(
    val area: NearbyOfferArea?,
    val day: LocalDate,
    val terms: List<String>,
    val busy: Boolean = false,
    val plannedQueries: Int = 0,
    val completedQueries: Int = 0,
    val loadedQueries: Int = 0,
    val marketIds: Set<String> = emptySet(),
    val limited: Boolean = false,
    val message: String? = null,
    val results: List<LiveRefreshResult> = emptyList(),
    val attemptedScopes: Set<LiveOfferScope> = emptySet(),
    val retryAfterByStore: Map<Pair<LiveRetailer, String?>, Instant> = emptyMap()
)

internal data class LiveOffersUiState(val busy: Boolean = false, val scope: LiveOfferScope? = null,
    val result: LiveRefreshResult? = null, val message: String? = null, val connection: KnusprConnectionInfo? = null,
    val discovery: KnusprToolDiscovery? = null, val authorizationUrl: URI? = null,
    val automatic: Boolean = false, val selectionLoaded: Boolean = false, val comparison: LivePriceComparison? = null,
    val reference: LiveOfferSelection? = null, val authorizedEvidenceRef: String? = null,
    val articleCatalog: List<ProductVersionEntity> = emptyList(), val reviewedOffers: Set<String> = emptySet(),
    val needPreviews: List<LiveNeedPreview> = emptyList(), val comparisonSource: LiveComparisonSource? = null,
    val comparedOfferIds: Pair<String, String>? = null,
    val nearbyArea: NearbyOfferArea? = null, val nearbyCoverage: NearbyOfferCoverage? = null,
    val nearbyResults: List<LiveRefreshResult> = emptyList(),
    val nearbyPrices: NearbyPriceSearchState? = null) {
    val connected: Boolean get() = connection != null
    val results: List<LiveRefreshResult> get() {
        val existing = listOfNotNull(result, comparisonSource?.result) + nearbyResults
        val prices = nearbyPrices?.results.orEmpty()
        if (prices.isEmpty()) return existing
        val seen = existing.flatMap { it.batch?.offers.orEmpty() }.mapTo(mutableSetOf()) { it.id }
        return existing + prices.map { result ->
            val batch = result.batch
            if (batch == null) result else result.copy(batch = batch.copy(offers = batch.offers.filter { seen.add(it.id) }))
        }
    }
    val batches: List<LiveOfferBatch> get() = results.mapNotNull { it.batch }
    fun retainedReference(): LiveOfferSelection? = reference?.takeIf { ref ->
        ref.authorization.cachePermitted && batches.none { batch -> batch.offers.any { it.id == ref.offer.id } }
    }
}

/** No FoodStore/Room writer and no health/profile export. HTTP happens only on
 * explicit connection/selection; unapproved catalogue sources never start IO. */
internal class LiveOffersViewModel(context: Context, runtime: LiveOfferRuntime? = null,
    private val http: OfferHttp = HttpsOfferHttp(), comparison: LiveOfferComparison? = null,
    private val sources: ReviewedOfferSources = ReviewedOfferSources.bundled(context),
    private val readCatalog: suspend () -> List<ProductVersionEntity> = {
        FoodDatabase.localSandbox(context.applicationContext).foodDao().allVersions()
    }, proofVerifier: OfferArticleProofVerifier = AndroidOfferArticleProof) : ViewModel() {
    private val app = context.applicationContext
    private val dynamicEnabled = runtime == null
    private val dynamicRegistry = DynamicOfferRegistry()
    private val dynamicHttp = DynamicRetailerHttp(http)
    private val runtime = runtime ?: sources.nearbyRuntime(http, dynamicHttp,
        DynamicOfferJournal(app, PrivateOfferSettings.forApp(app)), dynamicRegistry)
    private val suppliedComparison = comparison
    private val articles = LiveArticleReviewSession({ scope, id, grant -> this.runtime.permitsSnapshot(scope, id, grant) }, proofVerifier)
    private var pendingArticle: Pair<String, Long>? = null
    val configuredSources: List<ReviewedOfferSources.Profile> get() = sources.profiles
    val invalidSourceProfiles: Int get() = sources.invalidProfiles
    private val privateStore = PrivateKnusprStore.forApp(app)
    private val settings = PrivateOfferSettings.forApp(app)
    private val nearbyPreferences = NearbyOfferPreferences(app)
    private val mutable = MutableStateFlow(LiveOffersUiState(nearbyArea = nearbyPreferences.read()))
    private var nearbyRefreshing = false
    private var priceSearching = false
    private var priceTargets: List<NearbyPriceProfile> = emptyList()
    private var marketDirectoryCache: Triple<NearbyOfferArea, Instant, C19MarketDirectoryResult>? = null
    private var officialCache: Triple<NearbyOfferArea, LocalDate, Pair<Instant, DynamicRetailerDirectory.Resolution>>? = null
    private var lastDirectoryRequest: Pair<NearbyOfferArea, Instant>? = null
    val state = mutable.asStateFlow()
    private var work: Job? = null
    private var comparisonUsesReference = false
    private var referenceWork: Job? = null
    @Volatile private var generation = 0L
    private data class CatalogSnapshot(val sequence: Long, val versions: Result<List<ProductVersionEntity>>)
    private var catalogReadSequence = 0L
    private var catalogReadsInFlight = 0
    private var latestCatalogSnapshot: CatalogSnapshot? = null
    private var authTicket: Long? = null
    init {
        val expected = generation
        viewModelScope.launch {
            val selection = withContext(Dispatchers.IO) { runCatching { settings.selection() }.getOrNull() }
            mutable.value = if (generation == expected) mutable.value.copy(scope = selection?.scope,
                automatic = selection?.automatic == true, selectionLoaded = true)
                else mutable.value.copy(selectionLoaded = true)
        }
    }
    override fun onCleared() { generation++; articles.clear(); super.onCleared() }

    private fun cancelArticlePrompt() { pendingArticle = null; articles.cancel() }
    fun cancelArticleReview(challengeId: String) {
        if (pendingArticle?.first == challengeId) cancelArticlePrompt()
    }
    /** Main-thread callers share the newest completed snapshot only while catalog reads overlap. */
    private suspend fun currentCatalog(): Result<List<ProductVersionEntity>> {
        val sequence = ++catalogReadSequence
        catalogReadsInFlight++
        try {
            val versions: Result<List<ProductVersionEntity>> = try {
                Result.success(withContext(Dispatchers.IO) { readCatalog() })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            val newer = latestCatalogSnapshot
            if (newer != null && newer.sequence > sequence) return newer.versions
            latestCatalogSnapshot = CatalogSnapshot(sequence, versions)
            return versions
        } finally {
            catalogReadsInFlight--
            if (catalogReadsInFlight == 0) latestCatalogSnapshot = null
        }
    }
    private fun eligibleCatalog(versions: List<ProductVersionEntity>): List<ProductVersionEntity> {
        val now = System.currentTimeMillis()
        val currentIds = versions.asSequence()
            .filter { it.recordedAt <= now }
            .groupBy { it.productId }
            .mapValues { (_, history) ->
                val latestRevision = history.maxOf { it.revision }
                history.singleOrNull { it.revision == latestRevision }?.id
            }
        return versions.filter { version ->
            version.recordedAt <= now && currentIds[version.productId] == version.id &&
                version.source != Source.DEMO && version.quality in setOf(Quality.CONFIRMED, Quality.SOURCED) &&
                version.baseUnit in setOf(BaseUnit.GRAM, BaseUnit.MILLILITRE)
        }.sortedBy { it.name }
    }
    private fun reviewedIds(value: LiveOffersUiState, versions: List<ProductVersionEntity>): Set<String> {
        val ids = value.batches.flatMap { batch -> batch.offers.filter { articles.reviewed(it, batch.scope, versions) != null } }
            .mapTo(mutableSetOf()) { it.id }
        value.retainedReference()?.let { if (articles.reviewed(it.offer, it.scope, versions) != null) ids.add(it.offer.id) }
        return ids
    }

    private fun selection(value: LiveOffersUiState, offerId: String): LiveOfferSelection? =
        value.results.mapNotNull { result ->
            val batch = result.batch ?: return@mapNotNull null
            val authorization = result.authorization ?: return@mapNotNull null
            batch.offers.singleOrNull { it.id == offerId }?.let { LiveOfferSelection(it, batch.scope, authorization) }
        }.singleOrNull()

    private fun retainDisplayedArticles(value: LiveOffersUiState) {
        val ids = value.batches.flatMap { it.offers }.mapTo(mutableSetOf()) { it.id }
        value.reference?.let { ids.add(it.offer.id) }
        cancelArticlePrompt()
        articles.retainOnly(ids)
    }

    fun loadArticleCatalog() {
        if (mutable.value.busy) return
        val expected = generation
        viewModelScope.launch {
            val versions = currentCatalog().getOrNull()
            if (expected != generation) return@launch
            val checked = withCurrentArticleReviews(mutable.value, versions)
            mutable.value = if (versions != null) checked.copy(articleCatalog = eligibleCatalog(versions))
                else checked.copy(message = "Eigener Katalog konnte nicht gelesen werden. Keine Artikelzuordnung bestätigt.")
        }
    }
    fun prepareArticleReview(offerId: String, draft: LiveArticleReviewDraft,
        onPrepared: (LiveArticleReviewSession.Challenge) -> Unit) {
        val value = currentForAction() ?: return
        val (offer, scope, grant) = selection(value, offerId) ?: return
        if (!offer.isComparisonCandidate(scope) || !draft.reviewConfirmed) return
        cancelArticlePrompt(); val expected = ++generation
        mutable.value = value.copy(busy = true, comparison = null, needPreviews = emptyList())
        work = viewModelScope.launch {
            try {
                val versions = currentCatalog().getOrThrow()
                if (generation != expected) return@launch
                val challenge = articles.prepare(offer, scope, grant, draft, versions)
                pendingArticle = challenge.id to expected
                publishValidated(mutable.value.copy(busy = false, articleCatalog = eligibleCatalog(versions)))
                if (pendingArticle?.first == challenge.id) onPrepared(challenge)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (generation == expected) {
                cancelArticlePrompt()
                mutable.value = mutable.value.copy(busy = false,
                    message = "Artikelreview nicht bereit: ${failure.message?.take(240) ?: "Katalog, Gebinde oder Quelle erneut prüfen."}")
            } }
        }
    }
    fun acceptArticleReview(challengeId: String, proof: OfferArticleProof) {
        val expected = generation
        if (pendingArticle != (challengeId to expected) || mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true)
        work = viewModelScope.launch {
            try {
                val versions = currentCatalog().getOrThrow()
                if (generation != expected || pendingArticle != (challengeId to expected)) return@launch
                articles.accept(challengeId, proof, versions); pendingArticle = null
                publishValidated(mutable.value.copy(busy = false, articleCatalog = eligibleCatalog(versions),
                    reviewedOffers = reviewedIds(mutable.value, versions), comparison = null, needPreviews = emptyList(),
                    message = "Genau dieser Artikel und dieses Gebinde gerätegebunden für die Sitzung bestätigt. Keine Buchung erzeugt."))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == expected) {
                cancelArticlePrompt(); mutable.value = mutable.value.copy(busy = false,
                    message = "Gerätebestätigung, Produktfassung oder Angebotsstand nicht mehr gültig. Artikel erneut prüfen.")
            } }
        }
    }
    fun previewShoppingNeed(offerId: String, report: ShoppingReport, alternativeId: String? = null) {
        val value = currentForAction() ?: return
        val (offer, scope) = selection(value, offerId)
            ?: value.retainedReference()?.takeIf { alternativeId != null && it.offer.id == offerId } ?: return
        val other = alternativeId?.let { id ->
            if (value.comparedOfferIds != (offerId to id) || value.comparison?.rateOrder == null) return
            selection(value, id) ?: return
        }
        if (report.scope.purchaseOn != scope.purchaseOn.toString() || (other != null && other.scope.purchaseOn != scope.purchaseOn)) {
            mutable.value = value.copy(needPreviews = emptyList(), message = "Einkaufsliste und Angebot müssen denselben Einkaufstag verwenden."); return
        }
        val expected = generation; mutable.value = value.copy(busy = true)
        work = viewModelScope.launch {
            try {
                val versions = currentCatalog().getOrThrow()
                if (generation != expected) return@launch
                val versionId = articles.reviewed(offer, scope, versions)?.productVersionId
                val quotes = report.items.filter { it.need.versionId == versionId }.mapNotNull { line ->
                    if (other == null) articles.previewNeed(offer, scope, line.need, versions)
                        ?.let { LiveNeedPreview(offerId, report, line, it) }
                    else articles.previewComparedNeed(offer, scope, other.offer, other.scope, line.need, versions)
                        ?.let { (left, right) -> LiveNeedPreview(offerId, report, line, left, LiveNeedAlternative(other.offer.id, right)) }
                }
                publishValidated(withCurrentArticleReviews(mutable.value, versions).copy(busy = false, needPreviews = quotes,
                    message = if (other != null && quotes.isEmpty())
                        "Kein gemeinsamer Bedarf mit bestätigter Produktfassung, Mengenbasis und Einkaufstag für beide Angebote."
                        else if (quotes.isEmpty()) "Kein passender bestätigter Artikel mit bekanntem Bedarf. Produktfassung, Einheit und Datum prüfen."
                        else "Live-Warenpreis auf den bekannten Bedarf angewendet. Teilvorschau, keine Kauf- oder Budgetbuchung."))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == expected) mutable.value = withCurrentArticleReviews(mutable.value, null).copy(
                busy = false, message = "Aktueller Bedarfsabgleich nicht möglich; keine Einkaufsposition geändert.") }
        }
        referenceWork = work.takeIf { alternativeId != null && comparisonUsesReference }
    }

    /** Read local recipe titles only while this exact displayed article retains its review. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recipeNamesForOffer(offer: LiveOffer, scope: LiveOfferScope): Flow<List<String>?> {
        val dao = FoodDatabase.localSandbox(app).foodDao()
        fun reviewedVersion(ui: LiveOffersUiState, versions: List<ProductVersionEntity>): String? {
            val result = ui.results.singleOrNull { it.batch?.let { batch -> batch.scope == scope && batch.offers.any { candidate -> candidate.id == offer.id } } == true }
            val batch = result?.batch
            if (ui.busy || result == null || result.status != LiveRefreshStatus.LOADED || result.fromCache ||
                batch == null || batch.scope != scope || batch.offers.singleOrNull { it.id == offer.id } != offer ||
                offer.id !in ui.reviewedOffers || !runtime.permitsSnapshot(scope, offer.sourceId, result.authorization)) return null
            return articles.reviewed(offer, scope, versions)?.productVersionId
        }
        return combine(state, dao.observeVersions()) { ui, versions -> reviewedVersion(ui, versions) }
            .distinctUntilChanged().transformLatest<String?, List<String>?> { versionId ->
                emit(null)
                if (versionId != null) dao.observeRecipeNamesUsing(versionId).collect { names ->
                    // A recipe edit can emit before the next offer/permission tick.
                    val currentVersions = dao.allVersions()
                    emit(names.takeIf { reviewedVersion(state.value, currentVersions) == versionId })
                }
            }.catch { emit(null) }.distinctUntilChanged()
    }

    /** Only still-authorized observations are projected into the new shop; an exact
     * independent article review is required for automatically matching a list item. */
    internal fun c14OfferCards(versions: List<ProductVersionEntity>): List<C14LiveCard> {
        val ui = validated(mutable.value)
        val now = Instant.now()
        return ui.batches.flatMap { batch -> batch.offers.filter { offer ->
            offer.fetchedAt <= now && offer.fetchedAt >= now.minusSeconds(86400)
        }.map { offer ->
            C14LiveCard(offer, batch.scope, articles.reviewed(offer, batch.scope, versions)?.productVersionId)
        } }.distinctBy { it.offer.id }
    }

    /** Live packs are eligible only at the same date and exact stationary scope, with
     * no extra conditions, an independently reviewed net amount and known deposit. */
    internal fun c14Pack(card: C14LiveCard, need: ShoppingNeed, day: String,
        versions: List<ProductVersionEntity>): LiveNeedQuote? {
        val offer = card.offer
        if (card.scope.purchaseOn.toString() != day || card.versionId != need.versionId ||
            offer.applicability != LiveOfferApplicability.STORE_CONFIRMED || !offer.matchesLocation(card.scope) ||
            !offer.conditions.isNullOrBlank() || offer.depositCents == null ||
            !c14OfferCards(versions).contains(card)) return null
        if (card.scope.searchTerm == null) {
            if (!offer.applicable(card.scope) || !offer.conditionsConfirmed ||
                offer.quantityBasis !in setOf(OfferQuantityBasis.NET, OfferQuantityBasis.DRAINED)) return null
        } else if (card.scope.purchaseOn != AppCalendar.today()) return null
        // The signed review still checks the exact independent product revision, effective
        // dates and conditions, net/drained pack basis and whole-pack deposit.
        return articles.previewNeed(offer, card.scope, need, versions)?.takeIf { it.goodsWithDepositCents != null }
    }

    /** Keep the exact independent authorization of each loaded observation.
     * Replacements with the same source ID do not reauthorize old prices. */
    internal fun c13OfferContext(): String {
        val now = Instant.now()
        val day = AppCalendar.today()
        return validated(mutable.value).batches.flatMap { it.offers }.filter { offer ->
            offer.kind == LiveOfferKind.PROMOTION && offer.conditionsConfirmed &&
            offer.applicability != LiveOfferApplicability.UNKNOWN && offer.merchandiseCents != null &&
            offer.validFrom?.let { it <= day } == true && offer.validUntil?.let { it >= day } == true &&
            offer.fetchedAt <= now && offer.fetchedAt >= now.minusSeconds(86400)
        }.distinctBy { it.id }.take(40).joinToString("\n") { offer ->
            "${offer.title} · ${offer.retailer.title} · ${Money.format(requireNotNull(offer.merchandiseCents))} · ${offer.packageDescription.orEmpty()} · gültig bis ${offer.validUntil} · ${offer.conditions.orEmpty()}"
        }
    }

    private fun validated(value: LiveOffersUiState): LiveOffersUiState {
        fun permitted(result: LiveRefreshResult?): Boolean = result?.batch?.let {
            runtime.permitsSnapshot(it.scope, it.sourceId, result.authorization)
        } ?: true
        val validBatch = permitted(value.result)
        val validOther = validBatch && permitted(value.comparisonSource?.result)
        val validNearby = value.nearbyResults.filter(::permitted)
        val validPrices = value.nearbyPrices?.takeIf { it.area == value.nearbyArea }?.let { search ->
            val current = search.results.filter(::permitted)
            if (current.size == search.results.size) search else search.copy(results = current,
                loadedQueries = current.size, limited = true, message = "Einige Preisquellen sind nicht mehr für diesen Markt oder Tag verfügbar.")
        }
        val validReference = value.reference?.let {
            it.authorization.cachePermitted && runtime.permitsSnapshot(it.scope, it.offer.sourceId, it.authorization)
        } ?: true
        if (validBatch && validOther && validReference && validNearby.size == value.nearbyResults.size && validPrices == value.nearbyPrices) return value
        val remaining = value.copy(result = value.result.takeIf { validBatch },
            comparisonSource = value.comparisonSource.takeIf { validOther },
            nearbyResults = validNearby, nearbyPrices = validPrices,
            nearbyCoverage = value.nearbyCoverage?.let { coverage ->
                coverage.copy(loadedSourceIds = coverage.loadedSourceIds.filterTo(mutableSetOf()) { id ->
                    validNearby.any { it.status == LiveRefreshStatus.LOADED && coverage.sources.any { source ->
                        source.profile.id == id && source.profile.scope(coverage.day) == it.batch?.scope
                    } }
                })
            },
            reference = value.reference.takeIf { validReference }, comparison = null, comparedOfferIds = null, needPreviews = emptyList(),
            authorizedEvidenceRef = value.authorizedEvidenceRef.takeIf { validBatch },
            automatic = value.automatic && validBatch,
            message = "Quellenfreigabe oder Geltungsbereich geändert. Betroffene Sitzungsdaten verworfen; diese Quelle erneut ausdrücklich aktualisieren.")
        retainDisplayedArticles(remaining)
        val visibleIds = remaining.batches.flatMap { it.offers }.map { it.id }.toSet()
        return remaining.copy(reviewedOffers = value.reviewedOffers.intersect(visibleIds))
    }
    private fun publishValidated(value: LiveOffersUiState): Job? {
        val checked = validated(value)
        mutable.value = checked
        val scope = value.scope
        if (!value.automatic || checked.automatic || scope == null) return null
        val expected = generation
        return viewModelScope.launch(Dispatchers.IO) {
            val saved = runCatching { settings.pauseAutomatic(scope) { generation == expected } }.isSuccess
            if (!saved) withContext(Dispatchers.Main) {
                if (generation == expected) mutable.value = mutable.value.copy(
                    message = "Betroffene Sitzungsdaten verworfen. Automatik in dieser Sitzung ausgeschaltet; lokale Einstellung konnte nicht sicher gespeichert werden.")
            }
        }
    }
    private fun currentForAction(): LiveOffersUiState? {
        val value = mutable.value
        if (value.busy) return null
        if (validated(value) !== value) { publishValidated(value); return null }
        return value
    }
    /** Location choice is explicit and persists only the rounded centre for future foreground visits. */
    fun setNearbyArea(area: NearbyOfferArea?, day: LocalDate) {
        if (nearbyRefreshing) stopNearbyRefresh()
        cancelNearbyPriceSearch()
        if (mutable.value.busy) return
        nearbyPreferences.save(area)
        if (area == null) {
            marketDirectoryCache = null
            officialCache = null
            dynamicRegistry.clear()
            priceTargets = emptyList()
            lastDirectoryRequest = null
            articles.clear()
            cancelArticlePrompt()
            mutable.value = mutable.value.copy(nearbyArea = null, nearbyCoverage = null,
                nearbyResults = emptyList(), nearbyPrices = null, reviewedOffers = emptySet(), busy = false, message = null)
        } else refreshNearby(day, area, explicit = true)
    }

    /** Called only by the visible offers tab. No timer or background worker is registered. */
    fun ensureNearby(day: LocalDate) {
        val current = mutable.value
        val area = current.nearbyArea ?: return
        if (!current.selectionLoaded || current.busy || current.nearbyCoverage?.let { it.area == area && it.day == day &&
                Instant.now() < it.checkedAt.plusSeconds(if (it.directoryError || it.directoryLimited) 120 else 600) } == true ||
            current.result != null || current.comparisonSource != null) return
        refreshNearby(day, area, explicit = false)
    }

    fun stopNearbyRefresh() {
        cancelNearbyPriceSearch()
        if (!nearbyRefreshing) return
        generation++; work?.cancel(); nearbyRefreshing = false
        dynamicRegistry.clear()
        priceTargets = emptyList()
        // Discard incomplete results. A cancelled request is not successful coverage.
        mutable.value = mutable.value.copy(busy = false, nearbyCoverage = null, nearbyResults = emptyList(),
            nearbyPrices = null, reviewedOffers = emptySet(), message = null)
        cancelArticlePrompt(); articles.clear()
    }

    fun refreshNearby(day: LocalDate, requestedArea: NearbyOfferArea? = mutable.value.nearbyArea,
        explicit: Boolean = true) {
        val area = requestedArea ?: return
        val current = mutable.value
        if (current.busy) return
        val previous = validated(current)
        // Reuse only already displayed, still-authorized results for this exact area/day during the source's floor.
        val retained = if (previous.nearbyCoverage?.let { it.area == area && it.day == day } == true)
            previous.nearbyResults else emptyList()
        if (retained.isNotEmpty() && previous.nearbyCoverage?.let {
                it.directoryReady && !it.directoryLimited && it.sources.size == retained.size &&
                    Instant.now() < it.checkedAt.plusSeconds(600)
            } == true && retained.all { it.refreshAfter?.let { after -> Instant.now() < after } == true }) {
            publishValidated(previous.copy(message = "Die verfügbaren Angebote wurden bereits geladen. Der erneute Abruf folgt dem Aktualisierungsabstand der Quelle."))
            return
        }
        if (previous.nearbyCoverage?.let { it.area == area && it.day == day } == true &&
            lastDirectoryRequest?.let { it.first == area && Instant.now() < it.second.plusSeconds(120) } == true &&
            previous.nearbyCoverage?.let { it.directoryError || it.directoryLimited } == true) {
            val coverage = requireNotNull(previous.nearbyCoverage)
            publishValidated(previous.copy(nearbyCoverage = coverage.copy(
                directoryMessage = "Bitte frühestens zwei Minuten nach dem letzten Abruf erneut versuchen.")))
            return
        }
        cancelArticlePrompt(); articles.clear(); work?.cancel(); val expected = ++generation
        nearbyRefreshing = true
        val sameAreaAndDay = previous.nearbyCoverage?.let { it.area == area && it.day == day } == true
        if (!sameAreaAndDay) {
            dynamicRegistry.clear()
            priceTargets = emptyList()
        }
        mutable.value = current.copy(nearbyArea = area, nearbyCoverage = NearbyOfferCoverage(area, day),
            nearbyResults = emptyList(), nearbyPrices = previous.nearbyPrices.takeIf { sameAreaAndDay },
            busy = true, scope = null, result = null, comparisonSource = null,
            automatic = false, message = null, reference = null, comparison = null, comparedOfferIds = null,
            authorizedEvidenceRef = null, reviewedOffers = emptySet(), needPreviews = emptyList())
        work = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { settings.clearSelection() }
                val now = Instant.now()
                val cached = marketDirectoryCache?.takeIf { it.first == area &&
                    now < it.second.plusSeconds(if (it.third.limited) 120 else 600) }?.third
                val directory = cached ?: run {
                    if (lastDirectoryRequest?.let { it.first == area && now < it.second.plusSeconds(120) } == true)
                        throw IllegalStateException("Directory refresh interval")
                    lastDirectoryRequest = area to now
                    val emptyOfficial = C19OfficialMarketDiscovery.Result(emptyList(), emptyMap(), true, emptySet())
                    val direct = if (dynamicEnabled) try {
                        withContext(Dispatchers.IO) { C19OfficialMarketDiscovery.discover(area, dynamicHttp) }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { emptyOfficial } else emptyOfficial
                    val osm = if (direct.limited || !direct.successfulRetailers.containsAll(nearbyOfferRetailers))
                        try { runInterruptible(Dispatchers.IO) { NearbyOfferDirectory.discover(area) } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null } else null
                    ensureActive()
                    if (expected != generation) return@launch
                    C19MarketDirectoryResult.merge(area, direct, osm).also {
                        if (it.ready) marketDirectoryCache = Triple(area, Instant.now(), it)
                    }
                }
                if (expected != generation) return@launch
                if (!directory.ready) {
                    dynamicRegistry.clear()
                    priceTargets = emptyList()
                    mutable.value = mutable.value.copy(busy = false, nearbyPrices = null,
                        nearbyCoverage = NearbyOfferCoverage(area, day, directoryError = true,
                            directoryMessage = "Die Filialverzeichnisse sind derzeit nicht erreichbar. Bitte in zwei Minuten erneut versuchen."))
                    return@launch
                }
                val markets = directory.markets
                // The verified geographic directory can be presented before slower offer/price source checks.
                // No provisional market is granted an offer or catalogue scope by this publication.
                priceTargets = emptyList()
                mutable.value = mutable.value.copy(nearbyCoverage = NearbyOfferCoverage(
                    area, day, markets, directoryReady = true, directoryLimited = directory.limited))
                val recentOfficial = officialCache?.takeIf { it.first == area && it.second == day &&
                    Instant.now() < it.third.first.plusSeconds(600) }?.third
                val cachedOfficial = recentOfficial?.takeIf { cached != null &&
                    it.second.markets.map { market -> market.id }.toSet() == markets.map { market -> market.id }.toSet() &&
                    (!it.second.limited || Instant.now() < it.first.plusSeconds(120)) }?.second
                val seed = DynamicRetailerDirectory.Resolution(markets, emptyList(), directory.limited,
                    recentOfficial?.second?.branches.orEmpty() + directory.branches)
                val official = if (!dynamicEnabled) DynamicRetailerDirectory.Resolution(markets, emptyList(), false)
                    else cachedOfficial ?: (try {
                        withContext(Dispatchers.IO) {
                            DynamicRetailerDirectory.resolve(area, markets, day, Instant.now(), dynamicHttp, seed)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        // Retain independent official catalogue evidence even if further offer resolution fails.
                        DynamicRetailerDirectory.Resolution(markets, emptyList(), true, directory.branches)
                    }).also { officialCache = Triple(area, day, Instant.now() to it) }
                ensureActive()
                if (expected != generation) return@launch
                val claimed = official.sources.flatMap { it.marketIds }.toSet()
                val fixed = NearbyOfferDirectory.sources(official.markets, configuredSources, day, Instant.now())
                    .mapNotNull { source ->
                        val remaining = if (source.chainLevel) source.marketIds else source.marketIds - claimed
                        remaining.takeIf { it.isNotEmpty() }?.let { source.copy(marketIds = it) }
                    }
                val candidates = (official.sources + fixed).distinctBy { it.profile.scope(day) }
                val checkedAt = Instant.now()
                val catalogueDay = AppCalendar.today(checkedAt)
                priceTargets = if (!dynamicEnabled) emptyList() else official.markets.mapNotNull { market ->
                    val profile = configuredSources.singleOrNull { it.interactiveSearch &&
                        it.retailer == market.retailer && it.supportsDay(catalogueDay, checkedAt) &&
                        DynamicRetailerDirectory.matches(market, it.label) }
                    NearbyPriceProfile.create(catalogueDay, checkedAt, market, official.branches[market.id], profile)
                }.groupBy { it.retailer to it.storeId }.values.mapNotNull { it.singleOrNull() }
                dynamicRegistry.replace(candidates, day)
                dynamicRegistry.replacePrices(priceTargets)
                val pricesByMarket = priceTargets.associateBy { it.marketId }
                val listedMarkets = official.markets.map { market ->
                    val catalogueId = pricesByMarket[market.id]?.storeId
                    // A fixed source can establish the same branch ID only with a unique, checked address match.
                    val fixedId = fixed.filter { !it.chainLevel && it.profile.regionId == null &&
                        it.profile.retailer == market.retailer && it.marketIds == setOf(market.id) }
                        .mapNotNull { it.profile.storeId }.distinct().singleOrNull()
                    market.copy(officialId = catalogueId ?: market.officialId ?: fixedId)
                }
                var coverage = NearbyOfferCoverage(area, day, listedMarkets, candidates, directoryReady = true,
                    directoryLimited = directory.limited || official.limited)
                mutable.value = mutable.value.copy(nearbyCoverage = coverage)
                val loaded = mutableListOf<LiveRefreshResult>()
                for (candidate in candidates) {
                    ensureActive()
                    val offerScope = candidate.profile.scope(day)
                    val prior = retained.firstOrNull { it.status == LiveRefreshStatus.LOADED && it.batch?.scope == offerScope &&
                        it.refreshAfter?.let { after -> Instant.now() < after } == true &&
                        it.batch?.let { batch -> runtime.permitsSnapshot(offerScope,batch.sourceId,it.authorization) } == true }
                    val result = prior ?: withContext(Dispatchers.IO) { runtime.refresh(offerScope, automatic = !explicit) }
                    ensureActive()
                    if (expected != generation) return@launch
                    val fresh = result.takeIf { it.status == LiveRefreshStatus.LOADED && !it.fromCache && it.batch != null &&
                        runtime.permitsSnapshot(offerScope, it.batch.sourceId, it.authorization) }
                    if (fresh != null) loaded.add(fresh)
                    coverage = coverage.copy(finishedSources = coverage.finishedSources + 1, checkedAt = Instant.now(),
                        finishedSourceIds = coverage.finishedSourceIds + candidate.profile.id,
                        loadedSourceIds = coverage.loadedSourceIds + if (fresh != null) setOf(candidate.profile.id) else emptySet())
                    publishValidated(mutable.value.copy(nearbyCoverage = coverage, nearbyResults = loaded.toList()))
                }
                if (expected == generation) publishValidated(mutable.value.copy(busy = false,
                    message = when {
                        coverage.loadedSourceIds.size < candidates.size -> "Einige Quellen waren nicht abrufbar oder der Abrufabstand war noch nicht erreicht."
                        else -> null
                    }))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (expected == generation) {
                    val coverage = mutable.value.nearbyCoverage
                    if (coverage?.directoryReady == true) publishValidated(mutable.value.copy(busy = false,
                        nearbyCoverage = coverage.copy(directoryLimited = true,
                            directoryMessage = "Ein Teil der Preisquellen war nicht erreichbar.")))
                    else {
                        dynamicRegistry.clear()
                        priceTargets = emptyList()
                        mutable.value = mutable.value.copy(busy = false,
                            nearbyCoverage = NearbyOfferCoverage(area, day, directoryError = true,
                                directoryMessage = "Marktsuche derzeit nicht verfügbar. Bitte später erneut versuchen."),
                            nearbyResults = emptyList(), nearbyPrices = null)
                    }
                }
            } finally { if (expected == generation) nearbyRefreshing = false }
        }
    }

    /** Explicit search, or automatic continuation of the visible shopping list.
     * Each provider receives only a name and a verified public store ID.
     * Automatic continuation never restarts a completed batch or retries failed
     * scopes endlessly; the existing per-store cooldown applies to both modes. */
    fun searchNearbyPrices(day: LocalDate, terms: List<String>, automatic: Boolean = false) {
        val previous = validated(mutable.value)
        if (previous.busy) return
        val names = terms.asSequence().map(String::trim)
            .filter { it.isNotBlank() && it.length <= 200 && it.none(Char::isISOControl) }
            .distinctBy { it.lowercase(java.util.Locale.ROOT) }
            .take(51).toList()
        if (names.isEmpty()) return
        val requestedTerms = names.take(50)
        val now = Instant.now()
        val markets = nearbyPriceMarkets(day)
        val availableTargets = if (day == AppCalendar.today(now)) {
            markets.mapNotNull { market -> priceTargets.singleOrNull { it.marketId == market.id } }
        } else emptyList()
        if (availableTargets.isEmpty()) {
            if (automatic) return
            mutable.value = previous.copy(nearbyPrices = NearbyPriceSearchState(previous.nearbyArea, day,
                requestedTerms, limited = true, message = when {
                    day != AppCalendar.today(now) -> "Aktuelle Katalogpreise sind nur für heute verfügbar."
                    previous.nearbyArea == null -> "Wähle Standort und Umkreis für die Preissuche."
                    previous.nearbyCoverage?.directoryReady != true -> "Lade zuerst die Märkte im Umkreis."
                    else -> "Kein Markt mit bestätigter Katalogquelle in diesem Umkreis."
                }))
            return
        }
        // Try the closest verified branch of each chain before adding further branches.
        val targets = (availableTargets.distinctBy { it.retailer } + availableTargets).distinct().take(12)
        val limitReason = listOfNotNull(
            "Die ersten 50 Suchbegriffe werden berücksichtigt.".takeIf { names.size > 50 },
            "Bis zu 12 bestätigte Filialen werden berücksichtigt.".takeIf { availableTargets.size > 12 }
        ).joinToString(" ").takeIf(String::isNotEmpty)
        val limited = limitReason != null || previous.nearbyCoverage?.directoryLimited == true
        val requests = targets.flatMap { target -> requestedTerms.map(target::scope) }
        val marketIds = targets.mapTo(mutableSetOf()) { it.marketId }
        val existing = previous.nearbyPrices?.takeIf { it.area == previous.nearbyArea && it.day == day }
        val preserved = existing?.results.orEmpty().filter {
            it.batch?.scope in requests &&
                it.batch?.fetchedAt?.let { fetched -> fetched <= now && fetched >= now.minusSeconds(86_400) } == true
        }
        val retry = existing?.retryAfterByStore.orEmpty().filterValues { it > now }
        fun key(scope: LiveOfferScope): Pair<LiveRetailer, String?> = scope.retailer to scope.storeId
        val pending = requests.filterNot { scope -> preserved.any { it.batch?.scope == scope } }
        // After covering the whole selection, a deliberate action can refresh it from the start.
        val refreshingAll = !automatic && pending.isEmpty() && requests.all { key(it) !in retry }
        val retained = if (refreshingAll) emptyList() else preserved
        val attempted = if (refreshingAll) emptySet() else existing?.attemptedScopes.orEmpty().intersect(requests.toSet())
        val left = if (refreshingAll) requests else if (automatic) pending.filterNot { it in attempted } else pending
        val runnable = left.filter { key(it) !in retry }.sortedBy { it in attempted }
            .groupBy(::key).values.flatMap { it.take(6) }.take(36)
        if (runnable.isEmpty()) {
            if (automatic && existing != null && existing.terms == requestedTerms && existing.marketIds == marketIds &&
                existing.plannedQueries == requests.size) return
            mutable.value = previous.copy(nearbyPrices = NearbyPriceSearchState(previous.nearbyArea, day, requestedTerms,
                plannedQueries = requests.size, completedQueries = attempted.size, loadedQueries = retained.size,
                marketIds = marketIds, limited = limited || retained.size < requests.size, results = retained,
                message = limitReason ?: if (left.isEmpty()) "Diese Preise wurden bereits abgerufen. Der nächste Abruf ist nach dem Quellenabstand möglich."
                    else "Weitere Preise können nach Ablauf des Abrufabstands geladen werden.",
                attemptedScopes = attempted, retryAfterByStore = retry))
            return
        }
        val expected = ++generation
        priceSearching = true
        cancelArticlePrompt()
        val initial = NearbyPriceSearchState(previous.nearbyArea, day, requestedTerms, busy = true,
            plannedQueries = requests.size, completedQueries = attempted.size, loadedQueries = retained.size,
            marketIds = marketIds, limited = limited, results = retained,
            attemptedScopes = attempted, retryAfterByStore = retry)
        val searching = previous.copy(busy = true, nearbyPrices = initial, comparison = null,
            comparedOfferIds = null, needPreviews = emptyList())
        retainDisplayedArticles(searching)
        publishValidated(searching.copy(reviewedOffers = reviewedIds(searching, searching.articleCatalog)))
        work = viewModelScope.launch {
            val collected = retained.toMutableList()
            val counted = attempted.toMutableSet()
            val cooldown = retry.toMutableMap()
            var progress = initial
            try {
                withContext(Dispatchers.IO) {
                    runtime.refreshTargeted(runnable) { scope, result ->
                        withContext(Dispatchers.Main.immediate) {
                            ensureActive()
                            if (generation == expected) {
                                counted.add(scope)
                                val after = result.refreshAfter ?: Instant.now().plusSeconds(600)
                                cooldown[key(scope)] = maxOf(after, cooldown[key(scope)] ?: after)
                                if (result.status == LiveRefreshStatus.LOADED && !result.fromCache && result.batch != null)
                                    collected.add(result)
                                progress = progress.copy(completedQueries = counted.size,
                                    loadedQueries = collected.size, results = collected.toList(),
                                    attemptedScopes = counted.toSet(), retryAfterByStore = cooldown.toMap())
                                publishValidated(mutable.value.copy(nearbyPrices = progress))
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                progress = progress.copy(limited = true, message = "Einige Preisabfragen konnten nicht geprüft werden.")
            } finally {
                if (generation == expected) {
                    priceSearching = false
                    val complete = progress.loadedQueries == progress.plannedQueries
                    val continuation = when {
                        complete -> null
                        automatic && requests.all { it in counted } -> "Preisabrufe abgeschlossen. Nicht verfügbare Preise bleiben offen."
                        requests.any { it !in counted && key(it) !in cooldown } -> "Weitere Preise können direkt geladen werden."
                        else -> "Weitere Preise können nach dem Abrufabstand geladen werden. Nicht verfügbare Preise bleiben offen."
                    }
                    val message = listOfNotNull(limitReason, progress.message ?: continuation).joinToString(" ")
                        .takeIf(String::isNotEmpty)
                    publishValidated(mutable.value.copy(busy = false,
                        nearbyPrices = progress.copy(busy = false, limited = progress.limited || !complete, message = message)))
                }
            }
        }
    }

    /** Discovery and price catalogue capability are deliberately separate. A confirmed
     * geographic market stays visible even when regular prices or a flyer are unavailable. */
    fun nearbyDisplayMarkets(day: LocalDate): List<NearbyMarket> {
        val value = mutable.value
        return value.nearbyCoverage?.takeIf { it.area == value.nearbyArea && it.day == day && it.directoryReady }
            ?.markets.orEmpty().filter { it.retailer in nearbyOfferRetailers }.sortedBy { it.distanceMeters }
    }

    /** Only the catalogue adapter targets receive the product names for a regular price query. */
    fun nearbyPriceMarkets(day: LocalDate): List<NearbyMarket> {
        val value = mutable.value
        val coverage = value.nearbyCoverage?.takeIf { it.area == value.nearbyArea && it.day == day && it.directoryReady }
            ?: return emptyList()
        val today = AppCalendar.today()
        val ids = priceTargets.filter { target -> target.supports(target.scope("Prüfung"), Instant.now()) && target.purchaseOn == today }
            .mapTo(mutableSetOf()) { it.marketId }
        return coverage.markets.filter { it.id in ids }.sortedBy { it.distanceMeters }
    }

    fun cancelNearbyPriceSearch() {
        if (!priceSearching) return
        generation++
        work?.cancel()
        priceSearching = false
        val previous = mutable.value
        val value = previous.copy(busy = false, nearbyPrices = previous.nearbyPrices?.copy(
            busy = false, limited = true, message = "Preisabruf abgebrochen. Bereits geladene Preise bleiben sichtbar."))
        retainDisplayedArticles(value)
        val visibleIds = value.batches.flatMap { it.offers }.map { it.id }.toSet()
        publishValidated(value.copy(reviewedOffers = value.reviewedOffers.intersect(visibleIds)))
    }

    fun selectProvider() {
        cancelNearbyPriceSearch()
        nearbyRefreshing = false
        priceTargets = emptyList()
        dynamicRegistry.clear()
        cancelArticlePrompt()
        articles.retainOnly(setOfNotNull(mutable.value.reference?.takeIf { it.authorization.cachePermitted }?.offer?.id))
        work?.cancel(); val expected = ++generation; val ticket = authTicket; authTicket = null
        mutable.value = mutable.value.copy(scope = null, result = null, discovery = null, message = null,
            automatic = false, comparison = null, authorizationUrl = null, busy = true, authorizedEvidenceRef = null,
            reviewedOffers = emptySet(), needPreviews = emptyList(), comparisonSource = null, comparedOfferIds = null,
            nearbyCoverage = null, nearbyResults = emptyList(), nearbyPrices = null)
        work = viewModelScope.launch {
            try { withContext(Dispatchers.IO) { ticket?.let(privateStore::cancelAttempt); settings.clearSelection() } }
            finally { if (generation == expected) mutable.value = mutable.value.copy(busy = false) }
        }
    }
    fun refresh(scope: LiveOfferScope, automatic: Boolean = false) {
        if (!automatic) cancelNearbyPriceSearch()
        val current = mutable.value
        if (automatic && (current.busy || !current.automatic || current.comparisonSource != null)) return
        if (!automatic && !current.busy && retainDuringRefreshInterval(current, scope, current.result)) return
        articles.retainOnly(setOfNotNull(mutable.value.reference?.takeIf { it.authorization.cachePermitted }?.offer?.id))
        cancelArticlePrompt(); work?.cancel(); val expected = ++generation
        nearbyRefreshing = false
        dynamicRegistry.clear()
        priceTargets = emptyList()
        val canSave = scope.searchTerm == null
        val keepAutomatic = canSave && mutable.value.scope == scope && mutable.value.automatic
        mutable.value = mutable.value.copy(scope = scope, busy = true, result = null, message = null, automatic = keepAutomatic,
            comparison = null, authorizedEvidenceRef = null, reviewedOffers = emptySet(), needPreviews = emptyList(),
            comparisonSource = null, comparedOfferIds = null, nearbyCoverage = null, nearbyResults = emptyList(), nearbyPrices = null)
        work = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (!automatic && canSave) settings.select(scope, keepAutomatic)
                    val result = runtime.refresh(scope, automatic).also {
                        if (canSave && it.status in setOf(LiveRefreshStatus.BLOCKED, LiveRefreshStatus.FAILED)) settings.select(scope, false)
                    }
                    result
                }
                if (generation == expected) publishValidated(mutable.value.copy(busy = false, result = result,
                    authorizedEvidenceRef = result.authorization?.evidenceRef,
                    automatic = keepAutomatic && result.status !in setOf(LiveRefreshStatus.BLOCKED, LiveRefreshStatus.FAILED),
                    message = when {
                        result.fromCache -> "Letzter erlaubter Stand aus dieser Sitzung. Keine erfolgreiche neue Abfrage; Gültigkeit und Preisstand prüfen."
                        result.status == LiveRefreshStatus.LOADED -> "Abfrage abgeschlossen. Keine Buchung erzeugt."
                        result.status == LiveRefreshStatus.THROTTLED -> "Erlaubter Abrufabstand noch nicht erreicht. Nächster möglicher Abruf: ${result.refreshAfter}."
                        else -> "Keine freigegebene aktuelle Angebotsübernahme. Vorhandene Lebensmittelbuchungen bleiben erhalten."
                    }))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == expected) mutable.value = mutable.value.copy(busy = false, message = "Auswahl oder Quelle konnte nicht geprüft werden.") }
        }
    }

    private fun retainDuringRefreshInterval(value: LiveOffersUiState, scope: LiveOfferScope, result: LiveRefreshResult?): Boolean {
        if (result?.status != LiveRefreshStatus.LOADED) return false
        val displayed = result.batch ?: return false
        val nextRefresh = result.refreshAfter ?: return false
        val now = Instant.now()
        if (displayed.scope != scope || displayed.fetchedAt > now || now >= nextRefresh) return false
        // Keep only the response already displayed and independently authorized on this page.
        val expected = generation
        publishValidated(value.copy(message = "Erneuter Abruf ab $nextRefresh."))
        viewModelScope.launch { revalidateArticleReviews(expected) }
        return true
    }

    fun loadComparison(scope: LiveOfferScope) {
        val value = currentForAction() ?: return
        val primary = value.result?.takeIf { it.status == LiveRefreshStatus.LOADED }?.batch ?: return
        if (scope.retailer == primary.scope.retailer || scope.retailer.stationary == null ||
            (scope.storeId == null && scope.regionId == null) || scope.purchaseOn != primary.scope.purchaseOn ||
            primary.offers.none { it.isComparisonCandidate(primary.scope) }) return
        if (scope.searchTerm != null && (runCatching { scope.validate() }.isFailure ||
                sources.profile(scope, Instant.now())?.allowsGoodsComparison != true)) return
        if (retainDuringRefreshInterval(value, scope, value.comparisonSource?.result)) return
        val expected = ++generation
        val next = withoutComparisonSource(value).copy(busy = true, comparisonSource = LiveComparisonSource(scope), message = null)
        mutable.value = next
        work = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { runtime.refresh(scope) }
                val fresh = if (result.status == LiveRefreshStatus.LOADED) result else result.copy(batch = null)
                if (generation == expected) publishValidated(mutable.value.copy(busy = false,
                    comparisonSource = LiveComparisonSource(scope, fresh)))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == expected) mutable.value = mutable.value.copy(busy = false,
                comparisonSource = LiveComparisonSource(scope, LiveRefreshResult(LiveRefreshStatus.FAILED))) }
        }
    }

    private fun withoutComparisonSource(value: LiveOffersUiState): LiveOffersUiState {
        val ids = value.result?.batch?.offers.orEmpty().map { it.id }.toSet()
        val remaining = value.copy(comparisonSource = null, comparison = null, comparedOfferIds = null,
            reviewedOffers = value.reviewedOffers.intersect(ids),
            needPreviews = value.needPreviews.filter { it.alternative == null && it.offerId in ids })
        retainDisplayedArticles(remaining)
        return remaining
    }

    fun closeComparison() {
        val value = mutable.value
        if (value.busy || value.comparisonSource == null) return
        generation++
        publishValidated(withoutComparisonSource(value))
    }

    fun leaveOfferPage() {
        val value = mutable.value
        if (value.scope?.searchTerm == null && value.comparisonSource == null && value.result?.cachePermitted != false &&
            (!value.busy || value.scope == null)) return
        generation++
        work?.cancel()
        val result = value.result?.takeIf { it.cachePermitted }
        mutable.value = withoutComparisonSource(value.copy(result = result, busy = false,
            scope = value.scope?.takeIf { it.searchTerm == null },
            authorizedEvidenceRef = value.authorizedEvidenceRef.takeIf { result != null }, message = null))
    }

    fun compareSources(targetId: String, alternativeId: String) {
        val value = currentForAction() ?: return
        val primary = value.result?.batch ?: return
        val other = value.comparisonSource?.result?.batch ?: return
        val target = primary.offers.singleOrNull { it.id == targetId && it.isComparisonCandidate(primary.scope) } ?: return
        val alternative = other.offers.singleOrNull { it.id == alternativeId && it.isComparisonCandidate(other.scope) } ?: return
        compareReviewed(value, target, primary.scope, alternative, other.scope)
    }

    fun setAutomatic(enabled: Boolean) {
        val value = currentForAction() ?: return
        val scope = value.scope ?: return
        if (scope.searchTerm != null) return
        cancelArticlePrompt(); val expected = ++generation
        mutable.value = mutable.value.copy(busy = true)
        work = viewModelScope.launch {
            try {
                val accepted = withContext(Dispatchers.IO) {
                    val allowed = !enabled || runtime.automaticAllowed(scope)
                    if (allowed) settings.select(scope, enabled)
                    allowed
                }
                if (generation == expected) publishValidated(mutable.value.copy(busy = false,
                    automatic = enabled && accepted, message = when {
                        !accepted -> "Automatik pausiert: Quelle, Geltungsbereich oder Abrufrhythmus nicht nutzbar, oder die letzte Abfrage ist fehlgeschlagen. Zuerst ausdrücklich erfolgreich aktualisieren."
                        enabled -> "Automatische Aktualisierung bei sichtbarer Angebotsseite eingeschaltet. Keine Hintergrundabfragen."
                        else -> "Automatische Aktualisierung ausgeschaltet."
                    }))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == expected) mutable.value = mutable.value.copy(busy = false, automatic = false,
                message = "Aktualisierungseinstellung konnte nicht sicher gespeichert werden.") }
        }
    }
    suspend fun automaticTick(allowNetworkRefresh: Boolean = true) {
        val expected = generation; val value = mutable.value
        if (!value.selectionLoaded || value.busy) return
        // Host-only registry checks, including with HTTP automation disabled.
        // Validate at publication as well as on each explicit compare/reference
        // action, rather than attaching a later grant to an earlier response.
        publishValidated(value)?.join()
        if (expected != generation || mutable.value.busy) return
        revalidateArticleReviews(expected)
        if (expected != generation || mutable.value.busy) return
        val current = mutable.value
        readConnection()
        if (current.result?.refreshAfter?.let { java.time.Instant.now() < it } == true) return
        if (allowNetworkRefresh && current.automatic && current.comparisonSource == null) current.scope?.let { refresh(it, automatic = true) }
    }
    private suspend fun revalidateArticleReviews(expected: Long) {
        val displayed = mutable.value
        if (suppliedComparison != null || (displayed.reviewedOffers.isEmpty() && displayed.needPreviews.isEmpty())) return
        val versions = currentCatalog().getOrNull()
        val current = mutable.value
        if (expected != generation || current.busy) return
        mutable.value = withCurrentArticleReviews(current, versions)
    }
    private fun withCurrentArticleReviews(current: LiveOffersUiState, versions: List<ProductVersionEntity>?): LiveOffersUiState {
        val ids = versions?.let { reviewedIds(current, it) } ?: emptySet()
        return current.copy(reviewedOffers = ids,
            comparison = current.comparison.takeIf { ids == current.reviewedOffers },
            needPreviews = current.needPreviews.filter { it.usesOnly(ids) })
    }
    fun compare(targetId: String, alternativeId: String) {
        val value = currentForAction() ?: return
        val scope = value.scope ?: return
        val batch = value.result?.batch ?: return
        val target = batch.offers.singleOrNull { it.id == targetId } ?: return
        val alternative = batch.offers.singleOrNull { it.id == alternativeId } ?: return
        compareReviewed(value, target, scope, alternative, scope)
    }
    private fun compareReviewed(value: LiveOffersUiState, target: LiveOffer, targetScope: LiveOfferScope,
        alternative: LiveOffer, alternativeScope: LiveOfferScope, usesReference: Boolean = false) {
        if (!target.isComparisonCandidate(targetScope) || !alternative.isComparisonCandidate(alternativeScope)) return
        comparisonUsesReference = usesReference
        val ids = target.id to alternative.id
        val singles = value.needPreviews.filter { it.alternative == null }
        suppliedComparison?.let {
            publishValidated(value.copy(comparedOfferIds = ids, needPreviews = singles,
                comparison = it.compare(target, targetScope, alternative, alternativeScope, java.time.Instant.now())))
            return
        }
        val expected = generation; mutable.value = value.copy(busy = true, comparison = null, comparedOfferIds = ids, needPreviews = singles)
        work = viewModelScope.launch {
            try {
                val versions = currentCatalog().getOrThrow()
                if (generation == expected) publishValidated(withCurrentArticleReviews(mutable.value, versions).copy(busy = false,
                    comparison = articles.compare(target, targetScope, alternative, alternativeScope, versions)))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == expected) mutable.value = withCurrentArticleReviews(mutable.value, null).copy(busy = false,
                comparison = LivePriceComparison(null, "Aktuelle Artikel-/Katalogprüfung nicht möglich.")) }
        }
        referenceWork = work.takeIf { usesReference }
    }
    fun rememberReference(id: String) {
        val value = currentForAction() ?: return
        val scope = value.scope ?: return
        val offer = value.result?.batch?.offers?.singleOrNull { it.id == id } ?: return
        if (!offer.isComparisonCandidate(scope)) return
        if (value.result.cachePermitted != true) {
            mutable.value = value.copy(message = "Die Quelle erlaubt kein Behalten für einen Anbieterwechsel. Vergleich innerhalb der geladenen Liste bleibt möglich.")
            return
        }
        val next = LiveOfferSelection(offer, scope, requireNotNull(value.result.authorization))
        if (value.reference == next) return
        val remaining = withoutReference(value)
        comparisonUsesReference = false
        publishValidated(remaining.copy(reference = next,
            message = "Referenz nur für diese Sitzung gewählt. Bei jedem Vergleich werden Quelle, Gültigkeit und Artikel erneut geprüft."))
    }
    fun forgetReference() { mutable.value = withoutReference(mutable.value) }

    private fun withoutReference(value: LiveOffersUiState): LiveOffersUiState {
        val ref = value.reference ?: return value
        val displayed = listOfNotNull(value.result, value.comparisonSource?.result).any { result ->
            result.authorization == ref.authorization && result.batch?.let { batch ->
                batch.scope == ref.scope && ref.offer in batch.offers
            } == true
        }
        val visibleIds = value.batches.flatMap { it.offers }.mapTo(mutableSetOf()) { it.id }
        if (!displayed && articles.forget(ref.offer, ref.scope, ref.authorization)) visibleIds.remove(ref.offer.id)
        val reviewed = value.reviewedOffers.intersect(visibleIds)
        val dependent = comparisonUsesReference
        val cancelActive = dependent && referenceWork === work && referenceWork?.isActive == true
        if (cancelActive) referenceWork?.cancel()
        referenceWork = null
        comparisonUsesReference = false
        return value.copy(reference = null, busy = value.busy && !cancelActive, reviewedOffers = reviewed,
            comparison = value.comparison.takeUnless { dependent }, comparedOfferIds = value.comparedOfferIds.takeUnless { dependent },
            needPreviews = value.needPreviews.filter { it.usesOnly(reviewed) && (!dependent || it.alternative == null) })
    }
    fun compareWithReference(alternativeId: String) {
        val value = currentForAction() ?: return
        val target = value.reference ?: return
        val scope = value.scope ?: return
        val alternative = value.result?.batch?.offers?.singleOrNull { it.id == alternativeId } ?: return
        compareReviewed(value, target.offer, target.scope, alternative, scope, usesReference = true)
    }
    fun connect(confirmed: Boolean) {
        if (!confirmed || mutable.value.busy) return
        val expected = ++generation
        mutable.value = mutable.value.copy(busy = true, connection = null, discovery = null, authorizationUrl = null, message = null)
        work = viewModelScope.launch {
            try {
                val ticket = withContext(Dispatchers.IO) { privateStore.beginAttempt() }
                authTicket = ticket
                val oauth = KnusprOAuth(http)
                val server = oauth.discover()
                val (pending, authorization) = oauth.begin(app.packageName, server)
                val retained = withContext(Dispatchers.IO) { privateStore.stage(ticket, pending) }
                if (generation == expected && retained) mutable.value = mutable.value.copy(busy = false, connection = null, authorizationUrl = authorization)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: OfferSourceFailure) { if (generation == expected) mutable.value = mutable.value.copy(busy = false,
                message = when (failure.code) {
                    OfferSourceFailureCode.ACCESS_BLOCKED -> "Knuspr blockiert diesen Zugriff. Kein automatischer erneuter Versuch; keine Umgehung. Anmeldung später über den autorisierten Geräteweg prüfen."
                    OfferSourceFailureCode.RATE_LIMITED -> "Knuspr begrenzt die Abfragen. Später erneut versuchen."
                    else -> "Knuspr-Verbindung nicht möglich. Es wurden keine Angebote übernommen."
                }) }
            catch (_: Exception) { if (generation == expected) mutable.value = mutable.value.copy(busy = false,
                message = "Offizieller OAuth-/PKCE-Zugang derzeit nicht vollständig verfügbar. Keine andere Anmeldemethode und keine verdeckte Ersatzquelle verwendet.") }
        }
    }
    fun authorizationOpened() { authTicket = null; mutable.value = mutable.value.copy(authorizationUrl = null) }
    fun readConnection() {
        if (mutable.value.busy) return
        val expected = generation
        viewModelScope.launch {
            val connection = withContext(Dispatchers.IO) { runCatching { privateStore.read().token?.connectionInfo() }.getOrNull() }
            if (generation == expected && !mutable.value.busy) mutable.value = mutable.value.copy(connection = connection)
        }
    }
    fun renewConnection(confirmed: Boolean): Job? {
        if (!confirmed || mutable.value.busy) return null
        val expected = ++generation
        mutable.value = mutable.value.copy(busy = true, discovery = null, message = null)
        work = viewModelScope.launch {
            var claim: PrivateKnusprStore.Renewal? = null
            try {
                val current = withContext(Dispatchers.IO) { privateStore.claimRenewal().also { claim = it } }
                val token = KnusprOAuth(http).renew(current.previous)
                currentCoroutineContext().ensureActive()
                val retained = withContext(Dispatchers.IO) { privateStore.finishRenewal(current, token) { generation == expected } }
                if (generation == expected) mutable.value = mutable.value.copy(
                    connection = token.connectionInfo().takeIf { retained }, message = if (retained)
                        "Anmeldung erneuert. Lesefunktionen und Angebotsfreigaben werden weiterhin getrennt geprüft." else
                        "Verbindung inzwischen geändert. Keine alte Anmeldung wiederhergestellt.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: OfferSourceFailure) {
                if (failure.code == OfferSourceFailureCode.LOGIN_REQUIRED) withContext(Dispatchers.IO) {
                    claim?.let { privateStore.rejectRenewal(it) }
                }
                if (generation == expected) mutable.value = mutable.value.copy(
                    connection = mutable.value.connection.takeUnless { failure.code == OfferSourceFailureCode.LOGIN_REQUIRED },
                    message = when (failure.code) {
                    OfferSourceFailureCode.LOGIN_REQUIRED -> "Anmeldung kann nicht erneuert werden. Erneut ausdrücklich verbinden."
                    OfferSourceFailureCode.ACCESS_BLOCKED -> "Knuspr blockiert die Erneuerung. Kein automatischer Wiederholungsversuch."
                    OfferSourceFailureCode.RATE_LIMITED -> "Knuspr begrenzt die Erneuerung. Später ausdrücklich erneut versuchen."
                    else -> "Anmeldung derzeit nicht erneuerbar. Bisherige lokale Daten bleiben erhalten."
                })
            } catch (_: Exception) {
                if (generation == expected) mutable.value = mutable.value.copy(
                    message = "Anmeldung nicht sicher erneuerbar. Verbindung prüfen oder erneut ausdrücklich anmelden.")
            } finally {
                withContext(NonCancellable) {
                    claim?.let { current -> withContext(Dispatchers.IO) { runCatching { privateStore.abortRenewal(current) } } }
                    withContext(Dispatchers.Main) { if (generation == expected) mutable.value = mutable.value.copy(busy = false) }
                }
            }
        }
        return work
    }
    fun discoverTools() {
        if (mutable.value.busy) return
        val expected = ++generation
        mutable.value = mutable.value.copy(busy = true, discovery = null, message = null)
        work = viewModelScope.launch {
            try {
                val token = withContext(Dispatchers.IO) { requireNotNull(privateStore.read().token) }
                val discovery = KnusprMcp(http, token).discover()
                if (generation == expected) mutable.value = mutable.value.copy(busy = false, connection = token.connectionInfo(), discovery = discovery,
                    message = "Tatsächliche Lesefunktionen geprüft. Preise benötigen zusätzlich freigegebenes Antwortformat, Quelle und Liefergebiet.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == expected) mutable.value = mutable.value.copy(busy = false,
                message = "Lesefunktionen konnten nicht bestätigt werden. Keine Angebotsdaten abgerufen.") }
        }
    }
    fun disconnect() {
        work?.cancel(); val expected = ++generation
        mutable.value = LiveOffersUiState(busy = true, selectionLoaded = true)
        work = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { privateStore.clear(); settings.clearSelection() }
                if (generation == expected) mutable.value = LiveOffersUiState(selectionLoaded = true, nearbyArea = nearbyPreferences.read(),
                    message = "Knuspr-Verbindung getrennt. Keine Lebensmittel- oder Einkaufshistorie gelöscht.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (generation == expected) mutable.value = mutable.value.copy(busy = false,
                message = "Lokale Verbindungseinstellung konnte nicht sicher verworfen werden.") }
        }
    }
    fun cancel() {
        if (priceSearching) { cancelNearbyPriceSearch(); return }
        if (nearbyRefreshing) { stopNearbyRefresh(); return }
        cancelArticlePrompt()
        work?.cancel(); val expected = ++generation; val ticket = authTicket; authTicket = null
        val value = mutable.value
        val remaining = if (value.comparisonSource?.result == null) value.copy(comparisonSource = null) else value
        mutable.value = remaining.copy(busy = true, authorizationUrl = null, message = "Abgebrochen. Keine Buchung erzeugt.")
        work = viewModelScope.launch {
            try { withContext(Dispatchers.IO) { ticket?.let(privateStore::cancelAttempt) } }
            finally { if (generation == expected) mutable.value = mutable.value.copy(busy = false) }
        }
    }
}
