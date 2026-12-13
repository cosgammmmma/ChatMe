# v2.0.2 代码逻辑审查 · 通过

2026-12-13，基线 v2.0.1-rc.1 `b8adfcf`，候选 `f0391a5`。完整差异含 `.agent`、版本号 14、三个运行时文件和两组测试。本轮只处理 M4 插件恢复。

- 原问题：PluginManager.start 在安全模式回写失败时也隔离正常目录，随后允许空状态覆盖。修复前阻塞 pending 写入，新增 JVM 用例读回 catalog.v1 报 FileNotFoundException。
- `f0391a5`：PluginStore.load 仅在读取结构校验失败或提前 EOF 时移动目录文件；单条 CRC/清单错误仍逐条过滤。文件流 use 关闭，写入保留同步、同目录替换和 finally 清理。临时 I/O 失败不触发隔离。
- PluginManager.start 在 IO 调度器上沿用互斥、不可取消事务；失败时移除外部入口，ready=false 阻止 change。PluginScreen 通过 runAction 重试，加载成功仍保持安全模式。退出后才恢复原开关。无聊天、分支、草稿、密钥、权限、Room 或备份写入路径变化。
- 复验：`:core:test :app:testDebugUnitTest` 90/90，含目录字节保留、失败后拒写、重试、原开关及损坏文件隔离。`:app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease` 成功，Lint 0 错误、9 警告。设备结果另见 [功能审查](functional.md)。
