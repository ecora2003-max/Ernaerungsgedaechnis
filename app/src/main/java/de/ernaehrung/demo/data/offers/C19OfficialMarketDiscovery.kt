package de.ernaehrung.demo.data.offers

import java.net.URI
import java.util.Locale
import kotlin.math.absoluteValue
import kotlin.math.cos
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

/** Public first-party branch directories. Location is rounded before any request.
 * Returned IDs are accepted only from the retailer companion directory itself. */
internal object C19OfficialMarketDiscovery {
    data class Result(
        val markets: List<NearbyMarket>,
        val branches: Map<String, DynamicRetailerDirectory.Branch>,
        val limited: Boolean,
        val successfulRetailers: Set<LiveRetailer>
    )

    private data class Store(val market: NearbyMarket, val branch: DynamicRetailerDirectory.Branch)
    private data class Scan(val stores: List<Store>, val limited: Boolean = false)
    private data class Address(val street: String, val house: String, val postcode: String, val city: String) {
        val full: String get() = "$street $house, $postcode $city"
    }

    private const val REWE_HOST = "https://www.rewe.de"
    private const val REWE_SEARCH = "$REWE_HOST/stationary-market-search-frontend/api/marketSearch"
    private const val LIDL_DIRECTORY = "https://stores.lidlplus.com/api/v4/DE"
    private const val NETTO_DIRECTORY = "https://www.netto-online.de/INTERSHOP/web/WFS/Plus-NettoDE-Site/de_DE/-/EUR/ViewMMPStoreFinder-GetStoreItems"
    private const val KAUFLAND_DIRECTORY = "https://filiale.kaufland.de/.klstorefinder.json"
    private const val PENNY_DIRECTORY = "https://www.penny.de/.rest/market"
    private const val ALDI_NORD_DIRECTORY = "https://www.aldi-nord.de/filialen-und-oeffnungszeiten.html"
    private const val ALDI_DIRECTORY = "https://api.aldi-sued.de/v2/service-points"
    private const val REWE_LIMIT = 10
    private const val ALDI_LIMIT = 80
    private val germanyPostcode = Regex("[0-9]{5}")
    private val streetAndNumber = Regex("^(.{1,160}?)\\s+([0-9]{1,6}\\s?[A-Za-z]?(?:\\s*[-–/,]\\s*[0-9]{1,6}\\s?[A-Za-z]?){0,4})$")
    private val lidlId = Regex("DE[0-9]{3,6}")
    private val aldiNordId = Regex("DE[0-9]{6}")
    private val aldiId = Regex("[A-Z]{1,3}[0-9]{2,6}")
    private val reweId = Regex("[0-9]{4,10}")
    private val kauflandId = Regex("DE[0-9]{3,5}")
    private val nettoId = Regex("[0-9]{1,10}")
    private val pennyId = Regex("[0-9]{1,16}")
    private val pennyRegion = Regex("[A-Za-z0-9-]{1,100}")

    suspend fun discover(area: NearbyOfferArea, http: OfferHttp): Result {
        val networkArea = NearbyOfferArea.rounded(area.latitude, area.longitude, "Umkreis", area.radiusKm)
        val successful = mutableSetOf<LiveRetailer>()
        val stores = mutableListOf<Store>()
        var limited = false

        suspend fun collect(retailer: LiveRetailer, load: suspend () -> Scan) {
            try {
                val scan = load()
                if (!scan.limited) successful.add(retailer)
                stores.addAll(scan.stores)
                limited = limited || scan.limited
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Ignore only this source. DynamicRetailerHttp retains the session pause after a refusal.
                limited = true
            }
        }

        collect(LiveRetailer.REWE) { rewe(area, networkArea, http) }
        collect(LiveRetailer.LIDL) { lidl(area, http) }
        collect(LiveRetailer.ALDI_SUED) { aldiSued(area, networkArea, http) }
        collect(LiveRetailer.PENNY) { penny(area, http) }
        collect(LiveRetailer.KAUFLAND) { kaufland(area, http) }
        collect(LiveRetailer.ALDI_NORD) { aldiNord(area, http) }
        collect(LiveRetailer.NETTO_MD) { netto(area, networkArea, http) }
        collect(LiveRetailer.NETTO_SCHWARZ) {
            val result = C21NettoSchwarz.directory(http.readHtml(URI("https://netto.de/marktsuche/"), 2_097_152), area)
            Scan(result.markets.mapNotNull { market -> result.branches[market.id]?.let { Store(market, it) } }, result.limited)
        }
        val grouped = stores.groupBy { it.market.id }
        val unambiguous = grouped.values.mapNotNull { it.singleOrNull() }
            .sortedBy { it.market.distanceMeters }
        val ambiguousRetailers = grouped.values.filter { it.size > 1 }.mapTo(mutableSetOf()) { it.first().branch.retailer }
        return Result(unambiguous.map { it.market }, unambiguous.associate { it.market.id to it.branch },
            limited || ambiguousRetailers.isNotEmpty(), successful - ambiguousRetailers)
    }

