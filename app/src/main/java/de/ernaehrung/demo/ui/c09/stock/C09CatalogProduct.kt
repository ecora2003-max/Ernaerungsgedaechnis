package de.ernaehrung.demo.ui.c09.stock

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.*
import java.math.BigDecimal

@Composable
internal fun C09CatalogProduct(row: CatalogRow, batches: List<BatchRow>, onFindRecipe: ((String) -> Unit)?) {
    val version = row.version
    val lots = batches.filter { it.batch.versionId == version.id }
    val physical = if (lots.all { it.unit == version.baseUnit && it.stockAmount >= 0 }) {
        "${stockAmount(lots.sumOf { it.stockAmount.toBigInteger() })} ${version.baseUnit.label}"
    } else "Ungeklärt"
    Panel(Modifier.testTag("c09_catalog_${version.id}")) {
        Section(version.name, listOfNotNull(version.brand, "Version ${version.revision}").joinToString(" · "))
        KV("Vorrat dieser Fassung", physical, true)
        version.packageAmount?.let { KV("Packungsinhalt", "${Amounts.format(it)} ${version.baseUnit.label}") }
        if (onFindRecipe != null) Action("Rezept mit diesem Produkt finden", true, "c09_catalog_recipe_${version.id}") { onFindRecipe(version.id) }
        Fold("Produktdetails · ${version.name}") {
            KV("Produktbarcode", version.barcode ?: "Unbekannt")
            KV("Qualität / Quelle", "${version.quality.label} / ${version.source.label}")
            KV("Nährwertbasis", "${Amounts.format(version.nutritionBasis)} ${version.baseUnit.label}")
            Nutrient.entries.forEach { nutrient ->
                val value = version.nutrient(nutrient)?.takeIf { it.isFinite() && it >= 0 }?.let {
                    "${BigDecimal.valueOf(it).stripTrailingZeros().toPlainString().replace('.', ',')} ${nutrient.unit}"
                }
                KV(nutrient.label, value ?: "Unbekannt")
            }
            KV("Zutaten laut Quelle", version.ingredients ?: "Unbekannt")
            KV("Allergene laut Quelle", version.allergens ?: "Unbekannt")
            Text("Produkt ${version.productId}\nVersion ${version.id}", style = MaterialTheme.typography.labelSmall)
            if (lots.isNotEmpty()) {
                Text("Chargen dieser Fassung", style = MaterialTheme.typography.titleMedium)
                lots.forEach { lot -> KV("${lot.locationName} · ${lot.batch.id.take(8)}", "${Amounts.format(lot.stockAmount)} ${lot.unit.label}") }
            }
        }
    }
}
