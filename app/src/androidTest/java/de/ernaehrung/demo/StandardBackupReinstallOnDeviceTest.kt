package de.ernaehrung.demo

import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import de.ernaehrung.demo.data.backup.BackupArchiveCodec
import de.ernaehrung.demo.data.backup.BackupCell
import de.ernaehrung.demo.data.local.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith

/** Three explicit host phases across fresh APK installs. All UI uses the real MainActivity and its default Room store. */
@RunWith(AndroidJUnit4::class)
class StandardBackupReinstallOnDeviceTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private var disposableVerified = false
    // The inner watcher observes the failure before the outer ActivityScenario closes the picker.
    @get:Rule val rules: RuleChain = RuleChain.outerRule(compose).around(object : TestWatcher() {
        override fun failed(failure: Throwable, description: Description) {
            if (!disposableVerified) return
            val phase = when (description.methodName) {
                "exportStandardBackup" -> "export"
                "restoreIntoNewInstallation" -> "restore"
                "verifyPersistedRestoreAndRetry" -> "verify"
                else -> return
            }
            runCatching { publishFailureSurface(phase) }
        }
    })
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val proof get() = UUID.fromString(requireNotNull(args.getString("backup_proof"))).toString()
    private val source get() = requireNotNull(args.getString("backup_source"))
    private val fileName get() = "EG-reinstall-$proof.egbackup"
    private val marker get() = File(context.noBackupFilesDir, "eg-backup-$proof")
    private val password get() = "EG-Synthetisch-$proof"
    private val db get() = FoodDatabase.localSandbox(context)
    private val store get() = FoodStore(db) { Instant.parse("2026-11-05T12:00:00Z").toEpochMilli() }

    @Before fun requireDisposableOfflineTarget() {
        assertEquals("true", args.getString("eg_backup_reinstall"))
        assertEquals(proof, args.getString("backup_proof"))
        assertTrue(source.matches(Regex("[0-9a-f]{40}")))
        assertEquals("de.ernaehrung.demo", context.packageName)
        assertTrue(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        assertEquals(35, Build.VERSION.SDK_INT)
        assertTrue(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try { assertNull(context.getSystemService(ConnectivityManager::class.java).activeNetwork) }
        finally { automation.dropShellPermissionIdentity() }
        prepareUnlockedTestDevice()
        disposableVerified = true
    }

    private fun publishFailureSurface(phase: String) {
        val active = AtomicBoolean(true)
        val deadline = SystemClock.elapsedRealtime() + 8_000
        fun live() = active.get() && SystemClock.elapsedRealtime() < deadline && !Thread.currentThread().isInterrupted
        val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "reinstall-failure-surface").apply { isDaemon = true } }
        val task = executor.submit {
            if (!live()) return@submit
            val avd = device.executeShellCommand("getprop ro.boot.qemu.avd_name").trim().ifEmpty {
                if (!live()) return@submit
                device.executeShellCommand("getprop ro.kernel.qemu.avd_name").trim()
            }
            if (!live() || avd != "eg_backup_reinstall" || device.executeShellCommand("getprop ro.kernel.qemu").trim() != "1") return@submit
            fun publish(kind: String, bytes: ByteArray) {
                if (!live()) return
                val chunkSize = 24 * 1024
                val count = (bytes.size + chunkSize - 1) / chunkSize
                val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                for (index in 0 until count) {
                    if (!live()) return
                    val offset = index * chunkSize
                    val data = Base64.encodeToString(bytes, offset, minOf(chunkSize, bytes.size - offset), Base64.NO_WRAP)
                    val record = listOf(proof, source, phase, kind, bytes.size, hash, index, count, data).joinToString("|")
                    if (live()) instrumentation.sendStatus(2, Bundle().apply { putString("EG_REINSTALL_SURFACE", record) })
                }
            }
            fun output(limit: Int) = object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    check(len <= limit - size()); super.write(b, off, len)
                }
                override fun write(b: Int) { check(size() < limit); super.write(b) }
            }
            if (live()) runCatching { device.currentPackageName?.takeIf { it.length in 1..255 }?.let { publish("foreground", it.toByteArray()) } }
            if (!live()) return@submit
            runCatching {
                val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    val png = output(2 * 1024 * 1024)
                    if (live() && bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)) publish("screenshot", png.toByteArray())
                } finally { bitmap.recycle() }
            }
            if (live()) runCatching {
                val xml = output(512 * 1024)
                device.dumpWindowHierarchy(xml)
                publish("hierarchy", xml.toByteArray())
            }
        }
        try { task.get(8, TimeUnit.SECONDS) }
        catch (interrupted: InterruptedException) { Thread.currentThread().interrupt() }
        finally { active.set(false); task.cancel(true); executor.shutdownNow() }
    }

    private fun waitTag(tag: String) = compose.waitUntil(60_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
    }

    private fun tap(tag: String) {
        finishDeviceTextEditing(compose)
        waitTag(tag)
        compose.onNodeWithTag(tag).performScrollTo().assertIsEnabled().performClick()
    }

    private fun type(tag: String, value: String) {
        waitTag(tag)
        compose.onNodeWithTag(tag).performScrollTo().performTextReplacement(value)
        finishDeviceTextEditing(compose)
    }

    private fun confirm(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()

    private fun openBackup() {
        waitTag("workspace_tab_MORE")
        compose.onNodeWithTag("workspace_tab_MORE").performClick()
        tap("workspace_go_BACKUP")
        waitTag("backup_choose_file")
    }

    private fun picker() = compose.waitUntil(90_000) {
        device.currentPackageName in setOf("com.android.documentsui", "com.google.android.documentsui")
    }

    private fun openDocument() {
        tap("backup_choose_file")
        picker()
        useStandardBackupPicker(device, savedFilename = fileName)
        waitTag("backup_file_selected")
    }

    private fun preview(secret: String) {
        type("backup_import_password", secret)
        tap("backup_preview")
    }

    private suspend fun requireEmptyApp() {
        assertFalse("Old private installation marker survived", marker.exists())
        assertTrue(store.captureBackup(context.packageName, true, true).tables.all { it.rows.isEmpty() })
    }

    private suspend fun fingerprint(restored: Boolean): String {
        val dao = db.foodDao()
        val batch = requireNotNull(dao.operation("batch-$proof")).resultId
        assertEquals(75_000L, dao.balance(batch))
        assertEquals(2, dao.consumptionCount())
        val reported = requireNotNull(dao.consumptionForOperation("neutral-$proof"))
        assertNull(reported.productVersionId)
        assertNull(reported.amount)
        assertNull(reported.reportedUnit)
        assertTrue(dao.movements("neutral-$proof").isEmpty())
        val energy = store.dayNutrition("2026-11-05").totals[Nutrient.ENERGY]
        assertEquals(0, energy.knownAmount!!.signum())
        assertEquals(1, energy.missingCount)
        val article = dao.allVersions().single()
        assertEquals("Synthetischer Reis $proof", article.name)
        assertEquals(0.0, article.energyKcal!!, 0.0)
        assertNull(article.proteinGrams)
        val archive = store.captureBackup(context.packageName, true, true)
        assertTrue(archive.tables.filter { it.name in FoodBackupStore.FITNESS_TABLES }.all { it.rows.isEmpty() })
        val stable = archive.copy(createdAt = 0, tables = archive.tables.map { table ->
            if (table.name != "operations") table else {
                val kind = table.columns.indexOf("kind")
                val originals = table.rows.filter { it[kind] != BackupCell.Text("LOCAL_BACKUP_RESTORE_V1") }
                assertEquals(5, originals.size)
                assertEquals(if (restored) 1 else 0, table.rows.size - originals.size)
                table.copy(rows = originals)
            }
        })
        return BackupArchiveCodec.digest(BackupArchiveCodec.encode(stable))
    }

    private fun emit(phase: String, digest: String) {
        val result = JSONObject().put("phase", phase).put("proof", proof).put("source", source)
            .put("digest", digest).put("sdk", Build.VERSION.SDK_INT).put("pid", Process.myPid())
        instrumentation.sendStatus(2, Bundle().apply { putString("EG_BACKUP_REINSTALL", result.toString()) })
    }

    @Test fun exportStandardBackup() = runBlocking {
        requireEmptyApp()
        val article = store.rememberProduct("article-$proof", ProductInput("Synthetischer Reis $proof", energyKcal = 0.0))
        val shelf = store.addLocation("shelf-$proof", "Testfach", true)
        val batch = store.receive("batch-$proof", BatchInput(article, shelf, 100_000, "2026-11-05", release = ReleaseStatus.RELEASED), true)
        store.consume("meal-$proof", ConsumptionInput(article, "2026-11-05", "Test", 25_000, listOf(Allocation(batch, 25_000))), true)
        store.recordUnidentifiedMeal("neutral-$proof", ReportedMealInput("2026-11-05", "Unterwegs $proof"), true)
        val original = fingerprint(false)
        openBackup()
        type("backup_export_password", password)
        type("backup_export_repeat", password)
        confirm("Diesen genauen Datenumfang verschlüsselt in einer von mir gewählten Datei speichern")
        tap("backup_export")
        picker()
        useStandardBackupPicker(device)
        nameBackupDocumentInPicker(device, fileName)
        waitTag("backup_result")
        compose.onNodeWithTag("backup_result").assertTextContains("Verschlüsselte Sicherung gespeichert", substring = true)
        assertEquals(original, fingerprint(false))
        assertTrue(marker.createNewFile())
        marker.writeText("$proof/$source/$original")
        emit("export", original)
    }

    @Test fun restoreIntoNewInstallation() = runBlocking {
        requireEmptyApp()
        openBackup()
        openDocument()
        preview("Falsches-Passwort-$proof")
        waitTag("backup_error")
        requireEmptyApp()
        preview(password)
        waitTag("backup_empty_target")
        compose.onNodeWithTag("backup_restore").assertIsNotEnabled()
        confirm("Genau diese geprüfte Sicherung ausdrücklich wiederherstellen")
        tap("backup_restore")
        waitTag("backup_result")
        compose.onNodeWithTag("backup_result").assertTextContains("vollständig wiederhergestellt", substring = true)
        emit("restore", fingerprint(true))
    }

    @Test fun verifyPersistedRestoreAndRetry() = runBlocking {
        assertFalse(marker.exists())
        val original = fingerprint(true)
        openBackup()
        openDocument()
        preview(password)
        waitTag("backup_already_accounted")
        compose.onNodeWithTag("backup_restore").assertDoesNotExist()
        assertEquals(original, fingerprint(true))
        emit("verify", original)
    }
}
