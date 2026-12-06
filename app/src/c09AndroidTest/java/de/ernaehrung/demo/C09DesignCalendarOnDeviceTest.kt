package de.ernaehrung.demo

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import de.ernaehrung.demo.ui.c09.design.GlassBlurKey
import de.ernaehrung.demo.ui.c09.design.GlassDepthKey
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import kotlin.math.abs

/** Render both views through the candidate's actual planning tab and its native dialog. */
@RunWith(AndroidJUnit4::class)
class C09DesignCalendarOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun planningCalendarShowsDifferentMonthsAndYearsAndReturnsTheConfirmedDay() {
        prepareUnlockedTestDevice(offline = false)
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(target.resources.getBoolean(R.bool.c09_functional_enabled))
        compose.onNodeWithTag("workspace_tab_PLAN").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("c09-period-calendar").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("c09-period-calendar").performScrollTo().performClick()
        compose.onNodeWithTag("glass-scene").assert(SemanticsMatcher.expectValue(GlassDepthKey, 1))
            .assert(SemanticsMatcher.expectValue(GlassBlurKey, if (Build.VERSION.SDK_INT >= 31) 14 else 0))
        compose.onNodeWithTag("c09-calendar-month").assertIsDisplayed()
        compose.onNodeWithTag("c09-calendar-years").assertDoesNotExist()
        val selected = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true) and SemanticsMatcher("calendar day") {
            it.config.getOrElse(SemanticsProperties.TestTag) { "" }.startsWith("glass-date-")
        }).assertIsDisplayed().fetchSemanticsNode().config[SemanticsProperties.TestTag]
        val date = LocalDate.parse(selected.removePrefix("glass-date-"))
        val month = stableCalendarCapture("Mo")

        compose.onNodeWithTag("c09-calendar-mode").performClick()
        compose.onNodeWithTag("c09-calendar-month").assertDoesNotExist()
        compose.onNodeWithTag("c09-calendar-years").assertIsDisplayed()
        compose.onNodeWithTag("c09-year-${date.year}").assertIsDisplayed().assertIsSelected()
        val year = stableCalendarCapture("Jahr auswählen", month)
        val output = requireNotNull(target.getExternalFilesDir("c09-design"))
        try {
            save(month, File(output, "glass-calendar.png"))
            save(year, File(output, "glass-calendar-year.png"))
        } finally {
            month.recycle()
            year.recycle()
        }

        val other = date.minusYears(1)
        compose.onNodeWithTag("c09-year-${other.year}").performClick()
        compose.onNodeWithTag("c09-calendar-years").assertDoesNotExist()
        compose.onNodeWithTag("glass-date-$other").performClick().assertIsSelected()
        compose.onNodeWithTag("c09-calendar-confirm").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("c09-plan-day-$other").fetchSemanticsNodes().isNotEmpty() }
    }

    /** Check the foreground native window as well as Compose state. Require stable
     * full-screen pixels and reject stale/identical frames from the compositor. */
    private fun stableCalendarCapture(visibleLabel: String, month: Bitmap? = null): Bitmap {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val app = instrumentation.targetContext.packageName
        var last: Bitmap? = null
        try {
            compose.waitUntil(12_000) {
                if (device.currentPackageName != app || !device.hasObject(By.pkg(app).text(visibleLabel))) return@waitUntil false
                val captured = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                val frame = if (captured.config == Bitmap.Config.HARDWARE) {
                    requireNotNull(captured.copy(Bitmap.Config.ARGB_8888, false)).also { captured.recycle() }
                } else captured
                val stable = last?.sameAs(frame) == true
                last?.recycle()
                last = frame
                stable && hasCalendarContrast(frame) && (month == null || visiblyDifferent(month, frame))
            }
            return requireNotNull(last)
        } catch (failure: Throwable) {
            last?.recycle()
            throw failure
        }
    }

    private fun hasCalendarContrast(frame: Bitmap): Boolean {
        var dark = 0
        var light = 0
        // Both calendar grids have readable dark labels on a light glass surface.
        for (y in frame.height / 3 until 2 * frame.height / 3 step maxOf(1, frame.height / 160)) {
            for (x in frame.width / 6 until 5 * frame.width / 6 step maxOf(1, frame.width / 160)) {
                val green = android.graphics.Color.green(frame.getPixel(x, y))
                if (green < 140) dark++
                if (green > 200) light++
            }
        }
        return dark >= 10 && light >= 50
    }

    private fun visiblyDifferent(a: Bitmap, b: Bitmap): Boolean {
        // Fixed central viewport in both full-screen frames excludes the system bars
        // and navigation. A clock tick, metadata or different image size cannot pass.
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        var changed = 0
        var total = 0
        for (y in h / 3 until 2 * h / 3 step maxOf(1, h / 120)) {
            for (x in w / 8 until 7 * w / 8 step maxOf(1, w / 100)) {
                val first = a.getPixel(x, y)
                val second = b.getPixel(x, y)
                val difference = maxOf(
                    abs(android.graphics.Color.red(first) - android.graphics.Color.red(second)),
                    abs(android.graphics.Color.green(first) - android.graphics.Color.green(second)),
                    abs(android.graphics.Color.blue(first) - android.graphics.Color.blue(second)),
                )
                if (difference > 16) changed++
                total++
            }
        }
        return total > 0 && changed * 100 >= 3 * total
    }

    private fun save(bitmap: Bitmap, destination: File) {
        destination.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
