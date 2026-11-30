package de.ernaehrung.demo.ui.screens

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ernaehrung.demo.data.local.ShoppingLine
import de.ernaehrung.demo.data.local.ShoppingQuote
import de.ernaehrung.demo.data.local.ShoppingScope
import de.ernaehrung.demo.ui.Field
import de.ernaehrung.demo.ui.Fold
import de.ernaehrung.demo.ui.LocalDataViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException

/** Physical facts apply only to this offer, location and current shopping need. */
@Composable
internal fun ShoppingPackFeasibility(model: LocalDataViewModel, scope: ShoppingScope, line: ShoppingLine, quote: ShoppingQuote) {
    val count = quote.packsForKnownNeed?.takeIf { it > 0 } ?: return
    key(scope, line.need, line.firstNeededOn, line.lastNeededOn, quote) {
        Fold("Lagerplatz und Haltbarkeit dieser Auswahl prüfen") {
            val state by model.storageCapacity.collectAsStateWithLifecycle()
            val snapshot = state.snapshot
            val places = snapshot?.locations.orEmpty().filter { it.confirmed }.sortedBy { it.name }
            var placeId by remember { mutableStateOf("") }
            val place = places.singleOrNull { it.id == placeId }
            val latest = snapshot?.history?.filter { it.locationId == place?.id }?.maxByOrNull { it.revision }
            val free = latest?.let { snapshot.trustedFree(it) }
            Text("Für den bekannten Bedarf werden $count ganze Gebinde geprüft. Der angezeigte Platz ist ein physischer Prüfstand und bleibt unreserviert.")
            if (line.need.unknownRequirements > 0) Text("Weitere Bedarfsmengen sind noch unbekannt.")
            if (places.isNotEmpty()) IdPicker("Vorgesehener Lagerort", places.map { it.id to it.name }, placeId) { placeId = it }
            else Text(when {
                state.readError -> "Lagerprüfungen derzeit nicht lesbar."
                snapshot == null -> "Lagerprüfungen werden geladen."
                else -> "Kein bestätigter Lagerort verfügbar."
            })
            if (latest != null && free != null) {
                val day = Instant.ofEpochMilli(latest.recordedAt).atZone(ZoneId.of(latest.zoneId)).toLocalDate()
                Text("Kapazitätsstand vom $day. Freien Platz vor dem Einkauf erneut prüfen.")
            }
            key(place, latest?.id, free) {
                var volumeText by remember { mutableStateOf("") }
                var dateText by remember { mutableStateOf("") }
                var confirmed by remember(volumeText, dateText) { mutableStateOf(false) }
                val volume = volumeText.toLongOrNull()?.takeIf { it > 0 }
                val through = storageDay(dateText)
                if (place != null) {
                    Field("Gemessenes Außenvolumen je vollständigem Gebinde in ml", volumeText, { volumeText = it },
                        modifier = Modifier.testTag("shopping_pack_outer_ml"))
                    Field("Alle Gebinde hier geprüft nutzbar bis JJJJ-MM-TT", dateText, { dateText = it },
                        modifier = Modifier.testTag("shopping_pack_through"))
                    if (volumeText.isNotEmpty() && volume == null) Text("Außenvolumen als positive ganze Milliliter angeben.")
                    if (dateText.isNotEmpty() && through == null) Text("Gültiges Kalenderdatum im Format JJJJ-MM-TT angeben.")
                    Button({ confirmed = true }, enabled = (volume != null || through != null) &&
                        (volumeText.isEmpty() || volume != null) && (dateText.isEmpty() || through != null)) {
                        Text("Eingetragene Angaben für diese Auswahl bestätigen")
                    }
                }
                val measured = volume?.takeIf { confirmed }
                val needed = measured?.takeIf { it <= Long.MAX_VALUE / count }?.let { it * count }
                val capacity = when {
                    measured != null && needed == null -> "Gesamtvolumen der Gebinde nicht darstellbar · Platzbedarf unbekannt."
                    needed == null && free != null -> "Platzbedarf unbekannt · $free ml frei laut physischer Prüfung."
                    needed == null -> "Platzbedarf und freier Platz unbekannt."
                    free == null -> "$needed ml benötigt · freier Platz unbekannt."
                    needed > free -> "$needed ml benötigt · $free ml frei · ${needed - free} ml fehlen."
                    else -> "$needed ml benötigt · $free ml frei · ${free - needed} ml verbleiben nach Volumen."
                }
                Text(capacity, Modifier.testTag("shopping_pack_capacity_result"))
                Text(shoppingPackStoragePeriod(scope, line, through.takeIf { confirmed }), Modifier.testTag("shopping_pack_date_result"))
            }
        }
    }
}

private fun storageDay(text: String?): LocalDate? = if (text.isNullOrEmpty()) null else
    try { LocalDate.parse(text) } catch (_: DateTimeParseException) { null }

private fun shoppingPackStoragePeriod(scope: ShoppingScope, line: ShoppingLine, through: LocalDate?): String {
    val first = storageDay(line.firstNeededOn)
    val last = storageDay(line.lastNeededOn)
    val purchase = storageDay(scope.purchaseOn)
    if (first == null || last == null || purchase == null || first > last) return "Einkaufs- oder Bedarfstermin unbekannt."
    if (purchase > first) return "Der Einkauf am $purchase liegt nach dem ersten Bedarf am $first."
    if (through == null) return "Nutzbarkeit bis zum Bedarf unbekannt."
    if (through < last) return "Nutzbarkeit bis $through bestätigt, nicht bis zum letzten Bedarf am $last."
    return "Nutzbarkeit bis zum letzten Bedarf am $last bestätigt."
}
