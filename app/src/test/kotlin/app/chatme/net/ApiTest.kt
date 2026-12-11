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
            server.enqueue(MockResponse().setBody("data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}\n\ndata: [DONE]\n\n"))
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
            server.enqueue(MockResponse().setBody(first + first).throttleBody(first.toByteArray().size.toLong(), 3, TimeUnit.SECONDS))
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
}
