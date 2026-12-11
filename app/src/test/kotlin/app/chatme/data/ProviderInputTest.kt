package app.chatme.data

import org.junit.Assert.*
import org.junit.Test

class ProviderInputTest {
    @Test
    fun validatesBeforeSavingAnyConfiguration() {
        val input = ProviderInput.parse(" test ", " https://example.com/v1/ ", " key ")
        assertEquals("https://example.com/v1", input.url)
        assertEquals("key", input.key)
        for (url in listOf("http://example.com/v1", "not a url", "https://u:p@example.com", "https://example.com?a=b", "https://example.com/#fragment")) {
            try { ProviderInput.parse("test", url, "key"); fail("accepted $url")
            } catch (e: IllegalArgumentException) { assertNotNull(e.message)
            } catch (e: IllegalStateException) { assertNotNull(e.message) }
        }
        for (key in listOf("", "bad\nkey", "bad key", "中文")) {
            assertThrows(IllegalArgumentException::class.java) { ProviderInput.parse("test", "https://example.com", key) }
        }
    }
}
