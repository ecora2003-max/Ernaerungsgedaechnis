package de.ernaehrung.demo

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.ernaehrung.demo.data.integration.RecipeOfflineDraftGenerator
import de.ernaehrung.demo.data.local.BaseUnit
import de.ernaehrung.demo.data.local.ProductVersionEntity
import de.ernaehrung.demo.data.local.Quality
import de.ernaehrung.demo.data.local.Source
import de.ernaehrung.demo.data.local.RecipeDraftEvidenceForm
import de.ernaehrung.demo.data.local.RecipeDraftEncryptedEvidenceCheckpoint
import de.ernaehrung.demo.data.local.RecipeDraftEncryptedImportCheckpoint
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.screens.RecipeDraftImportPanel
import java.time.OffsetDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecipeDraftImportPanelTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun tap(tag: String) = rule.onNodeWithTag(tag).performScrollTo().performClick()

    private fun waitForTag(tag: String) {
        rule.waitUntil(10_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun inspectAndWait(tag: String) {
        tap("recipe_draft_json_inspect")
        waitForTag(tag)
    }

    private fun startPausedImport(json: String, owner: LifecycleOwner = rule.activity, onDiscard: () -> Unit = {}) {
        rule.runOnUiThread {
            rule.activity.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    DemoTheme {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            RecipeDraftImportPanel(emptyList(), onInvalidate = {}, onDiscardPending = onDiscard,
                                onReview = { _, _, _, _ -> fail("An inspection cannot request approval") })
                        }
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        PausedRecipeDecoder.observe(json)
        rule.onNodeWithTag("recipe_draft_json").performScrollTo().performTextReplacement(json)
        tap("recipe_draft_json_inspect")
        rule.waitUntil(5_000) { PausedRecipeDecoder.started.count == 0L }
    }

    private fun syntheticDraft() = RecipeOfflineDraftGenerator.generate(
        2, 0, OffsetDateTime.now(), "manual-inspection"
    ) + " ".repeat(8192)

    @Test
    @Config(shadows = [PausedRecipeDecoder::class])
    fun newerManualInspectionWinsWhileTheFirstDecoderIsStillRunning() {
        val newer = "{newer-invalid"
        startPausedImport(syntheticDraft())
        try {
            assertEquals(0, PausedRecipeDecoder.onMain.get())
            rule.onNodeWithTag("recipe_draft_json_inspect").assertIsNotEnabled()
            rule.onNodeWithTag("recipe_draft_json").performScrollTo().performTextReplacement(newer)
            inspectAndWait("recipe_draft_import_error")
        } finally {
            PausedRecipeDecoder.release.countDown()
        }
        assertTrue(PausedRecipeDecoder.finished.await(5, TimeUnit.SECONDS))
        rule.onNodeWithTag("recipe_draft_json").assertTextContains(newer)
        rule.onNodeWithTag("recipe_draft_import_error").assertExists()
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        assertEquals(1, PausedRecipeDecoder.calls.get())
    }

    @Test
    @Config(shadows = [PausedRecipeDecoder::class])
    fun discardingAnInFlightMalformedDocumentSuppressesItsLateError() {
        val discarded = CountDownLatch(1)
        startPausedImport("{discard-invalid", onDiscard = { discarded.countDown() })
        try {
            tap("recipe_draft_discard_pending")
            rule.waitUntil(5_000) { discarded.count == 0L }
        } finally {
            PausedRecipeDecoder.release.countDown()
        }
        assertTrue(PausedRecipeDecoder.finished.await(5, TimeUnit.SECONDS))
        rule.onNodeWithTag("recipe_draft_json").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        rule.onNodeWithTag("recipe_draft_import_error").assertDoesNotExist()
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
    }

    @Test
    @Config(shadows = [PausedRecipeDecoder::class])
    fun validatedManualDocumentWaitsForStartedOwnerAndSeparateReview() {
        val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        startPausedImport(syntheticDraft(), owner)
        val observers = try {
            rule.runOnUiThread {
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                owner.lifecycle.observerCount
            }
        } finally {
            PausedRecipeDecoder.release.countDown()
        }
        assertTrue(PausedRecipeDecoder.finished.await(5, TimeUnit.SECONDS))
        rule.waitUntil(5_000) {
            rule.runOnUiThread { owner.lifecycle.observerCount > observers } ||
                rule.onAllNodesWithTag("recipe_draft_manual_review").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        waitForTag("recipe_draft_manual_review")
        rule.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
    }

    @Test fun explicitDiscardClearsUnconfirmedFormAndInvokesHostForget() {
        var invalidations = 0
        var discards = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(),
                            onInvalidate = { invalidations++ },
                            onDiscardPending = { discards++ },
                            onReview = { _, _, _, _ -> })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_draft_json").performTextInput("{draft}")
        rule.onNodeWithTag("recipe_draft_discard_pending").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(1, discards)
            assertEquals(2, invalidations)
        }
    }

    @Test fun encryptedDraftRequiresExplicitSaveAndRestoreDoesNotReplayEvidenceOrConsent() {
        val checkpoint = object : RecipeDraftEncryptedImportCheckpoint {
            var saved: String? = null
            override fun save(json: String) { saved = json }
            override fun load(): String? = saved
            override fun discard() { saved = null }
        }
        var reviews = 0
        var epoch = 0
        fun render() {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        key(epoch) {
                            RecipeDraftImportPanel(emptyList(), checkpointStore = checkpoint,
                                onInvalidate = {}, onDiscardPending = {},
                                onReview = { _, _, _, _ -> reviews++ })
                        }
                    }
                }
            }
        }
        rule.runOnUiThread { render() }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_draft_json").performTextInput("{draft}")
        rule.runOnIdle { assertEquals(null, checkpoint.saved) }
        rule.onNodeWithTag("recipe_draft_encrypted_save").performScrollTo().performClick()
        rule.runOnIdle { assertEquals("{draft}", checkpoint.saved) }

        // A fresh composition must not restore or confirm anything automatically.
        rule.runOnUiThread { epoch++; render() }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_draft_encrypted_restore").performScrollTo().performClick()
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasTestTag("recipe_draft_json") and hasText("{draft}")).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("recipe_draft_json").assertTextContains("{draft}")
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        rule.runOnIdle { assertEquals(0, reviews) }
        rule.onNodeWithTag("recipe_draft_discard_pending").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(null, checkpoint.saved) }
    }

    @Test fun oversizedPasteDoesNotDiscardEncryptedDraftOrInvalidateCurrentReview() {
        val checkpoint = object : RecipeDraftEncryptedImportCheckpoint {
            var saved: String? = null
            override fun save(json: String) { saved = json }
            override fun load(): String? = saved
            override fun discard() { saved = null }
        }
        var invalidations = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(), checkpointStore = checkpoint,
                            onInvalidate = { invalidations++ },
                            onDiscardPending = {}, onReview = { _, _, _, _ -> })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_draft_json").performTextInput("{draft}")
        rule.onNodeWithTag("recipe_draft_encrypted_save").performScrollTo().performClick()
        val before = invalidations
        rule.onNodeWithTag("recipe_draft_json").performTextInput("x".repeat(262_145))
        rule.onNodeWithTag("recipe_draft_json").assertTextContains("{draft}")
        rule.onNodeWithTag("recipe_draft_import_error").assertExists()
        rule.runOnIdle {
            assertEquals("{draft}", checkpoint.saved)
            assertEquals(before, invalidations)
        }
        // A real accepted edit still revokes the old saved checkpoint.
        rule.onNodeWithTag("recipe_draft_json").performTextInput("x")
        rule.runOnIdle {
            assertEquals(null, checkpoint.saved)
            assertEquals(before + 1, invalidations)
        }
    }

    @Test fun malformedJsonNeverOpensEvidenceOrConsent() {
        var reviews = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(), onInvalidate = {},
                            onDiscardPending = {}, onReview = { _, _, _, _ -> reviews++ })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_draft_json").performTextInput("{invalid")
        inspectAndWait("recipe_draft_import_error")
        rule.onNodeWithTag("recipe_draft_import_error").assertExists()
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        rule.runOnIdle { assertEquals(0, reviews) }
    }

    @Test fun parsedModelClaimCannotBypassMissingIndependentCatalogEvidence() {
        val now = OffsetDateTime.now().toString()
        val json = """
            {"contractVersion":"1.0.0-draft","messageType":"recipe.draft",
             "meta":{"producer":"synthetic","traceId":"compose","createdAt":"$now"},
             "payload":{"draftId":"draft-compose","title":"Reis","portionCount":2,
               "ingredients":[{"label":"Reis","foodTypeId":"rice","sourceStatus":"CONFIRMED",
                 "quantity":{"amount":200,"unit":"g","basis":"NET","confirmed":true}}],
               "steps":["Kochen"],"flags":{"considerStock":false,
                 "considerShopping":false,"considerOffers":false},
               "warnings":[],"status":"DRAFT"}}
        """.trimIndent()
        var reviews = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(), onInvalidate = {},
                            onDiscardPending = {}, onReview = { _, _, _, _ -> reviews++ })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_draft_json").performTextInput(json)
        inspectAndWait("recipe_draft_manual_review")
        rule.onNodeWithText("Entwurfs-ID: draft-compose · 1 Zutat").assertExists()
        rule.onNodeWithTag("recipe_draft_manual_review").assertExists()
        rule.onNodeWithTag("recipe_draft_restrictions").performTextInput("ALLERGEN:SOY")
        rule.onNodeWithTag("recipe_draft_restrictions").assertTextContains("ALLERGEN:SOY")
        // A changed JSON draft cannot inherit manually entered exclusions from
        // the previous draft, even when the new JSON is still schema-valid.
        rule.onNodeWithTag("recipe_draft_json").performTextInput(" ")
        inspectAndWait("recipe_draft_manual_review")
        rule.onNodeWithTag("recipe_draft_restrictions").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_manual_review").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_import_error").assertExists()
        rule.runOnIdle { assertEquals(0, reviews) }
    }

    @Test fun encryptedEvidenceResumeIsOptInDraftBoundAndRequiresNewManualReview() {
        val checkpoint = object : RecipeDraftEncryptedEvidenceCheckpoint {
            var saved: RecipeDraftEvidenceForm? = null
            override fun save(form: RecipeDraftEvidenceForm) { saved = form }
            override fun load(): RecipeDraftEvidenceForm? = saved
            override fun discard() { saved = null }
        }
        val now = OffsetDateTime.now().toString()
        val json = """
            {"contractVersion":"1.0.0-draft","messageType":"recipe.draft",
             "meta":{"producer":"synthetic","traceId":"evidence-compose","createdAt":"$now"},
             "payload":{"draftId":"draft-evidence","title":"Reis","portionCount":2,
               "ingredients":[{"label":"Reis","foodTypeId":"rice","sourceStatus":"CONFIRMED",
                 "quantity":{"amount":200,"unit":"g","basis":"NET","confirmed":true}}],
               "steps":["Kochen"],"flags":{"considerStock":false,
                 "considerShopping":false,"considerOffers":false},
               "warnings":[],"status":"DRAFT"}}
        """.trimIndent()
        var reviews = 0
        var epoch = 0
        fun render() {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        key(epoch) {
                            RecipeDraftImportPanel(emptyList(), evidenceCheckpointStore = checkpoint,
                                onInvalidate = {}, onDiscardPending = {},
                                onReview = { _, _, _, _ -> reviews++ })
                        }
                    }
                }
            }
        }
        rule.runOnUiThread { render() }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_draft_json").performTextInput(json)
        inspectAndWait("recipe_draft_manual_review")
        rule.onNodeWithTag("recipe_draft_restrictions").performTextInput("ALLERGEN:SOY")
        rule.onNodeWithTag("recipe_draft_evidence_save").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals("ALLERGEN:SOY", checkpoint.saved?.restrictionsText)
            assertEquals(0, reviews)
        }

        rule.runOnUiThread { epoch++; render() }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_draft_json").performTextInput(json)
        inspectAndWait("recipe_draft_manual_review")
        rule.onNodeWithTag("recipe_draft_evidence_restore").performScrollTo().performClick()
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasTestTag("recipe_draft_restrictions") and hasText("ALLERGEN:SOY")).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("recipe_draft_restrictions").assertTextContains("ALLERGEN:SOY")
        rule.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(0, reviews) }

        // Any accepted draft edit revokes the encrypted unconfirmed form.
        rule.onNodeWithTag("recipe_draft_json").performTextInput(" ")
        rule.runOnIdle { assertEquals(null, checkpoint.saved) }
    }

    @Test fun selectingRoomContextRequiresIndependentSnapshotBeforeGeneration() {
        var requested = 0
        var lastFlags: de.ernaehrung.demo.data.integration.RecipeDraftHostGate.Flags? = null
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(),
                            onInvalidate = {},
                            onDiscardPending = {},
                            onRequestContext = { flags -> requested++; lastFlags = flags },
                            onReview = { _, _, _, _ -> })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_context_stock").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("recipe_context_refresh").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(1, requested)
            assertEquals(true, lastFlags?.considerStock)
            assertEquals(false, lastFlags?.considerShopping)
            assertEquals(false, lastFlags?.considerOffers)
        }
        // No fake empty context is produced when the host has not returned one.
        rule.onNodeWithTag("recipe_offline_generate").assertIsNotEnabled()
    }

    @Test fun offlineGeneratorCreatesVisibleV1DraftButNeverConfirmsOrBooks() {
        var invalidations = 0
        var reviews = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(),
                            onInvalidate = { invalidations++ },
                            onDiscardPending = {},
                            onReview = { _, _, _, _ -> reviews++ })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_json").assertExists()
        rule.onNode(hasText("Entwurfs-ID:", substring = true) and hasText(" · 3 Zutaten", substring = true)).assertExists()
        rule.runOnIdle {
            assertEquals(1, invalidations)
            assertEquals(0, reviews)
        }
        // A second generation replaces the draft and invalidates the old review.
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(2, invalidations)
            assertEquals(0, reviews)
        }
    }


    @Test fun boundRoomContextDoesNotEnableRankingWithoutExplicitProductMappings() {
        val at = java.time.Instant.now()
        val flags = de.ernaehrung.demo.data.integration.RecipeDraftHostGate.Flags(
            true, false, false
        )
        val snapshot = de.ernaehrung.demo.data.integration.RecipeContextContentBinding.Snapshot(
            de.ernaehrung.demo.data.integration.RecipeContextContentBinding.Source.STOCK,
            "room-stock", "revision-1", at, emptyList()
        )
        val context = de.ernaehrung.demo.data.integration.RecipeDraftHostGate.typedContext(
            flags, at,
            de.ernaehrung.demo.data.integration.RecipeDraftHostGate.Evidence(snapshot, true),
            null, null
        )
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(),
                            contextState = de.ernaehrung.demo.ui.RecipeDraftContextUiState(
                                flags, context
                            ),
                            onInvalidate = {}, onDiscardPending = {},
                            onReview = { _, _, _, _ -> })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_context_stock").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_context_mapping_reviewed").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
    }

    @Test fun offlineFoodExclusionChangesTheVisibleSuggestionButDoesNotConfirmIt() {
        var reviews = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(), onInvalidate = {},
                            onDiscardPending = {}, onReview = { _, _, _, _ -> reviews++ })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_offline_restrictions").performScrollTo()
            .performTextInput("FOOD:dry-rice")
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_json").assertTextContains("dry-quinoa", substring = true)
        rule.onNodeWithTag("recipe_draft_restrictions").assertTextContains("FOOD:dry-rice")
        rule.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(0, reviews) }
    }

    @Test fun changingPortionsRevokesGeneratedDraftAndOptInCheckpoint() {
        val checkpoint = object : RecipeDraftEncryptedImportCheckpoint {
            var saved: String? = null
            override fun save(json: String) { saved = json }
            override fun load(): String? = saved
            override fun discard() { saved = null }
        }
        var invalidations = 0
        var reviews = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(), checkpointStore = checkpoint,
                            onInvalidate = { invalidations++ },
                            onDiscardPending = {},
                            onReview = { _, _, _, _ -> reviews++ })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_manual_review").assertExists()
        rule.onNodeWithTag("recipe_draft_encrypted_save").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(1, invalidations)
            assertEquals(true, checkpoint.saved?.contains("recipe.draft"))
        }

        // Explicitly replacing the field avoids cursor-position ambiguity in Compose.
        // No previous draft, review or opt-in encrypted JSON may remain valid.
        rule.onNodeWithTag("recipe_offline_portions").performScrollTo()
            .performTextReplacement("23")
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        rule.onNodeWithTag("recipe_draft_json").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.EditableText, AnnotatedString("")
            )
        )
        rule.runOnIdle {
            assertEquals(2, invalidations)
            assertEquals(null, checkpoint.saved)
            assertEquals(0, reviews)
        }
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_json").assertTextContains(
            "\"portionCount\":23", substring = true
        )
        rule.runOnIdle { assertEquals(3, invalidations) }
    }

    @Test fun unknownAllergenExclusionNeverProducesAnUnverifiedOfflineDraft() {
        var reviews = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(emptyList(), onInvalidate = {},
                            onDiscardPending = {}, onReview = { _, _, _, _ -> reviews++ })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_offline_restrictions").performScrollTo()
            .performTextInput("ALLERGEN:SOY")
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_import_error").assertExists()
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        rule.runOnIdle { assertEquals(0, reviews) }
    }

    private fun version(id: String, name: String) = ProductVersionEntity(
        id = id, productId = id.substringBefore("-v"), revision = 1,
        name = name, brand = null, category = null, barcode = null,
        baseUnit = BaseUnit.GRAM, packageAmount = null,
        nutritionBasis = 100_000L, energyKcal = null, proteinGrams = null,
        fatGrams = null, carbsGrams = null, source = Source.USER,
        sourceDetail = null, quality = Quality.CONFIRMED,
        recordedAt = System.currentTimeMillis() - 60_000L,
        changeReason = "independent manual evidence fixture"
    )

    @Test fun weighedPieceMassIsEnteredForOneVersionAndStateAndDoesNotSurviveFormRestore() {
        val catalog = listOf(version("first-v1", "Apfel A"), version("second-v1", "Apfel B"))
        val checkpoint = object : RecipeDraftEncryptedEvidenceCheckpoint {
            var saved: RecipeDraftEvidenceForm? = null
            override fun save(form: RecipeDraftEvidenceForm) { saved = form }
            override fun load() = saved
            override fun discard() { saved = null }
        }
        val observed = mutableListOf<Long?>()
        rule.runOnUiThread { rule.activity.setContent { DemoTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RecipeDraftImportPanel(catalog, evidenceCheckpointStore = checkpoint,
                    onInvalidate = {}, onDiscardPending = {}, onReview = { _, _, confirmations, _ ->
                        observed += confirmations.getValue("apple").pieceMassMilliGrams
                    })
            }
        } } }
        val json = """
            {"contractVersion":"1.0.0-draft","messageType":"recipe.draft",
             "meta":{"producer":"synthetic","traceId":"piece-ui","createdAt":"${OffsetDateTime.now()}"},
             "payload":{"draftId":"pieces","title":"Äpfel","portionCount":2,
               "ingredients":[{"label":"Apfel","foodTypeId":"apple","sourceStatus":"CONFIRMED",
                 "quantity":{"amount":3,"unit":"piece","basis":"PIECE","confirmed":true}}],
               "steps":["Waschen"],"flags":{"considerStock":false,"considerShopping":false,"considerOffers":false},
               "warnings":[],"status":"DRAFT"}}
        """.trimIndent()
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_draft_json").performTextInput(json)
        val tag = "recipe_draft_piece_mass_apple"
        inspectAndWait(tag)
        val mass = rule.onNodeWithTag(tag)
        mass.assertIsNotEnabled()
        fun choose(label: String) {
            rule.onNodeWithText("Unabhängig geprüfte Katalogversion").performScrollTo().performClick()
            rule.onNode(hasText(label) and hasAnyAncestor(isPopup())).performClick()
            tap("recipe_draft_basis_apple_PIECE")
            tap("recipe_draft_state_apple_RAW")
        }
        fun submit() { tap("recipe_draft_manual_review_checkbox"); tap("recipe_draft_manual_review") }
        fun assertEmpty() = mass.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        choose("Apfel A · v1 · first-v1")
        mass.performScrollTo().performTextReplacement("37,125")
        submit()
        rule.runOnIdle { assertEquals(listOf(37_125L), observed) }
        tap("recipe_draft_state_apple_COOKED")
        assertEmpty()
        mass.performScrollTo().performTextReplacement("40")
        choose("Apfel B · v1 · second-v1")
        assertEmpty()
        mass.performScrollTo().performTextReplacement("9".repeat(1024))
        assertEmpty()
        rule.onNodeWithTag("recipe_draft_import_error").assertTextContains("Stückgewicht zu lang", substring = true)
        mass.performScrollTo().performTextReplacement("0")
        submit()
        rule.onNodeWithTag("recipe_draft_import_error").assertTextContains("Stückgewicht prüfen", substring = true)
        rule.runOnIdle { assertEquals(1, observed.size) }
        mass.performScrollTo().performTextReplacement("41,25")
        tap("recipe_draft_evidence_save")
        tap("recipe_draft_evidence_restore")
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag) and SemanticsMatcher.expectValue(
            SemanticsProperties.EditableText, AnnotatedString(""))).fetchSemanticsNodes().isNotEmpty() }
        submit()
        rule.runOnIdle { assertEquals(listOf(37_125L, null), observed) }
    }

    @Test fun allergenAndDietReviewBelongsToTheExactSelectedProductVersion() {
        val catalog = listOf(
            version("rice-v1", "Reis geprüft"),
            version("beans-v1", "Bohnen geprüft"),
            version("tomato-v1", "Tomaten geprüft")
        )
        var reviews = 0
        rule.runOnUiThread {
            rule.activity.setContent {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        RecipeDraftImportPanel(catalog, onInvalidate = {},
                            onDiscardPending = {},
                            onReview = { _, req, confirmations, _ ->
                                reviews++
                                assertEquals(setOf("ALLERGEN:SOY", "DIET:vegan"), req.confirmedRestrictions)
                                assertEquals(3, confirmations.size)
                                confirmations.values.forEach { assertEquals(mapOf("VEGAN" to true), it.diets) }
                            })
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithTag("recipe_offline_restrictions").performScrollTo()
            .performTextReplacement("ALLERGEN:SOY, DIET:vegan")
        rule.onNodeWithText("Allergennachweise für Offline-Vorschläge")
            .performScrollTo().performClick()
        val choices = listOf(
            Triple("Reis (dry-rice)", "Reis geprüft · v1 · rice-v1", "dry-rice"),
            Triple("gegarte Bohnen (cooked-beans)",
                "Bohnen geprüft · v1 · beans-v1", "cooked-beans"),
            Triple("Tomaten (tomato)", "Tomaten geprüft · v1 · tomato-v1", "tomato")
        )
        for ((label, selected, food) in choices) {
            val checkbox = rule.onNodeWithTag("recipe_offline_allergen_absent_${food}_SOY")
            checkbox.performScrollTo().assertIsNotEnabled()
            rule.onNodeWithText("Produktversion für Allergen-Vorprüfung: $label")
                .performScrollTo().performClick()
            rule.onNodeWithText(selected).performClick()
            rule.onNodeWithTag("recipe_offline_allergen_absent_${food}_SOY")
                .performScrollTo().performClick()
        }
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_json")
            .assertTextContains("dry-rice", substring = true)
        rule.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(0, reviews) }

        choices.forEach { (_, selected, food) ->
            fun field(text: String) = rule.onNode(hasText(text) and
                hasAnyAncestor(hasTestTag("recipe_draft_line_$food")))
            field("Unabhängig geprüfte Katalogversion")
                .performScrollTo().performClick()
            rule.onNode(hasText(selected) and hasAnyAncestor(isPopup())).performClick()
            val basis = if (food == "cooked-beans") "DRAINED" else "NET"
            field(basis).performScrollTo().performClick().assertIsSelected()
            field(if (food == "cooked-beans") "COOKED" else "RAW")
                .performScrollTo().performClick().assertIsSelected()
            field("Nachweislich nicht enthalten")
                .performScrollTo().performClick()
            field("Nachweislich geeignet").performScrollTo().performClick().assertIsSelected()
        }
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_manual_review").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_import_error").assertDoesNotExist()
        rule.runOnIdle { assertEquals(1, reviews) }

        // Choosing a different immutable product version cannot carry the old
        // product's unit/basis/state/allergen/diet answers into a new review.
        rule.onNode(hasText("Unabhängig geprüfte Katalogversion") and
            hasAnyAncestor(hasTestTag("recipe_draft_line_dry-rice")))
            .performScrollTo().performClick()
        rule.onNode(hasText("Tomaten geprüft · v1 · tomato-v1") and hasAnyAncestor(isPopup())).performClick()
        listOf("recipe_draft_basis_dry-rice_Ungeprüft", "recipe_draft_state_dry-rice_Ungeprüft",
            "recipe_draft_allergen_dry-rice_SOY_Unbekannt", "recipe_draft_diet_dry-rice_VEGAN_Unbekannt")
            .forEach { rule.onNodeWithTag(it).performScrollTo().assertIsSelected() }
        rule.onNodeWithTag("recipe_draft_diet_dry-rice_VEGAN_Nachweislich geeignet").assertIsNotSelected()
        rule.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
        rule.runOnIdle { assertEquals(1, reviews) }

        // Changing the allergen clears every prior product-bound absence.
        rule.onNodeWithTag("recipe_offline_restrictions").performScrollTo()
            .performTextReplacement("ALLERGEN:PEANUT")
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        rule.onNodeWithTag("recipe_offline_generate").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_import_error").assertExists()
        rule.runOnIdle { assertEquals(1, reviews) }
    }

    @Test fun ownPreferencesSelectRealBreakfastAndEveryChangeRevokesDraftCheckpointAndReview() {
        val checkpoint = object : RecipeDraftEncryptedImportCheckpoint {
            var saved: String? = null
            override fun save(json: String) { saved = json }
            override fun load(): String? = saved
            override fun discard() { saved = null }
        }
        var reviews = 0
        var invalidations = 0
        rule.runOnUiThread { rule.activity.setContent { DemoTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RecipeDraftImportPanel(emptyList(), checkpointStore = checkpoint,
                    onInvalidate = { invalidations++ }, onDiscardPending = {}, onReview = { _, _, _, _ -> reviews++ })
            }
        } } }
        fun tap(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()
        fun field(tag: String, text: String) = rule.onNodeWithTag(tag).performScrollTo().performTextReplacement(text)
        tap("Rezeptvorschläge und JSON-Import")
        tap("Vorgaben für den Rezeptvorschlag")
        rule.onNodeWithTag("recipe_pref_meal_Frühstück").performScrollTo().performClick()
        field("recipe_pref_minutes", "10")
        tap("Verfügbare Küchengeräte ausdrücklich angeben") // Explicitly none: the oat bowl requires none.
        field("recipe_pref_budget", "0")
        field("recipe_pref_freeze", "1")
        field("recipe_pref_capacity", "0")
        tap("Offline-Rezeptvorschlag erzeugen")
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        field("recipe_pref_capacity", "1")
        tap("Offline-Rezeptvorschlag erzeugen")
        rule.onNodeWithTag("recipe_draft_json").assertTextContains("Haferflocken-Bowl", substring = true)
        rule.onNodeWithTag("recipe_draft_json").assertTextContains("\"unit\":\"ml\"", substring = true)
        tap("JSON verschlüsselt merken")
        val before = invalidations
        field("recipe_pref_minutes", "9")
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        rule.onNodeWithTag("recipe_draft_json").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.EditableText, AnnotatedString("")))
        rule.runOnIdle {
            assertEquals(before + 1, invalidations)
            assertEquals(null, checkpoint.saved)
            assertEquals(0, reviews)
        }
        tap("Offline-Rezeptvorschlag erzeugen")
        rule.onNodeWithTag("recipe_draft_import_error").assertExists()
        field("recipe_pref_minutes", "invalid")
        rule.onNodeWithTag("recipe_preferences_error").assertExists()
        rule.onNodeWithTag("recipe_offline_generate").assertIsNotEnabled()
    }

}
