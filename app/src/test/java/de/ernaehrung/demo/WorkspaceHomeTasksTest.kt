package de.ernaehrung.demo

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.PlanningUiState
import de.ernaehrung.demo.ui.RecognitionUiState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
class WorkspaceHomeTasksTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun awaitText(tag: String, text: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasTestTag(tag) and hasText(text)).fetchSemanticsNodes().size == 1
        }
    }

    private fun tapText(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    private fun openDetails() {
        if (compose.onAllNodesWithTag("workspace_home_plan_count").fetchSemanticsNodes().isEmpty()) {
            tapText("Planung und offene Bons")
        }
    }

    @Test fun unavailableReportsStayUnknownAndPartialPlanningDoesNotClaimNoDemand() {
        val planning = mutableStateOf(PlanningUiState())
        val scans = mutableStateOf(RecognitionUiState())
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                DemoTheme {
                    Column { WorkspaceHomeTaskDetails(planning.value, scans.value, {}, {}) }
                }
            }
        }
        val planCount = compose.onNodeWithTag("workspace_home_plan_count")
        val needCount = compose.onNodeWithTag("workspace_home_need_count")
        val scanCount = compose.onNodeWithTag("workspace_home_scan_count")
        planCount.assertTextEquals("Lädt")
        needCount.assertTextEquals("Lädt")
        scanCount.assertTextEquals("Lädt")
        val empty = PlanningReport("2026-11-01", "2026-11-01", "2026-11-07",
            emptyList(), emptyList(), emptyList(), emptyList(), false)
        compose.runOnIdle {
            planning.value = PlanningUiState(empty)
            scans.value = RecognitionUiState(RecognitionData(emptyList(), emptyList(), "test"))
        }
        compose.onNodeWithTag("workspace_home_plan_period").assertTextEquals("Planzeitraum 2026-11-01 bis 2026-11-07")
        planCount.assertTextEquals("0")
        needCount.assertTextEquals("0")
        scanCount.assertTextEquals("0")
        compose.onNodeWithTag("workspace_home_open_receipts").assertDoesNotExist()

        compose.runOnIdle {
            planning.value = PlanningUiState(empty.copy(hasUnknownRequirements = true))
            scans.value = RecognitionUiState(error = "Lesefehler")
        }
        // An unresolved preparation can exist without a product line.
        needCount.assertTextEquals("0")
        compose.onNodeWithText("Weitere Fehlmengen sind ungeklärt.").assertExists()
        scanCount.assertTextEquals("Unbekannt")
        compose.runOnIdle { planning.value = PlanningUiState(error = "Lesefehler") }
        planCount.assertTextEquals("Unbekannt")
        needCount.assertTextEquals("Unbekannt")
        compose.onNodeWithTag("workspace_home_plan_period").assertDoesNotExist()
    }

    @Test fun homeReportsTheAppliedPlanAndSelectsOnlyAnUnresolvedReceiptWithoutBooking() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val dao = db.foodDao()
        val today = AppCalendar.today().toString()
        val version = store.rememberProduct("home-product", ProductInput("Testware für die Startseite"))
        store.consume("home-meal", ConsumptionInput(version, today, "Tatsächlicher Verzehr", 25_000), true)
        store.savePlan("home-plan", PlanInput("Synthetischer Plan", today, today, listOf(
            PlanEntryInput("need", today, PlanKind.DIRECT_CONSUMPTION, version, amount = 100_000, unit = BaseUnit.GRAM)
        ), "Ausdrücklich geplant"))
        val original = "OFFENER TESTMARKT\n01.01.2026\nTOFU 2,00\nSUMME 2,00"
        val scan = store.saveReceiptScan("offen-01", original, "MANUAL_TEXT")
        val discarded = store.saveReceiptScan("verworfen-01", "ANDERER MARKT\n01.01.2026\nBROT 1,00\nSUMME 1,00", "MANUAL_TEXT")
        store.discardReceiptScan("discard-scan", discarded, "Kein Kauf", true)
        val before = dao.operationCount()

        compose.onNodeWithTag("workspace_home_plan_count").assertDoesNotExist()
        openDetails()
        awaitText("workspace_home_plan_count", "1")
        awaitText("workspace_home_need_count", "1")
        awaitText("workspace_home_scan_count", "1")
        compose.onNodeWithTag("workspace_home_plan_period").assertTextContains(today, substring = true)
        compose.onNodeWithTag("workspace_home_open_planning").performScrollTo().performClick()
        compose.onNodeWithTag("workspace_page_PLAN").assertExists()
        compose.onNodeWithTag("workspace_back").performClick()
        openDetails()
        awaitText("workspace_home_scan_count", "1")
        compose.onNodeWithTag("workspace_home_open_receipts").performScrollTo().performClick()
        compose.onNodeWithTag("workspace_page_SCAN").assertExists()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("Unveränderten Ausgangstext ansehen").fetchSemanticsNodes().size == 1
        }
        tapText("Unveränderten Ausgangstext ansehen")
        compose.onNodeWithText(original).performScrollTo().assertExists()
        assertNull(dao.scanResolution(scan))
        compose.onNodeWithTag("workspace_back").performClick()
        compose.onNodeWithTag("workspace_page_HOME").assertExists()
        assertEquals(before, dao.operationCount())
        assertEquals(1, dao.activeConsumptionCount())
        assertTrue(dao.purchases().isEmpty())
        assertTrue(dao.stockMovementSnapshotRows().isEmpty())

        store.saveReceiptScan("offen-02", "ZWEITER TESTMARKT\n01.01.2026\nREIS 3,00\nSUMME 3,00", "MANUAL_TEXT")
        val afterSecond = dao.operationCount()
        openDetails()
        awaitText("workspace_home_scan_count", "2")
        compose.onNodeWithTag("workspace_home_open_receipts").performScrollTo().performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText("Bonentwurf prüfen offen-02").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Bonvorschläge prüfen").assertDoesNotExist()
        compose.onNodeWithText("Bonentwurf prüfen offen-01").assertExists()
        assertEquals(afterSecond, dao.operationCount())
    }
}
