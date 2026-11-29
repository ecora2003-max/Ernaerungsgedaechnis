package de.ernaehrung.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.DayNutrition
import de.ernaehrung.demo.data.local.DayStatus
import de.ernaehrung.demo.data.local.NutritionResult
import de.ernaehrung.demo.ui.Action
import de.ernaehrung.demo.ui.DayUiState
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LocalDataState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WorkspaceHomeSummaryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun firstActionStaysAtTheSamePositionAsIndependentRoomCountsArrive() {
        val date = "2026-11-29"
        val stock = mutableStateOf(LocalDataState())
        val day = mutableStateOf(DayUiState(date))
        compose.setContent {
            DemoTheme {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    WorkspaceHomeSummary(stock.value, day.value)
                    Action("Ernährung", true, "workspace_go_NUTRITION") {}
                }
            }
        }
        fun panel() = compose.onNodeWithTag("workspace_home_summary").fetchSemanticsNode().boundsInRoot
        fun action() = compose.onNodeWithTag("workspace_go_NUTRITION").fetchSemanticsNode().boundsInRoot
        val loadingBounds = panel()
        val firstAction = action()
        compose.onNodeWithTag("workspace_catalog_count").assertTextEquals("Bekannte Produkte: Lädt")
        compose.onAllNodesWithText("Lädt").assertCountEquals(2)
        compose.onNodeWithText("0").assertDoesNotExist()

        compose.runOnIdle { stock.value = LocalDataState(loading = false) }
        compose.onNodeWithTag("workspace_catalog_count").assertTextEquals("Bekannte Produkte: 0")
        compose.onAllNodesWithText("Lädt").assertCountEquals(1)
        assertEquals(loadingBounds, panel())
        assertEquals(firstAction, action())

        compose.runOnIdle {
            day.value = DayUiState(date, DayNutrition(date, DayStatus.OPEN, null, emptyList(), NutritionResult(emptyMap()), "synthetic"))
        }
        compose.onAllNodesWithText("0").assertCountEquals(2)
        assertEquals(loadingBounds, panel())
        assertEquals(firstAction, action())

        compose.runOnIdle {
            stock.value = LocalDataState(loading = false, error = "synthetic")
            day.value = DayUiState(date, error = "synthetic")
        }
        compose.onNodeWithTag("workspace_catalog_count").assertTextEquals("Bekannte Produkte: Unbekannt")
        compose.onAllNodesWithText("Unbekannt").assertCountEquals(2)
        compose.onNodeWithText("0").assertDoesNotExist()
    }
}
