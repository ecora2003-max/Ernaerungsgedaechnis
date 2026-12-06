package de.ernaehrung.demo.ui.c09.design

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val german = Locale.GERMANY
private val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy", german)
private val selectedFormat = DateTimeFormatter.ofPattern("d. MMMM yyyy", german)
private val fullDateFormat = DateTimeFormatter.ofPattern("EEEE, d. MMMM yyyy", german)
private fun Long.utcDate(): LocalDate = Instant.ofEpochMilli(this).atOffset(ZoneOffset.UTC).toLocalDate()
private fun LocalDate.midnight(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

/** Local dates use UTC midnight in DatePickerState, independent of the device zone.
 * Opening, browsing and picking edit only dialog state. The caller owns dismissal.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun C09DateDialog(
    initialDate: LocalDate,
    onDismiss: () -> Unit,
    onConfirm: (LocalDate) -> Unit,
    title: String = "Datum auswählen",
    maxDate: LocalDate? = null,
    minDate: LocalDate? = null,
) {
    require(minDate == null || maxDate == null || minDate <= maxDate)
    val policy = remember(minDate, maxDate) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                val date = utcTimeMillis.utcDate()
                return (minDate == null || date >= minDate) && (maxDate == null || date <= maxDate)
            }
            override fun isSelectableYear(year: Int): Boolean =
                (minDate == null || year >= minDate.year) && (maxDate == null || year <= maxDate.year)
        }
    }
    val firstYear = minDate?.year ?: minOf(initialDate.year, DatePickerDefaults.YearRange.first, maxDate?.year ?: initialDate.year)
    val lastYear = maxDate?.year ?: maxOf(initialDate.year, DatePickerDefaults.YearRange.last, minDate?.year ?: initialDate.year)
    val displayed = when {
        minDate != null && initialDate < minDate -> minDate
        maxDate != null && initialDate > maxDate -> maxDate
        else -> initialDate
    }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initialDate.midnight().takeIf(policy::isSelectableDate),
        initialDisplayedMonthMillis = displayed.midnight(), yearRange = firstYear..lastYear, selectableDates = policy,
    )
    val chosen = state.selectedDateMillis?.takeIf(policy::isSelectableDate)?.utcDate()
    GlassDatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            GlassButton(onClick = { chosen?.let(onConfirm) }, enabled = chosen != null, modifier = Modifier.testTag("c09-calendar-confirm")) {
                Text("Datum übernehmen")
            }
        },
        dismissButton = {
            GlassTextButton(onClick = onDismiss, modifier = Modifier.testTag("c09-calendar-dismiss")) { Text("Abbrechen") }
        },
    ) { GlassDatePicker(state, title, minDate?.let(YearMonth::from), maxDate?.let(YearMonth::from)) }
}

/** A flat calendar day grid with a single selected-date highlight. Retains the
 * existing DatePickerState and its selectable-date/year policy, including UTC
 * date semantics; nothing is committed until the caller's confirm action. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlassDatePicker(state: DatePickerState, title: String, minMonth: YearMonth?, maxMonth: YearMonth?) {
    val month = YearMonth.from(state.displayedMonthMillis.utcDate())
    val selected = state.selectedDateMillis?.utcDate()
    var choosingYear by rememberSaveable { mutableStateOf(false) }
    fun yearAllowed(year: Int) = year in state.yearRange && state.selectableDates.isSelectableYear(year)
    fun monthAllowed(target: YearMonth) = yearAllowed(target.year) &&
        (minMonth == null || target >= minMonth) && (maxMonth == null || target <= maxMonth)
    fun showMonth(target: YearMonth) {
        if (monthAllowed(target)) state.displayedMonthMillis = target.atDay(1).midnight()
    }
    val previous = month.minusMonths(1)
    val next = month.plusMonths(1)
    val bodyHeight = (LocalConfiguration.current.screenHeightDp * 0.68f).dp
    Column(Modifier.fillMaxWidth().heightIn(max = bodyHeight).verticalScroll(rememberScrollState())
        .testTag("c09-calendar").padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        Text(
            text = if (choosingYear) "Jahr auswählen" else selected?.format(selectedFormat) ?: "Noch kein Datum gewählt",
            modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            GlassIconButton(onClick = { showMonth(previous) }, enabled = !choosingYear && monthAllowed(previous)) {
                Icon(Icons.Filled.ChevronLeft, "Vorheriger Monat")
            }
            GlassOutlinedButton(
                onClick = { choosingYear = !choosingYear },
                modifier = Modifier.weight(1f).testTag("c09-calendar-mode").semantics {
                    stateDescription = if (choosingYear) "Jahresansicht" else "Monatsansicht"
                },
            ) {
                Text(if (choosingYear) "Zur Monatsansicht ▴" else "${month.format(monthFormat)} ▾", textAlign = TextAlign.Center)
            }
            GlassIconButton(onClick = { showMonth(next) }, enabled = !choosingYear && monthAllowed(next)) {
                Icon(Icons.Filled.ChevronRight, "Nächster Monat")
            }
        }
        if (choosingYear) {
            val years = state.yearRange
            val grid = rememberLazyGridState(initialFirstVisibleItemIndex = (month.year - state.yearRange.first - 8).coerceAtLeast(0))
            LazyVerticalGrid(columns = GridCells.Fixed(3), state = grid, modifier = Modifier.fillMaxWidth().height(300.dp).testTag("c09-calendar-years")
                .semantics { paneTitle = "Jahresauswahl" }.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(count = years.last - years.first + 1, key = { years.first + it }) { index ->
                    val year = years.first + index
                    GlassChoice(selected = year == month.year, enabled = yearAllowed(year), onClick = {
                        val target = YearMonth.of(year, month.month)
                        showMonth(when {
                            minMonth != null && target < minMonth -> minMonth
                            maxMonth != null && target > maxMonth -> maxMonth
                            else -> target
                        })
                        choosingYear = false
                    }, modifier = Modifier.testTag("c09-year-$year"), role = Role.RadioButton) { Text(year.toString()) }
                }
            }
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Seven 48 dp targets stay reachable even on a narrow device. Only
                // the day grid scrolls sideways when there is insufficient space.
                val width = maxOf(maxWidth, 48.dp * 7)
                val gap = ((width - 48.dp * 7) / 6).coerceIn(0.dp, 3.dp)
                Column(Modifier.horizontalScroll(rememberScrollState()).width(width), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So").forEach { day ->
                            Text(day, modifier = Modifier.weight(1f), textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    val offset = month.atDay(1).dayOfWeek.value - 1
                    Column(Modifier.fillMaxWidth().testTag("c09-calendar-month").semantics { paneTitle = "Tagesauswahl" }.selectableGroup(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        repeat(6) { week ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                                repeat(7) { weekday ->
                                    val number = week * 7 + weekday - offset + 1
                                    if (number !in 1..month.lengthOfMonth()) {
                                        Spacer(Modifier.weight(1f).height(48.dp))
                                    } else {
                                        val date = month.atDay(number)
                                        val millis = date.midnight()
                                        val enabled = yearAllowed(date.year) && state.selectableDates.isSelectableDate(millis)
                                        val isSelected = date == selected
                                        Box(
                                            modifier = Modifier.weight(1f).height(48.dp)
                                                .testTag("glass-date-$date").clip(CircleShape)
                                                .selectable(selected = isSelected, enabled = enabled, role = Role.RadioButton,
                                                    onClick = { state.selectedDateMillis = millis })
                                                .semantics { contentDescription = date.format(fullDateFormat) },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            // No glass, border or shadow on ordinary days. The
                                            // coloured circle belongs only to the selection.
                                            Box(Modifier.size(36.dp).background(
                                                if (isSelected) C12Sage else Color.Transparent, CircleShape),
                                                contentAlignment = Alignment.Center) {
                                                Text(number.toString(), style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = when {
                                                        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .48f)
                                                        isSelected -> C12Forest
                                                        else -> MaterialTheme.colorScheme.onSurface
                                                    })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
