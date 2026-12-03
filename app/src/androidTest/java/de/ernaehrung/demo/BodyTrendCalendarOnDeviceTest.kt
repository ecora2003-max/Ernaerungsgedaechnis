package de.ernaehrung.demo

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BodyTrendCalendarOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun unlock() = prepareUnlockedTestDevice()

    private fun tap(tag: String) {
        compose.waitUntil(25_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
        val node = compose.onNodeWithTag(tag)
        if (tag.startsWith("workspace_tab_")) node.performClick() else node.performScrollTo().performClick()
    }

    @Test fun allDatesIncludeTheSameLeadingAndTrailingRawDaysForEachSourceMedian() = runBlocking {
        assertTrue("Requires disposable emulator", Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        val db = FoodDatabase.localSandbox(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue(db.bodyDao().versions().isEmpty() && db.bodyDao().legacy().isEmpty())
        val store = FoodStore(db)
        val token = "synthetic-trend-range-${UUID.randomUUID()}"
        val today = LocalDate.now()
        val first = today.minusDays(31)
        val last = first.plusDays(28)
        suspend fun record(day: Int, device: String, raw: String?) {
            val value = BodyMeasurementInput(BodyMetric.WEIGHT, raw, first.plusDays(day.toLong()).toString(),
                method = BodyMethod.SCALE, device = device, conditions = "morgens", quality = BodyQuality.MEASURED)
            store.saveBodyMeasurement("$token-$device-$day", value, null, true)
        }
        try {
            record(0, "A", null)
            for (day in 2..8) record(day, "A", "70")
            for (day in 14..20) record(day, "B", "75")
            record(28, "B", "76")
            val versions = db.bodyDao().versions()
            tap("workspace_tab_MORE")
            tap("workspace_go_BODY_RAW")
            tap("body_raw_period_ALL")
            compose.onNodeWithText("7-Tage-Median · Gewicht").performScrollTo().performClick()
            for (median in listOf(70, 75)) {
                compose.onNodeWithText("$first bis $last · Medianbereich $median bis $median kg")
                    .performScrollTo().assertIsDisplayed()
            }
            compose.onAllNodesWithTag("body_trend_chart").assertCountEquals(2)
            compose.onNodeWithText("Letzter Median am ${first.plusDays(20)}: 75 kg.", substring = true).assertExists()
            assertEquals(versions, db.bodyDao().versions())
        } finally {
            store.purgeBodyMeasurements("$token-cleanup", true)
        }
        Unit
    }
}
