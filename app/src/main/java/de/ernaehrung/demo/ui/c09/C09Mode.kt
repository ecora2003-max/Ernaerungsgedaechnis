package de.ernaehrung.demo.ui.c09

import androidx.compose.runtime.staticCompositionLocalOf

/** Opt-in isolated candidate; default production and legacy tests remain unchanged. */
internal val LocalC09Enabled = staticCompositionLocalOf { false }

/** A plan entry's exact requested date and milli-portions; not a booking. */
data class C09MealContext(val day: String, val portions: Long = 1000L, val productVersionId: String? = null)
