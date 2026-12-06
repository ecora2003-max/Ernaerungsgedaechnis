package de.ernaehrung.demo.data.offers

import org.json.JSONArray
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

/** Public German Netto (Salling Group) pages. The branch directory and the
 * chain's promotional publication give separate kinds of evidence. */
internal object C21NettoSchwarz {
    const val DIRECTORY_URL = "https://netto.de/marktsuche/"
    const val OFFERS_URL = "https://netto.de/angebote/"
    private val retailer = LiveRetailer.NETTO_SCHWARZ
    private val flightPrefix = "self.__next_f.push("
    private val storeMarker = "\"initialStores\":"
    private val storeId = Regex("[0-9]{4,8}")
    private val postcode = Regex("[0-9]{5}")
    private val streetAndNumber = Regex("(.+?)\\s+([0-9].*)")
    private val offerRange = Regex("Angebote vom:\\s*(\\d{2}-\\d{2}-\\d{4})\\s+bis\\s+(\\d{2}-\\d{2}-\\d{4})")
    private val offerDay = Regex("Gilt nur\\s+(\\d{2}-\\d{2}-\\d{4})")
    private val price = Regex("([0-9]{1,6})[.,]\\s*([0-9]{2}|-)")
    private val dayFormat = DateTimeFormatter.ofPattern("dd-MM-uuuu").withResolverStyle(ResolverStyle.STRICT)

    data class Directory(val markets: List<NearbyMarket>,
        val branches: Map<String, DynamicRetailerDirectory.Branch>, val limited: Boolean)

    fun directory(html: String, area: NearbyOfferArea): Directory {
        require(html.length <= 1_500_000)
        val flight = Jsoup.parse(html).select("script").mapNotNull { script ->
            val code = script.data().trim()
            if (!code.startsWith(flightPrefix) || !code.endsWith(")")) return@mapNotNull null
            val frame = runCatching { JSONArray(code.substring(flightPrefix.length, code.length - 1)) }.getOrNull()
            if (frame?.opt(0) == 1) frame.opt(1) as? String else null
        }.joinToString("")
        val offset = flight.indexOf(storeMarker)
        val records = if (offset >= 0) runCatching {
            JSONTokener(flight.substring(offset + storeMarker.length)).nextValue() as? JSONArray
        }.getOrNull() else null
        if (records == null || records.length() !in 1..1_000) {
            return Directory(emptyList(), emptyMap(), limited = true)
        }

        val valid = (0 until records.length()).mapNotNull { i ->
            val row = records.optJSONObject(i) ?: return@mapNotNull null
            val address = row.optJSONObject("address") ?: return@mapNotNull null
            if (address.opt("country") != "DE" || row.opt("brand") != "netto" || row.opt("type") != "Point") {
                return@mapNotNull null
            }
            val id = (row.opt("sapSiteId") as? String)?.takeIf(storeId::matches) ?: return@mapNotNull null
            val zip = (address.opt("zip") as? String)?.takeIf(postcode::matches) ?: return@mapNotNull null
            val city = OfferJson.text(address.opt("city")) ?: return@mapNotNull null
            val street = OfferJson.text(address.opt("street"))?.let(streetAndNumber::matchEntire)
                ?: return@mapNotNull null
            val coordinates = row.optJSONArray("coordinates")?.takeIf { it.length() == 2 } ?: return@mapNotNull null
            val lon = (coordinates.opt(0) as? Number)?.toDouble()?.takeIf { it in 5.0..16.0 } ?: return@mapNotNull null
            val lat = (coordinates.opt(1) as? Number)?.toDouble()?.takeIf { it in 47.0..56.0 } ?: return@mapNotNull null
            NearbyMarket("official-netto-schwarz:$id", retailer.title, retailer, street.groupValues[1],
                street.groupValues[2], zip,
                NearbyOfferDirectory.distanceMeters(area.latitude, area.longitude, lat, lon),
                storeRef = id, city = city, website = DIRECTORY_URL, latitude = lat, longitude = lon,
                officialId = id, officialPage = DIRECTORY_URL)
        }
        val grouped = valid.groupBy { it.id }
        val nearby = grouped.values.mapNotNull { it.singleOrNull() }
            .filter { it.distanceMeters <= area.radiusKm * 1000 }
            .sortedWith(compareBy(NearbyMarket::distanceMeters, NearbyMarket::id))
        val branches = nearby.associate { market ->
            market.id to DynamicRetailerDirectory.Branch(retailer, requireNotNull(market.officialId),
                DIRECTORY_URL, "${market.street} ${market.house}, ${market.postcode} ${market.city}")
        }
        return Directory(nearby, branches, limited = grouped.size != valid.size || valid.size != records.length())
    }

