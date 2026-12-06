package de.ernaehrung.demo.ui.c09.data

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.ui.c09.design.glassMaterial

@Composable
internal fun DataRecordCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.glassMaterial(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.large), content = content)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DataChoiceRow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}
