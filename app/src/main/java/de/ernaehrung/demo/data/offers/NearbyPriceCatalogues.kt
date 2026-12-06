package de.ernaehrung.demo.data.offers

import de.ernaehrung.demo.data.integration.RetailerPolicy
import de.ernaehrung.demo.data.local.AppCalendar
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate

/** Only these catalogue adapters can bind an observed price to a concrete branch.
 * An ordinary ALDI Nord catalogue exists, but its chain-level data cannot rank branches. */
internal val nearbyCatalogueRetailers = setOf(LiveRetailer.REWE, LiveRetailer.ALDI_SUED, LiveRetailer.LIDL)

internal class NearbyPriceProfile private constructor(
    val marketId: String,
    val retailer: LiveRetailer,
    val storeId: String,
    val purchaseOn: LocalDate,
    private val sourceId: String,
    private val storeEvidenceUrl: String,
    private val marketAddress: String,
    private val marketName: String,
    private val fingerprint: String,
    private val checkedAt: Instant
) {
    private val endpointBase: String get() = when (retailer) {
        LiveRetailer.REWE -> "https://www.rewe.de/api/stationary-product-search/products"
        LiveRetailer.ALDI_SUED -> "https://api.aldi-sued.de/v3/product-search"
        LiveRetailer.LIDL -> "https://product-catalog.lidlplus.com/api/app/v1/DE/store/$storeId/search"
        else -> error("Catalogue source not configured")
    }

    fun scope(term: String) = LiveOfferScope(retailer, storeId, null, null, purchaseOn, term)

    fun supports(scope: LiveOfferScope, now: Instant): Boolean =
        scope.searchTerm != null && scope == this.scope(scope.searchTerm) && now >= checkedAt &&
            now < checkedAt.plusSeconds(86_400) && purchaseOn == AppCalendar.today(now) &&
            purchaseOn in reviewedFrom..reviewedUntil

    fun grant(scope: LiveOfferScope) = LiveSourceGrant(sourceId, retailer,
        "PUBLIC_SOURCE $endpointBase · Scope $storeEvidenceUrl", reviewedFrom, reviewedUntil,
        setOf(requireNotNull(URI(endpointBase).host)), cachePermitted = false, minimumRefreshSeconds = 600L,
        verifiedScope = scope, capability = RetailerPolicy.Capability.TARGETED_PRODUCT_PRICE_QUERY,
        hostProfileFingerprint = fingerprint)

    fun source(exactScope: LiveOfferScope, http: OfferHttp, now: () -> Instant): AuthorizedOfferSource {
        val term = URLEncoder.encode(requireNotNull(exactScope.searchTerm), "UTF-8")
        val params = when (retailer) {
            LiveRetailer.REWE -> "query=$term&wwIdent=$storeId"
            LiveRetailer.ALDI_SUED -> "q=$term&servicePoint=$storeId&serviceType=walk-in&limit=12&offset=0&currency=EUR"
            LiveRetailer.LIDL -> "q=$term&date=$purchaseOn"
            else -> error("Catalogue source not configured")
        }
        val url = URI("$endpointBase?$params")
        val stationary = when (retailer) {
            LiveRetailer.REWE -> PublishedOfferHttpSource.Format.REWE_STATIONARY
            LiveRetailer.ALDI_SUED -> PublishedOfferHttpSource.Format.ALDI_SUED_WALK_IN
            else -> null
        }?.let { PublishedOfferHttpSource(url, sourceId, exactScope, it, http, null, null, now) }
        return object : AuthorizedOfferSource {
            override val endpoint = url
            override val maximumOffers = stationary?.maximumOffers ?: 50
            override val capability = RetailerPolicy.Capability.TARGETED_PRODUCT_PRICE_QUERY
            override val batchedTargetedQueries = true

            override suspend fun fetch(scope: LiveOfferScope): LiveOfferBatch {
                require(scope == exactScope && supports(scope, now()))
                val batch = if (stationary != null) {
                    stationary.fetch(scope)
                } else {
                    val response = http.execute(OfferHttpRequest(endpoint, headers = mapOf(
                        "User-Agent" to PUBLIC_OFFER_AGENT, "Accept" to "application/json", "Accept-Language" to "de")))
                    response.requireSuccess()
                    require(response.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase() == "application/json")
                    val fetchedAt = now()
                    LiveOfferBatch(sourceId, scope, fetchedAt,
                        LidlCatalogueDecoder.decode(response.text, sourceId, storeId, fetchedAt, endpoint.toString()))
                }
                val evidence = LiveStoreScopeEvidence(storeId, marketName, marketAddress, null, null, storeEvidenceUrl, checkedAt)
                return batch.copy(offers = batch.offers.map { offer -> offer.copy(storeEvidence = evidence) })
            }
        }
    }

    companion object {
        private val reviewedFrom = LocalDate.of(2026, 12, 5)
        private val reviewedUntil = LocalDate.of(2027, 2, 15)

        fun create(day: LocalDate, now: Instant, market: NearbyMarket,
            branch: DynamicRetailerDirectory.Branch?, fixed: ReviewedOfferSources.Profile?): NearbyPriceProfile? {
            val retailer = market.retailer?.takeIf { it in nearbyCatalogueRetailers } ?: return null
            if (day != AppCalendar.today(now) || day !in reviewedFrom..reviewedUntil) return null
            val verifiedBranch = branch?.takeIf { it.retailer == retailer && DynamicRetailerDirectory.matches(market, it.address) }
            val reviewedFixed = fixed?.takeIf {
                it.interactiveSearch && it.retailer == retailer && it.supportsDay(day, now) &&
                    DynamicRetailerDirectory.matches(market, it.label)
            }
            val storeId = verifiedBranch?.id ?: reviewedFixed?.storeId ?: return null
            val idIsValid = when (retailer) {
                LiveRetailer.REWE -> storeId.matches(Regex("[0-9]{4,10}"))
                LiveRetailer.ALDI_SUED -> storeId.matches(Regex("[A-Z]{1,3}[0-9]{2,6}"))
                LiveRetailer.LIDL -> storeId.matches(Regex("DE[0-9]{3,6}"))
                else -> false
            }
            if (!idIsValid) return null
            val evidenceUrl = verifiedBranch?.page ?: when (retailer) {
                LiveRetailer.REWE -> "https://www.rewe.de/marktsuche/"
                LiveRetailer.ALDI_SUED -> "https://www.aldi-sued.de/de/filialen.html"
                else -> return null
            }
            val address = verifiedBranch?.address ?: market.address
            val sourceId = "dyn-price-${retailer.name.lowercase()}-$storeId"
            val fingerprint = MessageDigest.getInstance("SHA-256")
                .digest("C18:$sourceId:$evidenceUrl:$address".toByteArray())
                .joinToString("") { "%02x".format(it) }
            return NearbyPriceProfile(market.id, retailer, storeId, day, sourceId, evidenceUrl,
                address, market.name, fingerprint, now)
        }
    }
}

