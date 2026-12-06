package de.ernaehrung.demo.data.offers

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.temporal.IsoFields
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Released endpoint templates, not grants taken from retailer payloads or OSM links.
 * Store addresses are joined independently; an unverified identifier never starts an offer read. */
internal class DynamicOfferRegistry {
    @Volatile private var profiles = emptyMap<LiveOfferScope, ReviewedOfferSources.Profile>()
    fun replace(sources: List<NearbyOfferSource>, day: LocalDate) {
        profiles = sources.associate { it.profile.scope(day) to it.profile }
    }
    @Volatile private var prices = emptyMap<Pair<LiveRetailer, String>, NearbyPriceProfile>()

    fun replacePrices(sources: List<NearbyPriceProfile>) {
        prices = sources.groupBy { it.retailer to it.storeId }
            .mapNotNull { (key, profiles) -> profiles.singleOrNull()?.let { key to it } }.toMap()
    }

    fun clear() {
        profiles = emptyMap()
        prices = emptyMap()
    }

    fun priceProfile(scope: LiveOfferScope, now: Instant): NearbyPriceProfile? =
        scope.storeId?.let { storeId -> prices[scope.retailer to storeId] }?.takeIf { it.supports(scope, now) }
    fun profile(scope: LiveOfferScope, now: Instant) = profiles[scope]?.takeIf { it.supports(scope, now) }
}

/** Separate, bounded attempt metadata, not price cache. Existing manual source controls are untouched. */
internal class DynamicOfferJournal(context: Context, private val fixed: OfferRefreshJournal) : OfferRefreshJournal {
    private val prefs = context.getSharedPreferences("dynamic-offer-attempts-v1", Context.MODE_PRIVATE)
    @Synchronized override fun last(sourceId: String): OfferRefreshAttempt? {
        if (!sourceId.startsWith("dyn-")) return fixed.last(sourceId)
        val raw = prefs.getString(sourceId, null) ?: return null
        return OfferRefreshAttempt(Instant.parse(raw.substringBefore('|')), raw.substringAfter('|') == "true")
    }
    @Synchronized override fun record(sourceId: String, attempt: OfferRefreshAttempt) {
        if (!sourceId.startsWith("dyn-")) return fixed.record(sourceId, attempt)
        require(sourceId.length <= 160)
        val entries = prefs.all
        val old = entries.filterValues { value ->
            Instant.parse((value as String).substringBefore('|')) < attempt.at.minusSeconds(7 * 86400L)
        }.keys
        require(entries.size - old.size < 512 || sourceId in entries)
        val edit = prefs.edit()
        old.forEach { edit.remove(it) }
        check(edit.putString(sourceId, "${attempt.at}|${attempt.automaticPaused}").commit())
    }
}

/** Foreground reads only. A refusal pauses that host in this session; no retry or alternate host bypass. */
internal class DynamicRetailerHttp(private val delegate: OfferHttp) : OfferHttp {
    private val lock = Mutex()
    private val blocked = mutableSetOf<String>()
    override suspend fun execute(request: OfferHttpRequest): OfferHttpReply = lock.withLock {
        val host = request.uri.host
        require(host in DynamicRetailerDirectory.hosts)
        if (host in blocked) throw OfferSourceFailure(OfferSourceFailureCode.ACCESS_BLOCKED)
        delay(300)
        val reply = delegate.execute(request)
        if (reply.status in setOf(401, 403, 429)) blocked.add(host)
        reply
    }
}

