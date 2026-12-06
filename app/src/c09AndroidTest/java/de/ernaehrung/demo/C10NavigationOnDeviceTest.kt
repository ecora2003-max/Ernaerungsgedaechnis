package de.ernaehrung.demo

import android.graphics.Bitmap
import android.os.SystemClock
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real isolated Activity. Five primary tabs, explicit root navigation and contextual Back. */
@RunWith(AndroidJUnit4::class)
class C10NavigationOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private fun waitFor(tag: String) {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
    }
    private fun tab(name: String) {
        val tag = "workspace_tab_$name"
        waitFor(tag)
        compose.onNodeWithTag(tag).performClick()
        compose.onNodeWithTag(tag).assertIsSelected()
    }
    private fun page(name: String, tab: String = name) {
        waitFor("workspace_page_$name")
        compose.onNodeWithTag("workspace_page_$name").assertIsDisplayed()
        compose.onNodeWithTag("workspace_tab_$tab").assertIsSelected()
        listOf("HOME", "STOCK", "PLAN", "SHOPPING", "MORE").filter { it != tab }.forEach {
            compose.onNodeWithTag("workspace_tab_$it").assertIsNotSelected()
        }
    }

    /** Verify native window and stable full display pixels; no fabricated scenes. */
    private fun shot(name: String, anchor: String, nativeText: String, scroll: Boolean = false) {
        waitFor(anchor)
        val node = compose.onNodeWithTag(anchor)
        if (scroll) node.performScrollTo()
        node.assertIsDisplayed()
        compose.waitForIdle()
        val target = instrumentation.targetContext
        val marker = By.pkg(target.packageName).textContains(nativeText)
        assertTrue("Expected actual visible $name: $nativeText", device.wait(Until.hasObject(marker), 10_000))
        device.waitForIdle(1_500)
        val directory = requireNotNull(target.getExternalFilesDir("c10-navigation"))
        var previous: Bitmap? = null
        try {
            compose.waitUntil(12_000) {
                SystemClock.sleep(200)
                val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                val bitmap = if (image.config == Bitmap.Config.HARDWARE) {
                    requireNotNull(image.copy(Bitmap.Config.ARGB_8888, false)).also { image.recycle() }
                } else image
                val stable = previous?.sameAs(bitmap) == true
                previous?.recycle()
                previous = bitmap
                stable && device.currentPackageName == target.packageName && device.hasObject(marker)
            }
            File(directory, "$name.png").outputStream().use {
                assertTrue(requireNotNull(previous).compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            previous?.recycle()
        }
    }

    @Test fun fiveRootsAndStockScannerReturnToOriginWithoutBooking() = runBlocking {
        prepareUnlockedTestDevice()
        val context = compose.activity.applicationContext
        assertEquals("de.ernaehrung.demo.c12functional", context.packageName)
        assertTrue(context.resources.getBoolean(R.bool.c09_functional_enabled))
        val dao = FoodDatabase.localSandbox(context).foodDao()
        val beforePurchases = dao.purchases().size
        val beforeMeals = dao.activeConsumptionCount()
        val beforeStock = dao.planningBatches()

        page("HOME")
        shot("nav-home", "c09_home_find_meal", "Mahlzeit finden", scroll = true)
        tab("STOCK")
        page("STOCK")
        shot("nav-stock", "c09_stock_scan", "Scannen", scroll = true)
        compose.onNodeWithTag("c09_stock_scan").performClick()
        page("SCAN", "STOCK")
        shot("nav-stock-scan", "workspace_page_SCAN", "Barcode")

        tab("PLAN")
        page("PLAN")
        shot("nav-plan", "workspace_page_PLAN", "Mahlzeit einplanen")
        tab("STOCK")
        // The exact C09 draft deliberately returns a tapped tab to its root.
        page("STOCK")
        compose.onNodeWithTag("workspace_page_SCAN").assertDoesNotExist()
        compose.onNodeWithTag("c09_stock_scan").performScrollTo().performClick()
        page("SCAN", "STOCK")
        device.pressBack()
        page("STOCK")
        compose.onNodeWithTag("c09_stock_scan").assertExists()

        tab("SHOPPING")
        page("SHOPPING")
        shot("nav-shopping", "c09_shopping_overview", "Einkauf", scroll = true)
        tab("MORE")
        page("MORE")
        shot("nav-more", "workspace_go_FITNESS", "Fitness", scroll = true)
        tab("HOME")
        page("HOME")

        assertEquals(beforePurchases, dao.purchases().size)
        assertEquals(beforeMeals, dao.activeConsumptionCount())
        assertEquals(beforeStock, dao.planningBatches())
    }
}
