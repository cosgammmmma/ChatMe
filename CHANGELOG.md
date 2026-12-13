## v2.0.2 — 2026-12-13

- 新增与改进：插件目录暂时无法读写时，检查存储空间后可在「设置 → 插件」点「重试加载插件」。重试成功后仍保留安全模式，退出后按原开关恢复。
- 修复：进入安全模式时写入失败可能导致正常插件目录被误隔离。现在会保留原目录，并在加载成功前阻止覆盖。
- 兼容与升级：Android 8.0 及以上，安装包适用于 ARM64。沿用上版签名，支持覆盖安装。Plugin API v1、Room v10 和无密钥备份 v1 不变。
- 验证：单元测试 90/90、模拟器插桩测试 81/81，已验证旧备份恢复及禁用全部插件后的流式聊天。[逻辑审查](https://github.com/cosgammmmma/ChatMe/blob/v2.0.2/docs/reviews/v2.0.2/logic.md) · [功能审查](https://github.com/cosgammmmma/ChatMe/blob/v2.0.2/docs/reviews/v2.0.2/functional.md)
- 已知限制：使用调试证书签名的 R8 构建，仅在 Android 17 模拟器验收。本版跳过独立第三方作者验收。
