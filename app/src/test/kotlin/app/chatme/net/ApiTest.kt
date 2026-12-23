package app.chatme.net

import app.chatme.capability.ToolCall
import app.chatme.capability.encoded
import app.chatme.core.Json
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
    private val catalogTools = app.chatme.testCapabilities().tools

    @Test fun calculatorPrecisionAndOneShotExecution(): Unit = runBlocking {
        fun divide(a: String) = catalogTools.parse("d", "calculator",
            Json.parse("""{"a":"$a","op":"/","b":"3"}""") as Json.Obj)
        val call = divide("1")
        assertEquals("1 / 3", call.preview)
        assertEquals("0." + "3".repeat(34), call.execute(true).value)
        assertTrue(runCatching { call.execute(true) }.isFailure)
        assertTrue(runCatching { divide("1".repeat(17)) }.isFailure)
        assertTrue(runCatching { divide("0." + "1".repeat(13)) }.isFailure)
    }

    @Test fun directAndFragmentedArgumentsAreBoundedBeforeApproval() {
        val long = "a".repeat(1025)
        val args = """{"a":"$long","op":"+","b":"1"}"""
        val events = mapOf(
            PROVIDER_OPENAI to """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"x","function":{"name":"calculator","arguments":${Json.Str(args).encoded()}}}]},"finish_reason":"tool_calls"}]}""",
            PROVIDER_GEMINI to """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"calculator","args":$args}}]},"finishReason":"STOP"}]}""",
            PROVIDER_ANTHROPIC to """{"index":0,"content_block":{"type":"tool_use","name":"calculator","id":"x","input":$args},"delta":{"stop_reason":"tool_use"}}""",
        )
        for ((kind, event) in events) {
            val stream = ToolStream(kind, 0)
            val error = assertThrows(IllegalArgumentException::class.java) {
                stream.accept(Json.parse(event) as Json.Obj)
                stream.complete(catalogTools)
            }
            assertEquals("工具请求过长", error.message)
        }
    }

    @Test fun calculatorProtocolsCollectFragmentsAndReturnPairedResults() = runBlocking {
        val tools = catalogTools.select(setOf("calculator"))
        val args = """{"a":"0.1","op":"+","b":"0.2"}"""
        val events = mapOf(
            PROVIDER_OPENAI to listOf(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"calculator","arguments":"{\"a\":\"0.1\","}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"op\":\"+\",\"b\":\"0.2\"}"}}]},"finish_reason":"tool_calls"}]}"""),
            PROVIDER_ANTHROPIC to listOf(
                """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","name":"calculator","id":"c1","input":{}}}""",
                """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"${args.replace("\"", "\\\"")}"}}""",
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""", """{"type":"message_stop"}"""),
            PROVIDER_GEMINI to listOf("""{"candidates":[{"content":{"parts":[{"functionCall":{"name":"calculator","id":"c1","args":$args},"thoughtSignature":"sig"}]},"finishReason":"STOP"}]}"""),
        )
        for ((kind, chunks) in events) MockWebServer().use { server ->
            val api = Api()
            val turns = listOf(ChatTurn("system", "rules"), ChatTurn("user", "test"))
            var round: ToolRound? = null
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(chunks.joinToString("") { "data: $it\n\n" }))
            api.streamChat(server.loopback("/v1"), { it("test") }, "model", turns, kind = kind,
                options = ChatOptions(tools = tools, onTool = { call, signature ->
                    assertNull("$kind 重复请求批准", round)
                    round = ToolRound(runBlocking { call.execute(true) }, "quote: \"", signature)
                })) {}
            val result = checkNotNull(round)
            assertEquals("0.3", result.result.value)
            assertThrows(IllegalStateException::class.java) { runBlocking { result.result.call.execute(false) } }
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
            api.streamChat(server.loopback("/v1"), { it("test") }, "model", turns, kind = kind,
                options = ChatOptions(tools = tools, rounds = listOf(result))) {}
            assertEquals(2, server.requestCount)
            val initial = when (kind) {
                PROVIDER_OPENAI -> """{"role":"system","content":"rules"},{"role":"user","content":"test"}"""
                PROVIDER_ANTHROPIC -> """{"role":"user","content":"test"}"""
                else -> """{"role":"user","parts":[{"text":"test"}]}"""
            }
            val paired = when (kind) {
                PROVIDER_OPENAI -> """
                    {"role":"assistant","content":"quote: \"","tool_calls":[{"id":"c1","type":"function",
                     "function":{"name":"calculator","arguments":"{\"a\":\"0.1\",\"op\":\"+\",\"b\":\"0.2\"}"}}]},
                    {"role":"tool","tool_call_id":"c1","content":"0.3"}"""
                PROVIDER_ANTHROPIC -> """
                    {"role":"assistant","content":[{"type":"text","text":"quote: \""},
                     {"type":"tool_use","id":"c1","name":"calculator","input":$args}]},
                    {"role":"user","content":[{"type":"tool_result","tool_use_id":"c1","content":"0.3"}]}"""
                else -> """
                    {"role":"model","parts":[{"text":"quote: \""},
                     {"functionCall":{"id":"c1","name":"calculator","args":$args},"thoughtSignature":"sig"}]},
                    {"role":"user","parts":[{"functionResponse":{"id":"c1","name":"calculator","response":{"result":"0.3"}}}]}"""
            }
            for (expected in listOf("[$initial]", "[$initial,$paired]")) {
                val body = server.takeRequest().body.readUtf8()
                val request = (Json.parse(body, uniqueKeys = true) as Json.Obj).map
                assertEquals(1, (request.getValue("tools") as Json.Arr).items.size)
                if (kind == PROVIDER_ANTHROPIC) assertEquals(Json.Str("rules"), request["system"])
                if (kind == PROVIDER_GEMINI) {
                    assertEquals(Json.parse("""{"parts":[{"text":"rules"}]}"""), request["systemInstruction"])
                }
                val key = if (kind == PROVIDER_GEMINI) "contents" else "messages"
                assertEquals(kind, Json.parse(expected), request[key])
            }
        }
    }

    @Test fun invalidCalculatorArgumentsAreRejectedBeforeApproval() {
        val valid = """{"a":"1","op":"/","b":"2"}"""
        for (args in listOf(valid.replace("2", "0"), valid.replace("1", "1e9"), valid.replace("\"2\"", "2"),
            valid.replace("/", "eval"), valid.replace("{", "{\"a\":\"4\","), valid.replace("{", "{\"x\":0,"))) {
            assertTrue(runCatching {
                catalogTools.parse("c", "calculator", app.chatme.core.Json.parse(args, uniqueKeys = true) as app.chatme.core.Json.Obj)
            }.isFailure)
        }
    }

    @Test
    fun chunksAllowWhitespaceAndReadOnlyDeltaContent() {
        assertEquals("你好\n", deltaText("""{ "choices" : [{ "delta" : { "content" : "你好\n" }}] }"""))
        assertEquals("", deltaText("""{"choices":[{"delta":{"role":"assistant"}}]}"""))
        assertEquals("", deltaText("""{"choices":[],"usage":{"content":"not a reply"}}"""))
    }

    @Test
    fun requestContainsOneUserTurnAndSelectedEffort() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\ndata: [DONE]\n\n"))
            val result = Api().streamChat(server.loopback("/v1"), { it("test-key") }, "model",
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
            val url = server.loopback("/")
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(first + first).throttleBody(first.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
            val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
            val received = CompletableDeferred<Unit>()
            val pieces = mutableListOf<String>()
            val job = launch {
                Api(client).streamChat(url, { it("test") }, "model", listOf(ChatTurn("user", "test"))) {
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
                Api().streamChat(server.loopback("/v1"), { it("test") }, "model", listOf(ChatTurn("user", "test"))) { pieces.add(it) }
                fail("EOF must fail")
            } catch (e: IOException) { assertTrue(e.message!!.contains("中断")) }
            assertEquals(listOf("partial"), pieces)
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{\"error\":{}}"))
            try {
                Api().streamChat(server.loopback("/v1"), { it("test") }, "model", listOf(ChatTurn("user", "test"))) {}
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
            assertEquals("ok", Api().streamChat(server.loopback("/v1/"), { it("test") }, "model", listOf(ChatTurn("user", "test"))) {})
        }
    }

    @Test
    fun imageMimeComesFromValidatedMetadataNotExtension() = runBlocking {
        val file = File.createTempFile("chatme-mime-", ".png")
        try {
            file.writeText("webp test bytes")
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
                Api().streamChat(server.loopback("/v1"), { it("test") }, "model",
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
            val job = launch { Api(client).listModels(server.loopback("/v1"), { it("test") }) }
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
                withTimeout(3000) { Api(client).listModels(server.loopback("/v1"), { it("test") }) }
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
    fun longReasoningDistinguishesTruncationFromDroppedStreamAndSuccess() = runBlocking {
        MockWebServer().use { server ->
            val reasoning = "思".repeat(32139)
            val first = """data: {"choices":[{"delta":{"reasoning_content":"$reasoning"}}]}""" + "\n\n"
            suspend fun stream(end: String): String {
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(first + end))
                return Api().streamChat(server.loopback("/v1"), { it("test") }, "model", listOf(ChatTurn("user", "hi")),
                    onReasoningDelta = { assertEquals(reasoning, it) }) {}
            }
            val done = "\n\ndata: [DONE]\n\n"
            for ((end, expected) in listOf(
                "" to "中断",
                "data: [DONE]\n\n" to "没有正文",
                """data: {"choices":[{"finish_reason":"length"}]}""" + done to "长度上限",
                """data: {"choices":[{"finish_reason":"insufficient_system_resource","delta":{}}]}""" + done to "资源不足",
            )) {
                val error = runCatching { stream(end) }.exceptionOrNull()
                assertTrue("$error", error is ReplyFailure && expected in error.summary)
            }
            assertEquals("ok", stream("""data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}""" + done))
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
                server.loopback("/v1"),
                { it("test-key") },
                "model",
                listOf(ChatTurn("user", "推导一下")),
                onReasoningDelta = { reasoningPieces.add(it) },
            ) { answerPieces.add(it) }
            assertEquals("最终答案", result)
            assertEquals(listOf("步骤1", "步骤2"), reasoningPieces)
            assertEquals(listOf("最终答案"), answerPieces)
        }
    }

    @Test
    fun parseDeltaToleratesUsageOnlyMissingDeltaAndNullError() {
        assertEquals(Delta("", "", false), parseDelta("""{"id":"cmpl-1","usage":{"total_tokens":12}}"""))
        assertEquals(Delta("ok", "", false), parseDelta("""{"error":null,"choices":[{"delta":{"content":"ok"}}]}"""))
        assertEquals(Delta("", "", true), parseDelta("""{"choices":[{"index":0,"finish_reason":"stop"}]}"""))
        try {
            parseDelta("""{"error":{"message":"rate limit exceeded"}}""")
            fail("non-null error must fail")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("rate limit exceeded"))
        }
    }

    @Test fun providerEchoOfAuthHeaderNeverBecomesErrorDetail() = runBlocking {
        MockWebServer().use { server ->
            for (kind in listOf(PROVIDER_OPENAI, PROVIDER_ANTHROPIC, PROVIDER_GEMINI)) {
                server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"invalid synthetic-auth"}}"""))
                val failure = runCatching {
                    Api().streamChat(server.loopback("/v1"), { it("synthetic-auth") }, "model",
                        listOf(ChatTurn("user", "hi")), kind = kind) {}
                }.exceptionOrNull()
                assertTrue(failure is ReplyFailure)
                assertEquals("HTTP 401", failure!!.message)
            }
        }
    }

    @Test
    fun httpErrorsSurfaceServerMessageAndStreamReadTimeoutFails() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"quota exceeded"}}"""))
            try {
                Api().streamChat(server.loopback("/v1"), { it("test") }, "model", listOf(ChatTurn("user", "hi"))) {}
                fail("429 must fail")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("429"))
                assertTrue(e.message!!.contains("quota exceeded"))
            }

            server.enqueue(MockResponse().setResponseCode(502).setBody("<html><body>Bad Gateway</body></html>"))
            try {
                Api().listModels(server.loopback("/v1"), { it("test") })
                fail("502 must fail")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("502"))
                assertFalse(e.message!!.contains("<html>"))
            }

            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val shortTimeoutClient = OkHttpClient.Builder().readTimeout(200, TimeUnit.MILLISECONDS).build()
            try {
                withTimeout(3000) {
                    Api(shortTimeoutClient).streamChat(server.loopback("/v1"), { it("test") }, "model", listOf(ChatTurn("user", "hi"))) {}
                }
                fail("stalled stream must time out")
            } catch (e: IOException) {
                assertNotNull(e.message)
            }
        }
    }

    @Test
    fun streamChatStreamsMultiChunkBase64ImageAndValidatesLimits() = runBlocking {
        val temp = File.createTempFile("stream-img-", ".png")
        try {
            // 70 KiB random-ish bytes spanning multiple 24 KiB streaming chunks (non-multiple of 3 too)
            val raw = ByteArray(70_001) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
            temp.writeBytes(raw)
            val expectedB64 = java.util.Base64.getEncoder().encodeToString(raw)

            MockWebServer().use { server ->
                server.enqueue(
                    MockResponse().setHeader("Content-Type", "text/event-stream")
                        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"seen\"}}]}\n\ndata: [DONE]\n\n"),
                )
                val result = Api().streamChat(
                    server.loopback("/v1"),
                    { it("test-key") },
                    "vision-model",
                    listOf(ChatTurn("user", "看图\n\"引号\"", listOf(ChatImage(temp.path, "image/png")))),
                ) {}
                assertEquals("seen", result)
                val req = server.takeRequest(5, TimeUnit.SECONDS)!!
                val body = req.body.readUtf8()
                assertTrue(body.contains("\"text\":\"看图\\n\\\"引号\\\"\""))
                assertTrue(body.contains("\"url\":\"data:image/png;base64,$expectedB64\""))
            }

            try {
                Api().streamChat(
                    "https://127.0.0.1/v1",
                    { it("test-key") },
                    "vision-model",
                    listOf(ChatTurn("user", "bad", listOf(ChatImage(temp.path, "image/svg+xml")))),
                ) {}
                fail("unsupported mime must fail")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message!!.contains("不支持的图片格式"))
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun openAiSendsAdvancedOptionsAndParsesTrailingUsage() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}\n\n" +
                        "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":18,\"completion_tokens\":9}}\n\n" +
                        "data: [DONE]\n\n",
                ),
            )
            var captured: ChatUsage? = null
            val reply = Api().streamChat(
                baseUrl = server.loopback("/v1"),
                { it("") },
                model = "llama3",
                messages = listOf(ChatTurn("user", "hello")),
                options = ChatOptions(temperature = 0.6f, topP = 0.9f, maxTokens = 512),
                onUsage = { captured = it },
            ) {}
            assertEquals("hi", reply)
            assertEquals(ChatUsage(18, 9), captured)
            val req = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertNull(req.getHeader("Authorization"))
            val body = req.body.readUtf8()
            assertTrue(body.contains("\"temperature\":0.6"))
            assertTrue(body.contains("\"top_p\":0.9"))
            assertTrue(body.contains("\"max_tokens\":512"))
        }
    }

    @Test
    fun anthropicModelsAndStreamingSupportThinkingImageAndUsage() = runBlocking {
        val temp = File.createTempFile("anth-img-", ".png")
        try {
            temp.writeBytes(byteArrayOf(1, 2, 3, 4))
            MockWebServer().use { server ->
                server.enqueue(
                    MockResponse().setHeader("Content-Type", "application/json")
                        .setBody("""{"data":[{"id":"claude-sonnet-4","display_name":"Claude Sonnet 4"}]}"""),
                )
                val models = Api().listModels(server.loopback("/v1"), { it("ant-key") }, PROVIDER_ANTHROPIC)
                assertEquals(1, models.size)
                assertEquals("claude-sonnet-4", models.single().id)
                assertEquals("Claude Sonnet 4", models.single().displayName)
                val listReq = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/v1/models", listReq.path)
                assertEquals("ant-key", listReq.getHeader("x-api-key"))
                assertEquals("2023-06-01", listReq.getHeader("anthropic-version"))

                server.enqueue(
                    MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                        "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":42}}}\n\n" +
                            "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"plan\"}}\n\n" +
                            "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"answer\"}}\n\n" +
                            "event: message_delta\ndata: {\"type\":\"message_delta\",\"usage\":{\"output_tokens\":17}}\n\n" +
                            "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n",
                    ),
                )
                val thinking = StringBuilder()
                var usage: ChatUsage? = null
                val text = Api().streamChat(
                    baseUrl = server.loopback("/v1"),
                    { it("ant-key") },
                    model = "claude-sonnet-4",
                    messages = listOf(
                        ChatTurn("system", "be brief"),
                        ChatTurn("user", "describe", listOf(ChatImage(temp.path, "image/png"))),
                    ),
                    onReasoningDelta = { thinking.append(it) },
                    kind = PROVIDER_ANTHROPIC,
                    options = ChatOptions(temperature = 0.5f, maxTokens = 1024),
                    onUsage = { usage = it },
                ) {}
                assertEquals("answer", text)
                assertEquals("plan", thinking.toString())
                assertEquals(ChatUsage(42, 17), usage)
                val chatReq = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/v1/messages", chatReq.path)
                assertEquals("ant-key", chatReq.getHeader("x-api-key"))
                val body = chatReq.body.readUtf8()
                assertTrue(body.contains("\"system\":\"be brief\""))
                assertTrue(body.contains("\"max_tokens\":1024"))
                assertTrue(body.contains("\"type\":\"image\""))
                assertTrue(body.contains("\"media_type\":\"image/png\""))
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun geminiModelsAndStreamingSupportThoughtImageAndUsage() = runBlocking {
        val temp = File.createTempFile("gem-img-", ".webp")
        try {
            temp.writeBytes(byteArrayOf(9, 8, 7))
            MockWebServer().use { server ->
                server.enqueue(
                    MockResponse().setHeader("Content-Type", "application/json").setBody(
                        """{"models":[{"name":"models/gemini-2.5-pro","displayName":"Gemini 2.5 Pro","inputTokenLimit":1000000,"outputTokenLimit":65536,"supportedGenerationMethods":["generateContent"]},{"name":"models/embedding-001","supportedGenerationMethods":["embedContent"]}]}""",
                    ),
                )
                val models = Api().listModels(server.loopback("/v1beta"), { it("gem-key") }, PROVIDER_GEMINI)
                assertEquals(1, models.size)
                assertEquals("gemini-2.5-pro", models.single().id)
                assertEquals(1_000_000, models.single().contextWindow)
                val listReq = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/v1beta/models", listReq.path)
                assertEquals("gem-key", listReq.getHeader("x-goog-api-key"))

                server.enqueue(
                    MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                        "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"hmm\",\"thought\":true}]}}]}\n\n" +
                            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"done\"}]},\"finishReason\":\"STOP\"}],\"usageMetadata\":{\"promptTokenCount\":33,\"candidatesTokenCount\":11}}\n\n",
                    ),
                )
                val thoughts = StringBuilder()
                var usage: ChatUsage? = null
                val reply = Api().streamChat(
                    baseUrl = server.loopback("/v1beta"),
                    { it("gem-key") },
                    model = "gemini-2.5-pro",
                    messages = listOf(
                        ChatTurn("system", "sys"),
                        ChatTurn("user", "hi", listOf(ChatImage(temp.path, "image/webp"))),
                        ChatTurn("assistant", "prev"),
                        ChatTurn("user", "next"),
                    ),
                    onReasoningDelta = { thoughts.append(it) },
                    kind = PROVIDER_GEMINI,
                    options = ChatOptions(temperature = 0.7f, topP = 0.8f, maxTokens = 2048),
                    onUsage = { usage = it },
                ) {}
                assertEquals("done", reply)
                assertEquals("hmm", thoughts.toString())
                assertEquals(ChatUsage(33, 11), usage)
                val chatReq = server.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse", chatReq.path)
                assertEquals("gem-key", chatReq.getHeader("x-goog-api-key"))
                val body = chatReq.body.readUtf8()
                assertTrue(body.contains("\"systemInstruction\":{\"parts\":[{\"text\":\"sys\"}]}"))
                assertTrue(body.contains("\"role\":\"model\""))
                assertTrue(body.contains("\"inlineData\":{\"mimeType\":\"image/webp\""))
                assertTrue(body.contains("\"maxOutputTokens\":2048"))
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun endpointRejectsPublicCleartextHttpAndBlocksRedirects() = runBlocking {
        assertThrows(IllegalArgumentException::class.java) {
            endpoint("http://api.openai.com/v1", "models")
        }
        assertTrue(endpoint("http://127.0.0.1:11434/v1", "models").startsWith("http://127.0.0.1:11434/v1/models"))

        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setResponseCode(302).addHeader("Location", "http://evil.example.com/steal"),
            )
            try {
                Api().listModels(server.loopback("/v1"), { it("secret-key") }, PROVIDER_ANTHROPIC)
                fail("redirect must not be followed")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("302"))
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun multiToolBatchContinuationPreservesRoleAlternationAcrossThreeProtocols() = runBlocking {
        val tools = catalogTools.select(setOf("calculator", "local.units"))
        val calcArgs = """{"a":"2","op":"+","b":"3"}"""
        val unitArgs = """{"value":"100","from":"厘米","to":"米"}"""
        val events = mapOf(
            PROVIDER_OPENAI to listOf(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"calculator","arguments":${Json.Str(calcArgs).encoded()}}},{"index":1,"id":"c2","type":"function","function":{"name":"convert_units","arguments":${Json.Str(unitArgs).encoded()}}}]},"finish_reason":"tool_calls"}]}""",
            ),
            PROVIDER_ANTHROPIC to listOf(
                """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","name":"calculator","id":"c1","input":$calcArgs}}""",
                """{"type":"content_block_start","index":2,"content_block":{"type":"tool_use","name":"convert_units","id":"c2","input":$unitArgs}}""",
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
                """{"type":"message_stop"}""",
            ),
            PROVIDER_GEMINI to listOf(
                """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"calculator","id":"c1","args":$calcArgs},"thoughtSignature":"sig1"},{"functionCall":{"name":"convert_units","id":"c2","args":$unitArgs},"thoughtSignature":"sig2"}]},"finishReason":"STOP"}]}""",
            ),
        )
        for ((kind, chunks) in events) MockWebServer().use { server ->
            val api = Api()
            val turns = listOf(ChatTurn("system", "rules"), ChatTurn("user", "batch"))
            var batch: List<Pair<ToolCall, String?>>? = null
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(chunks.joinToString("") { "data: $it\n\n" }))
            api.streamChat(server.loopback("/v1"), { it("test") }, "model", turns, kind = kind,
                options = ChatOptions(tools = tools, onTools = { batch = it })) {}
            val calls = checkNotNull(batch)
            assertEquals(listOf("c1", "c2"), calls.map { it.first.id })
            val entries = calls.map { (call, sig) -> ToolCallEntry(call.execute(true), sig) }
            val round = ToolRound(entries, "批处理")
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
            api.streamChat(server.loopback("/v1"), { it("test") }, "model", turns, kind = kind,
                options = ChatOptions(tools = tools, rounds = listOf(round))) {}
            assertEquals(2, server.requestCount)
            server.takeRequest()
            val followUp = (Json.parse(server.takeRequest().body.readUtf8(), uniqueKeys = true) as Json.Obj).map
            val key = if (kind == PROVIDER_GEMINI) "contents" else "messages"
            val messages = (followUp.getValue(key) as Json.Arr).items.map { it as Json.Obj }
            val roles = messages.map { (it.map.getValue("role") as Json.Str).value }
            when (kind) {
                PROVIDER_OPENAI -> assertEquals(listOf("system", "user", "assistant", "tool", "tool"), roles)
                PROVIDER_ANTHROPIC -> {
                    assertEquals(listOf("user", "assistant", "user"), roles)
                    val results = (messages.last().map.getValue("content") as Json.Arr).items
                    assertEquals(2, results.size)
                }
                PROVIDER_GEMINI -> {
                    assertEquals(listOf("user", "model", "user"), roles)
                    val parts = (messages.last().map.getValue("parts") as Json.Arr).items
                    assertEquals(2, parts.size)
                }
            }
        }
    }

    @Test
    fun steeredToolRoundAndTextSteeringRoundPreserveThreeProtocolRoleAlternation() = runBlocking {
        val tools = catalogTools.select(setOf("calculator"))
        val calcCall = tools.parse("c1", "calculator", Json.parse("""{"a":"2","op":"+","b":"3"}""") as Json.Obj)
        val calcResult = calcCall.execute(true)
        val toolSteered = ToolRound(
            entries = listOf(ToolCallEntry(calcResult, "sig-1")),
            text = "正在计算",
            steeredTexts = listOf("顺便算下两张门票", "保持简洁"),
        )
        val textSteered = ToolRound(
            entries = emptyList(),
            text = "第一版回答",
            steeredTexts = listOf("换个角度总结"),
        )
        assertThrows(IllegalArgumentException::class.java) { ToolRound(emptyList(), "empty", emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { ToolRound(emptyList(), "blank", listOf("   ")) }

        for (kind in listOf(PROVIDER_OPENAI, PROVIDER_ANTHROPIC, PROVIDER_GEMINI)) MockWebServer().use { server ->
            val api = Api()
            val turns = listOf(ChatTurn("system", "rules"), ChatTurn("user", "start"))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
            api.streamChat(server.loopback("/v1"), { it("test") }, "model", turns, kind = kind,
                options = ChatOptions(tools = tools, rounds = listOf(toolSteered, textSteered))) {}
            val req = (Json.parse(server.takeRequest().body.readUtf8(), uniqueKeys = true) as Json.Obj).map
            val key = if (kind == PROVIDER_GEMINI) "contents" else "messages"
            val messages = (req.getValue(key) as Json.Arr).items.map { it as Json.Obj }
            val roles = messages.map { (it.map.getValue("role") as Json.Str).value }
            when (kind) {
                PROVIDER_OPENAI -> {
                    assertEquals(listOf("system", "user", "assistant", "tool", "user", "assistant", "user"), roles)
                    assertEquals(Json.Str("顺便算下两张门票\n\n保持简洁"), messages[4].map["content"])
                    assertFalse("tool_calls" in messages[5].map)
                    assertEquals(Json.Str("换个角度总结"), messages[6].map["content"])
                }
                PROVIDER_ANTHROPIC -> {
                    assertEquals(listOf("user", "assistant", "user", "assistant", "user"), roles)
                    val user1Blocks = (messages[2].map.getValue("content") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(2, user1Blocks.size)
                    assertEquals(Json.Str("tool_result"), user1Blocks[0].map["type"])
                    assertEquals(Json.Str("text"), user1Blocks[1].map["type"])
                    assertEquals(Json.Str("顺便算下两张门票\n\n保持简洁"), user1Blocks[1].map["text"])
                    val user2Blocks = (messages[4].map.getValue("content") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(Json.Str("换个角度总结"), user2Blocks.single().map["text"])
                }
                PROVIDER_GEMINI -> {
                    assertEquals(listOf("user", "model", "user", "model", "user"), roles)
                    val user1Parts = (messages[2].map.getValue("parts") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(2, user1Parts.size)
                    assertTrue("functionResponse" in user1Parts[0].map)
                    assertEquals(Json.Str("顺便算下两张门票\n\n保持简洁"), user1Parts[1].map["text"])
                    val user2Parts = (messages[4].map.getValue("parts") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(Json.Str("换个角度总结"), user2Parts.single().map["text"])
                }
            }
        }
    }

    @Test
    fun multimodalSteerRoundEncodesImagesAcrossAllThreeProtocolsAndTokenBudget() = runBlocking {
        val img = File.createTempFile("steer-img-", ".png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            deleteOnExit()
        }
        val tools = catalogTools.select(setOf("calculator"))
        val calcCall = tools.parse("c1", "calculator", Json.parse("""{"a":"2","op":"+","b":"3"}""") as Json.Obj)
        val calcResult = calcCall.execute(true)
        val chatImg = ChatImage(img.absolutePath, "image/png")
        val toolWithImage = ToolRound(
            entries = listOf(ToolCallEntry(calcResult, "sig-1")),
            text = "已计算",
            steeredTexts = listOf("结合这张截图看看"),
            steeredImages = listOf(chatImg),
        )
        val imageOnlySteer = ToolRound(
            entries = emptyList(),
            text = "第一段总结",
            steeredTexts = emptyList(),
            steeredImages = listOf(chatImg),
        )
        val textOnlyTokens = toolTokens(PROVIDER_OPENAI, tools, listOf(ToolRound(entries = listOf(ToolCallEntry(calcResult, "sig-1")), text = "已计算", steeredTexts = listOf("结合这张截图看看"))))
        val multiTokens = toolTokens(PROVIDER_OPENAI, tools, listOf(toolWithImage))
        assertTrue(multiTokens >= textOnlyTokens + 1024L)

        for (kind in listOf(PROVIDER_OPENAI, PROVIDER_ANTHROPIC, PROVIDER_GEMINI)) MockWebServer().use { server ->
            val api = Api()
            val turns = listOf(ChatTurn("system", "rules"), ChatTurn("user", "start"))
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"))
            api.streamChat(
                server.loopback("/v1"), { it("test") }, "model", turns, kind = kind,
                options = ChatOptions(tools = tools, rounds = listOf(toolWithImage, imageOnlySteer)),
            ) {}
            val req = (Json.parse(server.takeRequest().body.readUtf8(), uniqueKeys = true) as Json.Obj).map
            val key = if (kind == PROVIDER_GEMINI) "contents" else "messages"
            val messages = (req.getValue(key) as Json.Arr).items.map { it as Json.Obj }
            val roles = messages.map { (it.map.getValue("role") as Json.Str).value }
            when (kind) {
                PROVIDER_OPENAI -> {
                    assertEquals(listOf("system", "user", "assistant", "tool", "user", "assistant", "user"), roles)
                    val u1Parts = (messages[4].map.getValue("content") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(Json.Str("text"), u1Parts[0].map["type"])
                    assertEquals(Json.Str("结合这张截图看看"), u1Parts[0].map["text"])
                    assertEquals(Json.Str("image_url"), u1Parts[1].map["type"])
                    val url1 = ((u1Parts[1].map["image_url"] as Json.Obj).map["url"] as Json.Str).value
                    assertTrue(url1.startsWith("data:image/png;base64,"))
                    val u2Parts = (messages[6].map.getValue("content") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(Json.Str("image_url"), u2Parts[1].map["type"])
                }
                PROVIDER_ANTHROPIC -> {
                    assertEquals(listOf("user", "assistant", "user", "assistant", "user"), roles)
                    val u1Blocks = (messages[2].map.getValue("content") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(listOf("tool_result", "image", "text"), u1Blocks.map { (it.map["type"] as Json.Str).value })
                    val u2Blocks = (messages[4].map.getValue("content") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(listOf("image"), u2Blocks.map { (it.map["type"] as Json.Str).value })
                }
                PROVIDER_GEMINI -> {
                    assertEquals(listOf("user", "model", "user", "model", "user"), roles)
                    val u1Parts = (messages[2].map.getValue("parts") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(3, u1Parts.size)
                    assertTrue("functionResponse" in u1Parts[0].map)
                    assertEquals(Json.Str("结合这张截图看看"), u1Parts[1].map["text"])
                    assertTrue("inlineData" in u1Parts[2].map)
                    val u2Parts = (messages[4].map.getValue("parts") as Json.Arr).items.map { it as Json.Obj }
                    assertEquals(1, u2Parts.size)
                    assertTrue("inlineData" in u2Parts[0].map)
                }
            }
        }
    }
}

// A reverse lookup of the loopback address may return the PC name on Windows.
// Use the numeric loopback so the same public HTTP restriction is exercised everywhere.
private fun MockWebServer.loopback(path: String) = "http://127.0.0.1:$port$path"
