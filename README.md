# 恰米 · ChatMe

[产品纲领：恰米要成为怎样的助手](docs/product-charter.md)

Android 直连模型聊天客户端。手机直接访问你配置的服务，无需 ChatMe 账号或中转服务器。**3.0.0（18）**，Android 8.0 起，正式包仅 ARM64。[更新日志](CHANGELOG.md)

**已装 2.x 请保留原应用。** 3.0 与[已发布的 2.x](https://github.com/cosgammmmma/ChatMe/releases/tag/v2.2.1) 同为 `app.chatme`，签名不同，不能覆盖安装或在同一 Android 用户下共存。3.0 只接受 v2 备份，不能恢复 v1。卸载会删除私有数据，请另存重要对话、附件原件和密钥。

## 开始聊天

1. 点输入框上方「选择模型」，添加服务。按服务选择 OpenAI 兼容、Anthropic 或 Gemini 协议，填写地址和密钥，再选择模型。可连接 DeepSeek、Ollama、LM Studio 等。公网要求 HTTPS，禁止自动重定向；本机和局域网允许 HTTP 和空密钥。
2. 输入问题，按需添加图片、UTF-8 文本、代码、PDF 或 DOCX。扫描 PDF 支持离线中英文 OCR；发送图片需视觉模型。消息和随请求附带的内容会发给所选服务。
3. 编辑问题会产生新分支，重新生成会保留原回复。历史搜索覆盖所有分支，导出 Markdown / JSON 只取当前分支。切换对话不会停止生成，同一时间只能生成一条聊天回复。

| 要做的事 | 操作 |
|---|---|
| 调整模型与提示 | 设置中管理服务、路由、参数和 Prompt。提示优先级：本对话 → 兼容全局 → 提示词库；支持 `{模型显示名称}` |
| 使用计算器或单位换算 | 聊天顶部横滑，单独开启工具，问「请用计算器算 6 × 7」或「把 -40.00 摄氏度换成华氏度」。核对预览后允许一次。支持长度、面积、质量、温度 |
| 导入模板 | 下载[翻译](examples/translate.json)或[会议记录](examples/meeting-notes.json)原文，在「设置 → 插件 → 导入插件」确认安装。从消息旁「…」或顶部「导出」使用 |
| 使用技能 | 在「设置 → 插件 → [Skill 技能中心](docs/skill-center.md)」新建或导入 `SKILL.md`，启用后在聊天框点 Skill 选用。默认仅下一次生效 |
| 翻译消息 | 「… → 翻译为简体中文 → 用 AI 处理」，核对模型与正文再确认调用。结果可追加到草稿，不切换聊天模型 |
| 更换外观 | 「设置 → 外观」选择默认、赛博终端、众生行迹、莱茵生命或自定义。自定义支持壁纸、字体和气泡色 |
| 备份与恢复 | 「设置 → 参数」按会话分批备份，每份 ≤20 MiB，含全局配置和所选会话全部分支。恢复按 ID 合并，先看冲突再选择保留本机、使用备份或取消 |

工具要求模型支持调用，新建或重开会话时默认关闭。数值用十进制，整数最多 16 位、小数最多 12 位，不用指数。计算在本地完成，结果会回传模型，可能产生费用。每轮至多一次、每条回复至多三次；拒绝或停止会结束本次回复。历史只展示，不重新执行。

备份不含密钥、未发送草稿、附件原件、外观、插件或技能。换机前请单独导出技能，跨设备要重新配置密钥、导入插件和技能；恢复保留本机草稿。强制结束进程可能丢失未写盘的输入和检查点后的回复。

## 开发入口

| 目标 | 直接使用 |
|---|---|
| 优化现有功能、修复问题 | [任务模板与现状](docs/core-1.0-handoff.md) → [功能与源码对照](docs/core-api.md) → [验证矩阵](docs/development-guide.md#验证矩阵) |
| 增加消息操作或导出格式 | [复制 JSON 教程](docs/plugin-api-v1.md) · [五个可导入示例](examples/) |
| 给模型增加本地工具 | [实现、注册与测试](docs/internal-plugin-guide.md) |
| 修改共享规则或数据 | [架构边界](docs/architecture.md) · [写入清单](docs/core-write-sites.md) |
| 编译、测性能或发布 | [Windows 构建](docs/development-guide.md) · [设备与性能验收](docs/device-checks.md) |

[开发约定](AGENTS.md) · [历史实施、评审与验收索引](docs/core-1.0-handoff.md#历史实施)

主题设计参考 [众生行记](https://github.com/Funkierry/the-masses-travels) 与 [Rhine Lab Codex](https://github.com/Galaxy-2001/Rhine-Lab-Codex-Theme/releases/tag/v1.2.0)。[厂商图标许可](app/src/main/assets/licenses/lobe-icons.txt)
