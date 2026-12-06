package de.ernaehrung.demo.data.offers

import org.junit.Assert.*
import org.junit.Test

class C19MarketDirectoryResultTest {
    private val area = NearbyOfferArea(52.575, 13.510, "Testgebiet", 1)
    private val retailer = LiveRetailer.REWE
    private fun market(id: String, number: String, distance: Int = 200) =
        NearbyMarket(id, "REWE", retailer, "Beispielstraße", number, "13059", distance)
    private val direct = market("rewe:1234", "19")
    private val branch = DynamicRetailerDirectory.Branch(retailer, "1234",
        "https://www.rewe.de/angebote/test/1234/markt/", "Beispielstr. 19 13059 Berlin")

    private fun official(complete: Boolean = false) =
        C19OfficialMarketDiscovery.Result(listOf(direct), mapOf(direct.id to branch), !complete,
            if (complete) nearbyOfferRetailers else setOf(retailer))

    @Test fun keepsOfficialBranchWhenOsmFails() {
        val result = C19MarketDirectoryResult.merge(area, official(), null)
        assertTrue(result.ready)
        assertTrue(result.limited)
        assertEquals(listOf(direct), result.markets)
        assertEquals(branch, result.branches[direct.id])
    }
    @Test fun completeOfficialDirectoryNeedsNoOsm() {
        val result = C19MarketDirectoryResult.merge(area, official(true), null)
        assertTrue(result.ready)
        assertFalse(result.limited)
    }
    @Test fun partialDirectoryDeduplicatesOnlyVerifiedAddressAndPreservesOtherBranches() {
        val partial = official().copy(successfulRetailers = emptySet())
        val another = market("osm:2", "21")
        val duplicate = market("osm:1", "19")
        val result = C19MarketDirectoryResult.merge(area, partial,
            listOf(duplicate, another, market("osm:3", "25", 1001)))
        assertEquals(setOf(direct.id, another.id), result.markets.map { it.id }.toSet())
    }
    @Test fun keepsOfferOnlyChainsWhileTheyStayOutsideTheCatalogueAllowlist() {
        val noOfficial = C19OfficialMarketDiscovery.Result(emptyList(), emptyMap(), false, emptySet())
        val offerOnly = nearbyOfferRetailers - nearbyCatalogueRetailers
        val groceryStores = offerOnly.map { chain -> market("osm:${chain.name}", "19").copy(retailer = chain) }
        val unknown = market("unknown", "21").copy(retailer = null)
        val result = C19MarketDirectoryResult.merge(area, noOfficial, groceryStores + unknown)
        assertEquals(offerOnly, result.markets.mapNotNull { it.retailer }.toSet())
        assertTrue(result.ready)
        assertTrue(result.limited)
    }
    @Test fun unreachableAndEmptyAreDifferentStates() {
        val failed = C19OfficialMarketDiscovery.Result(emptyList(), emptyMap(), true, emptySet())
        assertFalse(C19MarketDirectoryResult.merge(area, failed, null).ready)
        val empty = C19MarketDirectoryResult.merge(area, failed.copy(limited = false,
            successfulRetailers = nearbyOfferRetailers), null)
        assertTrue(empty.ready)
        assertFalse(empty.limited)
        assertTrue(empty.markets.isEmpty())
    }
}
