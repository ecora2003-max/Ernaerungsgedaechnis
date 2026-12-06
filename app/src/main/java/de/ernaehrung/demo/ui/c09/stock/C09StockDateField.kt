package de.ernaehrung.demo.ui.c09.stock

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.ui.Field
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.design.C09DateDialog
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton
import de.ernaehrung.demo.ui.c09.design.GlassTextButton
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
internal fun StockDateField(label: String, value: String, onChange: (String) -> Unit, calendarOnly: Boolean = false, optional: Boolean = false) {
    val c09 = LocalC09Enabled.current
    if (!c09 || !calendarOnly) Field(label, value, onChange)
    if (c09) {
        var open by rememberSaveable { mutableStateOf(false) }
        if (calendarOnly) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassOutlinedButton(onClick = { open = true }, modifier = Modifier.weight(1f)) {
                    val display = runCatching { LocalDate.parse(value).format(DateTimeFormatter.ofPattern("dd.MM.yyyy")) }.getOrNull()
                    Column(Modifier.weight(1f)) { Text(label); Text(display ?: value.ifBlank { "Nicht angegeben" }) }
                }
                if (optional && value.isNotBlank()) GlassTextButton({ onChange("") }) { Text("Leeren") }
            }
        } else GlassTextButton(onClick = { open = true }) { Text("$label · Kalender") }
        if (open) C09DateDialog(
            initialDate = runCatching { LocalDate.parse(value) }.getOrNull()?.takeIf { it.year in 1..9999 } ?: AppCalendar.today(),
            onDismiss = { open = false }, onConfirm = { open = false; onChange(it.toString()) }, title = label,
        )
    }
}
