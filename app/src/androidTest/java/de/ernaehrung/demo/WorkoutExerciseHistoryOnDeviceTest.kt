package de.ernaehrung.demo

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.ernaehrung.demo.data.fitness.FitnessTimestampInput
import de.ernaehrung.demo.data.fitness.ManualWorkoutInput
import de.ernaehrung.demo.data.fitness.ManualWorkoutSetInput
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkoutExerciseHistoryOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun unlock() = prepareUnlockedTestDevice()

    @Test fun selectedExerciseKeepsOriginalSetsFromCurrentSessionsAndLegacyRecordsSeparate() = runBlocking {
        assertTrue("Requires disposable emulator", Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        val db = FoodDatabase.localSandbox(InstrumentationRegistry.getInstrumentation().targetContext)
        assertTrue(db.manualWorkoutDao().versions().isEmpty() && db.foodDao().legacyTrainingEvents().isEmpty())
        val store = FoodStore(db)
        val prefix = "synthetic-exercises-${UUID.randomUUID()}"
        suspend fun save(key: String, input: ManualWorkoutInput, previous: String? = null, legacy: String? = null): String {
            store.beginManualWorkout("$prefix-$key")
            return store.saveManualWorkout("$prefix-$key", input, previous, legacy, true)
        }
        fun present(text: String) {
            compose.waitUntil(25_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
        }
        fun select(name: String) {
            compose.onNodeWithTag("exercise_history_select").performScrollTo().performClick()
            compose.onNodeWithText(name).performScrollTo().performClick()
        }
        val original = ManualWorkoutInput("Krafttraining", FitnessTimestampInput("2025-03-28"),
            device = "Seilzug A", conditions = "sitzend", sets = listOf(
                ManualWorkoutSetInput("Zug breit", "099", "77"), ManualWorkoutSetInput("Zug", "004", "7,000")))
        val food = store.operations().first()
        try {
            val first = save("first", original)
            save("second", original.copy(time = FitnessTimestampInput("2025-03-29"), device = "Gerät B",
                conditions = null, sets = listOf(ManualWorkoutSetInput("Zug", "0", null))))
            save("other-sport", original.copy(sport = "Rudern", sets = listOf(ManualWorkoutSetInput("Zug", null, "0,0"))))
            for ((id, reps) in listOf("kept" to 3, "corrected" to 77)) {
                db.openHelper.writableDatabase.execSQL("INSERT INTO training_events(id,occurredAt,sport,source,quality,recordedAt) VALUES(?,1,'Krafttraining','USER','UNKNOWN',1)",
                    arrayOf("$prefix-$id"))
                db.openHelper.writableDatabase.execSQL("INSERT INTO training_sets(id,trainingId,exercise,position,repetitions,loadKg) VALUES(?,?,'Zug',0,?,12.5)",
                    arrayOf("$prefix-set-$id", "$prefix-$id", reps))
            }
            save("replaces-legacy", original.copy(sets = listOf(ManualWorkoutSetInput("Zug", "017", "15")),
                correctionReason = "Übertragungsfehler"), legacy = "$prefix-corrected")
            compose.onNodeWithTag("workspace_tab_MORE").performClick()
            compose.onNodeWithTag("workspace_go_TRAINING").performScrollTo().performClick()
            compose.waitUntil(25_000) { compose.onAllNodesWithText("Übungsverlauf · Kraftsätze").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Übungsverlauf · Kraftsätze").performScrollTo().performClick()
            present("Übung wählen")
            select("„Zug“ · Krafttraining")
            present("Satz 2 · Wiederholungen: 004 · Last: 7,000 kg")
            present("Satz 1 · Wiederholungen: 0 · Last: unbekannt")
            present("Originalposition 0 · Wiederholungen: 3 · Last: 12.5 kg")
            present("Frühere Erfassung · 1970-01-01T00:00:00.001Z (UTC)")
            present("Satz 1 · Wiederholungen: 017 · Last: 15 kg")
            compose.onNodeWithText("Originalposition 0 · Wiederholungen: 77 · Last: 12.5 kg").assertDoesNotExist()
            compose.onNodeWithText("Satz 1 · Wiederholungen: 099 · Last: 77 kg").assertDoesNotExist()
            compose.onNodeWithText("Satz 1 · Wiederholungen: unbekannt · Last: 0,0 kg").assertDoesNotExist()
            save("correction", original.copy(sets = listOf(original.sets.first(), ManualWorkoutSetInput("Zug", "008", "040,00")),
                correctionReason = "Satz geprüft"), previous = first)
            present("Satz 2 · Wiederholungen: 008 · Last: 040,00 kg")
            compose.onNodeWithText("Satz 2 · Wiederholungen: 004 · Last: 7,000 kg").assertDoesNotExist()
            present("Manuell · Gerät: Seilzug A · Bedingungen: sitzend")
            present("Manuell · Gerät: Gerät B · Bedingungen: unbekannt")
            val versions = db.manualWorkoutDao().versions()
            val sets = db.manualWorkoutDao().sets()
            select("„Zug“ · Rudern")
            present("Satz 1 · Wiederholungen: unbekannt · Last: 0,0 kg")
            compose.onNodeWithText("Satz 2 · Wiederholungen: 008 · Last: 040,00 kg").assertDoesNotExist()
            assertEquals(versions, db.manualWorkoutDao().versions())
            assertEquals(sets, db.manualWorkoutDao().sets())
            assertEquals(food, store.operations().first())
        } finally {
            store.purgeManualWorkouts("$prefix-cleanup", true)
        }
    }
}
