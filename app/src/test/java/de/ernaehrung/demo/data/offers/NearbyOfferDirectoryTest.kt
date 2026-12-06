package de.ernaehrung.demo.data.offers

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
class NearbyOfferDirectoryTest {
    private val area = NearbyOfferArea.rounded(52.5001, 13.3501, "Suchort", 5)
    private val now = Instant.parse("2026-12-05T12:00:00Z")
    private val day = LocalDate.parse("2026-12-05")

    @Test fun directoryIsNotAChainWhitelistAndReturnsOnlyInRadius() {
        val result = NearbyOfferDirectory.parse("""
            {"elements":[
              {"type":"node","id":1,"lat":52.501,"lon":13.35,"tags":{"name":"Unabhängiger Markt"}},
              {"type":"node","id":2,"lat":53.5,"lon":13.35,"tags":{"name":"Zu weit"}},
              {"type":"way","id":3,"center":{"lat":52.502,"lon":13.35},"tags":{"name":"ALDI Nord","addr:street":"Teststraße","addr:housenumber":"4","addr:postcode":"10781"}},
              {"type":"node","id":4,"lat":52.502,"lon":13.35,"tags":{"name":"ALDI Nord","addr:street":"Teststr.","addr:housenumber":"4","addr:postcode":"10781"}}
            ]}
        """.trimIndent(), area)
        assertEquals(2, result.size)
        assertEquals("Unabhängiger Markt", result.first().name)
        assertNull(result.first().retailer)
        assertEquals(LiveRetailer.ALDI_NORD, result.last().retailer)
    }

    @Test fun unknownBranchDoesNotInheritAnApprovedBranchProfile() {
        val profiles = ReviewedOfferSources.bundled(ApplicationProvider.getApplicationContext<Context>()).profiles
        val markets = listOf(
            NearbyMarket("penny-other", "PENNY", LiveRetailer.PENNY, "Andere Straße", "74", "10781", 20),
            NearbyMarket("penny-reviewed", "PENNY", LiveRetailer.PENNY, "Winterfeldtstraße", "74", "10781", 600),
            NearbyMarket("aldi", "ALDI Nord", LiveRetailer.ALDI_NORD, "Andere Straße", "2", "10781", 60),
            NearbyMarket("rewe", "REWE", LiveRetailer.REWE, "Leipziger Platz", "12", "10117", 1200)
        )
        val selected = NearbyOfferDirectory.sources(markets, profiles, day, now)
        assertEquals(setOf("penny-4030085-top-angebote", "aldi-nord-public-week"), selected.map { it.profile.id }.toSet())
        assertEquals(setOf("penny-reviewed"), selected.single { !it.chainLevel }.marketIds)
        assertEquals(setOf("aldi"), selected.single { it.chainLevel }.marketIds)
    }

    @Test fun partialDirectoryCannotMasqueradeAsEmptyResult() {
        assertTrue(runCatching { NearbyOfferDirectory.parse("""{"remark":"timeout","elements":[]}""", area) }.isFailure)
    }
}
