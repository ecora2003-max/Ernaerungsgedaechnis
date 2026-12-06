package de.ernaehrung.demo.ui.c14

import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.offers.LiveOfferApplicability
import de.ernaehrung.demo.data.offers.LiveOfferKind
import de.ernaehrung.demo.data.offers.LiveRetailer
import de.ernaehrung.demo.data.offers.NearbyMarket
import de.ernaehrung.demo.data.offers.NearbyOfferCoverage
import de.ernaehrung.demo.data.offers.nearbyCatalogueRetailers
import de.ernaehrung.demo.data.offers.nearbyOfferRetailers
import de.ernaehrung.demo.ui.C14LiveCard

internal fun c18PriceRetailerEligible(retailer: LiveRetailer): Boolean = retailer in nearbyOfferRetailers

private fun c20SupportsPriceCard(card: C14LiveCard): Boolean = when (card.offer.kind) {
    LiveOfferKind.PROMOTION -> c18PriceRetailerEligible(card.offer.retailer)
    LiveOfferKind.REGULAR -> card.offer.retailer in nearbyCatalogueRetailers
    LiveOfferKind.UNKNOWN -> card.scope.searchTerm != null && card.offer.retailer in nearbyCatalogueRetailers
}

private fun c18HasExactScope(card: C14LiveCard): Boolean = c20SupportsPriceCard(card) &&
    card.offer.retailer != LiveRetailer.NETTO_SCHWARZ &&
    card.offer.retailer == card.scope.retailer &&
    card.offer.applicability == LiveOfferApplicability.STORE_CONFIRMED && card.offer.matchesLocation(card.scope)

internal data class C18PriceMarket(
    val retailer: LiveRetailer,
    val storeId: String,
    val label: String,
    val distanceMeters: Int?
) {
    val key: Pair<LiveRetailer, String> get() = retailer to storeId
}

internal data class C18MarketQuote(val market: C18PriceMarket, val quote: C14Quote)

internal data class C18PriceBasket(
    val markets: List<C18PriceMarket>,
    val quotes: List<C18MarketQuote>,
    val missing: List<C14Row>,
    val subtotal: Long?,
    val total: Long?
) {
    /** Farthest included market as the crow flies. No route has been calculated. */
    val distanceMeters: Int?
        get() = markets.mapNotNull { it.distanceMeters }.takeIf { it.size == markets.size }?.maxOrNull()
}

internal enum class C18PriceSort { TOTAL, DISTANCE, COVERAGE }

/** Use the confirmed retailer branch ID. Names and OSM hints cannot establish a branch. */
internal fun c18PriceMarket(card: C14LiveCard, markets: List<NearbyMarket>): C18PriceMarket? {
    val offer = card.offer
    val scope = card.scope
    val storeId = scope.storeId?.takeIf(String::isNotBlank) ?: return null
    if (!c18HasExactScope(card)) return null

    val nearby = markets.singleOrNull { it.retailer == scope.retailer && it.officialId == storeId } ?: return null
    val distance = nearby.distanceMeters.takeIf { it >= 0 } ?: return null
    val location = nearby.address.takeIf(String::isNotBlank)
        ?: offer.storeEvidence?.address?.takeIf(String::isNotBlank)
        ?: offer.storeEvidence?.marketName?.takeIf { it.isNotBlank() && it != scope.retailer.title }
        ?: "Filiale $storeId"
    return C18PriceMarket(scope.retailer, storeId, "${scope.retailer.title} · $location", distance)
}

/** Display placement in the current directory. Regional and retailer publications keep their
 * original applicability and cannot establish a directly comparable branch price. */
