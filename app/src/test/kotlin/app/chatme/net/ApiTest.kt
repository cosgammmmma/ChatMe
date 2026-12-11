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
    fun chunksAllowWhitespaceAndReadOnlyDeltaContent() {
        assertEquals("你好\n", deltaText("""{ "choices" : [{ "delta" : { "content" : "你好\n" }}] }"""))
        assertEquals("", deltaText("""{"choices":[{"delta":{"role":"assistant"}}]}"""))
        assertEquals("", deltaText("""{"choices":[],"usage":{"content":"not a reply"}}"""))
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
}
