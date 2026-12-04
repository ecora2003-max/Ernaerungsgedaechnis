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
        var fastReply = ""
        var pauseFast = false
        val fastCalls = mutableListOf<Pair<Any, CompletableFuture<NanoRuntime.Reply>>>()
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
    @Implementation fun generateBound(prompt: String, outputTokens: Int, token: Any): CompletableFuture<NanoRuntime.Reply> {
        calls += "generate:$prompt"
        val pending = CompletableFuture<NanoRuntime.Reply>()
        fastCalls += token to pending
        if (!pauseFast) pending.complete(NanoRuntime.Reply(fastReply, 0, token))
        return pending
    }
    @Implementation fun close() { closes++ }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [PausedNanoRuntime::class])
class NanoRecipeFreshnessTest {
    private val captured = OffsetDateTime.parse("2026-11-06T22:59:59Z")
    private var clock = captured
    private val engine = NanoRecipeEngine(now = { clock })
    private fun prepare(id: String): RecipeAiExchange.Prepared {
        val flags = Gate.Flags(true, false, false)
        val at = captured.toInstant()
        val stock = Content.Snapshot(Content.Source.STOCK, "LOCAL_ROOM_STOCK_V1", "revision", at, emptyList())
        val context = Gate.typedContext(flags, at, Gate.Evidence(stock, true), null, null)
        return RecipeAiExchange.prepare(RecipeAiExchange.Input("Testrezept", 2, emptySet(), RecipeRequestPreferences(),
            emptyList(), flags, context), id, captured)
    }
    private val request = prepare("synthetic-nano")
    private var binding: String? = request.inputBinding
    private suspend fun result(mode: DirectRecipeMode) = runCatching { engine.generate(mode, request) { binding } }

    @Before fun resetRuntime() {
        PausedNanoRuntime.limit = CompletableFuture.completedFuture(4096)
        PausedNanoRuntime.tokens = CompletableFuture.completedFuture(20)
        val recipe = mapOf(
            "title" to "Linseneintopf",
            "ingredients" to listOf(mapOf("label" to "Linsen", "amount" to 75, "unit" to "g", "basis" to "NET")),
            "steps" to listOf("Linsen garen."), "warnings" to emptyList<String>()
        )
        PausedNanoRuntime.reply = JsonOutput.encode(recipe + ("requestId" to request.requestId))
        PausedNanoRuntime.fastReply = JsonOutput.encode(recipe)
        PausedNanoRuntime.pauseFast = false
        PausedNanoRuntime.fastCalls.clear()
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
        assertEquals(listOf("count:${request.nano4FastPrompt}"), PausedNanoRuntime.calls)
        assertEquals(1, PausedNanoRuntime.closes)
    }

    @Test fun fastConcurrentCallsBindReturnedContentToTheirOwnPreparedRequestAndRejectCrossedReplies() = runBlocking {
        val second = prepare("second-nonce-same-input")
        assertEquals(request.inputBinding, second.inputBinding)
        for (swapTokens in listOf(false, true)) {
            resetRuntime()
            PausedNanoRuntime.pauseFast = true
            val requests = listOf(request, second)
            val work = requests.map { prepared ->
                async(start = CoroutineStart.UNDISPATCHED) {
                    runCatching { engine.generate(DirectRecipeMode.NANO4_FAST, prepared) { binding } }
                }
            }
            assertEquals(2, PausedNanoRuntime.fastCalls.size)
            val tokens = PausedNanoRuntime.fastCalls.map { it.first }
            assertNotSame(tokens[0], tokens[1])
            for (i in requests.indices.reversed()) {
                val raw = PausedNanoRuntime.fastReply.replace("Linseneintopf", "Rezept $i")
                val token = tokens[if (swapTokens) 1 - i else i]
                PausedNanoRuntime.fastCalls[i].second.complete(NanoRuntime.Reply(raw, 0, token))
            }
            for (i in requests.indices) {
                val answer = work[i].await()
                if (swapTokens) {
                    assertEquals("NANO_REPLY_REQUEST_MISMATCH", (answer.exceptionOrNull() as DirectModelFailure).code)
                } else {
                    val rawV1 = answer.getOrThrow().text
                    val draft = RecipeAiExchange.inspectResponse(requests[i], requests[i].inputBinding, rawV1, clock)
                    assertEquals(requests[i].requestId, draft.draftId)
                    assertEquals("Rezept $i", draft.draft.title)
                    assertTrue(runCatching { RecipeAiExchange.inspectResponse(requests[1 - i], requests[i].inputBinding, rawV1, clock) }.isFailure)
                }
            }
        }
    }

    @Test fun fastReplyCannotSetEnvelopeFieldsOrBypassCancellationOrExpiredContext() = runBlocking {
        // Extra fields, including a correct request ID from the legacy protocol, are rejected.
        PausedNanoRuntime.fastReply = PausedNanoRuntime.reply
        assertEquals("NANO_REPLY_CONTENT_SHAPE", (result(DirectRecipeMode.NANO4_FAST).exceptionOrNull() as DirectModelFailure).code)
        for (change in listOf("binding", "expiry", "cancel")) {
            resetRuntime()
            clock = captured
            binding = request.inputBinding
            PausedNanoRuntime.pauseFast = true
            val work = async(start = CoroutineStart.UNDISPATCHED) { result(DirectRecipeMode.NANO4_FAST) }
            val (token, callback) = PausedNanoRuntime.fastCalls.single()
            if (change == "cancel") {
                work.cancelAndJoin()
                assertTrue(callback.isCancelled)
                assertFalse(callback.complete(NanoRuntime.Reply(PausedNanoRuntime.fastReply, 0, token)))
            } else {
                if (change == "binding") binding = null else clock = captured.plusSeconds(1)
                callback.complete(NanoRuntime.Reply(PausedNanoRuntime.fastReply, 0, token))
                assertEquals("NANO_REQUEST_STALE", (work.await().exceptionOrNull() as DirectModelFailure).code)
            }
        }
    }

    @Test fun freshRequestsReachBothSdkCallsInBothSelectedModes() = runBlocking {
        for ((mode, name) in listOf(DirectRecipeMode.NANO3 to "nano-3", DirectRecipeMode.NANO4_FAST to "nano-4-fast")) {
            resetRuntime()
            val reply = result(mode).getOrThrow()
            assertEquals(name, reply.verifiedModel)
            val inspected = RecipeAiExchange.inspectResponse(request, request.inputBinding, reply.text, clock)
            assertEquals("Linseneintopf", inspected.draft.title)
            assertEquals(request.flags, inspected.draft.flags)
            val prompt = if (mode == DirectRecipeMode.NANO4_FAST) request.nano4FastPrompt else request.nanoPrompt
            assertEquals(listOf("count:$prompt", "generate:$prompt"), PausedNanoRuntime.calls)
            assertEquals(1, PausedNanoRuntime.closes)
        }
    }
}
