package de.ernaehrung.demo

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import de.ernaehrung.demo.data.local.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import java.util.UUID

internal fun checkPackReceipt(
    compose: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    tap: (String) -> Unit,
    field: (String, String) -> Unit
) = runBlocking {
    val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
    val dao = db.foodDao()
    val store = FoodStore(db)
    val token = UUID.randomUUID().toString()
    val name = "Packware $token"
    val first = store.rememberProduct("$token-first", ProductInput(name, packageAmount = 250_000))
    val identity = requireNotNull(dao.version(first)).productId
    val locationName = "Packlager $token"
    val location = store.addLocation("$token-location", locationName, true)
    val before = dao.operationCount()
    val meals = dao.activeConsumptionCount()
    val approve = "Diesen Testzugang buchen · keine Ausgabe erfassen"
    val review = "Packungsinhalt dieser Produktversion geprüft · 250 g je Packung"

    fun waitFor(text: String) = compose.waitUntil(25_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    fun chooseVersion(id: String) {
        tap("Produktversion")
        waitFor("$name · $id")
        tap("$name · $id")
    }
    fun choosePacks() {
        tap("Einheit der Zugangsmenge")
        // The normal receipt form must actually offer this unit.
        compose.onNodeWithText("Packung").assertExists()
        tap("Packung")
        field("Zugangsmenge in Packungen", "2")
    }

    compose.onNodeWithTag("workspace_tab_STOCK").performClick()
    waitFor("Testzugang bestätigen")
    tap("Testzugang bestätigen")
    chooseVersion(first)
    tap("Lagerort")
    tap("$locationName · $location")
    choosePacks()
    tap(approve)
    tap("Testzugang buchen")
    waitFor("Packungsinhalt dieser Produktversion ausdrücklich bestätigen.")
    assertEquals(before, dao.operationCount())
    assertTrue(dao.planningBatches().none { it.batch.versionId == first })
    tap(review)
    compose.onNodeWithText(approve).assertIsOff()
    tap(approve)
    tap("Testzugang buchen")
    compose.waitUntil(25_000) { runBlocking { dao.planningBatches().any { it.batch.versionId == first } } }
    val receipt = dao.planningBatches().single { it.batch.versionId == first }
    val key = receipt.batch.originOperationId
    assertEquals(receipt.batch.id, store.receive(key, BatchInput(first, location, 500_000), true))
    assertEquals(500_000L, dao.balance(receipt.batch.id))
    assertEquals(500_000L, dao.movements(key).single().delta)
    assertEquals(before + 1, dao.operationCount())

    tap("Neuen Vorgang beginnen")
    compose.onNodeWithText(review).assertIsOff()
    tap(review)
    tap(approve)
    val second = store.rememberProduct("$token-no-size", ProductInput(name, packageAmount = null),
                                      identity, "Synthetische Fassung ohne Packungsinhalt", first)
    // The obsolete selection loses its basis as soon as it disappears from the actual catalogue picker.
    waitFor("Produktversion für die Packungsmenge erneut wählen.")
    compose.onNodeWithText(approve).assertIsOff()
    chooseVersion(second)
    choosePacks()
    waitFor("Für diese Produktversion ist kein Packungsinhalt hinterlegt.")
    compose.onNodeWithText(review).assertDoesNotExist()
    tap(approve)
    tap("Testzugang buchen")
    waitFor("Nicht gespeichert. Für diese Produktversion ist kein Packungsinhalt hinterlegt.")
    assertEquals(before + 2, dao.operationCount()) // one receipt and the version correction
    assertTrue(dao.planningBatches().none { it.batch.versionId == second })
    assertEquals(500_000L, dao.balance(receipt.batch.id))
    assertEquals(meals, dao.activeConsumptionCount())
}
