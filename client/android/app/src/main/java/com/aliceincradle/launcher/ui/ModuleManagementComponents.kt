package com.aliceincradle.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.ComponentItemState
import com.aliceincradle.launcher.capability.ComponentStatus
import com.aliceincradle.launcher.capability.ComponentsUiState
import com.aliceincradle.launcher.capability.ModuleStatus

/** Settings card driven entirely by [com.aliceincradle.launcher.capability.CapabilityRegistry] metadata. */
@Composable
fun ModuleManagementCard(modifier: Modifier = Modifier) {
    val modules by AppCapabilities.registry.statuses.collectAsState()
    val edition by AppCapabilities.editionName.collectAsState()
    val manager = AppCapabilities.componentManager
    val components = manager?.state?.collectAsState()?.value ?: ComponentsUiState()
    ModuleManagementContent(
        editionName = edition,
        modules = modules,
        components = components,
        onToggleModule = { id, enabled -> AppCapabilities.registry.setEnabled(id, enabled) },
        onRefresh = { manager?.requestRefresh() },
        onInstall = { manager?.requestInstall(it) },
        onUninstall = { manager?.requestUninstall(it) },
        modifier = modifier
    )
}

@Composable
fun ModuleManagementContent(
    editionName: String,
    modules: List<ModuleStatus>,
    components: ComponentsUiState,
    onToggleModule: (String, Boolean) -> Unit,
    onRefresh: () -> Unit,
    onInstall: (String) -> Unit,
    onUninstall: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    ElevatedCard(modifier = modifier.fillMaxWidth().testTag("settings_card_modules")) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "模块与组件管理",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (editionName.isNotBlank()) {
                Text(
                    text = "当前版本形态：$editionName",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("settings_modules_edition")
                )
            }
            modules.forEach { module ->
                Row(
                    modifier = Modifier.fillMaxWidth().testTag("module_row_${module.id}"),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = module.displayName, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = module.description + if (!module.available) "（当前不可用）" else "",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = module.enabled,
                        onCheckedChange = { onToggleModule(module.id, it) },
                        modifier = Modifier.testTag("module_switch_${module.id}")
                    )
                }
            }
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = "可更新组件", style = MaterialTheme.typography.titleSmall)
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !components.isRefreshing,
                    modifier = Modifier.testTag("settings_components_refresh")
                ) {
                    Text(text = if (components.isRefreshing) "获取中…" else "检查更新")
                }
            }
            components.message?.let { Text(text = it, style = MaterialTheme.typography.bodySmall) }
            components.items.forEach { item ->
                ComponentRow(item, onInstall, onUninstall)
            }
        }
    }
}

@Composable
private fun ComponentRow(
    item: ComponentItemState,
    onInstall: (String) -> Unit,
    onUninstall: (String) -> Unit
) {
    val d = item.descriptor
    Row(
        modifier = Modifier.fillMaxWidth().testTag("component_row_${d.id}"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = "${d.displayName}  v${d.version}", style = MaterialTheme.typography.bodyLarge)
            val statusText = when (item.status) {
                ComponentStatus.AVAILABLE -> d.description.ifBlank { "可安装" }
                ComponentStatus.DOWNLOADING -> "下载并校验中…"
                ComponentStatus.INSTALLED -> "已安装 v${item.installedVersion}"
                ComponentStatus.FAILED -> "失败：${item.errorMessage.orEmpty()}"
            }
            Text(text = statusText, style = MaterialTheme.typography.bodySmall)
        }
        when (item.status) {
            ComponentStatus.INSTALLED -> OutlinedButton(onClick = { onUninstall(d.id) }) { Text("卸载") }
            ComponentStatus.DOWNLOADING -> Unit
            else -> OutlinedButton(
                onClick = { onInstall(d.id) },
                enabled = d.enabled
            ) { Text(if (item.status == ComponentStatus.FAILED) "重试" else "安装") }
        }
    }
}
