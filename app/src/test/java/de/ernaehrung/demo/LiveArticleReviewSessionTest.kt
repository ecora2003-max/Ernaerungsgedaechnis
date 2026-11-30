package de.ernaehrung.demo

import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.offers.*
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

/** Synthetic signatures here test the independent registry orchestration.
 * The separate Android case must use the real credential UI and Keystore. */
class LiveArticleReviewSessionTest {
    private var clock = Instant.parse("2026-11-17T12:00:00Z")
    private var monotonic = 1000L
    private var permitted = true
    private val day = LocalDate.parse("2026-11-17")
    private val scope = LiveOfferScope(LiveRetailer.PENNY, "9999001", null, null, day)
    private val grant = LiveSourceGrant("synthetic", LiveRetailer.PENNY, "synthetic-independent-source",
        day, day, setOf("feed.example.test"), false, 600, scope)
    private val verifier = OfferArticleProofVerifier { proof, at -> proof.signature == "synthetic-signed" &&
        proof.issuedAt <= at && at - proof.issuedAt <= 30_000 }
    private fun session() = LiveArticleReviewSession({ _, _, g -> permitted && g == grant }, verifier, { clock }, { monotonic })
    private fun version(id: String = "v1", product: String = "p1", revision: Int = 1) = ProductVersionEntity(
        id = id, productId = product, revision = revision, name = "Eigener geprüfter Reis", brand = "Eigenmarke",
        category = "Lebensmittel", barcode = "12345678", baseUnit = BaseUnit.GRAM,
        packageAmount = 500_000, nutritionBasis = 100_000, energyKcal = null, proteinGrams = null, fatGrams = null, carbsGrams = null,
        source = Source.USER, sourceDetail = null, quality = Quality.CONFIRMED,
        recordedAt = clock.minusSeconds(3600).toEpochMilli(), changeReason = "Synthetische unabhängige Testfassung")
    private fun offer(id: String = "a", price: Long? = 199) = LiveOffer("synthetic:$id", "synthetic", LiveRetailer.PENNY,
        "Ungeprüfter Quellenname", id, null, price, null, null, null, null, LiveOfferKind.PROMOTION,
        null, null, null, clock, scope.storeId, null, null, LiveOfferApplicability.STORE_CONFIRMED, null, false,
        "https://feed.example.test/offers")
    private fun draft(id: String = "v1", count: Long = 1) = LiveArticleReviewDraft(id, "Reis roh ungesüßt", 500, count,
        "NET", null, day, day, emptyMap(), true, true, true)
    private fun proof(c: LiveArticleReviewSession.Challenge) = OfferArticleProof(c.id, c.digest, c.nonce, clock.toEpochMilli(), "synthetic-signed")
    private fun approve(s: LiveArticleReviewSession, o: LiveOffer, d: LiveArticleReviewDraft, vs: List<ProductVersionEntity>) {
        val c = s.prepare(o, scope, grant, d, vs); s.accept(c.id, proof(c), vs)
    }
    private fun refused(action: () -> Unit) { assertTrue(runCatching(action).isFailure) }

    @Test fun authenticatedSessionConnectsExactProductPackagesPricesAndKnownShoppingNeedWithoutChangingRawUnknowns() {
        val s = session(); val vs = listOf(version()); val a = offer(); val b = offer("b", 299)
        assertNull(s.compare(a, scope, b, scope, vs).rateOrder)
        approve(s, a, draft(), vs); approve(s, b, draft(count = 2), vs)
        assertTrue(s.compare(a, scope, b, scope, vs).rateOrder!! > 0)
        val need = ShoppingNeed("v1", "Eigener Reis", BaseUnit.GRAM, 1_250_000, 1)
        assertEquals(PackCalculation(2, 2_000_000, 750_000, 598), s.previewNeed(b, scope, need, vs)?.packs)
        assertNull(a.quantityMilli); assertNull(a.validUntil); assertNull(b.checkoutCents)
        assertNull(s.previewNeed(b, scope, need.copy(versionId = "different"), vs))
        assertNull(s.previewNeed(b, scope, need.copy(unit = BaseUnit.MILLILITRE), vs))
        assertNull(session().reviewed(a, scope, vs)) // Process/session restart is fail-closed.
        clock = clock.plusSeconds(60)
        assertNotNull(s.reviewed(a, scope, vs)) // An accepted signature is checked at its original confirmation.
    }

