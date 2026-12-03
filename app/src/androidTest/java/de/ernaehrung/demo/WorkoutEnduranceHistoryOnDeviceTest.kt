package de.ernaehrung.demo

import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkoutEnduranceHistoryOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Before fun unlock() = prepareUnlockedTestDevice()

    @Test fun selectedSportKeepsCurrentOriginalDurationAndDistanceSeparateFromLegacyAndImport() = runBlocking {
        assertTrue("Requires disposable emulator", Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val origin = FitnessHealthPolicy.SAMSUNG_PACKAGE
        assertTrue(db.manualWorkoutDao().versions().isEmpty() && db.foodDao().legacyTrainingEvents().isEmpty())
        assertTrue(db.healthDao().history(origin).isEmpty())
        val store = FoodStore(db)
        val prefix = "synthetic-endurance-${UUID.randomUUID()}"
        suspend fun save(key: String, input: ManualWorkoutInput, previous: String? = null, legacy: String? = null): String {
            store.beginManualWorkout("$prefix-$key")
            return store.saveManualWorkout("$prefix-$key", input, previous, legacy, true)
        }
        fun present(label: String) {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(label).performScrollTo().assertIsDisplayed()
        }
        fun choose(sport: String) {
            compose.onNodeWithText("Sportart im Verlauf").performScrollTo().performClick()
            compose.onNodeWithText("„$sport“").performScrollTo().performClick()
        }
        val day = FitnessTimestampInput("2025-03-30", "09:00", "Europe/Berlin")
        val original = ManualWorkoutInput("Laufen", day, durationMinutes = "020,10", distanceMetres = "4000", device = "Gerät A")
        val food = db.foodDao().operationCount()
        try {
            val first = save("first", original)
            save("second", original.copy(time = FitnessTimestampInput("2025-03-29"), durationMinutes = null,
                distanceMetres = "0,000", device = "Gerät B", conditions = "Bahn"))
            save("other", original.copy(sport = "Laufen (Laufband)", durationMinutes = "0,000", distanceMetres = null))
            for ((id, minutes) in listOf("unchanged" to 33, "corrected" to 97)) {
                db.openHelper.writableDatabase.execSQL("INSERT INTO training_events(id,occurredAt,sport,durationMinutes,source,quality,recordedAt) VALUES(?,1,'Laufen',?,'USER','UNKNOWN',1)",
                    arrayOf("$prefix-$id", minutes))
            }
            save("from-legacy", original.copy(time = FitnessTimestampInput("2025-03-27"), durationMinutes = "18,25",
                distanceMetres = null, correctionReason = "Original geprüft"), legacy = "$prefix-corrected")
            // The actual source interval overlaps the manual run. Its elapsed span is not an original duration.
            val start = Instant.parse("2025-03-30T07:00:00Z").toEpochMilli()
            val capture = start + 3_600_000
            val date = Instant.ofEpochMilli(start).atZone(ZoneOffset.UTC).toLocalDate()
            val record = FitnessSourceRecord(prefix, FitnessRecordKind.WORKOUT, origin, start, start + 720_000,
                0, 0, capture - 1, null, 1, null, null, null, 0, exerciseType = 0, title = "Laufen")
            val source = object : FitnessHealthSource {
                override val requiredPermissions = FitnessHealthPolicy.REQUIRED_PERMISSIONS
                override fun availability() = FitnessHealthSource.Availability.AVAILABLE
                override suspend fun grantedPermissions() = requiredPermissions
                override suspend fun readSnapshot() = FitnessHealthSnapshot(origin, capture - 86_400_000, capture, capture,
                    listOf(record), date.toString(), "UTC", date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), capture, null)
            }
            store.enableFitnessImport("$prefix-enable", true, true)
            store.syncFitness("$prefix-import", source)
            store.enableFitnessImport("$prefix-stop", false, true)
            assertEquals(1, db.healthDao().latest(origin).size)
            compose.onNodeWithTag("workspace_tab_MORE").performClick()
            compose.onNodeWithTag("workspace_go_TRAINING").performScrollTo().performClick()
            present("Sportverlauf · Dauer und Distanz")
            compose.onNodeWithText("Sportverlauf · Dauer und Distanz").performClick()
            choose("Laufen")
            present("Dauer: 020,10 min · Distanz: 4000 m")
            present("Durchschnittstempo: 5:02 min/km")
            compose.onAllNodesWithText("Durchschnittstempo:", substring = true).assertCountEquals(1)
            present("Dauer: unbekannt · Distanz: 0,000 m")
            present("Gerät: Gerät B · Bedingungen: Bahn")
            present("Frühere Erfassungen · ursprünglicher Ortstag unbekannt")
            present("Dauer: 33 min · Distanz: unbekannt")
            present("2025-03-27 · Uhrzeit unbekannt · Korrigierter Alteintrag · Version 1")
            compose.onNodeWithText("Dauer: 97 min · Distanz: unbekannt").assertDoesNotExist()
            compose.onNodeWithText("Dauer: 12 min · Distanz: unbekannt").assertDoesNotExist()
            save("backdated", original.copy(time = FitnessTimestampInput("2025-03-28"), durationMinutes = "021,500",
                distanceMetres = "04001,00", correctionReason = "Dauer und Datum geprüft"), first)
            present("2025-03-28 · Uhrzeit unbekannt · Manuell korrigiert · Version 2")
            present("Dauer: 021,500 min · Distanz: 04001,00 m")
            present("Durchschnittstempo: 5:22 min/km")
            compose.onNodeWithText("Durchschnittstempo: 5:02 min/km").assertDoesNotExist()
            compose.onNodeWithText("Dauer: 020,10 min · Distanz: 4000 m").assertDoesNotExist()
            val latest = store.trainingJournal().first()
            choose("Laufen (Laufband)")
            present("Dauer: 0,000 min · Distanz: unbekannt")
            compose.onAllNodesWithText("Durchschnittstempo:", substring = true).assertCountEquals(0)
            compose.onNodeWithText("Dauer: 021,500 min · Distanz: 04001,00 m").assertDoesNotExist()
            assertEquals(latest, store.trainingJournal().first())
            assertEquals(food, db.foodDao().operationCount())
        } finally {
            store.purgeManualWorkouts("$prefix-clear-training", true)
            store.purgeLocalFitnessImport("$prefix-clear-import", true)
        }
    }
}
