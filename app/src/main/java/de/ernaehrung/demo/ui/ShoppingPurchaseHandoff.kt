package de.ernaehrung.demo.ui

/** A new, unconfirmed manual purchase, optionally with one interpreted catalog item. */
internal data class ShoppingPurchasePrefill(val requestId: String, val versionId: String?, val name: String)
internal data class ShoppingPurchaseHandoffUiState(val request: ShoppingPurchasePrefill? = null,val error: String? = null)
