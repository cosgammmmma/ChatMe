package app.chatme.data

import app.chatme.core.Json
import app.chatme.core.CalendarEventArtifactPayload
import app.chatme.core.DraftArtifactPayload
import app.chatme.runtime.requestHistory
import app.chatme.runtime.trimHistoryForContext
import org.junit.Assert.*
import org.junit.Test

class ExportBackupTest {
    @Test fun searchSettingsKeepFullEndpointAndRejectInvalidPartialFields() {
        fun roundTrip(key: String, value: String): String {
            val backup = KeylessBackup(1, emptyList(), emptyList(), emptyList(), emptyList(),
                listOf(AppSettingEntity(key, value)), emptyList(), emptyList())
            return parseKeylessBackup(serializeKeylessBackup(backup)).settings.single().value
        }
        val url = "https://search.example.org/" + "segment/".repeat(12)
        assertEquals(url, roundTrip(KEY_WEB_SEARCH_ENDPOINT, url))
        assertThrows(IllegalArgumentException::class.java) { roundTrip(KEY_WEB_SEARCH_ENDPOINT, "http://example.org") }
        assertThrows(IllegalArgumentException::class.java) { roundTrip(KEY_WEB_SEARCH_BACKEND, "unknown") }
        assertThrows(IllegalArgumentException::class.java) { roundTrip(KEY_WEB_NATIVE_SEARCH, "yes") }
        assertEquals("true", roundTrip(KEY_WEB_AUTO_ALLOW_READ_NETWORK, "true"))
        assertThrows(IllegalArgumentException::class.java) { roundTrip(KEY_WEB_AUTO_ALLOW_READ_NETWORK, "1") }
    }

    @Test fun backupRoundTripsOptionalArtifactsAndRejectsCorruptPayload() {
        val chat = ConversationEntity("c1", "清单会话", null, null, 1, 2)
        val artifact = ArtifactEntity(
            conversationId = "c1",
            artifactId = "checklist-main",
            type = ARTIFACT_TYPE_CHECKLIST,
            title = "明日准备",
            version = 2,
            payloadJson = """{"title":"明日准备","items":[{"id":"1","text":"带水杯","done":true}]}""",
            sourceReplyId = "a1",
            updatedAt = 200L,
        )
        val draft = DraftArtifactPayload("回信", "第一行\n第二行")
        val event = CalendarEventArtifactPayload("面试", 1800000000000L, 1800003600000L, location = "线上")
        val artifacts = listOf(artifact,
            artifact.copy(artifactId = "d", type = ARTIFACT_TYPE_DRAFT, title = draft.title, payloadJson = draft.toJson()),
            artifact.copy(artifactId = "e", type = ARTIFACT_TYPE_CALENDAR_EVENT, title = event.title, payloadJson = event.toJson()))
        val raw = serializeKeylessBackup(
            KeylessBackup(
                exportedAt = 100L,
                providers = emptyList(),
                models = emptyList(),
                conversations = listOf(chat),
                messages = emptyList(),
                settings = emptyList(),
                routeModes = emptyList(),
                routeCases = emptyList(),
                artifacts = artifacts,
            ),
        )
        val restored = parseKeylessBackup(raw)
        assertEquals(artifacts, restored.artifacts)

        // Legacy v2 backup without "artifacts" key remains valid.
        val legacyRaw = serializeKeylessBackup(
            KeylessBackup(100L, emptyList(), emptyList(), listOf(chat), emptyList(), emptyList(), emptyList(), emptyList()),
        )
        assertFalse(legacyRaw.contains("\"artifacts\""))
        assertTrue(parseKeylessBackup(legacyRaw).artifacts.isEmpty())

        // Corrupt payloadJson is rejected.
        val corrupt = artifact.copy(payloadJson = "not-json")
        assertThrows(IllegalArgumentException::class.java) { validateArtifactEntity(corrupt) }
    }

    private val trace = """[{"version":1,"source":"chatme","tool":"calculator","id":"calc1","summary":"计算器 · 6 * 7","result":"42"}]"""
    @Test
    fun parsesAndValidatesChatParameters() {
        val empty = ChatParameters.parse("", "", "", "")
        assertEquals(ChatParameters(), empty)

        val valid = ChatParameters.parse("0.7", "0.95", "4096", "12")
        assertEquals(0.7f, valid.temperature)
        assertEquals(0.95f, valid.topP)
        assertEquals(4096, valid.maxTokens)
        assertEquals(12, valid.contextMessages)

        assertThrows(IllegalArgumentException::class.java) { ChatParameters.parse("2.5", "", "", "") }
        assertThrows(IllegalArgumentException::class.java) { ChatParameters.parse("-0.1", "", "", "") }
        assertThrows(IllegalArgumentException::class.java) { ChatParameters.parse("", "0", "", "") }
        assertThrows(IllegalArgumentException::class.java) { ChatParameters.parse("", "1.1", "", "") }
        assertThrows(IllegalArgumentException::class.java) { ChatParameters.parse("", "", "0", "") }
        assertThrows(IllegalArgumentException::class.java) { ChatParameters.parse("", "", "", "201") }
    }

