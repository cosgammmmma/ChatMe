# 阶段 3：文档附件验证记录

日期：2026-12-11。基于 v1.2（阶段 2B）；本次已按用户要求打包发布为 GitHub **v1.3**（应用版本 `1.3.0` / `versionCode 4`，调试签名，APK：`dist/ChatMe-v1.3.apk`）。本阶段在本地实现并验证文本型 PDF、DOCX、扫描型与混合型 PDF 附件读取、范围选择、本地离线 OCR 及图片发模型模式。**真实供应商接口、实体手机、发布 APK 覆盖升级与正式签名仍未验收。**

## 方案选型对比、版本、体积与限制

| 能力 | 选用方案 | 版本 / 许可证 | 体积与依赖影响 | 对比与弃用说明 | 已知限制 |
| --- | --- | --- | --- | --- | --- |
| PDF 文字提取 | `com.tom-roush:pdfbox-android` | `2.0.27.0` / Apache-2.0 | AAR ~3.1 MB（含传递 BouncyCastle `1.72` ~10.5 MB） | 成熟且专为 Android 移植，无需手写 PDF 解析器；启动时调用 `PDFBoxResourceLoader.init` | 分栏、复杂公式与版式不保留；加密/禁提取 PDF 明确拒绝；限制 ≤100 页、单文件 ≤5 MiB |
| PDF 页面渲染 | Android 原生 `android.graphics.pdf.PdfRenderer` | Android SDK 21+（项目 `minSdk 26`） | 0 新增依赖 | 原生支持、维护稳定，直接输出 `Bitmap` 用于预览、本地 OCR 与图片发模型 | 仅支持未加密 PDF；导出图片缩放至最长边 1600 px PNG，单张仍受 ≤5 MiB 校验 |
| 本地离线 OCR | `com.google.mlkit:text-recognition-chinese` | `16.0.1` / Google Android SDK 许可 | 显著增大调试 APK（含 4 架构 `libmlkit_google_ocr_pipeline.so` 与中文离线模型） | 相比云端 OCR 无需额外账号/网络，且不把文档上传给第三方；中英文离线实测在 API 37 模拟器可用 | 调试全量 APK 从 `18.55 MB` 增至 **`69.49 MiB`（72,867,787 字节）**；后续发布可按 ABI 分包减重；每次 OCR 限 ≤8 页，不保留表格/公式排版 |
| DOCX 正文提取 | 平台原生 `ZipInputStream` + `SAXParserFactory`（OOXML `word/document.xml`） | Android / JDK 标准库 | 0 新增依赖 | **实测弃用 `org.zwobble.mammoth:mammoth:1.13.0`（BSD-2-Clause，0.24 MB）**：桌面 JVM 可过，但在 Android API 37 模拟器实测抛 `SAXNotRecognizedException: http://apache.org/xml/features/disallow-doctype-decl`（上游已知问题 `mwilliamson/java-mammoth#42`，Android 写死 Harmony `SAXParserFactoryImpl`）。Apache POI / docx4j 面向桌面 JVM（StAX/AWT/JAXB）、体积大且 Android 移植维护差，均未采用 | 仅读取正文段落与表格单元格文字（表格行按 `｜` 拼接）；不保留表格网格/合并、字体、页眉页脚、公式排版；嵌入图片、批注/脚注、外部链接只做明确提示，不提取图片、不下载外部资源；拒绝旧版 `.doc`、含宏 `.docm`/`vbaProject.bin` 和加密 OLE2 文档 |

## 本次交付与安全边界

- **解析与隔离**：全部解析、页面渲染和本地 OCR 均在 `Dispatchers.IO` 协程执行，不阻塞主线程；支持协程取消，带 30 秒解析超时保护（`DOC_PARSE_TIMEOUT_MS`）。
- **防恶意文档**：
  - DOCX 先做流式 ZIP 校验：拒绝非法/穿越路径（`..`、绝对路径、盘符、空字符）、拒绝宏文件（`word/vbaProject.bin` / `.vba`）、拒绝旧版 `.doc` / 加密 OLE2 文件、拒绝 XML `<!DOCTYPE` / `<!ENTITY` 声明（支持 UTF-8 与 UTF-16 BOM 预检）并禁止 SAX `resolveEntity` / DTD 回调、限制最多 512 条目、单条目展开 ≤8 MiB、总展开 ≤20 MiB（防压缩炸弹）；不下载 `.rels` 中的任何 `External` 外部资源。
  - PDF 校验 `%PDF-` 文件头、≤5 MiB、≤100 页；加密或禁止提取权限明确报错；不执行 PDF 脚本/动作或加载外部资源。
- **扫描 PDF 与三种模式**：
  - 区分**提取文字**（`PdfMode.TEXT`）、**本地 OCR**（`PdfMode.OCR`）与**图片发模型**（`PdfMode.IMAGES`）。
  - 逐页检测文字层与图像/绘制内容；无文字层的扫描页绝不误报为空白文档，明确提示页码并引导用户选择“本地 OCR”或“图片发模型”及页码范围。
  - 混合 PDF 分别标注有文字页与扫描页，允许先提取文字或对指定扫描页执行 OCR / 图片发送。
  - 图片发模型复用阶段 2B 看图能力与 4 张 / 12 MiB 上限：文字模型（`vision = NO`）明确拒绝且**绝不自动切换模型**；能力未知（`UNKNOWN`）需用户确认；切换回其他模式、移除附件或删除会话时自动清理未引用的渲染 PNG。
