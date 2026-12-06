package de.ernaehrung.demo

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import de.ernaehrung.demo.ui.Action
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.design.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class C09DesignControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun taggedActionsAndNavigationKeepTheirSelectionAndCallbacks() {
        var presses = 0
        compose.setContent {
            CompositionLocalProvider(LocalC09Enabled provides true) {
                DemoTheme {
                    C09Scene {
                        var selected by remember { mutableStateOf("start") }
                        Column {
                            Action("Öffnen", tag = "open") { presses++ }
                            C09NavigationBar(listOf(
                                C09NavItem("start", "Start", Icons.Outlined.Home, selected == "start", "start-tab"),
                                C09NavItem("shopping", "Einkauf", Icons.Outlined.ShoppingCart, selected == "shopping", "shopping-tab"),
                            )) { selected = it }
                        }
                    }
                }
            }
        }
        compose.onNodeWithTag("open").performClick()
        compose.onNodeWithTag("start-tab").assertIsSelected()
        compose.onNodeWithTag("shopping-tab").performClick().assertIsSelected()
        compose.onNodeWithTag("start-tab").assertIsNotSelected()
        compose.runOnIdle { assertEquals(1, presses) }
    }

    @Test fun calendarRespectsBoundsAndOnlyConfirmsAnExplicitDraft() {
        val initial = LocalDate.of(2028, 2, 28)
        val leapDay = initial.plusDays(1)
        val confirmed = mutableListOf<LocalDate>()
        compose.setContent {
            C09Theme {
                C09Scene {
                    var open by remember { mutableStateOf(true) }
                    GlassButton(onClick = { open = true }) { androidx.compose.material3.Text("Datum") }
                    if (open) C09DateDialog(initial, { open = false }, { confirmed += it; open = false },
                        maxDate = leapDay, minDate = initial)
                }
            }
        }
        val scene = compose.onNodeWithTag("glass-scene")
        scene.assert(SemanticsMatcher.expectValue(GlassDepthKey, 1))
            .assert(SemanticsMatcher.expectValue(GlassBlurKey, if (Build.VERSION.SDK_INT >= 31) 14 else 0))
        compose.onNodeWithTag("glass-date-2028-02-27").assertIsNotEnabled()
        compose.onNodeWithTag("glass-date-$leapDay").performClick().assertIsSelected()
        compose.onNodeWithTag("c09-calendar-dismiss").performClick()
        scene.assert(SemanticsMatcher.expectValue(GlassDepthKey, 0))
            .assert(SemanticsMatcher.expectValue(GlassBlurKey, 0))
        compose.runOnIdle { assertEquals(emptyList<LocalDate>(), confirmed) }
        compose.onNodeWithText("Datum").performClick()
        compose.onNodeWithTag("glass-date-$initial").assertIsSelected()
        compose.onNodeWithTag("glass-date-$leapDay").performClick()
        compose.onNodeWithTag("c09-calendar-confirm").performClick()
        compose.runOnIdle { assertEquals(listOf(leapDay), confirmed) }
    }
}
