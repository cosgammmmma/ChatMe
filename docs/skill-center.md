# Skill 技能中心（基线说明）

> **过渡提示**：本文记录当前 1.0 版本的手动选择机制。在 [Core 2.0 重构方案](core-2.0-plan.md) 的 L1 阶段中，内置 Skill 将改为**独立指令槽 + 按意图自动挂载**，无需普通用户手动勾选。

技能是一份可以在聊天时使用的 Markdown 任务说明，日常分发只需要单个 `SKILL.md`。可在「设置 → 插件 → Skill 技能中心」管理文件或关闭整个功能。

## 当前基线（1.0）用法

[技能中心](screenshots/skill-center.png) · [技能详情](screenshots/skill-details.png) · [聊天选择器](screenshots/skill-picker.png)

1. 在技能中心预览并导入或新建 `SKILL.md`，打开技能开关。
2. 在详情页点「测试技能」可独立预览并试用（不带旧对话、附件或工具）。
3. 在聊天框上方点 Skill 手动勾选，默认仅下一次生效，也可设为「在本对话持续使用」。

## `SKILL.md` 最小格式

```markdown
---
name: reading-notes
description: 阅读文章时，按论点、证据和疑问整理笔记。
---

提取文章中的核心论点和支撑它的原文证据。
将自己的推测和作者主张分开。未提供原文时先请用户补充。
最后列出一个值得继续研究的问题。
```

- 仅支持 UTF-8 单文件，连同头信息最多 64 KiB，最多 100 份。
- 名称为 1–64 个小写英文字母、数字或单个连字符分词；描述 1–1024 个 UTF-16 单元；正文不能为空。
- 每次最多选 4 项，正文合计最多 64 KiB。不加载 ZIP、脚本或外部链接资源，文件内字段不授予本地工具权限。

## 开发与验证

- 核心解析与存储：`SkillFormat` → `skills/SkillManager` → `SkillAccess` / `SkillSelection`。
- 测试：`SkillFormatTest`、`SkillManagerTest`、`SkillSelectionTest`、`PackageBoundaryTest` 及 Android `SkillIntegrationTest`。
