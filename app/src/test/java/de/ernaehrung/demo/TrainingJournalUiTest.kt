package de.ernaehrung.demo

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.data.local.*
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrainingJournalUiTest {
    @get:Rule(order = 0) val database: org.junit.rules.TestRule = IsolatedWorkspaceDatabase()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<MainActivity>()
    private fun waitTag(tag: String) = compose.waitUntil(25_000) {
        compose.waitForIdle(); compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
    }
    private fun tap(tag: String) {
        waitTag(tag)
        if (tag.startsWith("workspace_tab_")) compose.onNodeWithTag(tag).performClick()
        else compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    @Test fun defaultJournalExposesPreservedLegacySetsAndLatestSourceOverlapsWithoutWritingOrInventingLegacyIntervals() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val at = System.currentTimeMillis() - 3_000L
        val origin = FitnessHealthPolicy.SAMSUNG_PACKAGE
        db.openHelper.writableDatabase.execSQL("""INSERT INTO training_events (id,occurredAt,sport,durationMinutes,
            intensity,perceivedExertion,estimatedKcal,energySource,note,source,quality,recordedAt)
            VALUES ('journal-legacy',?,'Synthetisches Krafttraining',NULL,NULL,0,0.0,NULL,'Originalnotiz','USER','ESTIMATED',?)""", arrayOf(at - 86_400_000L, at))
        db.openHelper.writableDatabase.execSQL("""INSERT INTO training_sets(id,trainingId,exercise,position,repetitions,loadKg)
            VALUES ('journal-set-zero','journal-legacy','Zweiter Satz',2,0,0.0),
            ('journal-set-unknown','journal-legacy','Erster Satz',1,NULL,NULL)""")
        fun workout(id: String, start: Long, end: Long) = FitnessSourceRecord(id, FitnessRecordKind.WORKOUT, origin,
            start, end, 7200, null, at - 1L, null, 0L, "CI SYNTHETIC", "No Watch proof", null, 0,
            exerciseType = 0, title = "Synthetisches Training $id", notes = "Lokale synthetische Quellnotiz")
        val a = workout("journal-a", at - 120_000L, at - 60_000L)
        val b = workout("journal-b", at - 90_000L, at - 30_000L)
        var records = listOf(a, b)
        var reads = 0
        val provider = object : FitnessHealthSource {
            override val requiredPermissions = FitnessHealthPolicy.REQUIRED_PERMISSIONS
            override fun availability() = FitnessHealthSource.Availability.AVAILABLE
            override suspend fun grantedPermissions() = requiredPermissions
            override suspend fun readSnapshot(): FitnessHealthSnapshot {
                reads++
                val zone = ZoneId.of("Europe/Berlin"); val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
                return FitnessHealthSnapshot(origin, at - Duration.ofDays(28).toMillis(), at, at + reads - 1L, records,
                    day.toString(), zone.id, day.atStartOfDay(zone).toInstant().toEpochMilli(), at, null)
            }
            override suspend fun readWorkoutDuration(query: FitnessWorkoutDurationQuery) = FitnessWorkoutDurationSnapshot(
                sourcePackage = origin, windowStart = query.startAt, windowEnd = query.endAt, capturedAt = System.currentTimeMillis(),
                records = listOf(a), durationMillis = 0, status = FitnessWorkoutDurationStatus.AVAILABLE)
        }
        store.enableFitnessImport("journal-enable", true, true); store.syncFitness("journal-sync", provider)
        store.enableFitnessImport("journal-stop", false, true)
        val foodBefore = store.operations().first()
        val legacyBefore = db.foodDao().legacyTrainingEvents(); val setsBefore = db.foodDao().legacyTrainingSets()
        val authBefore = db.healthDao().state(origin); val healthBefore = db.healthDao().history(origin)
        tap("workspace_tab_MORE"); tap("workspace_go_TRAINING")
        waitTag("training_overlap_journal-a")
        compose.onNodeWithTag("training_overlap_journal-a").performScrollTo().assertTextContains("1 weiterem", substring = true)
        compose.onNodeWithTag("training_legacy_energy_journal-legacy").performScrollTo().assertTextContains("0.0 kcal", substring = true)
        compose.onNodeWithTag("training_set_journal-set-unknown").performScrollTo().assertTextContains("Last Unbekannt", substring = true)
        compose.onNodeWithTag("training_set_journal-set-zero").performScrollTo().assertTextContains("Wiederholungen 0 · Last 0.0 kg", substring = true)
        assertEquals(listOf("journal-set-unknown", "journal-set-zero"), setsBefore.map { it.id })
        compose.activityRule.scenario.recreate(); waitTag("training_overlap_journal-a")
        assertEquals(1, reads); assertEquals(foodBefore, store.operations().first())
        assertEquals(authBefore, db.healthDao().state(origin)); assertEquals(healthBefore, db.healthDao().history(origin))
        records = listOf(a)
        store.enableFitnessImport("journal-enable-again", true, true); store.syncFitness("journal-rescan", provider)
        store.readFitnessWorkoutDuration("journal-duration", provider, db.healthDao().latestWorkout(origin, a.externalId)!!.durationTarget())
        store.enableFitnessImport("journal-stop-again", false, true)
        compose.waitUntil(25_000) {
            compose.onAllNodes(hasTestTag("fitness_workout_duration_journal-a") and hasText("Trainingszeit im Quellzeitfenster laut Health Connect: 0 s")).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("fitness_workout_duration_read_journal-a").performScrollTo().assertIsNotEnabled()
        compose.waitUntil(25_000) { compose.onAllNodesWithTag("training_overlap_journal-a").fetchSemanticsNodes().isEmpty() }
        waitTag("training_missing_count")
        compose.onNodeWithTag("training_imported_count").performScrollTo().assertTextEquals("1 in der lokalen Kopie sichtbare Trainings")
        assertEquals(legacyBefore, db.foodDao().legacyTrainingEvents()); assertEquals(setsBefore, db.foodDao().legacyTrainingSets())
        assertEquals(foodBefore, store.operations().first()); assertEquals(2, reads)
        tap("training_open_fitness"); tap("fitness_open_training"); waitTag("training_journal")
        assertEquals(2, reads)
        store.purgeLocalFitnessImport("journal-purge", true)
        compose.waitUntil(25_000) {
            compose.onAllNodes(hasTestTag("training_imported_count") and hasText("0 in der lokalen Kopie sichtbare Trainings")).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("training_imported_journal-a").assertDoesNotExist()
        compose.onNodeWithTag("training_legacy_journal-legacy").assertExists()
        assertTrue(db.healthDao().history(origin).isEmpty())
        assertEquals(legacyBefore, db.foodDao().legacyTrainingEvents()); assertEquals(setsBefore, db.foodDao().legacyTrainingSets())
        assertEquals(foodBefore, store.operations().first())
    }
    @Test fun sourceWindowShowsStoredOffsetsAcrossAClockChangeAndUsesUtcForUnknownSourceTimes() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val captured = Instant.parse("2025-10-26T06:00:00Z").toEpochMilli()
        val store = FoodStore(db) { captured + 5_000L }
        val start = Instant.parse("2025-10-26T00:30:00Z").toEpochMilli()
        val end = Instant.parse("2025-10-26T01:45:00Z").toEpochMilli()
        val workout = healthWorkout().copy(startAt = start, endAt = end, startOffsetSeconds = 7_200,
            endOffsetSeconds = 3_600, sourceModifiedAt = captured - 1_000L)
        val coreSource = SyntheticHealthSource(healthSnapshot(captured, listOf(workout), aggregate = null))
        store.enableFitnessImport("source-offset-enable", true, true)
        store.syncFitness("source-offset-import", coreSource)
        val extraSource = SyntheticExtraSource().also { source ->
            source.response = { query ->
                val heart = syntheticExtraRecord(query, HealthExtraKind.HEART_RATE).copy(
                    sourcePackage = workout.sourcePackage, startAt = start, endAt = end,
                    startOffsetSeconds = null, endOffsetSeconds = 3_600,
                    samples = listOf(HealthExtraSample(start + 500L, bpm = 71)))
                HealthExtraSnapshot(query = query, capturedAt = query.requestedAt, records = listOf(heart))
            }
        }
        store.authorizeHealthExtra("source-offset-extra-enable",
            HealthExtraSelection(setOf(HealthExtraKind.HEART_RATE)), extraSource, true)
        store.syncHealthExtra("source-offset-extra-import", extraSource)
        val foodBefore = db.foodDao().operationCount()

        tap("workspace_tab_MORE")
        tap("workspace_go_TRAINING")
        tap("journal_source_window_${workout.externalId}")
        waitTag("workout_source_bounds")
        compose.onNodeWithTag("workout_source_bounds").performScrollTo().assertTextEquals(
            "Quellzeitfenster: 2025-10-26T02:30+02:00 bis 2025-10-26T02:45+01:00")
        compose.onNodeWithTag("workout_source_interval_HEART_RATE").performScrollTo().assertTextEquals(
            "Originalintervall: 2025-10-26T00:30:00Z (UTC; Quellversatz unbekannt) bis 2025-10-26T02:45+01:00")
        tap("workout_source_expand_HEART_RATE")
        compose.onNodeWithText("Originalpunkt 1: 2025-10-26T00:30:00.500Z (UTC; Quellversatz unbekannt) · 71 bpm")
            .performScrollTo().assertIsDisplayed()
        assertEquals(1, coreSource.reads.get())
        assertEquals(1, extraSource.reads)
        assertEquals(foodBefore, db.foodDao().operationCount())
    }

    @Test fun correctionFromScrolledJournalRevealsTheEditorWithoutAnotherGesture() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        val manual = (1..8).map { day ->
            val key = "correction-reveal-$day"
            store.beginManualWorkout(key)
            val date = "2020-01-${day.toString().padStart(2, '0')}"
            store.saveManualWorkout(key, ManualWorkoutInput("Synthetisches Krafttraining", FitnessTimestampInput(date)),
                null, null, true)
        }
        db.openHelper.writableDatabase.execSQL("""INSERT INTO training_events (id,occurredAt,sport,durationMinutes,
            intensity,perceivedExertion,estimatedKcal,energySource,note,source,quality,recordedAt)
            VALUES ('correction-reveal-legacy',0,'Früheres Training',NULL,NULL,NULL,NULL,NULL,NULL,'USER','ESTIMATED',0)""")

        tap("workspace_tab_MORE")
        tap("workspace_go_TRAINING")
        for (row in listOf("workout_correct_${manual.first()}", "workout_correct_legacy_correction-reveal-legacy")) {
            tap(row)
            waitTag("workout_editor_title")
            val closeEditor = hasText("Formular schließen") and isEnabled()
            compose.waitUntil(25_000) {
                compose.waitForIdle()
                compose.onAllNodes(closeEditor).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithTag("workout_editor_title").assertIsDisplayed()
                .assertTextEquals("Trainingskorrektur · Original bleibt erhalten")
            compose.onNode(closeEditor).performScrollTo().performClick()
        }
    }

    @Test fun moreTrainingsOnlyAppearsWhenAnotherVisibleRowExistsAfterALegacyCorrection() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val store = FoodStore(db)
        for (index in 0..20) {
            db.openHelper.writableDatabase.execSQL(
                """INSERT INTO training_events (id,occurredAt,sport,source,quality,recordedAt)
                   VALUES (?,?,'Synthetischer Lauf','USER','UNKNOWN',?)""",
                arrayOf("page-$index", index.toLong(), index.toLong()))
        }
        tap("workspace_tab_MORE")
        tap("workspace_go_TRAINING")
        waitTag("training_legacy_page-20")
        val more = compose.onNodeWithTag("training_more_legacy")
        compose.onNodeWithTag("training_legacy_page-0").assertDoesNotExist()
        more.performScrollTo().assertTextEquals("Weitere frühere Trainings anzeigen").performClick()
        compose.onNodeWithTag("training_legacy_page-0").assertExists()
        more.assertDoesNotExist()

        compose.activityRule.scenario.recreate()
        waitTag("training_legacy_page-20")
        more.assertExists()
        val key = "page-correction"
        store.beginManualWorkout(key)
        val row = store.saveManualWorkout(key, ManualWorkoutInput("Synthetischer Lauf",
            FitnessTimestampInput("2020-01-02"), correctionReason = "Originaldatum geprüft"), null, "page-20", true)
        waitTag("training_manual_$row")
        compose.onNodeWithTag("training_legacy_page-20").assertDoesNotExist()
        compose.onNodeWithTag("training_legacy_page-0").assertExists()
        more.assertDoesNotExist()
        assertEquals(21, db.foodDao().legacyTrainingEvents().size)
        assertEquals(row, db.manualWorkoutDao().versions().single().id)
    }

    @Test fun journalLoadsMoreOnlyInTheSelectedSourceSection() = runBlocking {
        val db = FoodDatabase.localSandbox(compose.activity.applicationContext)
        val now = Instant.parse("2025-11-02T12:00:00Z").toEpochMilli()
        val store = FoodStore(db) { now }
        val imported = (1..21).map { day ->
            val start = now - day * 90_000L
            healthWorkout().copy(externalId = "section-import-$day", startAt = start, endAt = start + 60_000L,
                sourceModifiedAt = now - 1L)
        }
        val source = SyntheticHealthSource(healthSnapshot(now, imported, aggregate = null))
        store.enableFitnessImport("section-import-enable", true, true)
        store.syncFitness("section-import-sync", source)
        store.enableFitnessImport("section-import-stop", false, true)
        for (day in 1..21) {
            val key = "section-manual-$day"
            val date = "2021-03-${day.toString().padStart(2, '0')}"
            store.beginManualWorkout(key)
            store.saveManualWorkout(key, ManualWorkoutInput("Synthetischer Lauf", FitnessTimestampInput(date)),
                null, null, true)
            db.openHelper.writableDatabase.execSQL(
                """INSERT INTO training_events (id,occurredAt,sport,source,quality,recordedAt)
                   VALUES (?,?,'Synthetisches früheres Training','USER','UNKNOWN',?)""",
                arrayOf("section-legacy-$day", day.toLong(), day.toLong()))
        }
        val snapshot = store.trainingJournal().first()
        val visibleImports = snapshot.imported.filter { it.visible }
        assertEquals(21, visibleImports.size)
        assertEquals(21, snapshot.manualLatest.size)
        assertEquals(21, snapshot.legacy.size)
        val pages = listOf(
            "training_more_imported" to "training_imported_${visibleImports.last().externalId}",
            "training_more_manual" to "training_manual_${snapshot.manualLatest.last().id}",
            "training_more_legacy" to "training_legacy_${snapshot.legacy.last().id}"
        )
        val foodBefore = db.foodDao().operationCount()

        tap("workspace_tab_MORE")
        tap("workspace_go_TRAINING")
        pages.forEach { (button, hiddenRow) ->
            waitTag(button)
            compose.onNodeWithTag(hiddenRow).assertDoesNotExist()
        }
        pages.forEachIndexed { index, (button, hiddenRow) ->
            tap(button)
            compose.onNodeWithTag(hiddenRow).assertExists()
            compose.onNodeWithTag(button).assertDoesNotExist()
            pages.drop(index + 1).forEach { (otherButton, otherRow) ->
                compose.onNodeWithTag(otherButton).assertExists()
                compose.onNodeWithTag(otherRow).assertDoesNotExist()
            }
        }
        assertEquals(1, source.reads.get())
        assertEquals(foodBefore, db.foodDao().operationCount())
        assertEquals(snapshot, store.trainingJournal().first())
    }
}
