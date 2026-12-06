package de.ernaehrung.demo.ui.c09.stock

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.design.*
import de.ernaehrung.demo.ui.screens.Check
import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

@Composable
internal fun C09StockOverview(entries: List<StockOverviewEntry>, locations: List<StorageLocationEntity>, date: String,
    onOpenBatchReview: ((String) -> Unit)?, onOpenStockHistory: ((String) -> Unit)?, onFindRecipe: ((String) -> Unit)?) {
    var locationId by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var positiveOnly by rememberSaveable { mutableStateOf(true) }
    var usableOnly by rememberSaveable { mutableStateOf(false) }
    var deadlinesOnly by rememberSaveable { mutableStateOf(false) }
    val today = remember(date) { LocalDate.parse(date) }
    val selectedLocation = locations.find { it.id == locationId }
    val positiveByLocation = remember(entries) {
        entries.filter { it.row.stockAmount > 0 }.groupingBy { it.row.batch.locationId }.eachCount()
    }
    val displayed = remember(entries, query, selectedLocation, positiveOnly, usableOnly, deadlinesOnly, today) {
        val filtered = if (deadlinesOnly) entries.filter { entry ->
            entry.row.stockAmount > 0 && entry.deadline?.let(LocalDate::parse)?.let { it <= today.plusDays(3) } == true
        } else entries
        StockOverviewPreviews.select(filtered, query, selectedLocation?.id, positiveOnly, usableOnly)
    }
    Section("Lagerorte", "Chargen mit Restbestand je Ort")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LocationTile(null, positiveByLocation.values.sum(), selectedLocation == null) { locationId = "" }
        locations.forEach { location -> key(location.id) {
            LocationTile(location, positiveByLocation[location.id] ?: 0, location.id == selectedLocation?.id) {
                locationId = if (location.id == selectedLocation?.id) "" else location.id
            }
        } }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(selectedLocation?.name ?: "Alle Chargen", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        GlassTextButton(onClick = { showSearch = !showSearch }, modifier = Modifier.testTag("c09_stock_filters")) {
            Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
            Text(if (showSearch) "Filter schließen" else "Suche & Filter")
        }
    }
    if (showSearch) {
        Field("Lager nach Artikel, Barcode, Charge oder Ort durchsuchen", query, { query = it },
            modifier = Modifier.testTag("stock_overview_search"))
        Check("Nur verbleibende Mengen", positiveOnly) { positiveOnly = it }
        Check("Nur heute nach Bestandsregeln angerechnete Chargen", usableOnly) { usableOnly = it }
    }
    GlassFilterChip(selected = deadlinesOnly, onClick = { deadlinesOnly = !deadlinesOnly },
        modifier = Modifier.testTag("c09_stock_deadlines"), label = { Text("Fristen bis ${today.plusDays(3).format(germanDate)}") })
    val total = displayed.sumOf { it.entries.size }
    Text("${displayed.size} Artikelversionen · $total angezeigte Chargen", Modifier.testTag("stock_overview_count"),
        style = MaterialTheme.typography.bodyMedium)
    if (displayed.isEmpty()) Text(if (entries.isEmpty()) "Noch keine Charge erfasst." else "Keine Charge für diese Auswahl.")
    if (query.isNotBlank() || selectedLocation != null || deadlinesOnly || usableOnly || !positiveOnly) {
        GlassTextButton(onClick = { query = ""; locationId = ""; deadlinesOnly = false; usableOnly = false; positiveOnly = true }) {
            Text("Filter zurücksetzen")
        }
    }
    displayed.forEach { group -> key(group.versionId, group.unit) {
        Panel(Modifier.testTag("stock_overview_group_${group.versionId}")) {
            Section(group.name, "Artikelversion ${group.revision ?: "unbekannt"} · ${group.entries.size} ${if (group.entries.size == 1) "Charge" else "Chargen"}")
            val unit = group.unit.label
            Text("Physisch vorhanden · ${group.physicalAmount?.let { "${stockAmount(it)} $unit" } ?: "ungeklärt"}",
                Modifier.testTag("stock_overview_physical_${group.versionId}"), style = MaterialTheme.typography.titleMedium)
            val usable = group.usableKnownAmount?.let { "${stockAmount(it)} $unit" } ?: "ungeklärt"
            val usableText = if (group.unknownUsableCount == 0) "Heute angerechnet · $usable" else
                "Bekannte angerechnete Menge · $usable · ungeklärte Chargen ${group.unknownUsableCount}"
            Text(usableText, Modifier.testTag("stock_overview_usable_${group.versionId}"), style = MaterialTheme.typography.bodyMedium)
            group.entries.forEach { entry -> key(entry.row.batch.id) {
                HorizontalDivider()
                StockLot(entry, today, onOpenBatchReview, onOpenStockHistory)
            } }
            if (group.revision != null && onFindRecipe != null) {
                Action("Rezept mit diesem Produkt finden", true, "c09_stock_recipe_${group.versionId}") { onFindRecipe(group.versionId) }
            }
        }
    } }
}

