package de.ernaehrung.demo.ui.screens

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.stock.C09StockOverview
import java.time.Instant

@Composable
internal fun StockOverviewScreen(state: LocalDataState,onOpenBatchReview: ((String) -> Unit)?,
    onOpenStockHistory: ((String) -> Unit)? = null, onFindRecipe: ((String) -> Unit)? = null) {
    StockOverviewContent(state, onOpenBatchReview, onOpenStockHistory, Instant::now, onFindRecipe)
}

// The same screen with a controlled wall clock for boundary regression tests.
@Composable
internal fun StockOverviewContent(state: LocalDataState, onOpenBatchReview: ((String) -> Unit)?,
    onOpenStockHistory: ((String) -> Unit)?, now: () -> Instant, onFindRecipe: ((String) -> Unit)? = null) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val clock by rememberUpdatedState(now)
    // This is a read-only foreground projection. The next Berlin midnight is exact
    // even on DST days; a bounded wake-up also observes a manually changed clock.
    val date by produceState(AppCalendar.today(now()).toString(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val current = clock()
                val day = AppCalendar.today(current)
                value = day.toString()
                val untilTomorrow = AppCalendar.startOfDayMillis(day.plusDays(1)) - current.toEpochMilli()
                delay(untilTomorrow.coerceIn(1L, 60_000L))
            }
        }
    }
    val entries = remember(state.versions,state.batches,state.locations,date) {
        StockOverviewPreviews.build(state.versions,state.batches,state.locations,date)
    }
    C09StockOverview(entries, state.locations, date, onOpenBatchReview, onOpenStockHistory, onFindRecipe)
}
