package de.ernaehrung.demo

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.WindowInsets
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import de.ernaehrung.demo.data.backup.BackupArchiveCodec
import de.ernaehrung.demo.data.backup.BackupEncryption
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import de.ernaehrung.demo.data.local.ProductInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualBackupPreviewOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val password = "EGVisualBackup4711"
    private val documentsUi = setOf("com.android.documentsui", "com.google.android.documentsui")

    private fun mark(name: String) {
        Log.i("EG_VISUAL", "$name ${SystemClock.elapsedRealtimeNanos()}")
    }
    private fun appText(label: String) = By.pkg(target.packageName).text(label)

    private fun visible(selector: BySelector, timeout: Long = 10_000L): UiObject2 =
        device.awaitVisualNode(selector, timeout)

    private fun scrollTo(label: String, forward: Boolean = true): UiObject2 {
        val selector = appText(label)
        val page = By.pkg(target.packageName).scrollable(true)
        for (attempt in 0..16) {
            val viewport = device.awaitVisualNode(page, 5_000) {
                val area = it.visibleBounds
                area.width() > device.displayWidth / 2 && area.height() > device.displayHeight / 3
            }.visibleBounds
            val row = device.findObjects(selector).firstOrNull {
                val bounds = it.visibleBounds
                !bounds.isEmpty && viewport.contains(bounds) && bounds.top > viewport.top && bounds.bottom < viewport.bottom
            }
            if (row != null) return row
            if (attempt == 16) break
            // A newly appended preview can extend the page after UiScrollable reported its old boundary.
            val upper = viewport.centerY() - viewport.height() / 6
            val lower = viewport.centerY() + viewport.height() / 6
            assertTrue(device.swipe(viewport.centerX(), if (forward) lower else upper,
                viewport.centerX(), if (forward) upper else lower, 40))
            device.waitForIdle(300)
        }
        error("Unable to reach $label by scrolling")
    }

    private fun tap(control: UiObject2, marker: String) {
        val point = control.visibleCenter
        mark(marker)
        assertTrue(device.click(point.x, point.y))
    }

    private fun awaitState(description: String, timeoutMs: Long = 12_000L, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            if (ready()) return
            SystemClock.sleep(75)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Timed out waiting for $description")
    }

    private fun requireOfflineEmulator() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE).forEach {
            assertEquals(it, 1f, Settings.Global.getFloat(target.contentResolver, it, -1f), 0f)
        }
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            val network = target.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            assertNull("A disposable offline emulator is required", network.activeNetwork)
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    private suspend fun encryptedFixture(): ByteArray {
        val source = Room.inMemoryDatabaseBuilder(target, FoodDatabase::class.java).build()
        try {
            val store = FoodStore(source) { 1_790_000_000_000L }
            store.rememberProduct("visual-fixture-1", ProductInput("Synthetischer Vorschau-Reis"))
            val archive = store.captureBackup(target.packageName, fitnessIncluded = false, confirmed = true)
            return BackupEncryption().seal(BackupArchiveCodec.encode(archive), password.toCharArray())
        } finally {
            source.close()
        }
    }

    private fun choosePublishedFile(name: String) {
        awaitState("system DocumentsUI") { device.currentPackageName in documentsUi }
        val pkg = requireNotNull(device.currentPackageName)
        mark("backup_picker_ready")
        val file = By.pkg(pkg).text(name)
        if (device.wait(Until.findObject(file), 1_500L) == null) {
            // The fresh API 35 image can open Recents or the previous root.
            visible(By.pkg(pkg).desc("Show roots")).click()
            visible(By.pkg(pkg).text("Downloads")).click()
        }
        tap(visible(file), "backup_file_tap")
    }

    private fun waitIme(scenario: ActivityScenario<Activity>, expected: Boolean) {
        awaitState("IME visibility $expected") {
            var shown: Boolean? = null
            scenario.onActivity { shown = it.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) }
            shown == expected
        }
    }

    @Test fun previewOneSyntheticProductAndLeaveWithoutRestoring() = runBlocking {
        requireOfflineEmulator()
        val targetDao = FoodDatabase.localSandbox(target).foodDao()
        assertEquals(0, targetDao.operationCount())
        assertTrue(targetDao.allVersions().isEmpty())
        val encrypted = encryptedFixture()
        val resolver = target.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "EG-Visual-Backup.egbackup")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val document = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            requireNotNull(resolver.openOutputStream(document)).use { it.write(encrypted) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            assertEquals(1, resolver.update(document, values, null, null))
            val documentName = requireNotNull(resolver.query(document, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null, null, null)).use { check(it.moveToFirst()); it.getString(0) }

            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(target.packageName))
            mark("backup_launch_begin")
            ActivityScenario.launch<Activity>(launch).use { scenario ->
                try {
                    visible(appText("Bekannte Produkte: 0"))
                    mark("backup_home_ready")
                    tap(visible(appText("Mehr")), "backup_menu_tap")
                    visible(appText("Deine Arbeitsbereiche"))
                    mark("backup_menu_ready")
                    mark("backup_scroll_begin")
                    val entry = scrollTo("Daten & Sicherungen")
                    mark("backup_entry_ready")
                    tap(entry, "backup_open")
                    visible(appText("Verschlüsselte Sicherung erstellen"))
                    mark("backup_open_ready")
                    tap(scrollTo("Sicherungsdatei auswählen"), "backup_picker_tap")
                    choosePublishedFile(documentName)
                    scrollTo("Datei ausgewählt · vor der Übernahme entschlüsseln und prüfen")
                    mark("backup_file_ready")

                    val preview = "Datei entschlüsseln und prüfen"
                    val previewButton = scrollTo(preview)
                    // The export card also has password fields. Only the input immediately
                    // before the preview action belongs to the selected import document.
                    val passwordInput = device.findObjects(By.pkg(target.packageName).clazz("android.widget.EditText"))
                        .filter { !it.visibleBounds.isEmpty && it.visibleCenter.y < previewButton.visibleCenter.y }
                        .maxByOrNull { it.visibleCenter.y }
                    requireNotNull(passwordInput).click()
                    waitIme(scenario, true)
                    device.executeShellCommand("input text $password")
                    device.pressBack()
                    waitIme(scenario, false)
                    tap(scrollTo(preview), "backup_preview_tap")
                    // Decryption and Room validation are asynchronous, before the preview text exists.
                    val content = UiScrollable(UiSelector().packageName(target.packageName).scrollable(true))
                    awaitState("decrypted backup preview", 40_000L) {
                        content.scrollIntoView(UiSelector().packageName(target.packageName)
                            .textStartsWith("Geprüfte Sicherung vom"))
                    }
                    scrollTo("1 Produkt · 0 historische Chargen · 0 Verzehrereignisse · 0 Kaufereignisse")
                    scrollTo("Gesundheits-/Fitnesshistorie ausgeschlossen")
                    scrollTo("Der lokale Zielbestand ist leer.")
                    var action: UiObject2? = scrollTo("Bestätigte Sicherung übernehmen")
                    while (action != null && action.isEnabled) action = action.parent
                    assertFalse("Unconfirmed restore must be disabled", action?.isEnabled ?: true)
                    assertEquals(0, targetDao.operationCount())
                    assertTrue(targetDao.allVersions().isEmpty())
                    mark("backup_preview_ready")

                    tap(visible(By.pkg(target.packageName).desc("Zurück")), "backup_back")
                    device.awaitVisualMenuAction(appText("Daten & Sicherungen"), 10_000L)
                    // This sibling action belongs only to the More menu, never the backup preview.
                    scrollTo("Chronik", forward = false)
                    assertTrue(device.wait(Until.gone(appText("Bestätigte Sicherung übernehmen")), 10_000L))
                    assertEquals(0, targetDao.operationCount())
                    assertTrue(targetDao.allVersions().isEmpty())
                    mark("backup_return_ready")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            resolver.delete(document, null, null)
        }
    }
}
