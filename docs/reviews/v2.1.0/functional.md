# v2.1.0 功能审查 · 通过

2026-12-14，基线 `5c1bbd9`，候选 `ecd59c2`。Medium Phone API 37，Android 17，emulator-5584，x86_64 支持 ARM64 转译。使用本地模拟接口，无外部付费请求。

- Debug：AndroidJUnitRunner 82/82，73.09 秒。新增 Phase4IntegrationTest 验证 HTTP 500 后重试、仅发送确认文本、用量、变更会话/分支和禁用插件取消、拒绝过期追加。已有聊天流式、分支、附件、备份、导出、插件恢复测试通过。
- 在 2.0.2 R8 导入 translate.json，建立 hello 对话、seed210 草稿和备份；经候选 Debug 覆盖到候选签名 R8，消息、插件、模型和草稿保留。
- 选 hello → 翻译为简体中文 → 用 AI 处理 → 更换模型 translator。确认前服务仅有原聊天请求。确认后停止并重试，两次均只有一条 user 消息，含翻译指令与 hello，max_tokens=2048。模拟返回「你好」，手动追加后草稿为 `seed210\n\n你好`。禁用全部插件再发送，普通模型 local202 返回 ACK。卸载重装 R8，系统文件选择器恢复 2.0.2 备份成功。
- Debug SHA-256 `777ecaa6e2e4079f6e86256b7103d54142040581e18ba3a4ea1feb44f27e2b10`，ARM64 R8 `fe3f0b638fbc709aefda6c9c1768903bfbda568345313993b4c825d1f16d5fd3`。R8 调试证书 SHA-256 `062dd68f982a2aa61962c628723cbf9f39f837345d66b4482e08b6b0b913fce7`，同上版。
