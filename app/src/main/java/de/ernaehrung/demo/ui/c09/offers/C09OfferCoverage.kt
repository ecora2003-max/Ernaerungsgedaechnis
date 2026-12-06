package de.ernaehrung.demo.ui.c09.offers

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import de.ernaehrung.demo.data.local.Amounts
import de.ernaehrung.demo.data.local.ShoppingLine
import de.ernaehrung.demo.data.local.ShoppingReport
import de.ernaehrung.demo.ui.LiveOffersUiState
import de.ernaehrung.demo.ui.Panel
import de.ernaehrung.demo.ui.Section

@Composable
internal fun C09OfferCoverage(state: LiveOffersUiState, report: ShoppingReport?, requestedId: String?, line: ShoppingLine?) {
    Panel(Modifier.testTag("c09_offer_coverage")) {
        Section(line?.need?.name ?: "Angebote für den Einkaufsbedarf", report?.let { "Geplanter Einkauf am ${it.scope.purchaseOn}" })
        if (line != null) {
            val need = line.need
            Text(when {
                need.knownMissing <= 0 -> "Fehlmenge ungeklärt"
                need.unknownRequirements > 0 -> "${Amounts.format(need.knownMissing)} ${need.unit.label} fehlen · weitere Menge offen"
                else -> "${Amounts.format(need.knownMissing)} ${need.unit.label} fehlen"
            })
            Text("Der Artikelname filtert nur geladene Angebote auf diesem Gerät.")
        } else if (requestedId != null && report != null) Text("Dieser Artikel gehört nicht mehr zum angezeigten Planbedarf.")
        val batch = state.result?.batch
        if (!state.busy && batch != null && batch.scope == state.scope) {
            val scope = batch.scope
            Text("${scope.retailer.title} · ${scope.storeId ?: scope.regionId ?: scope.deliveryAreaId ?: "Geltungsbereich ungeklärt"} · ${scope.purchaseOn}")
            Text("${batch.offers.size} geladene Angebote · Stand ${batch.fetchedAt}")
        }
        if (report != null && report.items.isNotEmpty() && !state.busy) {
            val calculated = state.needPreviews.filter { it.report == report && it.usesOnly(state.reviewedOffers) }
                .map { it.line.need.versionId }.distinct().size
            Text("$calculated von ${report.items.size} Planpositionen mit geprüftem Angebot in der aktuellen Vorschau")
            if (report.hasUnresolvedPlanRequirements) Text("Weitere Planmengen sind ungeklärt.")
        }
    }
}
