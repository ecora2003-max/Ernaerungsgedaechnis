package de.ernaehrung.demo

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import de.ernaehrung.demo.data.local.FoodDatabase
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real isolated Activity; recipe preferences persist locally without food or plan transactions. */
@RunWith(AndroidJUnit4::class)
class C11PreferencesOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun prepare() = prepareUnlockedTestDevice()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun waitFor(tag: String) {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
    }
    private fun tap(tag: String, scroll: Boolean = true) {
        waitFor(tag)
        val node = compose.onNodeWithTag(tag)
        if (scroll) node.performScrollTo()
        compose.waitUntil(20_000) { runCatching { node.assertIsEnabled(); true }.getOrDefault(false) }
        node.performClick()
    }
    private fun showSettings() {
        tap("workspace_tab_MORE", scroll = false)
        tap("workspace_go_RECIPE_PREFERENCES")
        waitFor("workspace_page_RECIPE_PREFERENCES")
        compose.onNodeWithTag("workspace_tab_MORE").assertIsSelected()
        waitFor("c11_preferences")
        waitFor("c11_preferences_likes")
        compose.waitUntil(20_000) {
            runCatching { compose.onNodeWithTag("c11_preferences_likes").assertIsEnabled(); true }.getOrDefault(false)
        }
    }
    private fun setField(field: String, value: String) {
        waitFor("c11_preferences_$field")
        compose.onNodeWithTag("c11_preferences_$field").performScrollTo().performTextReplacement(value)
        finishDeviceTextEditing(compose)
    }
    private fun field(field: String): String =
        compose.onNodeWithTag("c11_preferences_$field").fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun shot() {
        val anchor = compose.onNodeWithTag("c11_preferences_likes")
        anchor.performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        val target = instrumentation.targetContext
        val visible = By.pkg(target.packageName).textContains("Kichererbsen")
        assertTrue(device.wait(Until.hasObject(visible), 10_000))
        device.waitForIdle(1_500)
        val directory = requireNotNull(target.getExternalFilesDir("c11-preferences"))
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
                stable && device.currentPackageName == target.packageName && device.hasObject(visible)
            }
            File(directory, "rezeptvorlieben.png").outputStream().use {
                assertTrue(requireNotNull(previous).compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { previous?.recycle() }
    }

    @Test fun moreSettingsPersistAcrossRecreationAndAreSeparateFromHardRestrictions() = runBlocking {
        val context = compose.activity.applicationContext
        assertEquals("de.ernaehrung.demo.c12functional", context.packageName)
        assertTrue(context.resources.getBoolean(R.bool.c09_functional_enabled))
        val dao = FoodDatabase.localSandbox(context).foodDao()
        val before = dao.operationCount()
        val purchases = dao.purchases()
        val eaten = dao.activeConsumptionCount()
        val stock = dao.planningBatches()

        showSettings()
        setField("likes", "Kichererbsen")
        setField("dislikes", "Fenchel")
        setField("cuisine", "Mediterran")
        setField("time", "25")
        tap("c11_preferences_save")
        waitFor("c11_preferences_notice")
        compose.onNodeWithTag("c11_preferences_notice").assertTextEquals("Rezeptwünsche auf diesem Gerät gespeichert.")

        // Navigate away and reopen after a real Activity recreation. This
        // verifies persisted fields, not just remembered Compose state.
        tap("workspace_tab_HOME", scroll = false)
        waitFor("workspace_page_HOME")
        compose.activityRule.scenario.recreate()
        showSettings()
        assertEquals("Kichererbsen", field("likes"))
        assertEquals("Fenchel", field("dislikes"))
        assertEquals("Mediterran", field("cuisine"))
        assertEquals("25", field("time"))
        shot()

        tap("c11_preferences_restrictions")
        waitFor("workspace_page_PERSONAL_RESTRICTIONS")
        device.pressBack()
        waitFor("workspace_page_RECIPE_PREFERENCES")
        compose.waitUntil(20_000) {
            runCatching { field("dislikes") == "Fenchel" }.getOrDefault(false)
        }
        assertEquals("Fenchel", field("dislikes"))
        tap("c11_preferences_reset")
        tap("c11_preferences_reset_confirm", scroll = false)
        waitFor("c11_preferences_notice")
        compose.onNodeWithTag("c11_preferences_notice").assertTextEquals("Rezeptwünsche zurückgesetzt.")
        tap("workspace_tab_HOME", scroll = false)
        showSettings()
        assertEquals("", field("likes"))
        assertEquals("", field("dislikes"))
        assertEquals("", field("cuisine"))
        assertEquals("", field("time"))

        assertEquals(before, dao.operationCount())
        assertEquals(purchases, dao.purchases())
        assertEquals(eaten, dao.activeConsumptionCount())
        assertEquals(stock, dao.planningBatches())
    }
}
