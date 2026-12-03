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
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.screens.LocalDataContent
import de.ernaehrung.demo.ui.screens.shoppingCandidateBudgetAfter
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real Room/Compose shopping: local pack alternatives stay suggestions, paid history stays private. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
class LocalShoppingComparisonUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val models = ViewModelStore()
    private var db: FoodDatabase? = null
    private val now = Instant.parse("2026-10-30T12:00:00Z").toEpochMilli()

    @After fun close() { models.clear(); db?.close() }

    private fun mount(database: FoodDatabase): LocalDataViewModel {
        db = database
        val model = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                LocalDataViewModel(FoodStore(database) { now }) as T
        })[LocalDataViewModel::class.java]
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) { LocalDataContent(model) }
                }
            }
        }
        rule.waitUntil(15_000) { rule.waitForIdle(); !model.state.value.loading }
        return model
    }

    private fun tap(label: String) {
        rule.waitUntil(15_000) {
            rule.waitForIdle()
            rule.onAllNodesWithText(label, substring = false).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(label, substring = false).performScrollTo().performClick()
    }

    private fun openShopping(model: LocalDataViewModel, version: String) {
        tap("Einkauf")
        rule.onNodeWithText("Bedarf ab JJJJ-MM-TT").performScrollTo().performTextReplacement("2026-10-30")
        rule.onNodeWithText("Geplanter Einkaufstag JJJJ-MM-TT").performScrollTo().performTextReplacement("2026-10-30")
        tap("Einkaufsliste anzeigen")
        rule.waitUntil(15_000) {
            rule.waitForIdle()
            model.shopping.value.report?.items?.any { it.need.versionId == version } == true
        }
    }

    private fun database() = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java
    ).build()

    private suspend fun plan(store: FoodStore): String {
        val version = store.rememberProduct("product", ProductInput("Testtofu"))
        store.savePlan("plan", PlanInput("Woche", "2026-10-30", "2026-11-05",
            listOf(PlanEntryInput("need", "2026-10-30", PlanKind.DIRECT_CONSUMPTION,
                version, amount = 350_000, unit = BaseUnit.GRAM)), "Synthetischer Bedarf"))
        return version
    }

    @Test fun twoVerifiedOfflinePacksCanBeComparedAndChosenWithoutBuying() {
        val database = database()
        val version = runBlocking {
            val store = FoodStore(database) { now }
            val v = plan(store)
            store.savePrice("price-a", PriceInput(v, "Markt A", "2026-10-30", 200_000, 199,
                true, true, "200 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            store.savePrice("price-b", PriceInput(v, "Markt B", "2026-10-30", 400_000, 350,
                true, true, "400 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            val receipt = store.savePurchase("buy", PurchaseInput("Testmarkt", "2026-10-30",
                398L, listOf(PurchaseLineInput("TOFU", "Tofu", v, totalCents = 398L)),
                "Bezahlter Bon"), true)
            val lineId = database.foodDao().receiptLines(receipt).single().id
            store.saveHistoricalPaidPrice("paid", PaidPriceBasisReview("buy", lineId, v,
                2L, 0L, null, discountReconciled = true, amountExcludesDeposit = true,
                unitsConfirmed = true, foodAndProductConfirmed = true,
                basisReason = "Zwei bestätigte Kaufeinheiten"), true)
            v
        }
        val model = mount(database)
        openShopping(model, version)
        val item = model.shopping.value.report!!.items.single()
        val cheaper = item.quotes.single { it.costCents == 350L }.offer!!.id
        rule.onNodeWithTag("shopping_cheapest_$version").performScrollTo()
            .assertTextContains("3,50 €", substring = true)
        rule.onNodeWithTag("shopping_comparison_$cheaper").performScrollTo()
            .assertTextContains("Markt B · 1 Packung ·", substring = true)
        val smallerPack = item.quotes.single { it.costCents == 398L }.offer!!.id
        rule.onNodeWithTag("shopping_comparison_$smallerPack").performScrollTo()
            .assertTextContains("Markt A · 2 Packungen ·", substring = true)
        tap("Eigene vergangene Bezahlpreise ansehen")
        rule.waitUntil(15_000) {
            rule.waitForIdle()
            model.historicalPaid.value.report?.references?.size == 1
        }
        rule.onNodeWithTag("shopping_paid_history_$version").performScrollTo().assertExists()
        tap("Packungsalternative prüfen ${cheaper.take(8)}")
        rule.onNodeWithTag("shopping_comparison_$cheaper").performScrollTo()
            .assertTextContains("zur Prüfung ausgewählt", substring = true)
        runBlocking {
            assertTrue(database.foodDao().shoppingMarks("2026-10-30", "2026-11-05", "2026-10-30").isEmpty())
        }
        tap("Auf Einkaufsliste abhaken ${version.take(8)} · kein Kauf")
        tap("Auswahl / Markierung speichern ${version.take(8)}")
        rule.waitUntil(15_000) {
            rule.waitForIdle()
            model.shopping.value.report?.items?.singleOrNull()?.offer?.id == cheaper
        }
        runBlocking {
            assertEquals(1, database.foodDao().shoppingMarks("2026-10-30", "2026-11-05", "2026-10-30").size)
            assertEquals(1, database.foodDao().purchases().size)
            assertEquals(1, database.foodDao().allPaidPrices().size)
            assertEquals(2, database.foodDao().prices().size)
            assertTrue(database.foodDao().planningBatches().isEmpty())
            assertEquals(0, database.foodDao().consumptionCount())
        }
    }

    @Test fun singleOfflinePackDoesNotClaimAComparisonOrBookAnything() {
        val database = database()
        val version = runBlocking {
            val store = FoodStore(database) { now }
            val v = plan(store)
            store.savePrice("only", PriceInput(v, "Markt A", "2026-10-30", 200_000, 199,
                true, true, "200 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            v
        }
        val model = mount(database)
        openShopping(model, version)
        rule.onAllNodesWithTag("shopping_cheapest_$version").assertCountEquals(0)
        rule.onNodeWithText("Weniger als zwei vollständig berechenbare Packungsalternativen.", substring = true)
            .performScrollTo().assertExists()
        runBlocking {
            assertTrue(database.foodDao().shoppingMarks("2026-10-30", "2026-11-05", "2026-10-30").isEmpty())
            assertTrue(database.foodDao().purchases().isEmpty())
            assertTrue(database.foodDao().allPaidPrices().isEmpty())
            assertEquals(0, database.foodDao().consumptionCount())
        }
    }
    @Test fun unresolvedPreparedPortionOutsideProductLinesCannotClaimExactCandidateBudget() {
        val database = database()
        val (version, budgetId, countBefore) = runBlocking {
            val store = FoodStore(database) { now }
            val v = plan(store)
            val recipe = store.saveRecipe("past-recipe", RecipeInput("Synthetischer Topf", 6_000,
                listOf(RecipeItemInput(v, 300_000)), "Garen"))
            // The old plan's preparation never happened. Today's open portion is a
            // genuine unresolved need, but it has no product purchase line.
            store.savePlan("missing-preparation", PlanInput("Vergangene Zubereitung", "2026-10-29", "2026-10-30",
                listOf(
                    PlanEntryInput("cook", "2026-10-29", PlanKind.PREPARATION,
                        recipeVersionId = recipe, amount = 6_000, unit = BaseUnit.PORTION),
                    PlanEntryInput("portion", "2026-10-30", PlanKind.PREPARED_PORTION,
                        amount = 1_000, unit = BaseUnit.PORTION, preparationKey = "cook")
                ), "Synthetische offene Portion"))
            store.savePrice("known-pack-a", PriceInput(v, "Markt A", "2026-10-30", 200_000, 199,
                true, true, "200 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            store.savePrice("known-pack-b", PriceInput(v, "Markt B", "2026-10-30", 400_000, 350,
                true, true, "400 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            val budget = store.saveBudget("known-budget", BudgetInput("Testbudget",
                "2026-10-30", "2026-10-30", 500L, true, "Bewusst festgelegt"))
            val expenses = store.expenseReport(ExpenseScope("2026-10-30", "2026-10-30"))
            store.setExpenseStatus("known-expenses", ExpenseStatusInput(expenses.scope, true, expenses.snapshot,
                "Alle Zahlungen im Testzeitraum geprüft"), true)
            val report = store.shoppingReport(ShoppingScope("2026-10-30", "2026-11-05", "2026-10-30", budget))
            assertTrue(store.planningReport("2026-10-30", "2026-11-05").hasUnknownRequirements)
            val line = report.items.single()
            assertEquals(v, line.need.versionId)
            assertEquals(0, line.need.unknownRequirements)
            assertEquals(500L, report.budget.remainingBudgetCents)
            assertNull(report.estimatedTotalCents)
            assertNull("A missing planned portion is not a known basket", shoppingCandidateBudgetAfter(report, line,
                line.quotes.single { it.costCents == 350L }))
            Triple(v, budget, database.foodDao().operationCount())
        }
        val model = mount(database)
        openShopping(model, version)
        model.showShopping("2026-10-30", 7L, "2026-10-30", budgetId)
        rule.waitUntil(15_000) {
            rule.waitForIdle(); model.shopping.value.report?.scope?.budgetId == budgetId &&
                model.shopping.value.report?.budget?.remainingBudgetCents == 500L
        }
        val candidate = model.shopping.value.report!!.items.single().quotes.single { it.costCents == 350L }.offer!!.id
        rule.onAllNodesWithTag("shopping_budget_candidate_$candidate").assertCountEquals(0)
        rule.onNodeWithText("Budgetwirkung nicht berechenbar:", substring = true).performScrollTo().assertExists()
        rule.onNodeWithTag("shopping_cheapest_$version").performScrollTo().assertTextContains("3,50 €", substring = true)
        runBlocking {
            assertEquals(countBefore, database.foodDao().operationCount())
            assertTrue(database.foodDao().purchases().isEmpty())
        }
    }

    @Test fun candidateBudgetAndSavedBasketShareTheSameMoneyRange() = runBlocking {
        val database = database().also { db = it }
        val store = FoodStore(database) { now }
        val day = "2026-10-30"
        val first = plan(store)
        val second = store.rememberProduct("second", ProductInput("Zweiter Artikel"))
        store.savePlan("other-need", PlanInput("Zweiter Bedarf", day, day,
            listOf(PlanEntryInput("one", day, PlanKind.DIRECT_CONSUMPTION, second,
                amount = 1_000L, unit = BaseUnit.GRAM)), "Geprüft"))
        fun pack(v: String, size: Long, cents: Long) = PriceInput(v, "Testmarkt", day, size, cents,
            true, true, "Nutzbares Packungsgewicht", day, day, true, "Synthetischer Grenzfall")
        val highest = store.savePrice("max", pack(first, 350_000L, Money.MAX_CENTS))
        val lower = store.savePrice("lower", pack(first, 350_000L, Money.MAX_CENTS - 1))
        val cent = store.savePrice("cent", pack(second, 1_000L, 1))
        val budget = store.saveBudget("budget", BudgetInput("Budget", day, day, 500, true, "Geprüft"))
        val scope = ShoppingScope(day, day, day, budget)
        val expenses = store.expenseReport(ExpenseScope(day, day))
        store.setExpenseStatus("complete", ExpenseStatusInput(expenses.scope, true, expenses.snapshot, "Abgeglichen"), true)
        suspend fun select(v: String, offer: String) {
            val line = store.shoppingReport(scope).items.single { it.need.versionId == v }
            store.markShopping("choose-$offer", ShoppingMarkInput(scope, v, offer, false, line.snapshot))
        }
        select(first, highest)
        select(second, cent)
        val over = store.shoppingReport(scope)
        val line = over.items.single { it.need.versionId == first }
        assertNull(over.estimatedTotalCents)
        assertNull(shoppingCandidateBudgetAfter(over, line, line.quotes.single { it.offer?.id == highest }))
        val allowed = shoppingCandidateBudgetAfter(over, line, line.quotes.single { it.offer?.id == lower })
        assertEquals(500L - Money.MAX_CENTS, allowed)
        select(first, lower)
        val atLimit = store.shoppingReport(scope)
        assertEquals(Money.MAX_CENTS, atLimit.estimatedTotalCents)
        assertEquals(allowed, atLimit.budget.afterPlannedCents)
    }

    @Test fun reconciledBudgetPreviewsPackChoicesWithoutAnyPurchase() {
        val database = database()
        val (version, budgetId) = runBlocking {
            val store = FoodStore(database) { now }
            val v = plan(store)
            store.savePrice("budget-price-a", PriceInput(v, "Markt A", "2026-10-30", 200_000, 199,
                true, true, "200 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            store.savePrice("budget-price-b", PriceInput(v, "Markt B", "2026-10-30", 400_000, 350,
                true, true, "400 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            val budget = store.saveBudget("budget-limit", BudgetInput("Testbudget",
                "2026-10-30", "2026-10-30", 500L, true, "Bewusst festgelegt"))
            val scope = ShoppingScope("2026-10-30", "2026-11-05", "2026-10-30", budget)
            val before = store.shoppingReport(scope)
            val line = before.items.single()
            assertNull(shoppingCandidateBudgetAfter(before, line, line.quotes.single { it.costCents == 350L }))
            val expenses = store.expenseReport(ExpenseScope("2026-10-30", "2026-10-30"))
            store.setExpenseStatus("budget-expenses-reviewed", ExpenseStatusInput(expenses.scope,
                true, expenses.snapshot, "Alle Zahlungen im Testzeitraum geprüft"), true)
            val after = store.shoppingReport(scope)
            assertEquals(150L, shoppingCandidateBudgetAfter(after, after.items.single(),
                after.items.single().quotes.single { it.costCents == 350L }))
            assertEquals(102L, shoppingCandidateBudgetAfter(after, after.items.single(),
                after.items.single().quotes.single { it.costCents == 398L }))
            v to budget
        }
        val model = mount(database)
        tap("Einkauf")
        model.showShopping("2026-10-30", 7L, "2026-10-30", budgetId)
        rule.waitUntil(15_000) {
            rule.waitForIdle()
            model.shopping.value.report?.scope?.budgetId == budgetId &&
                model.shopping.value.report?.items?.singleOrNull()?.need?.versionId == version
        }
        val cheapest = model.shopping.value.report!!.items.single().quotes.single { it.costCents == 350L }.offer!!.id
        rule.onNodeWithTag("shopping_budget_candidate_$cheapest").performScrollTo()
            .assertTextContains("1,50 €", substring = true)
        runBlocking {
            assertTrue(database.foodDao().purchases().isEmpty())
            assertTrue(database.foodDao().shoppingMarks("2026-10-30", "2026-11-05", "2026-10-30").isEmpty())
            assertEquals(0, database.foodDao().consumptionCount())
        }
    }

    @Test fun actualPackVolumeAndConfirmedStoragePeriodCanRuleOutTheLowerCostPackForTheSameNeed() {
        val database = database()
        val store = FoodStore(database) { now }
        val (version, location) = runBlocking {
            val v = plan(store)
            store.savePlan("second-need", PlanInput("Weiterer Bedarf", "2026-11-01", "2026-11-01",
                listOf(PlanEntryInput("later", "2026-11-01", PlanKind.DIRECT_CONSUMPTION,
                    v, amount = 50_000, unit = BaseUnit.GRAM)), "Synthetischer weiterer Termin"))
            store.savePrice("pack-small", PriceInput(v, "Markt A", "2026-10-30", 200_000, 199,
                true, true, "200 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            store.savePrice("pack-large", PriceInput(v, "Markt B", "2026-10-30", 400_000, 350,
                true, true, "400 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            val place = store.addLocation("storage-place", "Kühlschrank", true)
            store.reviewStorageCapacity("storage-measurement", StorageCapacityInput(place, null,
                1_000, 280, null, "Volumen am Ort geprüft"), true)
            v to place
        }
        val model = mount(database)
        openShopping(model, version)
        val quotes = model.shopping.value.report!!.items.single().quotes
        val large = quotes.single { it.costCents == 350L }.offer!!.id
        val small = quotes.single { it.costCents == 398L }.offer!!.id
        val before = runBlocking { database.foodDao().operationCount() }
        fun open(id: String) {
            tap("Packungsalternative prüfen ${id.take(8)}")
            rule.onNodeWithText("Lagerplatz und Haltbarkeit dieser Auswahl prüfen").performScrollTo().performClick()
            rule.waitUntil(15_000) {
                rule.waitForIdle()
                rule.onAllNodesWithTag("Vorgesehener Lagerort").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag("Vorgesehener Lagerort").performScrollTo().performClick()
            rule.onNodeWithTag("choose_$location").performScrollTo().performClick()
        }
        fun input(tag: String, value: String) = rule.onNodeWithTag(tag).performScrollTo().performTextReplacement(value)
        open(large)
        input("shopping_pack_outer_ml", "800")
        input("shopping_pack_through", "2026-10-31")
        rule.onNodeWithTag("shopping_pack_capacity_result").assertTextContains("unbekannt", substring = true)
        tap("Eingetragene Angaben für diese Auswahl bestätigen")
        rule.onNodeWithTag("shopping_pack_capacity_result").assertTextContains("80 ml fehlen", substring = true)
        rule.onNodeWithTag("shopping_pack_date_result").assertTextContains("nicht bis zum letzten Bedarf am 2026-11-01", substring = true)
        open(small)
        rule.onNodeWithTag("shopping_pack_capacity_result").assertTextContains("unbekannt", substring = true)
        input("shopping_pack_outer_ml", "350")
        input("shopping_pack_through", "2026-11-01")
        tap("Eingetragene Angaben für diese Auswahl bestätigen")
        rule.onNodeWithTag("shopping_pack_capacity_result").assertTextContains("700 ml benötigt · 720 ml frei · 20 ml verbleiben", substring = true)
        rule.onNodeWithTag("shopping_pack_date_result").assertTextContains("bis zum letzten Bedarf am 2026-11-01 bestätigt", substring = true)
        assertEquals(before, runBlocking { database.foodDao().operationCount() })
        val previousSnapshot = model.shopping.value.report!!.items.single().snapshot
        runBlocking {
            val first = requireNotNull(database.storageCapacityDao().latest(location))
            store.reviewStorageCapacity("storage-now-full", StorageCapacityInput(location, first.id,
                1_000, 1_000, null, "Neu geprüft, vollständig belegt"), true)
        }
        rule.waitUntil(15_000) {
            rule.waitForIdle()
            model.shopping.value.report?.items?.singleOrNull()?.snapshot?.let { it != previousSnapshot } == true &&
                rule.onAllNodesWithTag("shopping_pack_capacity_result").fetchSemanticsNodes().isEmpty()
        }
        open(small)
        rule.onNodeWithTag("shopping_pack_capacity_result").assertTextContains("0 ml frei", substring = true)
        rule.onNodeWithTag("shopping_pack_date_result").assertTextContains("unbekannt", substring = true)
        input("shopping_pack_outer_ml", "1")
        tap("Eingetragene Angaben für diese Auswahl bestätigen")
        rule.onNodeWithTag("shopping_pack_capacity_result").assertTextContains("2 ml fehlen", substring = true)
        rule.onNodeWithTag("shopping_pack_date_result").assertTextContains("unbekannt", substring = true)
        input("shopping_pack_outer_ml", Long.MAX_VALUE.toString())
        tap("Eingetragene Angaben für diese Auswahl bestätigen")
        rule.onNodeWithTag("shopping_pack_capacity_result").assertTextContains("nicht darstellbar", substring = true)
    }

    @Test fun unreconciledBudgetDoesNotDisplayInventedAvailableMoney() {
        val database = database()
        val budgetId = runBlocking {
            val store = FoodStore(database) { now }
            val v = plan(store)
            store.savePrice("unreconciled-a", PriceInput(v, "Markt A", "2026-10-30", 200_000, 199,
                true, true, "200 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            store.savePrice("unreconciled-b", PriceInput(v, "Markt B", "2026-10-30", 400_000, 350,
                true, true, "400 g nutzbar", "2026-10-30", "2026-11-05", true, "Lokal geprüft"))
            store.saveBudget("unreconciled-budget", BudgetInput("Testbudget",
                "2026-10-30", "2026-10-30", 500L, true, "Bewusst festgelegt"))
        }
        val model = mount(database)
        tap("Einkauf")
        model.showShopping("2026-10-30", 7L, "2026-10-30", budgetId)
        rule.waitUntil(15_000) {
            rule.waitForIdle()
            model.shopping.value.report?.scope?.budgetId == budgetId &&
                model.shopping.value.report?.items?.singleOrNull()?.quotes?.size == 2
        }
        val id = model.shopping.value.report!!.items.single().quotes.first().offer!!.id
        rule.onAllNodesWithTag("shopping_budget_candidate_$id").assertCountEquals(0)
        rule.onNodeWithText("Budgetwirkung nicht berechenbar:", substring = true).performScrollTo().assertExists()
        runBlocking { assertTrue(database.foodDao().purchases().isEmpty()) }
    }
}
