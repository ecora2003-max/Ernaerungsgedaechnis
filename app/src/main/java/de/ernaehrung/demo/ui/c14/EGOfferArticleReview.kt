package de.ernaehrung.demo.ui.c14

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import de.ernaehrung.demo.ui.c09.design.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.*
import java.time.LocalDate

private data class ArticlePrompt(val challenge: LiveArticleReviewSession.Challenge,
    val draft: LiveArticleReviewDraft, val offer: LiveOffer)

/** This uses the actual system credential Activity and a separate auth-bound
 * key. Form state, prompts and approvals are transient; no booking permission. */
@Composable
internal fun EGOfferArticleReview(model: LiveOffersViewModel, offer: LiveOffer, scope: LiveOfferScope,
    catalog: List<ProductVersionEntity>, enabled: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    var selected by remember(offer) { mutableStateOf("") }
    var type by remember(offer) { mutableStateOf("") }
    var amount by remember(offer, selected) { mutableStateOf(catalog.singleOrNull { it.id == selected }?.packageAmount
        ?.takeIf { it > 0 && it % 1000 == 0L }?.div(1000)?.toString().orEmpty()) }
    var count by remember(offer) { mutableStateOf("1") }
    var basis by remember(offer) { mutableStateOf("") }
    var organic by remember(offer) { mutableStateOf("unknown") }
    var from by remember(offer) { mutableStateOf(offer.validFrom?.toString().orEmpty()) }
    var until by remember(offer) { mutableStateOf(offer.validUntil?.toString().orEmpty()) }
    var attributes by remember(offer) { mutableStateOf<Map<String, String>>(emptyMap()) }
    val variantAttributes = remember(attributes) {
        attributes.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
    }
    val amountPerPack = amount.toLongOrNull()
    val packCount = count.toLongOrNull()
    var identity by remember(offer, scope, selected, type.trim(), organic, variantAttributes) { mutableStateOf(false) }
    var pack by remember(offer, scope, selected, amountPerPack, packCount, basis) { mutableStateOf(false) }
    var depositForWholeOffer by remember(offer, scope, selected, amountPerPack, packCount, basis) { mutableStateOf(false) }
    var conditions by remember(offer, scope, selected, from, until) { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<ArticlePrompt?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var alive by remember { mutableStateOf(true) }
    val draft = runCatching { LiveArticleReviewDraft(selected, type.trim(), requireNotNull(amountPerPack),
        requireNotNull(packCount), basis, when (organic) { "yes" -> true; "no" -> false; else -> null },
        LocalDate.parse(from), LocalDate.parse(until), variantAttributes, identity, pack, conditions,
        depositForWholeOffer) }.getOrNull()
    val latestDraft by rememberUpdatedState(draft)
    val latestOffer by rememberUpdatedState(offer)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestClose by rememberUpdatedState(onClose)
    DisposableEffect(model, offer) {
        alive = true
        onDispose { alive = false; prompt?.let { model.cancelArticleReview(it.challenge.id) } }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val completed = prompt; prompt = null
        val secure = (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceSecure == true
        val current = completed != null && alive && latestEnabled && secure &&
            completed.offer == latestOffer && completed.draft == latestDraft && result.resultCode == Activity.RESULT_OK
        val proof = if (current) requireNotNull(completed).challenge.let {
            AndroidOfferArticleProof.sign(it.id, it.digest, it.nonce, System.currentTimeMillis())
        } else null
        if (completed != null && proof != null) {
            model.acceptArticleReview(completed.challenge.id, proof); latestClose()
        } else {
            completed?.let { model.cancelArticleReview(it.challenge.id) }
            identity = false; pack = false; conditions = false; depositForWholeOffer = false
            error = "Gerätebestätigung abgebrochen oder Artikelprüfung geändert. Erneut ausdrücklich prüfen."
        }
    }
    C14Tile {
        C14Heading("Artikel zuordnen")
        C14Small("Vergleiche das Originalangebot mit deinem Artikel. Die Zuordnung gilt nur für diese Sitzung.")
        if (catalog.isEmpty()) Text("Keine geeignete eigene Produktfassung vorhanden. Im Katalog eine tatsächliche g/ml-Produktfassung erfassen und bestätigen; Beispieldaten erlauben keinen produktiven Abgleich.")
        C14Picker("Eigene Produktfassung", catalog.map { it.id to "${it.name} · ${it.brand ?: "Marke unbekannt"} · Fassung ${it.revision}" }, selected) { selected = it }
        C14Field("Produkttyp · selbst benennen", type, { type = it })
        val version = catalog.singleOrNull { it.id == selected }
        Text("Katalogmenge: ${version?.packageAmount?.let(Amounts::format) ?: "unbekannt"} ${version?.baseUnit?.label.orEmpty()} · GTIN ${version?.barcode ?: "unbekannt"}")
        C14Field("Menge je Einzelpackung · ganze g/ml", amount, { amount = it })
        C14Field("Einzelpackungen im Angebot", count, { count = it })
        C14Picker("Bestätigte Mengenbasis", listOf("NET" to "Netto", "DRAINED" to "Abgetropft", "GROSS" to "Brutto"), basis) { basis = it }
        C14Picker("Bio unabhängig geprüft", listOf("unknown" to "Unbekannt", "yes" to "Ja", "no" to "Nein"), organic) { organic = it }
        C14Field("Bestätigt gültig ab JJJJ-MM-TT", from, { from = it })
        C14Field("Bestätigt gültig bis JJJJ-MM-TT", until, { until = it })
        OutlinedButton({ from = scope.purchaseOn.toString(); until = scope.purchaseOn.toString() }, enabled = prompt == null,
            modifier = Modifier.testTag("article_review_today")) { Text("Ich habe die Gültigkeit für ${scope.purchaseOn} geprüft") }
        Text("Fehlende Quellgültigkeit wird nicht aus der Angebotswoche berechnet. Eigene bestätigte Daten bleiben getrennt vom unveränderten Quellenstand; bekannte Quellfristen dürfen nicht erweitert werden.")
        var showVariants by remember{mutableStateOf(false)}
        C14Action("Variantenmerkmale prüfen"){showVariants=!showVariants}
        if(showVariants) {
            val names = listOf("Form", "Gesüßt/ungesüßt", "Art/Spezies", "Fettgehalt", "Roh/gegart", "Ernährungsform", "Sorte", "Allergene", "Verarbeitung", "Zuschnitt")
            LiveArticleReviewSession.criticalAttributes.forEachIndexed { index, key ->
                C14Field(names[index], attributes[key].orEmpty(), { value -> attributes = attributes + (key to value) })
            }
            Text("Leere Merkmale bleiben unbekannt. Keine automatische Ersatzprodukt- oder Allergenfreigabe aus diesem Preisvergleich.")
        }
        EGOfferCheck("Genau diese Produktfassung und Variante im Originalangebot geprüft", identity) { identity = it }
        EGOfferCheck("Einzelmenge, Packungszahl und Mengenbasis geprüft", pack) { pack = it }
        offer.conditions?.let { Text("Quellbedingungen: $it") }
        EGOfferCheck("Preisbedingungen, Filiale und Gültigkeit für diesen Einkauf geprüft", conditions) { conditions = it }
        offer.depositCents?.let { cents ->
            EGOfferCheck("Pfand von ${Money.format(cents)} für genau ein vollständiges Angebotsgebinde geprüft", depositForWholeOffer) {
                depositForWholeOffer = it
            }
        }
        EGSheetFooter { C12PrimaryButton("Artikel bestätigen",{
            val reviewed = draft ?: return@C12PrimaryButton
            val guard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val intent = if (guard?.isDeviceSecure == true) guard.createConfirmDeviceCredentialIntent(
                "Angebotsartikel bestätigen", "Genau diese Produktfassung und dieses Gebinde für den Preisvergleich bestätigen.") else null
            if (intent == null || !AndroidOfferArticleProof.ensureKey()) {
                error = "Für die Artikelbestätigung ist eine sichere Gerätesperre erforderlich."
            } else model.prepareArticleReview(offer.id, reviewed) { challenge ->
                if (!alive || latestDraft != reviewed || latestOffer != offer) {
                    model.cancelArticleReview(challenge.id)
                } else {
                    prompt = ArticlePrompt(challenge, reviewed, offer); error = null
                    runCatching { launcher.launch(intent) }.onFailure {
                        prompt = null; model.cancelArticleReview(challenge.id)
                        identity = false; pack = false; conditions = false; depositForWholeOffer = false
                        error = "Gerätebestätigung konnte nicht gestartet werden."
                    }
                }
            }
        }, enabled = enabled && prompt == null && version != null && draft != null && type.isNotBlank() &&
            basis.isNotBlank() && identity && pack && conditions,
            ) }
        C14Action("Artikelprüfung schließen",enabled=prompt==null){prompt?.let{model.cancelArticleReview(it.challenge.id)};onClose()}
        error?.let { Text(it, Modifier.testTag("article_review_error")) }
    }
}

@Composable private fun EGOfferCheck(label:String,value:Boolean,change:(Boolean)->Unit) {
    Row(verticalAlignment=Alignment.CenterVertically){Checkbox(value,change);Text(label)}
}
