package de.ernaehrung.demo.ui.c09.fitness

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.ui.Panel
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.design.GlassDropdownMenu
import de.ernaehrung.demo.ui.c09.design.GlassMenuItem
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton

@Composable
internal fun C09SportFilter(sports: List<String>, selected: String?, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        GlassOutlinedButton({ expanded = true }, Modifier.testTag("c09_training_sport_filter")) {
            Text("Sportart: ${selected ?: "Alle Sportarten"}")
        }
        GlassDropdownMenu(expanded, { expanded = false }) {
            GlassMenuItem({ Text("Alle Sportarten") }, { expanded = false; onSelect(null) })
            sports.forEach { sport ->
                GlassMenuItem({ Text(sport) }, { expanded = false; onSelect(sport) })
            }
        }
    }
}

@Composable
internal fun JournalRecordCard(modifier: Modifier, title: String, summary: String, content: @Composable () -> Unit) {
    if (LocalC09Enabled.current) {
        var open by remember { mutableStateOf(false) }
        Panel(modifier) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary)
            GlassOutlinedButton({ open = !open }) { Text(if (open) "Details schließen" else "Trainingsdetails öffnen") }
            if (open) content()
        }
    } else OutlinedCard(modifier) { content() }
}
