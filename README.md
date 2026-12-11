# ChatMe

给自己和朋友用的安卓聊天应用。手机直接连你自己的 DeepSeek 官方接口，或其他 OpenAI 兼容接口。没有账号，也没有额外服务器。

当前版本：GitHub [v1.3](https://github.com/cosgammmmma/ChatMe/releases/tag/v1.3)（1.3.0 / versionCode 4）。安装包使用与 v1.0 / v1.1 / v1.2 相同的调试签名，不上架应用商店；原 v1.0、v1.1、v1.2 保留。

## v1.3 功能

- 添加、更新或删除多个供应商（删除保留历史），要求 HTTPS、隐藏密钥；密钥保存在这台手机里，配置排除系统备份和换机传输，提供密钥不可读时的显式重置入口。
- 官方供应商会自动填接口地址：DeepSeek、Kimi、智谱、阿里云百炼、豆包、MiniMax、阶跃星辰、腾讯混元、OpenAI、Gemini、xAI、Mistral；第三方供应商自己填地址（末尾通常带 `/v1`）。
- 打开应用时刷新已保存供应商的模型列表，刷新失败保留上次缓存；优先显示接口返回的档位，未返回时 DeepSeek 的 flash / v4-pro 显示 none、low、high、max，其他模型显示 default。
- 流式对话、停止生成、切换模型；验证流协议和完成标记，异常中断保留片段并提示失败，失败轮次仍可见但不进入重试上下文。
- 本地保存对话，历史在底部列表可新建和删除。新对话继承当前供应商、模型和档位，不带入旧消息、草稿或附件；命名新建立即保存，右上角快速新建首条消息自动作为标题。已保存对话独立保存选择，失效时提示不自动替换。
- 附件在 IO 协程读取：图片 ≤5 MiB、≤4000 万像素，验证实际 MIME（PNG/JPEG/WebP/GIF）；文本/代码 ≤128 KiB，仅接受 UTF-8（可带 BOM），实际正文随请求发送，不支持的格式与编码明确拒绝。
- **文档附件（v1.3 新增）**：支持文本型 PDF（≤5 MiB、≤100 页）、扫描/混合 PDF 与 DOCX（≤5 MiB）。解析全部在后台 IO 协程运行，带 30 秒超时、ZIP 压缩炸弹/路径穿越/XXE/宏/加密/损坏防护，不执行脚本也不下载外部资源；扫描 PDF 不误报空白文档，支持页码范围选择与三种模式（提取文字 / 离线中英文本地 OCR / 渲染图片发模型）；单文档超 128 Ki 字符提示缩小页码或段落范围，不静默截断、不自动切模型。
- 待发附件最多 4 个、合计 ≤12 MiB；请求包含历史图片，最多 4 张/12 MiB、200 条消息、256 Ki 字符（不是 token 数）。超限或旧图缺失会阻止发送，不静默截断。允许只有附件没有输入文字的发送。
- 待发和历史附件可点击预览，显示读取状态、字节数、页码/段落数、提取结果及不可保留的布局说明。文字模型拒绝图片（含 PDF 图片模式），看图能力未知时确认（含历史图片），不自动换模型。
- 草稿文字和待发附件持久保存，启动恢复最近的非空草稿；流式回复每秒保存检查点，异常退出标为中断。移除待发附件、删除对话和启动残留清理只删除无引用文件。

发给模型的内容会送到你填写的接口。

## 安装

需要 Android 8.0 及以上。从 [v1.3 发布页](https://github.com/cosgammmmma/ChatMe/releases/tag/v1.3) 下载 `ChatMe-v1.3.apk`（含离线中英文 OCR 模型，约 70 MiB），传到手机，允许安装未知来源应用后安装。与原版调试签名一致，可以直接覆盖升级，无需卸载；数据库升级到 v5 后不要直接降级到旧版 APK。

## 自己编译

需要 JDK 21。

```
gradlew.bat :app:assembleDebug
```

调试包在 `app/build/outputs/apk/debug/app-debug.apk`。

v1.3 发布包的本地副本：`dist/ChatMe-v1.3.apk`（原 `dist/ChatMe-v1.0.apk`、`dist/ChatMe-v1.1.apk`、`dist/ChatMe-v1.2.apk` 保留）。数据库仍为 v5，保留 v2 → v3 → v4 → v5 无损迁移链；**不要用旧 APK 降级打开 v5 数据库**。

分阶段记录与验证见：[v1.2v2.md](v1.2v2.md)、[V1.2-AUDIT.md](V1.2-AUDIT.md)、[PHASE1-VERIFICATION.md](PHASE1-VERIFICATION.md)、[PHASE2A-VERIFICATION.md](PHASE2A-VERIFICATION.md)、[PHASE2B-VERIFICATION.md](PHASE2B-VERIFICATION.md)、[PHASE3-VERIFICATION.md](PHASE3-VERIFICATION.md)。

## 暂未完成

回答/代码块复制、历史搜索、Markdown/代码高亮、数学公式、推理过程折叠、图片系统保存导出、编辑问题后重新生成、DOCX / PDF / ZIP 导出与对话备份导入。

强杀瞬间尚未写盘的草稿或检查点之后的回复仍可能丢失；草稿重启恢复后 PDF/DOCX 需重新确认自定义页码范围或模式。GIF 仅静态预览，图片仍整体转 Base64；v1.3 为调试签名发布，尚未完成真实看图/文字接口、低内存真机与发布 APK 覆盖升级验收。
