package app.chatme.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProviderPresetsTest {
    private fun listed(vararg ids: String): List<ListedModel> =
        ids.map { ListedModel(id = it, displayName = it, vision = Cap.UNKNOWN, contextWindow = null, maxOutput = null) }

    @Test
    fun corePresetsCoverAllRequiredVendorsAndPinAtTop() {
        val expectedCoreIds = listOf(
            "deepseek",
            "openai",
            "anthropic",
            "gemini",
            "siliconflow",
            "openrouter",
            "ollama",
            "lmstudio",
        )
        assertEquals(expectedCoreIds, ProviderPresets.core.map { it.id })
        assertEquals(expectedCoreIds, ProviderPresets.all.take(8).map { it.id })
        assertEquals(ProviderPresets.all.size, ProviderPresets.all.map { it.id }.distinct().size)

        val custom = ProviderPresets.byId("custom-openai")
        assertNotNull(custom)
        assertTrue(custom.isCustom)
        assertEquals(PROVIDER_KIND_OPENAI, custom.kind)
        assertEquals("", custom.baseUrl)

        for (legacyId in listOf("kimi", "zhipu", "dashscope", "doubao", "minimax", "stepfun", "hunyuan", "gemini-openai", "xai", "mistral")) {
            assertNotNull(ProviderPresets.byId(legacyId), "missing preserved preset $legacyId")
        }
    }

    @Test
    fun presetProtocolsUrlsAndMatchingRulesAreConsistent() {
        val validKinds = setOf(PROVIDER_KIND_OPENAI, PROVIDER_KIND_ANTHROPIC, PROVIDER_KIND_GEMINI)
        for (preset in ProviderPresets.all) {
            assertTrue(preset.kind in validKinds, "invalid kind ${preset.kind} for ${preset.id}")
            if (preset.isCustom) continue
            assertTrue(preset.defaultName.isNotBlank(), "blank defaultName for ${preset.id}")
            if (preset.allowsLocalNoKey) {
                assertTrue(preset.baseUrl.startsWith("http://127.0.0.1:"), "expected local loopback for ${preset.id}")
            } else {
                assertTrue(preset.baseUrl.startsWith("https://"), "expected HTTPS for ${preset.id}")
            }
            assertEquals(preset.id, ProviderPresets.match(preset.baseUrl, preset.kind)?.id)
        }

        assertEquals(setOf("ollama", "lmstudio"), ProviderPresets.all.filter { it.allowsLocalNoKey }.map { it.id }.toSet())
        assertEquals("anthropic", ProviderPresets.match("https://api.anthropic.com/v1/", PROVIDER_KIND_ANTHROPIC)?.id)
        assertEquals("gemini", ProviderPresets.match("https://generativelanguage.googleapis.com/v1beta", PROVIDER_KIND_GEMINI)?.id)
        assertEquals("gemini-openai", ProviderPresets.match("https://generativelanguage.googleapis.com/v1beta/openai", PROVIDER_KIND_OPENAI)?.id)
        assertEquals("deepseek", ProviderPresets.match("https://api.deepseek.com/v1", PROVIDER_KIND_OPENAI)?.id)
        assertEquals("ollama", ProviderPresets.match("http://localhost:11434/v1", PROVIDER_KIND_OPENAI)?.id)
        assertEquals("lmstudio", ProviderPresets.match("http://192.168.1.5:1234/v1", PROVIDER_KIND_OPENAI)?.id)
        assertNull(ProviderPresets.match("https://relay.example.com:1234/v1", PROVIDER_KIND_OPENAI))
        assertNull(ProviderPresets.match("https://custom.example.com/v1", PROVIDER_KIND_OPENAI))
        assertNull(ProviderPresets.match("not a url", PROVIDER_KIND_OPENAI))
    }

    @Test
    fun selectRecommendedModelPicksPreferredChatModelPerPreset() {
        assertEquals(
            "deepseek-chat",
            ProviderPresets.selectRecommendedModel(
                listed("deepseek-reasoner", "deepseek-chat"),
                "https://api.deepseek.com",
            )?.id,
        )
        // Stable gpt-4o should beat gpt-4.1-mini when full gpt-4.1 is absent.
        assertEquals(
            "gpt-4o",
            ProviderPresets.selectRecommendedModel(
                listed("text-embedding-3-large", "whisper-1", "gpt-4.1-mini", "gpt-4o-audio-preview", "gpt-4o"),
                "https://api.openai.com/v1",
            )?.id,
        )
        assertEquals(
            "claude-sonnet-4-20250514",
            ProviderPresets.selectRecommendedModel(
                listed("claude-3-5-haiku-20241022", "claude-sonnet-4-20250514", "claude-3-5-sonnet-20241022"),
                "https://api.anthropic.com/v1",
                PROVIDER_KIND_ANTHROPIC,
            )?.id,
        )
        // Stable gemini-2.0-flash beats preview/lite variants if stable 2.5 is absent.
        assertEquals(
            "gemini-2.0-flash",
            ProviderPresets.selectRecommendedModel(
                listed("gemini-2.5-flash-lite", "gemini-2.5-flash-preview-05-20", "gemini-2.0-flash"),
                "https://generativelanguage.googleapis.com/v1beta",
                PROVIDER_KIND_GEMINI,
            )?.id,
        )
        assertEquals(
            "Pro/deepseek-ai/DeepSeek-V3",
            ProviderPresets.selectRecommendedModel(
                listed("BAAI/bge-m3", "BAAI/bge-reranker-v2-m3", "FunAudioLLM/CosyVoice2-0.5B", "Pro/deepseek-ai/DeepSeek-V3"),
                "https://api.siliconflow.cn/v1",
            )?.id,
        )
        assertEquals(
            "openai/gpt-4o",
            ProviderPresets.selectRecommendedModel(
                listed("meta-llama/llama-guard-3-8b", "openai/gpt-4o", "openrouter/auto"),
                "https://openrouter.ai/api/v1",
            )?.id,
        )
        assertEquals(
            "qwen2.5:7b",
            ProviderPresets.selectRecommendedModel(
                listed("nomic-embed-text:latest", "qwen2.5-coder:7b", "qwen2.5:7b"),
                "http://127.0.0.1:11434/v1",
            )?.id,
        )
        assertEquals(
            "gpt-4o",
            ProviderPresets.selectRecommendedModel(
                listed("text-embedding-3-small", "custom-model-a", "gpt-4o"),
                "https://relay.example.com/v1",
            )?.id,
        )
    }

    @Test
    fun filtersNonChatModelsAndFallsBackCleanly() {
        val nonChatIds = listOf(
            "text-embedding-3-small",
            "BAAI/bge-m3",
            "BAAI/bge-reranker-v2-m3",
            "nomic-embed-text:latest",
            "whisper-1",
            "tts-1-hd",
            "gpt-4o-mini-tts",
            "gpt-4o-transcribe",
            "gpt-4o-realtime-preview",
            "gpt-4o-audio-preview",
            "dall-e-3",
            "gpt-image-1",
            "black-forest-labs/FLUX.1-schnell",
            "imagen-3.0-generate-002",
            "stabilityai/stable-diffusion-xl-base-1.0",
            "omni-moderation-latest",
            "meta-llama/llama-guard-3-8b",
            "deepseek-ocr",
            "davinci-002",
        )
        for (id in nonChatIds) {
            assertFalse(ProviderPresets.isChatCandidate(id), "expected non-chat: $id")
        }
        assertNull(ProviderPresets.selectRecommendedModel(listed(*nonChatIds.toTypedArray()), "https://api.openai.com/v1"))
        assertNull(ProviderPresets.selectRecommendedModel(emptyList(), "https://api.openai.com/v1"))

        val fallback = ProviderPresets.selectRecommendedModel(
            listed("text-embedding-3-small", "my-private-chat-7b", "another-chat"),
            "https://relay.example.com/v1",
        )
        assertEquals("my-private-chat-7b", fallback?.id)
    }
}
