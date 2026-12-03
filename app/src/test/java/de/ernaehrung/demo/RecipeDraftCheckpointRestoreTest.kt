package de.ernaehrung.demo

import android.content.Context
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.ernaehrung.demo.data.local.BaseUnit
import de.ernaehrung.demo.data.local.PrivateRecipeDraftEncryptedEvidenceCheckpoint
import de.ernaehrung.demo.data.local.ProductVersionEntity
import de.ernaehrung.demo.data.local.Quality
import de.ernaehrung.demo.data.local.RecipeDraftEncryptedEvidenceCheckpoint
import de.ernaehrung.demo.data.local.RecipeDraftEvidenceForm
import de.ernaehrung.demo.data.local.Source
import de.ernaehrung.demo.data.local.recipeDraftEvidenceDigest
import de.ernaehrung.demo.data.local.PrivateRecipeDraftEncryptedImportCheckpoint
import de.ernaehrung.demo.data.local.RecipeDraftEncryptedImportCheckpoint
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.screens.RecipeDraftImportPanel
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.spec.SecretKeySpec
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
class RecipeDraftCheckpointRestoreTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    // Exercise the real AtomicFile and GCM. Hold the return after the storage lock is released.
    private class HeldCheckpoint(context: Context) : RecipeDraftEncryptedImportCheckpoint {
        val reads = AtomicInteger()
        val keysRead = AtomicInteger()
        val keysReadOnMain = AtomicInteger()
        val loaded = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        private val inRead = ThreadLocal<Boolean>()
        private val syntheticKey = SecretKeySpec(ByteArray(16) { it.toByte() }, "AES")
        private val store = PrivateRecipeDraftEncryptedImportCheckpoint(context, System::currentTimeMillis, {
            if (inRead.get() == true) {
                keysRead.incrementAndGet()
                if (Looper.myLooper() == Looper.getMainLooper()) keysReadOnMain.incrementAndGet()
            }
            syntheticKey
        }, "synthetic-restore-" + UUID.randomUUID())

        override fun save(json: String) = store.save(json)
        override fun discard() = store.discard()
        override fun load(): String? {
            val firstRead = reads.incrementAndGet() == 1
            inRead.set(true)
            try {
                val raw = store.load()
                if (firstRead) {
                    loaded.countDown()
                    if (Looper.myLooper() != Looper.getMainLooper()) check(release.await(15, TimeUnit.SECONDS))
                }
                return raw
            } finally {
                inRead.remove()
                if (firstRead) finished.countDown()
            }
        }
    }

    private fun mount(store: HeldCheckpoint? = null, owner: LifecycleOwner = rule.activity,
                      evidence: RecipeDraftEncryptedEvidenceCheckpoint? = null,
                      catalog: () -> List<ProductVersionEntity> = { emptyList() }) {
        rule.runOnUiThread {
            rule.activity.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    DemoTheme {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            RecipeDraftImportPanel(catalog(), checkpointStore = store, evidenceCheckpointStore = evidence,
                                onInvalidate = {}, onDiscardPending = {},
                                onReview = { _, _, _, _ -> fail("Restoring cannot request approval") })
                        }
                    }
                }
            }
        }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
    }

    private fun tap(tag: String) = rule.onNodeWithTag(tag).performScrollTo().performClick()
    private fun json() = rule.onNodeWithTag("recipe_draft_json").fetchSemanticsNode()
        .config[SemanticsProperties.EditableText].text
    private fun waitForStatus(text: String) {
        val status = hasTestTag("recipe_draft_import_error") and hasText(text, substring = true)
        rule.waitUntil(10_000) { rule.onAllNodes(status).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun begin(store: HeldCheckpoint) {
        tap("recipe_draft_encrypted_restore")
        rule.waitUntil(5_000) { store.loaded.count == 0L }
    }

    private class HeldEvidence(context: Context) : RecipeDraftEncryptedEvidenceCheckpoint {
        val reads = AtomicInteger()
        val keysOnMain = AtomicInteger()
        val loaded = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        private val key = SecretKeySpec(ByteArray(16) { (it + 7).toByte() }, "AES")
        private val writer = PrivateRecipeDraftEncryptedEvidenceCheckpoint(context, keyProvider = { key })
        private val reader = PrivateRecipeDraftEncryptedEvidenceCheckpoint(context, keyProvider = {
            if (Looper.myLooper() == Looper.getMainLooper()) keysOnMain.incrementAndGet()
            key
        })
        override fun save(form: RecipeDraftEvidenceForm) = writer.save(form)
        override fun discard() = writer.discard()
        override fun load(): RecipeDraftEvidenceForm? {
            val first = reads.incrementAndGet() == 1
            try {
                val saved = reader.load()
                if (first) {
                    loaded.countDown()
                    if (Looper.myLooper() != Looper.getMainLooper()) check(release.await(15, TimeUnit.SECONDS))
                }
                return saved
            } finally { if (first) finished.countDown() }
        }
    }

    private fun rice(revision: Int) = ProductVersionEntity(
        id = "rice-v$revision", productId = "rice", revision = revision, name = "Reis", brand = null,
        category = null, barcode = null, baseUnit = BaseUnit.GRAM, packageAmount = null,
        nutritionBasis = 100_000L, energyKcal = null, proteinGrams = null, fatGrams = null, carbsGrams = null,
        source = Source.USER, sourceDetail = null, quality = Quality.CONFIRMED, recordedAt = 1L,
        changeReason = "synthetic checkpoint test"
    )

    private fun seedEvidence(store: HeldEvidence) {
        tap("recipe_offline_generate")
        rule.onNodeWithTag("recipe_draft_line_dry-rice").assertExists()
        store.save(RecipeDraftEvidenceForm(recipeDraftEvidenceDigest(json()), mapOf("dry-rice" to "rice-v1"),
            mapOf("dry-rice" to "NET"), mapOf("dry-rice" to "RAW"), mapOf(("dry-rice" to "SOY") to false),
            "ALLERGEN:SOY,DIET:VEGAN", mapOf(("dry-rice" to "VEGAN") to true)))
        assertEquals(0, store.reads.get())
    }

    @Test fun evidenceDecryptionRequiresAnExplicitTapAndAStoppedOwnerMustRetry() {
        val store = HeldEvidence(rule.activity)
        val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        mount(owner = owner, evidence = store, catalog = { listOf(rice(1)) })
        seedEvidence(store)
        tap("recipe_draft_evidence_restore")
        try {
            rule.waitUntil(5_000) { store.loaded.count == 0L }
            assertEquals(0, store.keysOnMain.get())
            rule.runOnUiThread {
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                owner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
        } finally { store.release.countDown() }
        assertTrue(store.finished.await(5, TimeUnit.SECONDS))
        rule.onNodeWithTag("recipe_draft_evidence_restore").assertIsEnabled()
        rule.onNodeWithTag("recipe_draft_allergen_dry-rice_SOY_Nachweislich nicht enthalten").assertDoesNotExist()
        assertEquals(1, store.reads.get())
        tap("recipe_draft_evidence_restore")
        waitForStatus("Formular nur als unbestätigte Eingabe geladen")
        rule.onNodeWithTag("recipe_draft_allergen_dry-rice_SOY_Nachweislich nicht enthalten").assertIsSelected()
        rule.onNodeWithTag("recipe_draft_diet_dry-rice_VEGAN_Nachweislich geeignet").assertIsSelected()
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
        assertEquals(2, store.reads.get())
    }

    @Test fun evidenceFromAReplacedProductVersionCannotRepopulateItsSafetyAnswers() {
        val store = HeldEvidence(rule.activity)
        val catalog = mutableStateOf(listOf(rice(1)))
        mount(evidence = store, catalog = { catalog.value })
        seedEvidence(store)
        tap("recipe_draft_evidence_restore")
        try {
            rule.waitUntil(5_000) { store.loaded.count == 0L }
            rule.runOnUiThread { catalog.value = listOf(rice(1), rice(2)) }
            rule.waitForIdle()
        } finally { store.release.countDown() }
        assertTrue(store.finished.await(5, TimeUnit.SECONDS))
        // A fresh restore of the same ciphertext must also reject the formerly selected version.
        tap("recipe_draft_evidence_restore")
        waitForStatus("Formular nur als unbestätigte Eingabe geladen")
        for (tag in listOf("recipe_draft_basis_dry-rice_Ungeprüft", "recipe_draft_state_dry-rice_Ungeprüft",
            "recipe_draft_allergen_dry-rice_SOY_Unbekannt", "recipe_draft_diet_dry-rice_VEGAN_Unbekannt")) {
            rule.onNodeWithTag(tag).assertIsSelected()
        }
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
    }

    @Test fun laterRestrictionEditWinsOverAReadOfTheOlderEvidenceForm() {
        val store = HeldEvidence(rule.activity)
        mount(evidence = store, catalog = { listOf(rice(1)) })
        seedEvidence(store)
        tap("recipe_draft_evidence_restore")
        try {
            rule.waitUntil(5_000) { store.loaded.count == 0L }
            rule.onNodeWithTag("recipe_draft_restrictions").performScrollTo().performTextReplacement("FOOD:rice")
        } finally { store.release.countDown() }
        assertTrue(store.finished.await(5, TimeUnit.SECONDS))
        rule.onNodeWithTag("recipe_draft_restrictions").assertTextContains("FOOD:rice")
        rule.onNodeWithTag("recipe_draft_allergen_dry-rice_SOY_Nachweislich nicht enthalten").assertDoesNotExist()
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
    }

    @Test fun onlyExplicitRestoreReadsTheEncryptedFileOffMainAndRestoresNoReview() {
        val raw = """{"synthetic":"wartet auf Prüfung"}"""
        val store = HeldCheckpoint(rule.activity)
        store.save(raw)
        mount(store)
        assertEquals(0, store.reads.get())
        assertEquals(0, store.keysRead.get())
        begin(store)
        try {
            assertEquals(1, store.keysRead.get())
            assertEquals(0, store.keysReadOnMain.get())
            rule.onNodeWithTag("recipe_draft_encrypted_restore").assertIsNotEnabled()
            assertEquals("", json())
        } finally { store.release.countDown() }
        waitForStatus("JSON wiederhergestellt")
        assertEquals(raw, json())
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        assertEquals(1, store.reads.get())
    }

    @Test fun stoppingDuringDecryptionRequiresAnotherExplicitTapEvenIfTheOwnerAlreadyResumed() {
        val store = HeldCheckpoint(rule.activity)
        val raw = """{"synthetic":"erneut laden"}"""
        store.save(raw)
        val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        mount(store, owner)
        begin(store)
        val updated = """{"synthetic":"neuer gemerkter Entwurf"}"""
        try {
            rule.runOnUiThread {
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                owner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
            rule.onNodeWithTag("recipe_draft_encrypted_restore").assertIsEnabled()
            assertEquals("", json())
            assertEquals(1, store.reads.get())
            // The private checkpoint may have changed before the user deliberately retries.
            store.save(updated)
            tap("recipe_draft_encrypted_restore")
            waitForStatus("JSON wiederhergestellt")
            assertEquals(updated, json())
        } finally { store.release.countDown() }
        assertTrue(store.finished.await(5, TimeUnit.SECONDS))
        assertEquals(updated, json())
        assertEquals(2, store.keysRead.get())
    }

    @Test fun editingAndSavingWhileOldPlaintextReturnsKeepsTheNewDraft() {
        val store = HeldCheckpoint(rule.activity)
        store.save("""{"synthetic":"veraltet"}""")
        val newer = """{"synthetic":"manuell bearbeitet"}"""
        mount(store)
        begin(store)
        try {
            rule.onNodeWithTag("recipe_draft_json").performScrollTo().performTextReplacement(newer)
            tap("recipe_draft_encrypted_save")
            waitForStatus("JSON verschlüsselt vorgemerkt")
        } finally { store.release.countDown() }
        assertTrue(store.finished.await(5, TimeUnit.SECONDS))
        assertEquals(newer, json())
        rule.onNodeWithTag("recipe_draft_import_error").assertTextContains("JSON verschlüsselt vorgemerkt", substring = true)
        tap("recipe_draft_encrypted_restore")
        waitForStatus("JSON wiederhergestellt")
        assertEquals(newer, json())
    }

    @Test fun aSaveOvertakesAnOlderEmptyRestoreWithoutChangingTheText() {
        val store = HeldCheckpoint(rule.activity)
        val raw = """{"synthetic":"speichern"}"""
        mount(store)
        rule.onNodeWithTag("recipe_draft_json").performScrollTo().performTextReplacement(raw)
        begin(store)
        try {
            tap("recipe_draft_encrypted_save")
            waitForStatus("JSON verschlüsselt vorgemerkt")
        } finally { store.release.countDown() }
        assertTrue(store.finished.await(5, TimeUnit.SECONDS))
        val enabled = hasTestTag("recipe_draft_encrypted_restore") and isEnabled()
        rule.waitUntil(5_000) { rule.onAllNodes(enabled).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("recipe_draft_import_error").assertTextContains("JSON verschlüsselt vorgemerkt", substring = true)
        tap("recipe_draft_encrypted_restore")
        waitForStatus("JSON wiederhergestellt")
        assertEquals(raw, json())
    }
}
