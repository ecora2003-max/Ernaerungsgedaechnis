package de.ernaehrung.demo.ui.c09.data

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import de.ernaehrung.demo.ui.c09.design.EGFloatingSheet
import de.ernaehrung.demo.ui.c09.design.C12Forest
import de.ernaehrung.demo.ui.c09.design.C12Ink
import de.ernaehrung.demo.ui.c09.design.c12Glass
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.design.GlassDialog
import de.ernaehrung.demo.ui.c09.design.GlassLevel
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton
import de.ernaehrung.demo.ui.c09.design.glassMaterial

/** Existing data editors keep their real save/validation paths,
 * but a single task is presented in a scrollable modal rather than in the overview.
 */
@Composable
internal fun C10TaskDialog(
    title: String, tag: String, dismissible: Boolean, onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalC09Enabled.current) {
        EGFloatingSheet(title, onDismiss, Modifier.testTag(tag), canClose = dismissible, content = content)
        return
    }
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).dp
    val p = MaterialTheme.colorScheme
    GlassDialog(
        onDismissRequest = { if (dismissible) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = dismissible, dismissOnClickOutside = dismissible,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                .widthIn(max = 540.dp).fillMaxWidth().heightIn(max = maxHeight)
                .testTag(tag).glassMaterial(p.surface, MaterialTheme.shapes.extraLarge, GlassLevel.Floating)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Column(Modifier.weight(1f, fill = false).fillMaxWidth()
                .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
            GlassOutlinedButton(onDismiss, Modifier.fillMaxWidth(), enabled = dismissible) { Text("Schließen") }
        }
    }
}

/** Hide incidental provenance fields behind a user choice without changing or dropping their values.
 * Keep composition (and thus form state) in the caller, not in this disclosure.
 */
@Composable
internal fun C10TaskDetails(title: String, content: @Composable () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    if (LocalC09Enabled.current) {
        Row(Modifier.fillMaxWidth().c12Glass(shape = RoundedCornerShape(16.dp), raised = false)
            .clickable(role = Role.Button, onClickLabel = if (visible) "Ausblenden" else "Anzeigen") { visible = !visible }
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.weight(1f), color = C12Ink, style = MaterialTheme.typography.titleSmall)
            Icon(if (visible) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                if (visible) "Details ausblenden" else "Details anzeigen", tint = C12Forest)
        }
    }
    if (visible || !LocalC09Enabled.current) content()
}