internal fun c20OfferMarkets(
    card: C14LiveCard,
    markets: List<NearbyMarket>,
    coverage: NearbyOfferCoverage?
): List<NearbyMarket> {
    val offer = card.offer
    val scope = card.scope
    if (!c20SupportsPriceCard(card) || offer.retailer != scope.retailer ||
        offer.validFrom?.isAfter(scope.purchaseOn) == true || offer.validUntil?.isBefore(scope.purchaseOn) == true) return emptyList()
    if (offer.kind != LiveOfferKind.PROMOTION && !offer.isComparisonCandidate(scope)) return emptyList()
    if (offer.applicability == LiveOfferApplicability.STORE_CONFIRMED) {
        val exact = c18PriceMarket(card, markets) ?: return emptyList()
        return markets.filter { it.retailer == exact.retailer && it.officialId == exact.storeId }
    }
    if (offer.kind != LiveOfferKind.PROMOTION || scope.searchTerm != null || scope.deliveryAreaId != null ||
        coverage == null || !coverage.directoryReady || coverage.directoryError || coverage.day != scope.purchaseOn) return emptyList()
    val source = coverage.sources.singleOrNull { candidate ->
        candidate.profile.id in coverage.loadedSourceIds && candidate.profile.scope(coverage.day) == scope &&
            candidate.profile.grant(scope).sourceId == offer.sourceId
    } ?: return emptyList()
    val isLinkedPublication = when (offer.applicability) {
        LiveOfferApplicability.REGION_CONFIRMED -> scope.storeId == null && scope.regionId != null && offer.matchesLocation(scope)
        LiveOfferApplicability.CHAIN_REPORTED -> source.chainLevel && offer.storeId == null && offer.regionId == null && offer.deliveryAreaId == null
        LiveOfferApplicability.UNKNOWN -> offer.storeId == null && offer.regionId == null && offer.deliveryAreaId == null
        else -> false
    }
    if (!isLinkedPublication) return emptyList()
    val nearbyIds = coverage.markets.mapTo(hashSetOf()) { it.id }
    return markets.filter {
        it.retailer == scope.retailer && it.id in source.marketIds && it.id in nearbyIds &&
            it.distanceMeters in 0..(coverage.area.radiusKm * 1000)
    }.distinctBy { it.id }
}

/** The article and pack validation in c14Choices supplies the actual price for the exact need. */
internal fun c18MarketQuotes(quotes: List<C14Quote>, markets: List<NearbyMarket>): List<C18MarketQuote> =
    quotes.mapNotNull { quote ->
        val card = quote.liveCard ?: return@mapNotNull null
        val offer = card.offer
        if (card.versionId == null || card.versionId != quote.row.versionId ||
            !offer.isComparisonCandidate(card.scope) || !offer.conditions.isNullOrBlank() ||
            offer.checkoutCents == null || quote.cents !in 0..Money.MAX_CENTS) return@mapNotNull null
        if (card.scope.searchTerm == null) {
            if (offer.kind == LiveOfferKind.UNKNOWN || !offer.applicable(card.scope) ||
                !offer.conditionsConfirmed) return@mapNotNull null
        } else if (offer.priceDetails?.appCents == offer.merchandiseCents) return@mapNotNull null
        // For a targeted quote, c14Pack's signed article review supplies effective dates,
        // exact pack basis and confirmed conditions while preserving the original observation.
        val market = c18PriceMarket(card, markets) ?: return@mapNotNull null
        C18MarketQuote(market, quote)
    }

private val marketOrder = compareBy<C18PriceMarket>({ it.distanceMeters ?: Int.MAX_VALUE },
    { it.retailer.name }, { it.storeId }, { it.label })
private val quoteOrder = compareBy<C18MarketQuote>({ it.quote.cents }, { it.quote.packs.surplus })
    .thenBy { it.market.distanceMeters ?: Int.MAX_VALUE }
    .thenBy { it.market.retailer.name }
    .thenBy { it.market.storeId }
    .thenBy { it.quote.priceId }

private data class C18MarketOptions(val market: C18PriceMarket, val bestByRow: Map<String, C18MarketQuote>)

