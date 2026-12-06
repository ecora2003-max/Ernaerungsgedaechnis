package de.ernaehrung.demo.ui.c09.diary

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.Nutrient
import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.data.local.DayNutrition
import de.ernaehrung.demo.data.local.DayStatus
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.NutritionReader
import de.ernaehrung.demo.data.local.NutritionResult
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c14.C14Segments
import de.ernaehrung.demo.ui.c14.C14Tile
import de.ernaehrung.demo.ui.c14.C14Small
import de.ernaehrung.demo.ui.c14.C14Heading
import de.ernaehrung.demo.ui.c14.C14Action
import de.ernaehrung.demo.ui.c14.c14Date
import de.ernaehrung.demo.ui.c09.planning.C09PeriodNavigation
import de.ernaehrung.demo.ui.c09.planning.c09DayLabel
import de.ernaehrung.demo.ui.screens.nutrientText
import de.ernaehrung.demo.ui.c09.design.GlassLevel
import de.ernaehrung.demo.ui.c09.design.glassMaterial
import de.ernaehrung.demo.ui.screens.WrappingChoices
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

internal enum class C09DiaryPeriod(val label: String) {
    DAY("Tag"), WEEK("Woche"), MONTH("Monat");

    fun dates(day: LocalDate): List<String> {
        val first = when (this) {
            DAY -> day
            WEEK -> day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            MONTH -> day.withDayOfMonth(1)
        }
        val count = when (this) { DAY -> 1; WEEK -> 7; MONTH -> day.lengthOfMonth() }
        return List(count) { first.plusDays(it.toLong()).toString() }
    }

    fun move(day: LocalDate, offset: Long): LocalDate = when (this) {
        DAY -> day.plusDays(offset)
        WEEK -> day.plusWeeks(offset)
        MONTH -> day.plusMonths(offset)
    }
}

@Composable
internal fun C09DiaryNavigation(date: LocalDate, period: C09DiaryPeriod, onDay: (LocalDate) -> Unit, onPeriod: (C09DiaryPeriod) -> Unit) {
    val days = period.dates(date)
    C14Tile {
        C14Segments(C09DiaryPeriod.entries.map { it.label }, period.label) { choice ->
            onPeriod(C09DiaryPeriod.entries.first { it.label == choice })
        }
        val label = when (period) {
            C09DiaryPeriod.DAY -> date.format(c09DayLabel)
            C09DiaryPeriod.WEEK, C09DiaryPeriod.MONTH -> "${c14Date(days.first())} – ${c14Date(days.last())}"
        }
        C09PeriodNavigation(date, label, { offset -> onDay(period.move(date, offset)) }, onDay)
        val today = AppCalendar.today()
        if (today.toString() !in days) Action("Heute", true, "c09-diary-today") { onDay(today) }
    }
}

/** Shared short macro overview; partial/unknown values stay explicitly labelled via nutrientText. */
@Composable
internal fun C10DiaryTotals(result: NutritionResult, prefix: String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 260.dp || LocalDensity.current.fontScale > 1.3f) 1 else 2
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Nutrient.entries.take(5).chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { nutrient ->
                        val palette = MaterialTheme.colorScheme
                        Column(Modifier.weight(1f)
                            .testTag("${prefix}_${nutrient.name}")
                            .semantics(mergeDescendants = true) {}
                            .glassMaterial(palette.surface, MaterialTheme.shapes.medium, GlassLevel.Active)
                            .padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(nutrient.label, style = MaterialTheme.typography.labelLarge)
                            Text(nutrientText(nutrient, result[nutrient]), style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }
        }
    }
}

private data class DiaryRead(val days: List<DayNutrition>? = null, val failed: Boolean = false)

@Composable
internal fun C09DiaryRange(dates: List<String>, onOpenKitchen: (() -> Unit)? = null, onOpenDay: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val reader = remember(context) { NutritionReader(FoodDatabase.localSandbox(context)) }
    key(reader, dates) {
        val flow = remember { reader.invalidations().map { DiaryRead(reader.days(dates)) }
            .distinctUntilChanged().catch { emit(DiaryRead(failed = true)) } }
        val read by flow.collectAsStateWithLifecycle(initialValue = DiaryRead())
        val days = read.days
        when {
            read.failed -> Hint("Tagebuch für diesen Zeitraum konnte nicht gelesen werden.")
            days == null -> CircularProgressIndicator()
            else -> {
                val meals = days.flatMap { it.meals }
                C14Tile(Modifier.testTag("c09-diary-range")) {
                    C14Heading("Zeitraumübersicht")
                    Text("${meals.size} Mahlzeiten · ${days.count { it.status == DayStatus.COMPLETE }} von ${days.size} Tagen vollständig bestätigt")
                    if (meals.isEmpty()) C14Small("Noch keine Mahlzeiten. Nährwerte unbekannt.")
                    else C10DiaryTotals(NutritionResult.sum(meals.map { it.nutrition }), "c09-diary-total")
                }
                onOpenKitchen?.let { C14Action("Vorbereitete Portionen", "Verzehr aus der Küche bestätigen", onClick = it) }
                days.sortedByDescending { it.date }.filter { it.meals.isNotEmpty() }.forEach { day ->
                    Panel(Modifier.testTag("c09-diary-day-${day.date}")) {
                        Section(LocalDate.parse(day.date).format(c09DayLabel))
                        day.meals.forEach { meal ->
                            Text(meal.event.meal, style = MaterialTheme.typography.titleMedium)
                            Text(meal.productName + " · " +
                                (meal.event.amount?.let { "${Amounts.format(it)} ${meal.unit?.label ?: "Einheit unbekannt"}" } ?: "Menge unbekannt"),
                                style = MaterialTheme.typography.bodyMedium)
                            Text(Nutrient.entries.take(4).joinToString(" · ") { nutrient ->
                                "${nutrient.label}: ${nutrientText(nutrient, meal.nutrition[nutrient])}"
                            }, style = MaterialTheme.typography.bodySmall)
                        }
                        Action("Tag öffnen", true, "c09-diary-open-${day.date}") { onOpenDay(day.date) }
                    }
                }

            }
        }
    }
}
