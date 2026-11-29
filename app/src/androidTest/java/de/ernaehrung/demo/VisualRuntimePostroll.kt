package de.ernaehrung.demo

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File

/** Read the app's renderer before another window covers it or ActivityScenario closes. */
internal fun UiDevice.preserveVisualFrameStats(target: Context) {
    try {
        val frames = executeShellCommand("dumpsys gfxinfo ${target.packageName} framestats")
        File(target.filesDir, "eg-visual-framestats.txt").writeText(frames)
    } catch (error: Exception) {
        Log.w("EG_VISUAL_DIAG", "Could not preserve window frame statistics", error)
    }
}

/** Called only after the last successful app assertion and its marker. */
internal fun UiDevice.recordVisualPostroll() {
    SystemClock.sleep(500)
    executeShellCommand("am start -W -a android.settings.SETTINGS")
    val settings = "com.android.settings"
    check(wait(Until.hasObject(By.pkg(settings).depth(0)), 10_000L) && currentPackageName == settings) {
        "System Settings did not reach the foreground for the API 35 recording"
    }
    // Static app content need not generate frames. This separate system transition brackets
    // the final marker with real later frames without changing any measured app interaction.
    SystemClock.sleep(1_200)
}
