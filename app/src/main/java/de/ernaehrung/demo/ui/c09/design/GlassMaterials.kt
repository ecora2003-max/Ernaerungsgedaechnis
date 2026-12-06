package de.ernaehrung.demo.ui.c09.design

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

/** The palette lives in NutritionTheme; this layer changes material, not its hue. */
internal enum class GlassLevel(val opacity: Float, val lift: Dp) {
    Disabled(0.28f, 0.dp),
    Quiet(0.40f, 1.dp),
    Card(0.55f, 2.dp),
    Active(0.72f, 3.dp),
    Important(0.76f, 3.dp),
    Primary(0.83f, 3.dp), // White labels need a darker, high-contrast forest tint.
    Floating(0.87f, 6.dp),
}

@Composable
internal fun Modifier.glassMaterial(
    tint: Color,
    shape: Shape,
    level: GlassLevel = GlassLevel.Card,
): Modifier {
    val palette = MaterialTheme.colorScheme
    val fallback = Build.VERSION.SDK_INT < 31
    val opacity = if (fallback) (level.opacity + 0.07f).coerceAtMost(0.94f) else level.opacity
    val fill = Brush.verticalGradient(
        listOf(tint.copy(alpha = (opacity + 0.06f).coerceAtMost(0.97f)), tint.copy(alpha = opacity))
    )
    val rim = Brush.verticalGradient(
        listOf(palette.surfaceContainerLowest.copy(alpha = 0.56f + opacity * 0.36f),
            palette.outlineVariant.copy(alpha = 0.30f + opacity * 0.22f), palette.outline.copy(alpha = 0.10f + opacity * 0.10f))
    )
    return this
        .shadow(level.lift, shape, clip = false, ambientColor = palette.primary.copy(alpha = 0.14f),
            spotColor = palette.primary.copy(alpha = 0.18f))
        .background(fill, shape)
        .border(BorderStroke(1.dp, rim), shape)
}

/** Fixed, soft tonal light using exactly the existing cream/sage/sand palette. */
@Composable
private fun Modifier.ambientGlass(): Modifier {
    val palette = MaterialTheme.colorScheme
    return drawWithCache {
        val sage = Brush.radialGradient(
            listOf(palette.primaryContainer.copy(alpha = 0.83f), Color.Transparent),
            center = Offset(size.width * 0.04f, size.height * 0.16f),
            radius = size.height * 0.64f
        )
        val sand = Brush.radialGradient(
            listOf(palette.tertiaryContainer.copy(alpha = 0.65f), Color.Transparent),
            center = Offset(size.width * 0.98f, size.height * 0.49f),
            radius = size.height * 0.55f
        )
        val green = Brush.radialGradient(
            listOf(palette.secondaryContainer.copy(alpha = 0.78f), Color.Transparent),
            center = Offset(size.width * 0.36f, size.height * 1.02f),
            radius = size.height * 0.54f
        )
        onDrawBehind {
            drawRect(palette.background)
            drawRect(sage)
            drawRect(sand)
            drawRect(green)
        }
    }
}

private enum class GlassOverlay(val radiusDp: Int) {
    ContextMenu(2), Modal(8), Screen(0)
}
private data class GlassLayer(
    val id: Any,
    val overlay: GlassOverlay,
    val render: (@Composable () -> Unit)? = null,
    val back: (() -> Unit)? = null,
)

@Stable
private class GlassStack {
    val layers = mutableStateListOf<GlassLayer>()
}

private fun List<GlassLayer>.coverRadius(): Int = maxOfOrNull { it.overlay.radiusDp } ?: 0

private val LocalGlassStack = staticCompositionLocalOf<GlassStack?> { null }
internal val GlassDepthKey = SemanticsPropertyKey<Int>("GlassModalDepth")
private var SemanticsPropertyReceiver.glassDepth by GlassDepthKey
internal val GlassBlurKey = SemanticsPropertyKey<Int>("GlassBackgroundBlurDp")
private var SemanticsPropertyReceiver.glassBlur by GlassBlurKey

