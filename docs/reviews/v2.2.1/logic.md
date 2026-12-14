# v2.2.1 逻辑复核

与 v2.2.0 比较，以下路径通过复核：

- `0c6b89e`：`Api.kt` 区分流式中断和服务端结束原因，`ChatPipeline.kt` 保存本地摘要。`AppDb.kt` 的 11 → 12 迁移只增加可空列，旧消息不需要补写摘要。
- `6971d79`：`MarkdownParser.kt` 解析反斜杠定界符，`MessageContent.kt` 为公式接入字体加载器。解析和实际绘制分别有测试覆盖。
- `2d29650`：`ChatScreen.kt` 按排版变化滚动，拖动和展开思考暂停跟随。`ChatViewModel.kt` 恢复前检查会话，避免迟到的查询覆盖用户输入。`ChatLogic.kt` 在新建时检查默认目标是否可用。备份白名单只新增默认配置，不导出上次打开的会话标记。

Core 和 App 单元测试 95/95。Debug、测试 APK 和 Release 构建通过。Release lint：0 错误，15 警告。
