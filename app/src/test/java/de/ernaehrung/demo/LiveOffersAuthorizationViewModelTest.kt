package de.ernaehrung.demo

import android.content.Context
import androidx.lifecycle.*
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.integration.*
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.LiveOffersViewModel
import java.net.URI
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Actual ViewModel, private selection and existing price kernels. All source
 * documents, article reviews and independent permissions are synthetic. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveOffersAuthorizationViewModelTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private var models = ViewModelStore()
    private val day = AppCalendar.today()
    private var clock = Instant.now()
    private val first = LiveOfferScope(LiveRetailer.LIDL, "DE123", null, null, day)
    private val second = LiveOfferScope(LiveRetailer.KAUFLAND, "DE456", null, null, day)
    @Volatile private var firstGrant = grant(first, "synthetic-lidl")
    @Volatile private var secondGrant = grant(second, "synthetic-kaufland")
    private val reads = AtomicInteger()
    private val articleReads = AtomicInteger()
    private lateinit var runtime: LiveOfferRuntime
    private fun grant(scope: LiveOfferScope, sourceId: String) = LiveSourceGrant(sourceId, scope.retailer,
        "synthetic-independent-review-v1", day, day, setOf("feed.example.test"), true, 1, scope)
    private fun row(scope: LiveOfferScope, sourceId: String, id: String) = LiveOffer("$sourceId:$id", sourceId,
        scope.retailer, "Synthetischer Artikel $id", id, null, if (id == "a") 199 else 299, null,
        if (id == "a") 500_000 else 1_000_000, OfferMassUnit.GRAM, OfferQuantityBasis.NET,
        LiveOfferKind.PROMOTION, day, day, clock, clock, scope.storeId, null, null,
        LiveOfferApplicability.STORE_CONFIRMED, null, true, "https://feed.example.test/offers")
    private fun source(sourceId: String) = object : AuthorizedOfferSource {
        override val endpoint = URI("https://feed.example.test/offers")
        override suspend fun fetch(scope: LiveOfferScope): LiveOfferBatch {
            reads.incrementAndGet()
            return LiveOfferBatch(sourceId, scope, clock, listOf(row(scope, sourceId, "a"), row(scope, sourceId, "b")))
        }
    }
    private fun model(): LiveOffersViewModel = ViewModelProvider(models, object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
            LiveOffersViewModel(context, runtime, comparison = LiveOfferComparison(
                reviews = LiveArticleReviewRegistry { offer, _, _ ->
                    articleReads.incrementAndGet()
                    LiveArticleReview("synthetic-version-${offer.sourceProductId}", ShoppingComparabilityKernel.Article(
                        "synthetic-reviewed-food", quantity = ShoppingUnitRateKernel.Quantity(
                            if (offer.sourceProductId == "a") 500 else 1000, "g", "NET", 1, true)), null, true, true, true)
                }, articles = ShoppingPriceComparisonGate.ConfirmedArticleRegistry { _, _, _, _ -> true },
                sourceStillPermitted = { scope, offer -> runtime.policy(scope)?.sourceId == offer.sourceId })) as T
    })[LiveOffersViewModel::class.java]
    private suspend fun idle(vm: LiveOffersViewModel) = withTimeout(10_000) { vm.state.first { it.selectionLoaded && !it.busy } }
    private suspend fun load(vm: LiveOffersViewModel, scope: LiveOfferScope) {
        vm.refresh(scope); idle(vm)
        assertEquals(LiveRefreshStatus.LOADED, vm.state.value.result?.status)
    }
    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        PrivateOfferSettings.forApp(context).clearSelection()
        runtime = LiveOfferRuntime(mapOf(first.retailer to source(firstGrant.sourceId), second.retailer to source(secondGrant.sourceId)),
            LivePermissionRegistry { when (it) { first -> firstGrant; second -> secondGrant; else -> null } }) { clock }
    }
    @After fun close() { models.clear(); Dispatchers.resetMain() }

    @Test fun articlePickerIndexesLargeCatalogAndOnlyShowsUnambiguousCurrentCandidates(): Unit = runBlocking {
        val productCount = 2_000
        fun revision(product: Int, number: Int) = ProductVersionEntity(
            id = "$product-$number", productId = "product-$product", revision = number,
            name = "Produkt ${product.toString().padStart(4, '0')}", brand = null, category = null, barcode = null,
            baseUnit = if (number == 3 && product == 2) BaseUnit.PORTION else BaseUnit.GRAM,
            packageAmount = 500_000, nutritionBasis = 100_000,
            energyKcal = null, proteinGrams = null, fatGrams = null, carbsGrams = null,
            source = if (number == 3 && product == 0) Source.DEMO else Source.USER, sourceDetail = null,
            quality = if (number == 3 && product == 1) Quality.ESTIMATED else Quality.CONFIRMED,
            recordedAt = if (number == 4) Long.MAX_VALUE else number.toLong(), changeReason = "Synthetic fixture",
        )
        val rows = (0 until productCount).flatMap { product -> listOf(4, 1, 3, 2).map { revision(product, it) } } +
            revision(3, 3).copy(id = "tied-latest")
        val examined = AtomicInteger()
        val catalog = object : AbstractList<ProductVersionEntity>() {
            override val size: Int get() = rows.size
            override fun get(index: Int): ProductVersionEntity {
                examined.incrementAndGet()
                return rows[index]
            }
        }
        val vm = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LiveOffersViewModel(context, runtime, readCatalog = { catalog }) as T
        })[LiveOffersViewModel::class.java]
        idle(vm)
        load(vm, first)
        vm.loadArticleCatalog()
        val state = withTimeout(10_000) { vm.state.first { it.articleCatalog.isNotEmpty() } }
        assertEquals((4 until productCount).map { "$it-3" }, state.articleCatalog.map { it.id })
        assertTrue("The picker reread the entire catalog for individual versions: ${examined.get()} reads",
            examined.get() <= 3 * rows.size)
        assertEquals(1, reads.get())
    }

    @Test fun recipeEditAfterSourceReplacementCannotPublishNewTitlesBeforeTheNextOfferTick(): Unit = runBlocking {
        val store = FoodStore(FoodDatabase.localSandbox(context))
        val versionId = store.rememberProduct("recipe-link-product", ProductInput("Eigener Reis",
            packageAmount = 500_000, quality = Quality.CONFIRMED))
        val recipe = RecipeInput("Erster lokaler Titel", 1000, listOf(RecipeItemInput(versionId, 100_000)), "Kochen")
        store.saveRecipe("recipe-link-first", recipe)
        val vm = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LiveOffersViewModel(context, runtime, proofVerifier = OfferArticleProofVerifier { proof, _ ->
                    proof.signature == "synthetic-proof"
                }) as T
        })[LiveOffersViewModel::class.java]
        idle(vm)
        load(vm, first)
        val offer = requireNotNull(vm.state.value.result?.batch).offers.single { it.sourceProductId == "a" }
        val challenge = CompletableDeferred<LiveArticleReviewSession.Challenge>()
        vm.prepareArticleReview(offer.id, LiveArticleReviewDraft(versionId, "Reis", 500, 1,
            "NET", null, day, day, emptyMap(), true, true, true)) { challenge.complete(it) }
        val confirmed = withTimeout(10_000) { challenge.await() }
        vm.acceptArticleReview(confirmed.id, OfferArticleProof(confirmed.id, confirmed.digest, confirmed.nonce,
            Instant.now().toEpochMilli(), "synthetic-proof"))
        idle(vm)
        assertTrue(offer.id in vm.state.value.reviewedOffers)
        val emissions = Channel<List<String>?>(Channel.UNLIMITED)
        val collector = launch { vm.recipeNamesForOffer(offer, first).collect { emissions.send(it) } }
        try {
            withTimeout(10_000) {
                assertNull(emissions.receive())
                assertEquals(listOf(recipe.name), emissions.receive())
            }
            firstGrant = firstGrant.copy(evidenceRef = "replacement-without-ui-event")
            store.saveRecipe("recipe-link-second", recipe.copy(name = "Zweiter lokaler Titel"))
            assertNull(withTimeout(10_000) { emissions.receive() })
            assertEquals(1, reads.get())
        } finally {
            collector.cancelAndJoin()
        }
    }

    @Test fun olderTickCannotRestoreArticleReviewAfterCooldownClickFindsNewProductVersion(): Unit = runBlocking {
        assertOverlappingArticleReads(olderPicker = false, newerPicker = false)
    }

    @Test fun slowCatalogPickerShowsTheNewVersionFoundByTheCooldownClick(): Unit = runBlocking {
        assertOverlappingArticleReads(olderPicker = true, newerPicker = false)
    }

    @Test fun olderTickCannotRestoreArticleReviewAfterExplicitPickerFindsNewVersion(): Unit = runBlocking {
        assertOverlappingArticleReads(olderPicker = false, newerPicker = true)
    }

    private suspend fun assertOverlappingArticleReads(olderPicker: Boolean, newerPicker: Boolean) = coroutineScope {
        firstGrant = firstGrant.copy(cachePermitted = false, minimumRefreshSeconds = 600)
        val db = FoodDatabase.localSandbox(context)
        val store = FoodStore(db)
        val operation = "cooldown-review-${UUID.randomUUID()}"
        val rice = ProductInput("Eigener Reis", packageAmount = 500_000, quality = Quality.CONFIRMED)
        val versionId = store.rememberProduct("$operation-original", rice)
        val productId = db.foodDao().allVersions().single { it.id == versionId }.productId
        val delayNextRead = AtomicBoolean(false)
        val snapshotTaken = CompletableDeferred<Unit>()
        val releaseSnapshot = CompletableDeferred<Unit>()
        val readVersions: suspend () -> List<ProductVersionEntity> = {
            val versions = db.foodDao().allVersions()
            if (delayNextRead.compareAndSet(true, false)) {
                snapshotTaken.complete(Unit)
                releaseSnapshot.await()
            }
            versions
        }
        val vm = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LiveOffersViewModel(context, runtime, readCatalog = readVersions,
                    proofVerifier = OfferArticleProofVerifier { proof, _ -> proof.signature == "fixture" }) as T
        })[LiveOffersViewModel::class.java]
        idle(vm)
        load(vm, first)
        val response = requireNotNull(vm.state.value.result)
        val offer = requireNotNull(response.batch).offers.single { it.sourceProductId == "a" }
        val challenge = CompletableDeferred<LiveArticleReviewSession.Challenge>()
        vm.prepareArticleReview(offer.id, LiveArticleReviewDraft(versionId, "Reis", 500, 1, "NET", null,
            day, day, emptyMap(), true, true, true)) { challenge.complete(it) }
        val approved = withTimeoutOrNull(10_000) { challenge.await() } ?: error(vm.state.value.message.orEmpty())
        vm.acceptArticleReview(approved.id, OfferArticleProof(approved.id, approved.digest, approved.nonce,
            Instant.now().toEpochMilli(), "fixture"))
        assertTrue(offer.id in idle(vm).reviewedOffers)
        val need = ShoppingNeed(versionId, "Reis", BaseUnit.GRAM, 300_000, 0)
        val line = ShoppingLine(need, null, emptyList(), null, null, null, null, null, null, null,
            emptySet(), false, false, "test", "test")
        val report = ShoppingReport(ShoppingScope(day.toString(), day.toString(), day.toString()), clock.toString(),
            listOf(line), emptyList(), emptyList(), null, null, true, ShoppingBudget(null, null, null, null),
            hasUnresolvedPlanRequirements = false)
        vm.previewShoppingNeed(offer.id, report)
        assertEquals(offer.id, idle(vm).needPreviews.single().offerId)

        delayNextRead.set(true)
        val olderTick = if (olderPicker) { vm.loadArticleCatalog(); null } else launch { vm.automaticTick() }
        val latestVersion: String
        try {
            withTimeout(10_000) { snapshotTaken.await() }
            latestVersion = store.rememberProduct("$operation-revised", rice.copy(packageAmount = 750_000),
                productId, expectedVersionId = versionId)
            if (newerPicker) vm.loadArticleCatalog() else vm.refresh(first)
            withTimeout(10_000) { vm.state.first { offer.id !in it.reviewedOffers } }
        } finally {
            releaseSnapshot.complete(Unit)
            olderTick?.join()
        }
        if (olderPicker || newerPicker) {
            val picker = withTimeoutOrNull(10_000) { vm.state.first { state -> state.articleCatalog.any { it.id == latestVersion } } }
            assertNotNull("The catalog picker kept the superseded product version", picker)
            assertFalse(vm.state.value.articleCatalog.any { it.id == versionId })
        }
        assertFalse("The delayed snapshot restored the superseded article review", offer.id in vm.state.value.reviewedOffers)
        assertTrue("The price preview still uses the superseded pack size", vm.state.value.needPreviews.isEmpty())
        assertSame(response, vm.state.value.result)
        assertEquals(1, reads.get())
    }

    @Test fun failedReadCannotBeReenabledByAnAutomaticToggleUntilAnExplicitSuccessfulRetry(): Unit = runBlocking {
        var failing = true
        val supplied = source(firstGrant.sourceId)
        val failingSource = object : AuthorizedOfferSource {
            override val endpoint = supplied.endpoint
            override suspend fun fetch(scope: LiveOfferScope): LiveOfferBatch {
                if (failing) throw OfferSourceFailure(OfferSourceFailureCode.NETWORK_UNAVAILABLE)
                return supplied.fetch(scope)
            }
        }
        runtime = LiveOfferRuntime(mapOf(first.retailer to failingSource), LivePermissionRegistry { firstGrant }) { clock }
        val vm = model(); idle(vm); vm.refresh(first); idle(vm)
        assertEquals(LiveRefreshStatus.FAILED, vm.state.value.result?.status)
        vm.setAutomatic(true); idle(vm)
        assertFalse(vm.state.value.automatic)
        assertFalse(PrivateOfferSettings.forApp(context).selection()!!.automatic)
        failing = false; clock = clock.plusSeconds(2); load(vm, first)
        vm.setAutomatic(true); idle(vm); assertTrue(vm.state.value.automatic)
    }

    @Test fun changedGrantWithSameSourceIdDiscardsSessionPricesReferenceAndComparisonAndPausesAutomationAcrossReopen(): Unit = runBlocking {
        var vm = model(); idle(vm); load(vm, first)
        vm.rememberReference("synthetic-lidl:a"); vm.compare("synthetic-lidl:a", "synthetic-lidl:b")
        assertTrue(vm.state.value.comparison!!.rateOrder!! > 0)
        vm.setAutomatic(true); idle(vm); assertTrue(vm.state.value.automatic)
        firstGrant = firstGrant.copy(evidenceRef = "synthetic-independent-review-v2")
        vm.automaticTick(); idle(vm)
        assertNull("Old prices cannot acquire a new review with the same source ID", vm.state.value.result)
        assertNull(vm.state.value.reference); assertNull(vm.state.value.comparison)
        assertFalse(vm.state.value.automatic)
        assertFalse(PrivateOfferSettings.forApp(context).selection()!!.automatic)
        assertEquals(1, reads.get())
        models.clear(); models = ViewModelStore(); vm = model(); idle(vm)
        assertFalse(vm.state.value.automatic); assertNull(vm.state.value.result); assertEquals(1, reads.get())
        clock = clock.plusSeconds(2); load(vm, first)
        assertEquals("synthetic-independent-review-v2", vm.state.value.authorizedEvidenceRef)
        assertNull(vm.state.value.reference); assertEquals(2, reads.get())
    }

    @Test fun revokedReferenceGrantCannotParticipateInAComparisonBeforeTheNextTimerButOtherProviderPricesRemain(): Unit = runBlocking {
        val vm = model(); idle(vm); load(vm, first); vm.rememberReference("synthetic-lidl:a")
        vm.selectProvider(); idle(vm); load(vm, second)
        vm.compareWithReference("synthetic-kaufland:b")
        assertTrue(vm.state.value.comparison!!.rateOrder!! > 0)
        val other = vm.state.value.result; val checkedArticles = articleReads.get()
        firstGrant = firstGrant.copy(cachePermitted = false)
        vm.compareWithReference("synthetic-kaufland:b")
        assertNull(vm.state.value.reference); assertNull(vm.state.value.comparison)
        assertEquals(other, vm.state.value.result)
        assertEquals(checkedArticles, articleReads.get()); assertEquals(2, reads.get())
        vm.rememberReference("synthetic-kaufland:b")
        assertEquals(second, vm.state.value.reference!!.scope)
    }

    @Test fun ineligibleSourceRowsCannotDisplaceAUsableReferenceOrComparison(): Unit = runBlocking {
        val sourceId = firstGrant.sourceId
        val valid = row(first, sourceId, "valid")
        val alternative = row(first, sourceId, "alternative")
        val partial = row(first, sourceId, "partial").copy(validFrom = null)
        val invalid = listOf(
            valid.copy(id = "chain", storeId = null, applicability = LiveOfferApplicability.CHAIN_REPORTED),
            valid.copy(id = "expired", validFrom = null, validUntil = day.minusDays(1)),
            valid.copy(id = "upcoming", validFrom = day.plusDays(1), validUntil = null),
            valid.copy(id = "unpriced", merchandiseCents = null)
        )
        val feed = object : AuthorizedOfferSource {
            override val endpoint = URI("https://feed.example.test/offers")
            override suspend fun fetch(scope: LiveOfferScope) =
                LiveOfferBatch(sourceId, scope, clock, listOf(valid, alternative, partial) + invalid)
        }
        runtime = LiveOfferRuntime(mapOf(first.retailer to feed), LivePermissionRegistry { firstGrant }) { clock }
        val vm = model()
        idle(vm)
        load(vm, first)
        vm.rememberReference(partial.id)
        assertEquals(partial, vm.state.value.reference?.offer)
        vm.rememberReference(valid.id)
        vm.compareWithReference(alternative.id)
        val comparisonIds = valid.id to alternative.id
        assertEquals(comparisonIds, vm.state.value.comparedOfferIds)
        val original = requireNotNull(vm.state.value.comparison)
        assertEquals(0, original.rateOrder)
        val draft = LiveArticleReviewDraft("own-version", "Reis", 1000, 1, "NET", null,
            day, day, emptyMap(), true, true, true)
        for (offer in invalid) {
            vm.rememberReference(offer.id)
            assertEquals(offer.id, valid, vm.state.value.reference?.offer)
            vm.compareWithReference(offer.id)
            vm.prepareArticleReview(offer.id, draft) { fail("Unexpected challenge for ${offer.id}") }
            idle(vm)
            assertEquals(offer.id, comparisonIds, vm.state.value.comparedOfferIds)
            assertSame(offer.id, original, vm.state.value.comparison)
        }
    }

    @Test fun staleButtonCallbacksCannotRememberOrComparePricesUnderAReplacementGrant(): Unit = runBlocking {
        val vm = model(); idle(vm); load(vm, first)
        firstGrant = firstGrant.copy(evidenceRef = "synthetic-independent-review-v2")
        vm.rememberReference("synthetic-lidl:a")
        assertNull(vm.state.value.result); assertNull(vm.state.value.reference)
        clock = clock.plusSeconds(2); load(vm, first)
        val checkedArticles = articleReads.get()
        firstGrant = firstGrant.copy(minimumRefreshSeconds = 2)
        vm.compare("synthetic-lidl:a", "synthetic-lidl:b")
        assertNull(vm.state.value.result); assertNull(vm.state.value.comparison)
        assertEquals(checkedArticles, articleReads.get()); assertEquals(2, reads.get())
    }

    @Test fun forgettingRetainedReferenceDropsOnlyItsPrivateReviewAndPairedQuoteAfterProviderSwitch(): Unit = runBlocking {
        discardHiddenReference(replace = false)
    }

    @Test fun replacingRetainedReferenceWithVisibleOfferAlsoReleasesTheSupersededReview(): Unit = runBlocking {
        discardHiddenReference(replace = true)
    }

    private suspend fun discardHiddenReference(replace: Boolean) {
        val store = FoodStore(FoodDatabase.localSandbox(context))
        val firstVersion = store.rememberProduct("forget-first", ProductInput("Eigener Reis A",
            packageAmount = 500_000, quality = Quality.CONFIRMED))
        val nextVersion = store.rememberProduct("forget-next", ProductInput("Eigener Reis B",
            packageAmount = 1_000_000, quality = Quality.CONFIRMED))
        val vm = LiveOffersViewModel(context, runtime, proofVerifier = OfferArticleProofVerifier { proof, _ ->
            proof.signature == "fixture"
        })
        suspend fun review(id: String, version: String, amount: Long, type: String) {
            val challenge = CompletableDeferred<LiveArticleReviewSession.Challenge>()
            vm.prepareArticleReview(id, LiveArticleReviewDraft(version, type, amount, 1, "NET", null,
                day, day, emptyMap(), true, true, true)) { challenge.complete(it) }
            val approved = withTimeoutOrNull(2_000) { challenge.await() } ?: error(vm.state.value.message.orEmpty())
            vm.acceptArticleReview(approved.id, OfferArticleProof(approved.id, approved.digest, approved.nonce,
                clock.toEpochMilli(), "fixture"))
            idle(vm)
            assertTrue(id in vm.state.value.reviewedOffers)
        }
        val old = "synthetic-lidl:a"
        val visible = "synthetic-kaufland:a"
        idle(vm); load(vm, first)
        review(old, firstVersion, 500, "Reis")
        vm.rememberReference(old)
        vm.forgetReference()
        assertEquals(setOf(old), vm.state.value.reviewedOffers)
        vm.rememberReference(old)
        vm.selectProvider(); idle(vm); load(vm, second)
        review(visible, firstVersion, 500, "Reis")
        vm.compareWithReference(visible); idle(vm)
        assertNotNull(vm.state.value.comparison?.rateOrder)
        val need = ShoppingNeed(firstVersion, "Reis", BaseUnit.GRAM, 300_000, 0)
        val line = ShoppingLine(need, null, emptyList(), null, null, null, null, null, null, null,
            emptySet(), false, false, "test", "test")
        val report = ShoppingReport(ShoppingScope(day.toString(), day.toString(), day.toString()), clock.toString(),
            listOf(line), emptyList(), emptyList(), null, null, true, ShoppingBudget(null, null, null, null), hasUnresolvedPlanRequirements = false)
        vm.previewShoppingNeed(old, report, visible); idle(vm)
        assertEquals(visible, vm.state.value.needPreviews.single().alternative?.offerId)
        val current = vm.state.value
        val unchecked = LiveArticleReviewDraft(firstVersion, "Reis", 500, 1, "NET", null,
            day, day, emptyMap(), true, false, true)
        vm.prepareArticleReview(visible, unchecked) { fail("Unexpected challenge for an unchecked package") }
        idle(vm)
        assertEquals(0, current.comparison?.rateOrder)
        assertSame(current.comparison, vm.state.value.comparison)
        assertEquals(current.comparedOfferIds, vm.state.value.comparedOfferIds)
        assertEquals(current.needPreviews, vm.state.value.needPreviews)
        if (replace) vm.rememberReference(visible) else vm.forgetReference()
        val discarded = vm.state.value
        // Only the old review named this type after the visible one is re-reviewed.
        review(visible, firstVersion, 500, "Getreide")
        review("synthetic-kaufland:b", nextVersion, 1000, "Reis")
        assertEquals(visible.takeIf { replace }, discarded.reference?.offer?.id)
        assertNull(discarded.comparedOfferIds)
        assertNull(discarded.comparison)
        assertEquals(setOf(visible), discarded.reviewedOffers)
        assertTrue(discarded.needPreviews.isEmpty())
        assertEquals(2, reads.get())
    }

    @Test fun droppingAReferenceDuringCatalogLookupCancelsOnlyTheComparisonThatUsesIt(): Unit = runBlocking {
        val readsStarted = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
        val vm = LiveOffersViewModel(context, runtime, readCatalog = {
            val release = CompletableDeferred<Unit>()
            readsStarted.send(release)
            release.await()
            emptyList()
        })
        val remembered = "synthetic-lidl:a"
        val left = "synthetic-kaufland:a"
        val right = "synthetic-kaufland:b"
        idle(vm); load(vm, first); vm.rememberReference(remembered)
        vm.selectProvider(); idle(vm); load(vm, second)
        vm.compareWithReference(right)
        val dependent = withTimeout(5_000) { readsStarted.receive() }
        vm.forgetReference()
        assertFalse(vm.state.value.busy)
        dependent.complete(Unit)
        vm.rememberReference(left)
        vm.compare(left, right)
        val independent = withTimeout(5_000) { readsStarted.receive() }
        vm.forgetReference()
        assertTrue(vm.state.value.busy)
        independent.complete(Unit); idle(vm)
        assertEquals(left to right, vm.state.value.comparedOfferIds)
        assertEquals("Referenzartikel neu unabhängig prüfen und bestätigen.", vm.state.value.comparison?.reason)
        assertNull(vm.state.value.reference)
        assertEquals(2, reads.get())
    }

    @Test fun noStorePricesCanBeComparedOnTheSamePageWithIndependentGrants(): Unit = runBlocking {
        firstGrant = firstGrant.copy(cachePermitted = false, minimumRefreshSeconds = 600)
        secondGrant = secondGrant.copy(cachePermitted = false, minimumRefreshSeconds = 600)
        val vm = model(); idle(vm); load(vm, first)
        vm.setAutomatic(true); idle(vm)
        vm.loadComparison(second.copy(purchaseOn = day.plusDays(1)))
        assertNull(vm.state.value.comparisonSource); assertEquals(1, reads.get())
        vm.loadComparison(second); idle(vm)
        val state = vm.state.value
        assertEquals(first, state.result!!.batch!!.scope)
        assertEquals(second, state.comparisonSource!!.result!!.batch!!.scope)
        assertFalse(state.result.cachePermitted); assertFalse(state.comparisonSource.result!!.cachePermitted)
        assertEquals(first, PrivateOfferSettings.forApp(context).selection()!!.scope)
        assertTrue(PrivateOfferSettings.forApp(context).selection()!!.automatic)
        vm.automaticTick()
        assertEquals(2, reads.get())
        vm.compareSources("synthetic-lidl:a", "synthetic-kaufland:b")
        assertTrue(vm.state.value.comparison!!.rateOrder!! > 0)
        assertEquals("synthetic-lidl:a" to "synthetic-kaufland:b", vm.state.value.comparedOfferIds)
        val comparison = vm.state.value.comparison
        val retryAt = requireNotNull(state.comparisonSource.result?.refreshAfter)
        vm.loadComparison(second); idle(vm)
        assertSame(state.result, vm.state.value.result)
        assertSame(state.comparisonSource, vm.state.value.comparisonSource)
        assertSame(comparison, vm.state.value.comparison)
        assertEquals("synthetic-lidl:a" to "synthetic-kaufland:b", vm.state.value.comparedOfferIds)
        assertEquals("Erneuter Abruf ab $retryAt.", vm.state.value.message)
        assertEquals(2, reads.get())

        vm.refresh(first); idle(vm)
        assertSame(state.result, vm.state.value.result)
        assertSame(state.comparisonSource, vm.state.value.comparisonSource)
        assertSame(comparison, vm.state.value.comparison)
        assertEquals(2, reads.get())

        val checkedArticles = articleReads.get()
        secondGrant = secondGrant.copy(evidenceRef = "synthetic-kaufland-replacement")
        vm.refresh(first); idle(vm)
        assertNull(vm.state.value.comparisonSource)
        assertNull(vm.state.value.comparison)
        assertEquals(state.result, vm.state.value.result)
        assertEquals(checkedArticles, articleReads.get())
        assertEquals(2, reads.get())
    }

    @Test fun leavingTheOfferPageCancelsTheSecondMarketAndDropsNoStorePrices(): Unit = runBlocking {
        firstGrant = firstGrant.copy(cachePermitted = false)
        secondGrant = secondGrant.copy(cachePermitted = false)
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val delayed = object : AuthorizedOfferSource {
            override val endpoint = URI("https://feed.example.test/offers")
            override suspend fun fetch(scope: LiveOfferScope): LiveOfferBatch {
                entered.complete(Unit)
                try { awaitCancellation() }
                finally { cancelled.complete(Unit) }
            }
        }
        runtime = LiveOfferRuntime(mapOf(first.retailer to source(firstGrant.sourceId), second.retailer to delayed),
            LivePermissionRegistry { when (it) { first -> firstGrant; second -> secondGrant; else -> null } }) { clock }
        val vm = model(); idle(vm); load(vm, first)
        vm.loadComparison(second)
        withTimeout(10_000) { entered.await() }
        vm.leaveOfferPage()
        withTimeout(10_000) { cancelled.await() }
        val state = idle(vm)
        assertNull(state.result); assertNull(state.comparisonSource); assertNull(state.comparison)
        assertTrue(state.reviewedOffers.isEmpty()); assertTrue(state.needPreviews.isEmpty())
        assertEquals(first, PrivateOfferSettings.forApp(context).selection()!!.scope)
    }

    @Test fun permissionChangedAfterTheDurableReadButBeforeMainPublicationCannotRelabelTheOldResponse(): Unit = runBlocking {
        val main = StandardTestDispatcher()
        Dispatchers.setMain(main)
        val release = CompletableDeferred<Unit>()
        val delivered = CompletableDeferred<Unit>()
        val journal = MemoryOfferRefreshJournal()
        val supplied = source(firstGrant.sourceId)
        val gated = object : AuthorizedOfferSource {
            override val endpoint = supplied.endpoint
            override suspend fun fetch(scope: LiveOfferScope): LiveOfferBatch {
                release.await()
                return supplied.fetch(scope)
            }
        }
        runtime = LiveOfferRuntime(mapOf(first.retailer to gated), LivePermissionRegistry { firstGrant },
            object : OfferRefreshJournal {
                override fun last(sourceId: String) = journal.last(sourceId)
                override fun record(sourceId: String, attempt: OfferRefreshAttempt) {
                    journal.record(sourceId, attempt)
                    if (!attempt.automaticPaused) delivered.complete(Unit)
                }
            }) { clock }
        val vm = model()
        withTimeout(10_000) { while (!vm.state.value.selectionLoaded) { main.scheduler.runCurrent(); yield() } }
        vm.refresh(first); main.scheduler.runCurrent()
        // Do not let a fast IO worker publish while runCurrent is still draining
        // Main. Only release its reply after that scheduler call has returned.
        release.complete(Unit)
        withTimeout(10_000) { delivered.await() }
        // The read was already accepted on IO, but its Main continuation has
        // not run. Replacing the independent profile must discard that reply.
        firstGrant = firstGrant.copy(evidenceRef = "synthetic-independent-review-v2")
        withTimeout(10_000) { while (vm.state.value.busy) { main.scheduler.runCurrent(); yield() } }
        assertNull(vm.state.value.result); assertNull(vm.state.value.authorizedEvidenceRef)
        assertEquals(1, reads.get())
    }
}
