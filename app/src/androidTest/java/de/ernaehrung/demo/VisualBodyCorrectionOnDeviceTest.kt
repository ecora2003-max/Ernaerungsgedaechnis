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
import de.ernaehrung.demo.data.fitness.BodyMeasurementInput
import de.ernaehrung.demo.data.fitness.BodyMetric
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualBodyCorrectionOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private val editor get() = By.pkg(pkg).clazz("android.widget.EditText")
    private val correction = "Diese Messung korrigieren"
    private val confirm = "Diese Messung mit den angezeigten Angaben ausdrücklich bestätigen"
    private val interrupted = "Korrektur unterbrochen. Wähle den zu korrigierenden Wert erneut in der Messhistorie aus."
    private val originalValue = "73,14"
    private val updatedValue = "71.999"
    private fun text(label: String) = By.pkg(pkg).text(label)
    private fun mark(name: String) = Log.i("EG_VISUAL", "$name ${SystemClock.elapsedRealtimeNanos()}")

    private fun bounds(selector: BySelector): Rect? = try {
        device.findObjects(selector).firstOrNull { !it.visibleBounds.isEmpty }?.visibleBounds
    } catch (_: StaleObjectException) {
        null
    }

    // Gestures stay inside the actual page, beyond the fixed app bar and navigation tabs.
    private fun reveal(selector: BySelector, down: Boolean, vararg alternatives: BySelector): Rect {
        val deadline = SystemClock.uptimeMillis() + 25_000
        do {
            val area = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
                it.visibleBounds.width() > device.displayWidth / 2
            }.visibleBounds
            for (candidate in listOf(selector, *alternatives)) {
                val row = bounds(candidate)
                if (row != null && row.centerY() > area.top + 6 && row.centerY() < area.bottom - 6) return row
            }
            if (SystemClock.uptimeMillis() >= deadline) break
            val top = area.top + area.height() / 5
            val bottom = area.bottom - area.height() / 5
            assertTrue(device.swipe(area.centerX(), if (down) bottom else top,
                area.centerX(), if (down) top else bottom, 28))
            device.waitForIdle(220)
        } while (true)
        throw AssertionError("Unable to reveal $selector while scrolling down=$down")
    }

    private fun correctionField(): Rect {
        val area = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
            it.visibleBounds.width() > device.displayWidth / 2
        }.visibleBounds
        fun inside(bounds: Rect) = !bounds.isEmpty && bounds.centerY() in area.top + 6 until area.bottom - 6
        device.awaitVisualNode(text("Korrektur zu Version 1"), 8_000) { inside(it.visibleBounds) }
        return device.awaitVisualNode(editor.textContains(originalValue), 8_000) { inside(it.visibleBounds) }.visibleBounds
    }

    private fun tap(r: Rect) = assertTrue(device.click(r.centerX(), r.centerY()))

    private fun ime(scenario: ActivityScenario<Activity>, expected: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            var visible: Boolean? = null
            scenario.onActivity { visible = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) }
            if (visible == expected) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("IME visible=$expected was not observed")
    }

    private fun editAt(scenario: ActivityScenario<Activity>, field: Rect, value: String) {
        tap(field)
        device.awaitVisualNode(editor.focused(true), 5_000)
        ime(scenario, true)
        device.pressKeyCode(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON)
        device.executeShellCommand("input text $value")
        device.awaitVisualNode(editor.focused(true).textContains(value), 5_000)
        device.pressBack()
        ime(scenario, false)
    }

    private fun checkbox(checked: Boolean): Rect {
        val label = reveal(text(confirm), down = true)
        return device.awaitVisualNode(By.pkg(pkg).checkable(true).checked(checked), 5_000) {
            val box = it.visibleBounds
            box.centerY() in label.top..label.bottom && box.centerX() < label.left
        }.visibleBounds
    }

    @Test fun interruptConfirmedBodyCorrectionAndReselectTheOriginal() = runBlocking {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        for (key in listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE)) {
            assertEquals(key, 1f, Settings.Global.getFloat(target.contentResolver, key, -1f), 0f)
        }
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            assertNull(target.getSystemService(ConnectivityManager::class.java).activeNetwork)
        } finally {
            automation.dropShellPermissionIdentity()
        }
        val db = FoodDatabase.localSandbox(target)
        assertTrue(db.bodyDao().versions().isEmpty() && db.bodyDao().legacy().isEmpty())
        val store = FoodStore(db)
        val key = "eg-visual-synthetic-body"
        val ops = db.foodDao().operationCount()
        val configuration = Configurator.getInstance()
        val normalIdle = configuration.waitForIdleTimeout
        try {
            val id = store.saveBodyMeasurement(key, BodyMeasurementInput(BodyMetric.WEIGHT, originalValue, "2020-01-02",
                device = "Synthetische Testwaage"), null, true)
            val original = requireNotNull(db.bodyDao().version(id))
            // Only accessibility idle polling changes. Real animation scales and event clocks remain active.
            configuration.waitForIdleTimeout = 250
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("body_launch_begin")
            ActivityScenario.launch<Activity>(launch).use { scenario ->
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 0"), 10_000)
                    mark("body_home_ready")
                    mark("body_menu_tap")
                    tap(device.awaitVisualNode(text("Mehr"), 5_000).visibleBounds)
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), 8_000)
                    mark("body_menu_ready")
                    mark("body_open_begin")
                    tap(reveal(text("Körpermessungen"), down = true))
                    device.awaitVisualNode(text("Diese Angaben ändern keine Ernährungsziele, Verzehre oder Vorräte."), 8_000)
                    mark("body_open_ready")
                    mark("body_history_scroll_begin")
                    val choose = reveal(text(correction), down = true)
                    mark("body_history_ready")
                    mark("body_correction_tap")
                    tap(choose)
                    val field = correctionField()
                    ime(scenario, false)
                    mark("body_original_ready")
                    mark("body_edit_begin")
                    editAt(scenario, field, updatedValue)
                    val reason = reveal(By.pkg(pkg).textContains("Grund der Korrektur"), true,
                        By.pkg(pkg).clazz("android.widget.EditText").hintContains("Grund der Korrektur"))
                    editAt(scenario, reason, "EGVISUALDRAFT")
                    tap(checkbox(checked = false))
                    checkbox(checked = true)
                    val save = text("Korrekturversion speichern")
                    reveal(save, down = true)
                    device.awaitVisualMenuAction(save, 5_000)
                    mark("body_confirmed_ready")
                    mark("body_recreate_begin")
                    scenario.recreate()
                    val notice = reveal(text(interrupted), down = false)
                    val nextAction = device.awaitVisualNode(text("Neue Messung beginnen"), 5_000).visibleBounds
                    assertTrue("The interrupted form must lead directly to a fresh action", nextAction.centerY() > notice.centerY())
                    assertNull(device.findObject(editor))
                    assertNull(device.findObject(save))
                    assertEquals(listOf(original), db.bodyDao().versions())
                    assertEquals(ops, db.foodDao().operationCount())
                    mark("body_interrupted_ready")
                    mark("body_reselect_begin")
                    tap(reveal(text(correction), down = true))
                    correctionField()
                    ime(scenario, false)
                    mark("body_original_restored")
                    mark("body_approval_check_begin")
                    checkbox(checked = false)
                    reveal(save, down = true)
                    device.awaitVisualNode(save, 5_000) { it.selfOrAncestorMatches { n -> !n.isEnabled } }
                    assertEquals(listOf(original), db.bodyDao().versions())
                    assertEquals(ops, db.foodDao().operationCount())
                    mark("body_approval_reset")
                    // The new optional original-water template is visible on the regular form,
                    // but merely choosing a measurement type must not create a measurement.
                    mark("body_water_new_begin")
                    tap(reveal(text("Neue Messung beginnen"), down = true))
                    val water = reveal(text("Körperwasseranteil (%)"), down = false)
                    mark("body_water_options_ready")
                    mark("body_water_tap")
                    tap(water)
                    device.awaitVisualNode(text("Körperwasseranteil (%)"), 5_000) {
                        it.selfOrAncestorMatches { n -> n.isSelected || (n.isCheckable && n.isChecked) }
                    }
                    val emptyField = reveal(text("Originalwert in %"), down = true,
                        editor.hintContains("Originalwert in %"))
                    device.awaitVisualNode(editor, 5_000) {
                        it.visibleBounds.contains(emptyField.centerX(), emptyField.centerY()) &&
                            (it.text.isNullOrBlank() || it.text == "Originalwert in %")
                    }
                    assertNull(device.findObject(text("Körpermaß eindeutig benennen")))
                    assertEquals(listOf(original), db.bodyDao().versions())
                    assertEquals(ops, db.foodDao().operationCount())
                    mark("body_water_percent_ready")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            configuration.waitForIdleTimeout = normalIdle
            store.purgeBodyMeasurements("eg-visual-synthetic-body-cleanup", true)
        }
        Unit
    }
}
