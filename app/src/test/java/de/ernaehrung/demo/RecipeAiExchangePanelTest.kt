package de.ernaehrung.demo

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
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
import androidx.room.Room
import de.eg.recipe.JsonOutput
import de.ernaehrung.demo.data.ai.DirectRecipeMode
import de.ernaehrung.demo.data.ai.PrivateGeminiSettings
import de.ernaehrung.demo.data.integration.RecipeDraftBoundedJson
import de.ernaehrung.demo.data.local.AppCalendar
import de.ernaehrung.demo.data.local.BatchInput
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.local.FoodStore
import de.ernaehrung.demo.data.local.PrivateRecipeDraftEncryptedImportCheckpoint
import de.ernaehrung.demo.data.local.ProductInput
import de.ernaehrung.demo.data.local.Quality
import de.ernaehrung.demo.data.local.ReleaseStatus
import de.ernaehrung.demo.data.local.WasteInput
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.screens.RecipeDraftImportPanel
import de.ernaehrung.nano.NanoRuntime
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
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.util.ReflectionHelpers.ClassParameter
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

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

/** A saved Fast selection, with no platform keystore required in this host-only panel case. */
@Implements(PrivateGeminiSettings::class, isInAndroidSdk = false)
internal class SavedFastPanelSettings {
    @Implementation fun read() = PrivateGeminiSettings.Settings(mode = DirectRecipeMode.NANO4_FAST,
        revision = "synthetic-fast-panel")
}

