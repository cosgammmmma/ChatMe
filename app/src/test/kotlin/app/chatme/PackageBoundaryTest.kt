package app.chatme

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PackageBoundaryTest {
    private val declaration = Regex("""(?m)^\s*package\s+([\w.]+)""")
    private val reference = Regex("""\b(?:app\.chatme|android|androidx|okhttp3)(?:\.(?:\w+|\*))+""")
    private val features = setOf("feature", "features", "builtin", "builtins", "plugin", "plugins", "skills")

    private fun forbidden(source: String, target: String): Boolean {
        val from = source.removePrefix("app.chatme.").split('.')
        val to = target.removePrefix("app.chatme.").split('.')
        val area = to.first()
        if (area == "builtInCapabilities" && from.first() != "ui") return true
        return when (from.first()) {
            "core" -> area != "core"
            "data", "net", "secure" -> area == "ui" || area in features || target.startsWith("androidx.compose.") ||
                (from.first() == "net" && area in setOf("data", "secure", "ChatMeApp")) ||
                (from.first() == "secure" && area in setOf("net", "data"))
            "domain" -> area == "ui" || area in features || area in setOf("secure", "ChatMeApp", "MainActivity", "*") ||
                target.startsWith("android.") || target.startsWith("androidx.")
            "documents" -> area == "ui" || area in features || area in setOf("secure", "net", "ChatMeApp", "MainActivity", "*") ||
                target.startsWith("androidx.compose.")
            "runtime" -> area in features || area in setOf("ui", "data", "secure", "net", "ChatMeApp", "MainActivity", "*") ||
                target.startsWith("android.app.") || target.startsWith("androidx.compose.")
            in features -> area in setOf("data", "secure", "ChatMeApp", "*") ||
                target.startsWith("app.chatme.ui.ChatViewModel") || target == "app.chatme.ui.*" ||
                (area in features && (area != from.first() || (from.size > 1 && from.take(2) != to.take(2))))
            else -> false
        }
    }

    private val networkEdges = mapOf(
        "Admission" to setOf("ToolCall"), "Refresh" to setOf("Api"),
        "ModelTransport" to setOf("Api", "ChatOptions", "ChatTurn", "ChatUsage"),
        "ExportBackup" to setOf("modelsUrl", "normalizeProviderKind"),
        "ProviderSettings" to setOf("PROVIDER_OPENAI", "isLocalHttpUrl", "modelsUrl", "normalizeProviderKind"),
        "WebSearchSettings" to setOf("PublicWebSearchClient", "WebSearchRunner"),
    )

    // shortcut: lexical guard, not symbol resolution; use compiler analysis if aliases or comments cause noise.
    private fun violations(text: String, coreModule: Boolean = false, file: String = ""): List<String> {
        val source = checkNotNull(declaration.find(text)) { "Missing package declaration" }.groupValues[1]
        if (coreModule) check(source == "app.chatme.core" || source.startsWith("app.chatme.core.")) { source }
        val controller = file == "ChatPipeline" || Regex("""\bclass\s+ChatPipeline\b""").containsMatchIn(text)
        val tools = file in setOf("Tools", "BuiltInTools", "ToolProtocol") || Regex("""\bLocalTool\s*\(""").containsMatchIn(text)
        val runtime = controller || file in setOf(
            "ChatLogic", "ChatPlanning", "ContextBuilder", "RouteModelResolver",
            "ChatRequests", "HostModelService", "Admission", "ReplyStore",
        ) || Regex("""\bclass\s+(ChatPlan|ReplyRun|HostModelService)\b""").containsMatchIn(text)
        val bad = reference.findAll(text).map { it.value }.filter { target ->
            target != source && (forbidden(source, target) ||
                ((source == "app.chatme.data" || source.startsWith("app.chatme.data.")) && target.startsWith("app.chatme.net.") &&
                    target.removePrefix("app.chatme.net.").substringBefore('.') !in networkEdges[file].orEmpty()) ||
                (controller && (target.startsWith("android") || target.startsWith("app.chatme.plugins."))) ||
                (tools && target.startsWith("app.chatme.data.")) ||
                ((tools || runtime) && target.startsWith("app.chatme.secure.")))
        }.toMutableList()
        fun reject(pattern: String) {
            Regex(pattern).find(text)?.let { bad.add(it.value) }
        }
        if (runtime || file in setOf("Api", "ToolProtocol", "Tools")) reject("""\b(calculator|builtInTools|builtInCapabilities|Calculator|unitConverter|convert_units|dateTimeTool|date_time|checklistTool|organize_checklist|webFetchTool|fetch_webpage|search_web)\b""")
        if (runtime || tools) reject("""\b(Keys|apiKey|keyFor|providerCredentials|credential|ProviderInput|ChatMeApp|ProviderAdapter|keyReader)\b|\b(val|var)\s+(key|secret|token)\b|\bkeys\s*(::|\.)\s*get\b""")
        if (tools || controller) reject("""\b(ChatViewModel|ChatState|AppDb|\w+Dao|Api|RoomReplyStore)\b""")
        if (file !in setOf("ReplyStore", "ChatPipeline", "ExportBackup")) reject("""\.(insertMessage|upsertMessage|checkpoint|finish|consumeDraft)\s*\(""")
        return bad
    }

    @Test fun productionReferencesStayWithinBoundaries() {
        val root = File(requireNotNull(System.getProperty("chatme.root")))
        val actual = listOf("app", "core").flatMap { module ->
            val files = root.resolve("$module/src/main").walkTopDown()
                .filter { it.extension in setOf("kt", "java") }.toList()
            check(files.isNotEmpty()) { "No production sources for $module" }
            files.flatMap { file ->
                violations(file.readText(), module == "core", file.nameWithoutExtension).map { "${file.relativeTo(root).invariantSeparatorsPath} -> $it" }
            }
        }
        assertEquals(emptyList<String>(), actual)
    }

    @Test fun rejectsSamePackageAndNewCrossLayerEdges() {
        fun blocked(file: String, area: String, code: String) {
            assertTrue("$file: $code", violations("package app.chatme.$area\n$code", file = file).isNotEmpty())
        }
        blocked("ToolProtocol", "net", "val tool = calculator")
        blocked("Api", "net", "val tool = unitConverter")
        blocked("Tools", "net", "val tool = dateTimeTool")
        blocked("ChatPipeline", "ui", "val tool = checklistTool")
        blocked("Other", "net", "import app.chatme.data.Binding as B")
        blocked("Other", "net", "import app.chatme.builtInCapabilities as assemble")
        blocked("ChatRequests", "ui", "val tools = app.chatme.builtInCapabilities().tools")
        blocked("Other", "data", "import app.chatme.net.Api")
        blocked("BuiltInTools", "net", "val host: ChatViewModel")
        blocked("NewTool", "net", "val tool = LocalTool(def) { dao: ChatDao -> dao }")
        blocked("ChatPipeline", "ui", "val state: ChatState")
        blocked("ChatPipeline", "ui", "import app.chatme.net.builtInTools as tools")
        blocked("ChatLogic", "ui", "class ChatPlan(val key: String)")
        blocked("ChatPlanning", "domain", "val ui: app.chatme.ui.ChatState")
        blocked("ContextBuilder", "domain", "import android.content.Context")
        blocked("DocumentParser", "documents", "import app.chatme.ui.PendingFile")
        blocked("Moved", "other", "class ReplyRun(val keyReader: (String) -> String?)")
        blocked("Moved", "other", "class ChatPipeline(val db: AppDb)")
        blocked("Tools", "net", "val read = keys::get")
        blocked("HostModelService", "ui", "val keyFor: (String) -> String?")
        blocked("Root", "ui", "db.chat().finish(row)")
    }

    @Test fun bindingHasOnlyProviderAndGenerations() {
        val fields = app.chatme.data.Binding::class.java.declaredFields.filterNot { it.name == "\$stable" }
        assertEquals(mapOf("provider" to app.chatme.data.ProviderEntity::class.java, "epoch" to Long::class.java,
            "generation" to Long::class.java, "ticket" to Long::class.java), fields.associate { it.name to it.type })
    }

    @Test fun catchesImportsAndQualifiedReferencesWithoutBlockingContracts() {
        val cases = listOf(
            "data" to "app.chatme.ui.Screen",
            "domain" to "app.chatme.ui.ChatScreen",
            "domain" to "app.chatme.secure.Keys",
            "documents" to "app.chatme.ui.ChatScreen",
            "documents" to "app.chatme.net.Api",
            "runtime" to "app.chatme.features.translate.Engine",
            "runtime.chat" to "app.chatme.ui.Screen",
            "features.translate" to "app.chatme.features.quote.Action",
            "plugins.example" to "app.chatme.data.ChatDao",
            "plugins" to "app.chatme.secure.Keys",
            "skills" to "app.chatme.data.ChatDao",
            "builtin.example" to "app.chatme.ui.ChatViewModel",
            "core" to "androidx.room.Room",
        )
        for ((area, target) in cases) {
            val header = "package app.chatme.$area\nimport app.chatme.core.Contract\n"
            assertEquals(listOf(target), violations(header + "import $target as Alias"))
            assertEquals(listOf(target), violations(header + "val value: $target"))
        }
    }
}
