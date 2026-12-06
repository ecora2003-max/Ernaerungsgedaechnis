package de.ernaehrung.demo.ui

/** RAM-only selection for a new plan form. No entry or actual event is created. */
internal data class RecipePlanPrefill(val requestId: String,val recipeVersionId: String,val name: String, val date: String? = null, val portions: Long? = null, val preparedProductVersionId: String? = null)
internal data class RecipePlanHandoffUiState(val request: RecipePlanPrefill? = null,val error: String? = null)
