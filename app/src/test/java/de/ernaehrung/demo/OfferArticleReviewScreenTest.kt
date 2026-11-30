package de.ernaehrung.demo

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LiveOffersViewModel
import de.ernaehrung.demo.ui.screens.OfferArticleReviewPanel
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfferArticleReviewScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val models = ViewModelStore()
    private val name = "offer-review-${UUID.randomUUID()}.db"
    private lateinit var db: FoodDatabase
    private lateinit var version: ProductVersionEntity
    private lateinit var model: LiveOffersViewModel
    private val date = LocalDate.of(2026, 11, 30)
    private val identity = "Genau diese Produktfassung und Variante im Originalangebot geprüft"
    private val pack = "Einzelmenge, Packungszahl und Mengenbasis geprüft"
    private val conditions = "Preisbedingungen, Filiale und Gültigkeit für diesen Einkauf geprüft"
    private val deposit = "Pfand von 0,25 € für genau ein vollständiges Angebotsgebinde geprüft"

    @Before fun mountReviewedForm() {
        db = Room.databaseBuilder(context, FoodDatabase::class.java, name).build()
        version = runBlocking {
            val id = FoodStore(db).rememberProduct("seed", ProductInput("Synthetischer Artikel",
                packageAmount = 500_000L, quality = Quality.CONFIRMED))
            requireNotNull(db.foodDao().version(id))
        }
        val scope = LiveOfferScope(LiveRetailer.PENNY, "test-store", null, null, date)
        val offer = LiveOffer("test-offer", "synthetic", scope.retailer, "Synthetisches Angebot",
            null, null, 199, 25, null, null, null, LiveOfferKind.PROMOTION, null, null, null,
            Instant.EPOCH, scope.storeId, null, null, LiveOfferApplicability.STORE_CONFIRMED,
            null, false, "https://example.test/offer")
        model = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LiveOffersViewModel(context, http = OfferHttp { error("Unexpected network access") },
                    readCatalog = { db.foodDao().allVersions() }) as T
        })[LiveOffersViewModel::class.java]
        rule.runOnUiThread { rule.activity.setContent { DemoTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OfferArticleReviewPanel(model, offer, scope, listOf(version), true, null) {}
            }
        } } }
        choose("Eigene Produktfassung", version.id)
        field("article_review_type", "Saft")
        choose("Bestätigte Mengenbasis", "NET")
        tapTag("article_review_today")
        listOf(identity, pack, conditions, deposit).forEach(::tap)
        confirm().assertIsEnabled()
    }

    @After fun close() { models.clear(); db.close(); context.deleteDatabase(name) }
    private fun tap(text: String) { rule.onNodeWithText(text).performScrollTo().performClick() }
    private fun tapTag(tag: String) { rule.onNodeWithTag(tag).performScrollTo().performClick() }
    private fun choose(tag: String, id: String) { tapTag(tag); tapTag("choose_$id") }
    private fun field(tag: String, value: String) { rule.onNodeWithTag(tag).performScrollTo().performTextReplacement(value) }
    private fun confirm() = rule.onNodeWithTag("article_review_confirm")
    private fun requiresReview(label: String) {
        rule.onNodeWithText(label).assertIsOff()
        confirm().assertIsNotEnabled()
    }
    private fun verifyUnchangedRecords() {
        assertTrue(model.state.value.reviewedOffers.isEmpty())
        db.close()
        db = Room.databaseBuilder(context, FoodDatabase::class.java, name).build()
        runBlocking {
            val dao = db.foodDao()
            assertEquals(listOf(version), dao.allVersions())
            assertEquals(1, dao.operationCount())
            assertTrue(dao.prices().isEmpty())
            assertTrue(dao.allPaidPrices().isEmpty())
            assertTrue(dao.purchases().isEmpty())
            assertTrue(dao.stockMovementSnapshotRows().isEmpty())
        }
    }

    @Test fun countAmountOrBasisChangesRequireFreshPackAndDepositReviews() {
        field("article_review_amount", "0500")
        confirm().assertIsEnabled()
        rule.onNodeWithText(deposit).assertIsOn()
        field("article_review_count", "2")
        requiresReview(pack)
        rule.onNodeWithText(deposit).assertIsOff()
        rule.onNodeWithText(identity).assertIsOn()
        rule.onNodeWithText(conditions).assertIsOn()
        field("article_review_count", "1")
        requiresReview(pack)
        tap(pack); tap(deposit)
        field("article_review_amount", "250")
        requiresReview(pack)
        rule.onNodeWithText(deposit).assertIsOff()
        field("article_review_amount", "500")
        requiresReview(pack)
        tap(pack); tap(deposit)
        choose("Bestätigte Mengenbasis", "DRAINED")
        requiresReview(pack)
        rule.onNodeWithText(deposit).assertIsOff()
        tap(pack)
        confirm().assertIsEnabled()
        verifyUnchangedRecords()
    }

    @Test fun changingTypeOrganicStatusOrVariantRequiresFreshIdentityReview() {
        field("article_review_type", " Saft ")
        confirm().assertIsEnabled()
        field("article_review_type", "Direktsaft")
        requiresReview(identity)
        rule.onNodeWithText(pack).assertIsOn()
        rule.onNodeWithText(conditions).assertIsOn()
        tap(identity)
        choose("Bio unabhängig geprüft", "yes")
        requiresReview(identity)
        tap(identity)
        tap("Variantenmerkmale · für verschiedene Produktfassungen vollständig prüfen")
        rule.onNodeWithText("Sorte").performScrollTo().performTextReplacement("Apfel")
        requiresReview(identity)
        tap(identity)
        confirm().assertIsEnabled()
        verifyUnchangedRecords()
    }

    @Test fun changingEitherValidityDateOrRestoringPurchaseDayRequiresFreshConditionsReview() {
        field("article_review_from", date.minusDays(1).toString())
        requiresReview(conditions)
        rule.onNodeWithText(identity).assertIsOn()
        rule.onNodeWithText(pack).assertIsOn()
        tap(conditions)
        field("article_review_until", date.plusDays(1).toString())
        requiresReview(conditions)
        tap(conditions)
        tapTag("article_review_today")
        requiresReview(conditions)
        tap(conditions)
        tapTag("article_review_today")
        confirm().assertIsEnabled()
        verifyUnchangedRecords()
    }
}
