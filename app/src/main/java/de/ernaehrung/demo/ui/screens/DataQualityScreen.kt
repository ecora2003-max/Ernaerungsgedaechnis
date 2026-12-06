package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton as OutlinedButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceFilterChip as FilterChip
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.data.C10TaskDetails

@Composable
private fun rememberDataQualityModel(): DataQualityViewModel {
    val context = LocalContext.current.applicationContext
    val factory = remember(context) { object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T =
            DataQualityViewModel(FoodStore(FoodDatabase.localSandbox(context))) as T
    } }
    return viewModel(key = "local-data-quality", factory = factory)
}

private fun countLabel(count: Int, singular: String, plural: String): String =
    "$count ${if (count == 1) singular else plural}"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DataQualityScreen(onOpen: (DataQualityIssue) -> Unit) {
    val model = rememberDataQualityModel()
    val state by model.state.collectAsStateWithLifecycle()
    val c09 = LocalC09Enabled.current
    var categoryName by rememberSaveable { mutableStateOf<String?>(null) }
    val category = categoryName?.let(DataQualityCategory::valueOf)
        ?: (if (c09) state.snapshot?.issues?.firstOrNull()?.category else null)
        ?: DataQualityCategory.PRODUCT
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose { }
    }
    Heading("Datenqualität", "Offene Angaben in deinen tatsächlich gespeicherten Daten")
    C10TaskDetails("Was ist ein Datenprüfpunkt?") {
        Text("Unbekannt bleibt unbekannt. Bekannte Nullwerte sind keine Datenlücke. Anzeigen und Prüfen erzeugen keine Buchung.")
    }
    val snapshot = state.snapshot
    when {
        state.readError -> {
            Hint("Die lokalen Prüfdaten sind gerade nicht lesbar. Daraus lässt sich keine Vollständigkeit ableiten.")
            OutlinedButton({ model.refresh() }, Modifier.testTag("quality_retry")) { Text("Lokale Daten erneut prüfen") }
        }
        snapshot == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> {
            if (c09) {
                val affected = snapshot.issues.map { it.category }.distinct().size
                Panel(color = if (snapshot.issues.isEmpty()) Sage else Amber) {
                    Text(countLabel(snapshot.issues.size, "offener Prüfpunkt", "offene Prüfpunkte") +
                        " in " + countLabel(affected, "Bereich", "Bereichen"), Modifier.testTag("c09_quality_total"),
                        style = MaterialTheme.typography.titleLarge)
                    Text("Wähle einen Bereich und ergänze die tatsächlichen Angaben.")
                    OutlinedButton({ model.refresh() }, Modifier.fillMaxWidth().testTag("c10_quality_refresh")) { Text("Daten erneut prüfen") }
                }
            }
            Text("Prüftag ${snapshot.checkedOn} · Europe/Berlin", Modifier.testTag("quality_checked_on"))
            val products = countLabel(snapshot.products, "aktuelles Produkt", "aktuelle Produkte")
            val batches = countLabel(snapshot.activeBatches, "Charge", "Chargen")
            val days = countLabel(snapshot.knownDays, "belegter Ernährungstag", "belegte Ernährungstage")
            Text("$products · $batches mit aktivem Bestand · $days", Modifier.testTag("quality_scope"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DataQualityCategory.entries.forEach { item ->
                    val count = snapshot.issues.count { it.category == item }
                    val chip = Modifier.heightIn(min = 48.dp).testTag("quality_category_${item.name}")
                    FilterChip(category == item, { categoryName = item.name },
                        label = { Text("${item.label} · $count") }, modifier = chip)
                }
            }
            val selected = snapshot.issues.filter { it.category == category }
            val points = countLabel(selected.size, "offener Prüfpunkt", "offene Prüfpunkte")
            Text("${category.label}: $points", Modifier.testTag("quality_count_${category.name}"))
            if (selected.isEmpty()) Text("In diesem Prüfbereich sind derzeit keine offenen Angaben erkannt. Das ist keine vollständige Daten- oder Sicherheitsfreigabe.")
            selected.forEach { issue -> key(issue.id) {
                Panel {
                    Text(issue.title, Modifier.testTag("quality_issue_${issue.id}"), style = MaterialTheme.typography.titleMedium)
                    issue.details.forEach { Text(it) }
                    C10TaskDetails("Technischer Bezug") {
                        Text("Bezug: ${issue.reference}", style = MaterialTheme.typography.labelSmall)
                    }
                    OutlinedButton({ onOpen(issue) }, Modifier.testTag("quality_open_${issue.id}")) { Text(issue.target.label) }
                }
            } }
            OutlinedButton({ model.refresh() }, Modifier.testTag("quality_refresh")) { Text("Erneut prüfen") }
        }
    }
    C10TaskDetails("Prüfumfang & Grenzen") { Text("Umfang: aktuelle Produktfassungen, aktive Aliasentscheidungen, offene Bons, positiver aktiver Lagerbestand, belegte Ernährungstage und aktuelle Rezeptmengen. Historische Verzehre behalten ihre ursprüngliche Artikelversion. Nicht erfasste Tage werden nicht erfunden; eine Tagesbestätigung schließt Nährwertlücken nicht automatisch. Medizinische Bewertung, Quellenrechte und reale Watch-Abnahme sind separate Prüfungen.") }
}
