package de.ernaehrung.demo.ui.c09.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Use this as the scroll container for a screen with one column of content. */
@Composable
fun PrototypeScreen(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            content()
        }
    }
}

@Composable
fun SectionHeading(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (actionLabel != null && onAction != null) {
            GlassTextButton(
                onClick = onAction,
                modifier = Modifier.widthIn(max = 152.dp).heightIn(min = 48.dp),
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
fun PrototypeCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    tone: CardTone = CardTone.Default,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = tone.colors()
    val colors = CardDefaults.cardColors(
        containerColor = Color.Transparent,
        contentColor = palette.content,
    )
    val shape = MaterialTheme.shapes.large
    val level = when (tone) {
        CardTone.Default -> GlassLevel.Card
        CardTone.Highlight -> GlassLevel.Active
        CardTone.Subtle -> GlassLevel.Quiet
        CardTone.Warning -> GlassLevel.Important
    }
    val material = modifier.fillMaxWidth().glassMaterial(palette.container, shape, level)
    val cardContent: @Composable ColumnScope.() -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
    if (onClick == null) {
        Card(
            modifier = material,
            shape = shape,
            colors = colors,
            content = cardContent,
        )
    } else {
        Card(
            onClick = onClick,
            modifier = material.heightIn(min = 48.dp),
            shape = shape,
            colors = colors,
            content = cardContent,
        )
    }
}

@Composable
fun PrototypeRow(
    title: String,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val interaction = if (onClick == null) {
        Modifier
    } else {
        Modifier.glassMaterial(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.medium, GlassLevel.Quiet)
            .clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onClick)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(interaction)
            .padding(horizontal = if (onClick != null) 10.dp else 0.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing?.invoke()
    }
}

/** The glyph repeats the adjacent text label and stays out of the accessibility tree. */
@Composable
fun IconTile(
    glyph: String,
    modifier: Modifier = Modifier,
    tone: StatusTone = StatusTone.Neutral,
) {
    val palette = tone.colors()
    Box(
        modifier = modifier
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
            .glassMaterial(palette.container, MaterialTheme.shapes.small, GlassLevel.Quiet)
            .padding(8.dp)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, style = MaterialTheme.typography.titleLarge, color = palette.content)
    }
}

@Composable
fun StatusChip(
    label: String,
    tone: StatusTone = StatusTone.Neutral,
    modifier: Modifier = Modifier,
) {
    val palette = tone.colors()
    Row(
        modifier = modifier.glassMaterial(palette.container, CircleShape, GlassLevel.Quiet)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).background(palette.content, CircleShape))
        Text(label, style = MaterialTheme.typography.labelMedium, color = palette.content)
    }
}

@Composable
fun PrimaryAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    GlassButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled) {
        Text(label)
    }
}

@Composable
fun SecondaryAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    GlassOutlinedButton(onClick = onClick, modifier = modifier.heightIn(min = 48.dp), enabled = enabled) {
        Text(label)
    }
}

@Composable
fun FeedbackBanner(
    message: String,
    tone: StatusTone = StatusTone.Positive,
    modifier: Modifier = Modifier,
) {
    val palette = tone.colors()
    val symbol = when (tone) {
        StatusTone.Neutral -> "i"
        StatusTone.Positive -> "✓"
        StatusTone.Attention, StatusTone.Critical -> "!"
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .glassMaterial(palette.container, MaterialTheme.shapes.medium, GlassLevel.Important)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = symbol,
            modifier = Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.titleMedium,
            color = palette.content,
        )
        Text(message, style = MaterialTheme.typography.bodyMedium, color = palette.content)
    }
}

@Composable
fun EmptyState(
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    StateCard(title, message, actionLabel, onAction, StatusTone.Neutral, glyph = "–")
}

@Composable
fun ErrorState(
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    StateCard(title, message, actionLabel, onAction, StatusTone.Critical, glyph = "!")
}

@Composable
private fun StateCard(
    title: String,
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    tone: StatusTone,
    glyph: String,
) {
    val modifier = if (tone == StatusTone.Critical) {
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    } else {
        Modifier
    }
    PrototypeCard(modifier = modifier) {
        IconTile(glyph = glyph, tone = tone)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (actionLabel != null && onAction != null) {
            SecondaryAction(label = actionLabel, onClick = onAction)
        }
    }
}

@Composable
fun PrototypeDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "Abbrechen",
) {
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { PrimaryAction(label = confirmLabel, onClick = onConfirm) },
        dismissButton = {
            GlassTextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(dismissLabel)
            }
        },
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surface,
    )
}
