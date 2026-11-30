package de.ernaehrung.demo

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.ernaehrung.demo.data.integration.RecipeCatalogEvidence
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate
import de.ernaehrung.demo.data.integration.RecipeOfflineDraftGenerator
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.screens.RecipeDraftImportPanel
import de.ernaehrung.demo.ui.screens.LocalDataContent
import de.ernaehrung.demo.ui.LocalDataViewModel
import java.io.File
import java.security.KeyStore
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Must run on an Android emulator/device, not Robolectric.
 * Test-only JCA attestation is NOT an Android credential gesture; that
 * manual/hardware gate remains open. No production data or network provider.
 */
@RunWith(AndroidJUnit4::class)
class RecipeOnDeviceEndToEndTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun unlockFixtureDevice() = prepareUnlockedTestDevice()

    @Test fun offlineComposeProposalCannotBypassManualReviewOrSave() {
        var reviews = 0
        compose.runOnUiThread {
            compose.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(
                            catalog = emptyList(),
                            checkpointStore = object : RecipeDraftEncryptedImportCheckpoint {
                                override fun save(json: String) = Unit
                                override fun load(): String? = null
                                override fun discard() = Unit
                            },
                            evidenceCheckpointStore = object : RecipeDraftEncryptedEvidenceCheckpoint {
                                override fun save(form: RecipeDraftEvidenceForm) = Unit
                                override fun load(): RecipeDraftEvidenceForm? = null
                                override fun discard() = Unit
                            },
                            onInvalidate = {},
                            onDiscardPending = {},
                            onReview = { _, _, _, _ -> reviews++ }
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Rezeptvorschläge und JSON-Import")
            .performClick()
        compose.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
        compose.onNodeWithText("Entwurf:", substring = true).assertExists()
        compose.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
        compose.onNodeWithTag("recipe_draft_save_confirmed").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, reviews) }
    }

    @Test fun weighedPiecePreviewShowsCurrentVersionAndConversionBeforeConsent() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(target, FoodDatabase::class.java).build()
        val store = FoodStore(db)
        val model = LocalDataViewModel(store)
        val formFocus = FocusRequester()
        var formFocused = false
        fun finishEditing() {
            // Returning from the picker can restore focus to the first text field and reopen Gboard.
            // Give focus to the non-editable form and wait for the actual IME insets to settle.
            compose.runOnUiThread {
                formFocus.requestFocus()
                val window = compose.activity.window
                WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
            }
            var hiddenSince: Long? = null
            compose.waitUntil(10_000) {
                val hidden = compose.runOnUiThread {
                    formFocused && ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                        ?.isVisible(WindowInsetsCompat.Type.ime()) == false
                }
                val now = SystemClock.uptimeMillis()
                hiddenSince = if (hidden) hiddenSince ?: now else null
                hiddenSince?.let { now - it >= 500 } == true
            }
        }
        fun tap(tag: String) {
            val enabled = hasTestTag(tag) and isEnabled()
            compose.waitUntil(25_000) { compose.onAllNodes(enabled).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        }
        try {
            val product = ProductInput("Apfel", packageAmount = 500_000L, source = Source.USER, quality = Quality.CONFIRMED)
            val original = store.rememberProduct("piece-product", product)
            val productId = requireNotNull(db.foodDao().version(original)).productId
            val version = store.rememberProduct("piece-revision", product.copy(name = "Apfel geprüft"),
                productId, "Neue Produktfassung", original)
            val baseline = db.foodDao().operationCount()
            compose.runOnUiThread { compose.activity.setContent { DemoTheme {
                Column(Modifier.focusRequester(formFocus).onFocusChanged { formFocused = it.isFocused }
                    .focusable().systemBarsPadding().imePadding().verticalScroll(rememberScrollState())) {
                    LocalDataContent(model, "Küche")
                }
            } } }
            val raw = """
                {"contractVersion":"1.0.0-draft","messageType":"recipe.draft",
                 "meta":{"producer":"synthetic","traceId":"native-pieces","createdAt":"${OffsetDateTime.now()}"},
                 "payload":{"draftId":"native-pieces","title":"Apfelstücke","portionCount":2,
                   "ingredients":[{"label":"Apfel","foodTypeId":"apple","sourceStatus":"CONFIRMED",
                     "quantity":{"amount":3,"unit":"piece","basis":"PIECE","confirmed":true}}],
                   "steps":["Waschen"],"flags":{"considerStock":false,"considerShopping":false,"considerOffers":false},
                   "warnings":[],"status":"DRAFT"}}
            """.trimIndent()
            compose.waitUntil(25_000) { compose.onAllNodes(hasText("Rezeptvorschläge und JSON-Import")).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText("Rezeptvorschläge und JSON-Import").performScrollTo().performClick()
            compose.onNodeWithTag("recipe_draft_json").performScrollTo().performTextReplacement(raw)
            finishEditing()
            tap("recipe_draft_json_inspect")
            val weight = "recipe_draft_piece_mass_apple"
            compose.waitUntil(25_000) { compose.onAllNodes(hasTestTag(weight)).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithTag(weight).assertIsNotEnabled()
            val picker = "Unabhängig geprüfte Katalogversion"
            val currentVersion = "Apfel geprüft · v2 · $version"
            compose.onNodeWithText(picker).performScrollTo().performClick()
            compose.onNode(hasText(currentVersion) and hasAnyAncestor(isPopup())).performClick()
            compose.waitUntil(10_000) { compose.onAllNodes(isPopup()).fetchSemanticsNodes().isEmpty() }
            compose.onNode(hasText(picker) and hasText(currentVersion)).assertExists()
            finishEditing()
            tap("recipe_draft_basis_apple_PIECE")
            compose.onNodeWithTag("recipe_draft_basis_apple_PIECE").assertIsSelected()
            tap("recipe_draft_state_apple_RAW")
            compose.onNodeWithTag("recipe_draft_state_apple_RAW").assertIsSelected()
            compose.onNodeWithTag(weight).assertIsEnabled()
            val reviewCheckbox = compose.onNodeWithTag("recipe_draft_manual_review_checkbox")
            fun review() {
                reviewCheckbox.assertIsOff()
                tap("recipe_draft_manual_review_checkbox")
                reviewCheckbox.assertIsOn()
                tap("recipe_draft_manual_review")
            }
            review()
            val missing = "Das gewogene Gewicht je Stück fehlt für die geprüfte Produktversion."
            compose.waitUntil(25_000) { compose.onAllNodes(hasText(missing)).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(missing).performScrollTo().assertIsDisplayed()
            reviewCheckbox.assertIsOff()
            compose.onNodeWithTag("recipe_draft_consent_confirm").assertDoesNotExist()
            compose.onNodeWithTag(weight).performScrollTo().performTextReplacement("37,125")
            finishEditing()
            review()
            val note = "Mengenbasis · RAW / PIECE · 3 Stück × 37,125 g/Stück (bestätigt)"
            compose.waitUntil(25_000) { compose.onAllNodes(hasText(note)).fetchSemanticsNodes().size == 1 }
            reviewCheckbox.assertIsOff()
            compose.onNodeWithText("Artikelversion $version · Menge in bestätigter Basiseinheit: 111,375")
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(note).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("recipe_draft_consent_checkbox").assertIsOff()
            compose.onNodeWithTag("recipe_draft_consent_confirm").assertIsNotEnabled()
            assertEquals(RecipeDraftHostGate.Status.READY_FOR_EXPLICIT_SAVE, model.recipeDraftConsentState.value.review?.status)
            assertNull(model.recipeDraftConsentState.value.recordedDigest)
            assertEquals(baseline, db.foodDao().operationCount())
            assertTrue(db.foodDao().observeRecipes().first().isEmpty())
            assertTrue(db.foodDao().stockMovementSnapshotRows().isEmpty())
        } catch (failure: Throwable) {
            val state = model.recipeDraftConsentState.value
            val review = state.review
            val importMessages = runCatching {
                compose.onAllNodes(hasTestTag("recipe_draft_import_error")).fetchSemanticsNodes().take(3)
                    .flatMap { it.config[SemanticsProperties.Text] }.joinToString { it.text }.take(500)
            }.getOrElse { "Unavailable (${it.javaClass.simpleName})" }
            android.util.Log.e("EG_RECIPE_PIECE", "busy=${state.busy} review=${review?.status} " +
                "blockers=${review?.blockers} gaps=${review?.gaps} error=${state.error} importMessages=$importMessages")
            captureDeviceFailureEvidence("recipe-piece-review")
            throw failure
        } finally {
            compose.runOnUiThread { compose.activity.setContent {} }
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
            db.close()
        }
    }

    @Test fun offlineDraftToAttestedRoomSaveProductionSeparateConsumptionAndRestart() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "recipe-device-e2e-" + UUID.randomUUID() + ".db"
        var clock = System.currentTimeMillis()
        val day = LocalDate.now(ZoneId.of("Europe/Berlin")).toString()
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val verifier = RecipeActionProofVerifier { proof, key, digest, at ->
            RecipeActionProofPayload.fresh(proof, key, digest, at) &&
                runCatching {
                    Signature.getInstance("SHA256withECDSA").run {
                        initVerify(keyPair.public)
                        update(RecipeActionProofPayload.bytes(proof))
                        verify(Base64.getDecoder().decode(proof.signatureBase64))
                    }
                }.getOrDefault(false)
        }
        fun open(): FoodDatabase =
            Room.databaseBuilder(target, FoodDatabase::class.java, databaseName)
                .addMigrations(
                    FoodMigrations.MIGRATION_1_2, FoodMigrations.MIGRATION_2_3,
                    FoodMigrations.MIGRATION_3_4, FoodMigrations.MIGRATION_4_5,
                    FoodMigrations.MIGRATION_5_6, FoodMigrations.MIGRATION_6_7,
                    FoodMigrations.MIGRATION_7_8, FoodMigrations.MIGRATION_8_9, FoodMigrations.MIGRATION_9_10, FoodMigrations.MIGRATION_10_11, FoodMigrations.MIGRATION_11_12
                ).build()
        var db = open()
        try {
            var store = FoodStore(db, { clock }, verifier)
            val ingredients = RecipeOfflineDraftGenerator.ingredientsFor(0)
            val versions = ingredients.associate { line ->
                line.foodTypeId to store.rememberProduct(
                    "device-product-" + line.foodTypeId,
                    ProductInput(line.label, source = Source.USER, quality = Quality.CONFIRMED)
                )
            }
            val location = store.addLocation("device-location", "Küche", true)
            val batches = ingredients.associate { line ->
                line.foodTypeId to store.receive(
                    "device-stock-" + line.foodTypeId,
                    BatchInput(versions.getValue(line.foodTypeId), location, 500_000L,
                        day, release = ReleaseStatus.RELEASED), true
                )
            }
            clock += 2_000L
            val json = RecipeOfflineDraftGenerator.generate(
                2, 0, OffsetDateTime.ofInstant(Instant.ofEpochMilli(clock - 1_000L),
                    ZoneOffset.UTC), "device-draft-1"
            )
            val flags = RecipeDraftHostGate.Flags(false, false, false)
            val request = RecipeDraftHostGate.Request(
                flags, 2, setOf("ALLERGEN:SOY"), userConfirmedRecipeSave = true
            )
            val states = ingredients.associate { line ->
                line.foodTypeId to if (line.foodTypeId.startsWith("cooked-"))
                    RecipeDraftHostGate.State.COOKED else RecipeDraftHostGate.State.RAW
            }
            val facts = ingredients.associate { line ->
                val version = requireNotNull(db.foodDao().version(
                    versions.getValue(line.foodTypeId)))
                line.foodTypeId to RecipeCatalogEvidence.ConfirmedLine(
                    line.foodTypeId, version.id, version.revision, version.recordedAt,
                    clock, BaseUnit.GRAM,
                    if (line.basis == "DRAINED") RecipeDraftHostGate.Basis.DRAINED
                    else RecipeDraftHostGate.Basis.NET,
                    states.getValue(line.foodTypeId),
                    allergens = mapOf("SOY" to false)
                )
            }
            val before = db.foodDao().operationCount()
            val review = store.previewRecipeDraftV1(json, request, facts, states)
            assertEquals(RecipeDraftHostGate.Status.READY_FOR_EXPLICIT_SAVE, review.status)
            assertNotNull(review.input)
            assertEquals(before, db.foodDao().operationCount())
            assertEquals(0, db.foodDao().consumptionCount())
            val key = "device-recipe-save"
            assertTrue(runCatching {
                store.saveReviewedRecipeDraftV1(key, json, request, facts, states,
                    review, true)
            }.isFailure)
            val digest = requireNotNull(review.approvalBasisDigest)
            val nonce = store.beginRecipeDraftCredentialAction(key, digest)
            val unsigned = RecipeActionProof(key, digest, clock, nonce, "")
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(keyPair.private)
                update(RecipeActionProofPayload.bytes(unsigned))
                sign()
            }
            val proof = unsigned.copy(
                signatureBase64 = Base64.getEncoder().encodeToString(signature)
            )
            assertEquals(digest, store.recordReviewedRecipeDraftV1Consent(
                key, json, request, facts, states, review, true, actionProof = proof
            ))
            val recipe = store.saveReviewedRecipeDraftV1(
                key, json, request, facts, states, review, true
            )
            assertNotNull(db.foodDao().recipeVersion(recipe))
            assertEquals(0, db.foodDao().consumptionCount())
            val allocations = ingredients.map { line ->
                Allocation(batches.getValue(line.foodTypeId),
                    line.amountPerPortion * 2_000L)
            }
            val production = ProductionInput(
                recipe, 2_000L, allocations, location, day, true,
                "Kühlplatz und Behälter ausdrücklich geprüft",
                release = ReleaseStatus.RELEASED
            )
            assertTrue(runCatching {
                store.produce("device-cook-unconfirmed", production, false)
            }.isFailure)
            val output = store.produce("device-cook", production, true)
            assertEquals(0, db.foodDao().consumptionCount())
            val outputVersion = requireNotNull(db.foodDao().batch(output)).versionId
            val meal = ConsumptionInput(
                outputVersion, day, "Mittag", 1_000L,
                listOf(Allocation(output, 1_000L))
            )
            assertTrue(runCatching {
                store.consume("device-eat-unconfirmed", meal, false)
            }.isFailure)
            store.consume("device-eat", meal, true)
            assertEquals(1, db.foodDao().activeConsumptionCount())
            assertEquals(1_000L, db.foodDao().balance(output))
            assertTrue(db.foodDao().allPaidPrices().isEmpty())

            // Reopen the real on-device SQLite database: no destructive migration,
            // no duplicate recipe, production or consumption on idempotent retry.
            db.close()
            db = open()
            store = FoodStore(db, { clock }, verifier)
            assertEquals(recipe, store.saveReviewedRecipeDraftV1(
                key, json, request, facts, states, review, true
            ))
            assertEquals(output, store.produce("device-cook", production, true))
            store.consume("device-eat", meal, true)
            assertEquals(1, db.foodDao().activeConsumptionCount())
            assertEquals(1_000L, db.foodDao().balance(output))
            assertEquals(1, db.foodDao().observeRecipes().first().size)
            assertEquals(0, target.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        } finally {
            db.close()
            target.deleteDatabase(databaseName)
        }
    }

    @Test fun offlineRestrictionServingEditRevokesEncryptedDraftOnRealAndroid() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val unique = UUID.randomUUID().toString()
        val alias = "eg.recipe.device.edit." + unique
        val fileName = "recipe-device-edit-" + unique
        val checkpoint = PrivateRecipeDraftEncryptedImportCheckpoint(
            target, System::currentTimeMillis,
            { PrivateRecipeDraftEncryptedImportCheckpoint.androidKey(alias) },
            fileName
        )
        val privateFile = File(target.noBackupFilesDir, fileName)
        var reviews = 0
        try {
            compose.runOnUiThread {
                compose.activity.setContent {
                    DemoTheme {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            RecipeDraftImportPanel(
                                catalog = emptyList(),
                                checkpointStore = checkpoint,
                                evidenceCheckpointStore = object :
                                    RecipeDraftEncryptedEvidenceCheckpoint {
                                    override fun save(form: RecipeDraftEvidenceForm) = Unit
                                    override fun load(): RecipeDraftEvidenceForm? = null
                                    override fun discard() = Unit
                                },
                                onInvalidate = {},
                                onDiscardPending = {},
                                onReview = { _, _, _, _ -> reviews++ }
                            )
                        }
                    }
                }
            }
            compose.onNodeWithText("Rezeptvorschläge und JSON-Import")
                .performClick()
            compose.onNodeWithTag("recipe_offline_restrictions").performScrollTo()
                .performTextReplacement("FOOD:dry-rice")
            compose.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
            compose.onNodeWithTag("recipe_draft_json")
                .assertTextContains("dry-quinoa", substring = true)
            compose.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()

            // The user opts in to encrypted retention. No Room consent or recipe
            // write is possible merely because a proposal was generated or saved.
            compose.onNodeWithTag("recipe_draft_encrypted_save")
                .performScrollTo().performClick()
            compose.waitForIdle()
            assertNotNull(checkpoint.load())
            assertTrue(privateFile.exists())
            assertFalse(privateFile.readText(Charsets.ISO_8859_1).contains("dry-quinoa"))

            // A new serving count revokes the old JSON and encrypted checkpoint,
            // even if the same FOOD exclusion remains selected.
            compose.onNodeWithTag("recipe_offline_portions").performScrollTo()
                .performTextReplacement("3")
            compose.onNodeWithText("Entwurf:", substring = true).assertDoesNotExist()
            compose.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
            compose.waitForIdle()
            assertNull(checkpoint.load())
            assertFalse(privateFile.exists())
            compose.runOnIdle { assertEquals(0, reviews) }

            compose.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
            compose.onNodeWithText("3 Soll-Portionen", substring = true).assertExists()
            compose.onNodeWithTag("recipe_draft_json")
                .assertTextContains("dry-quinoa", substring = true)
            compose.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
            compose.runOnIdle { assertEquals(0, reviews) }
        } finally {
            checkpoint.discard()
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                if (containsAlias(alias)) deleteEntry(alias)
            }
        }
    }

    @Test fun optionalDraftCheckpointUsesAndroidKeystoreNoBackupAndRevocation() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val unique = UUID.randomUUID().toString()
        val alias = "eg.recipe.device.e2e." + unique
        val fileName = "recipe-device-e2e-" + unique
        var now = System.currentTimeMillis()
        val checkpoint = PrivateRecipeDraftEncryptedImportCheckpoint(
            target, { now },
            { PrivateRecipeDraftEncryptedImportCheckpoint.androidKey(alias) },
            fileName
        )
        val privateFile = File(target.noBackupFilesDir, fileName)
        val secret = "PRIVATE-UNCONFIRMED-RECIPE-" + unique
        try {
            assertNull(checkpoint.load())
            checkpoint.save(secret)
            assertTrue(privateFile.exists())
            assertFalse(privateFile.readText(Charsets.ISO_8859_1).contains(secret))
            assertEquals(secret, checkpoint.load())
            now += PrivateRecipeDraftEncryptedImportCheckpoint.MAX_AGE_MS + 1L
            assertNull(checkpoint.load())
            assertFalse(privateFile.exists())
            checkpoint.save(secret)
            checkpoint.discard()
            assertNull(checkpoint.load())
        } finally {
            checkpoint.discard()
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                if (containsAlias(alias)) deleteEntry(alias)
            }
        }
    }

    @Test fun explicitCheckpointReadsRespectActivityStopAndCurrentProductVersions() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val unique = UUID.randomUUID().toString()
        val directory = File(target.noBackupFilesDir, "recipe-device-restore-$unique")
        assertTrue(directory.mkdir())
        val isolated = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
        }
        class HeldRead(val alias: String) {
            val reads = AtomicInteger()
            val readError = AtomicReference<Exception?>()
            val mainKeyAccesses = AtomicInteger()
            val decrypted = CountDownLatch(1)
            val release = CountDownLatch(1)
            val returned = CountDownLatch(1)

            fun key() = PrivateRecipeDraftEncryptedImportCheckpoint.androidKey(alias).also {
                if (Looper.myLooper() == Looper.getMainLooper()) mainKeyAccesses.incrementAndGet()
            }

            // Hold the result only after real AndroidKeyStore decryption has released the file lock.
            fun <T : Any> read(load: () -> T?): T {
                val first = reads.incrementAndGet() == 1
                val value = try {
                    checkNotNull(load()) { "Seeded ciphertext did not decrypt" }
                } catch (exception: Exception) {
                    readError.compareAndSet(null, exception)
                    throw exception
                }
                if (first) {
                    decrypted.countDown()
                    try {
                        if (Looper.myLooper() != Looper.getMainLooper()) {
                            check(release.await(45, TimeUnit.SECONDS))
                        }
                    } finally { returned.countDown() }
                }
                return value
            }

            fun awaitDecryption(kind: String) {
                // The click schedules a LaunchedEffect. Advancing the test clock lets its frame start the IO read.
                try {
                    compose.waitUntil(25_000) { decrypted.count == 0L || readError.get() != null }
                } catch (timeout: ComposeTimeoutException) {
                    throw AssertionError("$kind restore did not decrypt (reader entries=${reads.get()}, " +
                        "main-thread key accesses=${mainKeyAccesses.get()})", timeout)
                }
                readError.get()?.let { throw AssertionError("$kind restore failed before decryption", it) }
                assertEquals("$kind ciphertext was not decrypted", 0L, decrypted.count)
            }
        }
        val jsonRead = HeldRead("eg.recipe.device.restore.json.$unique")
        val evidenceRead = HeldRead("eg.recipe.device.restore.evidence.$unique")
        val jsonStore = PrivateRecipeDraftEncryptedImportCheckpoint(isolated, keyProvider = jsonRead::key)
        val evidenceStore = PrivateRecipeDraftEncryptedEvidenceCheckpoint(isolated, keyProvider = evidenceRead::key)
        val jsonReader = object : RecipeDraftEncryptedImportCheckpoint by jsonStore {
            override fun load() = jsonRead.read(jsonStore::load)
        }
        val evidenceReader = object : RecipeDraftEncryptedEvidenceCheckpoint by evidenceStore {
            override fun load() = evidenceRead.read(evidenceStore::load)
        }
        fun product(id: String, revision: Int) = ProductVersionEntity(
            id = "$id-v$revision", productId = id, revision = revision, name = id, brand = null,
            category = null, barcode = null, baseUnit = BaseUnit.GRAM, packageAmount = null,
            nutritionBasis = 100_000L, energyKcal = null, proteinGrams = null, fatGrams = null,
            carbsGrams = null, source = Source.USER, sourceDetail = null, quality = Quality.CONFIRMED,
            recordedAt = 1L, changeReason = "synthetic device fixture"
        )
        val catalog = mutableStateOf(listOf(product("rice", 1), product("tomato", 1)))
        fun tap(tag: String) = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()
        fun waitText(tag: String, value: String) = compose.waitUntil(25_000) {
            compose.onAllNodes(hasTestTag(tag) and hasText(value, substring = true)).fetchSemanticsNodes().size == 1
        }
        fun editable(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text
        try {
            val raw = RecipeOfflineDraftGenerator.generate(2, 0, OffsetDateTime.now(), "test-restore-$unique")
            jsonStore.save(raw)
            evidenceStore.save(RecipeDraftEvidenceForm(
                recipeDraftEvidenceDigest(raw), mapOf("dry-rice" to "rice-v1", "tomato" to "tomato-v1"),
                mapOf("dry-rice" to "NET"), mapOf("dry-rice" to "RAW"),
                mapOf(("dry-rice" to "SOY") to false, ("tomato" to "SOY") to false),
                "ALLERGEN:SOY,DIET:VEGAN", mapOf(("dry-rice" to "VEGAN") to true)
            ))
            assertTrue(File(directory, "recipe-draft-encrypted-import-v1").isFile)
            assertTrue(File(directory, "recipe-draft-encrypted-evidence-v1").isFile)
            compose.runOnUiThread {
                compose.activity.setContent { DemoTheme {
                    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(catalog.value, checkpointStore = jsonReader,
                            evidenceCheckpointStore = evidenceReader, onInvalidate = {}, onDiscardPending = {},
                            onReview = { _, _, _, _ -> fail("A restore must not initiate review") })
                    }
                } }
            }
            compose.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
            assertEquals(0, jsonRead.reads.get())
            assertEquals(0, evidenceRead.reads.get())
            tap("recipe_draft_encrypted_restore")
            jsonRead.awaitDecryption("JSON")
            assertEquals(0, jsonRead.mainKeyAccesses.get())
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            jsonRead.release.countDown()
            assertTrue(jsonRead.returned.await(25, TimeUnit.SECONDS))
            waitText("recipe_draft_import_error", "Laden unterbrochen")
            assertEquals("", editable("recipe_draft_json"))
            assertEquals(1, jsonRead.reads.get())

            tap("recipe_draft_encrypted_restore")
            waitText("recipe_draft_import_error", "JSON wiederhergestellt")
            assertEquals(raw, editable("recipe_draft_json"))
            assertEquals(2, jsonRead.reads.get())
            assertEquals(0, jsonRead.mainKeyAccesses.get())
            compose.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
            tap("recipe_draft_json_inspect")
            compose.waitUntil(25_000) {
                compose.onAllNodes(hasTestTag("recipe_draft_evidence_restore")).fetchSemanticsNodes().size == 1
            }
            assertEquals(0, evidenceRead.reads.get())
            tap("recipe_draft_evidence_restore")
            evidenceRead.awaitDecryption("Evidence")
            assertEquals(0, evidenceRead.mainKeyAccesses.get())
            compose.runOnUiThread { catalog.value = catalog.value + product("rice", 2) }
            compose.onNodeWithTag("recipe_draft_evidence_restore").assertIsEnabled()
            evidenceRead.release.countDown()
            assertTrue(evidenceRead.returned.await(25, TimeUnit.SECONDS))
            assertEquals("", editable("recipe_draft_restrictions"))
            assertEquals(1, evidenceRead.reads.get())

            tap("recipe_draft_evidence_restore")
            waitText("recipe_draft_import_error", "Formular nur als unbestätigte Eingabe geladen")
            assertEquals(2, evidenceRead.reads.get())
            assertEquals(0, evidenceRead.mainKeyAccesses.get())
            compose.onNodeWithTag("recipe_draft_allergen_tomato_SOY_Nachweislich nicht enthalten").assertIsSelected()
            compose.onNodeWithTag("recipe_draft_basis_dry-rice_Ungeprüft").assertIsSelected()
            compose.onNodeWithTag("recipe_draft_state_dry-rice_Ungeprüft").assertIsSelected()
            compose.onNodeWithTag("recipe_draft_allergen_dry-rice_SOY_Unbekannt").assertIsSelected()
            compose.onNodeWithTag("recipe_draft_diet_dry-rice_VEGAN_Unbekannt").assertIsSelected()
            compose.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
            compose.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
        } finally {
            jsonRead.release.countDown()
            evidenceRead.release.countDown()
            jsonStore.discard()
            evidenceStore.discard()
            directory.delete()
            KeyStore.getInstance("AndroidKeyStore").apply {
                load(null)
                for (alias in listOf(jsonRead.alias, evidenceRead.alias)) {
                    if (containsAlias(alias)) deleteEntry(alias)
                }
            }
        }
    }
}
