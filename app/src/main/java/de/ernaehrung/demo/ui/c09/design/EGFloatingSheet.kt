package de.ernaehrung.demo.ui.c09.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private class EGFooterSlot {
    val entries = mutableStateListOf<@Composable () -> Unit>()
}
private val LocalEGFooter = staticCompositionLocalOf<EGFooterSlot?> { null }

/** Move a form's primary action out of the scroller without duplicating form state. */
@Composable
internal fun EGSheetFooter(content: @Composable () -> Unit) {
    val slot = LocalEGFooter.current
    if (slot == null) {
        content()
        return
    }
    val latest = rememberUpdatedState(content)
    val entry: @Composable () -> Unit = remember(slot) { { latest.value.invoke() } }
    DisposableEffect(slot, entry) {
        slot.entries.add(entry)
        onDispose { slot.entries.remove(entry) }
    }
}

/**
 * Shared floating sheet. Its bounds are the activity's actual safe drawing area
 * (including IME), not an estimated screenHeightDp or a native dialog gravity.
 * All four edges float; only the centre scrolls. A permanent 18dp strip below
 * the sheet remains free in addition to the system navigation inset.
 */
@Composable
internal fun EGFloatingSheet(
    title: String,
    close: () -> Unit,
    modifier: Modifier = Modifier,
    canClose: Boolean = true,
    onBack: (() -> Unit)? = null,
    scrollBody: Boolean = true,
    leadingIcon: ImageVector? = null,
    status: @Composable ColumnScope.() -> Unit = {},
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val focus = LocalFocusManager.current
    fun dismiss(action: () -> Unit) {
        if (canClose) { focus.clearFocus(); action() }
    }
    EGSceneOverlay(onBack = { dismiss(onBack ?: close) }) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize()
                .background(Color(0xFF20341B).copy(alpha = .14f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { dismiss(close) }
                .clearAndSetSemantics {})
            BoxWithConstraints(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime))
                    .padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 18.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                val available = maxHeight
                val compact = available < 320.dp
                val panelPadding = if (compact) 10.dp else 16.dp
                val spacing = if (compact) 6.dp else 10.dp
                val shape = RoundedCornerShape(28.dp)
                val footerSlot = remember { EGFooterSlot() }
                var entered by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { entered = true }
                AnimatedVisibility(
                    visible = entered,
                    modifier = Modifier.widthIn(max = 550.dp).fillMaxWidth().align(Alignment.BottomCenter),
                    enter = fadeIn(),
                ) {
                    CompositionLocalProvider(LocalEGFooter provides footerSlot) {
                        Column(
                            modifier.fillMaxWidth().heightIn(max = available)
                                .shadow(8.dp, shape, clip = false)
                                .c12Glass(C12Cream, shape, raised = false, opacity = .96f)
                                // Consume the panel's own touch hit area. The other
                                // sibling (scrim) remains the outside dismiss target.
                                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                                .testTag("eg_floating_sheet").semantics { paneTitle = title }.padding(panelPadding),
                            verticalArrangement = Arrangement.spacedBy(spacing),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                if (onBack != null) IconButton({ dismiss(onBack) }, enabled = canClose) {
                                    Icon(Icons.Outlined.ChevronLeft, "Zurück", tint = C12Forest)
                                }
                                if (leadingIcon != null) {
                                    Icon(leadingIcon, null, Modifier.size(28.dp), tint = C12Forest)
                                    Spacer(Modifier.width(10.dp))
                                }
                                Text(title, Modifier.weight(1f), fontSize = if (compact) 19.sp else 21.sp,
                                    fontWeight = FontWeight.Bold, color = C12Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                IconButton({ dismiss(close) }, enabled = canClose) {
                                    Icon(Icons.Outlined.Close, "Schließen", tint = C12Ink)
                                }
                            }
                            // Status belongs to the bounded scroll body: a long error must never
                            // steal the space reserved for the confirmation button.
                            val body = Modifier.weight(1f, fill = false).fillMaxWidth()
                            Column(
                                if (scrollBody) body.testTag("eg_sheet_body").verticalScroll(rememberScrollState()).padding(vertical = 2.dp) else body.testTag("eg_sheet_body"),
                                verticalArrangement = Arrangement.spacedBy(spacing),
                            ) { status(); content() }
                            if (footer != null || footerSlot.entries.isNotEmpty()) {
                                Column(Modifier.fillMaxWidth().testTag("eg_sheet_footer")
                                    .heightIn(max = available * (if (compact) .55f else .40f))
                                    .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    footer?.invoke(this)
                                    footerSlot.entries.forEach { entry -> key(entry) { entry() } }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
