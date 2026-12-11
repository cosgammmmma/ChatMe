# ChatMe

给自己和朋友用的安卓聊天应用。手机直接连你自己的 DeepSeek 官方接口，或其他 OpenAI 兼容接口。没有账号，也没有额外服务器。

当前版本：GitHub [v1.5](https://github.com/cosgammmmma/ChatMe/releases/tag/v1.5)（1.5.0 / versionCode 6）。安装包使用与 v1.0 / v1.1 / v1.2 / v1.3 / v1.4 相同的调试签名，不上架应用商店；原 v1.0、v1.1、v1.2、v1.3、v1.4 保留。

## v1.5 功能

- 添加、更新或删除多个供应商（删除保留历史），要求 HTTPS、隐藏密钥；密钥保存在这台手机里，配置排除系统备份和换机传输，提供密钥不可读时的显式重置入口。
- 官方供应商会自动填接口地址：DeepSeek、Kimi、智谱、阿里云百炼、豆包、MiniMax、阶跃星辰、腾讯混元、OpenAI、Gemini、xAI、Mistral；第三方供应商自己填地址（末尾通常带 `/v1`）。
- 打开应用时刷新已保存供应商的模型列表，刷新失败保留上次缓存；优先显示接口返回的档位，未返回时 DeepSeek 的 flash / v4-pro 显示 none、low、high、max，其他模型显示 default。
- 流式对话、停止生成、切换模型；验证流协议和完成标记，异常中断保留片段并提示失败，失败轮次仍可见但不进入重试上下文。
- **编辑与分支（v1.5 新增）**：
  - 支持对任意用户问题**编辑并重新生成**、对任意助手回复**重新生成 / 失败重试**，原路径与旧回复完整保留为独立分支，可通过消息顶部 `< 当前/总数 >` 随时切回。
  - Room 无损升级至 v7（`conversations.currentLeafId`，保留 `v2 → v3 → v4 → v5 → v6 → v7` 迁移链）；请求构造、历史附件、重开恢复和分支导出（`currentBranchExport`）均严格沿 `currentLeafId` + `parentId` 路径读取，不再仅依赖 `active` 标记，同一问题的多条回复和不同分支附件互不串入。
  - 支持删除单条消息或其祖先子树（级联删除后代并按确定规则回落当前分支，共享物理文件在仍被其他分支引用时不误删，删除最后引用时自动清理）。
- **聊天展示与管理（v1.4）**：
  - 支持每条消息**回答复制**与每个代码块**复制代码**（精确保留原始缩进与换行）。
  - 历史列表支持**搜索对话标题与活跃消息正文**，命中正文显示匹配片段摘要，自动转义 `%`/`_`/`\` 通配符并过滤异常控制字符。
  - 回复正文支持 **Markdown（标题、列表、引用、GFM 表格、删除线、链接）、18 种语言代码高亮**，以及**行内 `$...$` 与块级 `$$...$$` 原生 Canvas 数学公式渲染**（RaTeX + KaTeX 字体，无 WebView）；HTML/脚本仅作纯文本展示绝不执行，超长代码跳过着色防卡顿，公式失败可读降级为原文。
  - 真实推理内容（`reasoning_content` / `reasoning`）与正文分开存储与折叠展示，纳入 1 秒检查点、停止和中断恢复；接口未返回绝不伪造，也不回传进后续上下文。
  - 持久化图片附件预览支持**保存图片**，通过 Android 系统 SAF 保存入口导出，不再通过 `FileProvider` 开放私有 `filesDir`。
- 本地保存对话，历史在底部列表可新建、搜索和删除。新对话继承当前供应商、模型和档位，不带入旧消息、草稿或附件；命名新建立即保存，右上角快速新建首条消息自动作为标题。已保存对话独立保存选择，失效时提示不自动替换。
- 附件在 IO 协程读取：图片 ≤5 MiB、≤4000 万像素，验证实际 MIME（PNG/JPEG/WebP/GIF）；文本/代码 ≤128 KiB，仅接受 UTF-8（可带 BOM），实际正文随请求发送，不支持的格式与编码明确拒绝。
- **文档附件（v1.3）**：支持文本型 PDF（≤5 MiB、≤100 页）、扫描/混合 PDF 与 DOCX（≤5 MiB）。解析全部在后台 IO 协程运行，带 30 秒超时、ZIP 压缩炸弹/路径穿越/XXE/宏/加密/损坏防护，不执行脚本也不下载外部资源；扫描 PDF 不误报空白文档，支持页码范围选择与三种模式（提取文字 / 离线中英文本地 OCR / 渲染图片发模型）；单文档超 128 Ki 字符提示缩小页码或段落范围，不静默截断、不自动切模型。
- 待发附件最多 4 个、合计 ≤12 MiB；请求包含历史图片，最多 4 张/12 MiB、200 条消息、256 Ki 字符（不是 token 数）。超限或旧图缺失会阻止发送，不静默截断。允许只有附件没有输入文字的发送。
- 待发和历史附件可点击预览，显示读取状态、字节数、页码/段落数、提取结果及不可保留的布局说明。文字模型拒绝图片（含 PDF 图片模式），看图能力未知时确认（含历史图片），不自动换模型。
- 草稿文字和待发附件持久保存，启动恢复最近的非空草稿；流式回复（含真实推理内容）每秒保存检查点，异常退出标为中断。移除待发附件、删除消息/对话和启动残留清理只删除无引用文件。

发给模型的内容会送到你填写的接口。

## 安装

需要 Android 8.0 及以上。从 [v1.5 发布页](https://github.com/cosgammmmma/ChatMe/releases/tag/v1.5) 下载 `ChatMe-v1.5.apk`（含离线中英文 OCR 模型与 RaTeX 数学渲染原生库，约 79 MiB），传到手机，允许安装未知来源应用后安装。与原版调试签名一致，可以直接覆盖升级，无需卸载；数据库升级到 v7 后不要直接降级到旧版 APK。

## 自己编译

需要 JDK 21。

```
gradlew.bat :app:assembleDebug
```

调试包在 `app/build/outputs/apk/debug/app-debug.apk`。

v1.5 发布包的本地副本：`dist/ChatMe-v1.5.apk`（原 `dist/ChatMe-v1.0.apk`、`dist/ChatMe-v1.1.apk`、`dist/ChatMe-v1.2.apk`、`dist/ChatMe-v1.3.apk`、`dist/ChatMe-v1.4.apk` 保留）。数据库为 Room v7，保留 v2 → v3 → v4 → v5 → v6 → v7 无损迁移链；**不要用旧 APK 降级打开 v7 数据库**。

分阶段记录与验证见：[v1.2v2.md](v1.2v2.md)、[V1.2-AUDIT.md](V1.2-AUDIT.md)、[PHASE1-VERIFICATION.md](PHASE1-VERIFICATION.md)、[PHASE2A-VERIFICATION.md](PHASE2A-VERIFICATION.md)、[PHASE2B-VERIFICATION.md](PHASE2B-VERIFICATION.md)、[PHASE3-VERIFICATION.md](PHASE3-VERIFICATION.md)、[PHASE4-VERIFICATION.md](PHASE4-VERIFICATION.md)、[PHASE5-VERIFICATION.md](PHASE5-VERIFICATION.md)。

## 暂未完成

DOCX / PDF / ZIP 用户导出入口与无密钥对话备份导入。

强杀瞬间尚未写盘的草稿或检查点之后的回复仍可能丢失；草稿重启恢复后 PDF/DOCX 需重新确认自定义页码范围或模式。GIF 仅静态预览，图片仍整体转 Base64；v1.5 为调试签名发布，尚未完成真实看图/文字/推理接口、实体手机与发布 APK 覆盖升级验收。
