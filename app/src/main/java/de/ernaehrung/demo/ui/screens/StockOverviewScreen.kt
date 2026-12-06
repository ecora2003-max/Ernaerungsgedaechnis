package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.stock.C09StockOverview
import de.ernaehrung.demo.ui.c09.stock.stockAmount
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
    var query by rememberSaveable { mutableStateOf("") }
    var location by rememberSaveable { mutableStateOf("") }
    var positiveOnly by rememberSaveable { mutableStateOf(false) }
    var usableOnly by rememberSaveable { mutableStateOf(false) }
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
    if (LocalC09Enabled.current) {
        C09StockOverview(entries, state.locations, date, onOpenBatchReview, onOpenStockHistory, onFindRecipe)
        return
    }
    val groups = remember(entries,query,location,positiveOnly,usableOnly) {
        StockOverviewPreviews.select(entries,query,location.takeIf(String::isNotEmpty),positiveOnly,usableOnly)
    }
    Section("Artikelbestände und Chargen","Genaue gespeicherte Fassungen · Prüfstand $date")
    OutlinedTextField(query,{ query = it },Modifier.fillMaxWidth().testTag("stock_overview_search"),
        label = { Text("Lager nach Artikel, Barcode, Charge oder Ort durchsuchen") },singleLine = true)
    IdPicker("Lagerort der Übersicht",listOf("" to "Alle Lagerorte") + state.locations.map {
        it.id to "${it.name}${if (it.confirmed) "" else " · geplant oder unbestätigt"}"
    },location) { location = it }
    Check("Nur verbleibende Mengen",positiveOnly) { positiveOnly = it }
    Check("Nur heute nach Bestandsregeln angerechnete Chargen",usableOnly) { usableOnly = it }
    Text("${groups.size} Artikelversionen · ${groups.sumOf { it.entries.size }} angezeigte Chargen",Modifier.testTag("stock_overview_count"))
    Text("Summen gelten nur für die angezeigten Chargen. Artikelversionen und Einheiten werden getrennt gehalten. Angerechneter Bestand ist keine neue Lebensmittel-, Allergen- oder Lagerfreigabe und keine Reservierung.")
    if (groups.isEmpty()) Text("Keine Charge entspricht dieser Suche und Auswahl. Filter prüfen; daraus folgt keine vollständige Erfassung aller Vorräte.")
    groups.forEach { group -> Panel(Modifier.testTag("stock_overview_group_${group.versionId}")) {
        Section(group.name,"Artikelversion ${group.revision ?: "unbekannt"} · ${group.unit.label}")
        Text("Physische Summe der angezeigten Chargen: ${group.physicalAmount?.let(::stockAmount) ?: "ungeklärt"} ${group.unit.label}",
            Modifier.testTag("stock_overview_physical_${group.versionId}"))
        val known = group.usableKnownAmount?.let { "${stockAmount(it)} ${group.unit.label}" } ?: "unbekannt"
        Text(if (group.unknownUsableCount == 0) "Heute nach Bestandsregeln angerechnet: $known" else
            "Heute angerechnete bekannte Teilsumme: $known; ${group.unknownUsableCount} Chargen ungeklärt",
            Modifier.testTag("stock_overview_usable_${group.versionId}"))
        group.entries.forEach { entry ->
            val row = entry.row
            Panel(Modifier.testTag("stock_batch_${row.batch.id}")) {
                Section("Charge ${row.batch.id.take(8)}",row.locationName)
                KV("Physisch vorhanden","${Amounts.format(row.stockAmount)} ${row.unit.label}")
                KV("Verwendungsstatus",when (row.batch.release) {
                    ReleaseStatus.UNCHECKED -> "Ungeklärt · keine automatische Freigabe"
                    ReleaseStatus.BLOCKED -> "Gesperrt"
                    ReleaseStatus.RELEASED -> "Vom Nutzer für diesen Test freigegeben"
                })
                entry.reason?.let { Text("Nicht angerechnet: $it") }
                KV("MHD",row.batch.bestBefore ?: "Unbekannt"); KV("Verbrauchsdatum",row.batch.useBy ?: "Unbekannt")
                Text("Charge: ${row.batch.id}",style = MaterialTheme.typography.labelSmall)
                onOpenBatchReview?.let { open -> Action("Chargenangaben prüfen",true,"stock_review_${row.batch.id}") { open(row.batch.id) } }
                onOpenStockHistory?.let { open -> Action("Buchungen dieser Charge",true,"stock_history_${row.batch.id}") { open(row.batch.id) } }
                if (row.originReversed) Badge("Herkunft storniert · nur Historie",Amber)
            }
        }
    } }
}
