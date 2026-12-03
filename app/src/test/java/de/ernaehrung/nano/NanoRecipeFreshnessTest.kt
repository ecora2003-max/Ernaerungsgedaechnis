package de.ernaehrung.nano

import de.eg.recipe.JsonOutput
import de.ernaehrung.demo.data.ai.DirectModelFailure
import de.ernaehrung.demo.data.ai.DirectRecipeMode
import de.ernaehrung.demo.data.ai.NanoRecipeEngine
import de.ernaehrung.demo.data.integration.RecipeAiExchange
import de.ernaehrung.demo.data.integration.RecipeContextContentBinding as Content
import de.ernaehrung.demo.data.integration.RecipeDraftHostGate as Gate
import de.ernaehrung.demo.data.integration.RecipeRequestPreferences
import java.time.OffsetDateTime
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** Pause SDK futures without constructing an ML Kit model or running inference. */
@Implements(NanoRuntime::class, isInAndroidSdk = false)
class PausedNanoRuntime {
    companion object {
        var limit = CompletableFuture.completedFuture(4096)
        var tokens = CompletableFuture.completedFuture(20)
        var reply = ""
        val calls = mutableListOf<String>()
        var closes = 0
    }
    private lateinit var name: String
    @Implementation fun __constructor__(previewFast: Boolean) {
        name = if (previewFast) "nano-4-fast" else "nano-3"
    }
    @Implementation fun checkStatus(): CompletableFuture<Int> = CompletableFuture.completedFuture(NanoRuntime.AVAILABLE)
    @Implementation fun modelName(): CompletableFuture<String> = CompletableFuture.completedFuture(name)
    @Implementation fun tokenLimit(): CompletableFuture<Int> = limit
    @Implementation fun countTokens(prompt: String, outputTokens: Int): CompletableFuture<Int> {
        calls += "count:$prompt"
        return tokens
    }
    @Implementation fun generate(prompt: String, outputTokens: Int): CompletableFuture<NanoRuntime.Reply> {
        calls += "generate:$prompt"
        return CompletableFuture.completedFuture(NanoRuntime.Reply(reply, 0))
    }
    @Implementation fun close() { closes++ }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [PausedNanoRuntime::class])
class NanoRecipeFreshnessTest {
    private val captured = OffsetDateTime.parse("2026-11-06T22:59:59Z")
    private var clock = captured
    private val engine = NanoRecipeEngine(now = { clock })
    private val request: RecipeAiExchange.Prepared = run {
        val flags = Gate.Flags(true, false, false)
        val at = captured.toInstant()
        val stock = Content.Snapshot(Content.Source.STOCK, "LOCAL_ROOM_STOCK_V1", "revision", at, emptyList())
        val context = Gate.typedContext(flags, at, Gate.Evidence(stock, true), null, null)
        RecipeAiExchange.prepare(RecipeAiExchange.Input("Testrezept", 2, emptySet(), RecipeRequestPreferences(),
            emptyList(), flags, context), "synthetic-nano", captured)
    }
    private var binding: String? = request.inputBinding
    private suspend fun result(mode: DirectRecipeMode) = runCatching { engine.generate(mode, request) { binding } }

    @Before fun resetRuntime() {
        PausedNanoRuntime.limit = CompletableFuture.completedFuture(4096)
        PausedNanoRuntime.tokens = CompletableFuture.completedFuture(20)
        PausedNanoRuntime.reply = JsonOutput.encode(mapOf(
            "requestId" to request.requestId, "title" to "Linseneintopf",
            "ingredients" to listOf(mapOf("label" to "Linsen", "amount" to 75, "unit" to "g", "basis" to "NET")),
            "steps" to listOf("Linsen garen."), "warnings" to emptyList<String>()
        ))
        PausedNanoRuntime.calls.clear()
        PausedNanoRuntime.closes = 0
    }

    @Test fun midnightDuringLimitLookupWithholdsThePromptEvenFromTokenCounting() = runBlocking {
        PausedNanoRuntime.limit = CompletableFuture()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { result(DirectRecipeMode.NANO4_FAST) }
        clock = captured.plusSeconds(1)
        PausedNanoRuntime.limit.complete(4096)
        assertEquals("NANO_REQUEST_STALE", (pending.await().exceptionOrNull() as? DirectModelFailure)?.code)
        assertTrue(PausedNanoRuntime.calls.isEmpty())
        assertEquals(1, PausedNanoRuntime.closes)
    }

    @Test fun expiredOrRevokedRequestDuringTokenCountingCannotStartInference() = runBlocking {
        for (expire in listOf(true, false)) {
            resetRuntime()
            clock = captured
            binding = request.inputBinding
            PausedNanoRuntime.tokens = CompletableFuture()
            val pending = async(start = CoroutineStart.UNDISPATCHED) { result(DirectRecipeMode.NANO3) }
            assertEquals(listOf("count:${request.nanoPrompt}"), PausedNanoRuntime.calls)
            if (expire) clock = captured.plusSeconds(1) else binding = null
            PausedNanoRuntime.tokens.complete(20)
            assertEquals("NANO_REQUEST_STALE", (pending.await().exceptionOrNull() as? DirectModelFailure)?.code)
            assertEquals(listOf("count:${request.nanoPrompt}"), PausedNanoRuntime.calls)
            assertEquals(1, PausedNanoRuntime.closes)
        }
    }

    @Test fun cancellingAnOutstandingTokenCountClosesTheClientWithoutGenerating() = runBlocking {
        PausedNanoRuntime.tokens = CompletableFuture()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { result(DirectRecipeMode.NANO4_FAST) }
        pending.cancelAndJoin()
        assertTrue(PausedNanoRuntime.tokens.isCancelled)
        assertEquals(listOf("count:${request.nanoPrompt}"), PausedNanoRuntime.calls)
        assertEquals(1, PausedNanoRuntime.closes)
    }

    @Test fun freshRequestsReachBothSdkCallsInBothSelectedModes() = runBlocking {
        for ((mode, name) in listOf(DirectRecipeMode.NANO3 to "nano-3", DirectRecipeMode.NANO4_FAST to "nano-4-fast")) {
            resetRuntime()
            val reply = result(mode).getOrThrow()
            assertEquals(name, reply.verifiedModel)
            val inspected = RecipeAiExchange.inspectResponse(request, request.inputBinding, reply.text, clock)
            assertEquals("Linseneintopf", inspected.draft.title)
            assertEquals(request.flags, inspected.draft.flags)
            assertEquals(listOf("count:${request.nanoPrompt}", "generate:${request.nanoPrompt}"), PausedNanoRuntime.calls)
            assertEquals(1, PausedNanoRuntime.closes)
        }
    }
}