/** Every option covers the same requested list. Incomplete options never get a total. */
internal fun c18PriceBaskets(
    rows: List<C14Row>,
    quotes: List<C18MarketQuote>,
    planHasUnresolvedRequirements: Boolean,
    maxMarkets: Int = 1,
    sort: C18PriceSort = C18PriceSort.TOTAL
): List<C18PriceBasket> {
    require(maxMarkets in 1..2)
    if (rows.isEmpty()) return emptyList()
    val requested = rows.associateBy { it.key }
    if (requested.size != rows.size) return emptyList()
    val options = quotes.filter { item ->
        val quote = item.quote
        val row = requested[quote.key]
        val card = quote.liveCard
        row != null && !row.openAmountUnknown && row.amount in 1..Amounts.MAX &&
            row.versionId != null && row.versionId == quote.row.versionId && row.unit == quote.row.unit &&
            row.amount == quote.row.amount && quote.key == quote.row.key &&
            quote.cents in 0..Money.MAX_CENTS && quote.packs.count > 0 && quote.packs.amount >= row.amount &&
            card != null && c18HasExactScope(card) && card.scope.retailer == item.market.retailer &&
            card.scope.storeId == item.market.storeId && item.market.storeId.isNotBlank()
    }.groupBy { it.market.key }.values.map { choices ->
        val market = choices.map { it.market }.minWith(marketOrder)
        val bestByRow = choices.groupBy { it.quote.key }.mapValues { (_, offers) ->
            offers.minWith(quoteOrder).copy(market = market)
        }
        C18MarketOptions(market, bestByRow)
    }.sortedWith(compareBy<C18MarketOptions, C18PriceMarket>(marketOrder) { it.market })

    fun basket(first: C18MarketOptions, second: C18MarketOptions? = null): C18PriceBasket? {
        val selected = rows.mapNotNull { row ->
            val a = first.bestByRow[row.key]
            val b = second?.bestByRow?.get(row.key)
            when {
                a == null -> b
                b == null || quoteOrder.compare(a, b) <= 0 -> a
                else -> b
            }
        }
        val usedMarkets = selected.map { it.market }.distinctBy { it.key }.sortedWith(marketOrder)
        val expectedMarkets = if (second == null) 1 else 2
        if (usedMarkets.size != expectedMarkets) return null
        val priced = selected.mapTo(hashSetOf()) { it.quote.key }
        val missing = rows.filter { it.key !in priced }
        var subtotal = 0L
        for (item in selected) {
            // Every price is non-negative. Stop before exceeding the money contract.
            if (item.quote.cents > Money.MAX_CENTS - subtotal) {
                return C18PriceBasket(usedMarkets, selected, missing, subtotal = null, total = null)
            }
            subtotal += item.quote.cents
        }
        val total = subtotal.takeIf { missing.isEmpty() && !planHasUnresolvedRequirements }
        return C18PriceBasket(usedMarkets, selected, missing, subtotal, total)
    }

    val all = buildList<C18PriceBasket> {
        options.forEachIndexed { index, first ->
            basket(first)?.let(::add)
            if (maxMarkets == 2) {
                for (other in index + 1 until options.size) basket(first, options[other])?.let(::add)
            }
        }
    }
    val completeFirst = compareBy<C18PriceBasket> { it.total == null }
    val total = compareBy<C18PriceBasket> { it.total ?: Long.MAX_VALUE }
    val distance = compareBy<C18PriceBasket> { it.distanceMeters ?: Int.MAX_VALUE }
    val coverage = compareByDescending<C18PriceBasket> { it.quotes.size }
    val ranking = when (sort) {
        C18PriceSort.TOTAL -> total.then(coverage)
        C18PriceSort.DISTANCE -> distance.then(coverage).then(total)
        C18PriceSort.COVERAGE -> coverage.then(distance).then(total)
    }
    return all.sortedWith(completeFirst.then(ranking).thenBy { it.markets.size }.then(distance)
        .thenBy { basket -> basket.markets.joinToString("|") { "${it.retailer.name}:${it.storeId}" } })
}
