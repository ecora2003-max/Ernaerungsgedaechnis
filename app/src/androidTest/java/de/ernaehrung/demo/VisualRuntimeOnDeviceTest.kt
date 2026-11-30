package de.ernaehrung.demo

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowInsets
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real input, real app and platform clock. Screen recording runs outside this test. */
@RunWith(AndroidJUnit4::class)
class VisualRuntimeOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val waitMs = 10_000L

    private fun text(value: String): BySelector = By.pkg(target.packageName).text(value)

    private fun visible(selector: BySelector): UiObject2 = device.awaitVisualNode(selector, waitMs)

    private fun tap(selector: BySelector, event: String) {
        val point = visible(selector).visibleCenter
        mark(event)
        assertTrue("Android rejected touch on $selector", device.click(point.x, point.y))
    }

    private fun selected(label: String) {
        device.awaitVisualNode(text(label), waitMs, "selected tab '$label'") { labelNode ->
            labelNode.selfOrAncestorMatches { it.isSelected }
        }
    }

    private val scrollDiagnostics = InstrumentationRegistry.getArguments()
        .getString("eg_catalog_scroll_capture")?.let(::VisualCatalogScrollDiagnostics)

    @After
    fun saveCatalogScrollTiming() {
        scrollDiagnostics?.save(target)
    }

    private fun scrollUntil(label: String, forwards: Boolean) {
        val direction = if (forwards) "down" else "up"
        val selector = text(label)
        val initiallyVisible = scrollDiagnostics.observe(direction, 0, "target") {
            device.findObject(selector)?.visibleBounds?.isEmpty == false
        }
        check(!initiallyVisible) {
            "The fixture already shows '$label'; this viewport cannot prove the scroll"
        }
        repeat(12) { index ->
            val attempt = index + 1
            val bounds = scrollDiagnostics.observe(direction, attempt, "scrollable") {
                visible(By.pkg(target.packageName).scrollable(true)).visibleBounds
            }
            val upper = bounds.top + bounds.height() / 4
            val lower = bounds.bottom - bounds.height() / 4
            val start = if (forwards) lower else upper
            val end = if (forwards) upper else lower
            val x = bounds.centerX()
            val steps = 32
            assertTrue(scrollDiagnostics.observe(direction, attempt, "swipe") {
                device.swipe(x, start, x, end, steps)
            })
            scrollDiagnostics?.swipe(direction, attempt, bounds, x, start, x, end, steps)
            scrollDiagnostics.observe(direction, attempt, "idle") { device.waitForIdle(350) }
            val reached = scrollDiagnostics.observe(direction, attempt, "target", resultFlag = { it?.isEmpty == false }) {
                device.findObject(selector)?.visibleBounds
            }
            if (reached != null && !reached.isEmpty) {
                scrollDiagnostics?.reachedTarget(direction, label, reached)
                return
            }
        }
        throw AssertionError("Unable to scroll to '$label'")
    }

    private fun checkIme(scenario: ActivityScenario<Activity>, expected: Boolean) {
        val deadline = SystemClock.uptimeMillis() + waitMs
        do {
            var shown: Boolean? = null
            scenario.onActivity { activity ->
                shown = activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime())
            }
            if (shown == expected) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("IME visible=$expected was not observed")
    }

    private fun mark(event: String) {
        Log.i("EG_VISUAL", "$event ${SystemClock.elapsedRealtimeNanos()}")
    }

    @Test
    fun catalogSearchThroughMoreAndBack() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue("Use the portrait phone viewport", device.displayHeight > device.displayWidth)
        val network = target.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            assertNull("Use a clean offline emulator", network.activeNetwork)
        } finally {
            automation.dropShellPermissionIdentity()
        }
        listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE).forEach { scale ->
            assertEquals("Real-time animation required for $scale", 1f,
                Settings.Global.getFloat(target.contentResolver, scale, -1f), 0f)
        }

        val launcherIntent = requireNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName))
        mark("launch_begin")
        ActivityScenario.launch<Activity>(launcherIntent).use { scenario ->
            try {
                visible(text("Bekannte Produkte: 0"))
                listOf("Start", "Lager", "Scan", "Planung", "Mehr").forEach { visible(text(it)) }
                selected("Start")
                mark("home_ready")
                tap(text("Mehr"), "more_tap")
                val heading = "Deine Arbeitsbereiche"
                device.awaitVisualNode(text(heading), waitMs, observedBounds = scrollDiagnostics?.let { diagnostics ->
                    { bounds -> diagnostics.menuHeading(heading, bounds) }
                })
                selected("Mehr")
                mark("more_ready")

                mark("scroll_down_begin")
                scrollUntil("Trainingsjournal", forwards = true)
                mark("scroll_down_ready")
                mark("scroll_up_begin")
                scrollUntil("Katalog", forwards = false)
                mark("scroll_up_ready")

                tap(text("Katalog"), "catalog_tap")
                val input = By.pkg(target.packageName).clazz("android.widget.EditText")
                visible(input)
                selected("Lager")
                mark("catalog_ready")

                tap(input, "focus_tap")
                visible(By.pkg(target.packageName).clazz("android.widget.EditText").focused(true))
                checkIme(scenario, true)
                mark("ime_ready")
                mark("query_begin")
                device.executeShellCommand("input text EGVISUAL4711")
                visible(By.pkg(target.packageName).clazz("android.widget.EditText").textContains("EGVISUAL4711"))
                mark("query_ready")

                mark("ime_back")
                device.pressBack()
                checkIme(scenario, false)
                visible(text("Keine passenden Produkte im lokalen Katalog."))
                selected("Lager")
                mark("empty_result_ready")

                tap(By.pkg(target.packageName).desc("Zurück"), "app_back")
                // Navigation restores the previous scroll offset. The menu action is
                // visible there even if the section heading is above the viewport.
                selected("Mehr")
                device.awaitVisualMenuAction(text("Katalog"), waitMs)
                mark("more_restored")
                // UiAutomator can return false after delivering Back. Prove the result on screen.
                mark("system_back")
                device.pressBack()
                visible(text("Bekannte Produkte: 0"))
                selected("Start")
                mark("home_restored")
            } finally {
                device.preserveVisualFrameStats(target)
            }
            device.recordVisualPostroll()
        }
    }
}
