package de.ernaehrung.demo.data.offers

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class C21NettoSchwarzTest {
    private val today = LocalDate.of(2026, 12, 5)
    private val now = Instant.parse("2026-12-05T13:00:00Z")

    @Test fun germanOfficialDirectoryUsesSapIdAndFiltersRadius() {
        val html = directoryPage(store("6190", "13.2,52.5") + "," + store("6290", "13.4,52.5"))
        val result = C21NettoSchwarz.directory(html, NearbyOfferArea(52.5, 13.2, "Berlin", 1))
        val nearby = result.markets.single()
        assertFalse(result.limited)
        assertEquals(LiveRetailer.NETTO_SCHWARZ, nearby.retailer)
        assertEquals("6190", nearby.officialId)
        assertEquals("Musterstraße", nearby.street)
        assertEquals("5a", nearby.house)
        assertEquals(0, nearby.distanceMeters)
        assertEquals("Musterstraße 5a, 13059 Berlin", result.branches.getValue(nearby.id).address)
    }

    @Test fun directoryRejectsUnresolvedIdentitiesAndCoordinates() {
        val html = directoryPage(store("6190", "13.2,52.5") + "," + store("6190", "13.2,52.5") + "," +
            store("6200", "52.5,13.2") + "," + store("6300", "13.2,52.5", "DK"))
        val centre = NearbyOfferArea(52.5, 13.2, "Berlin", 1)
        val result = C21NettoSchwarz.directory(html, centre)
        assertTrue(result.limited)
        assertTrue(result.markets.isEmpty())
        assertTrue(C21NettoSchwarz.directory("<html></html>", centre).limited)
    }

    @Test fun differentiatesAppPriceAndUnknownRegionalApplicability() {
        val html = campaign("Netto Plus App", "Gilt nur 05-12-2026", "Äpfel", "15.<span>-</span>",
            "<span>APP-PREIS</span>") +
            campaign("Regionale Produkte", "Angebote vom: 30-11-2026 bis 05-12-2026", "Joghurt", "1.<span>29</span>",
                "<span>statt 1.59</span>")
        val offers = C21NettoSchwarz.offers(html, "source", now, today)
        assertEquals(2, offers.size)
        val app = offers.first()
        assertNull(app.merchandiseCents)
        assertEquals(1500L, app.priceDetails?.appCents)
        assertEquals(today, app.validFrom)
        assertEquals(today, app.validUntil)
        assertEquals(LiveOfferApplicability.CHAIN_REPORTED, app.applicability)
        val regional = offers.last()
        assertEquals(129L, regional.merchandiseCents)
        assertEquals("statt 1.59", regional.priceDetails?.previousDisplay)
        assertNull(regional.priceDetails?.regularCents)
        assertEquals(LiveOfferApplicability.UNKNOWN, regional.applicability)
        offers.forEach {
            assertEquals(LiveOfferKind.PROMOTION, it.kind)
            assertFalse(it.conditionsConfirmed)
            assertNull(it.storeId)
            assertNull(it.gtin)
        }
        assertTrue(C21NettoSchwarz.offers(html, "source", now, today.plusDays(1)).isEmpty())
    }

    @Test fun rejectsStartingPriceAsAnExactPackPrice() {
        val range = "Angebote vom: 30-11-2026 bis 05-12-2026"
        val html = campaign("Spar Stars", range, "Äpfel", "ab 1.<span>49</span>")
        assertTrue(C21NettoSchwarz.offers(html, "source", now, today).isEmpty())
    }

    private fun directoryPage(records: String): String {
        val flight = """7:["$","component","sharedStoreFinder",{"initialStores":[$records]}]"""
        return "<script>self.__next_f.push(${JSONArray().put(1).put(flight)})</script>"
    }

    private fun store(id: String, coordinates: String, country: String = "DE"): String =
        """{"brand":"netto","type":"Point","coordinates":[$coordinates],"sapSiteId":"$id","address":{"city":"Berlin","country":"$country","street":"Musterstraße 5a","zip":"13059"}}"""

    private fun campaign(title: String, dates: String, product: String, price: String, detail: String = ""): String =
        """<section><section><h1>$title</h1><span>$dates</span></section><section>
            <div aria-label="product-0"><div><h4>$product</h4><p>150 g</p></div><div><h3>$price</h3>$detail</div></div>
        </section></section>"""
}