    @Test
    fun trimsContextWindowWhileKeepingUserFirstTurn() {
        val model = ModelEntity("m1", "p1", "gpt-4o", "GPT-4o", "NO", "manual", null, null, "", false, 1)
        val path = listOf(
            MessageEntity("u1", "c1", null, "user", "q1", 1, true),
            MessageEntity("a1", "c1", "u1", "assistant", "r1", 2, true),
            MessageEntity("u2", "c1", "a1", "user", "q2", 3, true),
            MessageEntity("a2", "c1", "u2", "assistant", "r2", 4, true),
        )
        // Taking last 3 messages yields [a1, u2, a2] -> leading assistant a1 is dropped -> [u2, a2]
        val trimmed = trimHistoryForContext(path, 3)
        assertEquals(listOf("u2", "a2"), trimmed.map { it.id })

        // Single-turn limit (maxContextMessages = 1) keeps only system + current user
        val singleTurn = requestHistory(model, path, "q3", emptyList(), maxContextMessages = 1)
        assertEquals(listOf("system", "user"), singleTurn.map { it.role })
        assertEquals("q3", singleTurn.last().text)

        // Limit = 3 keeps prior [u2, a2] + new user q3
        val recentTurn = requestHistory(model, path, "q3", emptyList(), maxContextMessages = 3)
        assertEquals(listOf("system", "user", "assistant", "user"), recentTurn.map { it.role })
        assertEquals(listOf("q2", "r2", "q3"), recentTurn.drop(1).map { it.text })
    }

    @Test
    fun exportsConversationMarkdownAndJsonWithoutLeakingLocalPaths() {
        val messages = listOf(
            MessageEntity("u1", "c1", null, "user", "分析附件", 10, true),
            MessageEntity("a1", "c1", "u1", "assistant", "结论如下", 20, true, "complete", "思考步骤", 120, 45, toolTrace = trace),
        )
        val attachments = listOf(
            AttachmentEntity("att1", "u1", "c1", "report.pdf", "application/pdf", "/data/user/0/app.chatme/files/picked/secret.pdf", 10),
        )
        val branch = BranchExport(messages, attachments)

        val md = exportConversationMarkdown("季度复盘", "保持简明", branch)
        assertTrue(md.contains("# 季度复盘"))
        assertTrue(md.contains("6 * 7 = 42"))
        assertTrue(md.contains("> 系统提示词：保持简明"))
        assertTrue(md.contains("<summary>思考过程</summary>"))
        assertTrue(md.contains("report.pdf (application/pdf)"))
        assertTrue(md.contains("输入 120 / 输出 45 tokens"))
        assertFalse(md.contains("/data/user/0"))

        val json = exportConversationJson("c1", "季度复盘", "保持简明", branch, exportedAt = 999L)
        assertFalse(json.contains("/data/user/0"))
        val parsed = Json.parse(json) as Json.Obj
        assertEquals("chatme_conversation_v2", (parsed.map["format"] as Json.Str).value)
        val arr = parsed.map["messages"] as Json.Arr
        assertEquals(2, arr.items.size)
        val second = arr.items[1] as Json.Obj
        assertEquals(Json.parse(trace), second.map["toolTrace"])
        assertEquals(120.0, (second.map["promptTokens"] as Json.Num).value, 0.0)
        assertEquals(45.0, (second.map["completionTokens"] as Json.Num).value, 0.0)
    }

    @Test fun fullBackupRestoresBothRepliesAndTheirCalculationsWithoutLocalData() {
        val state = ExportFork.state
        val chat = ConversationEntity(
            "chat", state.conversationTitle, null, null, 1, 3, draftText = state.draft,
            currentLeafId = state.currentLeafId, systemPrompt = state.systemPrompt,
        )
        val raw = serializeKeylessBackup(KeylessBackup(
            exportedAt = 123, providers = emptyList(), models = emptyList(), conversations = listOf(chat),
            messages = state.messages, settings = emptyList(), routeModes = emptyList(), routeCases = emptyList(),
        ))
        ExportFork.assertPrivateDataAbsent(raw)
        assertEquals(Json.Bool(false), (Json.parse(raw) as Json.Obj).map["includesKeys"])
        assertFalse(raw.contains("attachments"))
        state.attachments.forEach { assertFalse(raw.contains(it.name)) }

        val restored = parseKeylessBackup(raw)
        assertEquals(chat.copy(draftText = ""), restored.conversations.single())
        assertEquals(3, restored.messages.size)
        for (expected in state.messages) {
            val message = restored.messages.single { it.id == expected.id }
            assertEquals(expected.conversationId, message.conversationId)
            assertEquals(expected.parentId, message.parentId)
            assertEquals(expected.role, message.role)
            assertEquals(expected.active, message.active)
            assertEquals(expected.text, message.text)
            assertEquals(Json.parse(expected.toolTrace), Json.parse(message.toolTrace))
        }
    }

