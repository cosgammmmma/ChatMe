# 给模型增加一个本地工具

适用于随 APK 编译、由模型请求的纯本地计算。用户点击消息或导出文字直接写 [JSON 模板](plugin-api-v1.md)。联网、持久权限或外部副作用需要先评估[宿主契约](architecture.md#判断是否要改核心)。

## 最小示例

在 `app/src/test/kotlin/app/chatme/net/UpperToolTest.kt` 保存以下内容。先用独立注册表验证，不改生产工具列表。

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

`execute(true)` 只用于测试模拟批准。生产中由宿主展示预览、等待用户选择并执行。准备阶段只能校验和捕获不可变参数，不能提前计算结果或读取历史、文件、网络和密钥。

## 接入应用

1. 把 `upperTool` 声明从测试文件**移到** `app/src/main/kotlin/app/chatme/net/UpperTool.kt`，保留 `package app.chatme.net`。按需求替换 ID、协议名、标签、描述、schema、校验和结果。正式参考：[计算器](../app/src/main/kotlin/app/chatme/net/BuiltInTools.kt)、[单位换算](../app/src/main/kotlin/app/chatme/net/UnitConverter.kt)。
2. 在 [BuiltInTools.kt](../app/src/main/kotlin/app/chatme/net/BuiltInTools.kt) 将列表改为 `listOf(calculator, unitConverter, upperTool)`。测试改用 `builtInTools.select(setOf("local.upper"))` 验证真实接线。`Root` 枚举定义，`ChatScreen` 提供开关和批准，不需要按名字改 VM、Room 或三协议。
3. 更新 [UnitConverterTest](../app/src/test/kotlin/app/chatme/net/UnitConverterTest.kt) 的全表 ID 断言和 [PackageBoundaryTest](../app/src/test/kotlin/app/chatme/PackageBoundaryTest.kt) 的具体工具禁用名单。新增单选、多选、未选拒绝、错类型、未知字段、空值和长度边界测试。
4. 仿 [Phase4IntegrationTest](../app/src/androidTest/kotlin/app/chatme/ui/Phase4IntegrationTest.kt) 的 `unitsReplay`、`textReplay` 和 `textBlocked`，通过模拟 SSE 驱动新工具。按[验证矩阵](development-guide.md#验证矩阵)执行 JVM 和设备测试。只跑旧夹具不能证明新工具可用。

## 接口与限额

| 阶段 | 必须满足 |
|---|---|
| [ToolDefinition](../app/src/main/kotlin/app/chatme/net/Tools.kt) | 持久 ID 匹配 `[a-zA-Z0-9_.:-]{1,128}`，退役后不复用；协议名匹配 `[a-zA-Z_][a-zA-Z0-9_]{0,63}`。两者各自唯一。标签、说明非空白 |
| 声明与校验 | schema 无重复键，根 `type` 为 `object`，含对象 `properties`。声明必填项和枚举；`prepare` 仍须检查键集、类型、范围和组合。`Json.Num` 是 Double，精确十进制参考 `toolDecimal` 字符串 |
| 请求与预览 | 参数分片合并和重编码分别 ≤1024 UTF-16 单元。预览非空白、与操作一致，`标签 + " · " + 预览` ≤512 单元 |
| 运行 | 新建和重开默认关，`select` 固定本次集合。每轮最多一个调用，每回复最多三次，调用 ID 不重复。拒绝或停止结束回复。`revoke()` 撤销实例并取消声明它的运行，与会话开关不同 |
| 执行与回填 | 在 Default 上单次执行。长循环分段 `ensureActive()`，挂起可取消，不吞取消异常。返回有效 Unicode 纯文本 ≤8192 单元，失败直接抛出。宿主复核后回传所选模型 |
| [静态历史](../app/src/main/kotlin/app/chatme/data/ToolHistory.kt) | 保存来源、工具 ID、调用 ID、摘要、结果；v1 序列化 ≤64 KiB、≤16 项。不得混入秘密。无实现仍可读、导出和恢复，不可重放。损坏时 UI 提示，富导出和备份拒绝 |

## 验收用例

- [ ] OpenAI 兼容、Anthropic、Gemini 各验证一次声明、分片、批准前零执行、批准后一次、关联结果和后续回复。
- [ ] 拒绝、撤销、停止、换配置不继续回传；重复调用 ID、第四次、超限和执行异常明确失败。
- [ ] 用空注册表重开历史，导出并恢复，执行次数不增加。关闭所有可选工具后基础聊天仍可用。
