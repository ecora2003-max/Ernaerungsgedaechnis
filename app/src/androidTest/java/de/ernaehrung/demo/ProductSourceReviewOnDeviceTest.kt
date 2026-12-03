package de.ernaehrung.demo

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.ernaehrung.demo.data.local.AliasKind
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import de.ernaehrung.demo.data.local.Quality
import de.ernaehrung.demo.data.local.Source
import de.ernaehrung.demo.data.recognition.OpenFoodFactsClient
import de.ernaehrung.demo.data.recognition.ProductLookup
import de.ernaehrung.demo.data.recognition.ProductLookupGateway
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.screens.LocalDataContent
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProductSourceReviewOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun editedLookupCannotKeepTheSourceOrAnOldPackAliasWithoutFreshReview() = runBlocking {
        prepareUnlockedTestDevice()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(target, FoodDatabase::class.java).build()
        val store = FoodStore(db)
        val code = "3017620422003"
        val response = """{"status":1,"product":{"code":"$code","product_name":"Synthetischer Testtofu",
            "product_quantity":200,"product_quantity_unit":"g","quantity":"200 g",
            "nutriments":{"proteins_100g":13.5,"fat_100g":0}}}"""
        val fetchedAt = 1_790_000_000_000L
        val original = (OpenFoodFactsClient.parse(code, response, fetchedAt) as ProductLookup.Found).draft
        val sourceDetail = OpenFoodFactsClient.sourceDetail(original)
        val requests = CopyOnWriteArrayList<String>()
        val model = LocalDataViewModel(store, ProductLookupGateway { queried ->
            requests.add(queried)
            OpenFoodFactsClient.parse(queried, response, fetchedAt)
        })
        var focus: FocusManager? = null
        val variant = "Produktvariante und Bezugsmenge/Einheit ausdrücklich geprüft"
        val barcode = "Diesen Barcode ausdrücklich dieser Artikelversion zuordnen"
        val saveCheck = "Diese Produktangaben speichern · kein Einkauf und kein Lagerzugang"
        fun finishEditing() = finishDeviceTextEditing(compose) { focus?.clearFocus(force = true) }
        fun tap(label: String) {
            compose.waitUntil(25_000) { compose.onAllNodes(hasText(label)).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(label).performScrollTo().performClick()
        }
        fun edit(label: String, value: String) {
            compose.onNodeWithText(label).performScrollTo().performTextReplacement(value)
            finishEditing()
        }
        fun query(expectedRequests: Int) {
            tap("Produktdaten bei Open Food Facts abfragen")
            compose.waitUntil(25_000) { requests.size == expectedRequests && model.externalLookup.value.result is ProductLookup.Found }
            tap("Quellenwerte prüfen und bearbeiten")
        }
        fun save(expected: Boolean) {
            tap(saveCheck)
            tap("Geprüftes Produkt speichern")
            compose.waitUntil(25_000) { !model.saveState.value.busy && model.saveState.value.message != null }
            assertEquals(model.saveState.value.message, expected, model.saveState.value.succeeded)
        }
        try {
            compose.runOnUiThread { compose.activity.setContent { DemoTheme {
                focus = LocalFocusManager.current
                Column(Modifier.systemBarsPadding().imePadding().verticalScroll(rememberScrollState())) {
                    LocalDataContent(model, "Erkennung", "Barcode & Produkt")
                }
            } } }
            compose.waitUntil(25_000) { !model.state.value.loading && model.recognition.value.data != null }
            val dao = db.foodDao()
            edit("EAN / GTIN · führende Nullen erhalten", code)
            assertTrue(requests.isEmpty())
            query(1)
            assertTrue(dao.allVersions().isEmpty())
            edit("Geprüft: Protein in g · optional", "16")
            edit("Grund / Quelle der geprüften Produktangaben", "Abweichende Testpackung")
            tap(variant)
            tap(barcode)
            edit("Katalog-Packungsmenge · optional", "200,000")
            compose.onNodeWithText(variant).assertIsOn()
            compose.onNodeWithText(barcode).assertIsOn()
            edit("Katalog-Packungsmenge · optional", "250")
            compose.onNodeWithText(variant).assertIsOff()
            compose.onNodeWithText(barcode).assertIsOff()
            save(false)
            assertEquals(0, dao.operationCount())
            assertTrue(dao.aliases().isEmpty())
            assertTrue(dao.allVersions().isEmpty())
            tap(variant)
            save(true)
            val first = dao.allVersions().single()
            assertEquals(Source.USER, first.source)
            assertEquals(Quality.UNKNOWN, first.quality)
            assertEquals(250_000L, first.packageAmount)
            assertEquals(16.0, first.proteinGrams!!, 0.0)
            assertEquals(0.0, first.fatGrams!!, 0.0)
            assertNull(first.saltGrams)
            assertTrue(first.sourceDetail.orEmpty().contains(sourceDetail))
            assertTrue(dao.aliases().isEmpty())
            assertNull(store.matchAlias(code, null, AliasKind.BARCODE).reusableVersionId)

            tap("Neuen Vorgang beginnen")
            query(2)
            compose.waitUntil(25_000) { model.state.value.catalog.any { it.version.id == first.id } }
            compose.onNodeWithTag("Produktidentität für geprüfte Angaben").performScrollTo().performClick()
            compose.onNodeWithTag("choose_${first.productId}").performScrollTo().performClick()
            edit("Katalog-Packungsmenge · optional", "250")
            edit("Geprüft: Protein in g · optional", "16")
            edit("Grund / Quelle der geprüften Produktangaben", "Testetikett nachgesehen")
            tap(variant)
            tap(barcode)
            tap("Angaben zusätzlich am tatsächlichen Etikett geprüft")
            save(true)
            val versions = dao.allVersions().sortedBy { it.revision }
            assertEquals(2, versions.size)
            assertEquals(first, versions.first())
            val verified = versions.last()
            assertEquals(first.productId, verified.productId)
            assertEquals(2, verified.revision)
            assertEquals(Source.LABEL, verified.source)
            assertEquals(Quality.CONFIRMED, verified.quality)
            assertEquals(250_000L, verified.packageAmount)
            assertEquals(16.0, verified.proteinGrams!!, 0.0)
            assertTrue(verified.sourceDetail.orEmpty().contains(sourceDetail))
            assertEquals(verified.id, dao.aliases().single().versionId)
            assertEquals(verified.id, store.matchAlias(code, null, AliasKind.BARCODE).reusableVersionId)
            assertEquals(listOf(code, code), requests.toList())
            assertTrue(dao.purchases().isEmpty())
            assertTrue(dao.stockMovementSnapshotRows().isEmpty())
            assertEquals(0, dao.consumptionCount())
        } finally {
            compose.runOnUiThread { compose.activity.setContent {} }
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
        }
    }
}
