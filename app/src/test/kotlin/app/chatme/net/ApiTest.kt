package app.chatme.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.io.File
import java.io.IOException
import okhttp3.mockwebserver.SocketPolicy

class ApiTest {
    @Test
    fun officialPresetsFetchModelsAndStreamChat() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val localUrl = server.url("/").newBuilder().encodedPath(request.url.encodedPath)
                    .encodedQuery(request.url.encodedQuery).build()
                chain.proceed(request.newBuilder().url(localUrl).build())
            }.build()
            val api = Api(client)
            for ((host, model) in listOf("api.x.ai" to "grok-test", "api.anthropic.com" to "claude-test")) {
                val claude = host == "api.anthropic.com"
                server.enqueue(MockResponse().setBody(if (claude)
                    """{"data":[{"id":"claude-test","display_name":"Claude Test","capabilities":{"effort":{"supported":true,"low":{"supported":true},"high":{"supported":false}}}}],"has_more":true,"last_id":"claude-test"}"""
                    else """{"data":[{"id":"grok-test"}]}"""))
                if (claude) server.enqueue(MockResponse().setBody("""{"data":[{"id":"second"}],"has_more":false}"""))
                val url = "https://$host/v1"
                val listed = api.listModels(url, "test-key")
                val first = server.takeRequest()
                assertEquals("Bearer test-key", first.getHeader("Authorization"))
                assertEquals(model, listed.first().id)
                if (claude) {
                    assertEquals(listOf("low"), listed.first().efforts)
                    assertEquals("Claude Test", listed.first().displayName)
                    assertEquals("second", listed.last().id)
                    assertEquals("2026-10-21", first.getHeader("anthropic-version"))
                    assertEquals("claude-test", server.takeRequest().requestUrl!!.queryParameter("after_id"))
                } else {
                    assertEquals("/v1/models", first.path)
                    assertNull(first.getHeader("anthropic-version"))
                }
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"OK\"}}]}\n\ndata: [DONE]\n\n"))
                assertEquals("OK", api.streamChat(url, "test-key", model, listOf(ChatTurn("user", "你好"))) {})
                val chat = server.takeRequest()
                assertEquals("/v1/chat/completions", chat.path)
                assertEquals("Bearer test-key", chat.getHeader("Authorization"))
                assertTrue(chat.body.readUtf8().contains("\"model\":\"$model\""))
                if (claude) {
                    server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                        "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"summary\"}}\n\n" +
                            "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"OK\"}}\n\n" +
                            "data: {\"type\":\"message_stop\"}\n\n"))
                    val turns = listOf(ChatTurn("system", "identity"), ChatTurn("user", "hello"))
                    val summaries = mutableListOf<String>()
                    assertEquals("OK", api.streamChat(url, "test-key", model, turns, "low", onReasoningDelta = { summaries.add(it) }) {})
                    assertEquals(listOf("summary"), summaries)
                    val native = server.takeRequest()
                    assertEquals("/v1/messages", native.path)
                    assertEquals("Bearer test-key", native.getHeader("Authorization"))
                    val body = native.body.readUtf8()
                    assertTrue(body.contains("\"output_config\":{\"effort\":\"low\"}"))
                    assertTrue(body.contains("\"system\":\"identity\""))
                    assertFalse(body.contains("\"role\":\"system\""))
                }
            }
        }
    }

    @Test
    fun chunksAllowWhitespaceAndReadOnlyDeltaContent() {
        assertEquals("你好\n", deltaText("""{ "choices" : [{ "delta" : { "content" : "你好\n" }}] }"""))
        assertEquals("", deltaText("""{"choices":[{"delta":{"role":"assistant"}}]}"""))
        assertEquals("", deltaText("""{"choices":[],"usage":{"content":"not a reply"}}"""))
        assertEquals("OK", deltaText("""{"choices":[{"delta":{"content":[{"type":"thinking"},{"type":"text","text":"OK"}]}}]}"""))
    }

    @Test
    fun requestContainsOneUserTurnAndSelectedEffort() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\ndata: [DONE]\n\n"))
            val result = Api().streamChat(server.url("/v1").toString(), "test-key", "model",
                listOf(ChatTurn("system", "identity"), ChatTurn("user", "only-once")), "high") {}
            assertEquals("你好", result)
            val request = server.takeRequest(5, TimeUnit.SECONDS)!!
            val body = request.body.readUtf8()
            assertEquals("/v1/chat/completions", request.path)
            assertEquals(1, Regex("only-once").findAll(body).count())
            assertTrue(body.contains("\"reasoning_effort\":\"high\""))
        }
    }

    @Test
    fun stopCancelsCallWhileWaitingForNextChunk() = runBlocking {
        MockWebServer().use { server ->
            val first = "data: {\"choices\":[{\"delta\":{\"content\":\"first\"}}]}\n\n" + ":".padEnd(512, ' ') + "\n\n"
            server.start()
            val url = server.url("/").toString()
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(first + first).throttleBody(first.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
            val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
            val received = CompletableDeferred<Unit>()
            val pieces = mutableListOf<String>()
            val job = launch {
                Api(client).streamChat(url, "test", "model", listOf(ChatTurn("user", "test"))) {
                    pieces.add(it)
                    received.complete(Unit)
                }
            }
            withTimeout(5000) { received.await() }
            withTimeout(2000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
            assertTrue(client.dispatcher.runningCalls().all { it.isCanceled() })
            assertEquals(listOf("first"), pieces)
        }
    }

    @Test
    fun incompleteStreamAndJsonFailInsteadOfReportingSuccess() = runBlocking {
        MockWebServer().use { server ->
            val pieces = mutableListOf<String>()
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n"))
            try {
                Api().streamChat(server.url("/v1").toString(), "test", "model", listOf(ChatTurn("user", "test"))) { pieces.add(it) }
                fail("EOF must fail")
            } catch (e: IOException) { assertTrue(e.message!!.contains("中断")) }
            assertEquals(listOf("partial"), pieces)
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{\"error\":{}}"))
            try {
                Api().streamChat(server.url("/v1").toString(), "test", "model", listOf(ChatTurn("user", "test"))) {}
                fail("JSON must fail")
            } catch (e: IOException) { assertTrue(e.message!!.contains("text/event-stream")) }
        }
    }

    @Test
    fun finishReasonAndMultilineEventsAreSupported() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream; charset=utf-8").setBody(
                ": keepalive\n\ndata: {\"choices\":[{\"delta\":\n" +
                    "data: {\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n"))
            assertEquals("ok", Api().streamChat(server.url("/v1/").toString(), "test", "model", listOf(ChatTurn("user", "test"))) {})
        }
    }

    @Test
    fun imageMimeComesFromValidatedMetadataNotExtension() = runBlocking {
        val file = File.createTempFile("chatme-mime-", ".png")
        try {
            file.writeText("webp test bytes")
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
                Api().streamChat(server.url("/v1").toString(), "test", "model",
                    listOf(ChatTurn("user", "test", listOf(ChatImage(file.path, "image/webp"))))) {}
                assertTrue(server.takeRequest().body.readUtf8().contains("data:image/webp;base64,"))
            }
        } finally { check(file.delete()) }
    }

    @Test
    fun cancelModelsCallWhileServerDoesNotRespond() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start()
            val client = OkHttpClient()
            val job = launch { Api(client).listModels(server.url("/v1").toString(), "test") }
            withTimeout(5000) {
                while (client.dispatcher.runningCallsCount() == 0) kotlinx.coroutines.yield()
            }
            withTimeout(2000) { job.cancelAndJoin() }
            assertTrue(client.dispatcher.runningCalls().all { it.isCanceled() })
        }
    }

    @Test
    fun modelListHonorsFiniteCallTimeout() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val client = OkHttpClient.Builder().callTimeout(200, TimeUnit.MILLISECONDS).build()
            try {
                withTimeout(3000) { Api(client).listModels(server.url("/v1").toString(), "test") }
                fail("unresponsive model endpoint must time out")
            } catch (e: IOException) { assertNotNull(e.message) }
        }
    }

    @Test
    fun reasoningDeltasAreSeparatedFromAnswerAndNotFabricated() {
        val plain = parseDelta("""{"choices":[{"delta":{"content":"普通回答"}}]}""")
        assertEquals("普通回答", plain.text)
        assertEquals("", plain.reasoning)

        val deepseek = parseDelta("""{"choices":[{"delta":{"reasoning_content":"先推导一步","content":""}}]}""")
        assertEquals("", deepseek.text)
        assertEquals("先推导一步", deepseek.reasoning)

        val altField = parseDelta("""{"choices":[{"delta":{"reasoning":"另一字段推理","content":"结论"}}]}""")
        assertEquals("结论", altField.text)
        assertEquals("另一字段推理", altField.reasoning)

        try {
            parseDelta("""{"choices":[{"delta":{"reasoning_content":123}}]}""")
            fail("non-string reasoning must fail")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("推理"))
        }
    }

    @Test
    fun streamChatDeliversReasoningAndContentSeparately() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                    "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"步骤1\"}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"步骤2\"}}]}\n\n" +
                        "data: {\"choices\":[{\"delta\":{\"content\":\"最终答案\"}}]}\n\n" +
                        "data: [DONE]\n\n",
                ),
            )
            val reasoningPieces = mutableListOf<String>()
            val answerPieces = mutableListOf<String>()
            val result = Api().streamChat(
                server.url("/v1").toString(),
                "test-key",
                "model",
                listOf(ChatTurn("user", "推导一下")),
                onReasoningDelta = { reasoningPieces.add(it) },
            ) { answerPieces.add(it) }
            assertEquals("最终答案", result)
            assertEquals(listOf("步骤1", "步骤2"), reasoningPieces)
            assertEquals(listOf("最终答案"), answerPieces)
        }
    }
}
