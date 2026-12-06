package de.ernaehrung.demo.ui.c09.design

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import de.ernaehrung.demo.ui.c09.LocalC09Enabled

/** Retain the Material controls and semantics in the default application. */
@Composable
internal fun WorkspaceButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    if (LocalC09Enabled.current) GlassButton(onClick, modifier, enabled, content)
    else Button(onClick, modifier, enabled, content = content)
}

@Composable
internal fun WorkspaceOutlinedButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    if (LocalC09Enabled.current) GlassOutlinedButton(onClick, modifier, enabled, content)
    else OutlinedButton(onClick, modifier, enabled, content = content)
}

@Composable
internal fun WorkspaceTextButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    if (LocalC09Enabled.current) GlassTextButton(onClick, modifier, enabled, content)
    else TextButton(onClick, modifier, enabled, content = content)
}

@Composable
internal fun WorkspaceFilterChip(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true,
    colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
) {
    if (LocalC09Enabled.current) GlassFilterChip(selected, onClick, label, modifier, enabled)
    else FilterChip(selected, onClick, label, modifier, enabled, colors = colors)
}

@Composable
internal fun WorkspaceDropdownMenu(
    expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalC09Enabled.current) GlassDropdownMenu(expanded, onDismissRequest, content)
    else DropdownMenu(expanded, onDismissRequest, content = content)
}

@Composable
internal fun WorkspaceMenuItem(
    text: @Composable () -> Unit, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    if (LocalC09Enabled.current) GlassMenuItem(text, onClick, modifier, enabled)
    else DropdownMenuItem(text, onClick, modifier, enabled = enabled)
}
