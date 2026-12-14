package app.chatme.core

import java.util.Collections

/** Only user-visible text enters the template engine. No database IDs, file paths or host handles. */
data class MessageSnapshot(val role: String, val text: String) {
    init {
        require(role == "user" || role == "assistant") { "未知消息角色" }
    }
}

class ConversationSnapshot(val title: String, messages: List<MessageSnapshot>) {
    val messages: List<MessageSnapshot> = Collections.unmodifiableList(ArrayList(messages))
}

enum class ExtensionPoint(val id: String, val scope: String) {
    EXPORT("export.formats", "visibleBranch"),
    MESSAGE("message.actions", "selectedMessage"),
}

data class ExtensionManifest(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val apiVersion: Int,
    val point: ExtensionPoint,
    val scope: String,
    val template: String,
    val extension: String? = null,
    val header: String = "",
    val separator: String = "\n\n",
    val footer: String = "",
)

object ExtensionValidator {
    private val identifier = Regex("""[a-z][a-z0-9]*(\.[a-z][a-z0-9]*)+""")
    private val versionPattern = Regex("""(0|[1-9][0-9]{0,5})(\.(0|[1-9][0-9]{0,5})){2}""")
    private val extensions = setOf("txt", "md", "csv", "log")

    fun validate(manifest: ExtensionManifest, builtIn: Boolean = false) = with(manifest) {
        require(id.length <= 96 && identifier.matches(id)) { "插件 ID 必须是小写反域名，最长 96 个字符" }
        require(id.startsWith("chatme.") == builtIn) { "chatme.* 命名空间仅供内置扩展使用" }
        require(versionPattern.matches(version)) { "版本号应为 x.y.z，每段最多六位且无前导零" }
        require(apiVersion == 1) { "不兼容的插件 API 版本，仅支持 API 1" }
        require(scope == point.scope) { "数据范围与扩展点不匹配" }
        field("name", name, 48)
        field("author", author, 80)
        field("description", description, 512, multiline = true)
        field("template", template, 8192, multiline = true)
        when (point) {
            ExtensionPoint.EXPORT -> {
                require(extension != null && extension in extensions) { "导出后缀仅支持 txt、md、csv、log" }
                field("header", header, 2048, multiline = true, optional = true)
                field("footer", footer, 2048, multiline = true, optional = true)
                field("separator", separator, 256, multiline = true, optional = true)
                require("{{" !in separator && "}}" !in separator) { "separator 必须是纯文本" }
            }
            ExtensionPoint.MESSAGE -> require(
                extension == null && header.isEmpty() && footer.isEmpty() && separator == "\n\n"
            ) { "消息操作不能设置导出字段" }
        }
        TemplateRenderer.validate(manifest)
    }

    private fun field(key: String, value: String, max: Int, multiline: Boolean = false, optional: Boolean = false) {
        require(value.length <= max && (optional || value.isNotBlank())) { "字段 $key 为空或超过 $max 个字符" }
        var i = 0
        while (i < value.length) {
            val ch = value[i++]
            if (multiline && ch in "\r\n\t") continue
            if (ch.isHighSurrogate() && i < value.length && value[i].isLowSurrogate()) {
                i++
                continue
            }
            require(!ch.isISOControl() && !ch.isSurrogate() && ch !in '\u202A'..'\u202E' &&
                ch !in '\u2066'..'\u2069' && ch !in "\u061C\u200E\u200F") {
                "字段 $key 含非法控制字符或无效 Unicode"
            }
        }
    }
}

/** A command looks up the live registration on every invocation, including after removal. */
class CommandRegistry internal constructor(private val lookup: (String) -> ExtensionManifest?) {
    private fun resolve(id: String, point: ExtensionPoint): ExtensionManifest {
        val manifest = requireNotNull(lookup(id)) { "扩展未注册或已禁用" }
        require(manifest.point == point) { "扩展点不匹配" }
        return manifest
    }

    fun export(id: String, snapshot: ConversationSnapshot): String =
        TemplateRenderer.export(resolve(id, ExtensionPoint.EXPORT), snapshot)

    fun message(id: String, snapshot: MessageSnapshot): String =
        TemplateRenderer.message(resolve(id, ExtensionPoint.MESSAGE), snapshot)
}

class ExtensionRegistry {
    private var frozen = false
    @Synchronized fun freeze(): ExtensionRegistry = apply { frozen = true }
    private val registered = linkedMapOf<String, ExtensionManifest>()
    val entries: List<ExtensionManifest> get() = synchronized(this) { registered.values.toList() }
    val commands = CommandRegistry { id -> synchronized(this) { registered[id] } }

    @Synchronized
    fun register(manifest: ExtensionManifest, builtIn: Boolean = false) {
        check(!frozen)
        ExtensionValidator.validate(manifest, builtIn)
        require(manifest.id !in registered) { "插件 ID 已注册" }
        registered[manifest.id] = manifest
    }

    @Synchronized
    fun remove(id: String) {
        check(!frozen)
        registered.remove(id)
    }
}

object BuiltInExtensions {
    val entries: List<ExtensionManifest> = Collections.unmodifiableList(listOf(
        ExtensionManifest(
            id = "chatme.text", name = "纯文本导出", version = "1.0.0", author = "ChatMe",
            description = "将当前分支的可见消息保存为 TXT。", apiVersion = 1,
            point = ExtensionPoint.EXPORT, scope = "visibleBranch",
            template = "{{role}}\n{{text}}", extension = "txt", header = "{{title}}\n\n",
        ),
        ExtensionManifest(
            id = "chatme.quote", name = "引用追问", version = "1.0.0", author = "ChatMe",
            description = "引用选中消息，预览并确认后追加到草稿。", apiVersion = 1,
            point = ExtensionPoint.MESSAGE, scope = "selectedMessage",
            template = "引用（{{role}}）\n{{text}}\n\n追问：[在此填写问题]",
        ),
    ))
}
