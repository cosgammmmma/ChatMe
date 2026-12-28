package app.chatme.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun AdvancedToolsAndSkillsTab(
    tools: List<app.chatme.capability.ToolSettingField>,
    enabledTools: Set<String>,
    toolToggleEnabled: Boolean,
    onToggleTool: (String) -> Unit,
    onSkills: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("内置工具开关", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(
            "纯本地只读工具与公网 HTTPS 网页抓取默认自动协作；需要排查或限制模型调用时可在此单独关闭。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (tools.isEmpty()) {
            Text("当前未加载内置工具列表。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            ToolSettingsFields(tools, enabledTools, toolToggleEnabled, onToggleTool)
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        Text("技能中心（SKILL.md 与示例库）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(
            "内置场景技能默认按需自动挂载，无需在聊天页手动勾选。如需编写自定义 SKILL.md、启停内置技能或浏览示例库，请进入技能中心。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onSkills) { Text("打开技能中心") }
    }
}
