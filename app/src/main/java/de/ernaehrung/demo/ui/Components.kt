package de.ernaehrung.demo.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.ernaehrung.demo.ui.c09.design.*

/** Shared glass surface with a single click target. */
@Composable
private fun SharedSurface(
    modifier: Modifier = Modifier,
    color: Color,
    shape: Shape,
    level: GlassLevel,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {

    val material = modifier.glassMaterial(c09Tint(color), shape, level)
    val ink = MaterialTheme.colorScheme.onSurface
    if (onClick == null) {
        Surface(modifier = material, shape = shape, color = Color.Transparent, contentColor = ink, content = content)
    } else {
        Surface(onClick = onClick, modifier = material, shape = shape, color = Color.Transparent, contentColor = ink, content = content)
    }
}

@Composable
private fun c09Tint(color: Color): Color {
    val palette = MaterialTheme.colorScheme
    return when (color.copy(alpha = 1f)) {
        Color.White -> palette.surface
        Sage -> palette.primaryContainer
        Amber -> palette.tertiaryContainer
        Warm -> palette.surfaceContainer
        else -> color
    }
}

private val accentInk: Color
    @Composable get() = MaterialTheme.colorScheme.primary
private val secondaryInk: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
private fun headingSemantics(): Modifier =
    Modifier.semantics { heading() }

@Composable fun Heading(title:String,subtitle:String?=null,eyebrow:String?=null) {Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
    eyebrow?.let{Text(it.uppercase(),style=MaterialTheme.typography.labelSmall,color=accentInk,letterSpacing=1.sp)}
    Text(title,modifier=headingSemantics(),style=MaterialTheme.typography.headlineLarge)
    subtitle?.let{Text(it,style=MaterialTheme.typography.bodyMedium,color=secondaryInk)}
}}
@Composable fun Panel(modifier:Modifier=Modifier,color:Color=Color.White,content:@Composable ColumnScope.()->Unit) {
    val level = when (color.copy(alpha = 1f)) {
        Amber -> GlassLevel.Important
        Sage -> GlassLevel.Active
        else -> GlassLevel.Card
    }
    SharedSurface(modifier.fillMaxWidth(), color, MaterialTheme.shapes.large, level) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
    }
}
@Composable fun Section(title:String,subtitle:String?=null) {Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
    Text(title,modifier=headingSemantics(),style=MaterialTheme.typography.titleLarge);subtitle?.let{Text(it,style=MaterialTheme.typography.bodyMedium,color=secondaryInk)}
}}
@Composable fun Badge(text:String,color:Color=Sage) {SharedSurface(color=color,shape=CircleShape,level=GlassLevel.Quiet){
    val foreground = when (color.copy(alpha = 1f)) {
        Sage -> MaterialTheme.colorScheme.onPrimaryContainer
        Amber -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(6.dp).background(foreground, CircleShape))
        Text(text, style = MaterialTheme.typography.labelMedium, color = foreground)
    }
}}
@Composable fun Hint(text:String,color:Color=Amber) {SharedSurface(color=color,shape=MaterialTheme.shapes.medium,level=GlassLevel.Important){
    Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Icon(Icons.Outlined.Info,null,Modifier.size(18.dp),tint=secondaryInk);Text(text,style=MaterialTheme.typography.bodyMedium)
    }
}}
@Composable fun Action(label:String,secondary:Boolean=false,tag:String=label,onClick:()->Unit) {
    val m=Modifier.fillMaxWidth().heightIn(min=50.dp).testTag(tag)
    if (secondary) GlassOutlinedButton(onClick, m) { Text(label) }
    else GlassButton(onClick, m) { Text(label) }
}
@Composable fun Link(title:String,detail:String,icon:ImageVector,color:Color=Sage,tag:String=title,onClick:()->Unit) {
    SharedSurface(Modifier.fillMaxWidth().testTag(tag), Color.White, MaterialTheme.shapes.medium, GlassLevel.Card, onClick = onClick) {
        Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            SharedSurface(color=color,shape=MaterialTheme.shapes.small,level=GlassLevel.Quiet){Icon(icon,null,Modifier.padding(12.dp).size(22.dp),tint=accentInk)}
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(title,style=MaterialTheme.typography.titleMedium);Text(detail,style=MaterialTheme.typography.bodyMedium,color=secondaryInk)
            }
            Icon(Icons.Outlined.ChevronRight,null,Modifier.size(18.dp),tint=secondaryInk)
        }
    }
}
@Composable fun Metric(value:String,label:String,modifier:Modifier=Modifier,foot:String?=null){Column(modifier,verticalArrangement=Arrangement.spacedBy(4.dp)){
    Text(value,style=MaterialTheme.typography.headlineMedium,color=accentInk);Text(label,style=MaterialTheme.typography.bodyMedium)
    foot?.let{Text(it,style=MaterialTheme.typography.labelSmall,color=secondaryInk)}
}}
@Composable fun KV(label:String,value:String,bold:Boolean=false){
    val stack=LocalConfiguration.current.screenWidthDp<340 && LocalDensity.current.fontScale>1.1f
    if(stack)Column(verticalArrangement=Arrangement.spacedBy(3.dp)){
        Text(label,style=MaterialTheme.typography.bodyMedium,color=secondaryInk);Text(value,style=MaterialTheme.typography.bodyMedium,fontWeight=if(bold)FontWeight.SemiBold else FontWeight.Normal)
    } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium,color=secondaryInk)
        Text(value,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium,fontWeight=if(bold)FontWeight.SemiBold else FontWeight.Normal)
    }
}
@Composable fun Choices(options:List<String>,selected:String,onSelect:(String)->Unit){
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            GlassChoice(selected = selected == option, onClick = { onSelect(option) }, role = Role.RadioButton) { Text(option) }
        }
    }
}
@Composable fun Fold(title:String,openRequest:String?=null,content:@Composable ColumnScope.()->Unit){var open by remember{mutableStateOf(false)}
    // A deliberate new handoff request expands the form; recomposition alone does not.
    LaunchedEffect(openRequest) { if (openRequest != null) open = true }
    Panel{
        val expansion = Modifier.semantics { stateDescription = if (open) "Geöffnet" else "Geschlossen" }
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).then(expansion).clickable{open=!open},verticalAlignment=Alignment.CenterVertically){
            Text(title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium);Icon(if(open)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,if(open)"Zuklappen" else "Aufklappen")
        };if(open)content()
    }
}
@Composable fun Field(label:String,text:String,onChange:(String)->Unit,placeholder:String="",modifier:Modifier=Modifier){
    val shape = MaterialTheme.shapes.medium
    OutlinedTextField(text, onChange, modifier.fillMaxWidth().glassMaterial(MaterialTheme.colorScheme.surface, shape, GlassLevel.Quiet),
        label = { Text(label) }, placeholder = { Text(placeholder) }, singleLine = true, shape = shape)
}
@Composable fun Picker(label:String,options:List<String>,selected:String,onSelect:(String)->Unit){var open by remember{mutableStateOf(false)}
    Box {
        GlassOutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(selected, style = MaterialTheme.typography.bodyLarge)
            }
            Icon(Icons.Outlined.ExpandMore, null)
        }
        GlassDropdownMenu(open, { open = false }) {
            options.forEach { option ->
                GlassMenuItem(text = { Text(option) }, onClick = { onSelect(option); open = false })
            }
        }
    }
}
/** Bounded form dialog: fixed viewport and a scrolling body avoid intrinsic-height loops. */
