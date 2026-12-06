package de.ernaehrung.demo.ui.c09.recognition

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.ernaehrung.demo.ui.Panel
import de.ernaehrung.demo.ui.c09.design.GlassButton
import de.ernaehrung.demo.ui.c09.design.GlassOutlinedButton

@Composable
internal fun C09Capture(forReceipt: Boolean, busy: Boolean, onCamera: () -> Unit, onGallery: () -> Unit) {
    val camera = if (forReceipt) "Bon fotografieren · lokal" else "Barcode fotografieren"
    val gallery = if (forReceipt) "Bonbild auswählen" else "Barcodebild auswählen"
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (forReceipt) Icons.Outlined.ReceiptLong else Icons.Outlined.QrCodeScanner, null,
                Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
            Column {
                Text(if (forReceipt) "Kassenbon lesen" else "Barcode lesen", style = MaterialTheme.typography.titleLarge)
                Text(if (forReceipt) "Händler, Artikelzeilen und Zahlbetrag gut lesbar aufnehmen."
                    else "Den vollständigen Barcode mit seinen Ziffern aufnehmen.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        GlassButton(onClick = onCamera, modifier = Modifier.fillMaxWidth().testTag(camera), enabled = !busy) {
            Icon(Icons.Outlined.PhotoCamera, null, Modifier.size(19.dp)); Spacer(Modifier.width(8.dp)); Text(camera)
        }
        GlassOutlinedButton(onClick = onGallery, modifier = Modifier.fillMaxWidth().testTag(gallery), enabled = !busy) {
            Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(19.dp)); Spacer(Modifier.width(8.dp)); Text(gallery)
        }
        Text("Bildauswertung auf diesem Gerät", style = MaterialTheme.typography.labelMedium)
    }
}