    @Test
    fun keylessBackupRoundTripsAndRejectsUnsafeInputs() {
        val backup = KeylessBackup(
            exportedAt = 123456L,
            providers = listOf(
                ProviderEntity("p1", "Ollama", "http://127.0.0.1:11434/v1", "openai", 1, 2, 1),
                ProviderEntity("p2", "Claude", "https://api.anthropic.com/v1", "anthropic", 3, 4, 2),
            ),
            models = listOf(
                ModelEntity("m1", "p1", "llama3", "Llama 3", "NO", "manual", 8192, 2048, "default", false, 2, true, false),
            ),
            conversations = listOf(
                ConversationEntity("c1", "测试", "p1", "m1", 10, 20, "default", "", "a1", "prompt", "rm1", "rc1"),
                ConversationEntity("c2", "", "p1", "m1", 11, 21, "default", "", null, "", null, null),
            ),
            messages = listOf(
                MessageEntity("u1", "c1", null, "user", "hi", 10, true, "complete"),
                MessageEntity("a1", "c1", "u1", "assistant", "hello", 20, true, "streaming", "think", 10, 5, "Llama 3", trace),
            ),
            settings = listOf(AppSettingEntity(KEY_TEMPERATURE, "0.5")),
            routeModes = listOf(RouteModeEntity("rm1", "默认模式", 1, 2)),
            routeCases = listOf(RouteCaseEntity("rc1", "rm1", 0, "日常", "p1", "m1", "default")),
            prompts = listOf(
                PromptEntity(SYSTEM_PROMPT_ID, "系统提示词", DEFAULT_SYSTEM_TEXT, enabled = true),
                PromptEntity(2L, "简洁", "回答简短", enabled = false),
            ),
        )
        val json = serializeKeylessBackup(backup)
        assertTrue(json.contains("\"includesKeys\":false"))
        val restored = parseKeylessBackup(json)
        assertEquals(trace, restored.messages.last().toolTrace)
        assertEquals(trace.replace("calculator", "unknown"), parseKeylessBackup(json.replace("calculator", "unknown")).messages.last().toolTrace)
        assertThrows(IllegalArgumentException::class.java) { parseKeylessBackup(json.replace("\"version\":1", "\"version\":99")) }
        assertEquals(backup.providers, restored.providers)
        assertEquals(backup.models, restored.models)
        assertEquals(backup.conversations, restored.conversations)
        // streaming messages must be normalized to interrupted on import
        assertEquals("interrupted", restored.messages[1].status)
        assertEquals(10, restored.messages[1].promptTokens)
        assertEquals(5, restored.messages[1].completionTokens)
        assertEquals("Llama 3", restored.messages[1].actualModelId)
        assertEquals(backup.settings, restored.settings)
        assertEquals(backup.routeModes, restored.routeModes)
        assertEquals(backup.routeCases, restored.routeCases)
        assertEquals(backup.prompts, restored.prompts)

        // Reject public cleartext HTTP in backup
        val unsafeJson = json.replace("https://api.anthropic.com/v1", "http://api.anthropic.com/v1")
        assertThrows(IllegalArgumentException::class.java) { parseKeylessBackup(unsafeJson) }

        // Reject unsupported version
        val badVersion = json.replace("\"version\":2", "\"version\":99")
        assertThrows(IllegalArgumentException::class.java) { parseKeylessBackup(badVersion) }

        // Unknown setting keys are ignored on restore
        val withUnknownSetting = json.replace(
            "\"settings\":[{\"key\":\"chat_temperature\",\"value\":\"0.5\"}]",
            "\"settings\":[{\"key\":\"chat_temperature\",\"value\":\"0.5\"},{\"key\":\"injected_key\",\"value\":\"bad\"}]",
        )
        val filtered = parseKeylessBackup(withUnknownSetting)
        assertEquals(listOf(AppSettingEntity(KEY_TEMPERATURE, "0.5")), filtered.settings)

        // Reject invalid numeric chat parameters on restore
        val badTemp = json.replace("\"value\":\"0.5\"", "\"value\":\"not-a-number\"")
        assertThrows(IllegalArgumentException::class.java) { parseKeylessBackup(badTemp) }
    }

