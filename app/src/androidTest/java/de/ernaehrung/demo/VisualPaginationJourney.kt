package de.ernaehrung.demo

import android.app.Activity
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import de.ernaehrung.demo.data.local.FoodDatabase
import org.junit.Assert.*

/** Real launcher, accessibility lookup and touch input on the disposable recording AVD. */
internal class VisualPaginationJourney(private val prefix: String) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private fun text(label: String) = By.pkg(target.packageName).text(label)

    fun freshDatabase(): FoodDatabase {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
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
        assertFalse("Refuse to add fixtures to an existing database",
            target.getDatabasePath(FoodDatabase.TEST_DATABASE_NAME).exists())
        return FoodDatabase.localSandbox(target)
    }

    private fun mark(event: String) {
        Log.i("EG_VISUAL", "${prefix}_${event} ${SystemClock.elapsedRealtimeNanos()}")
    }

    private fun click(node: UiObject2) {
        val bounds = node.visibleBounds
        assertFalse(bounds.isEmpty)
        assertTrue(device.click(bounds.centerX(), bounds.centerY()))
    }

    fun visible(label: String) = device.awaitVisualNode(text(label), 8_000)

    // UiObject2.scroll ends the gesture at rest. Each finite step overlaps the previous viewport.
    private fun reveal(label: String): UiObject2 {
        val selector = text(label)
        val deadline = SystemClock.uptimeMillis() + 40_000L
        while (SystemClock.uptimeMillis() < deadline) {
            val viewport = device.awaitVisualNode(By.pkg(target.packageName).scrollable(true), 5_000) {
                it.visibleBounds.width() > device.displayWidth / 2
            }
            try {
                val area = viewport.visibleBounds
                val match = device.findObjects(selector).firstOrNull {
                    val bounds = it.visibleBounds
                    !bounds.isEmpty && area.contains(bounds.centerX(), bounds.centerY())
                }
                if (match != null) return match
                if (!viewport.scroll(Direction.DOWN, 0.8f)) return visible(label)
            } catch (_: StaleObjectException) {
                // Relocate after recomposition. Never repeat a tap.
            }
        }
        throw AssertionError("Could not reach $label on the recorded screen")
    }

    fun inspect(section: String, label: String) {
        mark("${section}_seek")
        reveal(label)
        mark("${section}_ready")
    }

    fun expand(section: String, button: String, result: String) {
        mark("${section}_seek")
        reveal(button)
        mark("${section}_button")
        val enabled = device.awaitVisualNode(text(button), 5_000) { row ->
            row.selfOrAncestorMatches { it.isEnabled && it.isClickable }
        }
        mark("${section}_tap")
        click(enabled)
        // No positioning input between the tap and the newly rendered row.
        visible(result)
        mark("${section}_row")
    }

    fun record(products: Int, menu: String, title: String, inspect: () -> Unit) {
        val config = Configurator.getInstance()
        val previous = config.waitForIdleTimeout
        try {
            config.waitForIdleTimeout = 150L
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName))
            mark("launch")
            ActivityScenario.launch<Activity>(launch).use {
                try {
                    visible("Bekannte Produkte: $products")
                    mark("home")
                    mark("more_tap")
                    click(visible("Mehr"))
                    visible("Deine Arbeitsbereiche")
                    mark("more_ready")
                    val action = reveal(menu)
                    mark("open")
                    click(action)
                    visible(title)
                    mark("ready")
                    inspect()
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            config.waitForIdleTimeout = previous
        }
    }
}
