package de.ernaehrung.demo

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as Gate
import de.ernaehrung.demo.data.local.AndroidRecipeActionProof
import de.ernaehrung.demo.data.local.RecipeActionNonceGate
import de.ernaehrung.demo.data.local.RecipeActionProof
import de.ernaehrung.demo.data.local.RecipeInput
import de.ernaehrung.demo.data.local.RecipeItemInput
import de.ernaehrung.demo.data.local.*
import de.ernaehrung.demo.data.integration.RecipeOfflineDraftGenerator
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.LocalDataViewModel
import de.ernaehrung.demo.ui.screens.LocalDataContent
import de.ernaehrung.demo.ui.screens.RecipeDraftDeviceCredentialReview
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs against the actual Android credential Activity and auth-bound Keystore key.
 * The ephemeral CI emulator must be provisioned with PIN 2468 before this suite.
 * No synthetic Activity.RESULT_OK and no test-only proof verifier are used.
 */
@RunWith(AndroidJUnit4::class)
class RecipeDeviceCredentialUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Before fun unlockFixtureDevice() = prepareUnlockedTestDevice()

    private val digest = "a".repeat(64)
    private val ready = Gate.Review(
        Gate.Status.READY_FOR_EXPLICIT_SAVE, emptySet(), emptySet(),
        RecipeInput("Gerätegeprüftes Rezept", 2_000L,
            listOf(RecipeItemInput("device-product-version", 200_000L)), "Kochen"),
        approvalBasisDigest = digest
    )

    private fun assertSecureEmulator() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        assertTrue("Device credential UI test requires a PIN-provisioned emulator",
            keyguard.isDeviceSecure)
    }

    private fun credentialEditorVisible(device: UiDevice): Boolean {
        val foreground = device.currentPackageName
        if (foreground != "com.android.settings" && foreground != "com.android.systemui") return false
        return device.hasObject(By.res("com.android.systemui", "lockPassword")) ||
            device.hasObject(By.res("com.android.settings", "password_entry")) ||
            device.hasObject(By.clazz("android.widget.EditText"))
    }

    private fun awaitSystemCredentialActivity(device: UiDevice) {
        // Require the actual OS credential editor, not just a translucent
        // Settings Activity or a different foreground package during launch.
        try {
            compose.waitUntil(15_000) { credentialEditorVisible(device) }
            device.waitForIdle()
        } catch (failure: Throwable) {
            captureDeviceFailureEvidence("credential-flow")
            throw failure
        }
    }

    private fun launchRealCredentialPrompt(callbacks: AtomicInteger) = launchRealCredentialPrompt(
        assertUnsigned = { assertEquals("An early OS cancellation must never produce signed consent", 0, callbacks.get()) }
    )

    private fun launchRealCredentialPrompt(
        assertUnsigned: () -> Unit,
        prepareGesture: () -> Unit = {},
        positionControl: (String) -> Unit = {}
    ) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun freshGesture() {
            // Finish the preceding Activity/prompt transition before starting
            // another independent user action. Never reuse a checked gesture.
            prepareGesture()
            device.waitForIdle(1_500L)
            positionControl("recipe_draft_consent_checkbox")
            compose.onNodeWithTag("recipe_draft_consent_checkbox").assertIsOff().performClick()
            compose.onNodeWithTag("recipe_draft_consent_checkbox").assertIsOn()
            positionControl("recipe_draft_consent_confirm")
            compose.onNodeWithTag("recipe_draft_consent_confirm").assertIsEnabled().performClick()
        }
        try {
            freshGesture()
            // AOSP can return CANCEL while the previous prompt is tearing down.
            // Only that observed cancellation permits ONE fresh explicit retry;
            // a timeout or unrelated window is never accepted as cancellation.
            compose.waitUntil(15_000) {
                credentialEditorVisible(device) || runCatching {
                    compose.onAllNodesWithText("Gerätebestätigung abgebrochen", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }.getOrDefault(false)
            }
            if (!credentialEditorVisible(device)) {
                assertUnsigned()
                compose.onNodeWithTag("recipe_draft_consent_checkbox").assertIsOff()
                compose.onNodeWithTag("recipe_draft_consent_confirm").assertIsNotEnabled()
                freshGesture()
            }
            awaitSystemCredentialActivity(device)
        } catch (failure: Throwable) {
            captureDeviceFailureEvidence("credential-flow")
            throw failure
        }
    }

    private fun enterRealSystemPin() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        awaitSystemCredentialActivity(device)
        // Foreground package alone does not mean the SystemUI/Settings PIN editor
        // has been inflated and focused. Never send blind keystrokes to the app.
        // API 35 exposes a SystemUI ImeAwareEditText at lockPassword.
        // The editor is not a plain android.widget.EditText class.
        val pinEditor = device.wait(
            Until.findObject(By.res("com.android.systemui", "lockPassword")), 15_000L
        ) ?: device.wait(
            Until.findObject(By.clazz("android.widget.EditText")), 5_000L
        ) ?: device.wait(
            Until.findObject(By.res("com.android.settings", "password_entry")), 5_000L
        )
        assertNotNull("Real Android credential editor did not become accessible", pinEditor)
        requireNotNull(pinEditor).click()
        device.waitForIdle()
        // ADB inputs actual digits into the focused OS-owned credential editor;
        // it does not forge an Activity result or bypass Android Keystore.
        device.executeShellCommand("input text 2468")
        device.pressEnter()
    }

    private fun cancelRealSystemCredential(device: UiDevice) {
        val appPackage = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        awaitSystemCredentialActivity(device)
        // Prefer the OS cancel control. If absent, the first Back can dismiss
        // only the IME, so send a second Back only while the OS remains foreground.
        val cancel = device.findObject(By.text("Cancel"))
            ?: device.findObject(By.text("CANCEL"))
            ?: device.findObject(By.text("Abbrechen"))
        if (cancel != null) {
            cancel.click()
        } else {
            device.pressBack()
            device.waitForIdle(1_500L)
            if (device.currentPackageName != appPackage) device.pressBack()
        }
        compose.waitUntil(15_000) { device.currentPackageName == appPackage }
    }

    private fun awaitComposeReview() {
        // The API 35 software emulator can delay its first Compose surface
        // even after MainActivity reports that it has been displayed.
        compose.waitUntil(25_000) {
            try {
                compose.onNodeWithTag("recipe_draft_consent_checkbox").assertExists()
                true
            } catch (_: AssertionError) {
                false
            } catch (_: IllegalStateException) {
                false
            }
        }
    }

    @Test fun systemCredentialSuccessSignsOnlyTheLiveOperationAndNonceIsOneShot() {
        assertSecureEmulator()
        val operationKey = "device-auth-" + UUID.randomUUID()
        val nonceGate = RecipeActionNonceGate()
        val callbacks = AtomicInteger(0)
        val received = AtomicReference<RecipeActionProof?>(null)
        compose.runOnUiThread {
            compose.activity.setContent {
                DemoTheme {
                    RecipeDraftDeviceCredentialReview(
                        review = ready,
                        sessionKey = "device-session-1",
                        operationKey = operationKey,
                        requestNonce = { approved ->
                            if (approved == digest) nonceGate.issue(
                                operationKey, digest, System.currentTimeMillis()
                            ) else null
                        },
                        resetVersion = 0,
                        actionEnabled = true
                    ) { approved, session, proof ->
                        if (approved == digest && session == "device-session-1") {
                            callbacks.incrementAndGet()
                            received.set(proof)
                        }
                    }
                }
            }
        }
        awaitComposeReview()
        launchRealCredentialPrompt(callbacks)
        enterRealSystemPin()
        compose.waitUntil(20_000) { received.get() != null }
        val proof = requireNotNull(received.get())
        assertEquals(1, callbacks.get())
        assertEquals(operationKey, proof.operationKey)
        assertEquals(digest, proof.approvalDigest)
        assertTrue(AndroidRecipeActionProof.verify(
            proof, operationKey, digest, System.currentTimeMillis()))
        assertFalse(AndroidRecipeActionProof.verify(
            proof, operationKey + "-other", digest, System.currentTimeMillis()))
        assertFalse(AndroidRecipeActionProof.verify(
            proof, operationKey, "b".repeat(64), System.currentTimeMillis()))
        assertTrue(nonceGate.consume(
            proof, operationKey, digest, System.currentTimeMillis()))
        assertFalse("A second save attempt cannot replay the same action nonce",
            nonceGate.consume(proof, operationKey, digest, System.currentTimeMillis()))
        compose.onNodeWithTag("recipe_draft_consent_confirm").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, callbacks.get()) }
    }

    @Test fun cancelledRealSystemCredentialNeverProducesSignedApproval() {
        assertSecureEmulator()
        val callbacks = AtomicInteger(0)
        val operationKey = "device-cancel-" + UUID.randomUUID()
        compose.runOnUiThread {
            compose.activity.setContent {
                DemoTheme {
                    RecipeDraftDeviceCredentialReview(
                        review = ready,
                        sessionKey = "device-session-cancel",
                        operationKey = operationKey,
                        requestNonce = { UUID.randomUUID().toString() },
                        resetVersion = 0,
                        actionEnabled = true
                    ) { _, _, _ -> callbacks.incrementAndGet() }
                }
            }
        }
        awaitComposeReview()
        launchRealCredentialPrompt(callbacks)
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        cancelRealSystemCredential(device)
        // Wait for the external Activity to finish and Compose to resume. A direct
        // assertion races the ActivityResult callback and may see no app hierarchy.
        compose.waitUntil(20_000) {
            try {
                compose.onNodeWithText("Gerätebestätigung abgebrochen", substring = true)
                    .assertExists()
                true
            } catch (_: AssertionError) {
                false
            } catch (_: IllegalStateException) {
                false
            }
        }
        compose.onNodeWithText("Gerätebestätigung abgebrochen", substring = true)
            .assertExists()
        compose.runOnIdle { assertEquals(0, callbacks.get()) }
    }

    @Test fun offlineAllergenProposalThroughRealCredentialFoodStoreCookingAndSeparateEatingUi() = runBlocking {
        assertSecureEmulator()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "recipe-full-ui-" + UUID.randomUUID() + ".db"
        fun open() = Room.databaseBuilder(target, FoodDatabase::class.java, databaseName)
            .addMigrations(FoodMigrations.MIGRATION_1_2, FoodMigrations.MIGRATION_2_3,
                FoodMigrations.MIGRATION_3_4, FoodMigrations.MIGRATION_4_5,
                FoodMigrations.MIGRATION_5_6, FoodMigrations.MIGRATION_6_7,
                FoodMigrations.MIGRATION_7_8, FoodMigrations.MIGRATION_8_9, FoodMigrations.MIGRATION_9_10, FoodMigrations.MIGRATION_10_11, FoodMigrations.MIGRATION_11_12, FoodMigrations.MIGRATION_12_13, FoodMigrations.MIGRATION_13_14, FoodMigrations.MIGRATION_14_15, FoodMigrations.MIGRATION_15_16, FoodMigrations.MIGRATION_16_17).build()
        var database = open()
        var models = ViewModelStore()
        var appFocus: FocusManager? = null
        var textCleanupPending = true
        var idleChecks = 0
        var idleCheckMs = 0L
        var idleSamples = 0
        var idleFastTaps = 0
        var idleFastMs = 0L
        var idleControlTaps = 0
        var idleControlMs = 0L
        var cleanups = 0
        var cleanupMs = 0L
        fun finishEditing(allowIdleTap: Boolean = false) {
            val start = SystemClock.elapsedRealtime()
            val confirmedIdle = if (allowIdleTap && !textCleanupPending && Build.VERSION.SDK_INT >= 30) {
                idleChecks++
                val alreadyIdle = compose.runOnIdle {
                    val window = compose.activity.window
                    window.decorView.hasWindowFocus() &&
                        window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false &&
                        window.currentFocus?.onCheckIsTextEditor() != true
                }
                idleCheckMs += SystemClock.elapsedRealtime() - start
                alreadyIdle
            } else false
            if (confirmedIdle) {
                // Alternate only after an idle tap meets the same admission checks.
                // Keep an in-run control for the cost of the existing cleanup.
                idleSamples++
                if (idleSamples % 2 == 0) {
                    idleFastTaps++
                    idleFastMs += SystemClock.elapsedRealtime() - start
                    return
                }
            }
            val cleanupStart = SystemClock.elapsedRealtime()
            cleanups++
            try {
                finishDeviceTextEditing(compose) { appFocus?.clearFocus(force = true) }
                textCleanupPending = false
            } finally {
                val finish = SystemClock.elapsedRealtime()
                cleanupMs += finish - cleanupStart
                if (confirmedIdle) {
                    idleControlTaps++
                    idleControlMs += finish - start
                }
            }
        }
        fun tap(label: String, allowIdleTap: Boolean = false) {
            finishEditing(allowIdleTap)
            compose.waitUntil(25_000) {
                compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(label).performScrollTo().performClick()
        }
        fun tag(label: String, endEditing: Boolean = true, allowIdleTap: Boolean = false) {
            if (endEditing) finishEditing(allowIdleTap)
            compose.waitUntil(25_000) {
                compose.onAllNodesWithTag(label).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithTag(label).performScrollTo().performClick()
        }
        fun replaceText(control: SemanticsNodeInteraction, value: String) {
            textCleanupPending = true
            control.performScrollTo().performTextReplacement(value)
        }
        fun field(label: String, value: String) = replaceText(compose.onNodeWithText(label), value)
        fun choose(label: String, id: String) {
            tag(label, allowIdleTap = true)
            // Ending main-window focus after opening a popup can dismiss it.
            // Keep that live popup focused until its actual option is selected.
            // Select only an actually visible popup option. If the native IME
            // transition dismissed the menu, reopen this non-booking selector
            // once after native window idle; never retry a save/consent action.
            val visible = try {
                compose.waitUntil(3_000) { compose.onAllNodesWithTag("choose_$id").fetchSemanticsNodes().size == 1 }
                true
            } catch (_: androidx.compose.ui.test.ComposeTimeoutException) { false }
            if (!visible) {
                compose.onNodeWithTag(label).assertExists()
                UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).waitForIdle(1_500L)
                tag(label)
            }
            tag("choose_$id", endEditing = false)
        }
        fun mount(store: FoodStore): LocalDataViewModel {
            val model = ViewModelProvider(models, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = LocalDataViewModel(store) as T
            })[LocalDataViewModel::class.java]
            compose.runOnUiThread {
                compose.activity.setContent {
                    appFocus = LocalFocusManager.current
                    DemoTheme {
                        Column(Modifier.systemBarsPadding().imePadding().verticalScroll(rememberScrollState())) {
                            LocalDataContent(model, "Küche")
                        }
                    }
                }
            }
            compose.waitUntil(25_000) { !model.state.value.loading }
            return model
        }
        fun saved(model: LocalDataViewModel, expected: Boolean = true) {
            compose.waitUntil(25_000) { !model.saveState.value.busy && model.saveState.value.message != null }
            assertEquals(model.saveState.value.message, expected, model.saveState.value.succeeded)
        }
        try {
            var store = FoodStore(database) // Real Android Keystore verifier; no injected test signer.
            val day = LocalDate.now(ZoneId.of("Europe/Berlin")).toString()
            val ingredients = RecipeOfflineDraftGenerator.ingredientsFor(0)
            val versions = ingredients.mapIndexed { index, ingredient ->
                store.rememberProduct("full-product-${ingredient.foodTypeId}", ProductInput(
                    ingredient.label, source = Source.USER, quality = Quality.CONFIRMED,
                    energyKcal = listOf(350.0, 100.0, 20.0)[index]))
            }
            val labels = versions.map { id -> requireNotNull(database.foodDao().version(id)).let {
                "${it.name} · v${it.revision} · ${it.id}"
            } }
            val location = store.addLocation("full-location", "Geprüfte Küche", true)
            val batches = versions.mapIndexed { index, id ->
                store.receive("full-stock-$index", BatchInput(id, location, 500_000L,
                    day, release = ReleaseStatus.RELEASED), true)
            }
            var model = mount(store)
            val baseline = database.foodDao().operationCount()
            tap("Rezeptvorschläge und JSON-Import", allowIdleTap = true)
            tap("Vorgaben für den Rezeptvorschlag", allowIdleTap = true)
            tag("recipe_pref_meal_Hauptmahlzeit", allowIdleTap = true)
            replaceText(compose.onNodeWithTag("recipe_pref_minutes"), "35")
            tap("Verfügbare Küchengeräte ausdrücklich angeben")
            tap("Kochstelle verfügbar", allowIdleTap = true); tap("Kochtopf verfügbar", allowIdleTap = true)
            replaceText(compose.onNodeWithTag("recipe_pref_budget"), "0")
            replaceText(compose.onNodeWithTag("recipe_pref_freeze"), "1")
            replaceText(compose.onNodeWithTag("recipe_pref_capacity"), "2")
            tap("Eigene Nährwertbereiche je Portion", allowIdleTap = true)
            replaceText(compose.onNodeWithTag("recipe_pref_min_energyKcal"), "400")
            replaceText(compose.onNodeWithTag("recipe_pref_max_energyKcal"), "450")
            replaceText(compose.onNodeWithTag("recipe_pref_min_proteinG"), "0")
            tap("Eigene Nährwertbereiche je Portion", allowIdleTap = true)
            tap("Vorgaben für den Rezeptvorschlag", allowIdleTap = true)
            replaceText(compose.onNodeWithTag("recipe_offline_restrictions"), "ALLERGEN:SOY, DIET:VEGAN")
            tag("recipe_offline_generate")
            compose.onNodeWithTag("recipe_draft_import_error").assertExists()
            assertEquals(baseline, database.foodDao().operationCount())
            tap("Allergennachweise für Offline-Vorschläge", allowIdleTap = true)
            ingredients.forEachIndexed { index, ingredient ->
                val selector = "Produktversion für Allergen-Vorprüfung: ${ingredient.label} (${ingredient.foodTypeId})"
                tap(selector, allowIdleTap = true)
                compose.onNode(hasText(labels[index]) and hasAnyAncestor(isPopup())).performClick()
                tag("recipe_offline_allergen_absent_${ingredient.foodTypeId}_SOY")
            }
            tag("recipe_offline_generate")
            compose.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
            assertEquals(baseline, database.foodDao().operationCount())
            assertTrue(database.foodDao().observeRecipes().first().isEmpty())
            ingredients.forEachIndexed { index, ingredient ->
                fun lineField(text: String) = compose.onNode(hasText(text) and
                    hasAnyAncestor(hasTestTag("recipe_draft_line_${ingredient.foodTypeId}")))
                lineField("Unabhängig geprüfte Katalogversion")
                    .performScrollTo().performClick()
                compose.onNode(hasText(labels[index]) and hasAnyAncestor(isPopup())).performClick()
                finishEditing()
                lineField(ingredient.basis).performScrollTo().performClick().assertIsSelected()
                val state = if (ingredient.foodTypeId.startsWith("cooked-")) "COOKED" else "RAW"
                lineField(state).performScrollTo().performClick().assertIsSelected()
                lineField("Nachweislich nicht enthalten")
                    .performScrollTo().performClick()
                lineField("Nachweislich geeignet").performScrollTo().performClick().assertIsSelected()
            }
            tag("recipe_draft_manual_review_checkbox")
            tag("recipe_draft_manual_review")
            compose.onNodeWithTag("recipe_draft_import_error").assertDoesNotExist()
            compose.waitUntil(25_000) {
                !model.recipeDraftConsentState.value.busy &&
                    (model.recipeDraftConsentState.value.review != null || model.recipeDraftConsentState.value.error != null)
            }
            assertNull(model.recipeDraftConsentState.value.error)
            assertEquals(Gate.Status.READY_FOR_EXPLICIT_SAVE,
                model.recipeDraftConsentState.value.review?.status)
            assertEquals(baseline, database.foodDao().operationCount())
            compose.onNodeWithTag("recipe_draft_preview_ENERGY").performScrollTo()
                .assertTextContains("416,5", substring = true)
            compose.onNodeWithTag("recipe_draft_preview_PROTEIN").performScrollTo()
                .assertTextContains("Unbekannt", substring = true)
            fun launchReviewedPrompt() = launchRealCredentialPrompt(
                assertUnsigned = {
                    assertNull(model.recipeDraftConsentState.value.recordedDigest)
                    assertEquals(baseline, runBlocking { database.foodDao().operationCount() })
                },
                prepareGesture = { finishEditing() },
                positionControl = { control -> compose.onNodeWithTag(control).performScrollTo() }
            )
            launchReviewedPrompt()
            cancelRealSystemCredential(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()))
            awaitComposeReview()
            // Wait for the actual cancellation callback to rearm the form. A
            // second prompt can itself be cancelled by Android while the first
            // window is being torn down; use the same observed-only retry
            // path as the other credential tests, never a blind PIN or retry.
            compose.waitUntil(20_000) {
                runCatching {
                    compose.onNodeWithText("Gerätebestätigung abgebrochen", substring = true).assertExists()
                    compose.onNodeWithTag("recipe_draft_consent_checkbox").assertIsOff()
                    compose.onNodeWithTag("recipe_draft_consent_confirm").assertIsNotEnabled()
                }.isSuccess
            }
            assertNull(model.recipeDraftConsentState.value.recordedDigest)
            assertEquals(baseline, database.foodDao().operationCount())
            launchReviewedPrompt()
            enterRealSystemPin()
            compose.waitUntil(25_000) {
                model.recipeDraftConsentState.value.recordedDigest != null
            }
            val reference = requireNotNull(model.recipeDraftConsentState.value.review?.referenceReport)
            assertFalse("DIET_UNKNOWN" in reference.findings)
            assertEquals(35, reference.preferences.maxMinutes)
            assertEquals(0L, reference.preferences.budgetCents)
            assertEquals(setOf("HOB", "POT"), reference.preferences.equipment)
            assertEquals("IN_RANGE", reference.targets.single { it["nutrient"] == "energyKcal" }["status"])
            assertEquals("UNKNOWN", reference.targets.single { it["nutrient"] == "proteinG" }["status"])
            val digest = requireNotNull(model.recipeDraftConsentState.value.recordedDigest)
            val consentKey = requireNotNull(store.recordedRecipeDraftV1ConsentKey(digest))
            assertEquals("RECIPE_DRAFT_ATTESTED_CONSENT_V1",
                database.foodDao().operation("RECIPE_DRAFT_CONSENT_V1:$consentKey")?.kind)
            assertTrue(database.foodDao().observeRecipes().first().isEmpty())
            tag("recipe_draft_save_confirmed")
            compose.waitUntil(25_000) { model.recipeDraftConsentState.value.savedRecipeVersionId != null }
            val recipe = requireNotNull(model.recipeDraftConsentState.value.savedRecipeVersionId)
            assertEquals(0, database.foodDao().consumptionCount())
            assertEquals(3, database.foodDao().planningBatches().size)
            tag("recipe_production_prepare")
            ingredients.forEachIndexed { index, ingredient ->
                choose("Zutatencharge ${index + 1}", batches[index])
                field("Tatsächliche Zutatmenge ${index + 1} in g", (ingredient.amountPerPortion * 2).toString())
            }
            field("Tatsächlich hergestellte Portionen", "2")
            choose("Fertigportionen lagern in", location)
            tap("Platz, Behälter und geeignete Lagerbedingungen tatsächlich geprüft")
            compose.onNodeWithText("Platz, Behälter und geeignete Lagerbedingungen tatsächlich geprüft").assertIsOn()
            val storage = "Saubere Behälter und Kühlplatz tatsächlich geprüft"
            field("Geprüfte Lagerbedingungen und Platz beschreiben", storage)
            tap("Fertigportionen für diesen Test ausdrücklich freigeben")
            compose.onNodeWithText("Fertigportionen für diesen Test ausdrücklich freigeben").assertIsOn()
            tap("Herstellung buchen")
            saved(model, false)
            assertEquals(3, database.foodDao().planningBatches().size)
            tap("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen")
            compose.onNodeWithText("Tatsächlich gekocht · alle Entnahmen und Portionen gemeinsam buchen").assertIsOn()
            tap("Herstellung buchen")
            saved(model)
            assertEquals(0, database.foodDao().consumptionCount())
            val output = database.foodDao().planningBatches().single { it.batch.id !in batches }.batch
            assertEquals(2_000L, database.foodDao().balance(output.id))
            val production = ProductionInput(recipe, 2_000L,
                ingredients.mapIndexed { index, ingredient -> Allocation(batches[index], ingredient.amountPerPortion * 2_000L) },
                location, day, true, storage, release = ReleaseStatus.RELEASED)
            tap("Neuen Vorgang beginnen")
            tap("Fertigportionen separat verzehren")
            tap("Charge")
            val outputName = model.state.value.batches.single { it.batch.id == output.id }.productName
            compose.onNodeWithText("$outputName · ${output.id}").performClick()
            field("Verzehrmenge in Portion", "1")
            tap("Fertigportionen-Verzehr buchen")
            saved(model, false)
            assertEquals(0, database.foodDao().consumptionCount())
            tap("Fertigportionen tatsächlich gegessen · ausdrücklich bestätigen")
            tap("Fertigportionen-Verzehr buchen")
            saved(model)
            compose.waitUntil(25_000) { model.state.value.operations.any { it.operation.kind == "CONSUMPTION" } }
            val eatKey = model.state.value.operations.single { it.operation.kind == "CONSUMPTION" }.operation.id
            assertEquals(1, database.foodDao().activeConsumptionCount())
            assertEquals(1_000L, database.foodDao().balance(output.id))
            val nutrition = store.dayNutrition(day).totals
            assertEquals(416.5, requireNotNull(nutrition[Nutrient.ENERGY].knownAmount).toDouble(), 0.0001)
            assertTrue(nutrition[Nutrient.ENERGY].complete)
            assertNull(nutrition[Nutrient.PROTEIN].knownAmount) // Unknown remains unknown.
            assertTrue(database.foodDao().purchases().isEmpty())
            assertTrue(database.foodDao().allPaidPrices().isEmpty())
            compose.runOnUiThread { compose.activity.setContent {}; models.clear() }
            database.close()
            database = open()
            store = FoodStore(database)
            models = ViewModelStore()
            model = mount(store)
            compose.waitUntil(25_000) { model.state.value.recipes.any { it.id == recipe } }
            assertNull(model.recipeDraftConsentState.value.review)
            assertEquals(output.id, store.produce(output.originOperationId, production, true))
            store.consume(eatKey, ConsumptionInput(output.versionId, day, "Fertigportionen",
                1_000L, listOf(Allocation(output.id, 1_000L))), true)
            assertEquals(1, database.foodDao().observeRecipes().first().size)
            assertEquals(1, database.foodDao().activeConsumptionCount())
            assertEquals(1_000L, database.foodDao().balance(output.id))
            if (Build.VERSION.SDK_INT >= 30) {
                assertTrue("Confirmed idle navigation needs control and fast-path observations",
                    idleControlTaps > 0 && idleFastTaps > 0)
            }
        } catch (failure: Throwable) {
            captureDeviceFailureEvidence("recipe-flow")
            throw failure
        } finally {
            Log.i("EG_DEVICE_TEST_TIMING", "recipeCredential idleChecks=$idleChecks idleCheckMs=$idleCheckMs " +
                "idleFastTaps=$idleFastTaps idleFastMs=$idleFastMs idleControlTaps=$idleControlTaps " +
                "idleControlMs=$idleControlMs imeCleanups=$cleanups imeCleanupMs=$cleanupMs")
            compose.runOnUiThread { compose.activity.setContent {}; models.clear() }
            database.close()
            target.deleteDatabase(databaseName)
        }
    }
}
