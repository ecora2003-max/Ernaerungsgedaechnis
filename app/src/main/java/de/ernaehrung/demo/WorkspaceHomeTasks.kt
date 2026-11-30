package de.ernaehrung.demo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.ui.Action
import de.ernaehrung.demo.ui.Fold
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.PlanningUiState
import de.ernaehrung.demo.ui.RecognitionUiState

@Composable
internal fun WorkspaceHomeTasks(model: LocalDataViewModel, onPlanning: () -> Unit, onReceipts: (String?) -> Unit) {
    Fold("Planung und offene Bons") {
        val planning by model.planning.collectAsStateWithLifecycle()
        val recognition by model.recognition.collectAsStateWithLifecycle()
        WorkspaceHomeTaskDetails(planning, recognition, onPlanning, onReceipts)
    }
}

@Composable
internal fun WorkspaceHomeTaskDetails(planning: PlanningUiState, recognition: RecognitionUiState,
    onPlanning: () -> Unit, onReceipts: (String?) -> Unit) {
    val plan = planning.report.takeIf { planning.error == null }
    val planStatus = if (planning.error == null) "Lädt" else "Unbekannt"
    if (plan != null) {
        Text("Planzeitraum ${plan.startsOn} bis ${plan.endsOn}",
            Modifier.testTag("workspace_home_plan_period"), style = MaterialTheme.typography.labelLarge)
    }
    HomeTaskCount("Geplante Einträge", plan?.entries?.size?.toString() ?: planStatus, "workspace_home_plan_count")
    HomeTaskCount("Artikel mit bekannter Fehlmenge", plan?.shopping?.count { it.knownMissing > 0 }?.toString()
        ?: planStatus, "workspace_home_need_count")
    if (plan?.hasUnknownRequirements == true) Text("Weitere Fehlmengen sind ungeklärt.")
    Action("Planung ansehen", true, "workspace_home_open_planning", onPlanning)

    val drafts = recognition.data?.scans?.filter { it.resolution == null }?.takeIf { recognition.error == null }
    HomeTaskCount("Offene Bonentwürfe", drafts?.size?.toString() ?: if (recognition.error == null) "Lädt" else "Unbekannt",
        "workspace_home_scan_count")
    if (!drafts.isNullOrEmpty()) {
        val selected = drafts.singleOrNull()?.scan?.operationId
        Action(if (selected == null) "Bonentwürfe auswählen" else "Offenen Bon prüfen", true, "workspace_home_open_receipts") {
            onReceipts(selected)
        }
    }
}

@Composable
private fun HomeTaskCount(label: String, value: String, tag: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.testTag(tag), style = MaterialTheme.typography.bodyMedium)
    }
}
