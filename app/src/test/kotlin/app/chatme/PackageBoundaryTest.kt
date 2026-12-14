package app.chatme

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PackageBoundaryTest {
    private val declaration = Regex("""(?m)^\s*package\s+([\w.]+)""")
    private val reference = Regex("""\b(?:app\.chatme|android|androidx|okhttp3)(?:\.(?:\w+|\*))+""")
    private val features = setOf("feature", "features", "builtin", "builtins", "plugin", "plugins")

    private fun forbidden(source: String, target: String): Boolean {
        val from = source.removePrefix("app.chatme.").split('.')
        val to = target.removePrefix("app.chatme.").split('.')
        val area = to.first()
        return when (from.first()) {
            "core" -> area != "core"
            "data", "net", "secure" -> area == "ui"
            "runtime" -> area in features || area in setOf("ui", "data", "secure", "net", "ChatMeApp", "MainActivity", "*") ||
                target.startsWith("android.app.") || target.startsWith("androidx.compose.")
            in features -> area in setOf("data", "secure", "ChatMeApp", "*") ||
                target.startsWith("app.chatme.ui.ChatViewModel") || target == "app.chatme.ui.*" ||
                (area in features && (area != from.first() || (from.size > 1 && from.take(2) != to.take(2))))
            else -> false
        }
    }

    // shortcut: lexical guard, not symbol resolution; use compiler analysis if aliases or comments cause noise.
    private fun violations(text: String, coreModule: Boolean = false): List<String> {
        val source = checkNotNull(declaration.find(text)) { "Missing package declaration" }.groupValues[1]
        if (coreModule) check(source == "app.chatme.core" || source.startsWith("app.chatme.core.")) { source }
        return reference.findAll(text).map { it.value }
            .filter { it != source && forbidden(source, it) }.toList()
    }

    @Test fun productionReferencesStayWithinBoundaries() {
        val root = File(requireNotNull(System.getProperty("chatme.root")))
        val actual = listOf("app", "core").flatMap { module ->
            val files = root.resolve("$module/src/main").walkTopDown()
                .filter { it.extension in setOf("kt", "java") }.toList()
            check(files.isNotEmpty()) { "No production sources for $module" }
            files.flatMap { file ->
                violations(file.readText(), module == "core").map { "${file.relativeTo(root).invariantSeparatorsPath} -> $it" }
            }
        }
        // Remove with 2B-3. Do not permit any other UI symbol, even in Recovery.kt.
        assertEquals(listOf("app/src/main/kotlin/app/chatme/data/Recovery.kt -> app.chatme.ui.deletePickedFile"), actual)
    }

    @Test fun catchesImportsAndQualifiedReferencesWithoutBlockingContracts() {
        val cases = mapOf(
            "data" to "app.chatme.ui.Screen",
            "runtime" to "app.chatme.features.translate.Engine",
            "runtime.chat" to "app.chatme.ui.Screen",
            "features.translate" to "app.chatme.features.quote.Action",
            "plugins.example" to "app.chatme.data.ChatDao",
            "plugins" to "app.chatme.secure.Keys",
            "builtin.example" to "app.chatme.ui.ChatViewModel",
            "core" to "androidx.room.Room",
        )
        for ((area, target) in cases) {
            val header = "package app.chatme.$area\nimport app.chatme.core.Contract\n"
            assertEquals(listOf(target), violations(header + "import $target as Alias"))
            assertEquals(listOf(target), violations(header + "val value: $target"))
        }
        assertTrue(violations("package app.chatme.plugins\nimport app.chatme.plugins.PluginStore").isEmpty())
    }
}
