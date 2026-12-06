package de.ernaehrung.demo.data.offers

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlin.math.*

/** Only a rounded search centre is persisted, not the entered address or a GPS fix. */
internal data class NearbyOfferArea(val latitude: Double, val longitude: Double, val label: String, val radiusKm: Int) {
    init {
        require(latitude.isFinite() && latitude in -90.0..90.0 && longitude.isFinite() && longitude in -180.0..180.0)
        require(radiusKm in radii && label.isNotBlank() && label.length <= 100)
    }
    companion object {
        val radii = listOf(1, 2, 5, 10, 20)
        fun rounded(lat: Double, lon: Double, label: String, radius: Int) =
            NearbyOfferArea(round(lat * 1000) / 1000, round(lon * 1000) / 1000, label.take(100), radius)
    }
}

internal class NearbyOfferPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("nearby_offer_area_v1", Context.MODE_PRIVATE)
    fun read(): NearbyOfferArea? = runCatching {
        NearbyOfferArea.rounded(prefs.getString("lat", null)!!.toDouble(), prefs.getString("lon", null)!!.toDouble(),
            prefs.getString("label", null)!!, prefs.getInt("radius", 5))
    }.getOrNull()
    fun save(area: NearbyOfferArea?) {
        val editor = prefs.edit().clear()
        if (area != null) editor.putString("lat", area.latitude.toString()).putString("lon", area.longitude.toString())
            .putString("label", area.label).putInt("radius", area.radiusKm)
        editor.apply()
    }
}

/** These chains can appear in the nearby directory and offers. The separate
 * catalogue eligibility gate still controls regular price requests. */
internal val nearbyOfferRetailers = setOf(
    LiveRetailer.REWE, LiveRetailer.LIDL, LiveRetailer.ALDI_SUED, LiveRetailer.ALDI_NORD,
    LiveRetailer.PENNY, LiveRetailer.EDEKA, LiveRetailer.KAUFLAND, LiveRetailer.NETTO_MD, LiveRetailer.NETTO_SCHWARZ
)

internal data class NearbyMarket(val id: String, val name: String, val retailer: LiveRetailer?, val street: String?,
    val house: String?, val postcode: String?, val distanceMeters: Int, val storeRef: String? = null,
    val city: String? = null, val website: String? = null, val latitude: Double? = null, val longitude: Double? = null,
    val officialId: String? = null, val officialPage: String? = null) {
    val address: String get() = listOfNotNull(street, house, postcode).joinToString(" ")
}
internal data class NearbyOfferSource(val profile: ReviewedOfferSources.Profile, val marketIds: Set<String>) {
    val chainLevel get() = profile.storeId == null && profile.regionId == null
}
internal data class NearbyOfferCoverage(
    val area: NearbyOfferArea, val day: LocalDate, val markets: List<NearbyMarket> = emptyList(),
    val sources: List<NearbyOfferSource> = emptyList(), val loadedSourceIds: Set<String> = emptySet(),
    val finishedSources: Int = 0, val directoryReady: Boolean = false, val directoryError: Boolean = false,
    val checkedAt: Instant = Instant.now(), val directoryLimited: Boolean = false,
    val finishedSourceIds: Set<String> = emptySet(),
    val directoryMessage: String? = null
) {
    val coveredMarketIds: Set<String> get() = sources.filter { !it.chainLevel && it.profile.id in loadedSourceIds }
        .flatMap { it.marketIds }.toSet()
    val eligibleMarketIds: Set<String> get() = sources.filter { !it.chainLevel }.flatMap { it.marketIds }.toSet()
}

/** First-party branch evidence does not depend on OpenStreetMap availability. */
internal data class C19MarketDirectoryResult(
    val markets: List<NearbyMarket>,
    val branches: Map<String, DynamicRetailerDirectory.Branch>,
    val ready: Boolean,
    val limited: Boolean
) {
    companion object {
        fun merge(area: NearbyOfferArea, official: C19OfficialMarketDiscovery.Result,
            osm: List<NearbyMarket>?): C19MarketDirectoryResult {
            fun eligible(m: NearbyMarket) = m.retailer in nearbyOfferRetailers &&
                m.distanceMeters in 0..(area.radiusKm * 1000)
            val direct = official.markets.filter(::eligible).filter { market ->
                official.branches[market.id]?.let { branch ->
                    market.retailer == branch.retailer && DynamicRetailerDirectory.matches(market, branch.address)
                } == true
            }.distinctBy { it.id }
            val fallback = osm.orEmpty().filter(::eligible).filterNot { market ->
                // A complete first-party directory is authoritative for that chain.
                market.retailer in official.successfulRetailers || direct.any { other ->
                    other.retailer == market.retailer &&
                        official.branches[other.id]?.let { DynamicRetailerDirectory.matches(market, it.address) } == true
                }
            }
            val merged = (direct + fallback).distinctBy { it.id }.sortedBy { it.distanceMeters }
            val complete = !official.limited && official.successfulRetailers.containsAll(nearbyOfferRetailers)
            return C19MarketDirectoryResult(merged, official.branches.filterKeys { id -> direct.any { it.id == id } },
                complete || official.successfulRetailers.isNotEmpty() || direct.isNotEmpty() || osm != null,
                !complete)
        }
    }
}