    private suspend fun OfferHttp.readJson(url: String, maximumBytes: Int, body: ByteArray? = null): String {
        val headers = mutableMapOf("User-Agent" to PUBLIC_OFFER_AGENT, "Accept" to "application/json")
        if (body != null) headers["Content-Type"] = "application/json"
        val response = execute(OfferHttpRequest(URI(url), method = if (body == null) "GET" else "POST",
            body = body, headers = headers, maximumResponseBytes = maximumBytes))
        response.requireSuccess()
        require(response.headers["content-type"]?.substringBefore(';')?.trim()?.equals("application/json", true) == true)
        return response.text
    }

    private suspend fun OfferHttp.readHtml(url: URI, maximumBytes: Int = 2_097_152): String {
        val response = execute(OfferHttpRequest(url,
            headers = mapOf("User-Agent" to PUBLIC_OFFER_AGENT, "Accept" to "text/html"),
            maximumResponseBytes = maximumBytes))
        response.requireSuccess()
        require(response.headers["content-type"]?.substringBefore(';')?.trim()?.equals("text/html", true) == true)
        return response.text
    }

    private fun JSONObject.text(key: String): String? =
        (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 && it.none(Char::isISOControl) }

    private fun address(line: String?, postcode: String?, city: String?): Address? {
        val parts = streetAndNumber.matchEntire(line ?: return null)?.groupValues ?: return null
        if (postcode == null || !germanyPostcode.matches(postcode) || city.isNullOrBlank()) return null
        return Address(parts[1], parts[2], postcode, city)
    }

    private fun matchesAddress(first: Address, second: Address): Boolean =
        first.postcode == second.postcode &&
            NearbyOfferDirectory.normalize(first.street) == NearbyOfferDirectory.normalize(second.street) &&
            NearbyOfferDirectory.normalize(first.house) == NearbyOfferDirectory.normalize(second.house) &&
            NearbyOfferDirectory.normalize(first.city) == NearbyOfferDirectory.normalize(second.city)