@Composable
internal fun C09Scene(content: @Composable () -> Unit) {
    val stack = remember { GlassStack() }
    CompositionLocalProvider(LocalGlassStack provides stack) {
        Box(Modifier.fillMaxSize().ambientGlass()) {
            // The one measured activity surface owns the app and every floating
            // layer. No independent full-height Dialog window can shift a sheet
            // under the navigation bar. Native, centred date pickers stay modal.
            val layers = stack.layers.toList()
            val depth = layers.size
            val radius = layers.coverRadius()
            val covered = layers.any { it.render != null }
            Box(
                Modifier.fillMaxSize().testTag("glass-scene").semantics {
                    glassDepth = depth
                    glassBlur = if (Build.VERSION.SDK_INT >= 31) radius else 0
                }.behindGlass(radius).then(if (covered) Modifier.clearAndSetSemantics {} else Modifier),
            ) { content() }
            layers.forEachIndexed { index, layer ->
                layer.render?.let { render ->
                    key(layer.id) {
                        val above = layers.drop(index + 1)
                        Box(Modifier.matchParentSize().behindGlass(above.coverRadius())
                            .then(if (above.any { it.render != null }) Modifier.clearAndSetSemantics {} else Modifier)) {
                            BackHandler(enabled = above.isEmpty()) { layer.back?.invoke() }
                            render()
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.behindGlass(radiusDp: Int): Modifier =
    if (radiusDp > 0 && Build.VERSION.SDK_INT >= 31) {
        blur(radiusDp.dp, edgeTreatment = BlurredEdgeTreatment.Rectangle)
    } else this

/** Native dialogs remain modal and accessible. Only obscured layers are blurred.
 * Registration is scoped to composition, including nested calendar dialogs.
 */
@Composable
private fun rememberCoveredLayer(overlay: GlassOverlay = GlassOverlay.Modal): Int {
    val stack = LocalGlassStack.current ?: return 0
    val layer = remember(overlay) { GlassLayer(Any(), overlay) }
    DisposableEffect(stack, layer) {
        stack.layers.add(layer)
        onDispose { stack.layers.remove(layer) }
    }
    val index = stack.layers.indexOf(layer)
    return if (index >= 0) stack.layers.drop(index + 1).coverRadius() else 0
}

/**
 * Register a foreground surface in the current activity's measured layer stack.
 * The originating composition locals (nav entry lifecycle, saveable state,
 * busy/error providers, theme, etc.) travel with the content.
 */
@OptIn(ExperimentalComposeRuntimeApi::class)
@Composable
internal fun EGSceneOverlay(onBack: () -> Unit, fullScreen: Boolean = false, content: @Composable () -> Unit) {
    val stack = LocalGlassStack.current
    if (stack == null) {
        // Compatibility for previews/standalone callers outside the EG scene.
        GlassDialog(onBack, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Box(Modifier.fillMaxSize()) { content() }
        }
        return
    }
    val latest = rememberUpdatedState(content)
    val context = rememberUpdatedState(currentCompositionLocalContext)
    val back = rememberUpdatedState(onBack)
    val layer = remember(stack, fullScreen) {
        GlassLayer(Any(), if (fullScreen) GlassOverlay.Screen else GlassOverlay.Modal,
            render = { CompositionLocalProvider(context.value) { latest.value.invoke() } },
            back = { back.value.invoke() })
    }
    DisposableEffect(stack, layer) {
        stack.layers.add(layer)
        onDispose { stack.layers.remove(layer) }
    }
}

@Composable
private fun GlassDialogDim() {
    val provider = LocalView.current.parent as? DialogWindowProvider
    // Keep an ordinary native dim as fallback on older Android. On API 31+ the
    // actual Compose content layer behind the window is blurred separately.
    DisposableEffect(provider) {
        val window = provider?.window
        val initial = window?.attributes?.dimAmount
        window?.setDimAmount(if (Build.VERSION.SDK_INT >= 31) 0.13f else 0.37f)
        onDispose { if (initial != null) window?.setDimAmount(initial) }
    }
}

@Composable
internal fun GlassDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties,
    content: @Composable () -> Unit,
) {
    val covered = rememberCoveredLayer()
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        GlassDialogDim()
        Box(Modifier.behindGlass(covered)) { content() }
    }
}

@Composable
internal fun GlassAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.extraLarge,
    containerColor: Color = MaterialTheme.colorScheme.surface,
) {
    val covered = rememberCoveredLayer()
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = Modifier.behindGlass(covered),
        confirmButton = { GlassDialogDim(); confirmButton() },
        dismissButton = dismissButton,
        title = title,
        text = text,
        shape = shape,
        containerColor = containerColor.copy(alpha = if (Build.VERSION.SDK_INT >= 31) 0.94f else 0.97f),
        tonalElevation = 0.dp,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlassDatePickerDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val covered = rememberCoveredLayer()
    DatePickerDialog(
        onDismissRequest = onDismissRequest,
        modifier = Modifier.behindGlass(covered),
        confirmButton = { GlassDialogDim(); confirmButton() },
        dismissButton = dismissButton,
        colors = DatePickerDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = if (Build.VERSION.SDK_INT >= 31) 0.96f else 0.98f)
        ),
        tonalElevation = 0.dp,
        shape = MaterialTheme.shapes.extraLarge,
        content = content,
    )
}

/** Menus are a small independent glass bubble, with the current task below it. */
@Composable
internal fun GlassDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (expanded) rememberCoveredLayer(GlassOverlay.ContextMenu)
    val palette = MaterialTheme.colorScheme
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        shape = MaterialTheme.shapes.large,
        containerColor = palette.surface.copy(alpha = if (Build.VERSION.SDK_INT >= 31) 0.91f else 0.96f),
        tonalElevation = 0.dp,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, palette.outlineVariant),
        content = content,
    )
}
