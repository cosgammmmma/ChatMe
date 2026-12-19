# ChatMe 当前架构（基线快照）

> 本文描述当前 `chatme_core` 代码结构。即将进行的破坏性重构与目标分层见 [Core 2.0 重构方案](core-2.0-plan.md)。

单进程，一个生产 `AppDb`。`ChatMeApp` 组装依赖，`Root` 接收界面动作。定位具体文件见[功能索引](core-api.md)，涉及持久化见[写点清单](core-write-sites.md)。

```text
:app → :core（纯 JVM 契约、快照、JSON 解析和模板渲染）
  Root → ChatViewModel → ChatRequests → ChatPipeline → ReplyStore → Room
                                     ↘ 生成由 ModelTransport 发出
  ExtensionHost → PluginManager → 注册表 / 本地目录
  消息预览 → 用户确认 → HostModelService → ModelTransport
  ModelTransport 的实现 ProviderAdapter → Api → 模型服务
```

## 目录职责与边界

| 目录 | 放入 | 边界 |
|---|---|---|
| [core](../core/src/main/kotlin/app/chatme/core/) | 多处使用的纯规则、声明和只读数据 | 不依赖 Android、Room、网络或业务实现 |
| [ui](../app/src/main/kotlin/app/chatme/ui/) | 页面、状态投影、用户命令和运行协调 | 页面不直接终写回复，不根据当前页面猜异步结果归属 |
| [data](../app/src/main/kotlin/app/chatme/data/) | Room、事务、写准入、文件、存储和传输适配 | 不反向依赖 UI 或插件；`data → net` 仅限已有白名单 |
| [net](../app/src/main/kotlin/app/chatme/net/) / [secure](../app/src/main/kotlin/app/chatme/secure/) | 协议、受信工具 / 加密凭据 | 不依赖 UI、插件；网络层不反向依赖 data 或 secure |
| [plugins](../app/src/main/kotlin/app/chatme/plugins/) | 模板目录、启停、恢复和注册表 | 插件只依赖所需契约，不互调 |
| [skills](../app/src/main/kotlin/app/chatme/skills/) | 独立技能库和开关 | `SkillFormat` 解析单个 `SKILL.md` |

## 审查一次改动

- 画出从用户动作到落盘或发请求的路径。切换会话、更新扩展、恢复备份后，旧回调在哪里被拒绝？
- 检查持锁区间，网络、工具批准和任务退出不能占用会话锁。确认失败后是重试保存还是新请求。
- 检查密钥只在受信配置和传输端使用，计划、插件、日志和备份中不含密钥。
- 对照 [PackageBoundaryTest](../app/src/test/kotlin/app/chatme/PackageBoundaryTest.kt) 检查新增文件、别名和间接依赖，按[验证矩阵](development-guide.md#验证矩阵)补行为验证。
