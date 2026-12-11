package app.chatme.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun PreferencesScreen(appearance: Appearance, onBack: () -> Unit, canAddModel: Boolean,
    onAddModel: () -> Unit, onManageModels: () -> Unit, onCustomStyle: () -> Unit) {
    val dark = appearance.mode.isDark(isSystemInDarkTheme())
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回聊天") }
            Text("设置", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(28.dp))
        SectionTitle(Icons.Outlined.Palette, "界面风格")
        Row(Modifier.fillMaxWidth().selectableGroup().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            UiStyle.entries.forEach { style ->
                StyleCard(style, dark, appearance.style == style, Modifier.weight(1f)) { appearance.selectStyle(style) }
            }
        }
        if (appearance.style == UiStyle.CUSTOM) {
            ModelSettingsLink("编辑自定义风格", Icons.Outlined.Palette, true, onCustomStyle)
        }
        Spacer(Modifier.height(28.dp))
        SectionTitle(Icons.Outlined.Contrast, "显示模式")
        Surface(Modifier.fillMaxWidth().padding(top = 12.dp), shape = MaterialTheme.shapes.medium,
            color = colors.surfaceContainer, border = BorderStroke(1.dp, colors.outlineVariant)) {
            Row(Modifier.selectableGroup().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                DisplayMode.entries.forEach { mode ->
                    val selected = appearance.mode == mode
                    val icon = when (mode) {
                        DisplayMode.SYSTEM -> Icons.Outlined.SettingsBrightness
                        DisplayMode.LIGHT -> Icons.Outlined.LightMode
                        DisplayMode.DARK -> Icons.Outlined.DarkMode
                    }
                    val fill = if (selected) colors.primaryContainer else Color.Transparent
                    val ink = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant
                    Column(Modifier.weight(1f).clip(MaterialTheme.shapes.small).background(fill)
                        .selectable(selected, role = Role.RadioButton) { appearance.selectMode(mode) }
                        .heightIn(min = 58.dp).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Icon(icon, null, Modifier.size(19.dp), tint = ink)
                        Text(mode.label, style = MaterialTheme.typography.labelMedium, color = ink)
                    }
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        SectionTitle(Icons.Outlined.Hub, "模型")
        ModelSettingsLink("已配置模型", Icons.Outlined.Tune, canAddModel, onManageModels)
        ModelSettingsLink("添加模型", Icons.Outlined.Add, canAddModel, onAddModel)
    }
}

@Composable
private fun ModelSettingsLink(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        shape = MaterialTheme.shapes.medium, color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = colors.primary)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun SectionTitle(icon: ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun StyleCard(style: UiStyle, dark: Boolean, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val sample = palette(style, dark)
    val terminal = style == UiStyle.TERMINAL
    val shape = if (terminal) CutCornerShape(8.dp) else RoundedCornerShape(14.dp)
    val bubble = if (terminal) CutCornerShape(3.dp) else RoundedCornerShape(6.dp)
    Surface(modifier.clip(shape).selectable(selected, role = Role.RadioButton, onClick = onClick),
        shape = shape, color = colors.surface, border = BorderStroke(if (selected) 2.dp else 1.dp,
            if (selected) colors.primary else colors.outlineVariant)) {
        Column(Modifier.padding(10.dp)) {
            Column(Modifier.fillMaxWidth().clip(bubble).background(sample.background).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (terminal) Icons.Outlined.Terminal else Icons.Outlined.ChatBubbleOutline, null,
                        Modifier.size(15.dp), tint = sample.primary)
                    Spacer(Modifier.weight(1f))
                    for (swatch in listOf(sample.primary, sample.secondary, sample.tertiary)) {
                        Box(Modifier.padding(start = 3.dp).size(6.dp).background(swatch, CircleShape))
                    }
                }
                HorizontalDivider(color = sample.outlineVariant)
                Box(Modifier.align(Alignment.End).fillMaxWidth(.52f).height(13.dp).background(sample.primaryContainer, bubble))
                Box(Modifier.fillMaxWidth(.74f).height(3.dp).background(sample.onSurfaceVariant.copy(alpha = .65f), bubble))
                Box(Modifier.fillMaxWidth(.46f).height(3.dp).background(sample.onSurfaceVariant.copy(alpha = .4f), bubble))
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(style.label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                RadioButton(selected = selected, onClick = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}
