package de.ernaehrung.demo

import android.app.Activity
import android.content.Context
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
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import de.ernaehrung.demo.data.fitness.HealthExtraKind
import de.ernaehrung.demo.data.fitness.HealthExtraSelection
import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualFitnessCoverageOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val timeout = 10_000L
    // In the recorded API 35 run the ten-second accessibility budget expired during the day scroll.
    private val scrollTimeout = 30_000L

    private fun text(label: String) = By.pkg(target.packageName).text(label)

    private fun mark(name: String) {
        Log.i("EG_VISUAL", "$name ${SystemClock.elapsedRealtimeNanos()}")
    }

    private fun bounds(selector: BySelector): Rect? = try {
        device.findObjects(selector).asSequence().map { it.visibleBounds }.firstOrNull { !it.isEmpty }
    } catch (_: StaleObjectException) {
        null
    }

    // Short forward swipes keep the date, coverage and adjacent overlap text in view together.
    // The bounded scroll phase is separate from navigation/read timeouts: each accessibility
    // lookup can wait for the real scrolling composition to settle while screenrecord runs.
    private fun scrollTo(label: String) {
        val started = SystemClock.uptimeMillis()
        val deadline = started + scrollTimeout
        val selector = text(label)
        val list = By.pkg(target.packageName).scrollable(true)
        var swipes = 0
        while (true) {
            val row = bounds(selector)
            val viewport = bounds(list)
            if (row != null && (viewport == null || row.bottom < viewport.bottom - 8)) {
                Log.i("EG_VISUAL_SCROLL", "Revealed $label after $swipes swipes in ${SystemClock.uptimeMillis() - started}ms")
                return
            }
            // Check the actual destination once more after the final gesture, even when the
            // previous wait crossed the deadline. Never report success just because time elapsed.
            if (SystemClock.uptimeMillis() >= deadline || swipes >= 16) {
                throw AssertionError("Unable to reveal $label after $swipes swipes; row=$row viewport=$viewport")
            }
            if (viewport == null) {
                SystemClock.sleep(60)
            } else {
                val x = viewport.centerX()
                val y = viewport.centerY()
                assertTrue(device.swipe(x, y + viewport.height() / 4, x, y, 35))
                swipes++
                device.waitForIdle(250)
            }
        }
    }

    private fun tap(selector: BySelector, marker: String) {
        val node = device.awaitVisualNode(selector, timeout) { item ->
            item.selfOrAncestorMatches { it.isClickable && it.isEnabled }
        }
        val point = node.visibleCenter
        mark(marker)
        assertTrue(device.click(point.x, point.y))
    }

    private fun requireRecordingEmulator() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE).forEach { setting ->
            assertEquals(setting, 1f, Settings.Global.getFloat(target.contentResolver, setting, -1f), 0f)
        }
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            val network = target.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            assertNull("An offline recording is required", network.activeNetwork)
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    @Test fun inspectSyntheticActivityCoverageAndOverlap() = runBlocking {
        requireRecordingEmulator()
        val database = FoodDatabase.localSandbox(target)
        val health = database.healthExtraDao()
        assertTrue(health.versions().isEmpty() && health.runs().isEmpty() && health.state() == null)
        val store = FoodStore(database)
        // A completed day inside the 28-day window, below the initial viewport even across midnight.
        val day = AppCalendar.today().minusDays(3)
        val hours = (AppCalendar.startOfDayMillis(day.plusDays(1)) - AppCalendar.startOfDayMillis(day)) / 3_600_000L
        val source = coverageOverlapSource(day)
        val coverage = "Aktivenergie-Intervalle decken 3 min 0,125 s von $hours h ab."
        val overlap = "Mehrfach erfasste Zeit: 2 min. Davon durch mehrere Quellen: 1 min."
        val title = "Datenlage für die Energieanalyse"
        try {
            val selected = HealthExtraSelection(setOf(HealthExtraKind.ACTIVE_ENERGY))
            store.authorizeHealthExtra("visual-coverage-authorize", selected, source, true)
            store.syncHealthExtra("visual-coverage-read", source)
            store.authorizeHealthExtra("visual-coverage-stop", null, source, true)
            val records = health.versions()
            assertEquals(3, records.size)
            val operations = database.foodDao().operationCount()
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName))
            mark("fitness_launch_begin")
            ActivityScenario.launch<Activity>(launch).use {
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 0"), timeout)
                    mark("fitness_home_ready")
                    tap(text("Mehr"), "fitness_menu_tap")
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), timeout)
                    mark("fitness_menu_ready")
                    scrollTo("Fitness")
                    tap(text("Fitness"), "fitness_entry_tap")
                    device.awaitVisualNode(text("Fitness · Samsung Health"), timeout)
                    mark("fitness_entry_ready")
                    scrollTo(title)
                    tap(text(title), "fitness_coverage_tap")
                    device.awaitVisualNode(text("28 Tage"), timeout)
                    device.awaitVisualNode(text("Tage mit überlappenden Aktivenergie-Intervallen: 1"), timeout)
                    mark("fitness_coverage_ready")
                    scrollTo("Tagesdetails")
                    tap(text("Tagesdetails"), "fitness_details_tap")
                    scrollTo("Keine Aktivenergie-Intervalle erfasst. Aktivität unbekannt.")
                    mark("fitness_details_ready")
                    mark("fitness_scroll_begin")
                    scrollTo(day.toString())
                    scrollTo(coverage)
                    scrollTo(overlap)
                    device.awaitVisualNode(text(coverage), timeout)
                    device.awaitVisualNode(text(overlap), timeout)
                    mark("fitness_overlap_ready")
                    tap(By.pkg(target.packageName).desc("Zurück"), "fitness_back")
                    // The button is unique to the restored Fitness screen. The outgoing title is plain text.
                    device.awaitVisualMenuAction(text(title), timeout)
                    assertEquals(records, health.versions())
                    assertEquals(operations, database.foodDao().operationCount())
                    assertEquals(1, source.reads)
                    mark("fitness_return_ready")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            store.purgeHealthExtra("visual-coverage-cleanup", true)
        }
    }
}