/** Lidl catalogue prices have separate fields for goods, deposit and loyalty.
 * Direct store search was verified via HTTP on 05.12.2026 without credentials. */
internal object LidlCatalogueDecoder {
    fun decode(raw: String, sourceId: String, storeId: String, at: Instant, url: String): List<LiveOffer> {
        val matches = OfferJson.read(raw)["results"] as? List<*>
            ?: throw OfferSourceFailure(OfferSourceFailureCode.UNSUPPORTED_SOURCE_SCHEMA)
        require(matches.size <= 50)
        return matches.mapNotNull { item ->
            val row = OfferJson.objectValue(item) ?: return@mapNotNull null
            val id = OfferJson.text(row["id"])?.takeIf { it.length <= 200 } ?: return@mapNotNull null
            val title = OfferJson.text(row["title"]) ?: return@mapNotNull null
            val total = OfferJson.euroCents(row["price"]) ?: return@mapNotNull null
            val separateGoods = OfferJson.euroCents(row["priceWithoutDeposit"])
            val deposit = OfferJson.euroCents(row["deposit"])
            val goods = separateGoods ?: deposit?.let { total - it } ?: return@mapNotNull null
            if (goods !in 0L..total || deposit != null && total != goods + deposit) return@mapNotNull null
            val previous = OfferJson.euroCents(row["oldPrice"])
            val kind = when {
                row["discount"] != null && row["discount"] != false -> LiveOfferKind.PROMOTION
                previous != null -> LiveOfferKind.UNKNOWN
                "discount" in row && "oldPrice" in row -> LiveOfferKind.REGULAR
                else -> LiveOfferKind.UNKNOWN
            }
            val subtitles = (row["subtitlesWithoutDeposit"] as? List<*>)?.mapNotNull(OfferJson::text).orEmpty()
            val unitPrice = subtitles.firstOrNull { it.matches(Regex("1\\s*(kg|l)\\s*=.*", RegexOption.IGNORE_CASE)) }
            val packageLabel = subtitles.lastOrNull { it != unitPrice }
            val loyalty = OfferJson.objectValue(row["lidlPlusOffer"])
            LiveOffer("$sourceId:$id", sourceId, LiveRetailer.LIDL, title, id, null,
                goods, deposit, null, null, null, kind, null, null, null, at,
                storeId, null, null, LiveOfferApplicability.STORE_CONFIRMED, null, false, url,
                packageDescription = packageLabel, priceDetails = LivePriceDetails(
                    regularCents = goods.takeIf { kind == LiveOfferKind.REGULAR && it <= 100_000_000L },
                    appCents = OfferJson.euroCents(loyalty?.get("price"))?.takeIf { it <= 100_000_000L },
                    brand = OfferJson.text(row["brand"]),
                    unitPriceDisplay = unitPrice))
        }.distinctBy { it.id }
    }
}
