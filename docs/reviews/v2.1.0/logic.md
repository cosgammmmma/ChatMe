# v2.1.0 代码逻辑审查 · 通过

2026-12-14，基线 `5c1bbd9`，候选 `ecd59c2`，按单用户、单前台对话检查完整差异。

- `Root → ChatScreen → ExtensionDialogs`：仅消息模板可打开 AI 预览。选择模型不会发送；确认和重试均为用户操作。任务归属对话框，关闭时取消。结果通过原有 `ActionPreview.appendTo` 再核对注册表、会话、叶节点和消息，并追加到最新草稿。
- `HostModelService`：只构建单条用户文本。重新核对服务、模型、注册表和会话；会话、分支或插件变化取消请求。凭据只由宿主读取，协议适配沿用 `Api` 的取消和响应关闭机制。用量仅保留最近一条元数据，不在备份白名单内。无 Room 迁移。
- `ChatPipeline.startReply`：发送、编辑和重新生成共用流式处理及最终写入；校验和预算计算在提交消息之前。普通发送失败恢复原输入，分支操作不改草稿。保留检查点、取消和会话隔离。`ContextBuilder` 用 UTF-8 长度估算文字预算，不计图像费用，不能替代服务端计量。
- `:core:test :app:testDebugUnitTest` 91/91；`:app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease` 成功，Lint 0 错误、14 警告。新增预算边界和模拟服务测试。未发现阻止发布的问题。
