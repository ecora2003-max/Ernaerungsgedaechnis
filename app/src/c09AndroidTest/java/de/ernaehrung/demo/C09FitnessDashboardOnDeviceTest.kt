package de.ernaehrung.demo

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class C09FitnessDashboardOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun tap(tag: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun capture(name: String, nativeText: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val directory = requireNotNull(target.getExternalFilesDir("c09-fitness"))
        val file = File(directory, "$name.png")
        val device = UiDevice.getInstance(instrumentation)
        val marker = By.pkg(target.packageName).textContains(nativeText)
        assertTrue(device.wait(Until.hasObject(marker), 10_000))
        device.waitForIdle(1_500)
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

    @Test fun roomMeasurementsCompareWithoutChangingSourcesOrHistory() = runBlocking {
        prepareUnlockedTestDevice()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.resources.getBoolean(R.bool.c09_functional_enabled))
        assertTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        val database = FoodDatabase.localSandbox(context)
        val store = FoodStore(database)
        val origin = FitnessHealthPolicy.SAMSUNG_PACKAGE
        val auth = database.healthDao().state(origin)
        assertFalse(auth?.enabled == true)
        val initial = store.bodyMeasurementHistory().first()
        assertTrue(initial.versions.isEmpty() && initial.legacy.isEmpty())
        val token = "c09-chart-${UUID.randomUUID()}"
        val today = LocalDate.now()
        try {
            store.saveBodyMeasurement("$token-a", BodyMeasurementInput(BodyMetric.WEIGHT, "71,10", today.toString()), null, true)
            store.saveBodyMeasurement("$token-b", BodyMeasurementInput(BodyMetric.WEIGHT, null, today.minusDays(8).toString()), null, true)
            store.saveBodyMeasurement("$token-c", BodyMeasurementInput(BodyMetric.WAIST, "80,20", today.toString()), null, true)
            val versions = database.bodyDao().versions()
            val operations = store.operations().first()
            tap("workspace_go_FITNESS")
            tap("c09_body_period_WEEK")
            compose.onNodeWithTag("body_plot_count_WEIGHT__kg").assertTextEquals("Rohmesspunkte · 1 darstellbar · 0 unbekannt")
            tap("c09_body_next_point_WEIGHT__kg")
            compose.onNodeWithTag("c09_body_point_WEIGHT__kg").assertTextContains("71,10 kg", substring = true)
            compose.onNodeWithTag("body_plot_WEIGHT__kg").performScrollTo().assertIsDisplayed()
            capture("messwerte", "Rohmesspunkte")
            tap("c09_body_compare_WAIST__cm")
            compose.onNodeWithTag("body_plot_count_WAIST__cm").assertTextEquals("Rohmesspunkte · 1 darstellbar · 0 unbekannt")
            tap("c09_body_period_MONTH")
            compose.onNodeWithTag("body_plot_count_WEIGHT__kg").assertTextEquals("Rohmesspunkte · 1 darstellbar · 1 unbekannt")
            tap("c09_fitness_sources")
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("fitness_opt_in").fetchSemanticsNodes().size == 1 }
            compose.onNodeWithTag("fitness_opt_in").assertIsOff()
            compose.onNodeWithTag("fitness_connect").assertIsNotEnabled()
            compose.onNodeWithTag("fitness_opt_in").performScrollTo().assertIsDisplayed()
            capture("quellen", "Schritte und Trainings aus Samsung Health")
            assertEquals(auth, database.healthDao().state(origin))
            assertEquals(versions, database.bodyDao().versions())
            assertEquals(operations, store.operations().first())
        } finally {
            store.purgeBodyMeasurements("$token-cleanup", true)
        }
    }
}
