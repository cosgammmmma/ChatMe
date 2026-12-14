# Core 1.0 · 2C 验收记录

## Session 7.1 · 2026-12-14 · `b7e607a` → `54a38fa`

起点 `chatme_core` 无用户改动、领先上游 15。下文的旧结果按各自修复前实测，不把后加的测试称作原提交自带。入口对应关系见[写入点清单](core-write-sites.md)。

### R4：暂停的是真实 DOCX 解析

`57abaaa` 在 `inspectDocx` 完成 `scanDocxZip` 后、提取 XML 段落前加入实例注入的空同步点。`ChatViewModelTest.pausedDocx*` 用两个 VM、同一内存 Room、私有测试目录、三段 DOCX、TLS MockWebServer。先走 attach 正常解析登记，再让 A 配置第 2 段，`scanned` 通知后等待 `resume`；未放行时仍持原件读者资格，不持会话写锁。不改 30 秒解析上限。

1. B 改草稿，等会话写屏障后从 Room 读到 `independent`；发送首轮，服务器收到请求但不答，查运行归属 B 和 `streaming`。按本次 run 停止并 join，按 replyId 查 `stopped`、active 为空。第二轮真实 SSE 返回 `ok` 和 `[DONE]`，join 后四行状态依次为 `complete/stopped/complete/complete`，末回复正文正确，active、unsaved 为空，sending=false，B 无附件，总请求恰为 2。此时 A 还在解析中。
2. 分别移除原件、删除 A、另一窗口改选第 3 段、另一窗口恢复再改选第 3 段。检查放行前 `importing=true`、闸未开、源文件存在，删除/移除无附件行，保留时唯一路径和 `draftDocument` 对应新配置；后三条网络请求为 0。放行等 A 结束，比较完整附件行、A 存在性、空消息、待发列表或第 3 段和文件。无复活、无迟到覆盖。读者导致暂留的无引用原件由下次启动孤儿扫描处理，不宣称立即物理删除。
3. 原逻辑首次 4/4 通过（`s71-old-r4.log`），未发现需改动的解析业务逻辑。`emulator-5582` 连续 10 轮 4/4，共 40/40。

### R2/R6：恢复前取回调，恢复后再执行

`RestorePageTest` 用 Debug 独有、未导出的 ComponentActivity 挂载生产 Compose，向页面提供独立 AppDb 和同库 VM。取真实语义树 `SetText/OnClick`；表单刻意保持可执行，防止仅因离开组合取消协程而误判通过。恢复经 `ChatViewModel.restoreBackup → previewRestore/applyRestore`，主记录标题 before → after，等待新代次与 VM 重载；对未改变值的表单同样要求拒绝。所有网络均回环。

| 交错与旧结果 | 修复及最终断言 |
|---|---|
| 先预览，再用独立 Room 事务暂停数据库，点击真实档位按钮让 VM 登记写者，随后请求恢复 | 忙时明确拒绝、代次仍为 0；释放事务后库中 high，再恢复成功。阻塞事务自身没有登记 Admission 写者。 |
| 旧输入框 `SetText` 在恢复后把 Room 的 `local draft` 改成 `late`（`s71-pages2.log`）。`key(epoch)` 不撤销传给控件的 VM 方法引用 | `568b33a` 在页面→VM 同步交接按原代次短登记，等待草稿保存的切换也复查。旧输入及档位不再改库；新控件成功写 `fresh/high`。 |
| 全局提示、参数、默认值、模型隐藏、路由、服务保存、刷新、Prompt 开关。默认值过期写被拒绝，但只捕获 SQLException，未捕获 IllegalStateException 令进程退出（`s71-old-forms.log`） | `54a38fa` 显示错误且保留取消语义。表单旧提交有拒绝提示，按固定导出时间比较恢复集合、请求 0，重建后验证实际写入；Prompt 对照启停行。刷新另测已发请求：收到 GET 暂扣响应，恢复成功再返回两个模型，库仍一个；新刷新后两个，共两请求。 |
| 插件第一笔在途请求已能拒绝迟到用量；但值不变时重放原 `ActionPreview` 成功，`invoke` 重新取了新票（`s71-old-plugin.log`） | `476eeaa` 预览来源绑定 `restoreEpoch`。独立稳定投影排除页面取消干扰：迟到响应不写、旧确认不再发请求、旧追加失效；新预览正常写入用量，共两次请求。 |
| 文件选择器前后两次点击，保留不同 requestCode；先向真实 Registry 分发旧 `RESULT_OK`，再分发新结果 | 旧结果不启动导入，新结果经文件契约、FileProvider 和真实复制，库仅一个引用、文件正文 `selected`。使用测试 Registry 截获 launch，未操作系统文件管理器。 |
| 隔离库触发器拒绝终写，捕获真实重试按钮，恢复被未落盘回复阻止，Room 仍 streaming | 移除触发器，本地重试保存原终态；明确选择备份覆盖同 ID，回放旧重试后整行仍为备份内容，无 unsaved、网络总计一次。 |

首次页面夹具遗漏 appearance 初始化，修正夹具后才测得旧草稿覆盖。默认值异常前已加入页面交接修复，默认值仍走原有表单准入。最终 `emulator-5580` 连续 10 轮，每轮 13 个页面测试、插件和跨恢复 DOCX，150/150；与 R4 共享一条，不累计进全量。日志 `dist/build/s71-repeat-{r4,r2}-1..10.log`。没有增加既有超时、减少测试或改动原断言。

### 回归与设备

- `--offline --continue :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease --rerun-tasks`，5m43s，130/130 执行。JUnit XML：18/18 + 86/86，失败、错误、跳过各 0。Release R8 和资源裁剪成功，Lint XML 0 错误 / 9 警告 / 1 信息。2.2.1 (17)，Room 13。
- 全量含密钥重置，专用空白只读 API 37 `emulator-5582`（启动时未安装开发版）使用最终双包，无过滤 Runner `OK (121 tests)`，11 类、79.137s。与 JVM 合计 **225/225**，比起点新增 18 项。日志 `dist/build/s71-full.log`、`s71-full-runner.log`。
- 最终 SHA-256：Debug `70b19724f04407101dda7f74a3402a7669944c65c033339ae0e0039235713e50`；AndroidTest `38d72ac02e0653d586a42f2b66b9e7222af7647391d1aae759a1afdf6efc0032`；unsigned Release `31d1f54e1b779aed5a6a091b505c24201f67fb6fb6445a6f159219b9d399eabf`。重复组使用同提交增量构建，完整重建后的双包用于全量及真机。

- M531DA API 36（`L78DUKWS9X6X4HBQ`）：aapt 核对开发包、测试包及 targetPackage 后 `install -r -t`，设备两份 base.apk SHA-256 均匹配。前两轮停在首个 Activity，第二次解锁仍被 MIUIOP(10021) 拒绝，手动停止开发版后 Runner 报 Process crashed，均不计通过。用户临时允许后台弹出界面后，原样重跑 4 个 DOCX、插件和全部 13 个页面测试，**18/18**，169.567s，见 `s71-phone{,-unlocked,-allowed}.log`。未清除开发数据，不在持久库注入故障。

**结论：2C 正式关闭，2D 准入，等待用户决定。** 只覆盖当前单进程、同一 AppDb 的生产接线；不保证绕过入口的 DAO、跨进程写或进程死亡前尚未落盘的内容。各类表单取代表性真实写回调，删除/重置等同门变体和图片选择器按源码反查，未逐按钮穷举。插件目录修订及统一模型端口不在本轮范围。

## Session 7 · 历史记录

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
