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
class BodyRawMissingSourceOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun unlock() = prepareUnlockedTestDevice()

    private fun waitTag(tag: String) = compose.waitUntil(25_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
    }

    @Test fun selectedScaleKeepsItsUnknownCountAfterCorrectionWithoutShowingTheOtherScale() = runBlocking {
        assertTrue("Requires disposable emulator", Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        val db = FoodDatabase.localSandbox(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue(db.bodyDao().versions().isEmpty() && db.bodyDao().legacy().isEmpty())
        val store = FoodStore(db)
        val prefix = "synthetic-unknown-source-${UUID.randomUUID()}"
        val suffix = "WEIGHT__kg"
        val menu = "body_plot_sources_$suffix"
        val count = "body_plot_count_$suffix"
        val scaleA = BodyMeasurementInput(BodyMetric.WEIGHT, "70", LocalDate.now().minusDays(1).toString(),
            method = BodyMethod.SCALE, device = "Testwaage A", conditions = "morgens", quality = BodyQuality.MEASURED)
        try {
            val original = store.saveBodyMeasurement("$prefix-a", scaleA, null, true)
            store.saveBodyMeasurement("$prefix-b", scaleA.copy(rawValue = "75", device = "Testwaage B"), null, true)
            waitTag("workspace_tab_MORE")
            compose.onNodeWithTag("workspace_tab_MORE").performClick()
            waitTag("workspace_go_BODY_RAW")
            compose.onNodeWithTag("workspace_go_BODY_RAW").performScrollTo().performClick()
            waitTag(menu)
            compose.onNodeWithTag(menu).performScrollTo().performClick()
            compose.onNodeWithTag("body_plot_source_0_$suffix").performScrollTo().performClick()
            compose.onNodeWithTag("body_plot_$suffix").assertContentDescriptionContains("Testwaage A", substring = true)

            val corrected = store.saveBodyMeasurement("$prefix-correction",
                scaleA.copy(rawValue = null, correctionReason = "Ablesung unbekannt"), original, true)
            waitTag("body_raw_value_$corrected")
            compose.onNodeWithTag(menu).assertTextContains("Testwaage A", substring = true)
            compose.onNodeWithTag(count).assertTextEquals("Rohmesspunkte · 0 darstellbar · 1 unbekannt")
            compose.onNodeWithTag("body_plot_$suffix").assertDoesNotExist()
            compose.onNodeWithTag(menu).performScrollTo().performClick()
            compose.onNodeWithTag("body_plot_source_1_$suffix").performScrollTo().performClick()
            compose.onNodeWithTag(count).assertTextEquals("Rohmesspunkte · 1 darstellbar · 0 unbekannt")
            compose.onNodeWithTag("body_plot_$suffix").assertContentDescriptionContains("Testwaage B", substring = true)
        } finally {
            store.purgeBodyMeasurements("$prefix-cleanup", true)
        }
        Unit
    }
}
