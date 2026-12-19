# ChatMe 当前架构

单进程，一个生产 `AppDb`。`ChatMeApp` 组装依赖，`Root` 接收界面动作。开发时先找[现有功能入口](core-api.md)，涉及持久化再查[写入点](core-write-sites.md)。

```text
:app → :core（纯 JVM 契约、快照、JSON 解析和模板渲染）
  Root → ChatViewModel → ChatRequests → ChatPipeline → ReplyStore → Room
                                     ↘ 生成由 ModelTransport 发出
  ExtensionHost → PluginManager → 注册表 / 本地目录
  消息预览 → 用户确认 → HostModelService → ModelTransport
  ModelTransport 的实现 ProviderAdapter → Api → 模型服务
```

## 代码放在哪里

| 目录 | 放入 | 边界 |
|---|---|---|
| [core](../core/src/main/kotlin/app/chatme/core/) | 多处使用的纯规则、声明和只读数据 | 不依赖 Android、Room、网络或业务实现 |
| [ui](../app/src/main/kotlin/app/chatme/ui/) | 页面、状态投影、用户命令和运行协调 | 页面不直接终写回复，不根据当前页面猜异步结果归属 |
| [data](../app/src/main/kotlin/app/chatme/data/) | Room、事务、写准入、文件、存储和传输适配 | 不反向依赖 UI 或插件；`data → net` 仅限已有白名单 |
| [net](../app/src/main/kotlin/app/chatme/net/) / [secure](../app/src/main/kotlin/app/chatme/secure/) | 协议、受信工具 / 加密凭据 | 两者不依赖 UI、插件；网络层不反向依赖 data 或 secure |
| [plugins](../app/src/main/kotlin/app/chatme/plugins/) | 模板目录、启停、恢复和注册表 | 插件只依赖所需契约，不互调；外部只接受声明式 JSON |
| [skills](../app/src/main/kotlin/app/chatme/skills/) | 独立技能库和开关 | `SkillFormat` 解析单个 `SKILL.md`，宿主按选择组装请求；不执行脚本，不授予工具权限 |

## 判断是否要改核心

1. **已有路径能表达**：同类工具只加实现与注册，文本操作只写 JSON，显示优化在渲染处改。可选项全关时，聊天、设置和默认阅读仍应可用。
2. **单个功能缺实现**：沿现有接口增加独立文件或包，复用服务。新增供应商须覆盖认证、列表、流、工具协议和设置，不靠模板实现。
3. **共享契约确有缺口**：写清哪个输入、权限或一致性要求无法表达；列出调用者、数据归属、失败与撤销、升级和验证。先写能复现差异的测试。涉及产品取舍先确认。

## 审查一次改动

- 画出从用户动作到落盘或发请求的路径。切换会话、更新插件、恢复备份后，旧回调在哪里被拒绝？
- 检查持锁区间，网络、工具批准和任务退出不能占用会话锁。确认失败后是重试保存还是新请求。
- 检查密钥只在受信配置和传输端使用。计划、插件、日志和备份中不含密钥。模板 AI 和聊天共用传输，但发送内容不同。
- 对照 [PackageBoundaryTest](../app/src/test/kotlin/app/chatme/PackageBoundaryTest.kt) 人工检查新增文件、别名和间接依赖。按[矩阵](development-guide.md#验证矩阵)补行为验证。

## 11. 迁移路线与验收

历史报告引用的 §11 见[原始验收门禁](architecture-history.md#11-迁移路线与验收)。当前发布步骤见[设备验收](development-guide.md#设备回归性能对照与发布验收)。
