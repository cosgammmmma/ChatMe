# 恰米 · ChatMe

[产品纲领](docs/product-charter.md) · [Core 2.0 重构方案](docs/core-2.0-plan.md) · [更新日志](CHANGELOG.md)

Android 直连大模型 API 的手机 AI 助手，无需 ChatMe 账号或中转服务器。当前代码基线为 **3.0.0（18）**，Android 8.0 起，正式包仅 ARM64。

**核心方向**：给能拿到大模型 API 的普通用户提供开箱即用的手机助手体验——填上 API Key 就能处理截图/通知/文档提取、联网与网页总结、日常计算与写作翻译。极客路由与自定义扩展保留为可选能力，后续功能持续通过插件化内部模块演进，详见 [Core 2.0 重构方案](docs/core-2.0-plan.md)。

**兼容提示**：已装 2.x 请保留原应用。3.0 与已发布的 2.x 同为 `app.chatme`，签名不同，不能覆盖安装或共存；3.0 只接受 v2 备份，不能恢复 v1。

## 当前基线能力（3.0.0）

1. 点「选择模型」添加服务（OpenAI 兼容、Anthropic 或 Gemini 协议），填写地址、密钥并选择模型。公网要求 HTTPS，本机和局域网允许 HTTP 和空密钥。
2. 支持图片、UTF-8 文本、代码、PDF 和 DOCX（扫描 PDF 支持离线中英文 OCR）；支持分支编辑、重新生成、历史搜索和 Markdown / JSON 导出。
3. 支持基础本地工具（计算器、单位换算）和 `SKILL.md` 技能中心；备份按会话分批导出（不含密钥、未发送草稿、附件原件、外观或技能）。旧版 JSON v1 模板插件将在 Slice 1 中移除。

## 开发入口

| 目标 | 文档 |
|---|---|
| 了解目标架构与重构任务 | [Core 2.0 重构方案](docs/core-2.0-plan.md) |
| 开发约定与底线 | [AGENTS.md](AGENTS.md) |
| 定位当前源码 | [功能与源码对照](docs/core-api.md) |
| 了解当前架构与写点 | [当前架构](docs/architecture.md) · [写入清单](docs/core-write-sites.md) |
| 构建、测试与设备验收 | [Windows 开发与验证](docs/development-guide.md) |

主题设计参考 [众生行记](https://github.com/Funkierry/the-masses-travels) 与 [Rhine Lab Codex Theme](https://github.com/Galaxy-2001/Rhine-Lab-Codex-Theme/releases/tag/v1.2.0)。[厂商图标许可](app/src/main/assets/licenses/lobe-icons.txt)
