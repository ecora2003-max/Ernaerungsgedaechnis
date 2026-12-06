package de.ernaehrung.demo.data.offers

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class C19OfficialMarketDiscoveryTest {
    private val area = NearbyOfferArea(52.574321, 13.512345, "Private address text", 1)
    private val rewePage = "https://www.rewe.de/marktseite/berlin-neu-hohenschoenhausen/4040267/rewe-markt-ernst-barlach-str-19/"
    private val offersUrl = "/angebote/berlin-neu-hohenschoenhausen/4040267/rewe-ernst-barlach-str-19/"

    private fun json(body: String) = OfferHttpReply(200, mapOf("content-type" to "application/json"), body)

    @Test fun resolvesEachRetailerIndependentlyAndFiltersByExactGeometry() = runBlocking {
        val calls = mutableListOf<OfferHttpRequest>()
        val fake = OfferHttp { request ->
            calls.add(request)
            when {
                request.uri.path.endsWith("/marketSearch") -> {
                    assertEquals("POST", request.method)
                    val body = requireNotNull(request.body).decodeToString()
                    assertFalse(body.contains(area.label))
                    val sent = JSONObject(body)
                    assertEquals(52.574, sent.getDouble("lat"), 0.0001)
                    assertEquals(13.512, sent.getDouble("lon"), 0.0001)
                    assertTrue(sent.isNull("city"))
                    json("""{"totalHits":1,"markets":[{"wwIdent":"4040267","street":"Ernst-Barlach-Str. 19","zipCode":"13059",
                        "city":"Berlin / Neu-Hohenschönhausen","seoUrl":"$rewePage","offersUrl":"$offersUrl","distance":192}]}""")
                }
                request.uri.toString() == rewePage -> OfferHttpReply(200, mapOf("content-type" to "text/html"),
                    """<link rel="canonical" href="$rewePage"><script type="application/ld+json">
                        {"@type":"GroceryStore","address":{"streetAddress":"Ernst-Barlach-Str. 19","postalCode":"13059",
                         "addressLocality":"Berlin / Neu-Hohenschönhausen"},"geo":{"latitude":"52.57495","longitude":"13.50963"}}
                        </script>""")
                request.uri.host == "stores.lidlplus.com" -> json("""[
                    {"storeKey":"DE7001","address":"Prüfstraße 6a","postalCode":"13059","locality":"Berlin","isLidlPlus":true,
                     "location":{"latitude":52.574,"longitude":13.512}},
                    {"storeKey":"DE7002","address":"Auswärts 90","postalCode":"13059","locality":"Berlin","isLidlPlus":true,
                     "location":{"latitude":52.600,"longitude":13.512}}
                    ]""")
                request.uri.host == "api.aldi-sued.de" -> json("""{"data": [{"id":"BL16","address":{
                    "address1":"Bodanstraße 1","zipCode":"78462","city":"Konstanz","countryIsoCode":"DE",
                    "latitude":"47.65758","longitude":"9.176497"}}]}""")
                request.uri.host == "www.penny.de" -> {
                    assertEquals("/.rest/market", request.uri.path)
                    assertNull(request.uri.rawQuery)
                    json("""[{"wwIdent":"4030438","streetWithHouseNumber":"Rostocker Str. 1","zipCode":"13059","city":"Berlin",
                     "latitude":"52.57487","longitude":"13.50861","sellingRegion":"15A-01-56","nextWeekSellingRegion":"15A-01-57"}]""")
                }
                request.uri.host == "filiale.kaufland.de" -> json("""[
                    {"n":"DE6620","friendlyUrl":"berlin-alt-hohenschoenhaus--6620","lat":"52.575","lng":"13.512",
                     "sn":"Prüfstraße 166, 168, 172","pc":"13059","t":"Berlin","eod":""}
                    ]""")
                request.uri.host == "www.aldi-nord.de" -> {
                    val calls = """[["STORE_UBERALL_LOCATIONS_GET",{"res":{"status":"SUCCESS","response":{"locations":[
                       {"identifier":"DE024041","country":"DE","city":"Berlin","streetAndNumber":"Dorfstraße 22",
                        "zip":"13059","lat":52.575325,"lng":13.519573}]}}}]]"""
                    val next = JSONObject().put("props", JSONObject().put("pageProps", JSONObject().put("apiData", calls)))
                    OfferHttpReply(200, mapOf("content-type" to "text/html"),
                        """<script type="application/json" id="__NEXT_DATA__">$next</script>""")
                }
                request.uri.host == "www.netto-online.de" -> {
                    assertTrue(request.uri.rawQuery.contains("netto=true"))
                    assertFalse(request.uri.rawQuery.contains(area.label))
                    json("""{"store_items":[
                    {"store_id":"7462","store_type_id":"1","store_name":"Netto Marken-Discount","post_code":"13059",
                     "city":"Berlin-Hohenschönhausen","street":"Egon-Erwin-Kisch-Str. 90","coord_latitude":"52.568171",
                     "coord_longitude":"13.511362","is_closed":false}
                    ]}""")
                }
                request.uri.host == "netto.de" -> {
                    assertEquals("/marktsuche/", request.uri.path)
                    assertNull(request.uri.rawQuery)
                    val frame = """7:["$","component","sharedStoreFinder",{"initialStores":[
                        {"brand":"netto","type":"Point","coordinates":[13.512,52.574],"sapSiteId":"6190",
                         "address":{"city":"Berlin","country":"DE","street":"Prüfstraße 91","zip":"13059"}}]}]"""
                    OfferHttpReply(200, mapOf("content-type" to "text/html"),
                        "<script>self.__next_f.push(${JSONArray().put(1).put(frame)})</script>")
                }
                else -> error("Unexpected request")
            }
        }
        val result = C19OfficialMarketDiscovery.discover(area, fake)
        assertEquals(9, calls.size)
        assertEquals(setOf("DE7001", "4040267", "4030438", "DE6620", "DE024041", "7462", "6190"),
            result.markets.mapNotNull { it.officialId }.toSet())
        assertEquals(nearbyOfferRetailers - LiveRetailer.EDEKA, result.successfulRetailers)
        assertFalse(result.limited)
        val rewe = result.markets.single { it.retailer == LiveRetailer.REWE }
        assertEquals("https://www.rewe.de$offersUrl", result.branches.getValue(rewe.id).page)
        assertEquals(52.57495, requireNotNull(rewe.latitude), 0.000001)
        assertTrue(rewe.distanceMeters in 100..400)
        val lidl = result.markets.single { it.retailer == LiveRetailer.LIDL }
        assertEquals("6a", lidl.house)
        assertEquals("https://stores.lidlplus.com/api/v4/DE", result.branches.getValue(lidl.id).page)
        val penny = result.markets.single { it.retailer == LiveRetailer.PENNY }
        val pennyBranch = result.branches.getValue(penny.id)
        assertEquals("15A-01-56", pennyBranch.region)
        assertEquals("15A-01-57", pennyBranch.nextRegion)
        val kaufland = result.markets.single { it.retailer == LiveRetailer.KAUFLAND }
        assertEquals("166, 168, 172", kaufland.house)
        assertEquals("https://filiale.kaufland.de/service/filiale/berlin-alt-hohenschoenhaus--6620.html",
            result.branches.getValue(kaufland.id).page)
        val netto = result.markets.single { it.retailer == LiveRetailer.NETTO_MD }
        assertEquals("https://www.netto-online.de/filialen/berlin-hohenschoenhausen/egon-erwin-kisch-str-90/7462",
            result.branches.getValue(netto.id).page)
    }

    @Test fun failedOrPartialSourceDoesNotSuppressVerifiedOtherStores() = runBlocking {
        val fake = OfferHttp { request ->
            when (request.uri.host) {
                "www.rewe.de" -> OfferHttpReply(502, emptyMap(), "gateway unavailable")
                "stores.lidlplus.com" -> json("""[
                    {"storeKey":"DE7001","address":"Prüfstraße 6a","postalCode":"13059","locality":"Berlin","isLidlPlus":true,
                     "location":{"latitude":52.574,"longitude":13.512}},
                    {"storeKey":"DE7002","isLidlPlus":true,"location":null}
                    ]""")
                "api.aldi-sued.de" -> json("""{"data":[]}""")
                else -> error("Unexpected request")
            }
        }
        val result = C19OfficialMarketDiscovery.discover(area, fake)
        assertEquals("DE7001", result.markets.single().officialId)
        assertTrue(result.limited)
        assertEquals(setOf(LiveRetailer.ALDI_SUED), result.successfulRetailers)
    }

    @Test fun rejectsMismatchedCanonicalIdBeforeFetchingDetail() = runBlocking {
        val fake = OfferHttp { request ->
            when (request.uri.host) {
                "www.rewe.de" -> {
                    assertTrue(request.uri.path.endsWith("/marketSearch"))
                    json("""{"totalHits":1,"markets":[{"wwIdent":"4141111","street":"Ernst-Barlach-Str. 19","zipCode":"13059",
                        "city":"Berlin / Neu-Hohenschönhausen","seoUrl":"$rewePage","offersUrl":"$offersUrl","distance":192}]}""")
                }
                "stores.lidlplus.com" -> OfferHttpReply(403, emptyMap(), "unavailable")
                "api.aldi-sued.de" -> json("""{"data":[]}""")
                else -> error("Unexpected request")
            }
        }
        val result = C19OfficialMarketDiscovery.discover(area, fake)
        assertTrue(result.markets.isEmpty())
        assertTrue(result.limited)
        assertFalse(LiveRetailer.REWE in result.successfulRetailers)
    }
}