/** OSM is a public market directory, not evidence that a retailer has published prices.
 * A discovered market never creates an offer authorization or changes an existing grant. */
internal object NearbyOfferDirectory {
    private const val endpoint = "https://overpass-api.de/api/interpreter"
    private const val maxBytes = 8 * 1024 * 1024
    fun discover(area: NearbyOfferArea): List<NearbyMarket> {
        val query = "[out:json][timeout:20];nwr[shop~\"^(supermarket|discount|convenience|grocery|greengrocer|organic)$\"](around:${area.radiusKm * 1000 + 100},${area.latitude},${area.longitude});out center;"
        val body = ("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray(Charsets.UTF_8)
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 28_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            connection.setRequestProperty("User-Agent", "EG-Nearby-Market-Directory/1.0")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            require(connection.responseCode == 200)
            require(connection.contentLength <= maxBytes)
            val bytes = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size() + n <= maxBytes)
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
            return parse(String(bytes, Charsets.UTF_8), area)
        } finally { connection.disconnect() }
    }

    internal fun parse(json: String, area: NearbyOfferArea): List<NearbyMarket> {
        val root = JSONObject(json)
        require(root.optString("remark").isBlank()) // partial/timeout responses are not an empty directory
        val elements = root.getJSONArray("elements")
        require(elements.length() <= 30_000)
        val entries = buildList {
            for (i in 0 until elements.length()) {
                val item = elements.getJSONObject(i)
                val tags = item.optJSONObject("tags") ?: continue
                val point = item.optJSONObject("center") ?: item
                val lat = point.optDouble("lat")
                val lon = point.optDouble("lon")
                if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
                val distance = distanceMeters(area.latitude, area.longitude, lat, lon)
                if (distance > area.radiusKm * 1000) continue
                fun tag(key: String) = tags.optString(key).trim().take(200).takeIf { it.isNotBlank() }
                val name = tag("name") ?: tag("brand") ?: tag("operator") ?: "Lebensmittelgeschäft"
                val retailer = retailer(listOfNotNull(tag("brand"), tag("operator"), tag("name")).joinToString(" "))
                add(NearbyMarket("${item.getString("type")}/${item.getLong("id")}", name, retailer,
                    tag("addr:street"), tag("addr:housenumber"), tag("addr:postcode"), distance, tag("ref"), tag("addr:city") ?: tag("addr:place"),
                    tag("website") ?: tag("contact:website"), lat, lon))
            }
        }
        // Deduplicate only explicit identical addresses; never collapse all branches of a chain.
        return entries.sortedBy { it.distanceMeters }.distinctBy {
            if (it.street != null && it.house != null && it.postcode != null)
                "${it.retailer ?: normalize(it.name)}:${normalize(it.address)}" else it.id
        }
    }

    internal fun sources(markets: List<NearbyMarket>, profiles: List<ReviewedOfferSources.Profile>, day: LocalDate,
        now: Instant): List<NearbyOfferSource> = profiles.filter {
        !it.interactiveSearch && it.supportsDay(day, now) && it.retailer.stationary != null
    }.mapNotNull { profile ->
        val matching = markets.filter { market ->
            market.retailer == profile.retailer && if (profile.storeId == null && profile.regionId == null) true
            else if (profile.storeId != null && profile.regionId == null)
                matchesAddress(market, profile.label)
            else false
        }
        matching.takeIf { it.isNotEmpty() }?.let { NearbyOfferSource(profile, it.map { m -> m.id }.toSet()) }
    }.distinctBy { it.profile.scope(day) }

    private fun matchesAddress(market: NearbyMarket, label: String): Boolean {
        val street = market.street ?: return false
        val house = market.house ?: return false
        val postcode = market.postcode ?: return false
        val normalized = " ${normalize(label)} "
        return normalized.contains(" ${normalize("$street $house")} ") && normalized.contains(" ${normalize(postcode)} ")
    }
    internal fun normalize(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT).replace("ß", "ss"), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace("strasse", "str").replace(Regex("[^a-z0-9]+"), " ").trim()
    private fun retailer(value: String): LiveRetailer? {
        val n = normalize(value)
        return when {
            "aldi nord" in n -> LiveRetailer.ALDI_NORD
            "aldi sud" in n -> LiveRetailer.ALDI_SUED
            "lidl" in n -> LiveRetailer.LIDL
            "rewe" in n -> LiveRetailer.REWE
            "penny" in n -> LiveRetailer.PENNY
            "kaufland" in n -> LiveRetailer.KAUFLAND
            "netto marken" in n -> LiveRetailer.NETTO_MD
            listOf("netto schwarz", "netto mit dem scottie", "netto scottie", "netto salling", "dansk netto").any { it in n } -> LiveRetailer.NETTO_SCHWARZ
            "edeka" in n -> LiveRetailer.EDEKA
            else -> null // generic ALDI or Netto are deliberately not guessed
        }
    }

    internal fun distanceMeters(lat: Double, lon: Double, targetLat: Double, targetLon: Double): Int {
        val dLat = Math.toRadians(targetLat - lat)
        val dLon = Math.toRadians(targetLon - lon)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat)) * cos(Math.toRadians(targetLat)) * sin(dLon / 2).pow(2)
        return (6371000 * 2 * asin(sqrt(a.coerceIn(0.0, 1.0)))).roundToInt()
    }
}
