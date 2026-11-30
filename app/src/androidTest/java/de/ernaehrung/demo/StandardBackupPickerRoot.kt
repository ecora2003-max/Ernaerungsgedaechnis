package de.ernaehrung.demo

import android.graphics.Rect
import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import java.util.regex.Pattern

private data class PickerTarget(val node: UiObject2, val pane: UiObject2? = null)

/** Use only the foreground system picker. Retry reads during drawer transitions, never an input. */
internal fun useStandardBackupPicker(device: UiDevice, savedFilename: String? = null) {
    val pkg = requireNotNull(device.currentPackageName)
    check(pkg in setOf("com.android.documentsui", "com.google.android.documentsui")) {
        "Expected DocumentsUI for the backup, foreground package=$pkg"
    }
    // DocumentsUI RootsFragment uses roots_list, DirectoryFragment uses dir_list for both grid and list.
    // The Google system package may retain the AOSP resource namespace.
    fun listSelector(id: String) = By.pkg(pkg).res(Pattern.compile("com\\.(google\\.)?android\\.documentsui:id/$id"))
    val roots = listSelector("roots_list")
    val documents = listSelector("dir_list")
    val editor = By.pkg(pkg).res("android:id/title").clazz("android.widget.EditText")
    var details = ""

    fun visible(selector: BySelector) = device.findObjects(selector).filter { !it.visibleBounds.isEmpty }.distinct()
    fun items(panes: List<UiObject2>, label: String): List<PickerItem<PickerTarget>> {
        details = "panes=${panes.size}"
        val pane = panes.singleOrNull()?.takeIf { it.isEnabled } ?: return emptyList()
        val titles = pane.findObjects(By.pkg(pkg).res("android:id/title").text(label))
        val rows = pickerItems(pane, titles, { it.parent }, { it.visibleBounds }, { it.isEnabled })
        details += ", titleNodes=${titles.size}, itemRows=${rows.size}"
        return rows.map { PickerItem(PickerTarget(it.node, pane), it.bounds) }
    }

    fun awaitTarget(stage: String, read: () -> List<PickerItem<PickerTarget>>): PickerItem<PickerTarget> {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        var previous: PickerItem<PickerTarget>? = null
        var matches = 0
        var staleReads = 0
        do {
            previous = try {
                val hits = if (device.currentPackageName == pkg) read() else emptyList()
                matches = hits.size
                val current = hits.singleOrNull()
                if (current != null && current == previous) return current
                current
            } catch (_: StaleObjectException) {
                staleReads++
                null
            }
            SystemClock.sleep(80)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("DocumentsUI $stage: foreground=${device.currentPackageName}, " +
            "visible matches=$matches, last bounds=${previous?.bounds}, stale reads=$staleReads, $details")
    }

    fun tapOnce(stage: String, bounds: Rect) {
        check(device.currentPackageName == pkg && device.click(bounds.centerX(), bounds.centerY())) {
            "DocumentsUI did not accept the $stage tap at $bounds"
        }
    }

    fun controls(selector: BySelector) = visible(selector).filter { it.isEnabled }.map { PickerItem(PickerTarget(it), it.visibleBounds) }
    fun files(label: String) = if (visible(roots).isEmpty()) items(visible(documents), label) else emptyList()

    fun fileAlreadyListed(label: String): Boolean {
        val deadline = SystemClock.uptimeMillis() + 5_000L
        do {
            try {
                if (device.currentPackageName == pkg && files(label).isNotEmpty()) return true
            } catch (_: StaleObjectException) {
                // A transition is not a positive file observation.
            }
            SystemClock.sleep(80)
        } while (SystemClock.uptimeMillis() < deadline)
        return false
    }

    if (savedFilename == null || !fileAlreadyListed(savedFilename)) {
        val initial = awaitTarget("Show roots or the open Downloads root") {
            val panes = visible(roots)
            if (panes.isEmpty()) controls(By.pkg(pkg).desc("Show roots")) else items(panes, "Downloads")
        }
        val download = if (initial.node.pane == null) {
            tapOnce("Show roots", initial.bounds)
            awaitTarget("Downloads root") { items(visible(roots), "Downloads") }
        } else initial
        tapOnce("Downloads root", download.bounds)
    }
    if (savedFilename != null) {
        tapOnce("saved backup file", awaitTarget("saved backup file") { files(savedFilename) }.bounds)
    } else {
        // The host additionally requires this exact export under /sdcard/Download before uninstall.
        awaitTarget("filename editor after closing the root drawer") {
            if (visible(roots).isEmpty()) controls(editor) else emptyList()
        }
    }
}