    private fun validCoordinates(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    private fun create(area: NearbyOfferArea, retailer: LiveRetailer, id: String, address: Address,
        lat: Double, lon: Double, page: String, region: String? = null, nextRegion: String? = null): Store? {
        if (!validCoordinates(lat, lon)) return null
        val distance = NearbyOfferDirectory.distanceMeters(area.latitude, area.longitude, lat, lon)
        if (distance > area.radiusKm * 1000) return null
        val market = NearbyMarket("official:${retailer.name}:$id", retailer.title, retailer,
            address.street, address.house, address.postcode, distance,
            city = address.city, latitude = lat, longitude = lon, officialId = id, officialPage = page)
        return Store(market, DynamicRetailerDirectory.Branch(retailer, id, page, address.full, region, nextRegion))
    }

    private fun rewePage(value: String?, id: String, kind: String): URI? {
        if (value == null || !reweId.matches(id)) return null
        val uri = runCatching { URI(REWE_HOST).resolve(value) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host != "www.rewe.de" || uri.port != -1 ||
            uri.rawQuery != null || uri.fragment != null || uri.rawUserInfo != null) return null
        return uri.takeIf { it.rawPath.matches(Regex("/$kind/[a-z0-9-]+/$id/[a-z0-9-]+/")) }
    }

    private suspend fun rewe(area: NearbyOfferArea, networkArea: NearbyOfferArea, http: OfferHttp): Scan {
        // This is the unauthenticated POST used by REWE's public market search.
        // No address text, GPS fix, product query, customer ID, or optional headers.
        val payload = JSONObject().put("searchTerm", "").put("page", 0).put("pageSize", REWE_LIMIT)
            .put("onlyPickup", false).put("lat", networkArea.latitude).put("lon", networkArea.longitude)
            .put("city", JSONObject.NULL).put("state", JSONObject.NULL).toString().toByteArray(Charsets.UTF_8)
        val response = JSONObject(http.readJson(REWE_SEARCH, 262_144, payload))
        val results = response.getJSONArray("markets")
        require(results.length() <= REWE_LIMIT)
        val total = response.optInt("totalHits", -1)
        require(total >= results.length())
        val stores = mutableListOf<Store>()
        var limited = total > results.length()
        for (index in 0 until results.length()) {
            val row = results.optJSONObject(index)
            val distance = row?.optDouble("distance") ?: Double.NaN
            if (row == null || !distance.isFinite() || distance < 0) {
                limited = true
                continue
            }
            // The canonical detail's coordinates, not this server-supplied distance, decide inclusion.
            if (distance > networkArea.radiusKm * 1000 + 200) continue
            val id = row.text("wwIdent")?.takeIf(reweId::matches)
            if (id == null) {
                limited = true
                continue
            }
            val seo = rewePage(row.text("seoUrl"), id, "marktseite")
            val offers = rewePage(row.text("offersUrl"), id, "angebote")
            val expected = address(row.text("street"), row.text("zipCode"), row.text("city"))
            if (seo == null || expected == null) {
                limited = true
                continue
            }
            try {
                val document = Jsoup.parse(http.readHtml(seo), seo.toString())
                require(document.select("link[rel=canonical]").singleOrNull()?.attr("href") == seo.toString())
                val details = document.select("script[type=application/ld+json]").mapNotNull { script ->
                    runCatching { JSONObject(script.data()).takeIf { it.optString("@type") in setOf("GroceryStore", "Supermarket") } }
                        .getOrNull()
                }.single()
                val rawAddress = details.getJSONObject("address")
                val actual = requireNotNull(address(rawAddress.text("streetAddress"),
                    rawAddress.text("postalCode"), rawAddress.text("addressLocality")))
                require(matchesAddress(actual, expected))
                val geo = details.getJSONObject("geo")
                val lat = geo.optDouble("latitude")
                val lon = geo.optDouble("longitude")
                require(validCoordinates(lat, lon))
                // The live directory publishes both the canonical store page and its weekly leaflets.
                create(area, LiveRetailer.REWE, id, actual, lat, lon, (offers ?: seo).toString())?.let(stores::add)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: OfferSourceFailure) {
                limited = true
                if (failure.code in setOf(OfferSourceFailureCode.LOGIN_REQUIRED, OfferSourceFailureCode.ACCESS_BLOCKED,
                        OfferSourceFailureCode.RATE_LIMITED)) break
            } catch (_: Exception) {
                limited = true
            }
        }
        return Scan(stores, limited)
    }

    private suspend fun lidl(area: NearbyOfferArea, http: OfferHttp): Scan {
        // Official Lidl Plus national directory; one bounded read, no sending coordinates.
        val data = JSONArray(http.readJson(LIDL_DIRECTORY, 2_500_000))
        require(data.length() in 1..5_000)
        val stores = mutableListOf<Store>()
        var limited = false
        for (index in 0 until data.length()) {
            val row = data.optJSONObject(index)
            if (row == null) {
                limited = true
                continue
            }
            if (row.opt("isLidlPlus") != true) continue
            val geo = row.optJSONObject("location")
            val lat = geo?.optDouble("latitude") ?: Double.NaN
            val lon = geo?.optDouble("longitude") ?: Double.NaN
            if (!validCoordinates(lat, lon)) {
                limited = true
                continue
            }
            if (NearbyOfferDirectory.distanceMeters(area.latitude, area.longitude, lat, lon) > area.radiusKm * 1000) continue
            val id = row.text("storeKey")?.takeIf(lidlId::matches)
            val address = address(row.text("address"), row.text("postalCode"), row.text("locality"))
            if (id == null || address == null) {
                limited = true
                continue
            }
            create(area, LiveRetailer.LIDL, id, address, lat, lon, LIDL_DIRECTORY)?.let(stores::add)
        }
        return Scan(stores, limited)
    }

    private suspend fun penny(area: NearbyOfferArea, http: OfferHttp): Scan {
        // Published branch list with both the current and upcoming selling region.
        val data = JSONArray(http.readJson(PENNY_DIRECTORY, 6_291_456))
        require(data.length() in 1..6_000)
        val stores = mutableListOf<Store>()
        var limited = false
        for (index in 0 until data.length()) {
            val row = data.optJSONObject(index)
            val lat = row?.optDouble("latitude") ?: Double.NaN
            val lon = row?.optDouble("longitude") ?: Double.NaN
            if (row == null || !validCoordinates(lat, lon)) {
                limited = true
                continue
            }
            if (NearbyOfferDirectory.distanceMeters(area.latitude, area.longitude, lat, lon) > area.radiusKm * 1000) continue
            val id = row.text("wwIdent")?.takeIf(pennyId::matches)
            val address = address(row.text("streetWithHouseNumber"), row.text("zipCode"), row.text("city"))
            if (id == null || address == null) {
                limited = true
                continue
            }
            val region = row.text("sellingRegion")?.takeIf(pennyRegion::matches)
            val nextRegion = row.text("nextWeekSellingRegion")?.takeIf(pennyRegion::matches)
            create(area, LiveRetailer.PENNY, id, address, lat, lon, PENNY_DIRECTORY, region, nextRegion)?.let(stores::add)
        }
        return Scan(stores, limited)
    }

    private suspend fun kaufland(area: NearbyOfferArea, http: OfferHttp): Scan {
        val data = JSONArray(http.readJson(KAUFLAND_DIRECTORY, 1_048_576))
        require(data.length() in 1..1_500)
        val stores = mutableListOf<Store>()
        var limited = false
        for (index in 0 until data.length()) {
            val row = data.optJSONObject(index)
            val lat = row?.optDouble("lat") ?: Double.NaN
            val lon = row?.optDouble("lng") ?: Double.NaN
            if (row == null || !validCoordinates(lat, lon)) {
                limited = true
                continue
            }
            if (NearbyOfferDirectory.distanceMeters(area.latitude, area.longitude, lat, lon) > area.radiusKm * 1000) continue
            val id = row.text("n")?.takeIf(kauflandId::matches)
            val slug = row.text("friendlyUrl")?.takeIf { id != null &&
                it.matches(Regex("[a-z0-9-]+-${id.removePrefix("DE")}")) }
            val address = address(row.text("sn"), row.text("pc"), row.text("t"))
            if (id == null || slug == null || address == null || row.text("eod") != null) {
                limited = true
                continue
            }
            val page = "https://filiale.kaufland.de/service/filiale/$slug.html"
            create(area, LiveRetailer.KAUFLAND, id, address, lat, lon, page)?.let(stores::add)
        }
        return Scan(stores, limited)
    }

    private suspend fun aldiNord(area: NearbyOfferArea, http: OfferHttp): Scan {
        val html = http.readHtml(URI(ALDI_NORD_DIRECTORY), 3_145_728)
        val script = Jsoup.parse(html).select("script#__NEXT_DATA__").single().data()
        val page = JSONObject(script).getJSONObject("props").getJSONObject("pageProps")
        val calls = JSONArray(page.getString("apiData"))
        require(calls.length() <= 64)
        val result = (0 until calls.length()).mapNotNull { index ->
            calls.optJSONArray(index)?.takeIf { it.optString(0) == "STORE_UBERALL_LOCATIONS_GET" }
        }.single().getJSONObject(1).getJSONObject("res")
        require(result.optString("status") == "SUCCESS")
        val data = result.getJSONObject("response").getJSONArray("locations")
        require(data.length() in 1..5_000)
        val stores = mutableListOf<Store>()
        var limited = false
        for (index in 0 until data.length()) {
            val row = data.optJSONObject(index)
            val lat = row?.optDouble("lat") ?: Double.NaN
            val lon = row?.optDouble("lng") ?: Double.NaN
            if (row == null || !validCoordinates(lat, lon)) {
                limited = true
                continue
            }
            if (NearbyOfferDirectory.distanceMeters(area.latitude, area.longitude, lat, lon) > area.radiusKm * 1000) continue
            val id = row.text("identifier")?.takeIf(aldiNordId::matches)
            val address = address(row.text("streetAndNumber"), row.text("zip"), row.text("city"))
            if (id == null || address == null || row.text("country") != "DE") {
                limited = true
                continue
            }
            create(area, LiveRetailer.ALDI_NORD, id, address, lat, lon, ALDI_NORD_DIRECTORY)?.let(stores::add)
        }
        return Scan(stores, limited)
    }

    private suspend fun netto(area: NearbyOfferArea, networkArea: NearbyOfferArea, http: OfferHttp): Scan {
        // The official store locator accepts a bounded map viewport.
        val latitudeMargin = (networkArea.radiusKm * 1000 + 200) / 110_000.0
        val longitudeMargin = latitudeMargin / cos(Math.toRadians(networkArea.latitude)).absoluteValue.coerceAtLeast(0.1)
        val box = String.format(Locale.ROOT, "s=%.5f&n=%.5f&w=%.5f&e=%.5f",
            (networkArea.latitude - latitudeMargin).coerceAtLeast(-90.0),
            (networkArea.latitude + latitudeMargin).coerceAtMost(90.0),
            (networkArea.longitude - longitudeMargin).coerceAtLeast(-180.0),
            (networkArea.longitude + longitudeMargin).coerceAtMost(180.0))
        val response = JSONObject(http.readJson(
            "$NETTO_DIRECTORY?$box&netto=true&city=true&service=true&beverage=true&nonfood=true", 1_048_576))
        val data = response.getJSONArray("store_items")
        require(data.length() <= 1_000)
        val stores = mutableListOf<Store>()
        var limited = false
        for (index in 0 until data.length()) {
            val row = data.optJSONObject(index)
            if (row == null) {
                limited = true
                continue
            }
            if (row.text("store_type_id") != "1" || row.opt("is_closed") == true) continue
            val lat = row.optDouble("coord_latitude")
            val lon = row.optDouble("coord_longitude")
            if (!validCoordinates(lat, lon)) {
                limited = true
                continue
            }
            if (NearbyOfferDirectory.distanceMeters(area.latitude, area.longitude, lat, lon) > area.radiusKm * 1000) continue
            val id = row.text("store_id")?.takeIf(nettoId::matches)
            val street = row.text("street")
            val city = row.text("city")
            val address = address(street, row.text("post_code"), city)
            if (id == null || street == null || city == null || address == null || row.opt("is_closed") != false ||
                row.text("store_name")?.let(NearbyOfferDirectory::normalize) != "netto marken discount") {
                limited = true
                continue
            }
            val citySlug = nettoSlug(city)
            val streetSlug = nettoSlug(street)
            if (citySlug.isEmpty() || streetSlug.isEmpty()) {
                limited = true
                continue
            }
            // Identity is from the locator. The offer decoder still requires the
            // page's canonical URL, matching store ID and dated branch offer section.
            val page = "https://www.netto-online.de/filialen/$citySlug/$streetSlug/$id"
            create(area, LiveRetailer.NETTO_MD, id, address, lat, lon, page)?.let(stores::add)
        }
        return Scan(stores, limited)
    }

    private fun nettoSlug(value: String): String = value.lowercase(Locale.ROOT)
        .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
        .replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private suspend fun aldiSued(area: NearbyOfferArea, networkArea: NearbyOfferArea, http: OfferHttp): Scan {
        val endpoint = "$ALDI_DIRECTORY?latitude=${networkArea.latitude}&longitude=${networkArea.longitude}" +
            "&radius=${networkArea.radiusKm}&limit=$ALDI_LIMIT&offset=0"
        val response = JSONObject(http.readJson(endpoint, 524_288))
        val data = response.getJSONArray("data")
        require(data.length() <= ALDI_LIMIT)
        val stores = mutableListOf<Store>()
        var limited = data.length() == ALDI_LIMIT
        for (index in 0 until data.length()) {
            val row = data.optJSONObject(index)
            val info = row?.optJSONObject("address")
            if (row == null || info == null) {
                limited = true
                continue
            }
            val country = info.text("countryIsoCode")
            if (country != null && country != "DE") continue
            val id = (row.text("id") ?: row.text("servicePointId"))?.takeIf(aldiId::matches)
            val address = address(info.text("address1") ?: info.text("streetAddress"),
                info.text("zipCode") ?: info.text("postalCode"), info.text("city") ?: info.text("addressLocality"))
            val lat = info.optDouble("latitude")
            val lon = info.optDouble("longitude")
            if (id == null || address == null || !validCoordinates(lat, lon)) {
                limited = true
                continue
            }
            create(area, LiveRetailer.ALDI_SUED, id, address, lat, lon, ALDI_DIRECTORY)?.let(stores::add)
        }
        return Scan(stores, limited)
    }
}
