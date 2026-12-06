package de.ernaehrung.demo.ui.c09.planning

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.data.local.PlanKind
import de.ernaehrung.demo.data.local.PlanningReport
import de.ernaehrung.demo.data.local.PlannedEntryResult
import java.time.DayOfWeek
import java.time.temporal.TemporalAdjusters
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import de.ernaehrung.demo.ui.*
import de.ernaehrung.demo.ui.c09.C09MealContext
import de.ernaehrung.demo.ui.c09.design.*
import de.ernaehrung.demo.ui.screens.WrappingChoices
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

internal val c09DayLabel: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, d. MMM yyyy", Locale.GERMANY)

@Composable
internal fun C09PeriodNavigation(date: LocalDate, label: String, onMove: (Long) -> Unit, onDate: (LocalDate) -> Unit) {
    var calendar by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        GlassIconButton({ onMove(-1L) }, Modifier.testTag("c09-period-previous")) {
            Icon(Icons.Outlined.ChevronLeft, "Vorheriger Zeitraum")
        }
        GlassOutlinedButton({ calendar = true }, Modifier.weight(1f).testTag("c09-period-calendar")) {
            Icon(Icons.Outlined.CalendarMonth, contentDescription = null)
            Text(label)
        }
        GlassIconButton({ onMove(1L) }, Modifier.testTag("c09-period-next")) {
            Icon(Icons.Outlined.ChevronRight, "Nächster Zeitraum")
        }
    }
    if (calendar) C09DateDialog(date, { calendar = false }, { chosen -> calendar = false; onDate(chosen) })
}

@Composable
internal fun C09PlanOverview(
    report: PlanningReport, state: LocalDataState,
    onRange: (LocalDate, Long) -> Unit, onFindMeal: ((C09MealContext) -> Unit)?, onWeekDraft: () -> Unit,
    onMealSelected: ((String) -> Unit)? = null
) {
    val first = LocalDate.parse(report.startsOn)
    val last = LocalDate.parse(report.endsOn)
    val days = ChronoUnit.DAYS.between(first, last) + 1
    val isWeek = days == 7L
    val today = AppCalendar.today()
    val rangeLabel = if (days == 1L) first.format(c09DayLabel) else "${first.format(c09DayLabel)} – ${last.format(c09DayLabel)}"
    Panel {
        WrappingChoices(listOf("Tag", "Woche"), when (days) { 1L -> "Tag"; 7L -> "Woche"; else -> "" }, "c09-plan-period-") {
            onRange(if (it == "Woche") first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) else first,
                if (it == "Tag") 1L else 7L)
        }
        C09PeriodNavigation(first, rangeLabel, { offset -> onRange(first.plusDays(days * offset), days) }, {
            onRange(if (isWeek) it.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) else it, days)
        })
        val weekStart = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()
            .testTag("plan-week-strip"), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            (0L..6L).map(weekStart::plusDays).forEach { day ->
                GlassChoice(
                    selected = !isWeek && first == day,
                    onClick = { onRange(day, 1L) },
                    modifier = Modifier.widthIn(min = 45.dp).testTag("plan-day-$day")
                        .semantics { contentDescription = day.format(c09DayLabel) },
                    role = Role.Tab,
                    contentPadding = PaddingValues(horizontal = 5.dp, vertical = 7.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (day == today) "Heute" else day.format(DateTimeFormatter.ofPattern("EE", Locale.GERMANY)),
                            style = MaterialTheme.typography.labelSmall)
                        Text(day.dayOfMonth.toString(), style = MaterialTheme.typography.titleMedium)
                        // A day-only report cannot truthfully show the neighboring day's count.
                        if (day in first..last) {
                            val count = c10VisibleMeals(report.entries.filter { it.entry.date == day.toString() }).size
                            Text(if (count > 0) count.toString() else "–", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        if (today !in first..last) Action("Heute", true, "c09-plan-today") { onRange(today, 1L) }
    }
    val entriesByDay = remember(report) { report.entries.groupBy { it.entry.date } }
    val visible = if (isWeek) (0L..6L).map(first::plusDays) else listOf(first)
    if (days == 1L || isWeek) visible.forEach { date ->
        val day = date.toString()
        val entries = c10VisibleMeals(entriesByDay[day].orEmpty())
        Panel(Modifier.testTag("c09-plan-day-$day")) {
            if (isWeek) Text(date.format(c09DayLabel), style = MaterialTheme.typography.titleMedium)
            if (entries.isEmpty()) Text("Keine Mahlzeit eingeplant")
            entries.forEach { result ->
                val entry = result.entry
                val name = entry.label ?: state.versions.find { it.id == entry.productVersionId }?.name ?: result.name
                val kind = when (entry.kind) {
                    PlanKind.PREPARATION -> "Kochen"
                    PlanKind.PREPARED_PORTION -> if (entry.preparationEntryId != null) "Geplante Mahlzeit" else "Vorbereitete Portion"
                    PlanKind.DIRECT_CONSUMPTION -> "Verzehr"
                }
                val status = when {
                    result.execution?.let { it.remainingAmount == 0L && !it.hasUnknownExecuted } == true -> "Abgeschlossen"
                    entry.kind == PlanKind.PREPARED_PORTION && entry.preparationEntryId != null -> {
                        val prep = report.entries.singleOrNull { it.entry.id == entry.preparationEntryId }
                        when {
                            prep?.demands?.any { it.missing == null } == true -> "Zutaten prüfen"
                            prep?.demands?.any { (it.missing ?: 0L) > 0L } == true -> "Zutaten fehlen"
                            else -> kind
                        }
                    }
                    else -> kind
                }
                val subtitle = "$status · ${entry.amount?.let { "${Amounts.format(it)} ${entry.unit.label}" } ?: "Menge ungeklärt"}"
                if (onMealSelected != null) GlassOutlinedButton({ onMealSelected(entry.id) },
                    Modifier.fillMaxWidth().testTag("c10-plan-detail-${entry.id}")) {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        Text(subtitle, style = MaterialTheme.typography.bodyMedium)
                    }
                    Icon(Icons.Outlined.ChevronRight, "Mahlzeit ansehen")
                }
                else Text("$name · $subtitle")
            }
            if (onFindMeal != null && date >= today) Action("Mahlzeit einplanen", entries.isNotEmpty(), "c09-plan-find-$day") {
                onFindMeal(C09MealContext(day))
            }
        }
    }
    if (isWeek && visible.any { it >= today && entriesByDay[it.toString()].isNullOrEmpty() }) {
        Action("Freie Tage gemeinsam planen", true, "c09-plan-week-suggest", onWeekDraft)
    }
}


/** A cooking position and its same-day portion position represent one visible
 * meal. Both remain independently stored and are shown in the expert details. */
internal fun c10VisibleMeals(entries: List<PlannedEntryResult>): List<PlannedEntryResult> {
    val linkedPreparations = entries.mapNotNull { it.entry.preparationEntryId }.toSet()
    return entries.filterNot { it.entry.kind == PlanKind.PREPARATION && it.entry.id in linkedPreparations }
}