- **超长不静默截断**：
  - 单文档提取正文超过 `128 × 1024` 字符时不截断，直接阻断发送并提示用户点击附件缩小页码/段落范围（支持 `1-3`、`1,3-5` 与中文标点）。
  - 总请求字符/消息条数继续由 `validateRequest` 守护，不静默裁切历史。
- **数据库兼容**：未变更 Room v5 结构，保持 `v2 → v3 → v4 → v5` 无损迁移链；发送 `PdfMode.IMAGES` 时按原文件与已渲染页面图片分别写入 `attachments` 表，支持历史查看、后续多轮重发及删会话清理。

## 自动测试与构建结果

全量验证命令：

```powershell
.\gradlew.bat :core:test :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:lintDebug :app:assembleDebug --no-daemon
```

结果：`BUILD SUCCESSFUL`，**72 个自动测试全部通过，0 失败 / 0 跳过**；设备为 `Medium_Phone_API_37.0` 模拟器（Android 17 / API 37）。

| 测试组 | 条数 | 新增 / 回归覆盖 |
| --- | ---: | --- |
| core `CoreTest` | 4 | 原有能力、导出、响应校验回归 |
| app `ProviderInputTest` | 1 | 配置输入校验回归 |
| app `ApiTest` | 8 | SSE、MIME、取消与超时回归 |
| app `AttachmentContentTest` | 3 | UTF-8/BOM 原文、非白名单拒绝、历史限额回归 |
| app `ChatLogicTest` | 4 | 消息去重、失效模型、历史图片回归 |
| app `DocumentParserTest`（新增） | 4 | 页码/段落范围解析（含中文标点）、含表格/图片/外部链接 DOCX 提取与不可保留排版提示、超长 DOCX 要求缩小范围不截断、损坏/加密 OLE2/含宏/XXE/路径穿越/超条目/压缩炸弹/纯图 DOCX 拒绝 |
| Android `MigrationTest` | 3 | v2 → v5、v3 → v4、v4 → v5 无损迁移回归 |
| Android `Phase2DataTest` | 8 | 数据持久化、草稿与检查点恢复回归 |
| Android `PickedTest` | 5 | 附件复制、MIME、超时取消与清理回归 |
| Android `ChatViewModelTest` | 27 | 阶段 1–2B 全量会话与附件闭环回归 |
| Android `DocumentIntegrationTest`（新增） | 5 | 文本型 PDF 提取/页码子集/超限阻断不截断、扫描 PDF 不误报空白 + **真实离线 ML Kit 中英文 OCR** + 图片导出校验、混合 PDF 分页识别与单页 OCR、损坏/加密/超 100 页 PDF 拒绝与非主线程取消、`ChatViewModel` 端到端 DOCX 发送 + 扫描 PDF 阻断 + 文字模型禁发图片不换模型 + 切模式清理渲染图 + 未知能力确认后 Base64 发送 + 删除会话清理 |

Lint：**0 错误、18 警告**（11 条 GradleDependency、3 条 TrustAllX509TrustManager 来自依赖/测试扫描检查、1 条 ObsoleteSdkInt、2 条 UnusedResources、1 条 UseOfNonLambdaOffsetOverload），未关闭任何规则。

调试 APK 大小：`dist/ChatMe-v1.3.apk` = **72,867,787 字节（69.49 MiB）**；APK SHA-256：`4c96871c1a4aa03231b2abbc18185cbfd4f8733d95a29bc938998d81d6bca416`；签名证书与 `v1.1` / `v1.2` 一致（SHA-256：`062dd68f982a2aa61962c628723cbf9f39f837345d66b4482e08b6b0b913fce7`）。在 `Medium_Phone_API_37.0` 模拟器执行 `adb install -r` 与冷启动检查通过（`Status: ok`，`TotalTime: 2230 ms`，无 `AndroidRuntime` 报错）。

## 尚未验收与已知限制

- **真实供应商接口（文字与看图）尚未验收**：端到端发送由 HTTPS MockWebServer 覆盖，尚无真实 API 密钥验证生产供应商对长文档文本与多页渲染图的实际兼容性。
- **实体手机与真实办公样本库尚未验收**：当前自动化和安装冷启动均在 API 37 模拟器完成；复杂真实 Word（批注、脚注、复杂文本框、修订嵌套）和复杂扫描 PDF（低清晰度、倾斜、竖排）的识别质量需真机实测。
- **包体增大**：打包 4 ABI 的离线 ML Kit 中文 OCR 使通用调试包约 69.78 MiB；发布前建议开启 ABI 分包（APK splits / AAB）以控制单机下载体积。
- **草稿重建时的模式持久化**：进程被杀重启后，待发 PDF/DOCX 文件保留在草稿中，但用户之前临时输入的自定义页码范围或 `PdfMode` 会回到初始检测状态，发送前需重新点开附件确认范围/模式（不会静默发送或丢失文件）。
