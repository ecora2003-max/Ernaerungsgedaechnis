package de.ernaehrung.demo

import android.graphics.Rect
import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/** Use only the foreground system picker. Retry reads during drawer transitions, never an input. */
internal fun useStandardBackupPicker(device: UiDevice, savedFilename: String? = null) {
    val pkg = requireNotNull(device.currentPackageName)
    check(pkg in setOf("com.android.documentsui", "com.google.android.documentsui")) {
        "Expected DocumentsUI for backup export, foreground package=$pkg"
    }
    val rootList = By.clazz(Pattern.compile(".*(?:ListView|RecyclerView|ScrollView)$"))
    val downloadRow = By.pkg(pkg).text("Downloads").hasAncestor(rootList)
    val filename = By.pkg(pkg).res("android:id/title").clazz("android.widget.EditText")

    fun awaitBounds(stage: String, selector: BySelector, drawerClosed: Boolean = false): Rect {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var previous: Rect? = null
        var matches = 0
        var staleReads = 0
        do {
            val current = try {
                val bounds = if (device.currentPackageName == pkg &&
                    (!drawerClosed || device.findObjects(downloadRow).none { !it.visibleBounds.isEmpty })) {
                    device.findObjects(selector).filter { it.isEnabled }
                        .map { it.visibleBounds }.filterNot { it.isEmpty }
                } else emptyList()
                matches = bounds.size
                bounds.singleOrNull()
            } catch (_: StaleObjectException) {
                staleReads++
                null
            }
            if (current != null && current == previous) return current
            previous = current
            SystemClock.sleep(80)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("DocumentsUI $stage: foreground=${device.currentPackageName}, " +
            "visible matches=$matches, last bounds=$previous, stale reads=$staleReads")
    }

    fun tapOnce(label: String, selector: BySelector, drawerClosed: Boolean = false) {
        val bounds = awaitBounds(label, selector, drawerClosed)
        check(device.currentPackageName == pkg && device.click(bounds.centerX(), bounds.centerY())) {
            "DocumentsUI did not accept the $label tap at $bounds"
        }
    }

    val file = savedFilename?.let { By.pkg(pkg).text(it) }
    if (file == null || !device.wait(Until.hasObject(file), 5_000L)) {
        tapOnce("Show roots", By.pkg(pkg).desc("Show roots"))
        tapOnce("Downloads root", downloadRow)
    }
    if (file != null) {
        // The caller requires the selected file in the real app before preview.
        tapOnce("saved backup file", file, drawerClosed = true)
    } else {
        // The host additionally requires this exact export under /sdcard/Download before uninstall.
        awaitBounds("filename editor after closing the root drawer", filename, drawerClosed = true)
    }
}
