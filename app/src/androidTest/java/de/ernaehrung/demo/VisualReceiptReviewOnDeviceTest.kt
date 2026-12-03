package de.ernaehrung.demo

import android.app.Activity
import android.graphics.Rect
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import de.ernaehrung.demo.data.local.AliasInput
import de.ernaehrung.demo.data.local.AliasKind
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import de.ernaehrung.demo.data.local.ProductInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualReceiptReviewOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val pkg = target.packageName
    private val device = UiDevice.getInstance(instrumentation)
    private val editor get() = By.pkg(pkg).clazz("android.widget.EditText")
    private fun text(value: String) = By.pkg(pkg).text(value)
    private fun unsetChoice(position: Int) = By.pkg(pkg).clickable(true)
        .hasDescendant(text("Produktvorschlag der Bonposition $position"))
        .hasDescendant(text("Produktversion ungeklärt"))
    private fun mark(name: String) = Log.i("EG_VISUAL", "$name ${SystemClock.elapsedRealtimeNanos()}")

    private fun page() = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 8_000) {
        it.visibleBounds.width() > device.displayWidth / 2 && it.visibleBounds.height() > device.displayHeight / 4
    }.visibleBounds

    private fun shown(selector: BySelector, area: Rect): Rect? = try {
        device.findObjects(selector).map { it.visibleBounds }.firstOrNull {
            !it.isEmpty && area.contains(it) && it.top > area.top + 2 && it.bottom < area.bottom - 2
        }
    } catch (_: StaleObjectException) {
        null
    }

    private fun reveal(selector: BySelector, down: Boolean): Rect {
        val deadline = SystemClock.uptimeMillis() + 18_000
        do {
            val area = page()
            shown(selector, area)?.let { return it }
            val upper = area.top + area.height() / 3
            val lower = area.bottom - area.height() / 3
            assertTrue(device.swipe(area.centerX(), if (down) lower else upper,
                area.centerX(), if (down) upper else lower, 25))
            device.waitForIdle(200)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Could not reveal $selector in receipt editor, down=$down")
    }

    private fun tap(rect: Rect, marker: String) {
        mark(marker)
        assertTrue(device.click(rect.centerX(), rect.centerY()))
    }

    private fun ime(scenario: ActivityScenario<Activity>, expected: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 6_000
        do {
            var visible: Boolean? = null
            scenario.onActivity { visible = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) }
            if (visible == expected) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Expected receipt editor IME visible=$expected")
    }

    private fun requireVisualFixture() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE).forEach {
            assertEquals(it, 1f, Settings.Global.getFloat(target.contentResolver, it, -1f), 0f)
        }
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            assertNull(target.getSystemService(ConnectivityManager::class.java).activeNetwork)
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    @Test fun reviewCountedPricesAndConflictingMerchantAliasesWithoutBooking() = runBlocking {
        requireVisualFixture()
        val db = FoodDatabase.localSandbox(target)
        val dao = db.foodDao()
        assertEquals("Requires a fresh synthetic emulator database", 0, dao.operationCount())
        val store = FoodStore(db)
        val natural = store.rememberProduct("natural", ProductInput("Synthetischer Naturtofu"))
        val smoked = store.rememberProduct("smoked", ProductInput("Synthetischer Räuchertofu"))
        val other = store.rememberProduct("other", ProductInput("Synthetische zweite Variante"))
        suspend fun alias(key: String, version: String, label: String) = store.saveAlias(key,
            AliasInput(version, label, "TESTMARKT", AliasKind.RECEIPT, reason = "Synthetischer Bonalias geprüft"), confirmed = true)
        alias("natural-short", natural, "TOFU NATUR")
        alias("smoked-short", smoked, "TOFU RAUCH")
        alias("smoked-full", other, "TOFU RAUCH 2 x 1,49")
        val firstLine = "TOFU NATUR 2 x 1,49 2,98 A"
        val raw = "TESTMARKT\n30.10.2026\n$firstLine\nTOFU RAUCH 2 x 1,49 2,98 A\nSUMME 5,96"
        val scan = store.saveReceiptScan("vis-bon1", raw, "MANUAL_TEXT")
        val before = dao.operationCount()
        val original = requireNotNull(dao.receiptScan(scan))
        val originalOperation = requireNotNull(dao.operation(scan))
        val configuration = Configurator.getInstance()
        val normalIdle = configuration.waitForIdleTimeout
        try {
            configuration.waitForIdleTimeout = 250
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("receipt_launch_begin")
            ActivityScenario.launch<Activity>(launch).use { scenario ->
                try {
                    device.awaitVisualNode(text("Start"), 12_000) { it.selfOrAncestorMatches { n -> n.isSelected } }
                    mark("receipt_home_ready")
                    tap(device.awaitVisualNode(text("Scan"), 8_000).visibleBounds, "receipt_scan_tap")
                    val mode = reveal(text("Bon & OCR"), true)
                    mark("receipt_scan_ready")
                    tap(mode, "receipt_mode_tap")
                    val draft = reveal(text("Bonentwurf prüfen $scan"), true)
                    mark("receipt_draft_ready")
                    tap(draft, "receipt_review_tap")
                    val total = editor.text("5,96")
                    reveal(total, true)
                    mark("receipt_review_ready")
                    tap(reveal(text("Bonposition 1 prüfen"), true), "receipt_first_tap")
                    reveal(text("Eindeutig bestätigter Alias · aktuelle Artikelversion"), true)
                    mark("receipt_unique_status")
                    mark("receipt_choice_inspect_begin")
                    reveal(text("Synthetischer Naturtofu · v1 · ${natural.take(8)}"), true)
                    mark("receipt_unique_ready")
                    val unit = reveal(editor.text("1,49"), false)
                    tap(unit, "receipt_unit_focus")
                    ime(scenario, true)
                    device.awaitVisualNode(editor.focused(true).text("1,49"), 5_000)
                    mark("receipt_ime_ready")
                    mark("receipt_edit_begin")
                    assertTrue(device.pressKeyCode(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON))
                    device.executeShellCommand("input text 1.39")
                    device.awaitVisualNode(editor.focused(true).text("1.39"), 5_000)
                    device.pressBack()
                    ime(scenario, false)
                    // The first row stays expanded and the second stays closed. Its amount therefore identifies row one.
                    reveal(editor.text("2,98"), false)
                    mark("receipt_line_unchanged")
                    mark("receipt_preview_inspect_begin")
                    reveal(text("Gedruckte Anzahl 2 · Rechenwert 2,78 €. Für den Kauf gilt der geprüfte Positionsbetrag."), true)
                    val apply = reveal(text("Rechenwert als Positionsvorschlag übernehmen"), true)
                    mark("receipt_preview_ready")
                    tap(apply, "receipt_apply_tap")
                    reveal(editor.text("2,78"), false)
                    mark("receipt_line_updated")
                    tap(reveal(editor.text(firstLine), false), "receipt_source_focus")
                    ime(scenario, true)
                    device.awaitVisualNode(editor.focused(true).text(firstLine), 5_000)
                    mark("receipt_source_ime_ready")
                    mark("receipt_source_edit_begin")
                    assertTrue(device.pressKeyCode(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON))
                    device.executeShellCommand("input text TOFU%sTEST%s2%sx%s1,49%s2,98%sA")
                    device.awaitVisualNode(editor.focused(true).text("TOFU TEST 2 x 1,49 2,98 A"), 5_000)
                    device.pressBack()
                    ime(scenario, false)
                    reveal(text("Aliasgrundlage geändert · Produktzuordnung neu prüfen"), false)
                    mark("receipt_source_alias_invalidated")
                    mark("receipt_source_choice_inspect_begin")
                    reveal(unsetChoice(1), true)
                    mark("receipt_source_unassigned")
                    tap(reveal(text("Bonposition 2 prüfen"), true), "receipt_second_tap")
                    reveal(text("Mehrdeutig · keine automatische Zuordnung"), true)
                    mark("receipt_conflict_ready")
                    mark("receipt_conflict_choice_begin")
                    reveal(unsetChoice(2), true)
                    mark("receipt_unassigned_ready")
                    assertNull("The required return scroll must start below the total", shown(total, page()))
                    mark("receipt_total_scroll_begin")
                    reveal(total, false)
                    assertEquals(raw, original.rawText)
                    assertEquals(original, dao.receiptScan(scan))
                    assertEquals(originalOperation, dao.operation(scan))
                    assertEquals(before, dao.operationCount())
                    assertNull(dao.scanResolution(scan))
                    assertTrue(dao.purchases().isEmpty())
                    assertTrue(dao.allPaidPrices().isEmpty())
                    assertTrue(dao.stockMovementSnapshotRows().isEmpty())
                    mark("receipt_total_unchanged")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            configuration.waitForIdleTimeout = normalIdle
        }
        Unit
    }
}
