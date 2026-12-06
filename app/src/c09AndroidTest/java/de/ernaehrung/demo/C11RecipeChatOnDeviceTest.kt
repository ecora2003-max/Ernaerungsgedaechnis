package de.ernaehrung.demo

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.eg.recipe.JsonOutput
import de.ernaehrung.demo.data.ai.DirectRecipeMode
import de.ernaehrung.demo.data.ai.GeminiCloudClient
import de.ernaehrung.demo.data.ai.PrivateGeminiSettings
import de.ernaehrung.demo.data.local.C11RecipePreferences
import de.ernaehrung.demo.data.local.C11RecipePreferenceStore
import de.ernaehrung.demo.data.local.FoodDatabase
import de.ernaehrung.demo.data.offers.OfferHttp
import de.ernaehrung.demo.data.offers.OfferHttpReply
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.DirectRecipeAiViewModel
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.screens.LocalC11RecipeAiModel
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real candidate Activity and the production v1 reply gate. The fixture
 * phase injects an HTTP fake through a test-only composition, with an in-memory
 * synthetic credential; no real API key is installed and no socket is opened.
 * Fixture screenshots explicitly say TESTFIXTUR, not live Gemini evidence.
 */
@RunWith(AndroidJUnit4::class)
class C11RecipeChatOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val evidence by lazy { C10DeviceEvidence(compose, "c11-chat") }
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun text(tag: String) =
        node(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun type(tag: String, value: String) {
        evidence.waitFor(tag)
        node(tag).performTextReplacement(value)
        finishDeviceTextEditing(compose)
    }

    private fun closeDialog() = compose.onNodeWithContentDescription("Schließen").performClick()
    private fun options() = evidence.tap("c12_chat_context_info", scroll = false)
    private fun withNoStock() {
        options()
        compose.onNodeWithText("Vorrat und weitere Kontextangaben").performScrollTo().performClick()
        node("recipe_context_stock").performScrollTo().assertIsOn().performClick()
        closeDialog(); closeDialog()
    }
    private fun preparedPrompt(): String {
        evidence.waitFor("c11_chat_cloud_consent")
        compose.onNodeWithText("Übermittelte Daten anzeigen").performScrollTo().performClick()
        evidence.waitFor("recipe_ai_prompt")
        node("recipe_ai_share").assertDoesNotExist()
        node("recipe_ai_nano_prompt").assertDoesNotExist()
        return text("recipe_ai_prompt")
    }

    /** Test-only fake generator copies the host-issued, current v1 binding. */
    private fun fixtureFrom(prompt: String, title: String): String {
        val template = JSONObject(prompt.substringAfter("ANTWORTVORLAGE:\n").trim())
        val payload = template.getJSONObject("payload")
        payload.put("title", title)
        payload.put("ingredients", JSONArray().put(JSONObject()
            .put("label", "Kichererbsen").put("foodTypeId", "ingredient-1").put("sourceStatus", "UNKNOWN")
            .put("quantity", JSONObject().put("amount", 200).put("unit", "g")
                .put("basis", "DRAINED").put("confirmed", false))))
        payload.put("steps", JSONArray().put("Kichererbsen erhitzen."))
        payload.put("warnings", JSONArray().put("Synthetische Testantwort, kein Cloud-Aufruf."))
        return template.toString()
    }

    private fun openChatFromHome() {
        evidence.tab("HOME")
        evidence.tap("c09_home_find_meal")
        evidence.waitFor("c11_recipes_tab")
        node("c11_recipes_tab").assertIsSelected()
        evidence.tap("c11_chat_tab", scroll = false)
        node("c11_chat_tab").assertIsSelected()
    }

    private fun modelSettings() {
        options()
        compose.onNodeWithText("Gemini 3.5 Flash-Lite einrichten").performScrollTo().performClick()
        evidence.waitFor("direct_ai_check")
        node("c11_chat_fixed_model").assertTextEquals("Gemini 3.5 Flash-Lite")
        compose.onNodeWithText("Direktes Rezeptmodell").assertDoesNotExist()
        node("recipe_ai_nano_prompt").assertDoesNotExist()
    }

    private fun sendApproved() {
        node("direct_ai_generate").assertIsEnabled()
        evidence.tap("direct_ai_generate")
    }

    @Test fun twoChatTurnsShowUnverifiedCardsWithFreshBindingsAndNoBookings() = runBlocking {
        prepareUnlockedTestDevice()
        val context = compose.activity.applicationContext
        assertEquals("de.ernaehrung.demo.c12functional", context.packageName)
        assertTrue(context.resources.getBoolean(R.bool.c09_functional_enabled))
        val db = FoodDatabase.localSandbox(context)
        val dao = db.foodDao()
        val before = dao.operationCount()
        val purchases = dao.purchases()
        val eaten = dao.activeConsumptionCount()
        val stock = dao.planningBatches()
        val prefStore = C11RecipePreferenceStore(context)
        val previousPreferences = prefStore.read()
        val prefFixture = "Testvorliebe-Kichererbsen"
        assertTrue(prefStore.save(C11RecipePreferences(likes = prefFixture, maxMinutes = 25)))
        try {
            // Actual unconfigured app: fixed cloud model and no key/transmission.
            openChatFromHome()
            modelSettings()
            compose.onAllNodesWithText("gemini-3.5-flash-lite", substring = true).fetchSemanticsNodes()
                .also { assertTrue(it.isNotEmpty()) }
            node("direct_ai_check").assertIsNotEnabled()
            closeDialog(); closeDialog()
            withNoStock()
            options()
            evidence.tap("c11_chat_include_preferences")
            closeDialog()
            type("recipe_ai_wish", "Ein warmes Rezept mit Kichererbsen")
            evidence.shot("chat-composer", "recipe_ai_wish", "Ein warmes Rezept", scroll = false)
            evidence.tap("recipe_ai_prepare", scroll = false)
            val withheld = preparedPrompt()
            assertFalse(withheld.contains(prefFixture))
            node("direct_ai_generate").assertIsNotEnabled()
            closeDialog()
            options()
            evidence.tap("c11_chat_include_preferences")
            closeDialog()
            node("recipe_ai_prompt").assertDoesNotExist()
            evidence.tap("recipe_ai_prepare", scroll = false)
            val shared = preparedPrompt()
            assertTrue(shared.contains(prefFixture))
            assertTrue(shared.contains("25 Minuten"))
            closeDialog()

            // Test-only injection into the same production workspace and Activity.
            val modelName = "models/gemini-3.5-flash-lite"
            val syntheticCredential = "TEST_ONLY_NOT_A_REAL_CREDENTIAL"
            val firstTitle = "TESTFIXTUR · Kichererbsenpfanne"
            val secondTitle = "TESTFIXTUR · Kichererbsen mit Tomaten"
            val getCount = AtomicInteger()
            val postCount = AtomicInteger()
            var firstRaw: String? = null
            val fakeTransport = OfferHttp { req ->
                assertEquals("generativelanguage.googleapis.com", req.uri.host)
                assertEquals(syntheticCredential, req.headers["x-goog-api-key"])
                if (req.method == "GET") {
                    getCount.incrementAndGet()
                    assertEquals("/v1beta/$modelName", req.uri.path)
                    OfferHttpReply(200, emptyMap(), JsonOutput.encode(mapOf(
                        "name" to modelName, "displayName" to "TESTFIXTUR",
                        "supportedGenerationMethods" to listOf("generateContent")
                    )))
                } else {
                    assertEquals("POST", req.method)
                    assertEquals("/v1beta/$modelName:generateContent", req.uri.path)
                    val request = JSONObject(requireNotNull(req.body).toString(Charsets.UTF_8))
                    val prompt = request.getJSONArray("contents").getJSONObject(0)
                        .getJSONArray("parts").getJSONObject(0).getString("text")
                    val raw = when (postCount.incrementAndGet()) {
                        1 -> fixtureFrom(prompt, firstTitle).also { firstRaw = it }
                        2 -> requireNotNull(firstRaw) // stale, bound to first request
                        3 -> fixtureFrom(prompt, secondTitle)
                        else -> error("Unexpected automatic/replayed model call")
                    }
                    OfferHttpReply(200, emptyMap(), JsonOutput.encode(mapOf(
                        "modelVersion" to modelName.removePrefix("models/"),
                        "candidates" to listOf(mapOf(
                            "finishReason" to "STOP", "content" to mapOf(
                                "parts" to listOf(mapOf("text" to raw))
                            )
                        ))
                    )))
                }
            }
            lateinit var fakeModel: DirectRecipeAiViewModel
            compose.runOnUiThread {
                fakeModel = DirectRecipeAiViewModel(
                    context, cloud = GeminiCloudClient(fakeTransport), fixedC11Model = true,
                    readConfigurationOverride = {
                        // A legacy stored Nano/model choice cannot override the C11 pin.
                        PrivateGeminiSettings.Settings(mode = DirectRecipeMode.NANO3,
                            key = syntheticCredential, model = "models/gemini-old", revision = "test-fixture")
                    }
                )
                compose.activity.setContent {
                    CompositionLocalProvider(LocalC09Enabled provides true, LocalC11RecipeAiModel provides fakeModel) {
                        DemoTheme { LocalWorkspaceApp() }
                    }
                }
            }
            openChatFromHome()
            modelSettings()
            compose.waitUntil(20_000) { fakeModel.state.value.loaded }
            compose.runOnUiThread {
                fakeModel.choose(DirectRecipeMode.NANO3)
                fakeModel.selectCloudModel("models/gemini-old")
            }
            assertEquals(DirectRecipeMode.CLOUD, fakeModel.state.value.mode)
            assertEquals(modelName, fakeModel.state.value.selectedCloudModel)
            assertEquals(0, getCount.get())
            assertEquals(0, postCount.get())
            evidence.tap("direct_ai_check")
            compose.waitUntil(20_000) { getCount.get() >= 1 && fakeModel.state.value.ready }
            assertEquals(DirectRecipeMode.CLOUD, fakeModel.state.value.mode)
            assertEquals(modelName, fakeModel.state.value.selectedCloudModel)
            assertTrue(fakeModel.state.value.cloudModels.isEmpty())
            closeDialog(); closeDialog()
            withNoStock()
            type("recipe_ai_wish", "Ein warmes Rezept mit Kichererbsen")
            evidence.tap("recipe_ai_prepare", scroll = false)
            preparedPrompt()
            assertEquals(0, postCount.get())
            sendApproved()
            evidence.waitFor("c11_chat_recipe_card")
            evidence.waitFor("c11_chat_user_message")
            evidence.waitFor("c11_chat_assistant_message")
            compose.onNodeWithText(firstTitle).assertExists()
            assertEquals(1, postCount.get())
            node("recipe_draft_save_confirmed").assertDoesNotExist()
            node("c10_recipe_save_and_plan").assertDoesNotExist()
            evidence.shot("chat-testfixture-card", "c11_chat_recipe_card", firstTitle)
            evidence.tap("c11_chat_recipe_view")
            compose.onNodeWithText("Kichererbsen · 200 g").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Kichererbsen erhitzen.").assertExists()
            evidence.shot("chat-testfixture-details", "c11_chat_recipe_card", "Kichererbsen · 200 g", scroll = false)
            assertEquals(before, dao.operationCount())

            // Follow-up includes the actual last inspected recipe rather than
            // an invented conversation; a stale v1 result must be rejected.
            type("recipe_ai_wish", "Bitte ergänze Tomaten")
            evidence.tap("recipe_ai_prepare", scroll = false)
            val followUp = preparedPrompt()
            assertTrue(followUp.contains("Bitte ergänze Tomaten"))
            assertTrue(followUp.contains(firstTitle))
            assertTrue(followUp.contains("Kichererbsen"))
            assertEquals(1, postCount.get())
            sendApproved()
            evidence.waitFor("recipe_ai_result")
            node("recipe_ai_result").assertTextContains("Antwort nicht übernommen", substring = true)
            compose.onAllNodesWithTag("c11_chat_recipe_card").assertCountEquals(1)
            assertEquals(2, postCount.get())

            // A new request and new explicit approval, not automatic retry.
            type("recipe_ai_wish", "Bitte ergänze Tomaten")
            evidence.tap("recipe_ai_prepare", scroll = false)
            preparedPrompt()
            assertEquals(2, postCount.get())
            sendApproved()
            compose.waitUntil(30_000) {
                compose.onAllNodesWithTag("c11_chat_recipe_card").fetchSemanticsNodes().size == 2
            }
            compose.onAllNodesWithTag("c11_chat_recipe_save").assertCountEquals(1)
            compose.onAllNodesWithTag("c11_chat_recipe_plan").assertCountEquals(1)
            compose.onNodeWithText("Früherer Entwurf · nur zum Ansehen").assertExists()
            compose.onNodeWithText(secondTitle).assertExists()
            assertEquals(3, postCount.get())

            // Planning action opens independent review, rather than silently saving.
            evidence.tap("c11_chat_recipe_plan")
            evidence.waitFor("recipe_draft_manual_review")
            node("recipe_draft_manual_review").assertIsNotEnabled()
            node("recipe_draft_save_confirmed").assertDoesNotExist()
            assertEquals(before, dao.operationCount())

            closeDialog()
            // The tab switch itself doesn't discard the RAM-only chat or write data.
            evidence.tap("c11_recipes_tab", scroll = false)
            node("c11_chat_recipe_card").assertDoesNotExist()
            evidence.tap("c11_chat_tab", scroll = false)
            compose.onAllNodesWithTag("c11_chat_recipe_card").assertCountEquals(2)
            options()
            evidence.tap("c11_chat_clear")
            compose.onAllNodesWithTag("c11_chat_recipe_card").assertCountEquals(0)
            compose.onAllNodesWithTag("c11_chat_user_message").assertCountEquals(0)
            assertEquals(before, dao.operationCount())
            assertEquals(purchases, dao.purchases())
            assertEquals(eaten, dao.activeConsumptionCount())
            assertEquals(stock, dao.planningBatches())
            assertEquals(3, postCount.get())
        } finally {
            assertTrue(prefStore.save(previousPreferences))
        }
    }
}
