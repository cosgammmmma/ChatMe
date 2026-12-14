# Session 7 · 2C 验收记录

## R5 · M531DA，API 36，2026-12-14

- `adb devices -l` 确认 USB 实机。安装前包列表只有 `app.chatme`；aapt 核对 Debug、测试包及 targetPackage，首次 USB 安装被系统拒绝，用户确认后 `install -r -t` 成功，三包共存。正式版只核对系统包名。
- 在空的开发库以一次性插桩夹具创建 `S7-A/B` 和无密钥回环服务。VM 选择三页 PDF 的第 2 页 TEXT、三段 DOCX 的第 2 段，断言两条 Room 元数据及 `S7-RESTART` 已保存。夹具仅用于本次空库，留在本地 `dist/build/s7-device-fixture.diff`，不随常规套件运行。
- 启动 `app.chatme.coredev/app.chatme.MainActivity`，记录 PID 29372，UI 为 `PDF 提取文字（第 2/3 页`、`DOCX 第 2/3 段`。仅 `am force-stop app.chatme.coredev`，pidof 为空；`am start -W` COLD 793 ms，PID 30323。UIAutomator 重见同一草稿、两附件、模式及范围。
- 首次本地 HTTP 夹具错误假定有 Content-Length，导致断流，界面提示请求失败并恢复原输入。修正夹具读取 chunked，手动再次发送。回环收到 POST /v1/chat/completions，解析末条消息：PDF_ONLY、DOC_ONLY、S7-RESTART 为真，PDF_OUT、PDF_END、DOC_OUT、DOC_END 均假（本地 `dist/build/request7.json`）。等待应答时历史切至 B，点击“其他会话正在生成 · 返回原会话”，A 显示 S7-OK。退出记录仅见 FORCE STOP。已移除本次 reverse 端口，保留开发版合成会话和文件，回环服务已停止。
- 真机隔离测试 3/3：选区及变化、缺失、无元数据和损坏 JSON；缺失草稿附件阻止发送；暂停 OCR 后移除。异常样本在测试目录，不在真实持久库做破坏性注入。真机只验证 TEXT 真实重启，图片模式由插桩覆盖。
