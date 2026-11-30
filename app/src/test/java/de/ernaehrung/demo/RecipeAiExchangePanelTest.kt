package de.ernaehrung.demo

import android.content.Intent
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.eg.recipe.JsonOutput
import de.ernaehrung.demo.data.integration.RecipeDraftBoundedJson
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.screens.RecipeDraftImportPanel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Hold one synthetic reply at the real bounded decoder while the test changes the form. */
@Implements(RecipeDraftBoundedJson::class, isInAndroidSdk = false)
internal class PausedRecipeDecoder {
    companion object {
        var watched = ""
        val calls = AtomicInteger()
        val onMain = AtomicInteger()
        lateinit var started: CountDownLatch
        lateinit var release: CountDownLatch
        lateinit var finished: CountDownLatch
        fun observe(raw: String) {
            watched = raw
            calls.set(0)
            onMain.set(0)
            started = CountDownLatch(1)
            release = CountDownLatch(1)
            finished = CountDownLatch(1)
        }
    }
    @RealObject private lateinit var decoder: RecipeDraftBoundedJson
    @Implementation fun decode(text: String, limits: RecipeDraftBoundedJson.Limits): Map<String, Any?> {
        val tracking = text == watched
        if (tracking) {
            calls.incrementAndGet()
            started.countDown()
            if (Looper.myLooper() == Looper.getMainLooper()) onMain.incrementAndGet()
            else check(release.await(15, TimeUnit.SECONDS))
        }
        try {
            return Shadow.directlyOn(decoder, RecipeDraftBoundedJson::class.java, "decode",
                ClassParameter.from(String::class.java, text), ClassParameter.from(RecipeDraftBoundedJson.Limits::class.java, limits))
        } finally {
            if (tracking) finished.countDown()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi", shadows = [PausedRecipeDecoder::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecipeAiExchangePanelTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun mount(owner: LifecycleOwner = rule.activity, onDiscard: () -> Unit = {}) {
        rule.runOnUiThread { rule.activity.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { DemoTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RecipeDraftImportPanel(emptyList(), onInvalidate = {}, onDiscardPending = onDiscard, onReview = { _, _, _, _ -> fail("AI response alone cannot request a save") })
            }
        } } } }
        rule.onNodeWithText("Rezeptvorschläge und JSON-Import").performClick()
        rule.onNodeWithText("Rezept mit ChatGPT oder anderer KI entwerfen").performScrollTo().performClick()
    }
    private fun tap(tag: String) = rule.onNodeWithTag(tag).performScrollTo().performClick()
    private fun type(tag: String, value: String) = rule.onNodeWithTag(tag).performScrollTo().performTextReplacement(value)
    private fun prepare() {
        type("recipe_ai_wish", "Erfinde eine neue Zitronenpfanne")
        tap("recipe_ai_prepare")
    }
    private fun prompt(): String = rule.onNodeWithTag("recipe_ai_prompt").fetchSemanticsNode()
        .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text

    private fun waitFor(matcher: SemanticsMatcher) {
        rule.waitUntil(10_000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun pastedReplyIsDecodedOnceOffMainAndDiscardWinsWhileValidationIsPending() {
        val discarded = CountDownLatch(1)
        mount(onDiscard = { discarded.countDown() }); prepare()
        val template = RecipeDraftBoundedJson.decode(prompt().substringAfter("ANTWORTVORLAGE:\n"))
        val payload = template["payload"] as Map<*, *>
        val raw = JsonOutput.encode(template + mapOf("payload" to payload + mapOf("title" to "Verworfener Entwurf",
            "warnings" to listOf("Erster Hinweis", "x".repeat(8192)))))
        PausedRecipeDecoder.observe(raw)
        type("recipe_ai_reply", raw)
        tap("recipe_ai_inspect")
        try {
            rule.waitUntil(5_000) { PausedRecipeDecoder.started.count == 0L }
            tap("recipe_draft_discard_pending")
            rule.waitUntil(5_000) { discarded.count == 0L }
        } finally {
            PausedRecipeDecoder.release.countDown()
        }
        assertTrue(PausedRecipeDecoder.finished.await(5, TimeUnit.SECONDS))
        rule.waitForIdle()
        assertEquals(0, PausedRecipeDecoder.onMain.get())
        assertEquals(1, PausedRecipeDecoder.calls.get())
        rule.onNodeWithText("Entwurf: Verworfener Entwurf · 2 Soll-Portionen").assertDoesNotExist()
        assertEquals("", rule.onNodeWithTag("recipe_draft_json").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
    }

    @Test fun manualDraftEditWinsOverPendingAnswerAndAFreshInspectionCanStillSucceed() {
        mount(); prepare()
        val raw = prompt().substringAfter("ANTWORTVORLAGE:\n")
        val manual = """{"note":"Neuer manueller Entwurf"}"""
        PausedRecipeDecoder.observe(raw)
        type("recipe_ai_reply", raw)
        tap("recipe_ai_inspect")
        try {
            rule.waitUntil(5_000) { PausedRecipeDecoder.started.count == 0L }
            type("recipe_draft_json", manual)
            rule.onNodeWithTag("recipe_draft_json").assertTextContains(manual)
        } finally {
            PausedRecipeDecoder.release.countDown()
        }
        waitFor(hasTestTag("recipe_ai_inspect") and isEnabled())
        rule.onNodeWithTag("recipe_draft_json").assertTextContains(manual)
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        tap("recipe_ai_inspect")
        waitFor(hasTestTag("recipe_draft_manual_review"))
        rule.onNodeWithTag("recipe_draft_json").assertTextContains(raw)
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
    }

    @Test fun validatedReplyWaitsForStartedOwnerBeforeChangingTheDraft() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        mount(owner); prepare()
        val raw = prompt().substringAfter("ANTWORTVORLAGE:\n")
        PausedRecipeDecoder.observe(raw)
        type("recipe_ai_reply", raw)
        tap("recipe_ai_inspect")
        val initialObserverCount = try {
            rule.waitUntil(5_000) { PausedRecipeDecoder.started.count == 0L }
            rule.runOnUiThread {
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                owner.lifecycle.observerCount
            }
        } finally {
            PausedRecipeDecoder.release.countDown()
        }
        assertTrue(PausedRecipeDecoder.finished.await(5, TimeUnit.SECONDS))
        rule.waitUntil(5_000) {
            rule.runOnUiThread { owner.lifecycle.observerCount > initialObserverCount } ||
                rule.onAllNodesWithTag("recipe_draft_manual_review").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        rule.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        waitFor(hasTestTag("recipe_draft_manual_review"))
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
    }

    @Test fun budgetSharingIsOptionalForEachRequestAndChangingItRevokesTheOldApproval() {
        mount()
        rule.onNodeWithText("Vorgaben für den Rezeptvorschlag").performScrollTo().performClick()
        type("recipe_pref_budget", "42,17")
        prepare()
        fun publicBudget(): Map<*, *> = RecipeDraftBoundedJson.decode(
            prompt().substringAfter("ANFRAGE:\n").substringBefore("\n\nANTWORTVORLAGE:"))["preferences"] as Map<*, *>
        assertNull(publicBudget()["budgetCents"])
        assertEquals(false, publicBudget()["budgetConfirmed"])
        rule.onNodeWithTag("recipe_ai_include_budget").assertIsOff()
        tap("recipe_ai_export_approval")
        tap("recipe_ai_include_budget")
        rule.onNodeWithTag("recipe_ai_prompt").assertDoesNotExist()
        tap("recipe_ai_prepare")
        assertEquals(4217, publicBudget()["budgetCents"])
        assertEquals(true, publicBudget()["budgetConfirmed"])
        rule.onNodeWithTag("recipe_ai_share").assertIsNotEnabled()
        tap("recipe_ai_export_approval")
        tap("recipe_ai_include_budget")
        tap("recipe_ai_prepare")
        assertNull(publicBudget()["budgetCents"])
        rule.onNodeWithTag("recipe_ai_share").assertIsNotEnabled()
        rule.onNodeWithTag("recipe_pref_budget").assertTextContains("42,17")
        tap("recipe_ai_include_budget")
        type("recipe_ai_wish", "Anderer Rezeptwunsch")
        rule.onNodeWithTag("recipe_ai_include_budget").assertIsOff()
        tap("recipe_ai_prepare")
        assertNull(publicBudget()["budgetCents"])
        assertNull(Shadows.shadowOf(rule.activity).nextStartedActivity)
    }

    @Test fun preparationIsLocalAndAndroidChooserRequiresFreshExplicitApprovalAfterEachRequestChange() {
        mount(); prepare()
        rule.onNodeWithTag("recipe_ai_share").assertIsNotEnabled()
        assertNull(Shadows.shadowOf(rule.activity).nextStartedActivity)
        tap("recipe_ai_export_approval"); tap("recipe_ai_share")
        val chooser = Shadows.shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION") val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals(prompt(), send.getStringExtra(Intent.EXTRA_TEXT))
        type("recipe_ai_wish", "Ein anderes Rezept")
        rule.onNodeWithTag("recipe_ai_prompt").assertDoesNotExist()
        tap("recipe_ai_prepare")
        rule.onNodeWithTag("recipe_ai_share").assertIsNotEnabled()
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        tap("recipe_ai_export_approval")
        tap("recipe_draft_discard_pending")
        rule.onNodeWithTag("recipe_ai_prompt").assertDoesNotExist()
        rule.onNodeWithText("Rezept mit ChatGPT oder anderer KI entwerfen").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_ai_wish").assertTextEquals("Was möchtest du kochen?", "")
    }

    @Test fun novelModelReplyEntersExistingIndependentReviewAndWrongRequestNeverReplacesPreview() {
        mount(); prepare()
        val template = RecipeDraftBoundedJson.decode(prompt().substringAfter("ANTWORTVORLAGE:\n"))
        val payload = template["payload"] as Map<*, *>
        val reply = template + mapOf("payload" to payload + mapOf("title" to "Neue synthetische Zitronenpfanne",
            "warnings" to listOf("Garzeit prüfen", "Mengenbedarf offen"),
            "ingredients" to listOf(mapOf("foodTypeId" to "novel-food", "label" to "Neue Zutat",
                "quantity" to mapOf("amount" to 160, "unit" to "g", "basis" to "NET", "confirmed" to false),
                "sourceStatus" to "UNKNOWN"))))
        type("recipe_ai_reply", JsonOutput.encode(reply)); tap("recipe_ai_inspect")
        waitFor(hasText("Entwurf: Neue synthetische Zitronenpfanne · 2 Soll-Portionen"))
        rule.onNodeWithText("Entwurf: Neue synthetische Zitronenpfanne · 2 Soll-Portionen").assertExists()
        rule.onNodeWithTag("recipe_draft_warning").assertTextContains("Garzeit prüfen")
        rule.onNodeWithText("Vorheriger Hinweis").assertIsNotEnabled()
        rule.onNodeWithText("Nächster Hinweis").performScrollTo().performClick()
        rule.onNodeWithTag("recipe_draft_warning").assertTextContains("Mengenbedarf offen")
        rule.onNodeWithText("Nächster Hinweis").assertIsNotEnabled()
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
        rule.onNodeWithTag("recipe_draft_manual_review").assertIsNotEnabled()
        val wrong = reply + mapOf("payload" to payload + mapOf("draftId" to "old-request", "title" to "Falsche alte Antwort"))
        type("recipe_ai_reply", JsonOutput.encode(wrong)); tap("recipe_ai_inspect")
        waitFor(hasTestTag("recipe_ai_result") and hasText("Antwort nicht übernommen", substring = true))
        rule.onNodeWithTag("recipe_ai_result").assertTextContains("Antwort nicht übernommen", substring = true)
        rule.onNodeWithText("Entwurf: Neue synthetische Zitronenpfanne · 2 Soll-Portionen").assertExists()
        rule.onNodeWithText("Entwurf: Falsche alte Antwort · 2 Soll-Portionen").assertDoesNotExist()
        rule.onNodeWithTag("recipe_draft_warning").assertTextContains("Mengenbedarf offen")
        val noWarnings = reply + mapOf("payload" to (reply["payload"] as Map<*, *>) +
            mapOf("warnings" to emptyList<String>()))
        type("recipe_ai_reply", JsonOutput.encode(noWarnings)); tap("recipe_ai_inspect")
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("recipe_draft_warning").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithTag("recipe_draft_warning").assertDoesNotExist()
    }
}
