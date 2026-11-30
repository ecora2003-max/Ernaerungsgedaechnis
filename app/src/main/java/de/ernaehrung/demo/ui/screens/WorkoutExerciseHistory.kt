package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import de.ernaehrung.demo.data.local.TrainingJournalSnapshot
import de.ernaehrung.demo.ui.Fold
import java.time.Instant
import java.time.ZoneOffset

private data class ExerciseName(val exercise: String, val sport: String) {
    val label get() = "„$exercise“ · ${sport.ifBlank { "Sportart unbekannt" }}"
}

private data class ExerciseSet(val name: String, val position: String, val reps: String?, val loadKg: String?,
    val effort: String? = null, val note: String? = null)

private data class ExerciseSession(val heading: String, val context: String, val sets: List<ExerciseSet>)

private fun TrainingJournalSnapshot.exerciseHistory(): Map<ExerciseName, List<ExerciseSession>> {
    val history = sortedMapOf<ExerciseName, MutableList<ExerciseSession>>(compareBy({ it.exercise }, { it.sport }))
    fun addSession(sport: String, heading: String, context: String, sets: List<ExerciseSet>) {
        for ((name, rows) in sets.groupBy { it.name }) {
            if (name.isNotBlank()) history.getOrPut(ExerciseName(name, sport)) { mutableListOf() }
                .add(ExerciseSession(heading, context, rows))
        }
    }
    val currentSets = manualSets.groupBy { it.versionId }
    val correctedSeries = manualVersions.filter { it.legacyOriginId != null }.map { it.seriesId }.toSet()
    for (row in manualLatest) {
        val rows = currentSets[row.id] ?: continue
        val heading = listOfNotNull(row.localDate, row.localTime ?: "Uhrzeit unbekannt", row.zoneId,
            row.offsetSeconds?.let { ZoneOffset.ofTotalSeconds(it).id }, "Version ${row.revision}").joinToString(" · ")
        val origin = if (row.seriesId in correctedSeries) "Korrigierter Alteintrag" else "Manuell"
        val context = "$origin · Gerät: ${row.device ?: "unbekannt"} · Bedingungen: ${row.conditions ?: "unbekannt"}"
        addSession(row.sport, heading, context, rows.map {
            ExerciseSet(it.exercise, "Satz ${it.position + 1}", it.rawRepetitions, it.rawLoadKg, it.effort, it.note)
        })
    }
    val earlierSets = sets.groupBy { it.trainingId }
    val corrected = correctedLegacyIds
    for (row in legacy) {
        if (row.id in corrected) continue
        val rows = earlierSets[row.id] ?: continue
        val heading = "Frühere Erfassung · ${Instant.ofEpochMilli(row.occurredAt)} (UTC)"
        val context = "${row.source.label} · ${row.quality.label} · Ursprünglicher lokaler Tag, Gerät und Bedingungen unbekannt"
        addSession(row.sport, heading, context, rows.map {
            ExerciseSet(it.exercise, "Originalposition ${it.position}", it.repetitions?.toString(), it.loadKg?.toString())
        })
    }
    return history
}

@Composable
internal fun WorkoutExerciseHistory(snapshot: TrainingJournalSnapshot) {
    Fold("Übungsverlauf · Kraftsätze") {
        val history = remember(snapshot) { snapshot.exerciseHistory() }
        var selected by remember { mutableStateOf<ExerciseName?>(null) }
        val sessions = selected?.let(history::get)
        if (selected != null && sessions == null) LaunchedEffect(selected) { selected = null }
        if (history.isEmpty()) {
            Text("Keine benannten Kraftsätze in abgeschlossenen Trainings erfasst.")
        } else {
            Text("Die Auswahl verwendet den genauen Übungsnamen und die Sportart. Gleich benannte Sätze können unterschiedlich ausgeführt sein.")
            var open by remember { mutableStateOf(false) }
            Box {
                OutlinedButton({ open = true }, Modifier.testTag("exercise_history_select")) {
                    Text(selected?.label ?: "Übung wählen")
                }
                DropdownMenu(open, { open = false }) {
                    history.keys.forEach { option ->
                        DropdownMenuItem(text = { Text(option.label) }, onClick = { selected = option; open = false })
                    }
                }
            }
        }
        if (sessions != null) {
            var shown by remember(selected) { mutableIntStateOf(20) }
            sessions.take(shown).forEach { session ->
                Text(session.heading, style = MaterialTheme.typography.titleSmall)
                Text(session.context)
                session.sets.forEach { set ->
                    Text("${set.position} · Wiederholungen: ${set.reps ?: "unbekannt"} · Last: ${set.loadKg?.let { "$it kg" } ?: "unbekannt"}")
                    set.effort?.let { Text("Belastung: $it") }
                    set.note?.let { Text("Satznotiz: $it") }
                }
            }
            if (sessions.size > shown) TextButton({ shown += 20 }) { Text("Weitere Trainings dieser Übung anzeigen") }
        }
    }
}
