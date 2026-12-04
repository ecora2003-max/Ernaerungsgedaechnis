package de.ernaehrung.demo

import android.app.Activity
import android.graphics.Rect
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import de.ernaehrung.demo.data.fitness.FitnessTimestampInput
import de.ernaehrung.demo.data.fitness.ManualWorkoutInput
import de.ernaehrung.demo.data.fitness.ManualWorkoutSetInput
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import java.util.regex.Pattern
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VisualWorkoutHistoryOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val pkg = target.packageName
    private val timeout = 15_000L
    private fun text(label: String) = By.pkg(pkg).text(label)
    private fun mark(name: String) = Log.i("EG_VISUAL", "$name ${SystemClock.elapsedRealtimeNanos()}")

    private fun bounds(selector: BySelector): Rect? = try {
        device.findObjects(selector).map { it.visibleBounds }.firstOrNull { !it.isEmpty }
    } catch (_: StaleObjectException) { null }

    private fun reveal(label: String, down: Boolean = true, requireSwipe: Boolean = false, selector: BySelector = text(label)) {
        val page = By.pkg(pkg).scrollable(true)
        val deadline = SystemClock.uptimeMillis() + timeout
        var swiped = false
        while (true) {
            val viewport = bounds(page)
            val row = bounds(selector)
            if (viewport != null && row != null && row.top >= viewport.top + 4 && row.bottom <= viewport.bottom - 4) {
                assertTrue("Expected real scrolling to reach $label", !requireSwipe || swiped)
                return
            }
            // Observe the last completed swipe even if it used the remaining time.
            if (SystemClock.uptimeMillis() >= deadline) break
            if (viewport == null) {
                SystemClock.sleep(50)
            } else {
                val x = viewport.centerX()
                val y = viewport.centerY()
                val distance = viewport.height() / 4
                assertTrue(device.swipe(x, y, x, if (down) y - distance else y + distance, 35))
                swiped = true
                device.waitForIdle(250)
            }
        }
        throw AssertionError("Unable to reveal $label while scrolling down=$down")
    }

    private fun tap(selector: BySelector, marker: String) {
        val point = device.awaitVisualNode(selector, timeout) { item ->
            item.selfOrAncestorMatches { it.isClickable && it.isEnabled }
        }.visibleCenter
        mark(marker)
        assertTrue(device.click(point.x, point.y))
    }

    private fun requireRecordingEmulator() {
        assertEquals("true", InstrumentationRegistry.getArguments().getString("eg_visual_runtime"))
        assertEquals(35, Build.VERSION.SDK_INT)
        assertEquals("1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
        assertTrue(device.displayHeight > device.displayWidth)
        for (key in listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
            Settings.Global.ANIMATOR_DURATION_SCALE)) {
            assertEquals(key, 1f, Settings.Global.getFloat(target.contentResolver, key, -1f), 0f)
        }
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(android.Manifest.permission.ACCESS_NETWORK_STATE)
        try {
            assertNull(target.getSystemService(ConnectivityManager::class.java).activeNetwork)
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    private suspend fun seed(store: FoodStore) {
        suspend fun save(key: String, input: ManualWorkoutInput, previous: String? = null): String {
            val operation = "eg-visual-workout-$key"
            store.beginManualWorkout(operation)
            return store.saveManualWorkout(operation, input, previous, null, true)
        }
        val strength = ManualWorkoutInput("Krafttraining", FitnessTimestampInput("2025-03-29"),
            device = "Synthetischer Seilzug", sets = listOf(ManualWorkoutSetInput("Zug", "004", "7,000")))
        val original = save("original", strength)
        // Independent session dates and enough original set rows for both portrait swipes to be observable.
        val otherSets = (2..12).map { i -> ManualWorkoutSetInput("Zug", "$i", null, note = "Testmarke $i") }
        save("correction", strength.copy(sets = listOf(ManualWorkoutSetInput("Zug", "008", "040,00")) + otherSets,
            durationMinutes = "021,500", correctionReason = "Synthetischer Übertrag"), original)
        save("earlier", strength.copy(time = FitnessTimestampInput("2025-03-28"),
            sets = listOf(ManualWorkoutSetInput("Zug", "0", null))))
        save("rowing", ManualWorkoutInput("Rudern", FitnessTimestampInput("2025-03-30"),
            distanceMetres = "01234,00", device = "Synthetisches Rudergerät", sets = listOf(ManualWorkoutSetInput("Zug", null, "0,0"))))
        save("rowing-pace", ManualWorkoutInput("Rudern", FitnessTimestampInput("2025-03-27"),
            durationMinutes = "6,5", distanceMetres = "1300", device = "Synthetisches Rudergerät"))
    }

    @Test fun inspectCorrectedSetsAcrossExerciseSelections() = runBlocking {
        requireRecordingEmulator()
        val db = FoodDatabase.localSandbox(target)
        val store = FoodStore(db)
        fun runCount() = db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM manual_workout_runs").use {
            assertTrue(it.moveToFirst())
            it.getLong(0)
        }
        val empty = store.trainingJournal().first()
        assertTrue(empty.manualVersions.isEmpty() && empty.manualSets.isEmpty() && empty.legacy.isEmpty() && empty.sets.isEmpty())
        assertEquals(0L, runCount())
        val config = Configurator.getInstance()
        val idleTimeout = config.waitForIdleTimeout
        val journal = "Trainingsjournal"
        val section = "Übungsverlauf · Kraftsätze"
        val strength = "„Zug“ · Krafttraining"
        val rowing = "„Zug“ · Rudern"
        val corrected = "Satz 1 · Wiederholungen: 008 · Last: 040,00 kg"
        val earlier = "Satz 1 · Wiederholungen: 0 · Last: unbekannt"
        val rowingSet = "Satz 1 · Wiederholungen: unbekannt · Last: 0,0 kg"
        try {
            seed(store)
            val records = store.trainingJournal().first()
            assertEquals(5, records.manualVersions.size)
            assertEquals(4, records.manualLatest.size)
            assertEquals(15, records.manualSets.size)
            val runs = records.manualVersions.map { requireNotNull(db.manualWorkoutDao().run(it.runId)) }
            val operations = db.foodDao().operationCount()
            assertEquals(5L, runCount())
            config.waitForIdleTimeout = 250
            val launch = requireNotNull(target.packageManager.getLaunchIntentForPackage(pkg))
            mark("workout_history_launch_begin")
            ActivityScenario.launch<Activity>(launch).use {
                try {
                    device.awaitVisualNode(text("Bekannte Produkte: 0"), timeout)
                    mark("workout_history_home_ready")
                    tap(text("Mehr"), "workout_history_menu_tap")
                    device.awaitVisualNode(text("Deine Arbeitsbereiche"), timeout)
                    mark("workout_history_menu_ready")
                    reveal(journal)
                    tap(text(journal), "workout_history_journal_tap")
                    device.awaitVisualNode(text("Trainingsjournal · lokal"), timeout)
                    mark("workout_history_journal_ready")
                    reveal(section)
                    tap(text(section), "workout_history_fold_tap")
                    reveal("Übung wählen")
                    mark("workout_history_fold_ready")
                    tap(text("Übung wählen"), "workout_history_picker_tap")
                    device.awaitVisualMenuAction(text(strength), timeout)
                    device.awaitVisualMenuAction(text(rowing), timeout)
                    mark("workout_history_picker_ready")
                    tap(text(strength), "workout_history_strength_tap")
                    reveal(corrected)
                    device.awaitVisualNode(text("2025-03-29 · Uhrzeit unbekannt · Version 2"), timeout)
                    mark("workout_history_strength_ready")
                    mark("workout_history_scroll_begin")
                    reveal(earlier, requireSwipe = true)
                    device.awaitVisualNode(text("2025-03-28 · Uhrzeit unbekannt · Version 1"), timeout)
                    mark("workout_history_older_ready")
                    mark("workout_history_scroll_up_begin")
                    reveal(strength, down = false, requireSwipe = true)
                    mark("workout_history_selector_ready")
                    tap(text(strength), "workout_history_filter_tap")
                    device.awaitVisualMenuAction(text(rowing), timeout)
                    mark("workout_history_filter_ready")
                    tap(text(rowing), "workout_history_rowing_tap")
                    reveal(rowingSet)
                    device.awaitVisualNode(text("2025-03-30 · Uhrzeit unbekannt · Version 1"), timeout)
                    assertNull(bounds(text(corrected)))
                    mark("workout_history_rowing_ready")
                    val sportSection = "Sportverlauf · Dauer und Distanz"
                    val pickerLabel = "Sportart im Verlauf"
                    val sportPicker = By.pkg(pkg).textContains(pickerLabel)
                    val strengthSport = text("„Krafttraining“")
                    val rowingSport = text("„Rudern“")
                    val strengthDuration = "Dauer: 021,500 min · Distanz: unbekannt"
                    val rowingDistance = "Dauer: unbekannt · Distanz: 01234,00 m"
                    reveal(sportSection)
                    tap(text(sportSection), "workout_history_sport_fold_tap")
                    reveal(pickerLabel, selector = sportPicker)
                    mark("workout_history_sport_fold_ready")
                    tap(sportPicker, "workout_history_sport_picker_tap")
                    device.awaitVisualMenuAction(strengthSport, timeout)
                    device.awaitVisualMenuAction(rowingSport, timeout)
                    mark("workout_history_sport_picker_ready")
                    tap(strengthSport, "workout_history_sport_strength_tap")
                    reveal(strengthDuration)
                    device.awaitVisualNode(text("2025-03-29 · Uhrzeit unbekannt · Manuell korrigiert · Version 2"), timeout)
                    mark("workout_history_sport_strength_ready")
                    reveal(pickerLabel, down = false, selector = sportPicker)
                    tap(sportPicker, "workout_history_sport_filter_tap")
                    device.awaitVisualMenuAction(rowingSport, timeout)
                    mark("workout_history_sport_filter_ready")
                    tap(rowingSport, "workout_history_sport_rowing_tap")
                    reveal(rowingDistance)
                    device.awaitVisualNode(text("2025-03-30 · Uhrzeit unbekannt · Manuell · Version 1"), timeout)
                    assertNull(bounds(text(strengthDuration)))
                    mark("workout_history_sport_rowing_ready")
                    reveal("Durchschnittstempo: 5:00 min/km")
                    tap(By.pkg(pkg).desc("Zurück"), "workout_history_back")
                    // The menu can restore its previous scroll offset or show its first options.
                    device.awaitVisualMenuAction(By.pkg(pkg).text(Pattern.compile("Trainingsjournal|Katalog")), timeout)
                    assertEquals(records, store.trainingJournal().first())
                    assertEquals(5L, runCount())
                    assertEquals(runs, runs.map { db.manualWorkoutDao().run(it.id) })
                    assertEquals(operations, db.foodDao().operationCount())
                    mark("workout_history_return_ready")
                } finally {
                    device.preserveVisualFrameStats(target)
                }
                device.recordVisualPostroll()
            }
        } finally {
            config.waitForIdleTimeout = idleTimeout
            store.purgeManualWorkouts("eg-visual-workout-cleanup", true)
        }
        Unit
    }
}
