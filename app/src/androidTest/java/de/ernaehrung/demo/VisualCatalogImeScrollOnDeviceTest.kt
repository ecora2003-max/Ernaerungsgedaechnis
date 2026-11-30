package de.ernaehrung.demo

import android.app.Activity
import android.graphics.Point
import android.graphics.Rect
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import de.ernaehrung.demo.data.local.FoodDatabase
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualCatalogImeScrollOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val timeout = 10_000L
    private val query = "EGVISUAL4711"
    private val editor = "Produkt speichern / neue Version"
    private val empty = "Keine passenden Produkte im lokalen Katalog."
    private val input get() = By.pkg(target.packageName).clazz("android.widget.EditText")

    private fun text(label: String) = By.pkg(target.packageName).text(label)

    private fun mark(name: String) {
        Log.i("EG_VISUAL", "$name ${SystemClock.elapsedRealtimeNanos()}")
    }

    private fun tap(selector: BySelector, marker: String) {
        val point = Point()
        device.awaitVisualNode(selector, timeout) { node ->
            if (!node.selfOrAncestorMatches { it.isEnabled && it.isClickable }) return@awaitVisualNode false
            val center = node.visibleCenter
            point.set(center.x, center.y)
            true
        }
        mark(marker)
        assertTrue(device.click(point.x, point.y))
    }

    private fun ime(scenario: ActivityScenario<Activity>, expected: Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeout
        do {
            var shown: Boolean? = null
            scenario.onActivity { shown = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) }
            if (shown == expected) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Expected IME visibility $expected")
    }

    private fun pageViewport(scenario: ActivityScenario<Activity>): Rect {
        val usable = Rect()
        scenario.onActivity { activity ->
            val metrics = activity.windowManager.currentWindowMetrics
            val insets = requireNotNull(activity.window.decorView.rootWindowInsets)
            assertTrue(insets.isVisible(WindowInsets.Type.ime()))
            val keyboardHeight = insets.getInsets(WindowInsets.Type.ime()).bottom
            assertTrue(keyboardHeight > 0)
            usable.set(metrics.bounds)
            usable.bottom -= keyboardHeight
        }
        val area = Rect()
        device.awaitVisualNode(By.pkg(target.packageName).scrollable(true), timeout) { node ->
            area.set(node.visibleBounds)
            area.intersect(usable) && area.width() > usable.width() / 2 && area.height() > 4
        }
        return area
    }

    // A clipped accessibility node can exist even though its text meets the bottom navigation.
    private fun inside(selector: BySelector, viewport: Rect): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeout
        do {
            try {
                return device.findObjects(selector).any {
                    val row = it.visibleBounds
                    !row.isEmpty && viewport.contains(row) && row.top > viewport.top && row.bottom < viewport.bottom
                }
            } catch (_: StaleObjectException) {
                // A replaced node does not prove that content is offscreen.
                SystemClock.sleep(50)
            }
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Unable to read current bounds for $selector")
    }

    private fun swipeUntil(viewport: Rect, forward: Boolean, observed: () -> Boolean) {
        val upper = viewport.top + viewport.height() / 4
        val lower = viewport.bottom - viewport.height() / 4
        val x = viewport.left + viewport.width() * 3 / 4
        repeat(4) {
            assertTrue(device.swipe(x, if (forward) lower else upper, x, if (forward) upper else lower, 35))
            device.waitForIdle(300)
            if (observed()) return
        }
        throw AssertionError("Scroll did not reveal the expected catalog content")
    }

    private fun scrollWithKeyboard(scenario: ActivityScenario<Activity>) {
        val viewport = pageViewport(scenario)
        val field = input.focused(true).textContains(query)
        device.awaitVisualNode(field, timeout)
        assertTrue(inside(field, viewport))
        assertFalse("The result must begin below the usable viewport", inside(text(empty), viewport))
        val samples = AtomicInteger()
        val hidden = AtomicBoolean()
        lateinit var decor: View
        scenario.onActivity { decor = it.window.decorView }
        val observer = ViewTreeObserver.OnPreDrawListener {
            samples.incrementAndGet()
            if (decor.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true) hidden.set(true)
            true
        }
        scenario.onActivity { decor.viewTreeObserver.addOnPreDrawListener(observer) }
        try {
            mark("catalog_ime_scroll_down_begin")
            swipeUntil(viewport, true) { inside(text(editor), viewport) && inside(text(empty), viewport) }
            device.awaitVisualMenuAction(text(editor), timeout)
            ime(scenario, true)
            mark("catalog_ime_result_ready")
            mark("catalog_ime_scroll_up_begin")
            swipeUntil(viewport, false) { inside(field, viewport) && !inside(text(empty), viewport) }
            ime(scenario, true)
            device.awaitVisualNode(text("Lager"), timeout) { it.selfOrAncestorMatches { n -> n.isSelected } }
            mark("catalog_ime_field_restored")
        } finally {
            scenario.onActivity { decor.viewTreeObserver.removeOnPreDrawListener(observer) }
        }
        assertTrue("No app draw observed while scrolling", samples.get() > 0)
        assertFalse("IME hidden during a drawn app frame while scrolling", hidden.get())
    }

    private fun requireRecordingEmulator() {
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
            assertNull("An offline emulator is required", target.getSystemService(ConnectivityManager::class.java).activeNetwork)
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    @Test fun revealCatalogResultWithTheKeyboardOpenAndReturnToTheQuery() = runBlocking {
        requireRecordingEmulator()
        val dao = FoodDatabase.localSandbox(target).foodDao()
        assertTrue(dao.allVersions().isEmpty())
        assertEquals(0, dao.operationCount())
        val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName))
        mark("catalog_ime_launch_begin")
        ActivityScenario.launch<Activity>(launch).use { scenario ->
            try {
                device.awaitVisualNode(text("Bekannte Produkte: 0"), timeout)
                mark("catalog_ime_home_ready")
                tap(text("Mehr"), "catalog_ime_menu_tap")
                device.awaitVisualNode(text("Deine Arbeitsbereiche"), timeout)
                mark("catalog_ime_menu_ready")
                tap(text("Katalog"), "catalog_ime_open")
                device.awaitVisualNode(input, timeout)
                mark("catalog_ime_catalog_ready")
                tap(input, "catalog_ime_focus")
                ime(scenario, true)
                device.executeShellCommand("input text $query")
                device.awaitVisualNode(input.focused(true).textContains(query), timeout)
                mark("catalog_ime_query_ready")
                scrollWithKeyboard(scenario)
                mark("catalog_ime_back")
                // Android can return false even after Back was delivered. Observe the IME and page.
                device.pressBack()
                ime(scenario, false)
                device.awaitVisualNode(input.textContains(query), timeout)
                device.awaitVisualNode(text(empty), timeout)
                device.awaitVisualNode(text("Lager"), timeout) { it.selfOrAncestorMatches { n -> n.isSelected } }
                assertTrue(dao.allVersions().isEmpty())
                assertEquals(0, dao.operationCount())
                mark("catalog_ime_closed")
            } finally {
                device.preserveVisualFrameStats(target)
            }
            device.recordVisualPostroll()
        }
    }
}