internal object DynamicRetailerDirectory {
    internal val hosts = setOf("www.penny.de", "www.rewe.de", "www.lidl.de", "offers.lidlplus.com",
        "www.edeka.de", "filiale.kaufland.de", "www.netto-online.de", "www.aldi-nord.de",
        "www.aldi-sued.de", "api.aldi-sued.de", "www.edeka-jakobi.de", "product-catalog.lidlplus.com", "stores.lidlplus.com", "netto.de")
    private val origins = mapOf(
        LiveRetailer.REWE to "https://www.rewe.de", LiveRetailer.LIDL to "https://www.lidl.de",
        LiveRetailer.EDEKA to "https://www.edeka.de", LiveRetailer.KAUFLAND to "https://filiale.kaufland.de",
        LiveRetailer.NETTO_MD to "https://www.netto-online.de", LiveRetailer.ALDI_NORD to "https://www.aldi-nord.de",
        LiveRetailer.ALDI_SUED to "https://www.aldi-sued.de")
    private const val pennyUrl = "https://www.penny.de/.rest/market"
    internal data class Branch(val retailer: LiveRetailer, val id: String, val page: String, val address: String,
        val region: String? = null, val nextRegion: String? = null)
    internal data class Resolution(val markets: List<NearbyMarket>, val sources: List<NearbyOfferSource>, val limited: Boolean,
        val branches: Map<String,Branch> = emptyMap())
    private fun norm(s: String) = NearbyOfferDirectory.normalize(s)
    private fun slug(s: String) = norm(s).replace(' ', '-')
    internal fun matches(m: NearbyMarket, address: String): Boolean {
        val street = m.street ?: return false
        val number = m.house ?: return false
        val zip = m.postcode ?: return false
        val n = " ${norm(address)} "
        return n.contains(" ${norm("$street $number")} ") && n.contains(" ${norm(zip)} ")
    }
    private fun city(m: NearbyMarket, area: NearbyOfferArea): String? =
        (m.city ?: area.label.replace(Regex("^\\d{5}\\s+"), "").takeUnless { it in setOf("Gerätestandort","Eigene Adresse") })
            ?.takeIf { it.isNotBlank() }?.let(::slug)
    private fun url(value: String): URI? = runCatching { URI(value).also {
        requirePublicHttps(it); require(it.host in hosts && it.rawQuery == null && it.rawPath.length <= 512)
    } }.getOrNull()
    internal fun branchUrl(retailer: LiveRetailer, value: String): URI? {
        val uri = url(value) ?: return null
        if (uri.host != origins[retailer]?.let { URI(it).host }) return null
        val path = uri.rawPath
        val pattern = when (retailer) {
            LiveRetailer.REWE -> "/angebote/[a-z0-9-]+/[0-9]{4,12}/[a-z0-9-]+/"
            LiveRetailer.LIDL -> "/s/de-DE/filialen/[a-z0-9-]+/[a-z0-9-]+/"
            LiveRetailer.EDEKA -> "/maerkte/[0-9]{4,12}/(?:angebote/)?"
            LiveRetailer.KAUFLAND -> "/service/filiale/[a-z0-9-]+-[0-9]{3,5}\\.html"
            LiveRetailer.NETTO_MD -> "/filialen/[a-z0-9-]+/[a-z0-9-]+/[0-9]{1,10}"
            LiveRetailer.ALDI_NORD -> "/filialen-und-oeffnungszeiten/(?:[a-z0-9-]+/){2,4}[0-9]+\\.html"
            else -> return null
        }
        if (!path.matches(Regex(pattern))) return null
        return if (retailer == LiveRetailer.EDEKA) URI("https://www.edeka.de/maerkte/${path.split('/')[2]}/") else uri
    }
    internal fun pennyBranches(raw: String): List<Branch> {
        val array = JSONArray(raw)
        require(array.length() <= 6000)
        fun region(v: String) = v.takeIf { it.matches(Regex("[A-Za-z0-9-]{1,100}")) }
        return (0 until array.length()).mapNotNull { i ->
            val row = array.optJSONObject(i) ?: return@mapNotNull null
            val id = row.optString("wwIdent").takeIf { it.matches(Regex("[0-9]{1,16}")) } ?: return@mapNotNull null
            val addr = listOf("streetWithHouseNumber","zipCode","city").map { row.optString(it) }
            if (addr.any { it.isBlank() || it.length > 200 }) return@mapNotNull null
            Branch(LiveRetailer.PENNY,id,pennyUrl,addr.joinToString(" "),region(row.optString("sellingRegion")),
                region(row.optString("nextWeekSellingRegion")))
        }.groupBy { it.id }.values.mapNotNull { it.singleOrNull() }
    }

    private fun structuredAddress(doc: Document): String? = doc.select("script[type=application/ld+json]").mapNotNull {
        runCatching {
            val row = JSONObject(it.data())
            if (row.optString("@type") !in setOf("GroceryStore","Supermarket","Store","LocalBusiness")) return@runCatching null
            val a = row.getJSONObject("address")
            listOf(a.getString("streetAddress"),a.getString("postalCode"),a.getString("addressLocality")).joinToString(" ")
        }.getOrNull()
    }.distinct().singleOrNull()

