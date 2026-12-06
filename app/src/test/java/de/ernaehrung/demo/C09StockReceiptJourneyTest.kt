package de.ernaehrung.demo

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.LocalDataState
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.design.C09Theme
import de.ernaehrung.demo.ui.screens.LocalDataContent
import de.ernaehrung.demo.ui.screens.StockOverviewContent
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
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class C09StockReceiptJourneyTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val now = Instant.parse("2026-10-30T12:00:00Z")
    private val day = "2026-10-30"
    private val models = ViewModelStore()
    private lateinit var db: FoodDatabase
    private lateinit var store: FoodStore

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build()
        store = FoodStore(db) { now.toEpochMilli() }
    }

    @After fun close() { models.clear(); db.close() }

    private fun mount(content: @Composable () -> Unit) {
        rule.runOnUiThread { rule.activity.setContent {
            CompositionLocalProvider(LocalC09Enabled provides true) {
                C09Theme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }
            }
        } }
    }

    private fun tap(tag: String) {
        rule.waitUntil(20_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun tapText(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()
    private fun field(label: String, value: String) = rule.onNodeWithText(label).performScrollTo().performTextReplacement(value)

    private fun assertSaved(model: LocalDataViewModel) {
        rule.waitUntil(20_000) {
            rule.waitForIdle()
            model.saveState.value.message != null
        }
        val result = model.saveState.value
        assertTrue(result.message, result.succeeded)
    }

    @Test fun locationDeadlineAndRecipeHandoffPreserveTheHistoricalProductVersion() = runBlocking {
        val first = store.rememberProduct("p1", ProductInput("Alte Fassung"))
        val firstVersion = requireNotNull(db.foodDao().version(first))
        val a = store.addLocation("pantry", "Schrank", true)
        val b = store.addLocation("cold", "Kühlschrank", true)
        val batch = store.receive("batch-a", BatchInput(first, a, 300_000, day, bestBefore = "2026-11-02", release = ReleaseStatus.RELEASED), true)
        val second = store.rememberProduct("p2", ProductInput("Neue Fassung"), firstVersion.productId, "Etikett geändert", first)
        store.receive("batch-b", BatchInput(second, b, 500_000, day, useBy = "2026-11-03"), true)
        val state = LocalDataState(loading = false, batches = store.batches().first(), versions = store.versions().first(), locations = store.locations().first())
        val writes = db.foodDao().operationCount()
        var selectedVersion: String? = null
        var selectedBatch: String? = null
        mount { StockOverviewContent(state, { selectedBatch = it }, null, { now }, { selectedVersion = it }) }
        rule.onNodeWithTag("stock_overview_group_$second").assertExists()
        tap("c09_stock_location_$a")
        rule.onNodeWithTag("stock_overview_group_$second").assertDoesNotExist()
        rule.onNodeWithTag("stock_overview_physical_$first").assertTextContains("300 g", substring = true)
        tap("c09_stock_location_all"); tap("c09_stock_deadlines")
        rule.onNodeWithTag("stock_overview_group_$second").assertDoesNotExist()
        tap("c09_stock_lot_$batch"); tap("stock_review_$batch"); tap("c09_stock_recipe_$first")
        assertEquals(batch, selectedBatch); assertEquals(first, selectedVersion)
        assertEquals(writes, db.foodDao().operationCount()); assertEquals(300_000L, db.foodDao().balance(batch))
    }

    @Test fun c10ContextualLotCorrectionUsesOneConfirmedOperationAndReturnsToTheSameLot(): Unit = runBlocking {
        store = FoodStore(db) { System.currentTimeMillis() }
        val today = AppCalendar.today().toString()
        val version = store.rememberProduct("test-product", ProductInput("Linsen"))
        val location = store.addLocation("test-location", "Schrank", true)
        val batch = store.receive("test-stock", BatchInput(version, location, 300_000, today, release = ReleaseStatus.RELEASED), true)
        val model = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = LocalDataViewModel(store) as T
        })[LocalDataViewModel::class.java]
        val writes = db.foodDao().operationCount()
        mount { LocalDataContent(model, initialSection = "Lager", showSectionNavigation = false) }
        tap("c09_stock_lot_$batch")
        tap("c10_stock_count_$batch")
        rule.onNodeWithTag("c10_stock_task_dialog").assertExists()
        rule.onNodeWithText("Quellcharge").assertDoesNotExist()
        rule.onNodeWithText("Abbrechen").performClick()
        assertEquals(writes, db.foodDao().operationCount())
        assertEquals(300_000L, db.foodDao().balance(batch))
        tap("c10_stock_count_$batch")
        field("Tatsächlich gezählter Restbestand · 0 erlaubt", "250")
        field("Begründung des Bestandsvorgangs", "Physisch nachgewogen")
        rule.onNodeWithTag("Bestandsvorgang buchen").assertIsNotEnabled()
        assertEquals(300_000L, db.foodDao().balance(batch))
        tapText("Diesen tatsächlichen Bestandsvorgang bestätigen")
        tap("Bestandsvorgang buchen")
        rule.waitUntil(20_000) {
            rule.onAllNodesWithTag("c10_stock_task_dialog").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(250_000L, db.foodDao().balance(batch))
        assertEquals(writes + 1, db.foodDao().operationCount())
        rule.onNodeWithTag("c10_stock_lot_detail_$batch").assertExists()
        rule.onAllNodesWithText("Neuen Vorgang beginnen").assertCountEquals(0)
    }

    @Test fun manualReceiptDraftCanProceedToSeparatePaymentWithoutResetButton() = runBlocking {
        val raw = "TESTMARKT\n30.10.2026\nTOFU 1,99 A\nSUMME 1,99"
        val model = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = LocalDataViewModel(store) as T
        })[LocalDataViewModel::class.java]
        mount { LocalDataContent(model, initialSection = "Erkennung", initialRecognitionMode = "Bon & OCR", showSectionNavigation = false) }
        rule.waitUntil(20_000) {
            rule.onAllNodesWithText("Bontext manuell eingeben / einfügen").fetchSemanticsNodes().size == 1
        }
        tapText("Bontext manuell eingeben / einfügen")
        rule.onNodeWithTag("receipt_manual_text").performScrollTo().performTextReplacement(raw)
        tap("Manuellen Bonentwurf speichern")
        rule.waitUntil(20_000) {
            rule.onAllNodesWithTag("c09_receipt_review_counts").fetchSemanticsNodes().size == 1 &&
                !model.saveState.value.busy && !model.saveState.value.succeeded
        }
        val scanId = model.selectedReceiptScan.value
        assertTrue(scanId.isNotBlank())
        assertEquals(raw, db.foodDao().receiptScan(scanId)?.rawText)
        assertTrue(db.foodDao().purchases().isEmpty())
        assertTrue(db.foodDao().planningBatches().isEmpty())
        rule.onAllNodesWithText("Neuen Vorgang beginnen").assertCountEquals(0)
        field("Grund / Herkunft der Bonbestätigung", "Betrag und Zahlung geprüft")
        tapText("Bonangaben geprüft und diesen Einkauf tatsächlich bezahlt · kein Lagerzugang")
        tap("Geprüften Bon als bezahlten Einkauf übernehmen")
        assertSaved(model)
        assertEquals(1, db.foodDao().purchases().size)
        assertTrue(db.foodDao().planningBatches().isEmpty())
    }

    @Test fun receiptQueueTakesConfirmedPaymentAndSeparateExplicitStorageToRoom() = runBlocking {
        val raw = "TESTMARKT\n30.10.2026\nTOFU 1,99 A\nSUMME 1,99"
        val version = store.rememberProduct("tofu", ProductInput("Tofu"))
        val location = store.addLocation("cold", "Kühlschrank", true)
        store.saveReceiptScan("review-id", raw, "MANUAL_TEXT")
        val model = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = LocalDataViewModel(store) as T
        })[LocalDataViewModel::class.java]
        mount { LocalDataContent(model, initialSection = "Erkennung", initialRecognitionMode = "Bon & OCR", showSectionNavigation = false) }
        tap("Bonentwurf prüfen review-i")
        tap("c09_receipt_back")
        assertTrue(db.foodDao().purchases().isEmpty()); assertTrue(db.foodDao().planningBatches().isEmpty())
        tap("Bonentwurf prüfen review-i")
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("c09_receipt_review_counts").fetchSemanticsNodes().size == 1 }
        field("Grund / Herkunft der Bonbestätigung", "Gedruckten Betrag und Zahlung geprüft")
        val paidConfirmation = "Bonangaben geprüft und diesen Einkauf tatsächlich bezahlt · kein Lagerzugang"
        tapText(paidConfirmation)
        rule.onNodeWithText(paidConfirmation).assertIsOn()
        tap("Geprüften Bon als bezahlten Einkauf übernehmen")
        assertSaved(model)
        assertEquals(1, db.foodDao().purchases().size); assertTrue(db.foodDao().planningBatches().isEmpty())
        val receipt = db.foodDao().receipts().single()
        assertEquals(199L, receipt.totalCents)
        val line = db.foodDao().receiptLines(receipt.id).single().id
        val suffix = line.take(8)
        tap("c09_receipt_open_purchases")
        rule.onAllNodesWithText("Neuen Vorgang beginnen").assertCountEquals(0)
        val statusTag = "c09_purchase_stock_${receipt.id}"
        rule.waitUntil(20_000) { rule.onAllNodesWithTag(statusTag).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithTag(statusTag).assertTextContains("1 ohne Lagerzugang")
        tapText("Position ins Lager buchen $suffix")
        tap("Kauf-Produktversion $suffix"); tap("choose_$version")
        tap("Kauf-Lagerort $suffix"); tap("choose_$location")
        field("Nutzbarer Zugang in g $suffix", "200")
        field("Mengenbasis der Position $suffix", "Packung gewogen")
        tapText("Nutzbare Menge und Einheit dieser Position geprüft $suffix")
        field("Grund des Positionszugangs $suffix", "Tatsächlich eingeräumt")
        assertTrue(db.foodDao().planningBatches().isEmpty())
        val stockConfirmation = "Diesen tatsächlichen Lagerzugang bestätigen $suffix"
        tapText(stockConfirmation)
        rule.onNodeWithText(stockConfirmation).assertIsOn()
        tap("Kaufposition buchen $suffix")
        assertSaved(model)
        rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag(statusTag) and hasText("1 eingelagert")).fetchSemanticsNodes().size == 1 }
        val actual = store.batches().first().single()
        assertEquals(200_000L, actual.stockAmount); assertEquals(version, actual.batch.versionId)
        assertEquals(1, db.foodDao().purchases().size); assertEquals(raw, db.foodDao().receiptScan("review-id")?.rawText)
    }
}
