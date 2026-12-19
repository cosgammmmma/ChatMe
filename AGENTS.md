# 恰米开发约定

Core 1.0 第二阶段已结束，产品接受 [B 级有条件通过](docs/core-1.0-final-acceptance.md)，可以继续开发。正式发布须按[设备验收与性能对照](docs/development-guide.md#安装前核对)独立验证。版本和包名以 [App 配置](app/build.gradle.kts)为准。

在目标工作树运行 `git status -sb`、`git log -1 --oneline`、`git worktree list`，确认范围与已有改动。只读本任务涉及的指南、实现、调用者和测试。以当前源码为准，[历史实施](#历史实施)仅用于追溯。

## 按任务选入口

涉及产品定位、新功能或交互取舍时，先读[产品纲领](docs/product-charter.md)，说明用户最终能办成什么、哪些复杂操作由恰米承担、哪些决定仍归用户。

| 任务 | 先读 | 交付要求 |
|---|---|---|
| 优化、修复、设置 | [功能索引](docs/core-api.md) | 先复现并固定输入，再改共享根因；会话级设置同步默认、继承、清空、重开、请求与备份；性能给[同条件前后数据](docs/development-guide.md#性能对照) |
| 消息操作、文本导出 | [JSON v1](docs/plugin-api-v1.md) | 一文件一入口，只接受声明式 JSON；在同一 APK 完成导入、预览、取消、确认、升级和停用 |
| 模型调用本地工具 | [工具示例](docs/internal-plugin-guide.md) | 单独实现，在 `BuiltInTools.kt` 注册，补契约与三协议验证、逐次批准、可取消、移除后历史可读 |
| 共享规则、持久化 | [架构](docs/architecture.md)和[写点](docs/core-write-sites.md) | 说明现有能力缺口、受影响调用者与失败行为，先补回归；新增写点同步清单和边界测试 |

先复用现有服务和扩展点，再考虑独立文件或包。不要为单个插件增加核心特判、复制服务、预建抽象或大量拆 Gradle 工程。产品方向或用户可见行为有重要取舍时用 `question` 弹窗确认。

## 必须保持

- `:app → :core`，Core 纯 JVM。`data/net/secure` 不依赖 UI、插件；`net` 不依赖 `data/secure`，`data → net` 仅已有白名单。插件不互调。可选项全关仍能聊天、设置和阅读；可选内置随 APK，可停不可卸。
- 单进程，一个生产 `AppDb`。启动恢复后才写，保留原目标和代次，经 `Admission`、库共享 `SessionWrites` 和必要事务。恢复排斥写者、运行、待写草稿和未决终写。等待网络、批准和任务退出时不持会话锁。
- 草稿按会话和修订消费，打字不换附件。清文件先检查全部引用、待交接文件与读者。父链和当前叶决定分支，切叶同步 active；编辑建兄弟，重生复用父问题。
- 每库一个 `ReplyRun`，归发起 VM；切会话不转移，停止核身份，删除先取消并等待。`ChatPipeline` 经 `ReplyStore` 条件终写；失败只重试保存，重启不重放。
- 聊天和已确认的模板 AI 共用 `ModelTransport`，每轮复核绑定和来源，失效不改投。密钥不进计划、插件、日志或备份。
- 工具默认关、计划固定、逐次批准、可取消，历史只读。模板按 ID 由 `PluginManager` 管理，观察 `ExtensionHost.active`，来源或注册表变化后重新预览。[技能中心](docs/skill-center.md)只接受单文件 `SKILL.md` 任务说明。安全模式暂停外部模板和技能调用，保留开关。

## 已知边界

- **发布前**：3.0 与已发布 2.x 签名不兼容；不读 v1 备份或旧 `catalog.v1`。分别验证全新安装、同签名升级条件、数据保全和旧格式拒绝提示。补 API 26、中间版本及 ARM64 R8 字体、公式、图片实显。
- **相关改动时**：附件选择期间页面重建已在 `fa39b94` 修复，改选择器时仍需同文件旋转对照。性能需区分首次可输入、客户端首片、屏幕首字；先测量再优化状态复制。词法边界测试需人工复核别名及间接依赖。
- **立即报告**：数据丢失、串写、密钥泄露、聊天或恢复不可用、严重崩溃或稳定复现的重要回归。

## 交付与任务单

按[验证矩阵](docs/development-guide.md#验证矩阵)取并集，保留有效测试。契约变更同步指南，报告本轮命令、结果、未测项和风险。只提交任务文件，不默认改应用 ID、签名或版本，未经明确要求不推送。

```text
目标：在【场景】执行【动作】，预期【可观察结果】。
基线：分支 / HEAD / 已有改动 / 最小复现 / 优化前数据。
落点：入口 → 现有实现或扩展点 → 最终写者；影响的调用者、样例、配置。
边界：数据归谁；切换、取消、失败、重开后分别如何表现。
验证：复现用例 / 成功路径 / 失败路径 / 实际命令与设备 / 前后结果。
交接：修改文件与文档 / 未测项与原因 / 剩余风险。
```

## 历史实施

| 查证内容 | 原始记录 |
|---|---|
| 早期实施 | [早期交接](docs/core-first-handoff.md) · [基线](docs/core-baseline.md) |
| 架构演进 | [分阶段设计](docs/architecture-history.md) · [架构评审](docs/architecture-review.md) · [历次写点](docs/core-write-sites-history.md) · [2C 交错](docs/core-2c-acceptance.md) |
| 核心验收 | [分项复验](docs/core-1.0-acceptance.md) · [最终裁决](docs/core-1.0-final-acceptance.md) · [性能报告](docs/core-1.0-performance.md) · [原始样本](docs/perf-s13/) |
| 版本证据 | [更新日志](CHANGELOG.md) · [逐版复核](docs/version-checks.md) · [评审](docs/reviews/) · [基准数据](docs/benchmarks/) · [旧发布材料](dist/) |
