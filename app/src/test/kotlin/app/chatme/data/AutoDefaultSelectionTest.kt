package app.chatme.data

import app.chatme.core.ProviderPresets
import app.chatme.net.Api
import app.chatme.net.PROVIDER_OPENAI
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AutoDefaultSelectionTest {
    private fun provider(id: String, name: String, url: String, kind: String = PROVIDER_OPENAI) =
        ProviderEntity(id, name, url, kind, 1L, 1L)

    private fun model(
        id: String,
        providerId: String,
        remoteId: String,
        efforts: String = "",
        removed: Boolean = false,
        hidden: Boolean = false,
    ) = ModelEntity(id, providerId, remoteId, remoteId, "UNKNOWN", "unknown", null, null, efforts, removed, 1L, false, hidden)

    @Test
    fun allPresetsValidateThroughProviderInputAndPreserveNetworkSecurityBottomLine() {
        for (preset in ProviderPresets.all.filterNot { it.isCustom }) {
            if (preset.allowsLocalNoKey) {
                val parsed = ProviderInput.parse(preset.defaultName, preset.baseUrl, "", preset.kind)
                assertEquals("", parsed.key)
                assertEquals(preset.kind, parsed.kind)
            } else {
                val parsed = ProviderInput.parse(preset.defaultName, preset.baseUrl, "sk-test-1234", preset.kind)
                assertEquals("sk-test-1234", parsed.key)
                assertEquals(preset.kind, parsed.kind)
                assertThrows(IllegalArgumentException::class.java) {
                    ProviderInput.parse(preset.defaultName, preset.baseUrl, "", preset.kind)
                }
            }
        }
        // Public plaintext HTTP remains rejected for custom third-party endpoints.
        assertThrows(IllegalArgumentException::class.java) {
            ProviderInput.parse("Relay", "http://relay.example.com/v1", "sk-test", PROVIDER_OPENAI)
        }
    }

    @Test
    fun autoSelectsRecommendedModelWhenDefaultUnset() {
        val ds = provider("p-ds", "DeepSeek", "https://api.deepseek.com")
        val models = listOf(
            model("m-r", "p-ds", "deepseek-reasoner", efforts = "low,high"),
            model("m-c", "p-ds", "deepseek-chat", efforts = "low,high"),
        )
        val chosen = resolveAutoDefaultSelection(
            provider = ds,
            providerModels = models,
            currentDefaults = ChatDefaults(),
            allProviders = listOf(ds),
            allModels = models,
            modes = emptyList(),
            cases = emptyList(),
        )
        assertNotNull(chosen)
        assertEquals("m-c", chosen!!.first.id)
        assertEquals(ChatDefaults(modelId = "m-c", effort = "low", caseId = ""), chosen.second)
    }

    @Test
    fun doesNotOverwriteExistingValidDirectOrRouteDefault() {
        val openai = provider("p-oa", "OpenAI", "https://api.openai.com/v1")
        val deepseek = provider("p-ds", "DeepSeek", "https://api.deepseek.com")
        val oaModel = model("m-oa", "p-oa", "gpt-4o")
        val dsModel = model("m-ds", "p-ds", "deepseek-chat")
        val allProviders = listOf(openai, deepseek)
        val allModels = listOf(oaModel, dsModel)

        val keptDirect = resolveAutoDefaultSelection(
            provider = deepseek,
            providerModels = listOf(dsModel),
            currentDefaults = ChatDefaults(modelId = "m-oa", effort = "default"),
            allProviders = allProviders,
            allModels = allModels,
            modes = emptyList(),
            cases = emptyList(),
        )
        assertNull(keptDirect)

        val mode = RouteModeEntity("mode-1", "默认路由", 1L, 1L)
        val routeCase = RouteCaseEntity("case-1", "mode-1", 0, "主力", "p-oa", "m-oa", "default")
        val keptRoute = resolveAutoDefaultSelection(
            provider = deepseek,
            providerModels = listOf(dsModel),
            currentDefaults = ChatDefaults(caseId = "case-1"),
            allProviders = allProviders,
            allModels = allModels,
            modes = listOf(mode),
            cases = listOf(routeCase),
        )
        assertNull(keptRoute)
    }

    @Test
    fun replacesStaleOrInvalidDefaultSelection() {
        val openai = provider("p-oa", "OpenAI", "https://api.openai.com/v1")
        val deepseek = provider("p-ds", "DeepSeek", "https://api.deepseek.com")
        val removedOld = model("m-old", "p-oa", "gpt-4o", removed = true)
        val hiddenOld = model("m-hid", "p-oa", "gpt-4.1", hidden = true)
        val badEffortOld = model("m-eff", "p-oa", "gpt-4o-mini", efforts = "low,high")
        val dsModel = model("m-ds", "p-ds", "deepseek-chat")

        for (stale in listOf(
            ChatDefaults(modelId = "m-old", effort = "default"),
            ChatDefaults(modelId = "m-hid", effort = "default"),
            ChatDefaults(modelId = "m-eff", effort = "max"),
            ChatDefaults(modelId = "missing-id", effort = "default"),
            ChatDefaults(caseId = "missing-case"),
        )) {
            val chosen = resolveAutoDefaultSelection(
                provider = deepseek,
                providerModels = listOf(dsModel),
                currentDefaults = stale,
                allProviders = listOf(openai, deepseek),
                allModels = listOf(removedOld, hiddenOld, badEffortOld, dsModel),
                modes = emptyList(),
                cases = emptyList(),
            )
            assertNotNull("expected stale default $stale to be replaced", chosen)
            assertEquals("m-ds", chosen!!.second.modelId)
            assertEquals("default", chosen.second.effort)
            assertEquals("", chosen.second.caseId)
        }
    }

    @Test
    fun skipsHiddenRemovedAndNonChatModelsWhenSelectingDefault() {
        val sf = provider("p-sf", "硅基流动", "https://api.siliconflow.cn/v1")
        val models = listOf(
            model("m-emb", "p-sf", "BAAI/bge-m3"),
            model("m-hid", "p-sf", "deepseek-ai/DeepSeek-V3", hidden = true),
            model("m-rem", "p-sf", "deepseek-ai/DeepSeek-R1", removed = true),
        )
        val none = resolveAutoDefaultSelection(
            provider = sf,
            providerModels = models,
            currentDefaults = ChatDefaults(),
            allProviders = listOf(sf),
            allModels = models,
            modes = emptyList(),
            cases = emptyList(),
        )
        assertNull(none)
    }

    @Test
    fun apiListModelsFailureReportsExplicitErrorWithoutLeakingApiKey() = runBlocking {
        val secretKey = "sk-super-secret-do-not-leak-98765"
        MockWebServer().use { server ->
            val api = Api()
            val baseUrl = "http://127.0.0.1:${server.port}/v1"

            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid API key"}}"""))
            val unauthorized = try {
                api.listModels(baseUrl, { it(secretKey) }, PROVIDER_OPENAI)
                fail("expected 401 failure")
                null
            } catch (e: IOException) {
                e
            }
            assertNotNull(unauthorized)
            assertTrue(unauthorized!!.message!!.contains("401"))
            assertTrue(unauthorized.message!!.contains("Invalid API key"))
            assertFalse(unauthorized.message!!.contains(secretKey))

            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://127.0.0.1:${server.port}/elsewhere"))
            val redirected = try {
                api.listModels(baseUrl, { it(secretKey) }, PROVIDER_OPENAI)
                fail("expected redirect to fail without following")
                null
            } catch (e: IOException) {
                e
            }
            assertNotNull(redirected)
            assertTrue(redirected!!.message!!.contains("302"))
            assertFalse(redirected.message!!.contains(secretKey))
            assertEquals(2, server.requestCount)
        }
    }
}
