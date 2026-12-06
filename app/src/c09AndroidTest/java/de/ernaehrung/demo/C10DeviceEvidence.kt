package de.ernaehrung.demo

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import de.ernaehrung.demo.ui.c09.design.GlassBlurKey
import de.ernaehrung.demo.ui.c09.design.GlassDepthKey
import java.io.File
import org.junit.Assert.*

/** Only frames from the real, foreground isolated Activity qualify as evidence. */
internal class C10DeviceEvidence(private val compose: ComposeTestRule, folder: String) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    val device = UiDevice.getInstance(instrumentation)
    private val directory = requireNotNull(target.getExternalFilesDir(folder))

    fun waitFor(tag: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
    }

    fun tap(tag: String, scroll: Boolean = true) {
        waitFor(tag)
        val node = compose.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        compose.waitUntil(15_000) { runCatching { node.assertIsEnabled(); true }.getOrDefault(false) }
        node.performClick()
    }

    fun tab(name: String) {
        tap("workspace_tab_$name", scroll = false)
        compose.onNodeWithTag("workspace_tab_$name").assertIsSelected()
    }

    fun glass(depth: Int) {
        compose.waitUntil(10_000) {
            runCatching {
                compose.onNodeWithTag("glass-scene")
                    .assert(SemanticsMatcher.expectValue(GlassDepthKey, depth))
                    .assert(SemanticsMatcher.expectValue(GlassBlurKey, if (Build.VERSION.SDK_INT >= 31 && depth > 0) 14 else 0))
            }.isSuccess
        }
    }

    fun shot(name: String, anchor: String, nativeText: String, scroll: Boolean = true) {
        waitFor(anchor)
        val node = compose.onNodeWithTag(anchor)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed()
        compose.waitForIdle()
        val marker = By.pkg(target.packageName).textContains(nativeText)
        assertTrue("Expected visible real frame: $name ($nativeText)", device.wait(Until.hasObject(marker), 10_000))
        device.waitForIdle(1_500)
        val file = File(directory, "$name.png")
        var previous: Bitmap? = null
        try {
            compose.waitUntil(12_000) {
                SystemClock.sleep(200)
                val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                val bitmap = if (image.config == Bitmap.Config.HARDWARE) {
                    requireNotNull(image.copy(Bitmap.Config.ARGB_8888, false)).also { image.recycle() }
                } else image
                val stable = previous?.sameAs(bitmap) == true
                previous?.recycle(); previous = bitmap
                stable && device.currentPackageName == target.packageName && device.hasObject(marker)
            }
            file.outputStream().use { assertTrue(requireNotNull(previous).compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { previous?.recycle() }
        assertTrue(file.length() > 0)
    }
}
