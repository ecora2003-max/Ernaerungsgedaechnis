package de.ernaehrung.demo.ui.c09.design

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
/** Retain the Material controls and semantics in the default application. */
@Composable
internal fun WorkspaceButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    GlassButton(onClick, modifier, enabled, content)
}

@Composable
internal fun WorkspaceOutlinedButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    GlassOutlinedButton(onClick, modifier, enabled, content)
}

@Composable
internal fun WorkspaceTextButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    GlassTextButton(onClick, modifier, enabled, content)
}

@Composable
internal fun WorkspaceFilterChip(
    selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true,
    colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
) {
    GlassFilterChip(selected, onClick, label, modifier, enabled)
}

@Composable
internal fun WorkspaceDropdownMenu(
    expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    GlassDropdownMenu(expanded, onDismissRequest, content)
}

@Composable
internal fun WorkspaceMenuItem(
    text: @Composable () -> Unit, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
) {
    GlassMenuItem(text, onClick, modifier, enabled)
}
