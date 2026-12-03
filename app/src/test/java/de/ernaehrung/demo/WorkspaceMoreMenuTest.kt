package de.ernaehrung.demo

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.ui.DemoTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkspaceMoreMenuTest {
    @get:Rule(order = 0) val database: TestRule = IsolatedWorkspaceDatabase()
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    @Test fun groupedMenuKeepsAllRoutesAndOpensVisibleAndScrolledEntries() {
        rule.onNodeWithTag("workspace_tab_MORE").performClick()
        val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        listOf("Körper & Training", "Ernährung & Rezepte", "Einkauf & Vorräte", "Daten & Verwaltung", "Demo")
            .forEach { rule.onNodeWithText(it).assert(heading) }
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        listOf("TRAINING", "BODY", "BODY_RAW", "FITNESS", "HEALTH_EXTRA", "KITCHEN", "NUTRITION",
            "NUTRITION_GOALS", "PERSONAL_RESTRICTIONS", "CATALOG", "SHOPPING", "OFFERS", "PURCHASES",
            "STORAGE_CAPACITY", "HISTORY", "QUALITY", "BACKUP").forEach { route ->
            rule.onNodeWithTag("workspace_go_$route").assertHasClickAction().assert(button)
        }
        rule.onNodeWithTag("workspace_demo").assertHasClickAction()

        rule.onNodeWithTag("workspace_go_BODY").assertIsDisplayed()
        rule.onNodeWithTag("workspace_go_TRAINING").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            .performTouchInput { click() }
        rule.onNodeWithTag("workspace_page_TRAINING").assertExists()
        rule.onNodeWithTag("workspace_back").performClick()
        rule.onNodeWithTag("workspace_go_CATALOG").performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithTag("workspace_page_CATALOG").assertExists()
        rule.onNodeWithTag("workspace_back").performClick()
        rule.onNodeWithTag("workspace_page_MORE").assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h800dp-mdpi")
    fun longLabelWrapsAndTheWholeRowStaysTappableAtDoubleFontScale() {
        rule.runOnUiThread {
            rule.activity.setContent {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                    DemoTheme { LocalWorkspaceApp() }
                }
            }
        }
        rule.onNodeWithTag("workspace_tab_MORE").performClick()
        val row = rule.onNodeWithTag("workspace_go_NUTRITION_GOALS").performScrollTo()
        row.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText("Persönliche Ernährungsziele", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get -> assertTrue(get(layouts)) }
        val label = layouts.single()
        assertTrue("Long labels must wrap", label.lineCount > 1)
        assertFalse("The wrapped label must fit in the row", label.hasVisualOverflow)
        row.performTouchInput { click() }
        rule.onNodeWithTag("workspace_page_NUTRITION_GOALS").assertExists()
    }
}