    @Test fun twoReviewedOffersQuoteTheSameKnownNeedInSelectionOrderEvenWhenTheCheaperRateCostsMore() {
        val session = session()
        val versions = listOf(version())
        val small = offer("single", 149)
        val large = offer("double", 249).copy(depositCents = 25)
        val need = ShoppingNeed("v1", "Reis", BaseUnit.GRAM, 300_000, 1)
        approve(session, small, draft(), versions)
        assertNull(session.previewComparedNeed(small, scope, large, scope, need, versions))
        approve(session, large, draft(count = 2).copy(depositForWholeOfferConfirmed = true), versions)
        assertTrue(requireNotNull(session.compare(small, scope, large, scope, versions).rateOrder) > 0)
        val one = LiveNeedQuote(PackCalculation(1, 500_000, 200_000, 149), null, null)
        val two = LiveNeedQuote(PackCalculation(1, 1_000_000, 700_000, 249), 25, 274)
        assertEquals(one to two, session.previewComparedNeed(small, scope, large, scope, need, versions))
        assertEquals(two to one, session.previewComparedNeed(large, scope, small, scope, need, versions))
        assertNull(session.previewComparedNeed(small, scope, small, scope, need, versions))
        assertNull(session.previewComparedNeed(small, scope, large, scope.copy(storeId = "other"), need, versions))
        assertNull(session.previewComparedNeed(small, scope, large, scope, need.copy(knownMissing = 0), versions))
        session.forget(small, scope, grant)
        assertNull(session.previewComparedNeed(large, scope, small, scope, need, versions))
    }

    @Test fun independentlyComparableVariantsCannotCoverAnotherCatalogVersionsNeed() {
        val session = session()
        val versions = listOf(version(), version("other", "p2"))
        val first = offer()
        val second = offer("b", 100)
        val facts = LiveArticleReviewSession.criticalAttributes.associateWith { "individuell geprüft" }
        approve(session, first, draft().copy(attributes = facts), versions)
        approve(session, second, draft("other").copy(attributes = facts), versions)
        assertNotNull(session.compare(first, scope, second, scope, versions).rateOrder)
        for (version in versions) {
            val need = ShoppingNeed(version.id, "Reis", BaseUnit.GRAM, 300_000, 0)
            assertNull(session.previewComparedNeed(first, scope, second, scope, need, versions))
            assertNull(session.previewComparedNeed(second, scope, first, scope, need, versions))
        }
        approve(session, second, draft().copy(basis = "DRAINED", attributes = facts), versions)
        val need = ShoppingNeed("v1", "Reis", BaseUnit.GRAM, 300_000, 0)
        assertNotNull(session.previewNeed(second, scope, need, versions))
        assertNull(session.previewComparedNeed(first, scope, second, scope, need, versions))
    }

    @Test fun refreshSourceRevocationOrCurrentCatalogRevisionInvalidatesPricesBeforeComparisonAndNeedPreview() {
        val s = session(); val v = version(); val a = offer(); val b = offer("b", 0); val vs = listOf(v)
        approve(s, a, draft(), vs); approve(s, b, draft(), vs)
        assertTrue(s.compare(a, scope, b, scope, vs).rateOrder!! > 0)
        assertNull(s.reviewed(a.copy(merchandiseCents = 201), scope, vs))
        assertNull(s.reviewed(a, scope, vs + version("v2", revision = 2)))
        permitted = false
        assertNull(s.reviewed(a, scope, vs)); assertNull(s.compare(a, scope, b, scope, vs).rateOrder)
        assertNull(s.previewNeed(a, scope, ShoppingNeed("v1", "Reis", BaseUnit.GRAM, 100_000, 0), vs))
    }

