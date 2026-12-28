package app.chatme.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.chatme.data.ModelEntity
import app.chatme.data.ProviderEntity

@Composable
@NonRestartableComposable
internal fun RouteCasesEditor(
    providers: List<ProviderEntity>,
    usableModels: List<ModelEntity>,
    casesState: MutableState<List<EditableRouteCase>>,
    busyState: MutableState<Boolean>,
    defaultCase: (Int) -> EditableRouteCase,
) {
    var cases by casesState
    var busy by busyState

    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("路由情况（共 ${cases.size} 个）", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        TextButton(
            enabled = !busy,
            onClick = { cases = cases + defaultCase(cases.size) },
        ) {
            Icon(Icons.Default.Add, null, Modifier.size(16.dp))
            Spacer(Modifier.width(2.dp))
            Text("添加情况")
        }
    }

    cases.forEachIndexed { index, item ->
        RouteCaseEditorCard(
            index = index,
            total = cases.size,
            item = item,
            providers = providers,
            usableModels = usableModels,
            enabled = !busy,
            onChange = { updated ->
                cases = cases.mapIndexed { i, old -> if (i == index) updated else old }
            },
            onMoveUp = {
                if (index > 0) {
                    val copy = cases.toMutableList()
                    val moved = copy.removeAt(index)
                    copy.add(index - 1, moved)
                    cases = copy
                }
            },
            onMoveDown = {
                if (index < cases.lastIndex) {
                    val copy = cases.toMutableList()
                    val moved = copy.removeAt(index)
                    copy.add(index + 1, moved)
                    cases = copy
                }
            },
            onRemove = {
                if (cases.size > 1) {
                    cases = cases.filterIndexed { i, _ -> i != index }
                }
            },
        )
    }
}
