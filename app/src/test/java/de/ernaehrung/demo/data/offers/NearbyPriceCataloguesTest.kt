package de.ernaehrung.demo.data.offers

import de.ernaehrung.demo.data.integration.RetailerPolicy
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NearbyPriceCataloguesTest {
    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val day = LocalDate.of(2026, 12, 5)
    private val market = NearbyMarket("m1", "Lidl Filiale", LiveRetailer.LIDL, "Teststraße", "4", "12345", 120)
    private val page = "https://www.lidl.de/s/de-DE/filialen/teststadt/teststrasse-4/"
    private val branch = DynamicRetailerDirectory.Branch(LiveRetailer.LIDL, "DE7434", page, "Teststr. 4, 12345 Teststadt")

    @Test fun lookupUsesVerifiedBranchAndOnlySendsExplicitTerm() = runBlocking {
        val profile = requireNotNull(NearbyPriceProfile.create(day, now, market, branch, null))
        assertNull(NearbyPriceProfile.create(day, now, market.copy(house = "44"), branch, null))
        assertNull(NearbyPriceProfile.create(day.plusDays(1), now, market, branch, null))
        assertNull(NearbyPriceProfile.create(day, now, market.copy(retailer = LiveRetailer.EDEKA), branch, null))
        val scope = profile.scope("Milch & Kakao")
        assertTrue(profile.supports(scope, now))
        assertFalse(profile.supports(scope.copy(storeId = "DE7602"), now))
        assertFalse(profile.supports(scope.copy(searchTerm = null), now))
        val transport = OfferHttp { request ->
            assertEquals("product-catalog.lidlplus.com", request.uri.host)
            assertEquals("/api/app/v1/DE/store/DE7434/search", request.uri.path)
            assertEquals("q=Milch+%26+Kakao&date=2026-12-05", request.uri.rawQuery)
            assertNull(request.body)
            assertEquals("de", request.headers["Accept-Language"])
            assertFalse(request.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
            OfferHttpReply(200, mapOf("content-type" to "application/json"), """{"results":[]}""")
        }
        val source = profile.source(scope, transport) { now }
        assertEquals(RetailerPolicy.Capability.TARGETED_PRODUCT_PRICE_QUERY, source.capability)
        assertTrue(profile.grant(scope).permits(scope, source.endpoint, now))
        assertEquals(scope, source.fetch(scope).scope)
    }

    @Test fun lidlSeparatesPriceDepositAndCouponWithoutInventingDates() {
        val json = """{"results":[
            {"id":"water","title":"Mineralwasser","price":3.60,"priceWithoutDeposit":1.35,
              "deposit":2.25,"oldPrice":null,"discount":null,
              "subtitles":["1l = 0.80","9x0.5l"],"subtitlesWithoutDeposit":["1l = 0.30","9x0.5l"],
              "lidlPlusOffer":{"price":1.20}},
            {"id":"bad","title":"Inkonsistentes Pfand","price":3.60,"priceWithoutDeposit":1.35,"deposit":2.20},
            {"id":"unpriced","title":"Kein Preis","price":null}
        ]}"""
        val result = LidlCatalogueDecoder.decode(json, "lidl-check", "DE7434", now, "https://product-catalog.lidlplus.com/test").single()
        assertEquals(135L, result.merchandiseCents)
        assertEquals(225L, result.depositCents)
        assertEquals(360L, result.checkoutCents)
        assertEquals(120L, result.priceDetails?.appCents)
        assertEquals("1l = 0.30", result.priceDetails?.unitPriceDisplay)
        assertEquals("9x0.5l", result.packageDescription)
        assertEquals(LiveOfferKind.REGULAR, result.kind)
        assertNull(result.validUntil)
        assertFalse(result.conditionsConfirmed)
    }

    @Test fun targetedBatchKeepsSourceCooldownAndStopsAfterFailure() = runBlocking {
        val id = "checked-source"
        val targetCapability = RetailerPolicy.Capability.TARGETED_PRODUCT_PRICE_QUERY
        val fixtureEndpoint = URI("https://www.rewe.de/public-price-test")
        var requests = 0
        val runtime = LiveOfferRuntime(
            LiveOfferSourceResolver { scope ->
                object : AuthorizedOfferSource {
                    override val endpoint = fixtureEndpoint
                    override val capability = targetCapability
                    override val batchedTargetedQueries = true
                    override suspend fun fetch(scope: LiveOfferScope): LiveOfferBatch {
                        requests++
                        if (scope.searchTerm == "Brot") throw OfferSourceFailure(OfferSourceFailureCode.ACCESS_BLOCKED)
                        return LiveOfferBatch(id, scope, now, emptyList())
                    }
                }
            },
            LivePermissionRegistry { scope ->
                LiveSourceGrant(id, scope.retailer, "test-only", day, day,
                    setOf("www.rewe.de"), false, 600, scope, targetCapability)
            }, now = { now }
        )
        fun scope(term: String) = LiveOfferScope(LiveRetailer.REWE, "1234", null, null, day, term)
        val results = mutableListOf<LiveRefreshStatus>()
        runtime.refreshTargeted(listOf(scope("Milch"), scope("Brot"), scope("Obst"))) { _, result ->
            results.add(result.status)
        }
        assertEquals(listOf(LiveRefreshStatus.LOADED, LiveRefreshStatus.FAILED, LiveRefreshStatus.THROTTLED), results)
        assertEquals(2, requests)
        assertEquals(LiveRefreshStatus.THROTTLED, runtime.refresh(scope("Kartoffeln")).status)
        assertEquals(2, requests)
    }
}
