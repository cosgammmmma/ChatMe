package app.chatme.data

import app.chatme.net.PROVIDER_ANTHROPIC
import app.chatme.net.PROVIDER_GEMINI
import app.chatme.net.PROVIDER_OPENAI
import org.junit.Assert.*
import org.junit.Test

class ProviderInputTest {
    @Test
    fun validatesBeforeSavingAnyConfiguration() {
        val input = ProviderInput.parse(" test ", " https://example.com/v1/ ", " key ")
        assertEquals("https://example.com/v1", input.url)
        assertEquals("key", input.key)
        assertEquals(PROVIDER_OPENAI, input.kind)
        for (url in listOf(
            "http://example.com/v1",
            "http://8.8.8.8/v1",
            "http://172.15.0.1/v1",
            "http://172.32.0.1/v1",
            "http://192.169.0.1/v1",
            "not a url",
            "https://u:p@example.com",
            "https://example.com?a=b",
            "https://example.com/#fragment",
        )) {
            try {
                ProviderInput.parse("test", url, "key")
                fail("accepted $url")
            } catch (e: IllegalArgumentException) {
                assertNotNull(e.message)
            } catch (e: IllegalStateException) {
                assertNotNull(e.message)
            }
        }
        for (key in listOf("", "bad\nkey", "bad key", "中文")) {
            assertThrows(IllegalArgumentException::class.java) { ProviderInput.parse("test", "https://example.com", key) }
        }
    }

    @Test
    fun allowsLocalHttpWithOptionalKeyAndValidatesProtocols() {
        val localUrls = listOf(
            "http://localhost:11434/v1",
            "http://127.0.0.1:11434/v1",
            "http://10.0.2.2:11434/v1",
            "http://192.168.1.25:1234/v1",
            "http://172.16.0.5:8080/v1",
            "http://172.31.255.1:8080/v1",
            "http://[::1]:11434/v1",
            "http://[fd12:3456::1]:11434/v1",
        )
        localUrls.forEach { url ->
            val parsed = ProviderInput.parse("Ollama", url, "")
            assertEquals(url, parsed.url)
            assertEquals("", parsed.key)
            assertEquals(PROVIDER_OPENAI, parsed.kind)
        }
        val anthropic = ProviderInput.parse("Claude", "https://api.anthropic.com/v1", "sk-ant-123", PROVIDER_ANTHROPIC)
        assertEquals(PROVIDER_ANTHROPIC, anthropic.kind)
        val gemini = ProviderInput.parse("Gemini", "https://generativelanguage.googleapis.com/v1beta", "AIza123", PROVIDER_GEMINI)
        assertEquals(PROVIDER_GEMINI, gemini.kind)
        assertThrows(IllegalArgumentException::class.java) {
            ProviderInput.parse("Bad", "https://example.com/v1", "key", "unknown-proto")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProviderInput.parse("LocalBadKey", "http://127.0.0.1:11434/v1", "bad key")
        }
    }
}
