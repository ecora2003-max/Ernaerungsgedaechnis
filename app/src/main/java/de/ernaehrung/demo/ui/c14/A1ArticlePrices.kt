package de.ernaehrung.demo.ui.c14

import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.BaseUnit
import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.local.ProductVersionEntity
import de.ernaehrung.demo.data.local.ShoppingMath
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.C14LiveCard
import java.util.Locale

/** Search suggestions never establish a product revision or permission to book a purchase. */
internal fun a1NameTokens(value: String): Set<String> =
    Regex("[\\p{L}]+|[0-9]+").findAll(value.lowercase(Locale.ROOT))
        .map { if (it.value == "spagetti") "spaghetti" else it.value }.toSet()

internal fun a1MatchesArticle(
    title: String, version: ProductVersionEntity?, card: C14LiveCard
): Boolean {
    if (card.versionId != null && version != null) return card.versionId == version.id
    if (version?.barcode != null && card.offer.gtin != null)
        return version.barcode == card.offer.gtin
    val requested = a1NameTokens(title)
    if (requested.isEmpty()) return false
    // Keep explicit attributes (Bio, size M, brand, weight) rather than fuzzy matching.
    val offered = a1NameTokens(card.offer.title + " " + card.offer.packageDescription.orEmpty())
    return offered.containsAll(requested) &&
        (card.scope.searchTerm == null || a1NameTokens(card.scope.searchTerm) == requested ||
            card.versionId == version?.id && version != null)
}

/** A display-only estimate is deliberately separate from a reviewed C18MarketQuote. */
internal data class A1MarketPrice(
    val market: NearbyMarket,
    val card: C14LiveCard? = null,
    val cents: Long? = null,
    val wholeNeed: Boolean = false,
    val confirmed: Boolean = false,
    val packCount: Long? = null,
    val appOnly: Boolean = false
) {
    val promotion get() = card?.offer?.kind == LiveOfferKind.PROMOTION
}

private val a1PriceOrder = compareBy<A1MarketPrice> {
    when {
        it.cents == null -> 2
        it.wholeNeed -> 0
        else -> 1
    }
}.thenBy { it.cents ?: Long.MAX_VALUE }
    .thenByDescending { it.confirmed }
    .thenBy { it.market.distanceMeters }
    .thenBy { it.market.retailer?.title.orEmpty() }
    .thenBy { it.market.id }
    .thenBy { it.card?.offer?.id.orEmpty() }

/** Every discovered branch is present, even if it has no matching published price.
 * Rank comparable whole-need prices first; unconvertible pack prices are separate.
 * Regional or unreviewed name matches are never promoted to official basket quotes. */
internal fun a1ArticleMarketPrices(
    row: C14Row?,
    cards: List<C14LiveCard>,
    markets: List<NearbyMarket>,
    marketLinks: Map<C14LiveCard, List<NearbyMarket>>,
    marketQuotes: List<C18MarketQuote>
): List<A1MarketPrice> {
    return markets.filter { it.retailer in nearbyOfferRetailers }
        .distinctBy { it.id }.map { market ->
            val linked = cards.filter { card -> marketLinks[card].orEmpty().any { it.id == market.id } }
            val prices = linked.mapNotNull { card ->
                val offer = card.offer
                val verified = marketQuotes.filter { item ->
                    row != null && item.quote.row == row && item.quote.liveCard == card &&
                        item.market.retailer == market.retailer && item.market.storeId == market.officialId
                }.minByOrNull { it.quote.cents }?.quote
                if (verified != null) return@mapNotNull A1MarketPrice(market, card, verified.cents,
                    wholeNeed = true, confirmed = true, packCount = verified.packs.count)
                val appOnly = offer.merchandiseCents == null
                val pack = (offer.merchandiseCents ?: offer.priceDetails?.appCents)
                    ?.takeIf { it in 0L..Money.MAX_CENTS } ?: return@mapNotNull null
                val compatible = row != null && !row.openAmountUnknown && row.amount in 1..Amounts.MAX &&
                    offer.quantityMilli != null && offer.quantityBasis == OfferQuantityBasis.NET &&
                    ((row.unit == BaseUnit.GRAM && offer.unit == OfferMassUnit.GRAM) ||
                        (row.unit == BaseUnit.MILLILITRE && offer.unit == OfferMassUnit.MILLILITRE))
                // No unknown deposits, quantity basis or app-only prices masquerading as totals.
                val checkout = offer.checkoutCents?.takeIf { it in 0L..Money.MAX_CENTS }
                val estimate = if (compatible && checkout != null && offer.conditions.isNullOrBlank() &&
                    offer.priceDetails?.appCents != offer.merchandiseCents)
                    ShoppingMath.packs(requireNotNull(row).amount, requireNotNull(offer.quantityMilli), checkout)
                else null
                if (estimate?.costCents != null) A1MarketPrice(market, card, estimate.costCents,
                    wholeNeed = true, confirmed = false, packCount = estimate.count)
                else A1MarketPrice(market, card, pack, appOnly = appOnly)
            }
            prices.minWithOrNull(a1PriceOrder) ?: A1MarketPrice(market)
        }.sortedWith(a1PriceOrder)
}

internal fun a1VisibleMarketPrices(prices: List<A1MarketPrice>, expanded: Boolean): List<A1MarketPrice> =
    if (expanded) prices else prices.take(3)
