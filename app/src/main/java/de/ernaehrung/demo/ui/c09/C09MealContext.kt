package de.ernaehrung.demo.ui.c09

/** A plan entry’s exact requested date and milli-portions; not a booking. */
data class C09MealContext(val day: String, val portions: Long = 1000L, val productVersionId: String? = null)
