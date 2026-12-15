# 内部插件开发：给模型加一个本地工具

先看触发者。**模型请求一次纯本地计算**（如单位换算）用受信 `LocalTool`，随 APK 编译；**用户点一条消息或导出当前分支**用[外部 JSON 模板](#两类外部模板)，无需重编译。模板没有工具注册权。没有外部 Kotlin、DEX、脚本、任意可执行插件或进程沙箱。

## 改动清单

路径相对 [app 主源码](../app/src/main/kotlin/app/chatme/)、[JVM 测试](../app/src/test/kotlin/app/chatme/) 和[插桩](../app/src/androidTest/kotlin/app/chatme/)。

1. 读 [net/Tools.kt](../app/src/main/kotlin/app/chatme/net/Tools.kt) 的构造参数，再看 [net/BuiltInTools.kt](../app/src/main/kotlin/app/chatme/net/BuiltInTools.kt) 的 `calculator`。在同包单独放实现文件，短小实现也可同文件。`LocalTool` 和 `PreparedTool` 是类，传 lambda，不继承。
2. 先在测试中用 `ToolRegistry(listOf(calculator, tool))` 注入。上线时把新实例加入 `builtInTools` 的列表，按需补资源。`ChatViewModel` 默认取此表，`ui/Root.kt` 枚举定义，`ui/ChatScreen.kt` 显示开关与批准界面。无需改 VM、Room、模板目录、`ChatPipeline`、`Api` 或 `ToolProtocol`。
3. 补工具单测、真实注册选择和三协议集成断言，按[验证矩阵](development-guide.md#验证矩阵)运行。只验证机制时保留在测试源集，不加生产注册。

## 最小示例

以下是 [ui/TextToolFixture.kt](../app/src/androidTest/kotlin/app/chatme/ui/TextToolFixture.kt) 的正常路径，省去计数、暂停和故障注入。可独立放在 `app/src/test/kotlin/app/chatme/net/` 下的 Kotlin 文件中；`registry` 就是示例的组装点。与原夹具二选一，不把同一 ID 注册两遍。

```kotlin
package app.chatme.net

import app.chatme.core.Json

internal val tool = LocalTool(ToolDefinition(
    "test.upper", "repeat_upper", "重复大写", "Repeat uppercase text one to three times.",
    """{"type":"object","properties":{"text":{"type":"string"},"copies":{"type":"integer"}},"required":["text","copies"]}""",
)) { args ->
    require(args.map.keys == setOf("text", "copies")) { "需要 text 和 copies" }
    val text = args.string("text")
    val n = (args.map["copies"] as? Json.Num)?.value ?: error("copies 必须是数字")
    require(text.isNotBlank() && text.length <= 128) { "文本为空或过长" }
    require(n in 1.0..3.0 && n == n.toInt().toDouble()) { "次数必须是 1 至 3 的整数" }
    val copies = n.toInt()
    PreparedTool("大写 × $copies：$text") {
        "转换：\n" + List(copies) { text.uppercase() }.joinToString("\n")
    }
}

internal val registry = ToolRegistry(listOf(calculator, tool))
```

例如输入 `{"text":"Hi 雪","copies":2}`，预览为「大写 × 2：Hi 雪」，批准后返回三行：`转换：`、`HI 雪`、`HI 雪`。示例主动收紧文本长度，原夹具还用 `pause`、`hold`、`fail`、`large` 模拟异常路径，不要把测试口令搬到产品。

**正式示例**：[单位换算](../app/src/main/kotlin/app/chatme/net/UnitConverter.kt) 已占用 ID `local.units` 和协议名 `convert_units`。输入如 `{"value":"1.00","from":"米","to":"厘米"}`，预览「1.00 米 → 厘米」，批准后返回「100 厘米」。`value` 与计算器共用十进制格式；两个中文枚举由同一份单位表生成。按国际英寸（0.0254 米）、国际常衡磅（0.45359237 千克，16 盎司）、市斤（0.5 千克）、市亩（1/15 公顷）定义换算。温标以绝对零度为原点。分子分母精确计算，最后一次除法才用 DECIMAL128（34 位有效数字，半偶舍入）。见[双向与边界测试](../app/src/test/kotlin/app/chatme/net/UnitConverterTest.kt)。

## 从声明到历史

1. **声明**：`ToolDefinition(id, name, label, description, schema)`。持久 ID 匹配 `[a-zA-Z0-9_.:-]{1,128}`，退役后不挪作他用；模型名匹配 `[a-zA-Z_][a-zA-Z0-9_]{0,63}`，二者各自唯一。标签和说明非空白。schema 为无重复键的 JSON 字符串，根 `type` 为 `object`，有对象 `properties`；声明 `required` 和必要枚举。构造器不替你执行完整 schema 校验。
2. **准备**：`ChatRequests` 把点击时的 `enabledTools` 交给 `select`，新建/重开默认空集。`net/ToolProtocol.kt` 根据定义生成 OpenAI function、Anthropic input_schema、Gemini functionDeclarations，`ToolStream.complete` 交所选表的 `parse`。参数分片合并和对象重编码各限 1024 个 UTF-16 单元。`prepare` 只做纯校验，严格检查键集、类型、取值、长度和组合；`Json.Num` 是 Double。捕获不可变值，预览必须非空白且与实际操作一致；`label + " · " + preview` 最多 512 单元。
3. **授权与执行**：声明不等于批准。每轮最多一个调用，每回复最多三次，调用 ID 不重复。宿主按原 `ReplyRun` 和 `ToolCall` 等一次决定；拒绝或停止为 `stopped`。执行前复核模型和注册表，`ToolCall.execute` 在 Default 上一次性消费。长循环用 `currentCoroutineContext().ensureActive()` 分段检查，挂起等待必须可取消；不吞 `CancellationException`，不开脱离运行的任务。`revoke()` 撤销的是实现实例，会取消声明它的运行，区别于会话开关。
4. **结果**：返回有效 Unicode 纯文本，最多 8192 个 UTF-16 单元，提前约束展开量。非法参数在批准前拒绝；执行错误明确抛出，宿主按失败结束，不伪造成功或自行重试。工具只拿参数，不读应用、历史、密钥、文件或网络。宿主写检查点，下一轮重新准入并按协议回填，保留调用关联；Gemini 临时签名不入历史。
5. **历史**：[data/ToolHistory.kt](../app/src/main/kotlin/app/chatme/data/ToolHistory.kt) 校验助手 `toolTrace`，宿主存 v1 静态记录（来源、工具 ID、调用 ID、摘要、结果），整条序列化最多 64 KiB、16 项，区别于运行上限。`ChatScreen` 展示，`data/ExportBackup.kt` 负责 MD、JSON、备份恢复。移除注册后仍能读，不能重放；损坏时界面提示，富导出/备份拒绝。摘要与结果会被保存，勿混入秘密或调试信息。

## 测试落点

- JVM 参照 [net/ApiTest.kt](../app/src/test/kotlin/app/chatme/net/ApiTest.kt)：选中/未选、ID 和名称冲突、错误参数、精度、预览、一次执行、拒绝、取消、超限、转义与三协议请求/回填。单工具断言用 `builtInTools.select(...)`；加工具时同步 `UnitConverterTest` 的全表断言和 `PackageBoundaryTest` 的具体工具禁用名单，另测新工具单选。三协议实例如 `Phase4IntegrationTest.unitsReplay`。
- 插桩参照 [ui/Phase4IntegrationTest.kt](../app/src/androidTest/kotlin/app/chatme/ui/Phase4IntegrationTest.kt) 的 `createVm`、`startText`、`textReplay`、`textBlocked`。用本机模拟 SSE 驱动新工具，核对三协议声明、批准前零执行、批准一次和后续回复；拒绝/撤销/执行中停止或改配置不得继续回传。跑现有冲突、重复、第四次、异常及超长用例。移除实现后用空表重开、导出、恢复，执行次数不增加。仅跑旧夹具不能证明新实现已接线。

## 两类外部模板

- **AI 翻译**：复制 [translate.json](../examples/translate.json)，换唯一反域名 ID、名称、作者、描述和目标语言。`apiVersion: 1`，`message.actions` + `selectedMessage`，在 `template` 中引用 `{{text}}`。导入后预览；用户另选模型并确认才由宿主发送，译文再确认追加，不自动发聊天。普通追问参照 [quote-followup.json](../examples/quote-followup.json)。
- **导出格式**：复制 [plain-text.json](../examples/plain-text.json)，换独立 ID，`export.formats` + `visibleBranch`，选 `txt/md/csv/log`，用 `header`、逐条 `template`、`separator`、`footer` 排版。宿主只给当前根到叶文本，确认后选址；无 CSV 自动转义。二进制格式或新数据范围超出 v1。
- 一文件一入口，按 [v1 字段和分发前自测](plugin-api-v1.md) 导入、更新、禁用和卸载。独立文件无需入库；加入官方 `examples/` 时同步示例表、`PluginApiV1Test` 与 `PluginManagerTest` 的数量及渲染/升级样本（当前假设 `1.0.0` 和 `{{text}}`）。

若需要联网、有外部副作用、持久权限或新类型快照，先说明现有输入输出为何不足、授权与取消后果、数据归属、失败及兼容测试，按[开发入口](../AGENTS.md)判断是否扩展宿主契约。不要伪装成本地工具或给 v1 私加字段。
