package de.ernaehrung.demo.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import de.ernaehrung.demo.data.local.TrainingJournalSnapshot
import de.ernaehrung.demo.ui.Fold
import de.ernaehrung.demo.ui.Picker
import java.time.Instant
import java.time.ZoneOffset

@Composable
internal fun WorkoutEnduranceHistory(snapshot: TrainingJournalSnapshot) {
    Fold("Sportverlauf · Dauer und Distanz") {
        val manual = remember(snapshot) { snapshot.manualLatest.groupBy { it.sport } }
        val legacy = remember(snapshot) {
            val replaced = snapshot.correctedLegacyIds
            snapshot.legacy.filterNot { it.id in replaced }.groupBy { it.sport }
        }
        val sports = remember(manual, legacy) {
            (manual.keys + legacy.keys).filter { it.isNotBlank() }.sorted().associateBy { "„$it“" }
        }
        var selection by remember { mutableStateOf<String?>(null) }
        val sport = sports[selection]
        LaunchedEffect(sports) { if (sport == null) selection = null }
        if (sports.isEmpty()) {
            Text("Keine abgeschlossenen manuellen oder früheren Trainings mit benannter Sportart erfasst.")
            return@Fold
        }
        Text("Vergleiche die gespeicherten Angaben je Sportart. Importierte Quellzeitfenster sind separat im Journal einsehbar.")
        Picker("Sportart im Verlauf", sports.keys.toList(), selection?.takeIf { sport != null } ?: "Sportart wählen") { selection = it }
        if (sport == null) return@Fold

        val sessions = manual[sport].orEmpty()
        val earlier = legacy[sport].orEmpty()
        val correctedLegacy = remember(snapshot) {
            snapshot.manualVersions.filter { it.legacyOriginId != null }.map { it.seriesId }.toSet()
        }
        var limit by remember(sport) { mutableIntStateOf(20) }
        for (row in sessions.take(limit)) {
            val timestamp = listOfNotNull(row.localDate, row.localTime ?: "Uhrzeit unbekannt", row.zoneId,
                row.offsetSeconds?.let { ZoneOffset.ofTotalSeconds(it).id }).joinToString(" · ")
            val source = when {
                row.seriesId in correctedLegacy -> "Korrigierter Alteintrag"
                row.previousId != null -> "Manuell korrigiert"
                else -> "Manuell"
            }
            Text("$timestamp · $source · Version ${row.revision}", style = MaterialTheme.typography.titleSmall)
            val duration = row.rawDurationMinutes?.let { "$it min" } ?: "unbekannt"
            val distance = row.rawDistanceMetres?.let { "$it m" } ?: "unbekannt"
            Text("Dauer: $duration · Distanz: $distance")
            Text("Gerät: ${row.device ?: "unbekannt"} · Bedingungen: ${row.conditions ?: "unbekannt"}")
        }
        if (earlier.isNotEmpty()) Text("Frühere Erfassungen · ursprünglicher Ortstag unbekannt", style = MaterialTheme.typography.titleSmall)
        for (row in earlier.take(limit)) {
            Text("${Instant.ofEpochMilli(row.occurredAt)} (UTC) · ${row.source.label} · ${row.quality.label}")
            val duration = row.durationMinutes?.let { "$it min" } ?: "unbekannt"
            Text("Dauer: $duration · Distanz: unbekannt")
        }
        if (sessions.size > limit || earlier.size > limit) TextButton({ limit += 20 }) {
            Text("Weitere Trainings dieser Sportart anzeigen")
        }
    }
}
