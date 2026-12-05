package de.ernaehrung.demo.data.offers

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import java.time.Instant
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class EdekaMarket(
    val id: Int,
    val name: String,
    val street: String,
    val postalCode: String,
    val city: String,
    val point: EdekaMarketPoint?
) {
    val address get() = "$street, $postalCode $city"

    fun matchesAddress(street: String?, postalCode: String?, city: String?): Boolean =
        street != null && postalCode?.trim() == this.postalCode && city != null &&
            normalize(this.street) == normalize(street) && normalize(this.city) == normalize(city)

    private fun normalize(value: String): String = value.lowercase(Locale.GERMAN)
        .replace("ß", "ss").replace(Regex("str[.]"), "strasse")
        .replace(Regex("[^\\p{L}\\p{N}+/–-]"), "")
}

internal data class EdekaMarketPoint(val latitude: Double, val longitude: Double) {
    fun inGermany() = latitude in 47.2..55.1 && longitude in 5.8..15.1
}

internal object EdekaMarketDirectory {
    fun load(context: Context): List<EdekaMarket> =
        context.assets.open("easy-shopper-markets.v1.json").bufferedReader().use { decode(it.readText()) }

    fun decode(text: String): List<EdekaMarket> {
        val rows = OfferJson.read("{\"markets\":" + text + "}")["markets"] as? List<*> ?: error("Missing markets")
        val markets = rows.map { value ->
            val row = requireNotNull(OfferJson.objectValue(value))
            val id = requireNotNull(OfferJson.integer(row["id"])).also { require(it in 1..Int.MAX_VALUE) }
            fun field(key: String) = requireNotNull(OfferJson.text(row[key]))
            val latitude = (row["latitude"] as? Number)?.toDouble()
            val longitude = (row["longitude"] as? Number)?.toDouble()
            val point = if (latitude == null && longitude == null) null else
                EdekaMarketPoint(requireNotNull(latitude), requireNotNull(longitude)).also { require(it.inGermany()) }
            EdekaMarket(id.toInt(), field("name"), field("street"),
                field("postalCode").also { require(it.matches(Regex("[0-9]{5}"))) }, field("city"), point)
        }
        require(markets.isNotEmpty() && markets.map { it.id }.toSet().size == markets.size)
        return markets
    }
}

internal class EdekaMarketLocator(private val context: Context) {
    suspend fun locate(market: EdekaMarket): EdekaMarketPoint? {
        market.point?.let { return it }
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.GERMANY)
        val query = "${market.address}, Deutschland"
        val addresses = if (Build.VERSION.SDK_INT >= 33) {
            withTimeoutOrNull(12_000) {
                suspendCancellableCoroutine<List<Address>> { continuation ->
                    geocoder.getFromLocationName(query, 5, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) { continuation.resume(addresses) }
                        override fun onError(errorMessage: String?) { continuation.resume(emptyList()) }
                    })
                }
            }.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            withContext(Dispatchers.IO) { geocoder.getFromLocationName(query, 5).orEmpty() }
        }
        return addresses.mapNotNull { address ->
            if (!address.hasLatitude() || !address.hasLongitude() || address.countryCode != "DE") return@mapNotNull null
            val street = address.thoroughfare ?: return@mapNotNull null
            val number = address.subThoroughfare ?: return@mapNotNull null
            if (!market.matchesAddress("$street $number", address.postalCode, address.locality)) return@mapNotNull null
            EdekaMarketPoint(address.latitude, address.longitude).takeIf { it.inGermany() }
        }.distinct().singleOrNull()
    }
}

internal data class EdekaPriceProduct(
    val name: String,
    val gtin: String?,
    val itemId: String?,
    val brand: String?,
    val priceCents: Long?,
    val currency: String?,
    val priceType: String?,
    val depositCents: Long?
)

internal data class EdekaPriceSnapshot(
    val market: EdekaMarket,
    val products: List<EdekaPriceProduct>,
    val observedAt: Instant,
    val partial: Boolean
)

internal object EdekaPricePayload {
    fun market(reply: Map<String, Any?>): Map<String, Any?>? =
        OfferJson.objectValue(reply["market"])
            ?: OfferJson.objectValue(reply["marketLookup"])?.let { OfferJson.objectValue(it["market"]) ?: it }

    fun matchMarket(value: Map<String, Any?>, expected: EdekaMarket): String? =
        OfferJson.text(value["storeGuid"])?.takeIf {
            expected.matchesAddress(OfferJson.text(value["street"]), OfferJson.text(value["zipCode"]),
                OfferJson.text(value["city"]))
        }

    fun readProducts(
        root: Map<String, Any?>,
        marketGuid: String,
        expectedEan: String?
    ): List<EdekaPriceProduct> {
        require(OfferJson.integer(root["schemaVersion"]) == 1L && root["marketGuid"] == marketGuid)
        val rows = if (expectedEan == null) root["items"] as? List<*> ?: error("Missing items")
            else listOf(root["product"])
        require(rows.size <= 100)
        return rows.map { value ->
            val row = requireNotNull(OfferJson.objectValue(value))
            val gtin = OfferJson.text(row["gtin"])?.takeIf(::hasEdekaGtinLength)
            require(expectedEan == null || gtin == expectedEan)
            val currency = OfferJson.text(row["currency"])
            EdekaPriceProduct(
                requireNotNull(OfferJson.text(row["name"])), gtin, OfferJson.text(row["itemId"]),
                OfferJson.text(row["brand"]), OfferJson.euroCents(row["price"]).takeIf { currency == "EUR" },
                currency, OfferJson.text(row["priceType"]),
                OfferJson.euroCents(row["deposit"]).takeIf { currency == "EUR" }
            )
        }
    }
}

internal fun hasEdekaGtinLength(value: String): Boolean =
    value.length in setOf(8, 12, 13, 14) && value.all { it in '0'..'9' }
