package de.ernaehrung.demo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.oned.EAN13Writer
import de.ernaehrung.demo.data.local.AliasInput
import de.ernaehrung.demo.data.local.AliasKind
import de.ernaehrung.demo.data.local.AliasMatchStatus
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import de.ernaehrung.demo.data.local.ProductInput
import de.ernaehrung.demo.data.recognition.*
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.screens.LocalDataContent
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Requires an actual Android device/emulator. Never count these as executed by the Robolectric unit task. */
@RunWith(AndroidJUnit4::class)
class RecognitionOnDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun bundledMlKitReadsSyntheticReceiptOnDeviceWithoutCloudOcr() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext; val files = CaptureFiles(target); val name = files.create()
        try {
            target.contentResolver.openOutputStream(files.uri(name))!!.use { output ->
                instrumentation.context.assets.open("recognition/receipt-test.png").use { it.copyTo(output) }
            }
            val result = AndroidPhotoRecognition(target).receiptText(files.uri(name))
            val parsed = ReceiptParser.parse(result.text)
            assertEquals("TESTMARKT", parsed.merchant); assertEquals("2026-10-30", parsed.purchasedOn)
            assertEquals(497L, parsed.totalCents); assertEquals(2, parsed.lines.size)
            assertTrue(parsed.lines.any { it.name.contains("TOFU", true) })
            assertTrue(result.imageHash.matches(Regex("[a-f0-9]{64}")))
        } finally { files.remove(name) }
    }
    @Test fun bundledMlKitSeparatesPrintedCountPriceAndTotalOnOneMerchandiseLine() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val files = CaptureFiles(target)
        val name = files.create()
        val image = Bitmap.createBitmap(940, 330, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(image)
            canvas.drawColor(Color.WHITE)
            val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                typeface = Typeface.MONOSPACE
                textSize = 46f
            }
            listOf("TESTMARKT", "30.10.2026", "TOFU  2 x 1,49  2,98 A", "SUMME  2,98").forEachIndexed { index, row ->
                canvas.drawText(row, 40f, 65f + 65f * index, ink)
            }
            target.contentResolver.openOutputStream(files.uri(name))!!.use { output ->
                assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
            val result = AndroidPhotoRecognition(target).receiptText(files.uri(name))
            val source = result.text
            val receipt = ReceiptParser.parse(source)
            val line = receipt.lines.single()
            assertTrue(source, line.name.contains("TOFU", ignoreCase = true))
            assertEquals(source, PrintedReceiptUnitPrice(2, 149), line.printedUnitPrice)
            assertEquals(source, 298L, line.totalCents)
            assertEquals(source, 298L, receipt.totalCents)
            checkCountedAliasReview(source, result.imageHash, line.name)
        } finally {
            image.recycle()
            files.remove(name)
        }
    }

    private suspend fun checkCountedAliasReview(source: String, imageHash: String, fullLabel: String) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(target, FoodDatabase::class.java).build()
        val store = FoodStore(db)
        val model = LocalDataViewModel(store)
        try {
            val first = store.rememberProduct("first", ProductInput("Tofu Natur"))
            val second = store.rememberProduct("second", ProductInput("Tofu geräuchert"))
            store.saveAlias("short", AliasInput(first, "TOFU", "TESTMARKT", AliasKind.RECEIPT,
                reason = "Bonbezeichnung bestätigt"), confirmed = true)
            val scan = store.saveReceiptScan("ocr", source, "GALLERY_OCR", imageHash)
            prepareUnlockedTestDevice()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { DemoTheme {
                    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState())) {
                        LocalDataContent(model, "Erkennung", "Bon & OCR")
                    }
                } } }
                val open = "Bonentwurf prüfen $scan"
                compose.waitUntil(25_000) { compose.onAllNodesWithText(open).fetchSemanticsNodes().size == 1 }
                compose.onNodeWithText(open).performScrollTo().performClick()
                val picker = "Produktvorschlag der Bonposition 1"
                fun assertReview(status: AliasMatchStatus, statusText: String, choice: String) {
                    // A changed catalog snapshot rebuilds the editor and closes the previous row.
                    compose.waitUntil(25_000) {
                        model.receiptReview.value.review?.matches?.singleOrNull()?.status == status &&
                            compose.onAllNodesWithText("Bonposition 1 prüfen").fetchSemanticsNodes().size == 1 &&
                            compose.onAllNodesWithTag(picker).fetchSemanticsNodes().isEmpty()
                    }
                    compose.onNodeWithText("Bonposition 1 prüfen").performScrollTo().performClick()
                    compose.onNodeWithText(statusText).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithTag(picker).performScrollTo().assertIsDisplayed().assertTextContains(choice)
                }
                val selected = "Tofu Natur · v1 · ${first.take(8)}"
                assertReview(AliasMatchStatus.CONFIRMED, "Eindeutig bestätigter Alias · aktuelle Artikelversion", selected)
                val whole = AliasInput(second, fullLabel, "TESTMARKT", AliasKind.RECEIPT, reason = "Andere Variante")
                val conflictingId = store.saveAlias("whole", whole, confirmed = true)
                assertReview(AliasMatchStatus.AMBIGUOUS, "Mehrdeutig · keine automatische Zuordnung", "Produktversion ungeklärt")
                store.saveAlias("retired", whole.copy(reason = "Nach erneuter Prüfung zurückgenommen"),
                    conflictingId, confirmed = true, active = false)
                assertReview(AliasMatchStatus.CONFIRMED, "Eindeutig bestätigter Alias · aktuelle Artikelversion", selected)
            }
            val dao = db.foodDao()
            val draft = requireNotNull(dao.receiptScan(scan))
            assertEquals(source, draft.rawText)
            assertEquals(imageHash, draft.imageHash)
            assertNull(dao.scanResolution(scan))
            assertTrue(dao.purchases().isEmpty())
            assertTrue(dao.stockMovementSnapshotRows().isEmpty())
            assertTrue(dao.allPaidPrices().isEmpty())
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
        }
    }

    @Test fun systemImageUriBarcodePipelineReturnsActualCodeOnDevice() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext; val files = CaptureFiles(target); val name = files.create()
        val bits = EAN13Writer().encode("4006381333931", BarcodeFormat.EAN_13, 800, 300)
        val pixels = IntArray(bits.width * bits.height) { n -> if (bits[n % bits.width, n / bits.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
        val image = Bitmap.createBitmap(pixels, bits.width, bits.height, Bitmap.Config.ARGB_8888)
        try {
            target.contentResolver.openOutputStream(files.uri(name))!!.use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertEquals(listOf("4006381333931"), AndroidPhotoRecognition(target).barcodes(files.uri(name)))
        } finally { image.recycle(); files.remove(name) }
    }
}
