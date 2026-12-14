# Session 7 · 2C 验收记录

## R5 · M531DA，API 36，2026-12-14

- `adb devices -l` 确认 USB 实机。安装前包列表只有 `app.chatme`；aapt 核对 Debug、测试包及 targetPackage，首次 USB 安装被系统拒绝，用户确认后 `install -r -t` 成功，三包共存。正式版只核对系统包名。
- 在空的开发库以一次性插桩夹具创建 `S7-A/B` 和无密钥回环服务。VM 选择三页 PDF 的第 2 页 TEXT、三段 DOCX 的第 2 段，断言两条 Room 元数据及 `S7-RESTART` 已保存。夹具仅用于本次空库，留在本地 `dist/build/s7-device-fixture.diff`，不随常规套件运行。
- 启动 `app.chatme.coredev/app.chatme.MainActivity`，记录 PID 29372，UI 为 `PDF 提取文字（第 2/3 页`、`DOCX 第 2/3 段`。仅 `am force-stop app.chatme.coredev`，pidof 为空；`am start -W` COLD 793 ms，PID 30323。UIAutomator 重见同一草稿、两附件、模式及范围。
- 首次本地 HTTP 夹具错误假定有 Content-Length，导致断流，界面提示请求失败并恢复原输入。修正夹具读取 chunked，手动再次发送。回环收到 POST /v1/chat/completions，解析末条消息：PDF_ONLY、DOC_ONLY、S7-RESTART 为真，PDF_OUT、PDF_END、DOC_OUT、DOC_END 均假（本地 `dist/build/request7.json`）。等待应答时历史切至 B，点击“其他会话正在生成 · 返回原会话”，A 显示 S7-OK。退出记录仅见 FORCE STOP。已移除本次 reverse 端口，保留开发版合成会话和文件，回环服务已停止。
- 真机隔离测试 3/3：选区及变化、缺失、无元数据和损坏 JSON；缺失草稿附件阻止发送；暂停 OCR 后移除。异常样本在测试目录，不在真实持久库做破坏性注入。真机只验证 TEXT 真实重启，图片模式由插桩覆盖。

## 最终复验 · 生产代码 db400ff

- R1 双窗口切回旧缓存为空而库中为 latest；R2 未保存回复未拦截恢复；R3 检查点前切回缺正文、重复重试误报失效。分别以同库投影、恢复排他、实时行及锁内身份校验修复。R4 暂停 OCR 时验证草稿提交及移除不复活；R6 补缩略图读保护、发起时取票和停止目标捕获。
- R6 SQLite 触发器拒绝 UPDATE 后恢复未被拒绝；首次 INSERT 失败后切换丢失原 sessionKey。修复后两条故障路径及重试通过。中间版一律拒绝未完成保存的切换，导致 missingModelOrNetworkFailureDoesNotLoseInput 超时（全套 1/103 失败），改为等待保存任务后复核，不改超时。早期 Release Lint 的 SuspiciousIndentation 已改缩进。
- 离线执行 `:core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease --rerun-tasks`，130/130 执行，3m15s。XML：Core 18/18、App 86/86，错误、失败、跳过均零。R8、资源裁剪成功；Release Lint 0 错误、9 警告、1 信息。
- 只读 API 37 emulator-5580：安装匹配 Debug/Test，无过滤 Runner 10 类 `OK (103 tests)`，35.239s。M531DA API 36 同一对包覆盖后定向 `OK (14 tests)`，11.282s：文档全类、两条草稿故障、正常切换与 401、双 VM 输入、恢复、检查点和工具授权。冷启动 796ms，S7-A、两个附件、S7-OK 仍在；退出记录仅 FORCE STOP 和 PACKAGE UPDATED。上述真实选区发送发生在 R6 前，最终包未重复创建持久草稿。定向数不加入 207。日志在本机 `dist/build/s7-last{,-runner,-phone}.log`。
- 2.2.1 (17)，Room 13。SHA-256：Debug `888dc0af18a460a9bbf6af5bb6d02062e0b21d5e4007866ab1e2289625a27802`；AndroidTest `d92db536575543cb03cdd8451b1986c5e35a037e8050f3a94339ee82cf063cbe`；unsigned Release `50a3efa63b0c6a6da9389dc279d9f464298e8edd94a21877517787b20a98cf3a`；Debug 证书 `062dd68f982a2aa61962c628723cbf9f39f837345d66b4482e08b6b0b913fce7`。
- 暂不放行：未在暂停 DOCX 解析时同步证明另一会话停止和终写可完成，未逐一回放跨恢复代次的旧 Compose 回调；不能由独立测试通过推导全部交错安全。