    private fun canonical(doc: Document, page: URI) =
        doc.select("link[rel=canonical]").singleOrNull()?.attr("href") == page.toString()

    /** Look at an official directory's individual address card only. Do not join a
     * store ID with a different address elsewhere on a city page. */
    internal fun linkedBranches(retailer: LiveRetailer, html: String, base: String, markets: List<NearbyMarket>): Map<String,List<URI>> {
        val doc = Jsoup.parse(html,base)
        val result = mutableMapOf<String,MutableSet<URI>>()
        for (link in doc.select("a[href]")) {
            val page = branchUrl(retailer,link.absUrl("href")) ?: continue
            var node: org.jsoup.nodes.Element? = link
            for (depth in 0..6) {
                val current = node ?: break
                if (current.tagName() in setOf("body","main","html") || current.text().length > 1600) break
                val matching = markets.filter { matches(it, current.text()) }
                val links = (current.select("a[href]").mapNotNull { a -> branchUrl(retailer,a.absUrl("href")) } + page).distinct()
                if (matching.size == 1 && links == listOf(page)) {
                    result.getOrPut(matching.single().id) { mutableSetOf() }.add(page)
                    break
                }
                node = current.parent()
            }
        }
        return result.mapValues { it.value.toList() }
    }

    private class Reader(private val http: OfferHttp) {
        var limited = false
        private var count = 0
        fun beginRetailer() { count = 0 }
        private val smallFacts = mutableMapOf<String,String>()
        suspend fun get(value: String, limit: Int = 2_097_152): String? {
            smallFacts[value]?.let { return it }
            if (++count > 30) { limited = true; return null }
            return try {
                val uri = URI(value); requirePublicHttps(uri); require(uri.host in hosts)
                val response = http.execute(OfferHttpRequest(uri, headers = mapOf("User-Agent" to PUBLIC_OFFER_AGENT,
                    "Accept" to "application/json, text/html, application/xml, text/plain"), maximumResponseBytes = limit))
                response.requireSuccess()
                response.text.also { if (limit == 32768 && smallFacts.size < 96) smallFacts[value] = it }
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { limited = true; null }
        }
        suspend fun sitemaps(retailer: LiveRetailer): List<URI> {
            val origin = origins[retailer] ?: return emptyList()
            val robots = get("$origin/robots.txt", 131072) ?: return emptyList()
            val roots = robots.lineSequence().filter { it.startsWith("Sitemap:",true) }
                .mapNotNull { url(it.substringAfter(':').trim()) }.filter { it.host == URI(origin).host }.distinct().take(6).toList()
            val pages = mutableSetOf<URI>()
            val queue = ArrayDeque(roots)
            val read = mutableSetOf<URI>()
            while (queue.isNotEmpty() && read.size < 6) {
                val uri = queue.removeFirst()
                if (!read.add(uri)) continue
                val xml = get(uri.toString(),6_291_456) ?: continue
                val locs = Jsoup.parse(xml,"",org.jsoup.parser.Parser.xmlParser()).select("loc")
                for (loc in locs) {
                    val value = loc.text()
                    val branch = branchUrl(retailer,value)
                    if (branch != null) { pages.add(branch); continue }
                    val child = url(value)
                    if (child != null && child.host == uri.host && child.rawPath.endsWith(".xml") &&
                        Regex("filial|store|market|markt|location",RegexOption.IGNORE_CASE).containsMatchIn(child.rawPath))
                        if (queue.size < 12 && child !in read && child !in queue) queue.add(child) else limited = true
                }
            }
            if (queue.isNotEmpty()) limited = true
            return pages.toList()
        }
        suspend fun verify(m: NearbyMarket, retailer: LiveRetailer, page: URI, linkAddressVerified: Boolean): Branch? {
            if (retailer == LiveRetailer.KAUFLAND) {
                val id = "DE"+page.rawPath.substringAfterLast('-').removeSuffix(".html")
                val raw = get("https://filiale.kaufland.de/.klstorebygeo.storeName=$id.json",32768) ?: return null
                val r = runCatching { JSONObject(raw) }.getOrNull() ?: return null
                val address = listOf("sn","pc","t").joinToString(" ") { r.optString(it) }
                return Branch(retailer,id,page.toString(),address).takeIf { r.optString("n")==id && matches(m,address) }
            }
            val html = get(page.toString()) ?: return null
            val doc = Jsoup.parse(html,page.toString())
            if (!canonical(doc,page)) return null
            val path = page.rawPath.trim('/').split('/')
            val address = structuredAddress(doc) ?: doc.select("h1").singleOrNull()?.text() ?: ""
            return when (retailer) {
                LiveRetailer.REWE -> Branch(retailer,path[2],page.toString(),address).takeIf {
                    doc.select("[data-offer-details-deeplink-ww-ident-value]")
                        .map { el -> el.attr("data-offer-details-deeplink-ww-ident-value") }.distinct().singleOrNull() == it.id
                }
                LiveRetailer.NETTO_MD -> Branch(retailer,path.last(),page.toString(),address).takeIf {
                    doc.select(".js-select-button[data-store-id]").singleOrNull()?.attr("data-store-id") == it.id }
                LiveRetailer.LIDL -> {
                    val feedback = doc.select("a[href]").singleOrNull { it.text()=="Gib uns Feedback zur Filiale" }
                    val link = runCatching { URI(feedback?.attr("href") ?: "") }.getOrNull()
                    val code = link?.takeIf { it.scheme=="https" && it.host=="survey2.medallia.eu" }?.rawQuery
                        ?.split('&')?.filter { it.startsWith("TNC=") }?.singleOrNull()?.removePrefix("TNC=")
                        ?.takeIf { it.matches(Regex("[0-9]{3,6}")) } ?: return null
                    Branch(retailer,"DE$code",page.toString(),address)
                }
                LiveRetailer.EDEKA -> Branch(retailer,path[1],page.toString(),
                    address.takeIf { matches(m,it) } ?: m.address.takeIf { linkAddressVerified } ?: return null)
                LiveRetailer.ALDI_NORD -> Branch(retailer,path.last().removeSuffix(".html"),page.toString(),address)
                else -> null
            }?.takeIf { matches(m,it.address) }
        }
        suspend fun aldiSouth(area: NearbyOfferArea): List<Branch> {
            val raw = get("https://api.aldi-sued.de/v2/service-points?latitude=${area.latitude}&longitude=${area.longitude}&radius=${area.radiusKm}&limit=100&offset=0") ?: return emptyList()
            val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
            val rows = root.optJSONArray("data") ?: root.optJSONArray("servicePoints") ?: return emptyList<Branch>().also { limited = true }
            if (rows.length() >= 100) limited = true
            return (0 until rows.length().coerceAtMost(100)).mapNotNull { i ->
                val row = rows.optJSONObject(i) ?: return@mapNotNull null
                val id = (row.optString("servicePointId").ifBlank { row.optString("id") }).takeIf { it.matches(Regex("[A-Z]{1,3}[0-9]{2,6}")) } ?: return@mapNotNull null
                val a = row.optJSONObject("address") ?: return@mapNotNull null
                val street = a.optString("address1").ifBlank {
                    a.optString("streetAddress").ifBlank {
                        listOf(a.optString("street"), a.optString("houseNumber")).joinToString(" ").trim()
                    }
                }
                val zip = a.optString("postalCode").ifBlank { a.optString("zipCode") }
                val city = a.optString("city").ifBlank { a.optString("addressLocality") }
                if (street.isBlank() || !zip.matches(Regex("[0-9]{5}")) || city.isBlank()) return@mapNotNull null
                Branch(LiveRetailer.ALDI_SUED,id,"https://www.aldi-sued.de/", "$street $zip $city")
            }
        }
    }

