# 阶段 5：编辑与分支验证记录

日期：2026-12-11。基于 v1.4（阶段 4）完成阶段 5 实现与自动化验证，发布 `v1.5`（1.5.0 / versionCode 6）。**真实供应商接口、实体手机与正式签名仍未验收。**

## 分支数据模型与规则定义

- **当前叶节点与历史路径（不再仅依赖 `active` 标志）**：
  - Room 无损升级 `v6 → v7`（[AppDb.kt](app/src/main/kotlin/app/chatme/data/AppDb.kt)、[Entities.kt](app/src/main/kotlin/app/chatme/data/Entities.kt)、[7.json](app/schemas/app.chatme.data.AppDb/7.json)）：`conversations` 新增 `currentLeafId TEXT`，迁移时按每个会话最新 `active = 1` 消息回填 `currentLeafId`（空会话保持 `NULL`），保留完整 `v2 → v3 → v4 → v5 → v6 → v7` 迁移链。
  - [BranchTree.kt](app/src/main/kotlin/app/chatme/data/BranchTree.kt) 中 `resolveBranchPath(allMessages, currentLeafId)` 严格从 `currentLeafId` 沿 `MessageEntity.parentId` 向上回溯构建根到叶路径（内置环与悬空父节点保护），忽略过期的 `active` 标记；仅当 `currentLeafId` 为空或缺失时才回退到最新消息。
  - 每次发送、编辑重发、重新生成、切换分支或删除消息时，事务内调用 `syncActiveBranch(...)` 同步更新 `conversations.currentLeafId` 与 `messages.active`（供历史搜索 SQL 查询当前分支正文），而请求构造、附件隔离、会话重开和分支导出（`currentBranchExport` / `branchForExport`）均严格沿 `currentLeafId` 路径读取。
- **复用 `parentId` 语义验证**：
  - 线性对话中 `user.parentId = 上一条叶节点 ID`、`assistant.parentId = 对应 user.id`。
  - **编辑问题并重新生成（`editMessage`）**：在原问题 `original.parentId` 下新建兄弟 `user` 节点与新 `assistant` 回复，原问题及其整条后续分支保持完整；若原问题带持久化附件，则为新问题克隆附件引用（共享同一底层私有文件，互不影响且单分支删除不会误删仍被引用的文件）。
  - **重新生成 / 失败重试（`regenerate`）**：在原回复所属 `userMsg.id` 下新建兄弟 `assistant` 回复，请求历史严格取到 `userMsg` 为止，旧回复与新回复互不串入彼此请求。
  - **分支切换（`switchBranch`）**：沿目标兄弟节点调用 `descendToLeaf` 向下走到其最新子叶节点并持久化 `currentLeafId`，重开会话或重启进程后直接恢复所选分支。
  - **停止生成与失败重试**：编辑或重新生成分支中的流式输出共享 1 秒检查点、停止保存（`stopped`）与失败标记（`failed`），且不覆盖用户当前输入框草稿；其他分支不受影响。
  - **删除消息 / 祖先与删除会话（`deleteMessage` / `deleteChat`）**：删除任意消息会级联删除其 `parentId` 后代子树并清除对应附件记录，但仅当物理文件不再被任何其他分支或草稿引用时才删除磁盘文件；新 `currentLeafId` 按确定规则回落（优先相邻兄弟叶节点 → 否则父节点剩余叶节点 → 否则最新剩余根叶节点 → 空会话置 `null`）。删除会话仍取消进行中的流、事务清除所有分支记录并清理无引用文件。
- **跨分支附件与看图权限隔离**：
  - `branchAttachments(path, allAttachments)` 仅返回当前分支路径上的消息附件；另一分支上的图片不会进入当前请求、不会触发纯文字模型拦截，也不会进入 `currentBranchExport`。
  - 编辑/重新生成分支若路径上包含图片且模型看图能力为 `UNKNOWN`，与正常发送一样统一经确认弹窗放行。

## UI 入口

