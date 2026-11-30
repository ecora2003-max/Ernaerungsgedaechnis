package de.ernaehrung.demo

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.lifecycle.*
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.recognition.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.screens.LocalDataContent
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecognitionScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private lateinit var db: FoodDatabase
    private val models = ViewModelStore()
    private val clock = Instant.parse("2026-10-30T12:00:00Z").toEpochMilli()
    private val code = "3017620422003"
    private val raw = "TESTMARKT\n30.10.2026\nBIO TOFU 200 g 1,99 A\nUNGEKLAERT 2,98 B\nSUMME 4,97\nBAR 10,00\nRUECKGELD 5,03"
    @Before fun setup() { db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), FoodDatabase::class.java).build() }
    @After fun close() { models.clear(); db.close() }
    private fun mount(gateway: ProductLookupGateway = ProductLookupGateway { ProductLookup.NotFound(it) }, fontScale: Float = 1f): LocalDataViewModel {
        val model = ViewModelProvider(models, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>) = LocalDataViewModel(FoodStore(db) { clock }, gateway) as T
        })[LocalDataViewModel::class.java]
        rule.runOnUiThread { rule.activity.setContent { DemoTheme {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                Column(Modifier.verticalScroll(rememberScrollState())) { LocalDataContent(model, initialSection = "Erkennung") }
            }
        } } }
        rule.waitUntil(15_000) { rule.waitForIdle(); !model.state.value.loading && model.recognition.value.data != null }
        return model
    }
    private fun tap(text: String) = rule.onNodeWithText(text, substring = false).performScrollTo().performClick()
    private fun field(label: String, text: String) = rule.onNodeWithText(label, substring = false).performScrollTo().performTextReplacement(text)
    private fun choose(label: String, id: String) {
        rule.onNodeWithTag(label).performScrollTo().performClick()
        rule.onNodeWithTag("choose_$id").performScrollTo().performClick()
    }
    private fun saved(model: LocalDataViewModel) {
        rule.waitUntil(15_000) { rule.waitForIdle(); model.saveState.value.message != null }
        assertTrue(model.saveState.value.message, model.saveState.value.succeeded)
    }
    private fun waitSaveError(model: LocalDataViewModel) {
        rule.waitUntil(15_000) { rule.waitForIdle(); model.saveState.value.message != null }
        assertFalse(model.saveState.value.message, model.saveState.value.succeeded)
    }
    private fun source() = OpenFoodFactsClient.parse(code, """{"status":1,"product":{"code":"$code","product_name":"OFF Testtofu","brands":"Testmarke","quantity":"200 g","product_quantity":200,"product_quantity_unit":"g","nutriments":{"energy-kcal_100g":120,"proteins_100g":13.5,"fat_100g":0,"calcium_100g":0.12},"ingredients_text":"Testzutaten","allergens":"en:soybeans"}}""", clock)

    @Test fun knownBarcodeWorksOfflineAndDoesNotCallExternalProductService() {
        val calls = AtomicInteger()
        val version = runBlocking {
            val store = FoodStore(db) { clock }; val v = store.rememberProduct("p", ProductInput("Lokaler Testtofu"))
            store.saveAlias("a", AliasInput(v, code, null, AliasKind.BARCODE, reason = "Geprüft"), confirmed = true); v
        }
        val model = mount(ProductLookupGateway { calls.incrementAndGet(); throw java.io.IOException("Offline") })
        field("EAN / GTIN · führende Nullen erhalten", code); tap("Barcode im lokalen Katalog prüfen")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.aliasLookup.value.match != null }
        rule.onNodeWithTag("barcode_match_status").assertTextEquals("Eindeutig bestätigter Alias · aktuelle Artikelversion")
        assertEquals(version, model.aliasLookup.value.match!!.reusableVersionId); assertEquals(0, calls.get())
        tap("Katalogprodukt prüfen ${version.take(8)}")
        rule.onNodeWithText("Aktuelle Katalogfassung v1 · $version").assertExists()
        rule.onNodeWithText("Geprüfter Barcode · optional").assertTextContains(code)
        rule.onNodeWithText("Diesen Barcode ausdrücklich dieser Artikelversion zuordnen").assertIsOff()
        runBlocking { assertEquals(1, db.foodDao().allVersions().size); assertTrue(db.foodDao().purchases().isEmpty()); assertTrue(db.foodDao().planningBatches().isEmpty()) }
    }

    @Test fun historicalBarcodeOpensItsExactVersionAndChangingToCurrentNeverCopiesTheOldScan() {
        val store = FoodStore(db) { clock }
        val dao = db.foodDao()
        val (historic, current) = runBlocking {
            val original = ProductInput("Tofu frühere Sorte", brand = "Frühere Marke", packageAmount = 200_000L,
                proteinGrams = 12.0, source = Source.LABEL, quality = Quality.CONFIRMED, sourceDetail = "Altes Etikett")
            val v1 = store.rememberProduct("history-first", original)
            store.saveAlias("history-alias", AliasInput(v1, code, null, AliasKind.BARCODE, reason = "Alte Packung"), confirmed = true)
            val first = requireNotNull(dao.version(v1))
            val v2 = store.rememberProduct("history-next", original.copy(name = "Tofu aktuelle Sorte", packageAmount = 350_000L,
                proteinGrams = null, source = Source.USER, quality = Quality.UNKNOWN, sourceDetail = "Neue Packung"),
                first.productId, "Andere Rezeptur", first.id)
            first to requireNotNull(dao.version(v2))
        }
        val count = runBlocking { dao.operationCount() }
        val model = mount(ProductLookupGateway { error("Catalog lookup must stay local") })
        field("EAN / GTIN · führende Nullen erhalten", code)
        tap("Barcode im lokalen Katalog prüfen")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.aliasLookup.value.match != null }
        rule.onNodeWithTag("barcode_match_status").assertTextEquals("Bekannt, aber Version oder Bestätigung prüfen")
        assertNull(model.aliasLookup.value.match!!.reusableVersionId)
        tap("Katalogprodukt prüfen ${historic.id.take(8)}")
        assertTrue("Selecting the historical match unexpectedly opened the editable current product",
            rule.onAllNodes(hasText("Geprüfter Produktname") and hasText(current.name)).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag("Geprüftes Produkt speichern").assertDoesNotExist()
        rule.onNodeWithText("Historische Produktfassung v1 · ${historic.id}").assertExists()
        rule.onNodeWithText("Packungsmenge · 200 g").assertExists()
        rule.onNodeWithText("Altes Etikett").assertExists()
        tap("Nährwerte und weitere Angaben dieser Fassung")
        rule.onNodeWithText("12 g").assertExists()
        tap("Aktuelle Fassung v2 prüfen · ${current.name}")
        rule.onNodeWithText("Aktuelle Katalogfassung v2 · ${current.id}").assertExists()
        rule.onNodeWithText("Geprüfter Produktname").assertTextContains(current.name)
        rule.onNodeWithText("Katalog-Packungsmenge · optional").assertTextContains("350")
        rule.onNodeWithText("Geprüfter Barcode · optional").assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
        rule.onNodeWithText("Diesen Barcode ausdrücklich dieser Artikelversion zuordnen").assertDoesNotExist()
        rule.onNodeWithText("Produktvariante und Bezugsmenge/Einheit ausdrücklich geprüft").assertIsOff()
        runBlocking {
            assertEquals(count, dao.operationCount())
            assertEquals(historic, dao.version(historic.id))
            assertEquals(current, dao.version(current.id))
            assertEquals(historic.id, dao.aliases().single().versionId)
            assertNull(store.matchAlias(code, null, AliasKind.BARCODE).reusableVersionId)
            assertTrue(dao.purchases().isEmpty())
            assertTrue(dao.stockMovementSnapshotRows().isEmpty())
        }
    }

    @Test fun historicalNutrientDetailsKeepInvalidValuesUnknownAndPreserveKnownZero() {
        val store = FoodStore(db) { clock }
        val historic = runBlocking {
            val input = ProductInput("Alte Packung", energyKcal = 0.0, proteinGrams = 3.25,
                metadata = ProductMetadataInput(null, "Kategorie", "Zutaten geprüft", "Allergene geprüft"))
            val id = store.rememberProduct("legacy-values", input)
            store.saveAlias("legacy-code", AliasInput(id, code, null, AliasKind.BARCODE, reason = "Alte Packung"), confirmed = true)
            val productId = requireNotNull(db.foodDao().version(id)).productId
            store.rememberProduct("current-values", input.copy(name = "Neue Packung"), productId, "Neue Fassung", id)
            // Historical SQLite REAL values can predate the validation of current catalog writes.
            db.openHelper.writableDatabase.execSQL(
                "UPDATE product_versions SET fatGrams = ?, carbsGrams = ?, sugarGrams = ? WHERE id = ?",
                arrayOf(Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0, id))
            requireNotNull(db.foodDao().version(id))
        }
        assertEquals(Double.POSITIVE_INFINITY, historic.fatGrams)
        assertEquals(Double.NEGATIVE_INFINITY, historic.carbsGrams)
        val model = mount()
        field("EAN / GTIN · führende Nullen erhalten", code)
        tap("Barcode im lokalen Katalog prüfen")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.aliasLookup.value.match != null }
        tap("Katalogprodukt prüfen ${historic.id.take(8)}")
        val otherUnknowns = rule.onAllNodesWithText("unbekannt").fetchSemanticsNodes().size
        tap("Nährwerte und weitere Angaben dieser Fassung")
        rule.onNodeWithText("0 kcal").assertExists()
        rule.onNodeWithText("3,25 g").assertExists()
        rule.onAllNodesWithText("unbekannt").assertCountEquals(otherUnknowns + Nutrient.entries.size - 2)
        runBlocking { assertEquals(historic, db.foodDao().version(historic.id)) }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun externalProductReviewPersistsEditedValuesSourceUnknownsAndBarcodeOnlyAfterExplicitConfirmation() {
        val calls = AtomicInteger(); val model = mount(ProductLookupGateway { calls.incrementAndGet(); source() }, fontScale = 1.3f)
        field("EAN / GTIN · führende Nullen erhalten", code); tap("Produktdaten bei Open Food Facts abfragen")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.externalLookup.value.result is ProductLookup.Found }
        runBlocking { assertTrue(db.foodDao().allVersions().isEmpty()) }
        tap("Quellenwerte prüfen und bearbeiten")
        field("Geprüft: Protein in g · optional", "16")
        field("Grund / Quelle der geprüften Produktangaben", "Variante und Quelle geprüft")
        tap("Geprüftes Produkt speichern"); waitSaveError(model)
        runBlocking { assertTrue(db.foodDao().allVersions().isEmpty()); assertTrue(db.foodDao().aliases().isEmpty()) }
        tap("Produktvariante und Bezugsmenge/Einheit ausdrücklich geprüft")
        tap("Diesen Barcode ausdrücklich dieser Artikelversion zuordnen")
        tap("Diese Produktangaben speichern · kein Einkauf und kein Lagerzugang")
        tap("Geprüftes Produkt speichern"); saved(model)
        rule.onNodeWithTag("Geprüftes Produkt speichern").assertIsNotEnabled()
        runBlocking {
            val dao = db.foodDao(); val v = dao.allVersions().single()
            assertEquals("OFF Testtofu", v.name); assertEquals(16.0, v.proteinGrams!!, 0.0); assertEquals(0.0, v.fatGrams!!, 0.0)
            assertNull(v.saltGrams); assertEquals(120.0, v.calciumMg!!, 1e-9); assertEquals(Source.USER, v.source)
            assertEquals(Quality.UNKNOWN, v.quality); assertEquals("Testzutaten", v.ingredients); assertTrue(v.sourceDetail!!.contains("Open Food Facts"))
            assertEquals(v.id, FoodStore(db).matchAlias(code, null, AliasKind.BARCODE).reusableVersionId)
            assertTrue(dao.purchases().isEmpty()); assertTrue(dao.planningBatches().isEmpty()); assertEquals(0, dao.consumptionCount())
        }
        assertEquals(1, calls.get())
        tap("Katalog"); field("Lokalen Produktkatalog durchsuchen", "Testmarke")
        rule.onNodeWithText("OFF Testtofu", substring = false).performScrollTo().assertExists()
        capture("phase5-product-small-large-text")
    }

    private fun saveEditedSource(labelVerified: Boolean = false, edit: () -> Unit): ProductVersionEntity {
        val model = mount(ProductLookupGateway { source() })
        field("EAN / GTIN · führende Nullen erhalten", code)
        tap("Produktdaten bei Open Food Facts abfragen")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.externalLookup.value.result is ProductLookup.Found }
        tap("Quellenwerte prüfen und bearbeiten")
        edit()
        tap("Produktvariante und Bezugsmenge/Einheit ausdrücklich geprüft")
        if (labelVerified) tap("Angaben zusätzlich am tatsächlichen Etikett geprüft")
        field("Grund / Quelle der geprüften Produktangaben", "Geprüfter synthetischer Testfall")
        tap("Diese Produktangaben speichern · kein Einkauf und kein Lagerzugang")
        tap("Geprüftes Produkt speichern"); saved(model)
        return runBlocking {
            val dao = db.foodDao()
            assertTrue(dao.aliases().isEmpty())
            assertTrue(dao.purchases().isEmpty())
            dao.allVersions().single().also {
                val original = (source() as ProductLookup.Found).draft
                assertTrue(it.sourceDetail.orEmpty().contains(OpenFoodFactsClient.sourceDetail(original)))
            }
        }
    }

    @Test fun unchangedOffNumbersAndEquivalentGtinRetainTheirActualSource() {
        val row = saveEditedSource {
            field("Geprüft: Protein in g · optional", "13,500")
            field("Katalog-Packungsmenge · optional", "200,000")
            field("Geprüfter Barcode · optional", "0$code")
        }
        assertEquals(Source.OPEN_FOOD_FACTS, row.source)
        assertEquals(Quality.SOURCED, row.quality)
        assertNull(row.saltGrams)
        assertEquals(0.0, row.fatGrams!!, 0.0)
    }

    @Test fun aDifferentBarcodeCannotInheritTheQueriedVariantAsItsSource() {
        val row = saveEditedSource { field("Geprüfter Barcode · optional", "4006381333931") }
        assertEquals("4006381333931", row.barcode)
        assertEquals(Source.USER, row.source)
        assertEquals(Quality.UNKNOWN, row.quality)
    }

    @Test fun aDifferentPackageCannotClaimThePublishedPackageSize() {
        val row = saveEditedSource { field("Katalog-Packungsmenge · optional", "250") }
        assertEquals(250_000L, row.packageAmount)
        assertEquals(Source.USER, row.source)
        assertEquals(Quality.UNKNOWN, row.quality)
    }

    @Test fun aDifferentProductNameCannotInheritTheQueriedVariantAsItsSource() {
        val row = saveEditedSource { field("Geprüfter Produktname", "Andere Rezeptur") }
        assertEquals("Andere Rezeptur", row.name)
        assertEquals(Source.USER, row.source)
        assertEquals(Quality.UNKNOWN, row.quality)
    }

    @Test fun newPackageSizeNeedsFreshVariantAndBarcodeApprovalBeforeItCanCreateAnAlias() {
        val model = mount(ProductLookupGateway { source() })
        field("EAN / GTIN · führende Nullen erhalten", code)
        tap("Produktdaten bei Open Food Facts abfragen")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.externalLookup.value.result is ProductLookup.Found }
        tap("Quellenwerte prüfen und bearbeiten")
        val variant = "Produktvariante und Bezugsmenge/Einheit ausdrücklich geprüft"
        val barcode = "Diesen Barcode ausdrücklich dieser Artikelversion zuordnen"
        val saveCheck = "Diese Produktangaben speichern · kein Einkauf und kein Lagerzugang"
        val save = "Geprüftes Produkt speichern"
        field("Grund / Quelle der geprüften Produktangaben", "Größenvariante geprüft")
        tap(variant); tap(barcode)
        field("Katalog-Packungsmenge · optional", "200,000")
        rule.onNodeWithText(variant).assertIsOn()
        rule.onNodeWithText(barcode).assertIsOn()
        field("Katalog-Packungsmenge · optional", "250")
        tap(saveCheck); tap(save)
        rule.waitUntil(15_000) { rule.waitForIdle(); model.saveState.value.message != null }
        runBlocking {
            assertTrue("An old approval created a barcode alias for the changed pack", db.foodDao().aliases().isEmpty())
            assertTrue(db.foodDao().allVersions().isEmpty())
        }
        rule.onNodeWithText(variant).assertIsOff()
        rule.onNodeWithText(barcode).assertIsOff()
        tap(variant); tap(barcode)
        choose("Geprüfte Basiseinheit", BaseUnit.MILLILITRE.name)
        rule.onNodeWithText(variant).assertIsOff()
        rule.onNodeWithText(barcode).assertIsOff()
        choose("Geprüfte Basiseinheit", BaseUnit.GRAM.name)
        tap(variant); tap(barcode); tap(saveCheck); tap(save); saved(model)
        runBlocking {
            val version = db.foodDao().allVersions().single()
            assertEquals(250_000L, version.packageAmount)
            assertEquals(Source.USER, version.source)
            assertEquals(version.id, FoodStore(db).matchAlias(code, null, AliasKind.BARCODE).reusableVersionId)
            assertTrue(db.foodDao().purchases().isEmpty())
        }
    }

    @Test fun editingCategoryAfterLabelVerificationRequiresFreshLabelEvidence() {
        val row = saveEditedSource {
            tap("Angaben zusätzlich am tatsächlichen Etikett geprüft")
            tap("Weitere geprüfte Nährstoffe und Zutaten")
            field("Geprüfte Kategorie · optional", "Neue Kategorie")
            tap("Weitere geprüfte Nährstoffe und Zutaten")
        }
        assertEquals("Neue Kategorie", row.category)
        assertEquals(Source.USER, row.source)
        assertEquals(Quality.UNKNOWN, row.quality)
    }

    @Test fun aCorrectionExplicitlyCheckedAgainstTheLabelKeepsThatIndependentSource() {
        val row = saveEditedSource(labelVerified = true) { field("Geprüft: Protein in g · optional", "16") }
        assertEquals(16.0, row.proteinGrams!!, 0.0)
        assertEquals(Source.LABEL, row.source)
        assertEquals(Quality.CONFIRMED, row.quality)
    }

    @Test fun failedExternalLookupLeavesManualProductEntryAvailableWithoutInventingFacts() {
        val model = mount(ProductLookupGateway { throw java.io.IOException("Offline") })
        field("EAN / GTIN · führende Nullen erhalten", code); tap("Produktdaten bei Open Food Facts abfragen")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.externalLookup.value.error != null }
        rule.onNodeWithText("Produktabfrage: Offline").performScrollTo().assertExists()
        tap("Produkt manuell erfassen"); field("Geprüfter Produktname", "Manueller Testtofu")
        choose("Geprüfte Basiseinheit", BaseUnit.GRAM.name)
        field("Grund / Quelle der geprüften Produktangaben", "Manuell ohne Netz")
        tap("Produktvariante und Bezugsmenge/Einheit ausdrücklich geprüft")
        tap("Diese Produktangaben speichern · kein Einkauf und kein Lagerzugang")
        tap("Geprüftes Produkt speichern"); saved(model)
        runBlocking {
            val v = db.foodDao().allVersions().single()
            assertEquals("Manueller Testtofu", v.name); assertEquals(Source.USER, v.source); assertNull(v.energyKcal); assertNull(v.proteinGrams)
            assertTrue(db.foodDao().aliases().isEmpty()); assertTrue(db.foodDao().purchases().isEmpty())
        }
    }

    @Test fun printedUnitAmountIsCorrectableWithoutSilentlyReplacingPaymentLineOrCreatingHistoricalPrices() {
        val original = "TESTMARKT\n30.10.2026\nTOFU 2 x 1,49 € 2,98 A\nPFAND 2 x 0,25 € 0,50 A\nSUMME 3,48"
        runBlocking { FoodStore(db) { clock }.saveReceiptScan("unit-test-scan", original, "MANUAL_TEXT", null) }
        val model = mount()
        tap("Bon & OCR"); tap("Bonentwurf prüfen unit-tes")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.review != null }
        tap("Bonposition 1 prüfen")
        rule.onNodeWithTag("receipt_unit_price_0").performScrollTo().assertTextContains("1,49")
        rule.onNodeWithTag("receipt_unit_price_0").performTextReplacement("1,39")
        rule.onNodeWithText("Geprüfter Positionsbetrag 1 in EUR · optional").assertTextContains("2,98")
        rule.onNodeWithText("Geprüfter bezahlter Gesamtbetrag in EUR · optional").assertTextContains("3,48")
        rule.onNodeWithTag("receipt_apply_unit_0").performScrollTo().performClick()
        rule.onNodeWithText("Geprüfter Positionsbetrag 1 in EUR · optional").assertTextContains("2,78")
        rule.onNodeWithText("Geprüfter bezahlter Gesamtbetrag in EUR · optional").assertTextContains("3,48")
        rule.onNodeWithText("Gelesener Originaltext 1 · optional").assertTextContains("TOFU 2 x 1,49 € 2,98 A")
        field("Gelesener Originaltext 1 · optional", "Manuell geänderte Position")
        rule.onNodeWithTag("receipt_unit_price_0").assertDoesNotExist()
        rule.onNodeWithText("Einzelpreis aus der Bonzeile ungeklärt.").assertExists()
        field("Gelesener Originaltext 1 · optional", "TOFU 2 x 1,49 € 2,98 A")
        rule.onNodeWithTag("receipt_unit_price_0").assertTextContains("1,49")
        assertEquals(original, model.receiptReview.value.review?.draft?.scan?.rawText)
        runBlocking {
            assertTrue(db.foodDao().purchases().isEmpty())
            assertTrue(db.foodDao().allPaidPrices().isEmpty())
            assertTrue(db.foodDao().stockMovementSnapshotRows().isEmpty())
        }
    }

    @Test fun editingTheCountedSourceLineDropsItsAliasStatusAndPreservesTheStoredScan() {
        val row = "BIO TOFU 2 x 1,49 2,98 A"
        val raw = "TESTMARKT\n$row\nSUMME 2,98"
        val key = "raw-edit"
        val dao = db.foodDao()
        val version = runBlocking {
            val store = FoodStore(db) { clock }
            val id = store.rememberProduct("product", ProductInput("Naturtofu"))
            store.saveAlias("alias", AliasInput(id, "BIO TOFU", "TESTMARKT", AliasKind.RECEIPT,
                reason = "Synthetische Originalzeile geprüft"), confirmed = true)
            store.saveReceiptScan(key, raw, "MANUAL_TEXT")
            id
        }
        val before = runBlocking { dao.operationCount() }
        val storedScan = runBlocking { requireNotNull(dao.receiptScan(key)) }
        val scanOperation = runBlocking { requireNotNull(dao.operation(key)) }
        assertEquals(raw, storedScan.rawText)
        val picker = "Produktvorschlag der Bonposition 1"
        val confirmedAlias = "Eindeutig bestätigter Alias · aktuelle Artikelversion"
        val sourceField = "Gelesener Originaltext 1 · optional"
        val model = mount()
        tap("Bon & OCR")
        tap("Bonentwurf prüfen $key")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.review != null }
        tap("Bonposition 1 prüfen")
        rule.onNodeWithText(confirmedAlias).assertExists()
        rule.onNodeWithTag(picker).assertTextContains("Naturtofu · v1 · ${version.take(8)}")
        field(sourceField, "ANDERE WARE 2 x 1,49 2,98 A")
        rule.onNodeWithText("Aliasgrundlage geändert · Produktzuordnung neu prüfen").assertExists()
        rule.onNodeWithText(confirmedAlias).assertDoesNotExist()
        rule.onNodeWithText("Automatischen Aliasvorschlag manuell geändert.", substring = true).assertDoesNotExist()
        rule.onNodeWithTag(picker).assertTextContains("Produktversion ungeklärt")
        rule.onNodeWithTag("receipt_unit_price_0").assertDoesNotExist()
        field(sourceField, row)
        rule.onNodeWithTag("receipt_unit_price_0").assertTextContains("1,49")
        rule.onNodeWithText("Produktzuordnung erneut prüfen").assertExists()
        rule.onNodeWithTag(picker).assertTextContains("Produktversion ungeklärt")
        runBlocking {
            assertEquals(storedScan, dao.receiptScan(key))
            assertEquals(scanOperation, dao.operation(key))
            assertNull(dao.scanResolution(key))
            assertEquals(before, dao.operationCount())
            assertTrue(dao.purchases().isEmpty())
            assertTrue(dao.stockMovementSnapshotRows().isEmpty())
            assertTrue(dao.allPaidPrices().isEmpty())
        }
    }

    private val correctedScan = "TESTMARKT\n30.10.2026\nTOFU 200 g 1,99 A\nHAFER 400 g 2,00 B\nSUMME 3,99"
    private val riceLine = "REIS 500 g 1,99 A"
    private val firstPicker = "Produktvorschlag der Bonposition 1"
    private val depositHint = "Automatische Prüfung: Pfand ist kein Warenpreis. Position und Zahlungsbetrag gesondert prüfen."

    private fun openClassifiedReceipt(row: String): ReceiptScanEntity {
        val raw = "TESTMARKT\n30.10.2026\n$row\nSUMME 0,25"
        val stored = runBlocking {
            FoodStore(db) { clock }.saveReceiptScan("kindtest", raw, "MANUAL_TEXT")
            requireNotNull(db.foodDao().receiptScan("kindtest"))
        }
        val model = mount()
        tap("Bon & OCR")
        tap("Bonentwurf prüfen kindtest")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.review != null }
        tap("Bonposition 1 prüfen")
        rule.onNodeWithText("Gelesener Originaltext 1 · optional").assertTextContains(row)
        return stored
    }

    private fun assertClassificationLeftPaymentAndScanUntouched(stored: ReceiptScanEntity) {
        rule.onNodeWithText("Geprüfter Positionsbetrag 1 in EUR · optional").assertTextContains("0,25")
        rule.onNodeWithText("Geprüfter bezahlter Gesamtbetrag in EUR · optional").assertTextContains("0,25")
        rule.onNodeWithTag(firstPicker).assertTextContains("Produktversion ungeklärt")
        runBlocking {
            val dao = db.foodDao()
            assertEquals(stored, dao.receiptScan(stored.operationId))
            assertNull(dao.scanResolution(stored.operationId))
            assertEquals(1, dao.operationCount())
            assertTrue(dao.purchases().isEmpty() && dao.allPaidPrices().isEmpty() && dao.stockMovementSnapshotRows().isEmpty())
        }
    }

    @Test fun correctingAReadDepositLineToRiceRemovesItsObsoleteDepositWarning() {
        val stored = openClassifiedReceipt("FLASCHE LEERGUT 0,25 A")
        rule.onNodeWithText(depositHint).assertExists()
        field("Gelesener Originaltext 1 · optional", "REIS 0,50 A")
        rule.onNodeWithText(depositHint).assertDoesNotExist()
        field("Gelesener Originaltext 1 · optional", "FLASCHE LEERGUT 0,25 A")
        rule.onNodeWithText(depositHint).assertExists()
        assertClassificationLeftPaymentAndScanUntouched(stored)
    }

    @Test fun correctingAReadRiceLineToDepositShowsItsWarningWithoutChangingPayment() {
        val stored = openClassifiedReceipt("REIS 0,25 A")
        rule.onNodeWithText(depositHint).assertDoesNotExist()
        field("Gelesener Originaltext 1 · optional", "PFAND 0,50 A")
        rule.onNodeWithText(depositHint).assertExists()
        assertClassificationLeftPaymentAndScanUntouched(stored)
    }

    private fun openReceiptWithManuallyChosenTofu(): Pair<LocalDataViewModel, String> {
        val store = FoodStore(db) { clock }
        val tofu = runBlocking {
            val tofu = store.rememberProduct("tofu", ProductInput("Testtofu"))
            val oats = store.rememberProduct("hafer", ProductInput("Testhafer"))
            store.rememberProduct("reis", ProductInput("Testreis"))
            store.saveAlias("hafer-alias", AliasInput(oats, "HAFER 400 g", "TESTMARKT", AliasKind.RECEIPT,
                reason = "Zweite Packung geprüft"), confirmed = true)
            store.saveReceiptScan("twofoods", correctedScan, "MANUAL_TEXT")
            tofu
        }
        val model = mount()
        tap("Bon & OCR"); tap("Bonentwurf prüfen twofoods")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.review != null }
        tap("Bonposition 1 prüfen")
        choose(firstPicker, tofu)
        rule.onNodeWithText("Gedruckte Mengenangabe: 200 g · Lagerbasis bleibt ungeklärt").assertExists()
        return model to tofu
    }

    @Test fun replacingReceiptIdentityAfterManualSelectionSavesOnlyTheUnchangedOtherProduct() {
        val (model, tofu) = openReceiptWithManuallyChosenTofu()
        val oats = requireNotNull(model.receiptReview.value.review?.matches?.get(1)?.reusableVersionId)
        field("Gelesener Originaltext 1 · optional", riceLine)
        field("Geprüfte Positionsbezeichnung 1", "Reis")
        field("Grund / Herkunft der Bonbestätigung", "Erste Warenzeile am Testbon korrigiert")
        tap("Bonangaben geprüft und diesen Einkauf tatsächlich bezahlt · kein Lagerzugang")
        tap("Geprüften Bon als bezahlten Einkauf übernehmen"); saved(model)
        runBlocking {
            val dao = db.foodDao()
            val receipt = dao.receipts().single()
            val rows = dao.receiptLines(receipt.id)
            val corrected = rows.single { it.originalText == riceLine }
            assertEquals("Reis", corrected.interpretedName)
            assertNull("Corrected rice line still records the previously chosen tofu ($tofu)", corrected.versionId)
            assertEquals(199L, corrected.totalCents)
            assertEquals(oats, rows.single { it.originalText == "HAFER 400 g 2,00 B" }.versionId)
            assertEquals(399L, receipt.totalCents)
            assertEquals(correctedScan, dao.receiptScan("twofoods")?.rawText)
            assertEquals(1, dao.purchases().size)
            assertTrue(dao.stockMovementSnapshotRows().isEmpty() && dao.allPaidPrices().isEmpty())
        }
    }

    @Test fun changedReceiptSourceDropsOldPrintedQuantityAndOnlyFreshChoiceSurvivesPriceEditing() {
        val (model, tofu) = openReceiptWithManuallyChosenTofu()
        field("Gelesener Originaltext 1 · optional", riceLine)
        rule.onNodeWithText("Gedruckte Mengenangabe: 200 g · Lagerbasis bleibt ungeklärt").assertDoesNotExist()
        rule.onNodeWithTag(firstPicker).assertTextContains("Produktversion ungeklärt")
        val rice = model.state.value.versions.single { it.name == "Testreis" }
        choose(firstPicker, tofu)
        field("Geprüfte Positionsbezeichnung 1", "Geprüfter Reis")
        rule.onNodeWithTag(firstPicker).assertTextContains("Produktversion ungeklärt")
        choose(firstPicker, rice.id)
        rule.onNodeWithText("Produktversion zur korrigierten Position manuell gewählt").assertExists()
        field("Geprüfter Positionsbetrag 1 in EUR · optional", "2,01")
        rule.onNodeWithTag(firstPicker).assertTextContains("Testreis · v1 · ${rice.id.take(8)}")
        runBlocking {
            assertEquals(correctedScan, db.foodDao().receiptScan("twofoods")?.rawText)
            assertTrue(db.foodDao().purchases().isEmpty())
        }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-mdpi")
    fun multilineReceiptReviewUsesMerchantAliasKeepsUnresolvedLineAndWritesOnlyEditedConfirmedPayment() {
        val version = runBlocking {
            val store = FoodStore(db) { clock }; val v = store.rememberProduct("p", ProductInput("Testtofu"))
            store.saveAlias("alias", AliasInput(v, "BIO TOFU 200 g", "TESTMARKT", AliasKind.RECEIPT, reason = "Geprüft"), confirmed = true); v
        }
        val model = mount(fontScale = 1.3f)
        tap("Bon & OCR"); tap("Bontext manuell eingeben / einfügen")
        rule.onNodeWithTag("receipt_manual_text").performScrollTo().performTextInput(raw)
        tap("Manuellen Bonentwurf speichern"); saved(model)
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.review != null }
        val scan = model.receiptReview.value.review!!.draft.scan.operationId
        runBlocking { assertTrue(db.foodDao().receipts().isEmpty()); assertTrue(db.foodDao().purchases().isEmpty()); assertEquals(raw, db.foodDao().receiptScan(scan)!!.rawText) }
        tap("Neuen Vorgang beginnen")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.review != null }
        field("Geprüfter bezahlter Gesamtbetrag in EUR · optional", "4,50")
        field("Grund / Herkunft der Bonbestätigung", "Tatsächlichen Testbetrag geprüft")
        tap("Geprüften Bon als bezahlten Einkauf übernehmen"); waitSaveError(model)
        runBlocking { assertTrue(db.foodDao().purchases().isEmpty()) }
        tap("Bonangaben geprüft und diesen Einkauf tatsächlich bezahlt · kein Lagerzugang")
        tap("Geprüften Bon als bezahlten Einkauf übernehmen"); saved(model)
        runBlocking {
            val dao = db.foodDao(); val receipt = dao.receipts().single(); val lines = dao.receiptLines(receipt.id)
            assertEquals(450L, receipt.totalCents); assertEquals(2, lines.size)
            assertEquals(version, lines.single { it.interpretedName == "BIO TOFU 200 g" }.versionId)
            assertNull(lines.single { it.interpretedName == "UNGEKLAERT" }.versionId)
            assertTrue(lines.all { it.amount == null && it.stockOperationId == null })
            assertEquals(raw, dao.receiptScan(scan)!!.rawText); assertTrue(dao.planningBatches().isEmpty()); assertEquals(0, dao.consumptionCount())
            assertEquals(1, dao.purchases().size)
        }
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.resolved }
        rule.onNodeWithText("Dieser Bonentwurf wurde bereits übernommen oder verworfen. Gespeicherte Käufe stehen unter Käufe; Lagerzugänge dort separat bestätigen.").performScrollTo()
        tap("Kauf und private Preisprüfung öffnen ${scan.take(8)}")
        rule.onNodeWithText("Käufe und Ausgaben", substring = false).assertExists()
        field("Ausgaben ab JJJJ-MM-TT", "2026-10-01")
        field("Ausgaben bis JJJJ-MM-TT", "2026-10-30")
        tap("Ausgabenzeitraum anzeigen")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.expenses.value.report?.purchases?.size == 1 }
        val paidLine = runBlocking { db.foodDao().receiptLines(db.foodDao().receipts().single().id).first { it.versionId == version } }
        tap("Privaten Bezahlpreis prüfen ${paidLine.id.take(8)}")
        rule.onNodeWithText("Privaten historischen Preis ausdrücklich bestätigen ${paidLine.id.take(8)}").assertExists()
        capture("phase5-receipt-small-large-text")
    }

    @Test fun discardedReceiptNeverOffersPaidPriceHandoff() {
        runBlocking { FoodStore(db) { clock }.saveReceiptScan("discard-scan", raw, "MANUAL_TEXT") }
        val model = mount()
        tap("Bon & OCR")
        tap("Bonentwurf prüfen discard-")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.review != null }
        tap("Diesen Bonentwurf verwerfen")
        field("Grund / Herkunft der Bonbestätigung", "Kein eigener Einkauf")
        tap("Bonentwurf ausdrücklich verwerfen")
        tap("Bonentwurf verwerfen")
        saved(model)
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.resolved }
        rule.onAllNodesWithText("Kauf und private Preisprüfung öffnen discard-").assertCountEquals(0)
        runBlocking {
            assertTrue(db.foodDao().purchases().isEmpty())
            assertTrue(db.foodDao().allPaidPrices().isEmpty())
        }
    }

    @Test fun changingGuessedMerchantClearsAutomaticAliasBeforePaymentButPreservesOriginalScan() {
        runBlocking {
            val store = FoodStore(db) { clock }; val v = store.rememberProduct("p", ProductInput("Testtofu"))
            store.saveAlias("alias", AliasInput(v, "BIO TOFU 200 g", "TESTMARKT", AliasKind.RECEIPT, reason = "Geprüft"), confirmed = true)
            store.saveReceiptScan("scan", raw, "MANUAL_TEXT")
        }
        val model = mount(); tap("Bon & OCR")
        tap("Bonentwurf prüfen scan")
        rule.waitUntil(15_000) { rule.waitForIdle(); model.receiptReview.value.review != null }
        assertNotNull(model.receiptReview.value.review!!.matches.first().reusableVersionId)
        field("Geprüfter Bon-Händler · optional", "Anderer Händler")
        field("Grund / Herkunft der Bonbestätigung", "Händler am Original korrigiert")
        tap("Bonangaben geprüft und diesen Einkauf tatsächlich bezahlt · kein Lagerzugang")
        tap("Geprüften Bon als bezahlten Einkauf übernehmen"); saved(model)
        runBlocking {
            val receipt = db.foodDao().receipts().single()
            assertEquals("Anderer Händler", receipt.merchant)
            assertTrue(db.foodDao().receiptLines(receipt.id).all { it.versionId == null })
            assertEquals(raw, db.foodDao().receiptScan("scan")!!.rawText); assertTrue(db.foodDao().planningBatches().isEmpty())
        }
    }

    @Test fun aliasUiSavesAndRetiresAnExplicitDecisionAcrossNewOperationWithoutStockEffects() {
        val version = runBlocking { FoodStore(db).rememberProduct("p", ProductInput("Testtofu")) }
        val model = mount(); tap("Aliase"); tap("Alias anlegen / berichtigen / zurücknehmen")
        field("Aliastext / Barcode", "BIO TOFU"); field("Händlerbindung des Alias · optional", "Testmarkt")
        choose("Artikelversion des Alias", version); field("Grund der Aliasentscheidung", "Eindeutig geprüft")
        tap("Diese genaue Produktzuordnung ausdrücklich bestätigen"); tap("Aliasentscheidung speichern"); saved(model)
        val first = runBlocking { db.foodDao().aliases().single().id }
        tap("Neuen Vorgang beginnen"); tap("Alias anlegen / berichtigen / zurücknehmen")
        choose("Vorhandene Aliasentscheidung", first)
        tap("Diese Zuordnung weiter verwenden"); field("Grund der Aliasentscheidung", "Falsche Zuordnung zurückgenommen")
        tap("Diese genaue Produktzuordnung ausdrücklich bestätigen"); tap("Aliasentscheidung speichern"); saved(model)
        runBlocking {
            assertEquals(2, db.foodDao().aliases().size)
            assertNull(FoodStore(db).matchAlias("BIO TOFU", "Testmarkt", AliasKind.RECEIPT).reusableVersionId)
            assertTrue(db.foodDao().purchases().isEmpty()); assertTrue(db.foodDao().planningBatches().isEmpty())
        }
    }
    private fun capture(name: String) = rule.runOnUiThread {
        val view = rule.activity.window.decorView
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        val file = java.io.File("build/reports/demo-screenshots/$name.png"); file.parentFile!!.mkdirs()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
}