    suspend fun resolve(area: NearbyOfferArea, markets: List<NearbyMarket>, day: LocalDate, now: Instant,
        http: OfferHttp, prior: Resolution? = null): Resolution {
        val reader = Reader(http)
        val found = prior?.branches.orEmpty().filter { (id, branch) ->
            markets.singleOrNull { it.id==id }?.let { it.retailer==branch.retailer && matches(it,branch.address) } == true
        }.toMutableMap()
        val groups = markets.filterNot { it.id in found }.groupBy { it.retailer }
        val today = now.atZone(ZoneId.of("Europe/Berlin")).toLocalDate()
        val week = day.with(DayOfWeek.MONDAY)
        val current = today.with(DayOfWeek.MONDAY)
        for ((retailer, group) in groups) {
            if (retailer == null) continue
            reader.beginRetailer()
            if (retailer == LiveRetailer.PENNY || retailer == LiveRetailer.ALDI_SUED) {
                val all = if (retailer == LiveRetailer.PENNY) reader.get(pennyUrl,6_291_456)?.let {
                    runCatching { pennyBranches(it) }.getOrElse { reader.limited=true; emptyList() }
                }.orEmpty() else reader.aldiSouth(area)
                group.forEach { m -> all.filter { matches(m,it.address) }.singleOrNull()?.let { found[m.id]=it } }
                continue
            }
            val hints = mutableMapOf<String,MutableSet<URI>>()
            val cardProof = mutableSetOf<Pair<String,URI>>()
            group.forEach { m ->
                m.website?.let { branchUrl(retailer,it) }?.let { hints.getOrPut(m.id){mutableSetOf()}.add(it) }
                if (retailer == LiveRetailer.EDEKA) m.storeRef?.takeIf { it.matches(Regex("[0-9]{4,12}")) }?.let {
                    hints.getOrPut(m.id) { mutableSetOf() }.add(URI("https://www.edeka.de/maerkte/$it/"))
                }
            }
            val origin = origins[retailer] ?: continue
            for (place in group.mapNotNull { city(it,area) }.distinct().take(6)) {
                val index = when (retailer) {
                    LiveRetailer.REWE -> "$origin/marktsuche/$place/"
                    LiveRetailer.LIDL -> "$origin/s/de-DE/filialen/$place/"
                    LiveRetailer.EDEKA -> "$origin/maerkte/ballungsgebiete/$place/"
                    else -> continue
                }
                val html = reader.get(index,4_194_304) ?: continue
                linkedBranches(retailer,html,index,group).forEach { (id,links) ->
                    hints.getOrPut(id){mutableSetOf()}.addAll(links)
                    links.forEach { cardProof.add(id to it) }
                }
            }
            if (group.any { hints[it.id].isNullOrEmpty() } && retailer in setOf(LiveRetailer.NETTO_MD,LiveRetailer.ALDI_NORD,LiveRetailer.KAUFLAND)) {
                val sitemap = reader.sitemaps(retailer)
                group.filter { hints[it.id].isNullOrEmpty() }.forEach { m ->
                    val place = city(m,area) ?: return@forEach
                    val street = m.street?.let(::slug) ?: return@forEach
                    val house = m.house?.let(::slug) ?: return@forEach
                    val candidates = sitemap.filter { p ->
                        val path = p.rawPath
                        val ref = m.storeRef?.removePrefix("DE")?.takeIf { it.matches(Regex("[0-9]{3,10}")) }
                        val sameRef = ref != null && (path.endsWith("-$ref.html") || path.endsWith("/$ref.html") || path.endsWith("/$ref"))
                        sameRef || ((path.contains("/$place/") || path.contains("/$place-") || path.contains("/filialen-$place/"))
                            && (retailer==LiveRetailer.KAUFLAND || path.contains("$street-$house")))
                    }.sortedByDescending { p -> m.storeRef?.removePrefix("DE")?.let { p.rawPath.endsWith("-$it.html") } == true }.take(16)
                    hints.getOrPut(m.id){mutableSetOf()}.addAll(candidates)
                }
            }
            for (m in group) {
                val candidates = hints[m.id].orEmpty()
                val verified = candidates.mapNotNull { reader.verify(m,retailer,it,(m.id to it) in cardProof) }.distinctBy { it.id }
                verified.singleOrNull()?.let { found[m.id]=it }
            }
        }
        val conflicting = found.entries.groupBy { it.value.retailer to it.value.id }.values.filter { it.size > 1 }.flatten().map { it.key }
        conflicting.forEach { found.remove(it) }
        val resolved = markets.map { m -> found[m.id]?.let { m.copy(officialId=it.id,officialPage=it.page) } ?: m }
        val candidates = found.entries.mapNotNull { (marketId,b) ->
            val region = if (week==current) b.region else if (week==current.plusWeeks(1)) b.nextRegion else null
            profile(b,region,week,now)?.takeIf { it.supportsDay(day,now) }?.let { NearbyOfferSource(it,setOf(marketId)) }
        }.groupBy { it.profile.scope(day) }.values.mapNotNull { rows ->
            // One publication for the same selling region, not duplicate offers for every branch.
            if (rows.map { it.profile.endpoint }.distinct().size != 1) null
            else NearbyOfferSource(rows.first().profile,rows.flatMap { it.marketIds }.toSet())
        }
        // The published flyer is chain-level. Use one scope for all directory-confirmed branches,
        // never bind its tiles to individual branches or treat it as a product catalogue.
        val schwarzMarkets = resolved.filter { m ->
            m.retailer == LiveRetailer.NETTO_SCHWARZ && found[m.id]?.let { b ->
                b.retailer == m.retailer && b.page == "https://netto.de/marktsuche/" && matches(m,b.address)
            } == true
        }.map { it.id }.toSet()
        val schwarz = nettoSchwarzProfile(day, now)?.takeIf { schwarzMarkets.isNotEmpty() }?.let {
            NearbyOfferSource(it, schwarzMarkets)
        }
        return Resolution(resolved,candidates + listOfNotNull(schwarz),reader.limited,found.toMap())
    }

