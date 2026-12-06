package de.ernaehrung.demo.ui.c14

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import de.ernaehrung.demo.data.offers.*
import de.ernaehrung.demo.ui.c09.design.*
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.coroutines.resume

private data class PlaceChoice(val area: NearbyOfferArea, val description: String)

private fun Context.hasLocationPermission() = listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
    .any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

@SuppressLint("MissingPermission")
private suspend fun currentOfferLocation(context: Context): Location? {
    if (!context.hasLocationPermission()) return null
    val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val providers = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        .filter { (fine || it != LocationManager.GPS_PROVIDER) && runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
    return withTimeoutOrNull(18_000) {
        for (provider in providers) {
            val location = withTimeoutOrNull(6_000) {
                suspendCancellableCoroutine<Location?> { continuation ->
                    val signal = CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }
                    try {
                        LocationManagerCompat.getCurrentLocation(manager, provider, signal, ContextCompat.getMainExecutor(context)) {
                            if (continuation.isActive) continuation.resume(it)
                        }
                    } catch (_: Exception) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
            }
            if (location != null) return@withTimeoutOrNull location
        }
        null
    }
}

@Suppress("DEPRECATION")
private suspend fun addressChoices(context: Context, query: String, radius: Int): List<PlaceChoice> = withContext(Dispatchers.IO) {
    require(Geocoder.isPresent())
    Geocoder(context, Locale.GERMANY).getFromLocationName(query, 5).orEmpty().filter {
        it.hasLatitude() && it.hasLongitude()
    }.map {
        // Use the full address only to disambiguate results in this sheet, never in persistent preferences.
        val label = listOfNotNull(it.postalCode, it.locality ?: it.adminArea).joinToString(" ").ifBlank { "Eigene Adresse" }
        PlaceChoice(NearbyOfferArea.rounded(it.latitude, it.longitude, label, radius),
            it.getAddressLine(0) ?: label)
    }.distinctBy { it.area.latitude to it.area.longitude }
}

@Composable
internal fun EGNearbyAreaSheet(area: NearbyOfferArea?, close: () -> Unit,
    save: (NearbyOfferArea?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var radius by remember { mutableIntStateOf(area?.radiusKm ?: 5) }
    var selected by remember { mutableStateOf(area) }
    var query by remember { mutableStateOf("") }
    var candidates by remember { mutableStateOf(emptyList<PlaceChoice>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun locate() {
        busy = true; error = null; candidates = emptyList()
        scope.launch {
            try {
                val fix = currentOfferLocation(context)
                if (fix == null) error = "Standort nicht verfügbar. Standortdienste prüfen oder Adresse eingeben."
                else {
                    val rounded = NearbyOfferArea.rounded(fix.latitude, fix.longitude, "Gerätestandort", radius)
                    val locality = withContext(Dispatchers.IO) {
                        runCatching { Geocoder(context, Locale.GERMANY).getFromLocation(rounded.latitude,rounded.longitude,1)
                            ?.firstOrNull()?.let { listOfNotNull(it.postalCode,it.locality).joinToString(" ").ifBlank { null } } }.getOrNull()
                    }
                    selected = rounded.copy(label=(locality ?: "Gerätestandort").take(100))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Standort konnte nicht bestimmt werden." }
            finally { busy = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (context.hasLocationPermission()) locate()
        else error = "Keine Standortfreigabe. Du kannst weiterhin eine Adresse eingeben."
    }
    C14Sheet("Standort & Umkreis", close, Icons.Outlined.LocationOn) {
        C14Small("Finde Lebensmittelmärkte in deiner Umgebung. Standortfreigabe ist freiwillig.")
        C14Action("Aktuellen Standort verwenden", "Einmalig beim Antippen", Icons.Outlined.MyLocation, enabled = !busy) {
            selected = null; candidates = emptyList()
            if (context.hasLocationPermission()) locate()
            else permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }
        OutlinedTextField(query, {
            query = it.take(200); candidates = emptyList(); selected = null; error = null
        }, modifier = Modifier.fillMaxWidth(), label = { Text("Straße, Hausnummer, PLZ, Ort") },
            enabled = !busy, singleLine = true, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
        OutlinedButton(onClick = {
            busy = true; error = null; selected = null; candidates = emptyList()
            scope.launch {
                try {
                    candidates = addressChoices(context, query.trim(), radius)
                    if (candidates.isEmpty()) error = "Adresse nicht gefunden. Bitte PLZ und Ort ergänzen."
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Adresssuche nicht verfügbar. Versuche es später oder nutze den Gerätestandort." }
                finally { busy = false }
            }
        }, enabled = !busy && query.trim().length >= 5, modifier = Modifier.fillMaxWidth()) { Text("Adresse suchen") }
        candidates.forEach { candidate ->
            C14Action(candidate.description, if (selected == candidate.area) "Ausgewählt" else null,
                if (selected == candidate.area) Icons.Outlined.CheckCircle else Icons.Outlined.LocationOn, !busy) {
                selected = candidate.area; error = null
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { C14Small(it) }
        selected?.let { C14Badge("Suchort: ${it.label}", true) }
        C14Heading("Suchradius")
        C14Segments(NearbyOfferArea.radii.map { "$it km" }, "$radius km") { if (!busy) radius = it.substringBefore(" ").toInt() }
        C14Small("Beim Anwenden und beim späteren Aktualisieren der Preisansicht wird der auf etwa 100 m gerundete Suchort an die veröffentlichten Filialverzeichnisse der angebundenen Händler und bei Bedarf an OpenStreetMap/Overpass gesendet. Ortsnamen können für die Filialsuche verwendet werden. Die Adresssuche verwendet den Android-Adressdienst. Nur der gerundete Suchort, Ortsname und Radius bleiben auf diesem Gerät gespeichert. Entfernungen sind Luftlinie.")
        if (area != null) TextButton(onClick = { save(null); close() }, enabled = !busy) { Text("Gespeicherten Suchort entfernen") }
        EGSheetFooter {
            C12PrimaryButton("Preise im Umkreis anzeigen", {
                selected?.let { save(it.copy(radiusKm = radius)); close() }
            }, enabled = selected != null && !busy)
        }
    }
}
