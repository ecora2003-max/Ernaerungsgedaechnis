package de.ernaehrung.demo.ui

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import de.ernaehrung.demo.ui.c09.design.C09Theme

val Forest=Color(0xFF174E38)
val Sage=Color(0xFFE9EFDE)
val Ink=Color(0xFF203D31)
val Muted=Color(0xFF5C6B63)
val Warm=Color(0xFFF7F8F2)
val Line=Color(0xFFDEE4D7)
val Blue=Color(0xFFE9F0F8)
val Purple=Color(0xFFEFEAF8)
val Amber=Color(0xFFFFF2D9)

@Composable fun DemoTheme(content: @Composable () -> Unit) {
    C09Theme(content)
}
