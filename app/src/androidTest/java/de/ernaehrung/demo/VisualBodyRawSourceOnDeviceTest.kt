package de.ernaehrung.demo

import android.app.Activity
import android.graphics.Rect
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import de.ernaehrung.demo.data.fitness.BodyMeasurementInput
import de.ernaehrung.demo.data.fitness.BodyMethod
import de.ernaehrung.demo.data.fitness.BodyMetric
import de.ernaehrung.demo.data.fitness.BodyQuality
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualBodyRawSourceOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private fun text(label: String) = By.pkg(pkg).text(label)
    private fun mark(name: String) = Log.i("EG_VISUAL", "body_raw_group_$name ${SystemClock.elapsedRealtimeNanos()}")
    private fun tap(bounds: Rect) = assertTrue(device.click(bounds.centerX(), bounds.centerY()))

    private fun reveal(selector: BySelector, down: Boolean = true): Rect {
        val deadline = SystemClock.uptimeMillis() + 15_000
        do {
            val area = device.awaitVisualNode(By.pkg(pkg).scrollable(true), 5_000) {
                it.visibleBounds.width() > device.displayWidth / 2
            }.visibleBounds
            val row = try {
                device.findObjects(selector).firstOrNull { !it.visibleBounds.isEmpty }?.visibleBounds
            } catch (_: StaleObjectException) {
                null
            }
            if (row != null && row.centerY() in area.top + 6 until area.bottom - 6) return row
            if (SystemClock.uptimeMillis() >= deadline) break
            val top = area.top + area.height() / 5
            val bottom = area.bottom - area.height() / 5
            assertTrue(device.swipe(area.centerX(), if (down) bottom else top,
                area.centerX(), if (down) top else bottom, 28))
            device.waitForIdle(220)
        } while (true)
        throw AssertionError("Could not reveal $selector")
    }

    @Test fun selectOneMeasurementGroupAndRestoreBothOriginals() = runBlocking {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        for (setting in listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE)) {
            assertEquals(setting, 1f, Settings.Global.getFloat(target.contentResolver, setting, -1f), 0f)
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
        val today = LocalDate.now()
        val sample = BodyMeasurementInput(BodyMetric.WEIGHT, "68,21", today.minusDays(1).toString(),
            device = "Testwaage A", method = BodyMethod.SCALE, quality = BodyQuality.MEASURED, conditions = "morgens")
        val operations = db.foodDao().operationCount()
        val configuration = Configurator.getInstance()
        val normalIdle = configuration.waitForIdleTimeout
        try {
            store.saveBodyMeasurement("visual-raw-source-a", sample, null, true)
            store.saveBodyMeasurement("visual-raw-source-b", sample.copy(rawValue = "74,25",
                localDate = today.toString(), device = "Testwaage B", conditions = "abends"), null, true)
            val originals = db.bodyDao().versions()
            val firstRow = text("Gewicht: 68,21 kg · Version 1")
            val secondRow = text("Gewicht: 74,25 kg · Version 1")
            val all = text("Messgruppe wählen: Alle (2)")
            val onePoint = text("Rohmesspunkte · 1 darstellbar · 0 unbekannt")
            val twoPoints = text("Rohmesspunkte · 2 darstellbar · 0 unbekannt")
            configuration.waitForIdleTimeout = 250
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("launch_begin")
            ActivityScenario.launch<Activity>(launch).use {
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 0"), 10_000)
                    mark("home_ready")
                    mark("more_begin")
                    tap(device.awaitVisualNode(text("Mehr"), 5_000).visibleBounds)
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), 8_000)
                    mark("menu_ready")
                    mark("open_begin")
                    tap(reveal(text("Körperverlauf")))
                    device.awaitVisualNode(text("Körperverlauf · Rohwerte"), 8_000)
                    tap(reveal(text("7 Tage")))
                    reveal(twoPoints)
                    val chooseAll = reveal(all, down = false)
                    mark("all_ready")
                    mark("select_begin")
                    tap(chooseAll)
                    val chooseB = device.awaitVisualNode(By.pkg(pkg).textStartsWith("2. Waage"), 5_000) {
                        it.text?.contains("Testwaage B") == true
                    }
                    tap(chooseB.visibleBounds)
                    reveal(onePoint)
                    mark("filtered_chart_ready")
                    mark("original_scroll_begin")
                    reveal(By.pkg(pkg).textStartsWith("6 Kalendertage ohne erfassten bekannten Wert in dieser Messgruppe."))
                    reveal(secondRow)
                    reveal(text("Messbedingungen: abends"))
                    mark("filtered_original_ready")
                    mark("reset_begin")
                    val selected = By.pkg(pkg).textStartsWith("Messgruppe wählen: 2. Waage")
                    tap(reveal(selected, down = false))
                    tap(device.awaitVisualNode(text("Alle Messgruppen"), 5_000).visibleBounds)
                    reveal(twoPoints)
                    mark("reset_chart_ready")
                    mark("reset_originals_begin")
                    reveal(By.pkg(pkg).textStartsWith("5 Kalendertage ohne erfassten bekannten Wert."))
                    reveal(secondRow)
                    reveal(firstRow)
                    assertEquals(originals, db.bodyDao().versions())
                    assertEquals(operations, db.foodDao().operationCount())
                    mark("reset_originals_ready")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            configuration.waitForIdleTimeout = normalIdle
            store.purgeBodyMeasurements("visual-raw-source-cleanup", true)
        }
        Unit
    }
}
