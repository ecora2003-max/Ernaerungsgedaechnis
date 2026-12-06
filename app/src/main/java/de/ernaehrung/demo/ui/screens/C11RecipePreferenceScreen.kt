package de.ernaehrung.demo.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.data.local.C11RecipePreferenceStore
import de.ernaehrung.demo.data.local.C11RecipePreferences
import de.ernaehrung.demo.ui.c09.design.CardTone
import de.ernaehrung.demo.ui.c09.design.PrototypeCard
import de.ernaehrung.demo.ui.c09.design.SectionHeading
import de.ernaehrung.demo.ui.c09.design.WorkspaceButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceOutlinedButton
import de.ernaehrung.demo.ui.c09.design.WorkspaceTextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun C11RecipePreferenceScreen(onOpenRestrictions: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context.applicationContext) { C11RecipePreferenceStore(context) }
    val scope = rememberCoroutineScope()
    var saved by remember(store) { mutableStateOf<C11RecipePreferences?>(null) }
    var likes by remember(store) { mutableStateOf("") }
    var dislikes by remember(store) { mutableStateOf("") }
    var cuisine by remember(store) { mutableStateOf("") }
    var minutes by remember(store) { mutableStateOf("") }
    var loading by remember(store) { mutableStateOf(true) }
    var saving by remember(store) { mutableStateOf(false) }
    var readError by remember(store) { mutableStateOf(false) }
    var notice by remember(store) { mutableStateOf<String?>(null) }
    var resetting by remember(store) { mutableStateOf(false) }
    var retry by remember(store) { mutableStateOf(0) }

    fun show(value: C11RecipePreferences) {
        saved = value
        likes = value.likes
        dislikes = value.dislikes
        cuisine = value.cuisine
        minutes = value.maxMinutes?.toString().orEmpty()
    }
    LaunchedEffect(store, retry) {
        loading = true
        readError = false
        val result = withContext(Dispatchers.IO) { runCatching { store.read() } }
        result.onSuccess { show(it) }.onFailure { readError = true }
        loading = false
    }

    fun persist(value: C11RecipePreferences, reset: Boolean = false) {
        if (saving || loading) return
        saving = true
        notice = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) { store.save(value) }
            if (ok) {
                readError = false
                show(value.normalized())
                notice = if (reset) "Rezeptwünsche zurückgesetzt." else "Rezeptwünsche auf diesem Gerät gespeichert."
            } else {
                notice = "Nicht gespeichert. Bitte erneut versuchen."
            }
            saving = false
        }
    }

    val timeValue = minutes.trim().toIntOrNull()
    val timeValid = minutes.isBlank() || (timeValue != null && timeValue in C11RecipePreferences.MIN_MINUTES..C11RecipePreferences.MAX_MINUTES)
    val draft = C11RecipePreferences(likes, dislikes, cuisine, timeValue)
    val canEdit = !loading && !saving && !readError
    val valid = draft.isValid() && timeValid

    Column(Modifier.fillMaxWidth().testTag("c11_preferences"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Vorlieben & Unverträglichkeiten", Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineLarge)
            Text("Deine Wünsche für Rezeptideen – und davon getrennt verbindliche Ausschlüsse.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SectionHeading("Verbindliche Ausschlüsse")
        PrototypeCard(tone = CardTone.Warning) {
            Text("Unverträglichkeiten, Allergien und zwingende Vorgaben nicht als bloße Nichtvorlieben eintragen.")
            Text("Nur getrennt bestätigte persönliche Ausschlüsse sind für neue Rezeptprüfungen verbindlich. Auch damit ist keine Allergensicherheit garantiert. Zutaten, Kennzeichnungen und mögliche Kreuzkontakte selbst prüfen.",
                style = MaterialTheme.typography.bodyMedium)
            WorkspaceOutlinedButton(onOpenRestrictions, Modifier.fillMaxWidth().testTag("c11_preferences_restrictions")) {
                Text("Persönliche Ausschlüsse verwalten")
            }
        }
        SectionHeading("Rezeptwünsche")
        PrototypeCard {
            Text("Alles optional. Die Wünsche sind keine Ausschlussregeln und können verbindliche Vorgaben nicht aufheben.",
                style = MaterialTheme.typography.bodyMedium)
            if (loading) Text("Rezeptwünsche werden gelesen …")
            if (readError) {
                Text("Gespeicherte Rezeptwünsche sind nicht lesbar. Bitte erneut laden oder bewusst zurücksetzen.",
                    color = MaterialTheme.colorScheme.error)
                WorkspaceOutlinedButton({ retry++ }, Modifier.fillMaxWidth()) { Text("Erneut laden") }
            }
            PreferenceTextField("Mag ich besonders", likes, { likes = it; notice = null }, canEdit, "likes", "z. B. Pilze, Linsen")
            PreferenceTextField("Mag ich weniger", dislikes, { dislikes = it; notice = null }, canEdit, "dislikes", "z. B. Fenchel")
            PreferenceTextField("Bevorzugte Küchenstile", cuisine, { cuisine = it; notice = null }, canEdit, "cuisine", "z. B. mediterran, asiatisch")
            OutlinedTextField(
                value = minutes, onValueChange = { minutes = it; notice = null },
                modifier = Modifier.fillMaxWidth().testTag("c11_preferences_time"),
                enabled = canEdit,
                label = { Text("Gewünschte Höchstdauer (Min.)") },
                placeholder = { Text("z. B. 30") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                isError = !timeValid,
                supportingText = { Text("Optional, 1–480 Minuten") },
            )
            if (saved != null && draft.normalized() != saved) Text("Noch nicht gespeichert.", style = MaterialTheme.typography.bodySmall)
            notice?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("c11_preferences_notice"),
                    color = if (it.startsWith("Nicht gespeichert")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
            WorkspaceButton({ persist(draft) }, Modifier.fillMaxWidth().testTag("c11_preferences_save"), enabled = canEdit && valid) {
                Text(if (saving) "Speichert …" else "Rezeptwünsche speichern")
            }
            WorkspaceOutlinedButton({ resetting = true }, Modifier.fillMaxWidth().testTag("c11_preferences_reset"),
                enabled = !loading && !saving) { Text("Rezeptwünsche zurücksetzen") }
        }
        de.ernaehrung.demo.ui.c13.C13GeminiSettings()
        Text("Vorlieben bleiben lokal gespeichert. Die einmalige KI-Freigabe lässt sich jederzeit hier widerrufen.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (resetting) AlertDialog(
        onDismissRequest = { resetting = false },
        title = { Text("Rezeptwünsche zurücksetzen?") },
        text = { Text("Vorlieben, Nichtvorlieben, Küchenstile und Zeitwunsch werden geleert. Bestätigte persönliche Ausschlüsse bleiben unverändert.") },
        confirmButton = {
            WorkspaceButton({ resetting = false; persist(C11RecipePreferences(), reset = true) },
                Modifier.testTag("c11_preferences_reset_confirm")) { Text("Zurücksetzen") }
        },
        dismissButton = {
            WorkspaceTextButton({ resetting = false }) { Text("Abbrechen") }
        },
    )
}

@Composable
private fun PreferenceTextField(label: String, value: String, onChange: (String) -> Unit, enabled: Boolean, tag: String, example: String) {
    val max = C11RecipePreferences.MAX_TEXT_LENGTH
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = Modifier.fillMaxWidth().testTag("c11_preferences_$tag"),
        enabled = enabled, label = { Text(label) }, placeholder = { Text(example) },
        minLines = 1, maxLines = 3, isError = value.length > max,
        supportingText = { Text(if (value.length > max) "Bitte auf $max Zeichen kürzen." else "Optional") },
    )
}
