package de.ernaehrung.demo.ui.screens

import de.ernaehrung.demo.ui.c09.design.WorkspaceTextButton as TextButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceFilterChip as FilterChip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import de.ernaehrung.demo.ui.c09.design.C12Forest
import de.ernaehrung.demo.ui.c09.design.C12Sage
import de.ernaehrung.demo.ui.c14.C14Segments
import de.ernaehrung.demo.ui.c14.C14Tile
import de.ernaehrung.demo.ui.c14.C14Heading
import de.ernaehrung.demo.ui.c14.C14Small
import de.ernaehrung.demo.ui.c14.c14Date
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.data.local.DayStatus
import de.ernaehrung.demo.data.local.EnergyCoveragePeriod
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import de.ernaehrung.demo.data.local.Nutrient
import de.ernaehrung.demo.ui.Heading
import de.ernaehrung.demo.ui.Panel
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.FitnessPresentation
import de.ernaehrung.demo.ui.Fold
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FitnessEnergyCoverageScreen(onOpenDiary: (String) -> Unit, embedded: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { FoodStore(FoodDatabase.localSandbox(context)) }
    val today = AppCalendar.today()
    var periodName by rememberSaveable { mutableStateOf(EnergyCoveragePeriod.DAYS_28.name) }
    val period = EnergyCoveragePeriod.valueOf(periodName)
    val flow = remember(store, today, period) {
        store.watchFitnessEnergyCoverage(today, period).map { Result.success(it) }.catch { emit(Result.failure(it)) }
    }
    val state by flow.collectAsStateWithLifecycle(initialValue = null)
    Column(Modifier.fillMaxWidth().testTag("fitness_energy_coverage"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val c09 = LocalC09Enabled.current
        if (c09) {
            if (!embedded) Heading("Datenabdeckung")
            C14Heading("Wie vollständig sind deine Daten?")
            C14Small("Anzahl der Tage mit gespeicherten Angaben. Keine Verbrauchs- oder Bedarfsberechnung.")
            C14Segments(EnergyCoveragePeriod.entries.map { "${it.days} Tage" }, "${period.days} Tage") { label ->
                periodName = EnergyCoveragePeriod.entries.first { "${it.days} Tage" == label }.name
            }
        } else Text("Datenlage für die Energieanalyse", style = MaterialTheme.typography.headlineSmall)
        if (!c09) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EnergyCoveragePeriod.entries.forEach { choice ->
                FilterChip(period == choice, { periodName = choice.name }, label = { Text("${choice.days} Tage") },
                    modifier = Modifier.testTag("fitness_energy_period_${choice.days}"))
            }
        }
        val days = state?.getOrNull()?.takeIf { it.size == period.days && it.first().date == today }
        when {
            state?.isFailure == true -> Text("Die lokale Datenlage ist gerade nicht lesbar.")
            days == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            else -> {
                if (c09) C14Small("${c14Date(days.last().date.toString())} – ${c14Date(days.first().date.toString())}") else Text("${days.last().date} bis ${days.first().date} · Europe/Berlin")
                val intakeDays = days.count { it.completeIntake }
                val weightDays = days.count { it.weightMeasurements > 0 }
                val activityDays = days.count { it.activitySources.isNotEmpty() }
                val intakeLabel = "$intakeDays von ${period.days} Tagen mit bestätigter und vollständiger Ernährungsenergie"
                val weightLabel = "$weightDays Tage mit bekannten, einbezogenen Gewichtsmessungen"
                val activityLabel = "Tage mit Aktivenergie-Intervallen: $activityDays von ${period.days}"
                if (c09) C14Tile {
                    CoverageBar("Ernährung vollständig erfasst", intakeDays, period.days, Modifier.testTag("fitness_energy_food_count"))
                    CoverageBar("Gewicht gemessen", weightDays, period.days)
                    CoverageBar("Aktivenergie-Intervalle vorhanden", activityDays, period.days)
                    if (intakeDays == 0 && weightDays == 0 && activityDays == 0) C14Small("Noch keine passenden Angaben im gewählten Zeitraum.")
                } else {
                    Text(intakeLabel, Modifier.testTag("fitness_energy_food_count"))
                    Text(weightLabel)
                    Text(activityLabel)
                }
                val overlapDays = days.count { it.activityCoverage.hasOverlap }
                if (overlapDays > 0) {
                    Text("Tage mit überlappenden Aktivenergie-Intervallen: $overlapDays",
                        Modifier.testTag("fitness_energy_overlap_days"))
                }
                if (c09) Fold("Was bedeutet die Abdeckung?") {
                    Text("Zeitraum: ${days.last().date} bis ${days.first().date} · Europe/Berlin")
                    Text(intakeLabel)
                    Text(weightLabel)
                    Text(activityLabel)
                    Text("Gewichtsmessungen zählen am Messtag. Die Zeitabdeckung der Aktivenergie-Daten sagt nichts über Trainingsdauer oder Kalorienverbrauch aus. Fehlende Daten bedeuten nicht null Aktivität oder null Energie.")
                } else Text("Gewichtsmessungen zählen am Messtag. Die Zeitabdeckung der Aktivenergie-Daten sagt nichts über Trainingsdauer oder Kalorienverbrauch aus.")
                Fold("Tagesdetails") {
                    days.forEach { item ->
                        Text(item.date.toString(), style = MaterialTheme.typography.titleSmall)
                        val diary = when (item.diaryStatus) {
                            DayStatus.OPEN -> "Erfassung offen"
                            DayStatus.PARTIAL -> "Erfassung teilweise"
                            DayStatus.COMPLETE -> "Erfassung vollständig bestätigt"
                        }
                        Text("$diary · ${nutrientText(Nutrient.ENERGY, item.foodEnergy)}",
                            Modifier.testTag("fitness_energy_food_${item.date}"))
                        Text("Einbezogene Gewichtsmessungen: ${item.weightMeasurements}")
                        val coverage = item.activityCoverage
                        val coverageText = if (coverage.sources.isEmpty()) {
                            "Keine Aktivenergie-Intervalle erfasst. Aktivität unbekannt."
                        } else {
                            "Aktivenergie-Intervalle decken ${coverageDuration(coverage.coveredMillis)} von ${coverageDuration(coverage.dayMillis)} ab."
                        }
                        Text(coverageText, Modifier.testTag("fitness_energy_activity_${item.date}"))
                        if (coverage.hasOverlap) {
                            val overlapText = "Mehrfach erfasste Zeit: ${coverageDuration(coverage.overlapMillis)}."
                            val across = coverage.crossSourceOverlapMillis
                            Text(if (across > 0) "$overlapText Davon durch mehrere Quellen: ${coverageDuration(across)}." else overlapText,
                                Modifier.testTag("fitness_energy_overlap_${item.date}"))
                        }
                        if (coverage.sources.isNotEmpty()) Text("Aktivenergie-Quellen: ${coverage.sources.joinToString()}")
                        TextButton(onClick = { onOpenDiary(item.date.toString()) },
                            modifier = Modifier.testTag("fitness_energy_diary_${item.date}")) { Text("Ernährungstag öffnen") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverageBar(label: String, coveredDays: Int, totalDays: Int, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text("$coveredDays / $totalDays", fontWeight = FontWeight.SemiBold, color = C12Forest)
    }
    Box(Modifier.fillMaxWidth().height(8.dp).background(C12Sage.copy(alpha = .45f), RoundedCornerShape(6.dp))) {
        if (coveredDays > 0) Box(Modifier.fillMaxWidth((coveredDays.toFloat() / totalDays).coerceIn(0f, 1f))
            .height(8.dp).background(C12Forest, RoundedCornerShape(6.dp)))
    }
}

private fun coverageDuration(millis: Long): String {
    val hours = millis / 3_600_000L
    val remainder = millis % 3_600_000L
    return when {
        hours == 0L -> FitnessPresentation.duration(millis)
        remainder == 0L -> "$hours h"
        else -> "$hours h ${FitnessPresentation.duration(remainder)}"
    }
}
