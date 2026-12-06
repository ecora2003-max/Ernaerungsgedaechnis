package de.ernaehrung.demo.ui.c09.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.DialogProperties

// Finder-local palette from the approved cream/sage/forest reference.
internal val C12Ink = Color(0xFF102117)
internal val C12Forest = Color(0xFF163F21)
internal val C12Sage = Color(0xFFD4E5BC)
internal val C12Muted = Color(0xFF445347)
internal val C12Cream = Color(0xFFF7F8F0)
internal val C12Background = Brush.linearGradient(listOf(Color(0xFFF7F6ED), Color(0xFFE6ECD8), Color(0xFFF5F4EB)))

internal fun Modifier.c12Glass(
    tint: Color = C12Cream, shape: Shape = RoundedCornerShape(18.dp), raised: Boolean = true,
    opacity: Float = .70f
): Modifier = this
    .then(if (raised) Modifier.shadow(1.dp, shape, clip = false) else Modifier)
    .clip(shape)
    .background(Brush.verticalGradient(listOf(tint.copy(alpha = (opacity + .05f).coerceAtMost(1f)), tint.copy(alpha = opacity))), shape)
    .border(1.dp, Color.White.copy(alpha = .92f), shape)

internal class C12FinderChrome {
    var header by mutableStateOf<(@Composable () -> Unit)?>(null)
    var footer by mutableStateOf<(@Composable () -> Unit)?>(null)
    var status by mutableStateOf<(@Composable () -> Unit)?>(null)
    var scrollToLatest by mutableIntStateOf(0)
    fun revealLatest() { scrollToLatest++ }
}
internal val LocalC12FinderChrome = staticCompositionLocalOf<C12FinderChrome?> { null }

/** Register chrome once. The stable lambda reads updated content; the host places
 * it outside the scroll container, preserving the actual controls and tags. */
@Composable
internal fun C12FinderSlot(header: Boolean, content: @Composable () -> Unit) {
    val host = LocalC12FinderChrome.current
    if (host == null) {
        content()
    } else {
        val latest = rememberUpdatedState(content)
        DisposableEffect(host, header) {
            val slot: @Composable () -> Unit = { latest.value.invoke() }
            if (header) host.header = slot else host.footer = slot
            onDispose {
                if (header && host.header === slot) host.header = null
                if (!header && host.footer === slot) host.footer = null
            }
        }
    }
}

@Composable
internal fun C12ChatStatusSlot(content: @Composable () -> Unit) {
    val host = LocalC12FinderChrome.current
    if (host == null) content() else {
        val latest = rememberUpdatedState(content)
        DisposableEffect(host) {
            val slot: @Composable () -> Unit = { latest.value.invoke() }
            host.status = slot
            onDispose { if (host.status === slot) host.status = null }
        }
    }
}

@Composable
internal fun C12FinderFrame(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val chrome = remember { C12FinderChrome() }
    val scroll = rememberScrollState()
    LaunchedEffect(chrome.scrollToLatest) {
        if (chrome.scrollToLatest > 0) {
            withFrameNanos { }
            scroll.animateScrollTo(scroll.maxValue)
        }
    }
    CompositionLocalProvider(LocalC12FinderChrome provides chrome) {
        Box(modifier, contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                chrome.header?.let { it() }
                chrome.status?.let { it() }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                chrome.footer?.let { it() }
            }
        }
    }
}

/** Settings and review stay secondary, on the same translucent modal system. */
@Composable
internal fun C12FinderDialog(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    EGFloatingSheet(title, onClose, content = content)
}

@Composable
internal fun C12PrimaryButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 42.dp), enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(containerColor = C12Forest, contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** One shared floating pill, with only the selected destination tinted. */
@Composable
internal fun C12FinderNavigation(tabs: List<C09NavItem>, onSelect: (String) -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 11.dp, vertical = 6.dp)
        .c12Glass(shape = RoundedCornerShape(29.dp), opacity = .84f).padding(5.dp)) {
        val width = maxOf(maxWidth, (58.dp * fontScale.coerceAtLeast(1f)) * tabs.size)
        Row(Modifier.horizontalScroll(rememberScrollState()).width(width), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            tabs.forEach { tab ->
                Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                    .background(if (tab.selected) C12Sage else Color.Transparent)
                    .testTag(tab.tag).selectable(tab.selected, role = Role.Tab) { onSelect(tab.id) }
                    .heightIn(min = 60.dp).padding(horizontal = 2.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(tab.icon, null, Modifier.size(24.dp), tint = C12Ink)
                    Text(tab.label, fontSize = 11.sp, color = C12Ink,
                        fontWeight = if (tab.selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}
