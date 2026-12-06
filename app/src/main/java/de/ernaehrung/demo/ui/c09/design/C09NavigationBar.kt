package de.ernaehrung.demo.ui.c09.design

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal data class C09NavItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val selected: Boolean,
    val tag: String,
)

@Composable
internal fun C09TopBar(title: String, onBack: (() -> Unit)? = null) {
    val palette = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(
            Modifier.fillMaxWidth().glassMaterial(palette.tertiaryContainer, RoundedCornerShape(24.dp), GlassLevel.Floating)
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (onBack != null) {
                GlassIconButton(onClick = onBack, modifier = Modifier.testTag("workspace_back")) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Zurück")
                }
            }
            Icon(Icons.Filled.Science, contentDescription = null, modifier = Modifier.size(18.dp), tint = palette.onTertiaryContainer)
            Text(title, style = MaterialTheme.typography.labelMedium, color = palette.onTertiaryContainer)
        }
    }
}

/** Compact back arrow and title from the approved meal finder. */
@Composable
internal fun C11MealFinderTopBar(onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("workspace_back")) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Zurück", tint = C12Ink)
        }
        Text("Mahlzeit finden", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold, color = C12Ink)
    }
}

@Composable
internal fun C09NavigationBar(tabs: List<C09NavItem>, onSelect: (String) -> Unit) {
    val palette = MaterialTheme.colorScheme
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)
        .glassMaterial(palette.surface, CircleShape, GlassLevel.Floating).clip(CircleShape)) {
        // Allow long labels to remain readable with a large system font or a narrow window.
        val minItem = 62.dp * density.fontScale.coerceAtLeast(1f)
        val barWidth = maxOf(maxWidth, minItem * tabs.size)
        val scroll = rememberScrollState()
        val active = tabs.indexOfFirst { it.selected }
        val visibleWidth = maxWidth
        LaunchedEffect(active, visibleWidth, barWidth, density) {
            if (active >= 0 && barWidth > visibleWidth) {
                val itemWidth = with(density) { (barWidth / tabs.size).toPx() }
                val viewport = with(density) { visibleWidth.toPx() }
                val start = active * itemWidth
                val end = start + itemWidth
                when {
                    start < scroll.value -> scroll.scrollTo(start.toInt())
                    end > scroll.value + viewport -> scroll.scrollTo((end - viewport).toInt())
                }
            }
        }
        NavigationBar(
            modifier = Modifier.horizontalScroll(scroll).width(barWidth),
            containerColor = Color.Transparent, tonalElevation = 0.dp,
            windowInsets = WindowInsets(0, 0, 0, 0),
        ) {
            tabs.forEach { tab ->
                NavigationBarItem(
                    selected = tab.selected, onClick = { onSelect(tab.id) },
                    modifier = Modifier.testTag(tab.tag).padding(horizontal = 2.dp, vertical = 5.dp),
                    icon = { Icon(tab.icon, contentDescription = null) },
                    label = { Text(tab.label, fontWeight = if (tab.selected) FontWeight.SemiBold else FontWeight.Medium) },
                    alwaysShowLabel = true,
                    colors = NavigationBarItemDefaults.colors(
                        indicatorColor = palette.primary.copy(alpha = 0.15f),
                        selectedIconColor = palette.primary, selectedTextColor = palette.primary,
                        unselectedIconColor = palette.onSurfaceVariant, unselectedTextColor = palette.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}
