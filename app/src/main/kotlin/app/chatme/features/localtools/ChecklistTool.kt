package app.chatme.features.localtools

import app.chatme.core.ChecklistArtifactItem
import app.chatme.core.ChecklistArtifactStore
import app.chatme.core.ChecklistArtifactUpsertRequest
import app.chatme.core.Json
import app.chatme.core.LocalChecklistEngine
import app.chatme.core.RiskLevel
import app.chatme.capability.LocalTool
import app.chatme.capability.PreparedTool
import app.chatme.capability.ToolDefinition

internal val checklistTool: LocalTool = LocalTool(
    ToolDefinition(
        id = "local.checklist",
        name = "organize_checklist",
        label = "清单整理",
        description = "纯本地整理待办草稿或清单：自动去重、识别已完成与优先级/时间线索，并输出结构化结果与可复制 Markdown 清单（不写入外部系统）。",
        schema = """{"type":"object","properties":{"title":{"type":"string"},"items":{"type":"array","items":{"type":"string"}},"raw_text":{"type":"string"},"sort_by":{"type":"string","enum":["priority","original"]}}}""",
        riskLevel = RiskLevel.SAFE_LOCAL,
    ),
) { args ->
    val prepared = LocalChecklistEngine.prepare(args)
    PreparedTool(prepared.preview) { prepared.execute() }
}

private val upsertChecklistDefinition = ToolDefinition(
    id = "local.checklist.upsert",
    name = "upsert_checklist",
    label = "更新待办清单卡片",
    description = "在当前会话中创建或原地更新可勾选的待办清单卡片（保留用户已勾选状态并递增版本号；支持结构化 items 或 raw_text 自动去重与优先级/时间提取，并区分 required 与 extra）。",
    schema = """{"type":"object","properties":{"artifact_id":{"type":"string"},"title":{"type":"string"},"replace_all":{"type":"boolean"},"raw_text":{"type":"string"},"sort_by":{"type":"string","enum":["priority","original"]},"items":{"type":"array","items":{"type":"object","properties":{"text":{"type":"string"},"done":{"type":"boolean"},"category":{"type":"string","enum":["required","extra"]},"priority":{"type":"string","enum":["high","normal","low"]},"due":{"type":"string"}},"required":["text"]}}},"required":["title"]}""",
    riskLevel = RiskLevel.SAFE_LOCAL,
    defaultEnabled = true,
    readOnly = false,
)

internal fun upsertChecklistTool(store: ChecklistArtifactStore): LocalTool = LocalTool(upsertChecklistDefinition) { args ->
    val allowed = setOf("artifact_id", "title", "items", "replace_all", "raw_text", "sort_by")
    require(args.map.keys.all { it in allowed }) { "upsert_checklist 包含未知参数" }
    val artifactId = (args.map["artifact_id"] as? Json.Str)?.value?.trim()?.takeIf { it.isNotEmpty() }
        ?: ChecklistArtifactUpsertRequest.DEFAULT_ARTIFACT_ID
    val title = (args.map["title"] as? Json.Str)?.value?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw IllegalArgumentException("title 不能为空")
    val replaceAll = (args.map["replace_all"] as? Json.Bool)?.value ?: false
    val sortBy = (args.map["sort_by"] as? Json.Str)?.value?.trim()?.lowercase() ?: "priority"
    val rawItems = args.map["items"]
    val rawText = args.map["raw_text"]
    require(rawItems == null || rawText == null) { "items 与 raw_text 不能同时提供" }
    val parsedItems = when {
        rawItems != null -> {
            val arr = rawItems as? Json.Arr ?: throw IllegalArgumentException("items 必须为数组")
            arr.items.mapIndexed { idx, node ->
                when (node) {
                    is Json.Str -> {
                        val text = node.value.trim()
                        require(text.isNotEmpty()) { "清单项文本不能为空" }
                        ChecklistArtifactItem(id = "item-${idx + 1}", text = text)
                    }
                    is Json.Obj -> {
                        val text = (node.map["text"] as? Json.Str)?.value?.trim()
                            ?: throw IllegalArgumentException("清单项缺少 text")
                        require(text.isNotEmpty()) { "清单项文本不能为空" }
                        val done = (node.map["done"] as? Json.Bool)?.value ?: false
                        val category = (node.map["category"] as? Json.Str)?.value?.trim()?.lowercase()
                            ?: ChecklistArtifactItem.CATEGORY_REQUIRED
                        val priority = (node.map["priority"] as? Json.Str)?.value?.trim()?.lowercase() ?: "normal"
                        val due = (node.map["due"] as? Json.Str)?.value?.trim()?.takeIf { it.isNotEmpty() }?.take(40)
                        ChecklistArtifactItem(
                            id = "item-${idx + 1}",
                            text = text.take(ChecklistArtifactItem.MAX_ITEM_TEXT_CHARS),
                            done = done,
                            category = category,
                            priority = priority,
                            due = due,
                        )
                    }
                    else -> throw IllegalArgumentException("items 中的每一项必须为字符串或对象")
                }
            }
        }
        rawText != null -> {
            val text = (rawText as? Json.Str)?.value ?: throw IllegalArgumentException("raw_text 必须为字符串")
            LocalChecklistEngine.parseRawText(text, sortBy).mapIndexed { idx, item ->
                ChecklistArtifactItem(
                    id = "item-${idx + 1}",
                    text = item.text.take(ChecklistArtifactItem.MAX_ITEM_TEXT_CHARS),
                    done = item.done,
                    category = ChecklistArtifactItem.CATEGORY_REQUIRED,
                    priority = item.priority,
                    due = item.due?.take(40),
                )
            }
        }
        else -> throw IllegalArgumentException("items 或 raw_text 至少提供一个")
    }
    val request = ChecklistArtifactUpsertRequest(
        artifactId = artifactId,
        title = title,
        items = parsedItems,
        replaceAll = replaceAll,
    )
    PreparedTool("更新清单卡片：$title（${parsedItems.size} 项）") {
        val saved = store.upsert(request)
        val safeTitle = saved.title.replace("\\", "\\\\").replace("\"", "\\\"")
        val safeId = saved.artifactId.replace("\\", "\\\\").replace("\"", "\\\"")
        """{"artifact_id":"$safeId","title":"$safeTitle","version":${saved.version},"total":${saved.payload.items.size},"done":${saved.payload.doneCount}}"""
    }
}
