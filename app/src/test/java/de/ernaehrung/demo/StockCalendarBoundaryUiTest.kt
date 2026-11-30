package de.ernaehrung.demo

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LocalDataState
import de.ernaehrung.demo.ui.screens.StockOverviewContent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StockCalendarBoundaryUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val before = Instant.parse("2026-11-01T22:59:59.800Z")
    private val after = Instant.parse("2026-11-01T23:00:00.100Z")

    private suspend fun exercise(throughBackground: Boolean) {
        // A paused/resumed screen must refresh immediately. In that variant the
        // old foreground wake-up would still be at least a minute away.
        val clock = AtomicReference(if (throughBackground) Instant.parse("2026-11-01T22:55:00Z") else before)
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<android.content.Context>(), FoodDatabase::class.java).build()
        try {
            val store = FoodStore(db) { clock.get().toEpochMilli() }
            val version = store.rememberProduct("expiry-version", ProductInput("Synthetischer Vorrat"))
            val location = store.addLocation("expiry-location", "Geprüfter Testort", true)
            val batch = store.receive("expiry-batch", BatchInput(version, location, 100_000L,
                acquiredOn = "2026-11-01", useBy = "2026-11-01", release = ReleaseStatus.RELEASED), true)
            val state = LocalDataState(loading = false, versions = store.versions().first(),
                batches = store.batches().first(), locations = store.locations().first())
            val operations = db.foodDao().operationCount()
            val usable = "stock_overview_usable_$version"
            val physical = "stock_overview_physical_$version"
            val scenario = compose.activityRule.scenario
            // Keep the actual screen's Room projection immutable; no DB update causes recomposition.
            scenario.onActivity { activity ->
                activity.setContent {
                    DemoTheme {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            StockOverviewContent(state, null, null, clock::get)
                        }
                    }
                }
            }
            compose.onNodeWithTag(usable).assertTextEquals("Heute nach Bestandsregeln angerechnet: 100 g")
            compose.onNodeWithTag(physical).assertTextContains("100 g", substring = true)
            if (throughBackground) scenario.moveToState(Lifecycle.State.CREATED)
            clock.set(after)
            if (throughBackground) scenario.moveToState(Lifecycle.State.RESUMED)
            // No navigation, tap, search input or Room mutation after crossing midnight.
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasTestTag(usable) and hasText("Heute nach Bestandsregeln angerechnet: 0 g")).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithTag(physical).assertTextContains("100 g", substring = true)
            compose.onNodeWithText("Nicht angerechnet: " + StockExclusionReason.USE_BY_EXPIRED.label).assertExists()
            assertEquals(operations, db.foodDao().operationCount())
            assertEquals(100_000L, db.foodDao().balance(batch))
        } finally { db.close() }
    }

    @Test fun visibleStockRevalidatesAtBerlinMidnightWithoutUserInteractionOrWrites() = runBlocking {
        exercise(throughBackground = false)
    }

    @Test fun returningFromBackgroundRevalidatesAtTheCurrentBerlinDayWithoutWrites() = runBlocking {
        exercise(throughBackground = true)
    }
}
