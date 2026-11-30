package de.ernaehrung.demo

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import java.util.UUID

/** Runs the same receipt actions and Room ledger assertions on the host and the disposable device. */
internal fun checkMetricReceipts(
    compose: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    finishEditing: () -> Unit = {}
) = runBlocking {
    val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
    val dao = db.foodDao()
    val store = FoodStore(db)
    val token = UUID.randomUUID().toString()
    val locationName = "Einheitenlager $token"
    val location = store.addLocation("$token-location", locationName, true)
    val approval = "Diesen Testzugang buchen · keine Ausgabe erfassen"
    val release = "Charge für diesen Test ausdrücklich freigeben"

    fun waitText(value: String) = compose.waitUntil(25_000) {
        compose.onAllNodesWithText(value, substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    fun tap(value: String) {
        finishEditing()
        compose.waitUntil(25_000) { compose.onAllNodesWithText(value).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(value).performScrollTo().performClick()
    }
    fun field(unit: String) = compose.onNode(hasText("Zugangsmenge in $unit") and hasSetTextAction())
    data class Case(val base: BaseUnit, val unit: String, val quantity: String, val expected: Long)
    val cases = listOf(Case(BaseUnit.GRAM, "kg", "1,5", 1_500_000L),
                       Case(BaseUnit.MILLILITRE, "l", "0,25", 250_000L))
    compose.onNodeWithTag("workspace_tab_STOCK").performClick()
    compose.waitUntil(25_000) { compose.onAllNodesWithTag("stock_overview_search").fetchSemanticsNodes().isNotEmpty() }
    for (c in cases) {
        val name = "Testzugang ${c.unit} $token"
        val version = store.rememberProduct("$token-${c.unit}", ProductInput(name, unit = c.base))
        val before = dao.operationCount()
        val meals = dao.activeConsumptionCount()
        if (c.base == BaseUnit.GRAM) {
            // The stock workspace only exposes the editor after at least one product and location exist.
            tap("Testzugang bestätigen")
            tap("Lagerort")
            tap("$locationName · $location")
        } else {
            tap("Neuen Vorgang beginnen")
        }
        tap("Produktversion")
        tap("$name · $version")
        field(c.base.label).performScrollTo().performTextReplacement("77")
        tap(release)
        tap(approval)
        tap("Einheit der Zugangsmenge")
        tap(c.unit)
        assertEquals("", field(c.unit).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.onNodeWithText(release).assertIsOff()
        compose.onNodeWithText(approval).assertIsOff()

        field(c.unit).performScrollTo().performTextReplacement("0")
        tap(approval)
        tap("Testzugang buchen")
        waitText("Menge muss größer als 0")
        assertEquals(before, dao.operationCount())
        field(c.unit).performScrollTo().performTextReplacement(c.quantity)
        compose.onNodeWithText(approval).assertIsOff()
        tap("Testzugang buchen")
        waitText("Zugang muss ausdrücklich bestätigt werden.")
        assertTrue(dao.planningBatches().none { it.batch.versionId == version })
        assertEquals(before, dao.operationCount())

        tap(approval)
        tap("Testzugang buchen")
        compose.waitUntil(25_000) { runBlocking { dao.planningBatches().any { it.batch.versionId == version } } }
        val receipt = dao.planningBatches().single { it.batch.versionId == version }
        val key = receipt.batch.originOperationId
        assertEquals(receipt.batch.id, store.receive(key, BatchInput(version, location, c.expected), true))
        val movement = dao.movements(key).single()
        assertEquals(receipt.batch.id, movement.batchId)
        assertEquals(MovementKind.RECEIPT, movement.kind)
        assertEquals(c.expected, movement.delta)
        assertEquals(c.expected, dao.balance(receipt.batch.id))
        assertEquals(ReleaseStatus.UNCHECKED, receipt.batch.release)
        assertEquals(before + 1, dao.operationCount())
        assertEquals(meals, dao.activeConsumptionCount())
    }
}
