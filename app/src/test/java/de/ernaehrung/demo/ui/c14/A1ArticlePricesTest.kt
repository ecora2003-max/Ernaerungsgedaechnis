package de.ernaehrung.demo.ui.c14

import de.ernaehrung.demo.data.local.BaseUnit
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.C14LiveCard
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class A1ArticlePricesTest {
    private val day = LocalDate.of(2026,12,6)
    private val now = Instant.parse("2026-12-06T10:00:00Z")
    private val marketTypes = listOf(LiveRetailer.LIDL, LiveRetailer.REWE, LiveRetailer.EDEKA,
        LiveRetailer.PENNY, LiveRetailer.KAUFLAND, LiveRetailer.NETTO_MD, LiveRetailer.ALDI_NORD)
    private val markets = marketTypes.mapIndexed { i,r ->
        NearbyMarket("market-$i",r.title,r,"Teststraße","${i+1}","12345",100+i*100,officialId="store-$i")
    }
    private fun card(i:Int, cents:Long, title:String="Feta 200 g", promotion:Boolean=false,
                     size:Long?=200_000, deposit:Long?=0): C14LiveCard {
        val market=markets[i]
        val retailer=requireNotNull(market.retailer)
        val promotionKind=if(promotion)LiveOfferKind.PROMOTION else LiveOfferKind.REGULAR
        val offer=LiveOffer("offer-$i-$cents","fixture",retailer,title,null,null,cents,deposit,
            size,size?.let{OfferMassUnit.GRAM},size?.let{OfferQuantityBasis.NET},promotionKind,
            day,day,now,now,market.officialId,null,null,LiveOfferApplicability.STORE_CONFIRMED,
            null,true,"https://example.test/price")
        return C14LiveCard(offer,LiveOfferScope(retailer,market.officialId,null,null,day),null)
    }
    private fun prices(row:C14Row?, cards:List<C14LiveCard>):List<A1MarketPrice> {
        val links=cards.associateWith { c -> markets.filter{it.retailer==c.offer.retailer} }
        return a1ArticleMarketPrices(row,cards,markets,links,emptyList())
    }

    @Test fun allNearbyMarketsAreSortedWithMissingLastAndThreeInitiallyVisible() {
        val available=listOf(card(0,199),card(1,279),card(3,149,promotion=true),card(5,219,promotion=true))
        val ranked=prices(null,available)
        assertEquals(7,ranked.size)
        assertEquals(listOf(149L,199L,219L,279L,null,null,null),ranked.map{it.cents})
        assertEquals(listOf(LiveRetailer.PENNY,LiveRetailer.LIDL,LiveRetailer.NETTO_MD),
            a1VisibleMarketPrices(ranked,false).map{it.market.retailer})
        assertEquals(ranked,a1VisibleMarketPrices(ranked,true))
        assertTrue(ranked[0].promotion)
        assertFalse(ranked[1].promotion)
        assertTrue(ranked[2].promotion)
        assertTrue(ranked.takeLast(3).all{it.card==null})
    }

    @Test fun estimatesCompareWholePackNeedsButNeverBecomeConfirmedQuotes() {
        val row=C14Row("feta",null,"Feta",BaseUnit.GRAM,400_000,false,emptyList())
        val available=listOf(card(0,199,size=200_000),card(1,249,size=400_000),
            card(3,99,promotion=true,size=100_000),card(2,89,size=null),
            card(4,70,deposit=null))
        val ranked=prices(row,available)
        assertEquals(listOf(249L,396L,398L,70L,89L,null,null),ranked.map{it.cents})
        assertEquals(listOf(1L,4L,2L),ranked.take(3).map{it.packCount})
        assertTrue(ranked.take(3).all{it.wholeNeed && !it.confirmed})
        assertTrue(ranked.drop(3).none{it.wholeNeed})
    }

    @Test fun exactAttributeMatchingKeepsBioSizeBrandAndQuantity() {
        assertTrue(a1MatchesArticle("Bio Eier M",null,card(0,329,"Frische Bio-Eier Größe M 10 Stück")))
        assertFalse(a1MatchesArticle("Bio Eier M",null,card(0,229,"Eier Größe M 10 Stück")))
        assertFalse(a1MatchesArticle("Bio Eier M",null,card(0,229,"Bio Eier Größe L 10 Stück")))
        assertTrue(a1MatchesArticle("Patros Bio Feta 130g",null,card(0,229,"Patros Bio Feta 130 g")))
        assertFalse(a1MatchesArticle("Patros Bio Feta 130g",null,card(0,229,"Patros Bio Feta 150 g")))
        assertTrue(a1MatchesArticle("Spagetti",null,card(0,89,"Spaghetti 500g")))
        assertFalse(a1MatchesArticle("Feta",null,card(0,89,"Hirtenkäse 200g")))
    }

    @Test fun emptyOrSmallDirectoryNeverShowsInventedPricesOrExtraRows() {
        val small=markets.take(2)
        val ranked=a1ArticleMarketPrices(null,emptyList(),small,emptyMap(),emptyList())
        assertEquals(2,a1VisibleMarketPrices(ranked,false).size)
        assertTrue(ranked.all{it.cents==null})
        assertTrue(a1ArticleMarketPrices(null,emptyList(),emptyList(),emptyMap(),emptyList()).isEmpty())
    }
}