@Composable
private fun LocationTile(location: StorageLocationEntity?, count: Int, selected: Boolean, onChoose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val name = location?.name ?: "Alle Lagerorte"
    val icon = when {
        location == null -> Icons.Outlined.Inventory2
        name.contains("tiefkühl", true) || name.contains("gefrier", true) -> Icons.Outlined.AcUnit
        name.contains("kühl", true) -> Icons.Outlined.Kitchen
        else -> Icons.Outlined.Inventory2
    }
    GlassChoice(selected, onChoose, modifier = Modifier.width(122.dp).testTag("c09_stock_location_${location?.id ?: "all"}"),
        role = Role.Tab, contentPadding = PaddingValues(12.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(icon, null, Modifier.size(23.dp), tint = colors.primary)
            Text(name, style = MaterialTheme.typography.labelLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text(count.toString(), style = MaterialTheme.typography.headlineMedium)
            Text(if (count == 1) "Charge" else "Chargen", style = MaterialTheme.typography.labelMedium)
            if (location?.confirmed == false) Text("Unbestätigt", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun StockLot(entry: StockOverviewEntry, today: LocalDate, onReview: ((String) -> Unit)?, onHistory: ((String) -> Unit)?) {
    val row = entry.row
    val batch = row.batch
    var open by rememberSaveable(batch.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("stock_batch_${batch.id}"), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(row.locationName, style = MaterialTheme.typography.titleMedium)
                Text("Charge ${batch.id.take(8)} · ${Amounts.format(row.stockAmount)} ${row.unit.label}", style = MaterialTheme.typography.bodyMedium)
            }
            GlassTextButton(onClick = { open = !open }, modifier = Modifier.testTag("c09_stock_lot_${batch.id}")) {
                Text(if (open) "Schließen" else "Details")
            }
        }
        if (row.stockAmount > 0L) {
            batch.useBy?.let { DeadlineLabel("Verbrauchsdatum", it, today) }
            batch.bestBefore?.let { DeadlineLabel("MHD", it, today) }
            if (batch.bestBefore == null && batch.useBy == null) Text("Haltbarkeitsdaten unbekannt", style = MaterialTheme.typography.bodySmall)
        }
        entry.reason?.let { Text("Nicht angerechnet: $it", style = MaterialTheme.typography.bodyMedium) }
        if (open) {
            KV("Verwendungsstatus", when (batch.release) {
                ReleaseStatus.UNCHECKED -> "Ungeklärt"
                ReleaseStatus.BLOCKED -> "Gesperrt"
                ReleaseStatus.RELEASED -> "Ausdrücklich freigegeben"
            })
            KV("MHD", batch.bestBefore ?: "Unbekannt"); KV("Verbrauchsdatum", batch.useBy ?: "Unbekannt")
            Text("Charge ${batch.id}", style = MaterialTheme.typography.labelSmall)
            onReview?.let { Action("Chargenangaben prüfen", true, "stock_review_${batch.id}") { it(batch.id) } }
            onHistory?.let { Action("Buchungen dieser Charge", true, "stock_history_${batch.id}") { it(batch.id) } }
        }
    }
}

private val germanDate = DateTimeFormatter.ofPattern("dd.MM.yyyy", java.util.Locale.GERMANY)

@Composable
private fun DeadlineLabel(label: String, rawDate: String, today: LocalDate) {
    val date = runCatching { LocalDate.parse(rawDate) }.getOrNull()
    val days = date?.let { ChronoUnit.DAYS.between(today, it) }
    val caption = when {
        days == null -> "Datum ungeklärt"
        days < 0 -> "überschritten"
        days == 0L -> "heute"
        days == 1L -> "morgen"
        days <= 3L -> "in $days Tagen"
        else -> null
    }
    val text = listOfNotNull("$label ${date?.format(germanDate) ?: rawDate}", caption).joinToString(" · ")
    Text(text, style = MaterialTheme.typography.bodyMedium,
        color = if (days != null && days <= 3L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun stockAmount(value: BigInteger): String = BigDecimal(value, 3).stripTrailingZeros().toPlainString().replace('.', ',')
