package app.chatme.ui.settings

import app.chatme.ui.theme.Appearance
import app.chatme.ui.theme.DisplayMode
import app.chatme.ui.theme.RhineRule
import app.chatme.ui.theme.RhineWatermark
import app.chatme.ui.theme.TravelsPlate
import app.chatme.ui.theme.UiStyle
import app.chatme.ui.theme.palette
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SettingsBrightness
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun AppearanceTab(
    appearance: Appearance,
    onCustomStyle: () -> Unit,
    onOpenPrompts: () -> Unit,
) {
    val dark = appearance.mode.isDark(isSystemInDarkTheme())
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        AppearanceSectionTitle(Icons.Outlined.Palette, "界面风格")
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup().padding(top = 12.dp)) {
            val cardWidth = 70.dp * LocalDensity.current.fontScale + 48.dp
            val columns = when {
                maxWidth >= cardWidth * 5 + 40.dp -> 5
                maxWidth >= cardWidth * 2 + 10.dp -> 2
                else -> 1
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                UiStyle.entries.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { style ->
                            StyleCard(style, dark, appearance.style == style, Modifier.weight(1f)) {
                                appearance.selectStyle(style)
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (appearance.style == UiStyle.CUSTOM) {
            AppearanceLink("编辑自定义风格", Icons.Outlined.Palette, onCustomStyle)
        }
        Spacer(Modifier.height(24.dp))
        AppearanceSectionTitle(Icons.Outlined.Contrast, "显示模式")
        Surface(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            shape = MaterialTheme.shapes.medium,
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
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
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(MaterialTheme.shapes.small)
                            .background(fill)
                            .selectable(selected, role = Role.RadioButton) { appearance.selectMode(mode) }
                            .heightIn(min = 58.dp)
                            .padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(icon, null, Modifier.size(19.dp), tint = ink)
                        Text(mode.label, style = MaterialTheme.typography.labelMedium, color = ink)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        AppearanceSectionTitle(Icons.AutoMirrored.Outlined.Notes, "提示词库")
        AppearanceLink("管理 Prompt 提示词库", Icons.AutoMirrored.Outlined.Notes, onOpenPrompts)
    }
}

@Composable
private fun AppearanceSectionTitle(icon: ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun AppearanceLink(label: String, icon: ImageVector, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        shape = MaterialTheme.shapes.medium,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, null, tint = colors.primary)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun StyleCard(
    style: UiStyle,
    dark: Boolean,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sample = palette(style, dark)
    val terminal = style == UiStyle.TERMINAL
    val shape = when (style) {
        UiStyle.TERMINAL -> CutCornerShape(8.dp)
        UiStyle.TRAVELS -> RoundedCornerShape(3.dp)
        UiStyle.RHINE -> RoundedCornerShape(5.dp)
        else -> RoundedCornerShape(14.dp)
    }
    val bubble = if (terminal) CutCornerShape(3.dp) else RoundedCornerShape(6.dp)
    Surface(
        modifier.clip(shape).selectable(selected, role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = colors.surface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant),
    ) {
        Column(Modifier.padding(10.dp)) {
            if (style == UiStyle.TRAVELS) {
                TravelsPlate(sample, blueprint = false, modifier = Modifier.fillMaxWidth().height(75.dp).background(sample.background), miniature = true)
            } else if (style == UiStyle.RHINE) {
                Box(Modifier.fillMaxWidth().height(75.dp).background(sample.background)) {
                    RhineWatermark(Modifier.matchParentSize(), animate = false, miniature = true, colors = sample)
                    RhineRule(Modifier.align(Alignment.BottomCenter))
                }
            } else Column(
                Modifier.fillMaxWidth().clip(bubble).background(sample.background).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (terminal) Icons.Outlined.Terminal else Icons.Outlined.ChatBubbleOutline,
                        null,
                        Modifier.size(15.dp),
                        tint = sample.primary,
                    )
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
