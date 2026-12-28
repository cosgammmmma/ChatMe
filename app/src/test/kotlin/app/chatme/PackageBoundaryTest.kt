package app.chatme

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PackageBoundaryTest {
    @Test fun replyServiceOnlyObservesRunProgress() {
        val service = File(requireNotNull(System.getProperty("chatme.root")))
            .resolve("app/src/main/kotlin/app/chatme/ReplyRunService.kt").readText()
        assertEquals(emptyList<String>(), replyServiceViolations(service))
    }

    private val commentsAndLiterals = Regex(
        """//[^\r\n]*|/\*[\s\S]*?\*/|"{3}[\s\S]*?"{3}|"(?:\\.|[^"\\])*+"|'(?:\\.|[^'\\])'""",
    )
    private val forbiddenServiceOperations = Regex(listOf(
        """\bapp\s*\.\s*chatme\s*\.\s*secure\b|\b(Keys|keys|apiKey|keyFor)\b""",
        """\b(AppDb|openHelper|\w*Dao|ReplyStore|SessionWrites|withLock|withTransaction)\b""",
        """\bdb\s*\??\.(?!\s*admission\b)|\.\s*(artifacts|chat)\s*\(""",
        """\b(insertMessage|upsertMessage|checkpoint|finish|consumeDraft)\b""",
        """\b(ChatPipeline|SessionController|claim|release|enqueueSteer|steers)\b""",
        """\badmission\s*\??\.\s*(write|writes)\b|\bjob\s*(?:\?|!!)?\s*\.\s*cancel\s*\(""",
        """\.\s*value\s*=(?!=)|\.\s*(complete|emit|tryEmit|update|compareAndSet)\s*[(\{]""",
    ).joinToString("|"))

    private fun replyServiceViolations(source: String): List<String> =
        forbiddenServiceOperations.findAll(source.replace(commentsAndLiterals, " ")).map { it.value }.toList()

    @Test fun replyServiceGuardDistinguishesObservationFromMutation() {
        val reads = """
            /** AppDb db.chat() */ val job = db.admission.active.value // withLock
            val visible = db.admission.approval.value == null
            val writes = job?.loopStatus?.value
            manager.notify(1, notification("escaped \" enqueueSteer()"))
            observer?.cancel()
        """ + "\nval doc = \"\"\"approval.decision.complete(true)\"\"\""
        assertEquals(emptyList<String>(), replyServiceViolations(reads))
        for (snippet in listOf(
            "enqueueSteer(text)", "approval.decision.complete(true)", "db.admission.write(epoch) {}",
            "writes.withLock {}", "db.chat()", "db.artifacts()", "run.job?.cancel()", "keys::get",
            "run.loopStatus.value = status", "state.emit(x)", "state.tryEmit(x)", "state.update { x }",
            "state.compareAndSet(a, b)", "db.admission.approval.value = null", "keyFor(id)",
        )) assertTrue(snippet, replyServiceViolations(snippet).isNotEmpty())
    }

    private val declaration = Regex("""(?m)^\s*package\s+([\w.]+)""")
    private val reference = Regex("""\b(?:app\.chatme|android|androidx|okhttp3)(?:\.(?:\w+|\*))+""")
    private val features = setOf("feature", "features", "builtin", "builtins", "plugin", "plugins", "skills")

    private val pluginContracts = setOf(
        "app.chatme.capability.CapabilityPlugin", "app.chatme.capability.ToolDefinition",
        "app.chatme.capability.LocalTool", "app.chatme.capability.PreparedTool", "app.chatme.capability.string",
        "app.chatme.capability.encoded",
        // 产物工具绑定是声明期契约：宿主负责 probe 校验与重复检测，插件只能声明、不能触库。
        "app.chatme.capability.ArtifactToolBinding",
    )

    private fun forbidden(source: String, target: String, assembly: Boolean): Boolean {
        val from = source.removePrefix("app.chatme.").split('.')
        val to = target.removePrefix("app.chatme.").split('.')
        val area = to.first()
        if (from.first() == "features") {
            val plugin = from[1]
            return when {
                area == "features" -> to.getOrNull(1) != plugin
                area == "core" -> false
                plugin == "web" && target == "app.chatme.net.WebSearchRunner" -> false
                plugin == "skills" && target == "app.chatme.capability.BuiltInSkillSpec" -> false
                else -> target !in pluginContracts
            }
        }
        if (area == "features") return !assembly
        if (area in setOf("builtInCapabilities", "builtInPlugins")) return true
        return when (from.first()) {
            "core" -> area != "core"
            "capability" -> area == "ui" || area in features || area in setOf("data", "secure", "net", "ChatMeApp", "MainActivity", "*") ||
                target.startsWith("android.") || target.startsWith("androidx.")
            "data", "net", "secure" -> area == "ui" || area in features || target.startsWith("androidx.compose.") ||
                (from.first() == "net" && area in setOf("data", "secure", "ChatMeApp")) ||
                (from.first() == "secure" && area in setOf("net", "data"))
            "domain" -> area == "ui" || area in features || area in setOf("secure", "ChatMeApp", "MainActivity", "*") ||
                target.startsWith("android.") || target.startsWith("androidx.")
            "documents" -> area == "ui" || area in features || area in setOf("secure", "net", "ChatMeApp", "MainActivity", "*") ||
                target.startsWith("androidx.compose.")
            "markdown" -> area == "ui" || area in features || area in setOf("data", "secure", "net", "runtime", "domain", "documents", "ChatMeApp", "MainActivity", "*") ||
                target.startsWith("android.") || target.startsWith("androidx.")
            "runtime" -> (area in features && area != "skills") || area in setOf("ui", "secure", "ChatMeApp", "MainActivity", "*") ||
                target.startsWith("android.app.") || target.startsWith("androidx.compose.")
            "ui" -> when (area) {
                "ui" -> false
                "ChatMeApp", "MainActivity" -> true
                else -> false
            }
            in features -> area in setOf("data", "secure", "ChatMeApp", "*") ||
                target.startsWith("app.chatme.ui.ChatViewModel") || target == "app.chatme.ui.*" ||
                (area in features && (area != from.first() || (from.size > 1 && from.take(2) != to.take(2))))
            else -> false
        }
    }

    private val networkEdges = mapOf(
        "Refresh" to setOf("Api"),
        "ModelTransport" to setOf("Api", "ChatOptions", "ChatTurn", "ChatUsage"),
        "ExportBackup" to setOf("modelsUrl", "normalizeProviderKind"),
        "ProviderSettings" to setOf("PROVIDER_OPENAI", "isLocalHttpUrl", "modelsUrl", "normalizeProviderKind"),
        "WebSearchSettings" to setOf("PublicWebSearchClient", "WebSearchRunner"),
    )

    private val messageWriteOwners = setOf(
        "app.chatme.data.ReplyStore",
        "app.chatme.data.ExportBackup",
        "app.chatme.runtime.ChatPipeline",
    )
    private val artifactWriteOwners = setOf(
        "app.chatme.data.Artifacts",
        "app.chatme.data.ExportBackup",
        "app.chatme.runtime.SessionController",
    )

    private fun inPackage(source: String, prefix: String): Boolean =
        source == "app.chatme.$prefix" || source.startsWith("app.chatme.$prefix.")

    // shortcut: lexical guard, not symbol resolution; use compiler analysis if comments or indirect references cause noise.
    private fun violations(text: String, coreModule: Boolean = false, file: String = "", path: String = ""): List<String> {
        val source = checkNotNull(declaration.find(text)) { "Missing package declaration" }.groupValues[1]
        if (path.isNotEmpty() && path.substringBeforeLast('/').substringAfter('/', "").replace('/', '.') != source) {
            return listOf("package $source")
        }
        if (source == "app.chatme.features") return listOf("missing plugin name")
        val plugin = inPackage(source, "features")
        val assembly = !coreModule && path == "kotlin/app/chatme/BuiltInCapabilities.kt"
        if (coreModule) check(inPackage(source, "core")) { source }
        val controller = file == "ChatPipeline" || Regex("""\bclass\s+ChatPipeline\b""").containsMatchIn(text)
        val tools = inPackage(source, "capability") || file in setOf("Tools", "BuiltInTools", "ToolProtocol") || Regex("""\bLocalTool\s*\(""").containsMatchIn(text)
        val runtime = controller || inPackage(source, "runtime") || inPackage(source, "domain") || file in setOf(
            "ChatLogic", "ChatRequests", "HostModelService", "Admission", "ReplyStore",
        ) || Regex("""\bclass\s+(ChatPlan|ReplyRun|HostModelService)\b""").containsMatchIn(text)
        val bad = reference.findAll(text).map { it.value }.filter { target ->
            target != source && (forbidden(source, target, assembly) ||
                (inPackage(source, "data") && target.startsWith("app.chatme.net.") &&
                    target.removePrefix("app.chatme.net.").substringBefore('.') !in networkEdges[file].orEmpty()) ||
                (controller && (target.startsWith("android") || target.startsWith("app.chatme.plugins."))) ||
                (tools && target.startsWith("app.chatme.data.")) ||
                ((tools || runtime) && target.startsWith("app.chatme.secure.")))
        }.toMutableList()
        fun reject(pattern: String) {
            Regex(pattern).find(text)?.let { bad.add(it.value) }
        }
        if (runtime || file in setOf("Api", "ToolProtocol", "Tools")) reject("""\b(calculator|builtInTools|builtInCapabilities|Calculator|unitConverter|convert_units|dateTimeTool|date_time|checklistTool|organize_checklist|upsert_checklist|draftTool|calendarEventTool|prepare_draft|prepare_calendar_event|upsert_draft|upsert_calendar_event|webFetchTool|fetch_webpage|search_web|activate_skill)\b""")
        if (runtime || tools || plugin) reject("""\b(Keys|apiKey|keyFor|providerCredentials|credential|ProviderInput|ChatMeApp|ProviderAdapter|keyReader)\b|\b(val|var)\s+(key|secret|token)\b|\bkeys\s*(::|\.)\s*get\b""")
        if (tools || controller || plugin) reject("""\b(ChatViewModel|ChatState|AppDb|\w+Dao|Api|RoomReplyStore)\b""")
        if (plugin) {
            reject("""\b(Context|Intent|startActivity|Application|Activity|ViewModel|CapabilityHost|ToolRegistry|ModelTransport|MainActivity|SessionController|HostModelService|ChatPipeline|PluginContext)\b""")
            reject("""(?i)\b(\w*dao|\w*api[_-]?key)\b""")
            reject("""\b(java\.(io|nio\.file|net|lang\.reflect)|javax\.net|kotlin\.(io|reflect)|kotlinx\.io|okio|io\.ktor|retrofit2)\.""")
            reject("""\b(File|Files|Path|FileInputStream|FileOutputStream|Socket|OkHttpClient|HttpClient|ClassLoader|forName|getDeclared\w+|javaClass|readText|writeText|readBytes|writeBytes)\b|::class\.java\b""")
            // URL also occurs in plain tool descriptions. Keep interpolated expressions visible.
            val code = text.replace(Regex("\"\"\"[^$]*?\"\"\"|\"[^\"$\\n]*\""), "")
            if (Regex("""\bURL\b""").containsMatchIn(code)) bad.add("URL")
        }
        if ("$source.$file" !in messageWriteOwners) {
            reject("""\.(insertMessage|upsertMessage|checkpoint|finish|consumeDraft)\s*\(""")
        }
        if ("$source.$file" !in artifactWriteOwners) {
            reject("""\.artifacts\s*\(\s*\)\s*\.\s*(upsert|deleteForConversation|deleteAll)\s*\(""")
        }
        return bad
    }

    @Test fun productionReferencesStayWithinBoundaries() {
        val root = File(requireNotNull(System.getProperty("chatme.root")))
        val actual = listOf("app", "core").flatMap { module ->
            val main = root.resolve("$module/src/main")
            val files = main.walkTopDown()
                .filter { it.extension in setOf("kt", "java") }.toList()
            check(files.isNotEmpty()) { "No production sources for $module" }
            files.flatMap { file ->
                val path = file.relativeTo(main).invariantSeparatorsPath
                violations(file.readText(), module == "core", file.nameWithoutExtension, path)
                    .map { "${file.relativeTo(root).invariantSeparatorsPath} -> $it" }
            }
        }
        val tests = root.resolve("app/src/test")
        val samples = tests.resolve("kotlin/app/chatme/features").walkTopDown()
            .filter { it.extension in setOf("kt", "java") && !it.nameWithoutExtension.endsWith("Test") }
            .flatMap { file ->
                val path = file.relativeTo(tests).invariantSeparatorsPath
                violations(file.readText(), file = file.nameWithoutExtension, path = path).map { "$path -> $it" }
            }
        assertEquals(emptyList<String>(), actual + samples)
    }

    @Test fun uiSubpackagesShareUiBoundaries() {
        fun scan(source: String, target: String) = violations("package app.chatme.$source\nimport app.chatme.$target")
        for (source in listOf("ui", "ui.chat", "ui.settings")) {
            for (target in listOf("ChatMeApp", "MainActivity")) {
                assertEquals(source, listOf("app.chatme.$target"), scan(source, target))
            }
        }
        assertTrue(scan("ui", "ui.chat.X").isEmpty())
        assertTrue(scan("ui.chat", "ui.settings.X").isEmpty())
        assertEquals(listOf("app.chatme.ui.chat.X"), scan("runtime", "ui.chat.X"))
        assertEquals(listOf("app.chatme.ui.settings.X"), scan("data", "ui.settings.X"))
    }

    @Test fun pluginsUseOnlyTheirOwnTreeAndNarrowContracts() {
        val path = "kotlin/app/chatme/features/localtools/nested/Renamed.kt"
        val header = "package app.chatme.features.localtools.nested\n"
        fun scan(code: String) = violations(header + code, path = path)
        val allowed = listOf(
            "app.chatme.core.Json", "app.chatme.core.LocalUnitConverter", "app.chatme.core.RiskLevel",
            "app.chatme.capability.CapabilityPlugin", "app.chatme.capability.LocalTool", "app.chatme.capability.ToolDefinition",
            "app.chatme.capability.PreparedTool", "app.chatme.capability.encoded", "app.chatme.features.localtools.other.Helper",
            "app.chatme.capability.ArtifactToolBinding",
        )
        for (target in allowed) assertEquals(target, emptyList<String>(), scan("import $target as Alias"))
        assertTrue(scan("val plan = app.chatme.core.LocalUnitConverter.prepare(raw, from, to)").isEmpty())
        assertTrue(scan("import app.chatme.capability.string\nfun value(args: app.chatme.core.Json.Obj) = args.string(\"value\")").isEmpty())
        assertTrue(scan("import app.chatme.core.*").isEmpty())
        assertTrue(violations("package app.chatme.features.web\nimport app.chatme.net.WebSearchRunner").isEmpty())
        assertTrue(violations("package app.chatme.features.skills\nimport app.chatme.core.SkillActivator").isEmpty())
        assertTrue(violations("package app.chatme.features.localtools\nimport app.chatme.core.ArtifactStore").isEmpty())
        assertTrue(violations("package app.chatme.features.web\nimport app.chatme.core.ExecutionContext").isEmpty())
        assertTrue(scan("import app.chatme.features.localtools.other.*").isEmpty())

        for (target in listOf(
            "app.chatme.features.localtools2.Helper", "app.chatme.features.web.Fetch", "app.chatme.data.ChatDao",
            "app.chatme.data.ArtifactDao", "app.chatme.data.ArtifactEntity", "app.chatme.data.Artifacts", "app.chatme.data.ArtifactStore",
            "android.content.Intent", "app.chatme.ui.chat.DraftArtifactCard", "app.chatme.ui.chat.CalendarEventArtifactCard",
            "app.chatme.data.Admission", "app.chatme.data.PendingSteerQueue", "app.chatme.data.SteerInput", "app.chatme.data.LoopStatus",
            "app.chatme.secure.Keys", "app.chatme.ui.Screen", "app.chatme.ui.ResultCard", "app.chatme.ui.ChecklistArtifactCard",
            "app.chatme.ui.DynamicSkillSlot", "app.chatme.skills.SkillManager", "app.chatme.ChatMeApp",
            "app.chatme.capability.CapabilityHost", "app.chatme.net.WebSearchRunner", "app.chatme.net.PublicHttp",
            "app.chatme.net.PublicWebSearchClient", "app.chatme.net.ToolStream", "android.content.Context",
            "java.io.RandomAccessFile", "java.nio.file.Paths", "kotlin.io.path.readText", "okio.FileSystem",
            "java.net.URI", "javax.net.SocketFactory", "okhttp3.Request", "io.ktor.client.HttpClient",
            "java.lang.reflect.Method", "kotlin.reflect.full.memberProperties",
        )) {
            assertTrue(target, scan("import $target as Alias").isNotEmpty())
            assertTrue(target, scan("val value: $target").isNotEmpty())
        }
        for (code in listOf(
            "import app.chatme.features.web.*", "import app.chatme.net.*", "import app.chatme.capability.*",
            "import java.io.*", "import okhttp3.*", "import kotlin.reflect.*", "Class.forName(name)", "URL(address)",
            "val db: AppDb", "val store: OtherDao", "val read = keys::get", "val apiKey: String", "val API_KEY: String",
            "val vm: ChatViewModel", "val ctx: Context", "val host: CapabilityHost", "File(path).readText()",
            "val outbound: Intent", "startActivity(outbound)",
        )) assertTrue(code, scan(code).isNotEmpty())
    }

    @Test fun onlyRootAssemblyCanReferencePluginsAndPathsMustMatchPackages() {
        val target = "app.chatme.features.localtools.unitConverter"
        val root = "kotlin/app/chatme/"
        val assembly = "package app.chatme\nimport $target as units"
        assertTrue(violations(assembly, path = root + "BuiltInCapabilities.kt").isEmpty())
        assertEquals(listOf(target), violations(assembly, path = "java/app/chatme/BuiltInCapabilities.java"))
        assertEquals(listOf(target), violations(assembly, path = root + "Renamed.kt"))
        for (area in listOf("ui", "capability", "net", "other")) {
            val path = root + "$area/BuiltInCapabilities.kt"
            assertEquals(listOf(target), violations("package app.chatme.$area\nval x = $target", path = path))
        }
        val moved = root + "features/web/Moved.kt"
        assertTrue(violations("package app.chatme.features.web", path = moved).isEmpty())
        assertTrue(violations("package app.chatme.features.localtools", path = moved).isNotEmpty())
        assertTrue(violations("package app.chatme.ui", path = moved).isNotEmpty())
        assertTrue(violations("package app.chatme.features.web", path = root + "ui/Moved.kt").isNotEmpty())
        assertTrue(violations("package app.chatme.features", path = root + "features/Moved.kt").isNotEmpty())
    }

    @Test fun rejectsSamePackageAndNewCrossLayerEdges() {
        fun blocked(file: String, area: String, code: String) {
            assertTrue("$file: $code", violations("package app.chatme.$area\n$code", file = file).isNotEmpty())
        }
        blocked("ToolProtocol", "net", "val tool = calculator")
        blocked("Api", "net", "val tool = unitConverter")
        blocked("Tools", "net", "val tool = dateTimeTool")
        blocked("ChatPipeline", "ui", "val tool = checklistTool")
        blocked("ChatPipeline", "ui", "val tool = upsert_checklist")
        blocked("ChatPipeline", "ui", "val tool = upsert_draft")
        blocked("ChatPipeline", "ui", "val tool = upsert_calendar_event")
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
        blocked("Root", "ui", "db.artifacts().upsert(row)")
        blocked("ReplyStore", "features.web", "store.finish(row)")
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
            "markdown" to "app.chatme.ui.ChatScreen",
            "markdown" to "android.content.Context",
            "runtime" to "app.chatme.features.translate.Engine",
            "runtime" to "app.chatme.secure.Keys",
            "runtime" to "app.chatme.ChatMeApp",
            "runtime" to "app.chatme.MainActivity",
            "runtime" to "android.app.Activity",
            "runtime" to "androidx.compose.runtime.Composable",
            "runtime.chat" to "app.chatme.ui.Screen",
            "capability" to "app.chatme.net.PublicHttp",
            "capability" to "app.chatme.data.AppSettingEntity",
            "capability" to "app.chatme.secure.Keys",
            "capability" to "app.chatme.ui.ChatScreen",
            "capability" to "android.content.Context",
            "ui" to "app.chatme.ChatMeApp",
            "ui" to "app.chatme.MainActivity",
            "ui.settings" to "app.chatme.ChatMeApp",
            "features.translate" to "app.chatme.features.quote.Action",
            "plugins.example" to "app.chatme.data.ChatDao",
            "plugins" to "app.chatme.secure.Keys",
            "skills" to "app.chatme.data.ChatDao",
            "builtin.example" to "app.chatme.ui.ChatViewModel",
            "core" to "androidx.room.Room",
        )
        for ((area, target) in cases) {
            val header = "package app.chatme.$area\nimport app.chatme.core.Contract\n"
            assertTrue(area, violations(header).isEmpty())
            assertTrue("$area -> $target", target in violations(header + "import $target as Alias"))
            assertTrue("$area -> $target", target in violations(header + "val value: $target"))
        }
    }
}
