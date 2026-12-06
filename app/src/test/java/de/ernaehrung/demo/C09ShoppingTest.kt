package de.ernaehrung.demo

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.LocalDataState
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.screens.LocalDataContent
import de.ernaehrung.demo.ui.screens.LocalShoppingScreen
import de.ernaehrung.demo.ui.c09.shopping.c09MerchantCoverage
import de.ernaehrung.demo.ui.c09.shopping.c09RestockHints
import de.ernaehrung.demo.ui.c09.shopping.compareC09Packs
import java.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
class C09ShoppingTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val models = ViewModelStore()
    private lateinit var db: FoodDatabase
    private lateinit var store: FoodStore
    private val today = "2026-10-30"
    private val scope = ShoppingScope(today, today, today)

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build()
        store = FoodStore(db) { Instant.parse("2026-10-30T12:00:00Z").toEpochMilli() }
    }

    @After fun close() { models.clear(); db.close() }

    private suspend fun plan(vararg versions: String) {
        store.savePlan("plan", PlanInput("Freitag", today, today, versions.map {
            PlanEntryInput("need-$it", today, PlanKind.DIRECT_CONSUMPTION, it, amount = 350_000, unit = BaseUnit.GRAM)
        }, "Testbedarf"))
    }

    private suspend fun price(version: String, key: String, merchant: String, amount: Long, cents: Long, source: Source = Source.USER) {
        store.savePrice(key, PriceInput(version, merchant, today, amount, cents, true, true, "Nettomenge",
            today, today, true, "Eigene Angabe", source,
            access = if (source == Source.USER) PriceAccess.UNCONDITIONAL else PriceAccess.UNREVIEWED))
    }

    @Test fun projectedPackChoicesRespectCoverageAndDoNotModifySelectedPricesOrPurchases(): Unit = runBlocking {
        val tofu = store.rememberProduct("tofu", ProductInput("Tofu"))
        val rice = store.rememberProduct("rice", ProductInput("Reis"))
        plan(tofu, rice)
        price(tofu, "small", "A", 200_000, 199)
        price(tofu, "large", "B", 400_000, 350)
        price(rice, "demo", "A", 400_000, 1, Source.DEMO)
        val before = store.shoppingReport(scope)
        val partial = compareC09Packs(before)
        assertEquals(350L, partial.knownSubtotal)
        assertEquals(rice, partial.unpriced.single().need.versionId)
        assertNull(partial.total)
        price(rice, "rice-price", "A", 350_000, 0)
        val report = store.shoppingReport(scope)
        assertEquals(350L, compareC09Packs(report).total)
        assertEquals(mapOf("A" to 2, "B" to 1), c09MerchantCoverage(report))
        assertEquals(398L, compareC09Packs(report, "A").total)
        assertNull(compareC09Packs(report, "B").total)
        assertNull(compareC09Packs(report, "unknown").knownSubtotal)
        assertNull(compareC09Packs(report.copy(hasUnresolvedPlanRequirements = true)).total)
        assertNull(report.estimatedTotalCents)
        assertTrue(db.foodDao().purchases().isEmpty())
        assertTrue(db.foodDao().shoppingMarks(today, today, today).isEmpty())
    }

    @Test fun overviewOpensExactProductAndReceiptWithoutSelectingAnOffer() {
        val report = runBlocking {
            plan(store.rememberProduct("tofu", ProductInput("Tofu")))
            store.shoppingReport(scope)
        }
        val version = report.items.single().need.versionId
        var offerTarget: String? = null
        var scans = 0
        rule.runOnUiThread {
            val model = ViewModelProvider(models, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = LocalDataViewModel(store) as T
            })[LocalDataViewModel::class.java]
            model.showShopping(today, 1, today, null)
            rule.activity.setContent {
                DemoTheme {
                    CompositionLocalProvider(LocalC09Enabled provides true) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            LocalShoppingScreen(LocalDataState(loading = false), false, "shopping", model,
                                onOpenOffers = { offerTarget = it }, onOpenScanner = { scans++ })
                        }
                    }
                }
            }
        }
        rule.waitUntil(15_000) { rule.onAllNodesWithTag("c09_shopping_need_$version").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("c09_shopping_need_$version").assertTextContains("350 g", substring = true)
        rule.onNodeWithText("Noch keine berechenbare Position").assertExists()
        rule.onNodeWithTag("c09_shopping_detail_$version").performScrollTo().performClick()
        rule.onNodeWithTag("shopping_demand_dates_$version").assertExists()
        rule.onNodeWithTag("c09_shopping_offer_$version").performScrollTo().performClick()
        rule.onNodeWithTag("c09_shopping_scan").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(version, offerTarget); assertEquals(1, scans) }
        rule.onNodeWithTag("c09_shopping_range_14 Tage").performScrollTo().performClick()
        rule.waitUntil(15_000) {
            rule.onAllNodesWithText("Bedarf 2026-10-30 – 2026-11-12 · Einkauf am 2026-10-30").fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking { assertTrue(db.foodDao().shoppingMarks(today, today, today).isEmpty()) }
    }

    private suspend fun useUpTofu(): String {
        val version = store.rememberProduct("tofu", ProductInput("Tofu"))
        val location = store.addLocation("place", "Küche", true)
        val batch = store.receive("raw", BatchInput(version, location, 200_000, today,
            useBy = today, release = ReleaseStatus.RELEASED), true)
        val recipe = store.saveRecipe("recipe", RecipeInput("Topf", 1000, listOf(RecipeItemInput(version, 100_000)), "Garen"))
        val cook = ProductionInput(recipe, 1000, listOf(Allocation(batch, 100_000)), location, today, true, "Geprüft")
        store.produce("first", cook, true)
        store.produce("second", cook, true)
        return version
    }

    @Test fun manualPurchaseAndRestockOpenFreshUnconfirmedDraftsWithoutPlanNeeds(): Unit = runBlocking {
        val version = useUpTofu()
        price(version, "suggested-price", "Nur Preisbeobachtung", 250_000, 199)
        val writes = db.foodDao().operationCount()
        val stock = db.foodDao().planningBatches()
        val destination = mutableStateOf("Einkauf")
        val model = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = LocalDataViewModel(store) as T
        })[LocalDataViewModel::class.java]
        model.showShopping(today, 1, today, null)
        rule.runOnUiThread { rule.activity.setContent {
            CompositionLocalProvider(LocalC09Enabled provides true) {
                DemoTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
                    key(destination.value) { LocalDataContent(model, initialSection = destination.value,
                        showSectionNavigation = false, onOpenPurchases = { destination.value = "Käufe" }) }
                } }
            }
        } }
        fun waitTag(tag: String) = rule.waitUntil(20_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
        fun tap(tag: String) { waitTag(tag); rule.onNodeWithTag(tag).performScrollTo().performClick() }
        val consent = "Tatsächlich bezahlten Einkauf mit diesen Angaben bestätigen · noch kein Lagerzugang"
        fun checkDraft(name: String, selection: String) {
            waitTag("purchase_name_0")
            for (field in listOf("purchase_merchant_input", "purchase_date_input", "purchase_paid_input",
                    "purchase_original_0", "purchase_price_0", "purchase_reason_input", "purchase_name_0")) {
                val expected = if (field == "purchase_name_0") name else ""
                rule.onNodeWithTag(field, useUnmergedTree = true)
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(expected)))
            }
            rule.onNodeWithTag("Produktversion Belegposition 1").assertTextContains(selection, substring = true)
            rule.onNodeWithText(consent).assertIsOff()
        }
        tap("c09_shopping_manual_purchase")
        checkDraft("", "Produktversion noch ungeklärt")
        rule.runOnIdle { destination.value = "Einkauf" }
        waitTag("c09_shopping_overview")
        rule.onNodeWithText("Vorrat ergänzen").performScrollTo().performClick()
        tap("c09_restock_purchase_$version")
        checkDraft("Tofu", version.take(8))
        assertEquals(writes, db.foodDao().operationCount())
        assertEquals(stock, db.foodDao().planningBatches())
        assertTrue(db.foodDao().purchases().isEmpty())
        assertTrue(db.foodDao().shoppingMarks(today, today, today).isEmpty())
        val product = requireNotNull(db.foodDao().version(version)).productId
        val newer = store.rememberProduct("revise-tofu", ProductInput("Neue Fassung"), product, "Korrektur", version)
        rule.waitUntil(20_000) {
            rule.waitForIdle()
            model.state.value.catalog.any { it.version.id == newer }
        }
        rule.runOnIdle { assertFalse(model.prepareManualPurchase(version)) }
    }

    @Test fun restockNeedsTwoDistinctActiveProductionsAndSkipsExistingPlanNeeds(): Unit = runBlocking {
        val version = useUpTofu()
        val state = LocalDataState(loading = false, catalog = store.catalog().first(), batches = store.batches().first(),
            movements = store.movements().first(), versions = store.versions().first(), operations = store.operations().first())
        val report = store.shoppingReport(scope)
        assertEquals(listOf(today, today), c09RestockHints(state, report).single().usedOn)
        val onlyOne = state.copy(operations = state.operations.filterNot { it.operation.id == "second" })
        assertTrue(c09RestockHints(onlyOne, report).isEmpty())
        val reversed = state.copy(operations = state.operations.map { if (it.operation.id == "second") it.copy(reversedBy = "void") else it })
        assertTrue(c09RestockHints(reversed, report).isEmpty())
        assertTrue(c09RestockHints(state, report.copy(asOf = "2026-11-06")).isEmpty())
        plan(version)
        assertTrue(c09RestockHints(state, store.shoppingReport(scope)).isEmpty())
        assertTrue(db.foodDao().purchases().isEmpty())
    }
}
