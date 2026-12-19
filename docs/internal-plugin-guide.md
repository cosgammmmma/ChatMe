# 给模型增加一个本地工具（基线说明）

> **过渡提示**：本文记录当前基线（`BuiltInTools.kt`）的接入方式。在 [Core 2.0 重构方案](core-2.0-plan.md) 的 L1 阶段中，纯本地无副作用工具将改为**默认开启、自动执行、无需弹窗**，并迁移至统一能力契约。

适用于随 APK 编译、由模型请求的纯本地工具。

## 最小示例

在 `app/src/test/kotlin/app/chatme/net/UpperToolTest.kt` 保存以下内容，先用独立注册表验证。

```kotlin
package app.chatme.net

import app.chatme.core.Json
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

internal val upperTool = LocalTool(ToolDefinition(
    "local.upper", "upper_text", "转大写", "Convert text to uppercase.",
    """{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}""",
)) { args ->
    require(args.map.keys == setOf("text")) { "只接受 text" }
    val text = args.string("text")
    require(text.isNotBlank() && text.length <= 128) { "文本为空或过长" }
    PreparedTool("转大写：$text") { text.uppercase() }
}

class UpperToolTest {
    @Test fun previewAndExecuteOnce() {
        val tools = ToolRegistry(listOf(upperTool)).select(setOf("local.upper"))
        val args = Json.parse("""{"text":"Hi 雪"}""") as Json.Obj
        val call = tools.parse("call1", "upper_text", args)
        assertEquals("转大写：Hi 雪", call.preview)
        assertEquals("HI 雪", runBlocking { call.execute(true).value })
        assertThrows(IllegalStateException::class.java) { runBlocking { call.execute(true) } }
        assertThrows(IllegalArgumentException::class.java) {
            tools.parse("call2", "upper_text", Json.parse("{}") as Json.Obj)
        }
    }
}
```

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests app.chatme.net.UpperToolTest --rerun
```

## 接入当前基线

1. 将工具声明移至 `app/src/main/kotlin/app/chatme/net/`，参考 [BuiltInTools.kt](../app/src/main/kotlin/app/chatme/net/BuiltInTools.kt) 与 [UnitConverter.kt](../app/src/main/kotlin/app/chatme/net/UnitConverter.kt)。
2. 在 `BuiltInTools.kt` 注册，并更新 `UnitConverterTest` 与 `PackageBoundaryTest`。
3. 按[验证矩阵](development-guide.md#验证矩阵)补契约与协议回归测试。

## 验收用例

- [ ] OpenAI 兼容、Anthropic、Gemini 各验证一次声明、分片、执行、关联结果和后续回复。
- [ ] 撤销、停止、换配置不继续回传；重复调用 ID、超限和执行异常明确处理。
- [ ] 空注册表重开历史可正常读取、导出与恢复，不重放执行。