    internal fun nettoSchwarzProfile(day: LocalDate, now: Instant): ReviewedOfferSources.Profile? {
        val id = "dyn-netto-schwarz-national"
        val endpoint = URI("https://netto.de/angebote/")
        val start = LocalDate.of(2026,12,5)
        val until = LocalDate.of(2027,2,15)
        val fingerprint = MessageDigest.getInstance("SHA-256").digest("C21:$id:$endpoint".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return ReviewedOfferSources.Profile(id,"Netto Schwarz · veröffentlichte Angebotsauswahl",
            LiveRetailer.NETTO_SCHWARZ,null,null,start,until,Instant.parse("2026-12-05T00:00:00Z"),
            PublishedOfferHttpSource.Format.NETTO_SCHWARZ_NATIONAL_HTML,endpoint,null,null,id,
            "PUBLIC_SOURCE $endpoint · https://netto.de/marktsuche/ · Filialgeltung nicht bestätigt",
            fingerprint,setOf("netto.de"),false,600,false,null).takeIf { it.supportsDay(day,now) }
    }

    private fun profile(b: Branch, region: String?, week: LocalDate, now: Instant): ReviewedOfferSources.Profile? {
        val format = when (b.retailer) {
            LiveRetailer.PENNY -> PublishedOfferHttpSource.Format.PENNY_REGION
            LiveRetailer.REWE -> PublishedOfferHttpSource.Format.REWE_MARKET_HTML
            LiveRetailer.LIDL -> PublishedOfferHttpSource.Format.LIDL_PLUS_MARKET
            LiveRetailer.KAUFLAND -> PublishedOfferHttpSource.Format.KAUFLAND_MARKET_HTML
            LiveRetailer.NETTO_MD -> PublishedOfferHttpSource.Format.NETTO_STORE_HTML
            LiveRetailer.EDEKA -> PublishedOfferHttpSource.Format.EDEKA_MARKET
            else -> return null
        }
        // First-party catalogue identity is not proof of a canonical local flyer page.
        if (b.retailer in setOf(LiveRetailer.LIDL, LiveRetailer.REWE) && branchUrl(b.retailer, b.page) == null) return null
        val isPenny = b.retailer==LiveRetailer.PENNY
        if (b.retailer == LiveRetailer.REWE && week != now.atZone(ZoneId.of("Europe/Berlin")).toLocalDate().with(DayOfWeek.MONDAY)) return null
        if (isPenny && region==null) return null
        val weekCode = "${week.get(IsoFields.WEEK_BASED_YEAR)}-${week.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR).toString().padStart(2,'0')}"
        val endpoint = URI(when (b.retailer) {
            LiveRetailer.PENNY -> "https://www.penny.de/.rest/offers/by-category/$weekCode/top-angebote?region=$region"
            LiveRetailer.LIDL -> "https://offers.lidlplus.com/app/api/v4/DE/${b.id}/offers"
            LiveRetailer.EDEKA -> "https://www.edeka.de/eh/service/eh/offers?marketId=${b.id}&limit=800"
            else -> b.page
        })
        val availability = when (b.retailer) {
            LiveRetailer.LIDL -> URI(b.page)
            LiveRetailer.KAUFLAND -> URI("https://filiale.kaufland.de/.kloffers.storeName=${b.id}.json")
            else -> null
        }
        val sourceId = "dyn-${b.retailer.name.lowercase()}-${if (isPenny) region else b.id}"
        val fingerprint = MessageDigest.getInstance("SHA-256").digest("C17:$sourceId:$endpoint:$availability".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val factory: ((LiveOfferScope,OfferHttp,()->Instant)->AuthorizedOfferSource)? = if (isPenny) { exactScope,http,clock ->
            object : AuthorizedOfferSource {
                override val endpoint: URI = URI("https://www.penny.de/.rest/offers/by-category/$weekCode/top-angebote?region=$region")
                override suspend fun fetch(scope: LiveOfferScope): LiveOfferBatch {
                    require(scope == exactScope && scope.regionId==region && scope.storeId==null && scope.purchaseOn.with(DayOfWeek.MONDAY)==week)
                    val reply = http.execute(OfferHttpRequest(endpoint,headers=mapOf("User-Agent" to PUBLIC_OFFER_AGENT,"Accept" to "application/json")))
                    reply.requireSuccess()
                    require(reply.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()=="application/json")
                    val at=clock()
                    val proof=LiveStoreScopeEvidence(b.id,b.retailer.title,b.address,region,week,pennyUrl,now)
                    val offers=PennyStoreOfferSource.decodeOffers(reply.text,sourceId,at,endpoint.toString(),proof).map {
                        it.copy(storeId=null,storeEvidence=null,regionId=region,applicability=LiveOfferApplicability.REGION_CONFIRMED)
                    }
                    return LiveOfferBatch(sourceId,scope,at,offers)
                }
            }
        } else if (b.retailer == LiveRetailer.EDEKA) { exactScope,http,clock ->
            object : AuthorizedOfferSource {
                override val endpoint = URI("https://www.edeka.de/eh/service/eh/offers?marketId=${b.id}&limit=800")
                override val maximumOffers = 800
                override suspend fun fetch(scope: LiveOfferScope): LiveOfferBatch {
                    require(scope == exactScope)
                    val reply = http.execute(OfferHttpRequest(endpoint, headers = mapOf("User-Agent" to PUBLIC_OFFER_AGENT,
                        "Accept" to "application/json"), maximumResponseBytes = 2_097_152))
                    reply.requireSuccess()
                    require(reply.headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()=="application/json")
                    val at = clock()
                    val root = JSONObject(reply.text)
                    val docs = root.optJSONArray("docs") ?: throw OfferSourceFailure(OfferSourceFailureCode.UNSUPPORTED_SOURCE_SCHEMA)
                    // Non-national offers can only be claimed for the exact ID returned, not inferred from the request.
                    require(docs.length() <= 800)
                    val confirmed = root.optString("marketId") == b.id
                    val national = (0 until docs.length()).mapNotNull { i ->
                        docs.optJSONObject(i)?.takeIf { it.optBoolean("national", true) }?.optString("angebotid")
                    }.toSet()
                    val offers = PublishedOfferDecoders.edeka(reply.text,sourceId,b.id,at,endpoint.toString()).map { offer ->
                        if (!confirmed || offer.sourceProductId in national || offer.applicability != LiveOfferApplicability.STORE_CONFIRMED)
                            offer.copy(storeId=null,storeEvidence=null,applicability=LiveOfferApplicability.UNKNOWN)
                        else offer
                    }
                    return LiveOfferBatch(sourceId,scope,at,offers)
                }
            }
        } else null
        return ReviewedOfferSources.Profile(sourceId,if(isPenny) "PENNY · Verkaufsregion $region" else "${b.retailer.title} · ${b.address}",
            b.retailer,b.id.takeUnless { isPenny },region.takeIf { isPenny },LocalDate.of(2026,12,5),LocalDate.of(2027,2,15),
            Instant.parse("2026-12-05T00:00:00Z"),format,endpoint,availability,
            week.takeIf { isPenny },sourceId,b.page,fingerprint,setOfNotNull(endpoint.host,availability?.host),
            false,600,false,null,factory)
    }
}
