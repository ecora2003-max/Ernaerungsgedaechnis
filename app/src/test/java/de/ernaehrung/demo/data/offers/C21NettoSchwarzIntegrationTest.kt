package de.ernaehrung.demo.data.offers

import de.ernaehrung.demo.data.integration.RetailerPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class C21NettoSchwarzIntegrationTest {
    private val now = Instant.parse("2026-12-05T13:00:00Z")
    private val day = LocalDate.of(2026, 12, 5)
    private val area = NearbyOfferArea(52.5, 13.2, "Berlin", 1)
    private val retailer = LiveRetailer.NETTO_SCHWARZ
    private val market = NearbyMarket("official-netto-schwarz:6190", retailer.title, retailer,
        "Musterstraße", "5a", "13059", 0, officialId="6190", officialPage=C21NettoSchwarz.DIRECTORY_URL)
    private val branch = DynamicRetailerDirectory.Branch(retailer, "6190",
        C21NettoSchwarz.DIRECTORY_URL, "Musterstraße 5a, 13059 Berlin")

    @Test fun publicationProfileIsBoundToCurrentDateAndNoBranchOrQuery() = runBlocking {
        var requests = 0
        val html = """<section><section><h1>Spar Stars</h1><span>Angebote vom: 30-11-2026 bis 05-12-2026</span></section>
            <section><div aria-label="product-0"><h4>Joghurt</h4><p>150 g</p><div><h3>1.<span>29</span></h3></div></div></section></section>"""
        val http = OfferHttp { request ->
            requests++
            assertEquals(C21NettoSchwarz.OFFERS_URL, request.uri.toString())
            assertEquals("GET", request.method)
            assertFalse(request.headers.keys.any { it.equals("Authorization", true) })
            OfferHttpReply(200, mapOf("content-type" to "text/html"), html)
        }
        val seed = DynamicRetailerDirectory.Resolution(listOf(market), emptyList(), false, mapOf(market.id to branch))
        val resolved = DynamicRetailerDirectory.resolve(area, listOf(market), day, now, http, seed)
        val candidate = resolved.sources.single()
        assertTrue(candidate.chainLevel)
        assertEquals(setOf(market.id), candidate.marketIds)
        assertFalse(candidate.profile.allowsGoodsComparison)
        assertFalse(candidate.profile.interactiveSearch)
        assertNull(DynamicRetailerDirectory.nettoSchwarzProfile(day.plusWeeks(1),now))
        assertEquals(0, requests)
        val registry = DynamicOfferRegistry().apply { replace(resolved.sources, day) }
        val runtime = LiveOfferRuntime(
            LiveOfferSourceResolver { scope -> registry.profile(scope, now)?.source(scope, http) { now } },
            LivePermissionRegistry { scope -> registry.profile(scope, now)?.grant(scope) },
            MemoryOfferRefreshJournal()) { now }
        val scope = candidate.profile.scope(day)
        assertEquals(RetailerPolicy.Capability.PUBLISHED_OFFER_COLLECTION, runtime.policy(scope)?.capability)
        assertNull(runtime.policy(scope.copy(storeId="6190")))
        assertNull(runtime.policy(scope.copy(storeId="6190", searchTerm="Milch")))
        assertFalse(retailer in nearbyCatalogueRetailers)
        assertEquals(0, requests)
        val result = runtime.refresh(scope)
        assertEquals(LiveRefreshStatus.LOADED, result.status)
        val offer = requireNotNull(result.batch).offers.single()
        assertEquals(129L, offer.merchandiseCents)
        assertEquals(LiveOfferKind.PROMOTION, offer.kind)
        assertNull(offer.storeId)
        assertFalse(offer.isComparisonCandidate(scope))
        assertFalse(requireNotNull(result.batch).coverageComplete)
        assertEquals(1, requests)
    }

    @Test fun unknownGenericNettoNeverConfusedWithEitherBrand() {
        val raw = """{"elements":[
            {"type":"node","id":1,"lat":52.5,"lon":13.2,"tags":{"name":"Netto"}},
            {"type":"node","id":2,"lat":52.5,"lon":13.2,"tags":{"name":"Netto Marken-Discount"}},
            {"type":"node","id":3,"lat":52.5,"lon":13.2,"tags":{"brand":"Netto mit dem Scottie"}}]}"""
        val markets = NearbyOfferDirectory.parse(raw, area)
        assertEquals(null, markets.single { it.id=="node/1" }.retailer)
        assertEquals(LiveRetailer.NETTO_MD, markets.single { it.id=="node/2" }.retailer)
        assertEquals(retailer, markets.single { it.id=="node/3" }.retailer)
    }
}
