package de.ernaehrung.demo.data.offers

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class DynamicRetailerDirectoryTest {
    private val area = NearbyOfferArea.rounded(52.5,13.4,"Berlin",5)
    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val day = LocalDate.parse("2026-12-05")
    private fun market(id: String, retailer: LiveRetailer, street: String, house: String, zip: String, url: String? = null) =
        NearbyMarket(id,retailer.title,retailer,street,house,zip,100,city="Berlin",website=url)

    @Test fun regionIsResolvedOnceForSeveralUnconfiguredPennyBranches() = runBlocking {
        val a = market("a",LiveRetailer.PENNY,"Teststraße","4","12345")
        val b = market("b",LiveRetailer.PENNY,"Teststraße","6","12345")
        val c = market("c",LiveRetailer.PENNY,"Teststraße","46","12345")
        val reply = """[
            {"wwIdent":"100","marketName":"PENNY","streetWithHouseNumber":"Teststr. 4","zipCode":"12345","city":"Berlin","sellingRegion":"REG-1","nextWeekSellingRegion":"REG-2"},
            {"wwIdent":"101","marketName":"PENNY","streetWithHouseNumber":"Teststr. 6","zipCode":"12345","city":"Berlin","sellingRegion":"REG-1","nextWeekSellingRegion":"REG-2"}]"""
        val requests = mutableListOf<String>()
        val fake = OfferHttp { request ->
            requests.add(request.uri.toString())
            OfferHttpReply(200,mapOf("content-type" to "application/json"),reply)
        }
        val result = DynamicRetailerDirectory.resolve(area,listOf(a,b,c),day,now,fake)
        assertEquals(1,requests.size)
        assertEquals(listOf("100","101",null),result.markets.map { it.officialId })
        assertEquals(setOf("a","b"),result.sources.single().marketIds)
        assertEquals("REG-1",result.sources.single().profile.regionId)
        assertNull(result.sources.single().profile.storeId)
        val next = DynamicRetailerDirectory.resolve(area,listOf(a,b,c),day.plusDays(3),now,fake)
        assertEquals("REG-2",next.sources.single().profile.regionId)
    }

    @Test fun onlyExactAllowedBranchPathsAreAccepted() {
        assertNotNull(DynamicRetailerDirectory.branchUrl(LiveRetailer.LIDL,"https://www.lidl.de/s/de-DE/filialen/berlin/test-4/"))
        assertNotNull(DynamicRetailerDirectory.branchUrl(LiveRetailer.NETTO_MD,"https://www.netto-online.de/filialen/berlin/teststr-4/123"))
        assertNotNull(DynamicRetailerDirectory.branchUrl(LiveRetailer.REWE,"https://www.rewe.de/angebote/berlin/1234567/rewe-test-4/"))
        assertNotNull(DynamicRetailerDirectory.branchUrl(LiveRetailer.KAUFLAND,"https://filiale.kaufland.de/service/filiale/berlin-test-1234.html"))
        assertNotNull(DynamicRetailerDirectory.branchUrl(LiveRetailer.ALDI_NORD,"https://www.aldi-nord.de/filialen-und-oeffnungszeiten/berlin/teststr-4/123.html"))
        assertNotNull(DynamicRetailerDirectory.branchUrl(LiveRetailer.EDEKA,"https://www.edeka.de/maerkte/123456/angebote/"))
        assertNull(DynamicRetailerDirectory.branchUrl(LiveRetailer.REWE,"https://www.rewe.de.evil.test/angebote/berlin/1234567/rewe-test-4/"))
        assertNull(DynamicRetailerDirectory.branchUrl(LiveRetailer.EDEKA,"https://www.edeka.de/maerkte/123456/?token=external"))
    }

    @Test fun addressMatchNeedsHouseAndPostalCode() {
        val m=market("a",LiveRetailer.LIDL,"Teststraße","4","12345")
        assertTrue(DynamicRetailerDirectory.matches(m,"Lidl Filiale Teststr. 4, 12345 Berlin"))
        assertFalse(DynamicRetailerDirectory.matches(m,"Teststr. 46, 12345 Berlin"))
        assertFalse(DynamicRetailerDirectory.matches(m,"Teststr. 4, 54321 Berlin"))
        assertFalse(DynamicRetailerDirectory.matches(m.copy(postcode=null),"Teststr. 4, 12345 Berlin"))
    }

    @Test fun directoryCanNeverAssignOneStoreCardToAnotherAddress() {
        val first=market("a",LiveRetailer.EDEKA,"Teststraße","4","12345")
        val second=market("b",LiveRetailer.EDEKA,"Teststraße","6","12345")
        val html="""<main><li><p>Teststr. 4, 12345 Berlin</p><a href="/maerkte/123456/">Marktseite</a></li>
            <li><p>Teststr. 6, 12345 Berlin</p><a href="/maerkte/234567/angebote/">Angebote</a></li></main>"""
        val found = DynamicRetailerDirectory.linkedBranches(LiveRetailer.EDEKA,html,"https://www.edeka.de/maerkte/ballungsgebiete/berlin/",listOf(first,second))
        assertEquals("https://www.edeka.de/maerkte/123456/",found["a"]!!.single().toString())
        assertEquals("https://www.edeka.de/maerkte/234567/",found["b"]!!.single().toString())
    }

    @Test fun refusalDoesNotTriggerMoreRequestsToTheSameHost() = runBlocking {
        var calls=0
        val transport=DynamicRetailerHttp(OfferHttp { calls++; OfferHttpReply(403,emptyMap(),"") })
        val request=OfferHttpRequest(java.net.URI("https://www.rewe.de/marktsuche/berlin/"))
        assertEquals(403,transport.execute(request).status)
        assertTrue(runCatching { transport.execute(request) }.isFailure)
        assertEquals(1,calls)
    }
}