    @Test fun grossPackageRatesRemainComparableButOnlyConfirmedFoodContentsCoverTheNeed() {
        val session = session()
        val versions = listOf(version().copy(packageAmount = null))
        val need = ShoppingNeed("v1", "Eigener Reis", BaseUnit.GRAM, 650_000, 0)
        val gross = offer("gross", 199).copy(quantityMilli = 500_000, unit = OfferMassUnit.GRAM,
            quantityBasis = OfferQuantityBasis.GROSS)
        val otherGross = gross.copy(id = "synthetic:other", sourceProductId = "other", merchandiseCents = 250)
        val grossDraft = draft().copy(basis = "GROSS")
        approve(session, gross, grossDraft, versions)
        approve(session, otherGross, grossDraft, versions)
        val comparison = session.compare(gross, scope, otherGross, scope, versions)
        assertTrue(requireNotNull(comparison.rateOrder) < 0)
        assertEquals("GROSS", comparison.targetRate?.quantityBasis)
        assertNull(session.previewNeed(gross, scope, need, versions))

        val drained = offer("drained", 199).copy(quantityMilli = 300_000, unit = OfferMassUnit.GRAM,
            quantityBasis = OfferQuantityBasis.DRAINED)
        approve(session, drained, draft().copy(amountPerPack = 300, basis = "DRAINED"), versions)
        assertNull(session.compare(gross, scope, drained, scope, versions).rateOrder)
        assertEquals(PackCalculation(3, 900_000, 250_000, 597), session.previewNeed(drained, scope, need, versions)?.packs)
        assertNull(session.previewNeed(gross, scope, need, versions))
    }

    @Test fun depositNeedsItsOwnSignedWholeOfferBasisAndAppliesOncePerPurchasedBundle() {
        val s = session(); val vs = listOf(version())
        val row = offer(price = 159).copy(depositCents = 25)
        val need = ShoppingNeed("v1", "Reis", BaseUnit.GRAM, 2_250_000, 1)
        // Each offer contains two 500 g packs. Three offers cover the known need.
        val bundle = draft(count = 2)
        val packs = PackCalculation(3, 3_000_000, 750_000, 477)
        approve(s, row, bundle, vs)
        assertEquals(LiveNeedQuote(packs, null, null), s.previewNeed(row, scope, need, vs))
        val unchecked = s.prepare(row, scope, grant, bundle, vs)
        val confirmed = bundle.copy(depositForWholeOfferConfirmed = true)
        val checked = s.prepare(row, scope, grant, confirmed, vs)
        assertNotEquals(unchecked.digest, checked.digest)
        s.accept(checked.id, proof(checked), vs)
        assertEquals(LiveNeedQuote(packs, 75, 552), s.previewNeed(row, scope, need, vs))
        assertNull(s.previewNeed(row.copy(depositCents = 30), scope, need, vs))
        assertNull(s.previewNeed(row.copy(merchandiseCents = 160), scope, need, vs))
        assertNull(s.previewNeed(row, scope, need, vs + version("new", revision = 2)))
        approve(s, row, bundle, vs)
        assertEquals(LiveNeedQuote(packs, null, null), s.previewNeed(row, scope, need, vs))
        approve(s, row, confirmed, vs)
        permitted = false
        assertNull(s.previewNeed(row, scope, need, vs))
        permitted = true; clock = clock.plusSeconds(86_400)
        assertNull(s.previewNeed(row, scope, need, vs))
    }

    @Test fun exactZeroUnknownAndOutOfRangeAmountsPreserveIndependentMerchandiseAndDeposit() {
        val s = session(); val vs = listOf(version())
        val need = ShoppingNeed("v1", "Reis", BaseUnit.GRAM, 1_000_000, 0)
        val checked = draft().copy(depositForWholeOfferConfirmed = true)
        fun quote(price: Long?, deposit: Long): LiveNeedQuote {
            val row = offer(price = price).copy(depositCents = deposit)
            approve(s, row, checked, vs)
            return requireNotNull(s.previewNeed(row, scope, need, vs))
        }
        refused { s.prepare(offer(), scope, grant, checked, vs) }
        val free = quote(0, 0)
        assertEquals(0L, free.packs.costCents); assertEquals(0L, free.depositCents); assertEquals(0L, free.goodsWithDepositCents)
        val noPrice = quote(null, 25)
        assertNull(noPrice.packs.costCents); assertEquals(50L, noPrice.depositCents); assertNull(noPrice.goodsWithDepositCents)
        val highDeposit = quote(100, Money.MAX_CENTS)
        assertEquals(200L, highDeposit.packs.costCents); assertNull(highDeposit.depositCents); assertNull(highDeposit.goodsWithDepositCents)
        val highGoods = quote(Money.MAX_CENTS, 25)
        assertNull(highGoods.packs.costCents); assertEquals(50L, highGoods.depositCents); assertNull(highGoods.goodsWithDepositCents)
        val highTotal = quote(Money.MAX_CENTS / 2, 1)
        assertEquals(Money.MAX_CENTS, highTotal.packs.costCents); assertEquals(2L, highTotal.depositCents); assertNull(highTotal.goodsWithDepositCents)
        assertEquals(Money.MAX_CENTS, quote(Money.MAX_CENTS / 2 - 1, 1).goodsWithDepositCents)
    }