/** Replace the SDK boundary only. The normal generation, decoding and destination callbacks still run. */
@Implements(NanoRuntime::class, isInAndroidSdk = false)
internal class DelayedPanelNanoRuntime {
    companion object {
        var response = CompletableFuture<NanoRuntime.Reply>()
        @Volatile var reportedModelName = "nano-3"
        @Volatile var fastToken: Any? = null
        val calls = AtomicInteger()
        val statusChecks = AtomicInteger()
        val sdkPrompts = CopyOnWriteArrayList<String>()

        fun reset() {
            response = CompletableFuture()
            reportedModelName = "nano-3"
            fastToken = null
            calls.set(0)
            statusChecks.set(0)
            sdkPrompts.clear()
        }

        fun complete(text: String) {
            val constructor = NanoRuntime.Reply::class.java.getDeclaredConstructor(
                String::class.java, Int::class.javaObjectType, Any::class.java)
            constructor.isAccessible = true
            check(response.complete(constructor.newInstance(text, 0, fastToken)))
        }
    }
    @Implementation fun __constructor__(previewFast: Boolean) { check(!previewFast || reportedModelName == "nano-4-fast") }
    @Implementation fun checkStatus(): CompletableFuture<Int> {
        statusChecks.incrementAndGet()
        return CompletableFuture.completedFuture(NanoRuntime.AVAILABLE)
    }
    @Implementation fun modelName() = CompletableFuture.completedFuture(reportedModelName)
    @Implementation fun tokenLimit() = CompletableFuture.completedFuture(4096)
    @Implementation fun countTokens(prompt: String, outputTokens: Int): CompletableFuture<Int> {
        sdkPrompts += prompt
        return CompletableFuture.completedFuture(20)
    }
    @Implementation fun generate(prompt: String, outputTokens: Int): CompletableFuture<NanoRuntime.Reply> {
        sdkPrompts += prompt
        calls.incrementAndGet()
        return response
    }
    @Implementation fun generateBound(prompt: String, outputTokens: Int, token: Any): CompletableFuture<NanoRuntime.Reply> {
        fastToken = token
        return generate(prompt, outputTokens)
    }
    @Implementation fun close() = Unit
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi", shadows = [PausedRecipeDecoder::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecipeAiExchangePanelTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun mount(owner: LifecycleOwner = rule.activity, checkpoint: PrivateRecipeDraftEncryptedImportCheckpoint? = null,
        onDiscard: () -> Unit = {}) {
        rule.runOnUiThread { rule.activity.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { DemoTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RecipeDraftImportPanel(emptyList(), checkpointStore = checkpoint, onInvalidate = {}, onDiscardPending = onDiscard,
                    onReview = { _, _, _, _ -> fail("AI response alone cannot request a save") })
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

    @Test fun actualStockChangeDuringReplyInspectionPreservesThePriorDraftUntilAFreshRequest() = runBlocking {
        val db = FoodDatabase.localSandbox(rule.activity.applicationContext)
        val dao = db.foodDao()
        val store = FoodStore(db)
        val token = UUID.randomUUID().toString()
        val name = "Synthetische Testzutat $token"
        val day = AppCalendar.today().toString()
        val version = store.rememberProduct("$token-product", ProductInput(name, quality = Quality.CONFIRMED))
        val location = store.addLocation("$token-location", "Testküche", true)
        val batch = store.receive("$token-stock", BatchInput(version, location, 500_000L, day,
            release = ReleaseStatus.RELEASED), true)
        val before = dao.operationCount()
        val recipes = dao.currentRecipes()
        val meals = dao.activeConsumptionCount()

        fun open(text: String) = rule.onNodeWithText(text).performScrollTo().performClick()
        fun response(title: String): String {
            val template = RecipeDraftBoundedJson.decode(prompt().substringAfter("ANTWORTVORLAGE:\n"))
            val payload = template["payload"] as Map<*, *>
            return JsonOutput.encode(template + ("payload" to (payload + ("title" to title))))
        }
        fun checkStockInPrompt(expected: Long) {
            val request = RecipeDraftBoundedJson.decode(prompt().substringAfter("ANFRAGE:\n").substringBefore("\n\nANTWORTVORLAGE:"))
            val stock = request["stock"] as Map<*, *>
            val line = (stock["selectedProductLines"] as List<*>).single() as Map<*, *>
            assertEquals(version, line["productVersionId"])
            assertEquals(expected, (line["amountMilli"] as Number).toLong())
            assertNull(request["shoppingNeed"])
        }
        fun inspect(raw: String) { type("recipe_ai_reply", raw); tap("recipe_ai_inspect") }

        rule.onNodeWithTag("workspace_tab_MORE").performClick(); tap("workspace_go_KITCHEN")
        open("Rezeptvorschläge und JSON-Import")
        tap("recipe_context_stock"); tap("recipe_context_refresh")
        waitFor(hasText("Room-Kontext gebunden", substring = true))
        open("Rezept mit ChatGPT oder anderer KI entwerfen")
        open("Produktversion für KI-Anfrage hinzufügen")
        rule.onNode(hasText("$name · $version") and hasAnyAncestor(isPopup())).performClick()
        prepare(); checkStockInPrompt(500_000L)
        val prior = response("Vorheriger geprüfter Entwurf")
        inspect(prior)
        waitFor(hasText("Entwurf: Vorheriger geprüfter Entwurf · 2 Soll-Portionen"))

        val stale = response("Überholte Bestandsantwort")
        PausedRecipeDecoder.observe(stale)
        inspect(stale)
        try {
            rule.waitUntil(5_000) { PausedRecipeDecoder.started.count == 0L }
            // Robolectric can retain the sandbox singleton across test methods with different application paths.
            val databasePath = requireNotNull(db.openHelper.writableDatabase.path)
            assertTrue(File(databasePath).isAbsolute)
            val other = Room.databaseBuilder(rule.activity.applicationContext, FoodDatabase::class.java,
                databasePath).build()
            try {
                assertEquals(databasePath, other.openHelper.writableDatabase.path)
                assertEquals(batch, other.foodDao().batch(batch)?.id)
                assertEquals(500_000L, other.foodDao().balance(batch))
                FoodStore(other).waste("$token-waste", WasteInput(batch, 100_000L, day, "Synthetischer Bestandswechsel"), true)
            } finally {
                other.close()
            }
            assertEquals(400_000L, dao.balance(batch))
        } finally {
            PausedRecipeDecoder.release.countDown()
        }
        assertTrue(PausedRecipeDecoder.finished.await(5, TimeUnit.SECONDS))
        rule.waitUntil(10_000) { rule.onAllNodesWithText("KI-Antwort wird lokal geprüft.").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithTag("recipe_draft_json").assertTextContains(prior)
        rule.onNodeWithText("Entwurf: Überholte Bestandsantwort · 2 Soll-Portionen").assertDoesNotExist()

        tap("recipe_context_refresh")
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("recipe_ai_prompt").fetchSemanticsNodes().isEmpty() }
        waitFor(hasTestTag("recipe_ai_prepare") and isEnabled()); tap("recipe_ai_prepare")
        checkStockInPrompt(400_000L)
        inspect(response("Aktualisierte Bestandsantwort"))
        waitFor(hasText("Entwurf: Aktualisierte Bestandsantwort · 2 Soll-Portionen"))
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
        assertEquals(before + 1, dao.operationCount())
        assertEquals(recipes, dao.currentRecipes()); assertEquals(meals, dao.activeConsumptionCount())
        assertNull(Shadows.shadowOf(rule.activity).nextStartedActivity)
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

    @Test fun delayedDocumentResultPreservesLaterManualDraftUntilFileIsSelectedAgain() {
        mount(); prepare()
        val raw = prompt().substringAfter("ANTWORTVORLAGE:\n")
        val context = rule.activity.applicationContext
        val file = File.createTempFile("recipe-reply-", ".json", context.cacheDir).apply { writeText(raw) }
        val authority = "synthetic.eg.recipe.reply"
        val uri = Uri.parse("content://$authority/reply.json")
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/json"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                require(uri.path == "/reply.json" && mode == "r")
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
        }
        provider.attachInfo(context, ProviderInfo().apply { this.authority = authority })
        ShadowContentResolver.registerProviderInternal(authority, provider)
        val shadow = Shadows.shadowOf(rule.activity)
        fun openPicker(): Intent {
            tap("recipe_ai_open_document")
            return requireNotNull(shadow.nextStartedActivityForResult).intent.also {
                assertEquals(Intent.ACTION_OPEN_DOCUMENT, it.action)
            }
        }
        fun returnFile(intent: Intent) = rule.runOnUiThread {
            shadow.receiveResult(intent, Activity.RESULT_OK, Intent().setData(uri))
        }
        try {
            val firstPicker = openPicker()
            val manual = """{"note":"Während der Dateiauswahl bearbeitet"}"""
            type("recipe_draft_json", manual)
            returnFile(firstPicker)
            waitFor(hasTestTag("recipe_ai_result"))
            rule.onNodeWithTag("recipe_ai_result")
                .assertTextContains("Antwort nicht übernommen. Der Rezeptentwurf wurde inzwischen geändert.")
            rule.onNodeWithTag("recipe_draft_json").assertTextContains(manual)
            rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()

            returnFile(openPicker())
            waitFor(hasTestTag("recipe_draft_manual_review"))
            rule.onNodeWithTag("recipe_draft_json").assertTextContains(raw)
            rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
        } finally {
            file.delete()
        }
    }

    @Test
    @Config(shadows = [DelayedPanelNanoRuntime::class, PausedRecipeDecoder::class])
    fun lateNanoReplyPreservesManualDraftAndEncryptedCheckpointUntilAnotherGenerationTap() {
        val key = KeyGenerator.getInstance("AES").generateKey()
        val checkpoint = PrivateRecipeDraftEncryptedImportCheckpoint(rule.activity, System::currentTimeMillis,
            { key }, "synthetic-nano-draft-${UUID.randomUUID()}")
        DelayedPanelNanoRuntime.reset()
        try {
            mount(checkpoint = checkpoint)
            waitFor(hasTestTag("direct_ai_check") and isEnabled())
            tap("direct_ai_check")
            waitFor(hasText("Status: Gewähltes Modell bereit"))
            prepare()
            val localPrompt = rule.onNodeWithTag("recipe_ai_nano_prompt").fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
            val localTemplate = RecipeDraftBoundedJson.decode(localPrompt.substringAfter("ANTWORTVORLAGE:\n"))
            val localRequestId = localTemplate.getValue("requestId")
            val raw = JsonOutput.encode(localTemplate + mapOf(
                "title" to "Synthetische Nano-Linsenpfanne",
                "ingredients" to listOf(mapOf("label" to "Linsen", "amount" to 75, "unit" to "g", "basis" to "NET")),
                "steps" to listOf("Linsen garen.")
            ))
            assertNotEquals(prompt(), localPrompt)
            tap("direct_ai_generate")
            rule.waitUntil(5_000) { DelayedPanelNanoRuntime.calls.get() == 1 }
            assertEquals(listOf(localPrompt, localPrompt), DelayedPanelNanoRuntime.sdkPrompts.toList())
            val manual = """{"note":"Mein späterer manueller Entwurf"}"""
            type("recipe_draft_json", manual)
            tap("recipe_draft_encrypted_save")
            assertEquals(manual, checkpoint.load())

            PausedRecipeDecoder.observe(raw)
            try {
                DelayedPanelNanoRuntime.complete(raw)
                rule.waitUntil(5_000) { PausedRecipeDecoder.started.count == 0L }
            } finally {
                PausedRecipeDecoder.release.countDown()
            }
            waitFor(hasTestTag("direct_ai_generate") and isEnabled())
            rule.onNodeWithTag("recipe_ai_result")
                .assertTextContains("Antwort nicht übernommen. Der Rezeptentwurf wurde inzwischen geändert.")
            rule.onNodeWithTag("recipe_draft_json").assertTextContains(manual)
            rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
            assertEquals(manual, checkpoint.load())

            DelayedPanelNanoRuntime.response = CompletableFuture()
            tap("direct_ai_generate")
            rule.waitUntil(5_000) { DelayedPanelNanoRuntime.calls.get() == 2 }
            DelayedPanelNanoRuntime.complete(raw)
            waitFor(hasTestTag("recipe_draft_manual_review"))
            val projected = rule.onNodeWithTag("recipe_draft_json").fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
            val v1 = RecipeDraftBoundedJson.decode(projected)
            assertEquals("recipe.draft", v1["messageType"])
            assertEquals(localRequestId, (v1["meta"] as Map<*, *>)["traceId"])
            val payload = v1["payload"] as Map<*, *>
            assertEquals(localRequestId, payload["draftId"])
            assertEquals("Synthetische Nano-Linsenpfanne", payload["title"])
            rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
            assertNull(checkpoint.load())
        } finally {
            checkpoint.discard()
        }
    }

    @Test
    @Config(shadows = [DelayedPanelNanoRuntime::class, PausedRecipeDecoder::class])
    fun rejectedNanoContentKeepsReadinessUntilAnExplicitRetryOrModelChange() {
        DelayedPanelNanoRuntime.reset()
        mount()
        waitFor(hasTestTag("direct_ai_check") and isEnabled())
        tap("direct_ai_check")
        waitFor(hasText("Status: Gewähltes Modell bereit"))
        val manual = """{"note":"Bestehender manueller Entwurf"}"""
        type("recipe_draft_json", manual)
        prepare()
        val localPrompt = rule.onNodeWithTag("recipe_ai_nano_prompt").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        val localTemplate = RecipeDraftBoundedJson.decode(localPrompt.substringAfter("ANTWORTVORLAGE:\n"))
        val valid = JsonOutput.encode(localTemplate + mapOf(
            "title" to "Nano-Linsenpfanne nach erneutem Versuch",
            "ingredients" to listOf(mapOf("label" to "Linsen", "amount" to 75, "unit" to "g", "basis" to "NET")),
            "steps" to listOf("Linsen garen.")
        ))

        tap("direct_ai_generate")
        rule.waitUntil(5_000) { DelayedPanelNanoRuntime.calls.get() == 1 }
        DelayedPanelNanoRuntime.complete("{")
        waitFor(hasTestTag("direct_ai_message") and hasText("NANO_REPLY_JSON_FORMAT_OR_LIMIT", substring = true))
        rule.onNodeWithTag("recipe_draft_json").assertTextContains(manual)
        rule.onNodeWithTag("recipe_draft_manual_review").assertDoesNotExist()
        rule.onNodeWithTag("recipe_draft_save_confirmed").assertDoesNotExist()
        assertEquals(1, DelayedPanelNanoRuntime.calls.get())
        assertEquals(2, DelayedPanelNanoRuntime.statusChecks.get())
        rule.onNodeWithTag("direct_ai_status").assertTextContains("Status: Gewähltes Modell bereit")
        rule.onNodeWithTag("direct_ai_model_name").assertTextContains("Von SDK/API gemeldeter Modellname: nano-3")
        rule.onNodeWithTag("direct_ai_message").assertTextContains("Die Nano-Antwort wurde nicht übernommen.", substring = true)
        rule.onNodeWithTag("direct_ai_generate").assertIsEnabled()

        DelayedPanelNanoRuntime.response = CompletableFuture()
        tap("direct_ai_generate")
        rule.waitUntil(5_000) { DelayedPanelNanoRuntime.calls.get() == 2 }
        DelayedPanelNanoRuntime.complete(valid)
        waitFor(hasText("Entwurf: Nano-Linsenpfanne nach erneutem Versuch · 2 Soll-Portionen"))
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
        rule.onNodeWithTag("recipe_draft_save_confirmed").assertDoesNotExist()
        assertEquals(3, DelayedPanelNanoRuntime.statusChecks.get())

        DelayedPanelNanoRuntime.response = CompletableFuture()
        tap("direct_ai_generate")
        rule.waitUntil(5_000) { DelayedPanelNanoRuntime.calls.get() == 3 }
        DelayedPanelNanoRuntime.reportedModelName = "nano-4-fast"
        DelayedPanelNanoRuntime.complete(valid)
        waitFor(hasTestTag("direct_ai_message") and hasText("MODEL_CHANGED", substring = true))
        rule.onNodeWithTag("direct_ai_status").assertTextContains("Status: Derzeit nicht verfügbar")
        rule.onNodeWithTag("direct_ai_model_name").assertDoesNotExist()
        rule.onNodeWithTag("direct_ai_generate").assertIsNotEnabled()
        rule.onNodeWithText("Entwurf: Nano-Linsenpfanne nach erneutem Versuch · 2 Soll-Portionen").assertExists()
    }

    @Test
    @Config(shadows = [DelayedPanelNanoRuntime::class, PausedRecipeDecoder::class, SavedFastPanelSettings::class])
    fun fastModelUsesOnlyTheDisplayedRecipeContentAndLeavesTheReturnedDraftUnconfirmed() {
        DelayedPanelNanoRuntime.reset()
        DelayedPanelNanoRuntime.reportedModelName = "nano-4-fast"
        mount()
        waitFor(hasTestTag("direct_ai_check") and isEnabled())
        tap("direct_ai_check")
        waitFor(hasText("Status: Gewähltes Modell bereit"))
        prepare()
        val shown = rule.onNodeWithTag("recipe_ai_nano_prompt").fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        val content = RecipeDraftBoundedJson.decode(shown.substringAfter("ANTWORTVORLAGE:\n"))
        assertEquals(setOf("title", "ingredients", "steps", "warnings"), content.keys)
        val raw = JsonOutput.encode(content + mapOf(
            "title" to "Nano-Fast Reis mit Erbsen",
            "ingredients" to listOf(mapOf("label" to "Reis", "amount" to 75, "unit" to "g", "basis" to "NET")),
            "steps" to listOf("Reis und Erbsen garen.")
        ))
        tap("direct_ai_generate")
        rule.waitUntil(5_000) { DelayedPanelNanoRuntime.calls.get() == 1 }
        assertEquals(listOf(shown, shown), DelayedPanelNanoRuntime.sdkPrompts.toList())
        DelayedPanelNanoRuntime.complete(raw)
        waitFor(hasText("Entwurf: Nano-Fast Reis mit Erbsen · 2 Soll-Portionen"))
        rule.onNodeWithTag("recipe_draft_manual_review_checkbox").assertIsOff()
        rule.onNodeWithTag("recipe_draft_save_confirmed").assertDoesNotExist()
        assertEquals(1, DelayedPanelNanoRuntime.calls.get())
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
