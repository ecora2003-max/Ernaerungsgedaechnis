package de.ernaehrung.demo

import android.app.Activity
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowInsets
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import de.ernaehrung.demo.data.local.*
import java.util.regex.Pattern
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualBarcodeHistoryOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val pkg = target.packageName
    private val device = UiDevice.getInstance(instrumentation)
    private val editor get() = By.pkg(pkg).clazz("android.widget.EditText")
    private val modeAnchor = "Barcode & Produkt"
    private val reviewStart = "Produkt manuell erfassen"
    private val footer = "Produktdaten: Open Food Facts und Mitwirkende, Open Database License (ODbL). " +
        "Die Quelle liefert Vorschläge; Lebensmittel-/Allergenfreigaben werden daraus nicht abgeleitet."
    private fun text(label: String) = By.pkg(pkg).text(label)
    private fun mark(name: String) = Log.i("EG_VISUAL", "barcode_history_$name ${SystemClock.elapsedRealtimeNanos()}")
    private fun visible(label: String) = device.awaitVisualNode(text(label), 10_000)
    private val pageText = Pattern.compile(".+", Pattern.DOTALL)
    private data class VisibleText(val node: UiObject2, val centerY: Int)

    private fun visibleText(): Map<String, VisibleText> {
        val end = SystemClock.uptimeMillis() + 3_000
        do {
            try {
                val area = scrollArea()
                return device.findObjects(By.pkg(pkg).text(pageText)).mapNotNull { node ->
                    val box = node.visibleBounds
                    node.text?.takeIf { !box.isEmpty && area.contains(box.centerX(), box.centerY()) }?.let {
                        it to VisibleText(node, box.centerY())
                    }
                }.toMap()
            } catch (_: StaleObjectException) {
                // Re-read after a layout update. All gestures remain outside this retry.
            }
        } while (SystemClock.uptimeMillis() < end)
        throw AssertionError("Could not read a stable barcode editor viewport")
    }

    private fun seek(label: String, down: Boolean, requireOverlap: Boolean = false): UiObject2? {
        val boundary = if (down) footer else modeAnchor
        var content = visibleText()
        repeat(36) {
            content[label]?.let { return it.node }
            if (boundary in content) return null
            val previous = content
            swipePage(down)
            content = visibleText()
            if (requireOverlap) {
                val overlaps = previous.any { (value, before) ->
                    val after = content[value]
                    after != null && after.centerY < before.centerY && before.node == after.node
                }
                assertTrue("Discontinuous downward search for '$label' on the way to '$boundary'", overlaps)
            }
        }
        throw AssertionError("Neither '$label' nor '$boundary' reached; visible labels: ${content.keys}")
    }

    private fun reveal(label: String, down: Boolean = true): UiObject2 =
        seek(label, down) ?: seek(label, !down) ?: throw AssertionError("Missing barcode editor label '$label'")

    private fun requireAbsentFromReview(label: String) {
        reveal(reviewStart, down = false)
        assertNull("'$label' unexpectedly appears in this review", seek(label, down = true, requireOverlap = true))
    }
    private fun tap(node: UiObject2, marker: String) {
        val point = node.visibleCenter
        mark(marker)
        assertTrue(device.click(point.x, point.y))
    }
    private fun scrollArea() = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
        it.visibleBounds.width() > device.displayWidth / 2 && it.visibleBounds.height() > device.displayHeight / 4
    }.visibleBounds
    private fun swipePage(down: Boolean) {
        val area = scrollArea()
        val upper = area.top + area.height() / 3
        val lower = area.bottom - area.height() / 3
        assertTrue(device.swipe(area.centerX(), if (down) lower else upper, area.centerX(), if (down) upper else lower, 36))
        device.waitForIdle(250)
    }
    private fun emptyEditorBelow(label: String): UiObject2 {
        val end = SystemClock.uptimeMillis() + 12_000
        do {
            try {
                val area = scrollArea()
                device.findObjects(editor).firstOrNull { field ->
                    val box = field.visibleBounds
                    area.contains(box) && !box.isEmpty && field.isEnabled &&
                        (field.text.isNullOrEmpty() || field.text == label) &&
                        (field.hint == label || field.text == label || device.findObjects(text(label)).any { node ->
                            val bounds = node.visibleBounds
                            !bounds.isEmpty && box.contains(bounds.centerX(), bounds.centerY())
                        })
                }?.let { return it }
            } catch (_: StaleObjectException) {
                continue
            }
            swipePage(down = true)
        } while (SystemClock.uptimeMillis() < end)
        throw AssertionError("No empty editable field matching '$label'")
    }
    private fun ime(scenario: ActivityScenario<Activity>, expected: Boolean) {
        val end = SystemClock.uptimeMillis() + 6_000
        do {
            var shown: Boolean? = null
            scenario.onActivity { shown = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) }
            if (shown == expected) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < end)
        throw AssertionError("Expected IME visibility $expected")
    }
    private fun requireRecordingEmulator() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        for (scale in listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE)) {
            assertEquals(scale, 1f, Settings.Global.getFloat(target.contentResolver, scale, -1f), 0f)
        }
        instrumentation.uiAutomation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try { assertNull(target.getSystemService(ConnectivityManager::class.java).activeNetwork) }
        finally { instrumentation.uiAutomation.dropShellPermissionIdentity() }
    }

    @Test fun openHistoricalAliasAndInspectCurrentWithoutCopyingTheScannedCode() = runBlocking {
        requireRecordingEmulator()
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        assertEquals("Empty recording sandbox required", 0, dao.operationCount())
        val store = FoodStore(db)
        val code = "3017620422003"
        val input = ProductInput("Synthetischer Tofu Natur", brand = "Alte Testmarke", packageAmount = 200_000L,
            proteinGrams = 12.0, source = Source.LABEL, quality = Quality.CONFIRMED,
            sourceDetail = "Etikett der 200-g-Packung")
        val first = store.rememberProduct("history-first", input)
        val historical = requireNotNull(dao.version(first))
        store.saveAlias("history-alias", AliasInput(first, code, null, AliasKind.BARCODE, reason = "Alte Packung"), confirmed = true)
        val second = store.rememberProduct("history-next", input.copy(name = "Synthetischer Tofu Kräuter",
            brand = "Neue Testmarke", packageAmount = 350_000L, proteinGrams = null, source = Source.USER,
            quality = Quality.UNKNOWN, sourceDetail = null), historical.productId, "Neue Packung", first)
        val versions = dao.allVersions()
        val aliases = dao.aliases()
        val decisions = dao.aliasDecisions()
        assertEquals(first, aliases.single().versionId)
        assertNull(store.matchAlias(code, null, AliasKind.BARCODE).reusableVersionId)
        val operations = dao.operationCount()
        val name = requireNotNull(db.openHelper.databaseName)
        val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
        assertEquals(Intent.ACTION_MAIN, launch.action)
        assertTrue(launch.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(MainActivity::class.java.name, launch.component?.className)
        val configuration = Configurator.getInstance()
        val idle = configuration.waitForIdleTimeout
        try {
            configuration.waitForIdleTimeout = 200
            mark("launch_begin")
            ActivityScenario.launch<Activity>(launch).use { scenario ->
                try {
                    device.awaitVisualNode(text("Start"), 12_000) { it.selfOrAncestorMatches { n -> n.isSelected } }
                    visible("Bekannte Produkte: 1")
                    mark("home_ready")
                    tap(visible("Scan"), "scan_tap")
                    visible(modeAnchor)
                    val scan = emptyEditorBelow("EAN / GTIN · führende Nullen erhalten")
                    mark("scan_ready")
                    tap(scan, "input_tap")
                    ime(scenario, true)
                    mark("ime_visible")
                    mark("code_input_begin")
                    device.executeShellCommand("input text $code")
                    device.awaitVisualNode(editor.focused(true).text(code), 4_000)
                    mark("code_ready")
                    mark("ime_hide")
                    device.pressBack()
                    ime(scenario, false)
                    mark("ime_hidden")
                    tap(reveal("Barcode im lokalen Katalog prüfen"), "lookup_tap")
                    reveal("Bekannt, aber Version oder Bestätigung prüfen")
                    reveal("$first · historische Version")
                    mark("match_ready")
                    val candidate = reveal("Katalogprodukt prüfen ${first.take(8)}")
                    assertTrue(candidate.selfOrAncestorMatches { it.isEnabled && it.isClickable })
                    tap(candidate, "historical_tap")
                    reveal("Historische Produktfassung v1 · $first")
                    mark("historical_ready")
                    mark("old_pack_begin")
                    reveal("Packungsmenge · 200 g")
                    mark("old_pack_ready")
                    mark("old_source_begin")
                    reveal("Barcode im Produktdatensatz · unbekannt")
                    reveal("Etikett der 200-g-Packung")
                    mark("old_source_ready")
                    mark("read_only_begin")
                    requireAbsentFromReview("Geprüftes Produkt speichern")
                    val fold = reveal("Nährwerte und weitere Angaben dieser Fassung", down = false)
                    mark("read_only_ready")
                    tap(fold, "details_tap")
                    reveal("Bezugsmenge · 100 g")
                    val protein = reveal("12 g").visibleBounds
                    mark("nutrient_ready")
                    mark("details_scroll_begin")
                    swipePage(down = true)
                    val after = device.findObject(text("12 g"))?.visibleBounds
                    assertTrue("Nutrient list did not move", after == null || after.isEmpty || after.top < protein.top)
                    reveal("Änderungsgrund · Manuell erfasst")
                    val current = reveal("Aktuelle Fassung v2 prüfen · Synthetischer Tofu Kräuter")
                    mark("switch_ready")
                    tap(current, "current_tap")
                    reveal("Aktuelle Katalogfassung v2 · $second", down = false)
                    mark("current_ready")
                    mark("blank_barcode_begin")
                    reveal("Synthetischer Tofu Kräuter")
                    val currentCode = emptyEditorBelow("Geprüfter Barcode · optional")
                    assertFalse(currentCode.text.orEmpty().contains(code))
                    mark("blank_barcode_ready")
                    mark("current_pack_begin")
                    reveal("350")
                    mark("current_pack_ready")
                    mark("unconfirmed_begin")
                    requireAbsentFromReview("Diesen Barcode ausdrücklich dieser Artikelversion zuordnen")
                    val gate = reveal("Produktvariante und Bezugsmenge/Einheit ausdrücklich geprüft", down = false)
                    assertTrue("Current version was already confirmed", gate.selfOrAncestorMatches { it.isCheckable && !it.isChecked })
                    mark("unconfirmed_ready")
                    mark("back_begin")
                    device.pressBack()
                    device.awaitVisualNode(text("Start"), 10_000) { it.selfOrAncestorMatches { n -> n.isSelected } }
                    visible("Bekannte Produkte: 1")
                    val reopened = Room.databaseBuilder(target, FoodDatabase::class.java, name).build()
                    try {
                        val stored = reopened.foodDao()
                        assertEquals(operations, stored.operationCount())
                        assertEquals(versions, stored.allVersions())
                        assertEquals(aliases, stored.aliases())
                        assertEquals(decisions, stored.aliasDecisions())
                        assertNull(FoodStore(reopened).matchAlias(code, null, AliasKind.BARCODE).reusableVersionId)
                        assertTrue(stored.prices().isEmpty() && stored.allPaidPrices().isEmpty())
                        assertTrue(stored.purchases().isEmpty() && stored.stockMovementSnapshotRows().isEmpty())
                        assertEquals(0, stored.activeConsumptionCount())
                    } finally { reopened.close() }
                    mark("unchanged_home")
                } finally { device.preserveVisualFrameStats(target) }
                device.recordVisualPostroll()
            }
        } finally { configuration.waitForIdleTimeout = idle }
        Unit
    }
}