    fun offers(html: String, sourceId: String, at: Instant, day: LocalDate): List<LiveOffer> {
        require(html.length <= 1_500_000)
        val campaigns = Jsoup.parse(html).select("[aria-label^=product-]").groupBy { it.parent()?.parent() }
        if (campaigns.size !in 1..64 || campaigns.values.sumOf { it.size } > 256)
            throw OfferSourceFailure(OfferSourceFailureCode.UNSUPPORTED_SOURCE_SCHEMA)
        var datedCampaigns = 0
        val published = campaigns.flatMap { (campaign, cards) ->
            val header = campaign?.takeIf { it.normalName() == "section" }?.children()
                ?.firstOrNull { it.normalName() == "section" } ?: return@flatMap emptyList()
            val dates = header.select("span").firstNotNullOfOrNull { dates(it.text()) } ?: return@flatMap emptyList()
            datedCampaigns++
            if (day < dates.first || day > dates.second) return@flatMap emptyList()
            val headline = header.selectFirst("h1, h2, h3")?.text().orEmpty()
            cards.mapNotNull { offer(it, headline, dates, sourceId, at) }
        }
        if (datedCampaigns == 0) throw OfferSourceFailure(OfferSourceFailureCode.UNSUPPORTED_SOURCE_SCHEMA)
        return published.distinctBy { it.id }
    }

    private fun dates(value: String): Pair<LocalDate, LocalDate>? = runCatching {
        val range = offerRange.matchEntire(value)
        if (range == null) {
            val day = offerDay.matchEntire(value) ?: return null
            val date = LocalDate.parse(day.groupValues[1], dayFormat)
            date to date
        } else {
            val from = LocalDate.parse(range.groupValues[1], dayFormat)
            val to = LocalDate.parse(range.groupValues[2], dayFormat)
            if (from <= to) from to to else null
        }
    }.getOrNull()

    private fun offer(card: Element, headline: String, dates: Pair<LocalDate, LocalDate>, sourceId: String,
        at: Instant): LiveOffer? {
        val heading = card.select("h4").singleOrNull() ?: return null
        val title = OfferJson.text(heading.text()) ?: return null
        val priceHeading = card.select("h3").singleOrNull() ?: return null
        val amount = price.matchEntire(priceHeading.text()) ?: return null
        val cents = OfferJson.euroCents(amount.groupValues[1] + "." + amount.groupValues[2].replace("-", "00"))
            ?.takeIf { it <= 100_000_000L } ?: return null
        val labels = priceHeading.parent()?.children()?.filter { it.normalName() == "span" }?.map(Element::text).orEmpty()
        val app = headline.contains("Netto Plus App", ignoreCase = true) ||
            labels.any { it.equals("APP-PREIS", ignoreCase = true) }
        val regional = headline.contains("regional", ignoreCase = true)
        val description = OfferJson.text(heading.nextElementSibling()?.takeIf { it.normalName() == "p" }?.text())
        val key = UUID.nameUUIDFromBytes(listOf(title, headline, dates.first, dates.second, cents, description)
            .joinToString("|").toByteArray(Charsets.UTF_8))
        return LiveOffer("$sourceId:$key", sourceId, retailer, title, null, null,
            cents.takeUnless { app }, null, null, null, null, LiveOfferKind.PROMOTION, dates.first,
            dates.second, null, at, null, null, null,
            if (regional) LiveOfferApplicability.UNKNOWN else LiveOfferApplicability.CHAIN_REPORTED,
            when {
                app -> "Nur mit Netto Plus App · aktivieren"
                regional -> "Regionales Angebot · Filiale prüfen"
                else -> null
            }, false, OFFERS_URL, description, LivePriceDetails(appCents = cents.takeIf { app },
                previousDisplay = labels.singleOrNull { it.startsWith("statt ", ignoreCase = true) }?.let(OfferJson::text)))
    }
}
