package de.ernaehrung.demo.ui.c09.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** All action surfaces use the original palette, the same glass rim and rounded tile shape.
 * Keep interaction semantics/ripples on the actual native button, never on a second click target.
 */
private enum class ActionTone { Primary, Secondary, Quiet }

@Composable
private fun GlassAction(
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    tone: ActionTone,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tint = when {
        !enabled -> colors.surfaceVariant
        tone == ActionTone.Primary -> colors.primary
        tone == ActionTone.Secondary -> colors.surface
        else -> colors.surfaceContainer
    }
    val foreground = if (tone == ActionTone.Primary) colors.onPrimary else colors.primary
    val level = when {
        !enabled -> GlassLevel.Disabled
        tone == ActionTone.Primary -> GlassLevel.Primary
        tone == ActionTone.Secondary -> GlassLevel.Card
        else -> GlassLevel.Quiet
    }
    val shape = MaterialTheme.shapes.medium
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp).glassMaterial(tint, shape, level),
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = foreground,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = colors.onSurfaceVariant.copy(alpha = 0.60f),
        ),
        elevation = null,
        contentPadding = PaddingValues(horizontal = if (tone == ActionTone.Primary) 20.dp else 12.dp, vertical = 10.dp),
        content = content,
    )
}

@Composable
internal fun GlassButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit) = GlassAction(onClick, modifier, enabled, ActionTone.Primary, content)

@Composable
internal fun GlassOutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit) = GlassAction(onClick, modifier, enabled, ActionTone.Secondary, content)

@Composable
internal fun GlassTextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit) = GlassAction(onClick, modifier, enabled, ActionTone.Quiet, content)

@Composable
internal fun GlassIconButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val p = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    IconButton(
        onClick = onClick,
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .glassMaterial(if (enabled) p.surface else p.surfaceVariant, shape, if (enabled) GlassLevel.Card else GlassLevel.Disabled),
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = Color.Transparent, contentColor = p.primary,
            disabledContainerColor = Color.Transparent, disabledContentColor = p.onSurfaceVariant.copy(alpha = .60f),
        ),
        content = content,
    )
}

/** A selected tile has stronger tint and depth than the surrounding choices. */
@Composable
internal fun GlassChoice(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    role: Role = Role.Checkbox,
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    minHeight: androidx.compose.ui.unit.Dp = 48.dp,
    content: @Composable () -> Unit,
) {
    val p = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val tint = if (selected) p.primaryContainer else p.surface
    val level = when { !enabled -> GlassLevel.Disabled; selected -> GlassLevel.Active; else -> GlassLevel.Quiet }
    Box(
        modifier = modifier.heightIn(min = minHeight)
            .glassMaterial(tint, shape, level)
            .clip(shape)
            .selectable(selected = selected, enabled = enabled, role = role, onClick = onClick)
            .padding(contentPadding),
        contentAlignment = Alignment.Center,
    ) {
        val foreground = if (selected) p.onPrimaryContainer else p.primary
        CompositionLocalProvider(LocalContentColor provides (if (enabled) foreground else p.onSurfaceVariant.copy(alpha = .48f))) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge, content)
        }
    }
}

@Composable
internal fun GlassFilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true) = GlassChoice(selected, onClick, modifier, enabled, content = label)

@Composable
internal fun GlassMenuItem(text: @Composable () -> Unit, onClick: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true) {
    val p = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp).heightIn(min = 48.dp)
            .glassMaterial(p.surface, shape, if (enabled) GlassLevel.Card else GlassLevel.Disabled)
            .clip(shape).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides p.onSurface) {
            ProvideTextStyle(MaterialTheme.typography.bodyMedium, text)
        }
    }
}