- [ChatScreen.kt](app/src/main/kotlin/app/chatme/ui/ChatScreen.kt) 与 [Root.kt](app/src/main/kotlin/app/chatme/ui/Root.kt)：
  - 存在多个兄弟分支的消息顶部展示 `< 当前/总数 >` 分支切换控件。
  - 每条消息底部提供紧凑操作栏：用户消息支持「复制」「编辑」「删除」，助手消息支持「复制」「重新生成 / 重试」「删除」；编辑与删除均带明确提示弹窗，流式生成期间禁用会改动分支树的操作。

## 自动测试与构建结果

全量验证命令：

```powershell
.\gradlew.bat :core:test :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:lintDebug :app:assembleDebug --no-daemon
```

结果：`BUILD SUCCESSFUL`，**96 个自动测试全部通过，0 失败 / 0 跳过**；设备为 `Medium_Phone_API_37.0` 模拟器（Android 17 / API 37）。

| 测试组 | 条数 | 新增 / 回归覆盖 |
| --- | ---: | --- |
| core `CoreTest` | 4 | 能力、导出、响应校验回归 |
| app `ProviderInputTest` | 1 | 配置输入校验回归 |
| app `ApiTest` | 10 | 流式协议、超时、推理增量回归 |
| app `AttachmentContentTest` | 3 | UTF-8/BOM、格式与限额回归 |
| app `ChatLogicTest` | 4 | 历史请求、失败轮次隔离回归 |
| app `DocumentParserTest` | 4 | PDF/DOCX 范围解析回归 |
| app `MarkdownParserTest` | 6 | Markdown/高亮/公式/搜索/导出名回归 |
| app `BranchTreeTest`（新增） | 5 | 忽略过期 `active` 严格按 `parentId` 解析路径、环与悬空父节点保护、多分支计数与下钻叶节点、跨分支附件与导出隔离、删除兄弟/祖先/根节点的确定性回落规则 |
| Android `MigrationTest` | 5（+1） | 升级 `v2 → v7` 全链验证（校验 `currentLeafId`）+ 新增 `v6 → v7` 迁移回填最新活跃叶节点及空会话 `NULL` |
| Android `Phase2DataTest` | 8 | 数据持久化、草稿与检查点恢复回归 |
| Android `PickedTest` | 5 | 附件复制、MIME 与清理回归 |
| Android `ChatViewModelTest` | 27 | 阶段 1–2B 全量会话与附件闭环回归 |
| Android `DocumentIntegrationTest` | 5 | 阶段 3 PDF/DOCX/OCR 集成回归 |
| Android `Phase4IntegrationTest` | 5 | 阶段 4 搜索、推理、RaTeX 渲染、剪贴板与 SAF 导出回归 |
| Android `Phase5BranchIntegrationTest`（新增） | 4 | 同一问题两条回复互不串入请求、编辑中间问题保留原路径且即使破坏 DB `active` 标记重开/导出仍严格按 `currentLeafId` 恢复、跨分支图片隔离与共享文件单分支删除保留/全删清理、分支失败重试/流式停止/删除祖先子树回落 |

Lint：**0 错误、18 警告**（与 `v1.3` / `v1.4` 基线一致，阶段 5 未引入任何新警告）。
调试 APK 大小：`app/build/outputs/apk/debug/app-debug.apk` / `dist/ChatMe-v1.5.apk` = **82,771,143 字节（78.94 MiB）**。

## 尚未验收与已知限制

- **真实接口与实体手机尚未验收**：分支切换、编辑重发、重新生成与历史滚动的真机交互仍待实机 + 真实供应商接口回归。
- **未执行 Compose UI 控件点击测试**：本次 Android 仪器测试覆盖了全部 ViewModel/Room/MockWebServer 跨分支闭环，但未编写针对编辑弹窗、删除弹窗和 `< 1/2 >` 按钮的 UI 树点击测试。
- **分支导出尚未接入外部文件保存入口**：`currentBranchExport` 与 `branchForExport` 已就绪并完成跨分支隔离测试，面向用户的 DOCX / PDF / ZIP 文件保存与备份导入将在第六阶段接入。
