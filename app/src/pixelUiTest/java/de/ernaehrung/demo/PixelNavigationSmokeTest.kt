package de.ernaehrung.demo

import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.UserManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.ernaehrung.demo.data.local.FoodDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class PixelNavigationSmokeTest {
    // No Activity starts before the package, permission and lock checks.
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun catalogSearchAndDailyTabsStayLocal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val subject = "de.ernaehrung.demo.localrunner.ui"
        assertEquals(subject, target.packageName)
        assertEquals("$subject.test", instrumentation.context.packageName)
        assertEquals("Google", Build.MANUFACTURER)
        assertEquals("Pixel 9 Pro XL", Build.MODEL)
        assertEquals(37, Build.VERSION.SDK_INT)
        val user = requireNotNull(target.getSystemService(UserManager::class.java))
        assertTrue("Owner profile must be active and unlocked", user.isSystemUser && user.isUserUnlocked)
        for (context in listOf(target, instrumentation.context)) {
            val info = requireNotNull(context.packageManager.getPackageArchiveInfo(
                context.applicationInfo.sourceDir, PackageManager.GET_PERMISSIONS
            ))
            assertEquals(context.packageName, info.packageName)
            assertFalse("UI profile declares platform permissions",
                info.requestedPermissions.orEmpty().any { it.startsWith("android.permission.") })
        }
        val power = requireNotNull(target.getSystemService(PowerManager::class.java))
        val keyguard = requireNotNull(target.getSystemService(KeyguardManager::class.java))
        fun requireUnlocked() {
            assertTrue("Unlock the phone manually before the UI test", power.isInteractive && !keyguard.isKeyguardLocked)
        }
        requireUnlocked()
        val dao = FoodDatabase.localSandbox(target).foodDao()
        fun operationCount() = runBlocking { dao.operationCount() }
        val before = operationCount()
        assertEquals("The dedicated test profile must have an unused business ledger", 0L, before.toLong())

        val launcher = requireNotNull(target.packageManager.getLaunchIntentForPackage(subject))
        assertEquals(Intent.ACTION_MAIN, launcher.action)
        assertTrue(launcher.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(MainActivity::class.java.name, launcher.component?.className)
        // Isolate this launch from any existing task; only this task is closed below.
        launcher.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        val activity = instrumentation.startActivitySync(launcher) as MainActivity
        try {
            compose.waitUntil(15_000) { compose.runOnUiThread { activity.hasWindowFocus() } }
            fun requireOurWindow() {
                requireUnlocked()
                assertTrue("Test Activity lost foreground focus", compose.runOnUiThread { activity.hasWindowFocus() })
            }
            fun present(tag: String) {
                compose.waitUntil(15_000) {
                    compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
                }
            }
            fun click(tag: String, scroll: Boolean = false) {
                present(tag)
                requireOurWindow()
                val node = compose.onNodeWithTag(tag)
                if (scroll) node.performScrollTo()
                node.assertIsDisplayed().assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
            }
            fun page(name: String, tab: String = name) {
                present("workspace_page_$name")
                compose.onNodeWithTag("workspace_page_$name").assertIsDisplayed()
                compose.onNodeWithTag("workspace_tab_$tab").assertIsSelected()
            }
            fun show(tag: String) {
                present(tag)
                requireOurWindow()
                compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            }

            page("HOME")
            show("workspace_catalog_count")
            click("workspace_tab_STOCK")
            page("STOCK")
            show("stock_overview_count")
            click("workspace_tab_SCAN")
            page("SCAN")
            show("recognition_mode_Barcode & Produkt")
            click("workspace_tab_PLAN")
            page("PLAN")
            show("planning_applied_scope")
            click("workspace_tab_MORE")
            page("MORE")
            click("workspace_go_CATALOG", scroll = true)
            page("CATALOG", "STOCK")

            // Synthetic form input through the app's semantics, without sending keys to the system.
            val query = AnnotatedString("EGPIXELUI4711")
            show("catalog_search")
            compose.onNodeWithTag("catalog_search").performSemanticsAction(SemanticsActions.SetText) { set ->
                assertTrue(set(query))
            }.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, query))
            requireOurWindow()
            compose.onNodeWithText("Keine passenden Produkte im lokalen Katalog.").performScrollTo().assertIsDisplayed()
            click("workspace_back")
            page("MORE")
            click("workspace_tab_HOME")
            page("HOME")
            requireOurWindow()
            assertEquals("Viewing pages and searching the catalog must not book anything", before, operationCount())
        } finally {
            instrumentation.runOnMainSync { activity.finishAndRemoveTask() }
        }
    }
}