    @Test fun forgettingAnObservationKeepsOtherPromptsAndANewerSignedObservationWithTheSameId() {
        val session = session()
        val versions = listOf(version())
        val old = offer("a", 199)
        val visible = offer("b", 300)
        approve(session, old, draft(), versions)
        val open = session.prepare(visible, scope, grant, draft(), versions)
        assertTrue(session.forget(old, scope, grant))
        session.accept(open.id, proof(open), versions)
        assertNotNull(session.reviewed(visible, scope, versions))
        val replacement = old.copy(merchandiseCents = 150)
        approve(session, replacement, draft(), versions)
        assertFalse(session.forget(old, scope, grant))
        assertFalse(session.forget(replacement, scope.copy(storeId = "other"), grant))
        assertFalse(session.forget(replacement, scope, grant.copy(evidenceRef = "other")))
        assertNotNull(session.reviewed(replacement, scope, versions))
        val revoked = session.prepare(replacement, scope, grant, draft(), versions)
        assertTrue(session.forget(replacement, scope, grant))
        refused { session.accept(revoked.id, proof(revoked), versions) }
    }

    @Test fun actualProofNonceAndOneShotChallengeCannotBeReplayedAndOldCallbackDoesNotConsumeNewChallenge() {
        val s = session(); val vs = listOf(version()); val a = offer()
        val old = s.prepare(a, scope, grant, draft(), vs)
        val fresh = s.prepare(a, scope, grant, draft(), vs)
        refused { s.accept(old.id, proof(old), vs) }
        s.accept(fresh.id, proof(fresh), vs)
        refused { s.accept(fresh.id, proof(fresh), vs) }
        val invalid = s.prepare(a, scope, grant, draft(), vs)
        refused { s.accept(invalid.id, proof(invalid).copy(nonce = old.nonce), vs) }
        refused { s.accept(invalid.id, proof(invalid), vs) }
        val timeout = s.prepare(a, scope, grant, draft(), vs); monotonic += 300_001
        refused { s.accept(timeout.id, proof(timeout), vs) }
        val changed = s.prepare(a, scope, grant, draft(), vs)
        refused { s.accept(changed.id, proof(changed), listOf(version().copy(brand = "Andere Marke"))) }
    }

    @Test fun manualReviewCannotOverrideKnownQuantityGtinValidityOrInventFutureKnowledgeOrDemoCatalogIdentity() {
        val s = session(); val vs = listOf(version()); val a = offer()
        refused { s.prepare(a.copy(gtin = "87654321"), scope, grant, draft(), vs) }
        refused { s.prepare(a.copy(quantityMilli = 400_000), scope, grant, draft(), vs) }
        refused { s.prepare(a.copy(quantityBasis = OfferQuantityBasis.DRAINED), scope, grant, draft(), vs) }
        refused { s.prepare(a.copy(validUntil = day.minusDays(1)), scope, grant, draft(), vs) }
        refused { s.prepare(a, scope, grant, draft().copy(identityConfirmed = false), vs) }
        refused { s.prepare(a, scope, grant, draft(), listOf(version().copy(source = Source.DEMO))) }
        refused { s.prepare(a, scope, grant, draft(), listOf(version().copy(packageAmount = 500_001))) }
        clock = clock.plusSeconds(86400)
        refused { s.prepare(a, scope, grant, draft(), vs) }
    }

    @Test fun differentVersionsRequireIndependentlyCompleteVariantFactsOnBothSidesRatherThanMatchingSourceNames() {
        val s = session(); val vs = listOf(version(), version("other", "p2")); val a = offer(); val b = offer("b", 299)
        approve(s, a, draft(), vs)
        refused { approve(s, b, draft("other"), vs) }
        s.clear()
        val attrs = LiveArticleReviewSession.criticalAttributes.associateWith { "ausdrücklich geprüft" }
        approve(s, a, draft().copy(attributes = attrs), vs)
        approve(s, b, draft("other").copy(attributes = attrs), vs)
        assertNotNull(s.compare(a, scope, b, scope, vs).rateOrder)
    }
}