    @Test
    fun keylessBackupRoundTripsUserSkillsAndNormalizesRunningStepsWithoutKeys() {
        val customSkillSource = "---\nname: weekly-brief\ndescription: Summarize weekly updates\n---\nKeep it concise."
        val runningTrace = listOf(
            ToolRecord("chatme", "document:pdf", "doc:0:pdf", "文档处理 · report.pdf", "已提取 2 页", STEP_STATUS_COMPLETED, STEP_KIND_DOCUMENT),
            ToolRecord("chatme", "calculator", "c1", "计算器 · 2+2", "", STEP_STATUS_RUNNING, STEP_KIND_TOOL),
        ).traceJson()
        val backup = KeylessBackup(
            exportedAt = 98765L,
            providers = listOf(ProviderEntity("p1", "DeepSeek", "https://api.deepseek.com/v1", "openai", 1, 2, 1)),
            models = listOf(ModelEntity("m1", "p1", "deepseek-chat", "DeepSeek Chat", "NO", "remote", 64000, 4096, "", false, 2)),
            conversations = listOf(ConversationEntity("c1", "周报", "p1", "m1", 1, 2, "default", "", "a1")),
            messages = listOf(
                MessageEntity("u1", "c1", null, "user", "整理周报", 1, true, "complete"),
                MessageEntity("a1", "c1", "u1", "assistant", "已整理部分内容", 2, true, "streaming", toolTrace = runningTrace),
            ),
            settings = listOf(AppSettingEntity(KEY_WEB_SEARCH_BACKEND, "tavily")),
            routeModes = emptyList(),
            routeCases = emptyList(),
            prompts = emptyList(),
            userSkills = listOf(BackupSkill("weekly-brief", enabled = true, source = customSkillSource)),
        )
        val raw = serializeKeylessBackup(backup)
        assertTrue(raw.contains("\"includesKeys\":false"))
        assertTrue(raw.contains("\"userSkills\""))
        assertFalse(raw.contains("apiKey"))
        assertFalse(raw.contains("secret"))

        val restored = parseKeylessBackup(raw)
        assertEquals(backup.userSkills, restored.userSkills)
        assertEquals("interrupted", restored.messages[1].status)
        val steps = restored.messages[1].history()
        assertEquals(STEP_STATUS_COMPLETED, steps[0].status)
        assertEquals(STEP_STATUS_STOPPED, steps[1].status)
        assertTrue(steps[1].error.isNotBlank())

        // Reject malformed SKILL.md or mismatched name in backup
        val badSkillJson = raw.replace("weekly-brief", "wrong-name")
        assertThrows(IllegalArgumentException::class.java) {
            parseKeylessBackup(raw.replace("\"name\":\"weekly-brief\"", "\"name\":\"mismatch\""))
        }
        assertEquals("wrong-name", parseKeylessBackup(badSkillJson).userSkills.single().name)
    }

    @Test
    fun steerTraceKindAndExpandedRecordLimitRoundTripThroughKeylessBackup() {
        val records = (1..24).map { idx ->
            if (idx % 6 == 0) {
                ToolRecord("user", "steer", "steer-$idx", "插话 · 补充要求 $idx", "已并入下一轮", STEP_STATUS_COMPLETED, STEP_KIND_STEER)
            } else {
                ToolRecord("chatme", "calculator", "c-$idx", "计算 $idx", "$idx", STEP_STATUS_COMPLETED, STEP_KIND_TOOL)
            }
        }
        assertEquals(4, records.summarizeSteps().steerCount)
        assertEquals(20, records.summarizeSteps().toolCount)
        val trace = records.traceJson()
        assertThrows(IllegalArgumentException::class.java) {
            (records + ToolRecord("user", "steer", "steer-25", "超限", "", STEP_STATUS_COMPLETED, STEP_KIND_STEER)).traceJson()
        }

        val backup = KeylessBackup(
            exportedAt = 12345L,
            providers = listOf(ProviderEntity("p1", "Demo", "https://api.example.com/v1", "openai", 1, 2, 1)),
            models = listOf(ModelEntity("m1", "p1", "demo", "Demo", "NO", "manual", 8192, 2048, "", false, 2)),
            conversations = listOf(ConversationEntity("c1", "插话会话", "p1", "m1", 1, 2, "default", "", "a1")),
            messages = listOf(
                MessageEntity("u1", "c1", null, "user", "主任务", 1, true, "complete"),
                MessageEntity("a1", "c1", "u1", "assistant", "已完成", 2, true, "complete", toolTrace = trace),
            ),
            settings = emptyList(),
            routeModes = emptyList(),
            routeCases = emptyList(),
            prompts = emptyList(),
        )
        val restored = parseKeylessBackup(serializeKeylessBackup(backup))
        val restoredSteps = restored.messages[1].history()
        assertEquals(24, restoredSteps.size)
        assertEquals(4, restoredSteps.summarizeSteps().steerCount)
        assertTrue(restoredSteps.any { it.kind == STEP_KIND_STEER && it.id == "steer-6" })
    }
}
