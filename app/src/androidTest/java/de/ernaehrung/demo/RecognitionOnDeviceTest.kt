package de.ernaehrung.demo

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Requires an actual Android device/emulator. Never count these as executed by the Robolectric unit task. */
@RunWith(AndroidJUnit4::class)
class RecognitionOnDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun correctingAManuallySelectedReceiptLineKeepsTheOtherAliasAndThePaidAmountAfterRoomReopen() = runBlocking {
        prepareUnlockedTestDevice()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "corrected-receipt-${UUID.randomUUID()}.db"
        val db = Room.databaseBuilder(target, FoodDatabase::class.java, name).build()
        val store = FoodStore(db)
        val model = LocalDataViewModel(store)
        val raw = "TESTMARKT\n30.10.2026\nTOFU 200 g 1,99 A\nHAFER 400 g 2,00 B\nSUMME 3,99"
        val rice = "REIS 500 g 1,99 A"
        var focus: FocusManager? = null
        var keyboard: SoftwareKeyboardController? = null
        lateinit var receiptView: View
        fun tap(label: String) {
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed().performClick()
        }
        fun openLine(number: Int, afterEditing: Boolean = false) {
            val picker = "Produktvorschlag der Bonposition $number"
            compose.onNodeWithTag(picker).assertDoesNotExist()
            val fold = compose.onNodeWithText("Bonposition $number prüfen")
            if (afterEditing) {
                // A late platform show can follow the first hide. Use the same quiet window as the recipe editor.
                var hiddenSince: Long? = null
                compose.waitUntil(10_000) {
                    val settled = compose.runOnUiThread {
                        !receiptView.isLayoutRequested && ViewCompat.getRootWindowInsets(receiptView)
                            ?.isVisible(WindowInsetsCompat.Type.ime()) == false
                    }
                    val now = SystemClock.uptimeMillis()
                    hiddenSince = if (settled) hiddenSince ?: now else null
                    hiddenSince?.let { now - it >= 500L } == true
                }
            }
            fold.performScrollTo().assertIsDisplayed().assertHasClickAction()
                .performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag(picker).fetchSemanticsNodes().size == 1 }
        }
        fun edit(label: String, value: String) {
            compose.onNodeWithText(label).performScrollTo().performTextReplacement(value)
            compose.runOnUiThread { keyboard?.hide(); focus?.clearFocus(force = true) }
            compose.waitForIdle()
        }
        try {
            val tofu = store.rememberProduct("tofu", ProductInput("Testtofu"))
            val oats = store.rememberProduct("oats", ProductInput("Testhafer"))
            store.saveAlias("oats-alias", AliasInput(oats, "HAFER 400 g", "TESTMARKT", AliasKind.RECEIPT,
                reason = "Diese Packung geprüft"), confirmed = true)
            val scan = store.saveReceiptScan("twofoods", raw, "MANUAL_TEXT")
            val firstPicker = "Produktvorschlag der Bonposition 1"
            val before = db.foodDao().operationCount()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    receiptView = activity.window.decorView
                    activity.setContent {
                        DemoTheme {
                            focus = LocalFocusManager.current
                            keyboard = LocalSoftwareKeyboardController.current
                            Column(Modifier.systemBarsPadding().imePadding().verticalScroll(rememberScrollState())) {
                                LocalDataContent(model, "Erkennung", "Bon & OCR")
                            }
                        }
                    }
                }
                compose.waitUntil(25_000) { model.recognition.value.data?.scans?.any { it.scan.operationId == scan } == true }
                tap("Bonentwurf prüfen $scan")
                compose.waitUntil(25_000) { model.receiptReview.value.review?.matches?.getOrNull(1)?.reusableVersionId == oats }
                openLine(1)
                compose.onNodeWithTag(firstPicker).performScrollTo().performClick()
                compose.onNodeWithTag("choose_$tofu").performScrollTo().performClick()
                compose.onNodeWithTag(firstPicker).assertTextContains("Testtofu · v1 · ${tofu.take(8)}")
                compose.onNodeWithText("Gedruckte Mengenangabe: 200 g · Lagerbasis bleibt ungeklärt").assertExists()
                edit("Gelesener Originaltext 1 · optional", rice)
                edit("Geprüfte Positionsbezeichnung 1", "Reis")
                compose.onNodeWithTag(firstPicker).assertTextContains("Produktversion ungeklärt")
                compose.onNodeWithText("Gedruckte Mengenangabe: 200 g · Lagerbasis bleibt ungeklärt").assertDoesNotExist()
                openLine(2, afterEditing = true)
                compose.onNodeWithTag("Produktvorschlag der Bonposition 2")
                    .assertTextContains("Testhafer · v1 · ${oats.take(8)}")
                assertEquals(before, db.foodDao().operationCount())
                assertTrue(db.foodDao().purchases().isEmpty())
                edit("Grund / Herkunft der Bonbestätigung", "Erste Zeile am Testbon korrigiert")
                tap("Bonangaben geprüft und diesen Einkauf tatsächlich bezahlt · kein Lagerzugang")
                tap("Geprüften Bon als bezahlten Einkauf übernehmen")
                compose.waitUntil(25_000) { !model.saveState.value.busy && model.saveState.value.message != null }
                assertTrue(model.saveState.value.message, model.saveState.value.succeeded)
            }
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            val reopened = Room.databaseBuilder(target, FoodDatabase::class.java, name).build()
            try {
                val dao = reopened.foodDao()
                val sale = dao.purchases().single()
                val receipt = requireNotNull(dao.receipt(sale.receiptId))
                val lines = dao.receiptLines(receipt.id)
                assertEquals(399L, receipt.totalCents)
                assertEquals(2, lines.size)
                val corrected = lines.single { it.originalText == rice }
                assertEquals("Reis", corrected.interpretedName)
                assertNull(corrected.versionId)
                assertEquals(199L, corrected.totalCents)
                val other = lines.single { it.originalText == "HAFER 400 g 2,00 B" }
                assertEquals(oats, other.versionId)
                assertEquals(200L, other.totalCents)
                assertEquals(oats, dao.aliases().single().versionId)
                assertEquals(raw, dao.receiptScan(scan)?.rawText)
                assertEquals(receipt.id, dao.scanResolution(scan)?.receiptId)
                assertTrue(dao.stockMovementSnapshotRows().isEmpty() && dao.allPaidPrices().isEmpty())
            } finally { reopened.close() }
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
            target.deleteDatabase(name)
        }
        Unit
    }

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
        try {
            // Fixed synthetic print, including the item count, unit price and distinct row total.
            // Device fonts do not change the pixels passed to the bundled recognizer.
            target.contentResolver.openOutputStream(files.uri(name))!!.use { output ->
                InstrumentationRegistry.getInstrumentation().context.assets
                    .open("recognition/receipt-counted.png").use { it.copyTo(output) }
            }
            val result = AndroidPhotoRecognition(target).receiptText(files.uri(name))
            val source = result.text
            val receipt = ReceiptParser.parse(source)
            assertEquals("Synthetic OCR text:\n$source", 1, receipt.lines.size)
            val line = receipt.lines.single()
            assertTrue(source, line.name.contains("TOFU", ignoreCase = true))
            assertEquals(source, PrintedReceiptUnitPrice(2, 149), line.printedUnitPrice)
            assertEquals(source, 298L, line.totalCents)
            assertEquals(source, 298L, receipt.totalCents)
            checkCountedAliasReview(source, result.imageHash, line.name)
        } finally {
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
