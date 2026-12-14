package app.chatme.plugins

import androidx.test.platform.app.InstrumentationRegistry
import app.chatme.ExtensionHost
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PluginRecoveryTest {
    @Test fun interruptedStartupWithBlockedWriteRetriesAfterRestart() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val dir = Files.createTempDirectory(cache.toPath(), "plugins").toFile()
        try {
            val host = ExtensionHost()
            val manager = PluginManager(dir, host)
            manager.start()
            manager.install("""{"id":"org.sample.quote","name":"引用","author":"Sam","description":"引用消息","version":"1.0.0","apiVersion":1,"point":"message.actions","scope":"selectedMessage","template":"q:{{text}}"}""")
            assertTrue(File(dir, "loading").createNewFile())
            assertTrue(File(dir, "pending").mkdir())
            val blocked = PluginManager(dir, host)
            blocked.start()
            assertFalse(blocked.state.value.ready)
            assertTrue(blocked.state.value.safeMode)
            assertFalse(host.active.value.registry.entries.any { it.id == "org.sample.quote" })
            val restarted = PluginManager(dir, host)
            restarted.start()
            assertTrue(restarted.state.value.ready && restarted.state.value.safeMode)
            restarted.setSafeMode(false)
            assertTrue(host.active.value.registry.entries.any { it.id == "org.sample.quote" })
        } finally {
            dir.deleteRecursively()
        }
    }
}
