package de.ernaehrung.demo

import de.ernaehrung.demo.data.offers.EdekaMarket
import de.ernaehrung.demo.data.offers.EdekaMarketDirectory
import de.ernaehrung.demo.data.offers.EdekaPricePayload
import de.ernaehrung.demo.data.offers.OfferJson
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class EdekaPriceBridgeTest {
    @Test fun bundledDirectoryHasEveryRequestedGermanMarket() {
        val asset = listOf(File("src/main/assets/easy-shopper-markets.v1.json"),
            File("app/src/main/assets/easy-shopper-markets.v1.json")).first { it.isFile }
        val markets = EdekaMarketDirectory.decode(asset.readText())
        assertEquals((1..205).toSet(), markets.map { it.id }.toSet())
        assertEquals(205, markets.map { it.address }.distinct().size)
        assertEquals(1, markets.count { it.point != null })
        assertEquals(160, markets.single { it.point != null }.id)
    }

    @Test fun checksHouseNumberAndPostcodeRatherThanOnlyCity() {
        val expected = EdekaMarket(1, "Marktkauf Wunstorf", "Hagenburger Str. 20", "31515", "Wunstorf", null)
        val match = mapOf("storeGuid" to "exact", "street" to "Hagenburger Straße 20",
            "zipCode" to "31515", "city" to "Wunstorf")
        assertEquals("exact", EdekaPricePayload.matchMarket(match, expected))
        assertNull(EdekaPricePayload.matchMarket(match + ("street" to "Hagenburger Straße 21"), expected))
        assertNull(EdekaPricePayload.matchMarket(match + ("zipCode" to "31516"), expected))
        assertNull(EdekaPricePayload.matchMarket(match - "street", expected))
    }

    @Test fun rejectsWrongMarketAndWrongBarcode() {
        val reply = OfferJson.read(
            """{"schemaVersion":1,"marketGuid":"west","product":{"name":"Test","gtin":"0123456789012","price":3.99,"currency":"EUR"}}"""
        )
        assertThrows(IllegalArgumentException::class.java) {
            EdekaPricePayload.readProducts(reply, "east", "0123456789012")
        }
        assertThrows(IllegalArgumentException::class.java) {
            EdekaPricePayload.readProducts(reply, "west", "0123456789013")
        }
        assertEquals(399L, EdekaPricePayload.readProducts(reply, "west", "0123456789012").single().priceCents)
    }

    @Test fun missingPriceAndDepositStayUnknownAndFractionalCentsAreRejected() {
        val reply = OfferJson.read(
            """{"schemaVersion":1,"marketGuid":"west","items":[
                {"name":"Missing","currency":"EUR","price":null,"deposit":null},
                {"name":"Fractional","currency":"EUR","price":1.234,"deposit":0.25},
                {"name":"Other currency","currency":"USD","price":2.37},
                {"name":"Explicit zero","currency":"EUR","price":0,"deposit":0}]}"""
        )
        val rows = EdekaPricePayload.readProducts(reply, "west", null)
        assertEquals(listOf(null, null, null, 0L), rows.map { it.priceCents })
        assertEquals(listOf(null, 25L, null, 0L), rows.map { it.depositCents })
    }
}
