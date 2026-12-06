package de.ernaehrung.demo.ui.c14

import de.ernaehrung.demo.data.local.BaseUnit
import de.ernaehrung.demo.data.local.Money
import de.ernaehrung.demo.data.local.PackCalculation
import de.ernaehrung.demo.data.offers.LiveOffer
import de.ernaehrung.demo.data.offers.LiveOfferApplicability
import de.ernaehrung.demo.data.offers.LiveOfferKind
import de.ernaehrung.demo.data.offers.LiveOfferScope
import de.ernaehrung.demo.data.offers.LiveRetailer
import de.ernaehrung.demo.data.offers.LiveStoreScopeEvidence
import de.ernaehrung.demo.data.offers.NearbyMarket
import de.ernaehrung.demo.data.offers.NearbyOfferArea
import de.ernaehrung.demo.data.offers.NearbyOfferCoverage
import de.ernaehrung.demo.data.offers.NearbyOfferSource
import de.ernaehrung.demo.data.offers.OfferMassUnit
import de.ernaehrung.demo.data.offers.OfferQuantityBasis
import de.ernaehrung.demo.data.offers.PublishedOfferHttpSource
import de.ernaehrung.demo.data.offers.ReviewedOfferSources
import de.ernaehrung.demo.ui.C14LiveCard
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class C18PriceModelTest {
    private val day = LocalDate.of(2026, 12, 5)
    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val rewe = C18PriceMarket(LiveRetailer.REWE, "11", "REWE · Teststr. 1", 350)
    private val lidl = C18PriceMarket(LiveRetailer.LIDL, "11", "Lidl · Teststr. 2", 700)
    private val otherRewe = C18PriceMarket(LiveRetailer.REWE, "22", "REWE · Schillerstr. 1", 1000)
    private val pasta = row("pasta")
    private val milk = row("milk")
    private val rice = row("rice")

    @Test fun excludesUnsupportedAndUnconfirmedBranchQuotes() {
        val confirmed = quote(rewe, pasta, 120).quote
        val chainOnly = confirmed.copy(liveCard = confirmed.liveCard!!.let {
            it.copy(offer = it.offer.copy(applicability = LiveOfferApplicability.CHAIN_REPORTED))
        })
        val noDeposit = confirmed.copy(liveCard = confirmed.liveCard!!.let {
            it.copy(offer = it.offer.copy(depositCents = null))
        })
        val unsupported = quote(C18PriceMarket(LiveRetailer.EDEKA, "11", "EDEKA", 12), pasta, 50).quote
        val osmHintOnly = NearbyMarket("osm-1", "REWE", LiveRetailer.REWE, "Teststr.", "1", "12345", 15,
            storeRef = rewe.storeId)
        val confirmedNearby = osmHintOnly.copy(id = "osm-2", officialId = rewe.storeId, distanceMeters = 350)

        val results = c18MarketQuotes(listOf(confirmed, chainOnly, unsupported, noDeposit, confirmed.copy(liveCard = null)),
            listOf(osmHintOnly, confirmedNearby))

        assertEquals(confirmed, results.single().quote)
        assertEquals(rewe.key, results.single().market.key)
        assertEquals(Integer.valueOf(350), results.single().market.distanceMeters)
        assertTrue(c18MarketQuotes(listOf(confirmed), listOf(osmHintOnly)).isEmpty())
        assertTrue(c18MarketQuotes(listOf(confirmed), emptyList()).isEmpty())
        assertTrue(c18MarketQuotes(listOf(confirmed), listOf(confirmedNearby, confirmedNearby.copy(id = "other"))).isEmpty())
    }

    @Test fun exactEdekaPromotionCanJoinBasketWithoutARegularCatalogue() {
        val edeka = C18PriceMarket(LiveRetailer.EDEKA, "23", "EDEKA · Marktstr. 2", 250)
        val nearby = nearby(edeka)
        val regular = quote(edeka, pasta, 150).quote
        val card = requireNotNull(regular.liveCard)
        val promotion = regular.copy(liveCard = card.copy(offer = card.offer.copy(kind = LiveOfferKind.PROMOTION)))

        assertTrue(c18PriceRetailerEligible(LiveRetailer.EDEKA))
        assertFalse(c18PriceRetailerEligible(LiveRetailer.KNUSPR))
        assertEquals(listOf(nearby), c20OfferMarkets(requireNotNull(promotion.liveCard), listOf(nearby), null))
        assertTrue(c20OfferMarkets(card, listOf(nearby), null).isEmpty())
        val eligible = c18MarketQuotes(listOf(regular, promotion), listOf(nearby))
        assertEquals(promotion, eligible.single().quote)
        assertEquals(150L, c18PriceBaskets(listOf(pasta), eligible, false).single().total)
    }

    @Test fun regionalPromotionUsesLoadedProfileAndItsLinkedMarketsOnly() {
        val penny = C18PriceMarket(LiveRetailer.PENNY, "23", "PENNY · Marktstr. 2", 250)
        val linked = nearby(penny)
        val another = linked.copy(id = "other-market", officialId = "24")
        val markets = listOf(linked, another, nearby(rewe))
        val base = quote(penny, pasta, 99)
        val card = requireNotNull(base.quote.liveCard).let {
            it.copy(scope = it.scope.copy(storeId = null, regionId = "PENNY-REGION"), offer = it.offer.copy(
                kind = LiveOfferKind.PROMOTION, storeId = null, regionId = "PENNY-REGION",
                storeEvidence = null, applicability = LiveOfferApplicability.REGION_CONFIRMED))
        }
        val coverage = coverage(card, markets, linked.id)

        assertEquals(listOf(linked), c20OfferMarkets(card, markets, coverage))
        assertTrue(c20OfferMarkets(card.copy(offer = card.offer.copy(sourceId = "other-source")), markets, coverage).isEmpty())
        assertTrue(c20OfferMarkets(card, markets, coverage.copy(loadedSourceIds = emptySet())).isEmpty())
        assertTrue(c20OfferMarkets(card, markets, coverage.copy(day = day.plusDays(1))).isEmpty())
        val wrongRegion = card.copy(offer = card.offer.copy(regionId = "OTHER-REGION"))
        assertTrue(c20OfferMarkets(wrongRegion, markets, coverage).isEmpty())
        val expired = card.copy(offer = card.offer.copy(validFrom = day.minusDays(2), validUntil = day.minusDays(1)))
        assertTrue(c20OfferMarkets(expired, markets, coverage).isEmpty())
        assertTrue(c18MarketQuotes(listOf(base.quote.copy(liveCard = card)), markets).isEmpty())
        assertTrue(c18PriceBaskets(listOf(pasta), listOf(base.copy(quote = base.quote.copy(liveCard = card))), false).isEmpty())
    }

    @Test fun chainAndUnconfirmedPublicationsRemainDisplayOnly() {
        val aldi = C18PriceMarket(LiveRetailer.ALDI_NORD, "23", "ALDI Nord · Marktstr. 2", 400)
        val edeka = C18PriceMarket(LiveRetailer.EDEKA, "23", "EDEKA · Marktstr. 2", 250)
        val markets = listOf(nearby(aldi).copy(officialId = null), nearby(edeka))
        val chain = requireNotNull(quote(aldi, pasta, 90).quote.liveCard).let {
            it.copy(scope = it.scope.copy(storeId = null), offer = it.offer.copy(kind = LiveOfferKind.PROMOTION,
                storeId = null, storeEvidence = null, applicability = LiveOfferApplicability.CHAIN_REPORTED))
        }
        val unknown = requireNotNull(quote(edeka, pasta, 89).quote.liveCard).let {
            it.copy(offer = it.offer.copy(kind = LiveOfferKind.PROMOTION, storeId = null, storeEvidence = null,
                applicability = LiveOfferApplicability.UNKNOWN))
        }
        for ((card, market) in listOf(chain to markets[0], unknown to markets[1])) {
            val coverage = coverage(card, markets, market.id)
            assertEquals(listOf(market), c20OfferMarkets(card, markets, coverage))
            assertTrue(c20OfferMarkets(card, markets, null).isEmpty())
            assertTrue(c20OfferMarkets(card, markets, coverage.copy(sources = coverage.sources + coverage.sources)).isEmpty())
            assertNull(c18PriceMarket(card, markets))
        }
    }

    @Test fun nettoSchwarzPublicationAppPricesAndBranchClaimsNeverEnterBasket() {
        val market = C18PriceMarket(LiveRetailer.NETTO_SCHWARZ, "6190", "Netto Schwarz · Marktstr. 2", 250)
        val nearby = nearby(market)
        val base = quote(market,pasta,89)
        val card = requireNotNull(base.quote.liveCard)
        val promotion = card.copy(offer=card.offer.copy(kind=LiveOfferKind.PROMOTION))
        // Even a synthetic exact claim from this offer-only adapter cannot establish a branch price.
        assertNull(c18PriceMarket(promotion,listOf(nearby)))
        assertTrue(c18MarketQuotes(listOf(base.quote.copy(liveCard=promotion)),listOf(nearby)).isEmpty())
        val published = card.copy(scope=card.scope.copy(storeId=null), offer=card.offer.copy(
            kind=LiveOfferKind.PROMOTION,storeId=null,storeEvidence=null,
            applicability=LiveOfferApplicability.CHAIN_REPORTED,merchandiseCents=null,
            conditionsConfirmed=false,priceDetails=de.ernaehrung.demo.data.offers.LivePriceDetails(appCents=89)))
        assertEquals(listOf(nearby),c20OfferMarkets(published,listOf(nearby),coverage(published,listOf(nearby),nearby.id)))
        assertNull(c18PriceMarket(published,listOf(nearby)))
    }

    @Test fun completeMarketsLeadAndSubtotalsDoNotRankIncompleteMarkets() {
        val result = c18PriceBaskets(listOf(pasta, milk), listOf(
            quote(rewe, pasta, 60), quote(lidl, pasta, 10),
            quote(otherRewe, pasta, 200), quote(otherRewe, milk, 100)
        ), false)

        assertEquals(listOf(otherRewe, rewe, lidl), result.map { it.markets.single() })
        assertEquals(listOf(300L, null, null), result.map { it.total })
        assertEquals(listOf(300L, 60L, 10L), result.map { it.subtotal })
        assertEquals(listOf(milk), result.last().missing)
    }

    @Test fun reviewedTargetedPriceCanProvideFactsAbsentFromRawCatalogue() {
        val confirmed = quote(rewe, pasta, 120).quote
        val card = requireNotNull(confirmed.liveCard)
        val catalogueOffer = card.offer.copy(kind = LiveOfferKind.UNKNOWN, validFrom = null, validUntil = null,
            conditionsConfirmed = false, quantityMilli = null, unit = null, quantityBasis = null)
        val reviewed = confirmed.copy(liveCard = card.copy(offer = catalogueOffer,
            scope = card.scope.copy(searchTerm = "pasta")))
        val unscoped = reviewed.copy(liveCard = card.copy(offer = catalogueOffer))
        val nearby = NearbyMarket("osm", "REWE", LiveRetailer.REWE, "Teststr.", "1", "12345", 350,
            officialId = rewe.storeId)

        assertEquals(reviewed, c18MarketQuotes(listOf(reviewed, unscoped), listOf(nearby)).single().quote)
    }

    @Test fun canSplitAcrossTwoVerifiedMarketsEvenWhenTheyHaveTheSameNumericId() {
        val offers = listOf(quote(rewe, pasta, 100), quote(rewe, milk, 250), quote(lidl, milk, 80))

        val one = c18PriceBaskets(listOf(pasta, milk), offers, false)
        assertEquals(350L, one.first().total)
        assertEquals(listOf(rewe), one.first().markets)
        val two = c18PriceBaskets(listOf(pasta, milk), offers.reversed(), false, maxMarkets = 2)
        assertEquals(180L, two.first().total)
        assertEquals(listOf(rewe, lidl), two.first().markets)
        assertEquals(listOf(rewe, lidl), two.first().quotes.map { it.market })
        assertEquals(Integer.valueOf(700), two.first().distanceMeters)
    }

    @Test fun complementingThreeMarketsCanOnlyProducePartialOptions() {
        val result = c18PriceBaskets(listOf(pasta, milk, rice), listOf(
            quote(rewe, pasta, 100), quote(lidl, milk, 80), quote(otherRewe, rice, 100)
        ), false, maxMarkets = 2)

        assertEquals(2, result.first().markets.size)
        assertEquals(2, result.first().quotes.size)
        assertTrue(result.all { it.markets.size <= 2 && it.total == null })
    }

    @Test fun unknownDemandStaleQuantityAndOverflowDoNotBecomeATotal() {
        val quotes = listOf(quote(rewe, pasta, Money.MAX_CENTS), quote(rewe, milk, 1))
        val overflow = c18PriceBaskets(listOf(pasta, milk), quotes, false).single()
        assertTrue(overflow.missing.isEmpty())
        assertNull(overflow.subtotal)
        assertNull(overflow.total)

        val unresolved = c18PriceBaskets(listOf(pasta), quotes, true).single()
        assertEquals(Money.MAX_CENTS, unresolved.subtotal)
        assertNull(unresolved.total)

        val changed = c18PriceBaskets(listOf(pasta.copy(amount = pasta.amount + 1), milk), quotes, false).single()
        assertEquals(listOf(pasta.key), changed.missing.map { it.key })
        assertEquals(1L, changed.subtotal)
        assertNull(changed.total)
    }

    @Test fun distanceSortNeverPromotesAnIncompleteMarketPastACompleteOne() {
        val rows = listOf(pasta, milk)
        val quotes = listOf(quote(rewe, pasta, 100), quote(lidl, pasta, 50), quote(lidl, milk, 50),
            quote(otherRewe, pasta, 10), quote(otherRewe, milk, 10))

        assertEquals(listOf(otherRewe, lidl, rewe),
            c18PriceBaskets(rows, quotes, false).map { it.markets.single() })
        assertEquals(listOf(lidl, otherRewe, rewe),
            c18PriceBaskets(rows, quotes, false, sort = C18PriceSort.DISTANCE).map { it.markets.single() })
    }

    private fun row(name: String) = C14Row(name, "version-$name", name, BaseUnit.GRAM, 100_000,
        openAmountUnknown = false, entries = emptyList())

    private fun nearby(market: C18PriceMarket) = NearbyMarket("osm:${market.retailer.name}:${market.storeId}",
        market.retailer.title, market.retailer, "Marktstr.", "2", "12345", requireNotNull(market.distanceMeters),
        officialId = market.storeId)

    private fun coverage(card: C14LiveCard, markets: List<NearbyMarket>, marketId: String): NearbyOfferCoverage {
        val scope = card.scope
        val format = when (scope.retailer) {
            LiveRetailer.PENNY -> PublishedOfferHttpSource.Format.PENNY_REGION
            LiveRetailer.ALDI_NORD -> PublishedOfferHttpSource.Format.ALDI_NORD_CURRENT_DATA
            LiveRetailer.NETTO_SCHWARZ -> PublishedOfferHttpSource.Format.NETTO_SCHWARZ_NATIONAL_HTML
            else -> PublishedOfferHttpSource.Format.EDEKA_MARKET
        }
        val profile = ReviewedOfferSources.Profile("profile", scope.retailer.title, scope.retailer, scope.storeId,
            scope.regionId, day.minusDays(1), day.plusDays(1), now, format, URI("https://example.test/price"),
            null, null, card.offer.sourceId, "fixture", "a".repeat(64), setOf("example.test"), false, 600, false, null)
        return NearbyOfferCoverage(NearbyOfferArea.rounded(52.5, 13.4, "Berlin", 5), day, markets,
            listOf(NearbyOfferSource(profile, setOf(marketId))), setOf(profile.id), directoryReady = true, checkedAt = now)
    }

    private fun quote(market: C18PriceMarket, row: C14Row, cents: Long): C18MarketQuote {
        val id = "${market.retailer.name}:${market.storeId}:${row.key}"
        val offer = LiveOffer(id, "fixture", market.retailer, row.name, null, null, cents, 0, row.amount,
            OfferMassUnit.GRAM, OfferQuantityBasis.NET, LiveOfferKind.REGULAR, day, day, now, now,
            market.storeId, null, null, LiveOfferApplicability.STORE_CONFIRMED, null, true,
            "https://example.test/price", storeEvidence = LiveStoreScopeEvidence(market.storeId, market.retailer.title,
                market.label.substringAfter(" · "), null, null, "https://example.test/store", now))
        val card = C14LiveCard(offer, LiveOfferScope(market.retailer, market.storeId, null, null, day), row.versionId)
        return C18MarketQuote(market, C14Quote(row.key, row, market.label, PackCalculation(1, row.amount, 0, cents),
            cents, row.amount, "Regulärer Preis", day.toString(), id, "", liveCard = card))
    }
}
