package com.aliceincradle.launcher.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.data.AppLanguage
import com.aliceincradle.launcher.data.AppSettingsSnapshot
import com.aliceincradle.launcher.data.RuntimeBackendPreference
import com.aliceincradle.launcher.data.ThemeMode
import com.aliceincradle.launcher.data.formatFileSize

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettingsSnapshot,
    cacheSizeBytes: Long,
    onBack: () -> Unit,
    onSelectTheme: (ThemeMode) -> Unit,
    onSelectLanguage: (AppLanguage) -> Unit,
    onSelectRuntimeBackend: (RuntimeBackendPreference) -> Unit = {},
    onClearCache: () -> Unit,
    onClearOldLogs: () -> Unit,
    onResetBionicPrefix: () -> Unit = {},
    onToggleDeveloperOptions: (Boolean) -> Unit,
    onRunWineProbe: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("more_subpage_back")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                }
            )
        },
        modifier = modifier.testTag("settings_screen_container")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Basic Settings
            OutlinedCard(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_section_basic),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.settings_dark_mode),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.themeMode == ThemeMode.SYSTEM,
                            onClick = { onSelectTheme(ThemeMode.SYSTEM) },
                            label = { Text(text = stringResource(R.string.settings_theme_system)) },
                            modifier = Modifier.testTag("settings_theme_system")
                        )
                        FilterChip(
                            selected = settings.themeMode == ThemeMode.DARK,
                            onClick = { onSelectTheme(ThemeMode.DARK) },
                            label = { Text(text = stringResource(R.string.settings_theme_dark)) },
                            modifier = Modifier.testTag("settings_theme_dark")
                        )
                        FilterChip(
                            selected = settings.themeMode == ThemeMode.LIGHT,
                            onClick = { onSelectTheme(ThemeMode.LIGHT) },
                            label = { Text(text = stringResource(R.string.settings_theme_light)) },
                            modifier = Modifier.testTag("settings_theme_light")
                        )
                    }

                    HorizontalDivider()

                    Text(
                        text = stringResource(R.string.settings_language),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.language == AppLanguage.ZH_CN,
                            onClick = { onSelectLanguage(AppLanguage.ZH_CN) },
                            label = { Text(text = stringResource(R.string.settings_lang_zh)) },
                            modifier = Modifier.testTag("settings_lang_zh")
                        )
                        FilterChip(
                            selected = settings.language == AppLanguage.EN,
                            onClick = { onSelectLanguage(AppLanguage.EN) },
                            label = { Text(text = stringResource(R.string.settings_lang_en)) },
                            modifier = Modifier.testTag("settings_lang_en")
                        )
                    }

                    HorizontalDivider()

                    Text(
                        text = stringResource(R.string.settings_runtime_backend),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.runtimeBackend == RuntimeBackendPreference.BIONIC_AICR,
                            onClick = { onSelectRuntimeBackend(RuntimeBackendPreference.BIONIC_AICR) },
                            label = { Text(text = stringResource(R.string.settings_runtime_backend_bionic)) },
                            modifier = Modifier.testTag("settings_backend_bionic")
                        )
                        FilterChip(
                            selected = settings.runtimeBackend == RuntimeBackendPreference.PROOT_FEX,
                            onClick = { onSelectRuntimeBackend(RuntimeBackendPreference.PROOT_FEX) },
                            label = { Text(text = stringResource(R.string.settings_runtime_backend_proot)) },
                            modifier = Modifier.testTag("settings_backend_proot")
                        )
                    }
                    Text(
                        text = stringResource(
                            if (settings.runtimeBackend == RuntimeBackendPreference.BIONIC_AICR) {
                                R.string.settings_runtime_backend_desc_bionic
                            } else {
                                R.string.settings_runtime_backend_desc_proot
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 2. Storage Management
            OutlinedCard(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_section_storage),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.settings_cache_size, formatFileSize(cacheSizeBytes)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onClearCache,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_clear_cache_btn")
                        ) {
                            Text(text = stringResource(R.string.settings_clear_cache), maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = onClearOldLogs,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("settings_clear_logs_btn")
                        ) {
                            Text(text = stringResource(R.string.settings_clear_old_logs), maxLines = 1, softWrap = false)
                        }
                    }
                    OutlinedButton(
                        onClick = onResetBionicPrefix,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_reset_bionic_prefix_btn")
                    ) {
                        Text(text = "重置 Bionic 前缀", maxLines = 1, softWrap = false)
                    }
                    Text(
                        text = "仅安全清理 runtime/wineprefix_bionic 容器目录，不会删除已下载的 deps 组件与游戏文件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 3. Advanced (Developer Options)
            OutlinedCard(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_section_advanced),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = stringResource(R.string.settings_dev_options),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = stringResource(R.string.settings_dev_options_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.developerOptionsEnabled,
                            onCheckedChange = onToggleDeveloperOptions,
                            modifier = Modifier.testTag("settings_dev_switch")
                        )
                    }

                    if (settings.developerOptionsEnabled) {
                        HorizontalDivider()
                        Text(
                            text = stringResource(R.string.settings_dev_diag_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "ABI: ${Build.SUPPORTED_ABIS.joinToString(", ")}\n" +
                                "SDK: ${Build.VERSION.SDK_INT} (${Build.MODEL})\n" +
                                "LD_PRELOAD: ${settings.toEffectiveEnvMap()["LD_PRELOAD"] ?: "<disabled>"}\n" +
                                "WINEDLLOVERRIDES: ${settings.toEffectiveEnvMap()["WINEDLLOVERRIDES"] ?: "<default>"}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_dev_diag_panel")
                        )
                        OutlinedButton(
                            onClick = onRunWineProbe,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_dev_probe_btn")
                        ) {
                            Text(text = stringResource(R.string.settings_dev_probe_btn))
                        }
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsScreenPreview() {
    MaterialTheme {
        SettingsScreen(
            settings = AppSettingsSnapshot(developerOptionsEnabled = true),
            cacheSizeBytes = 12_582_912L,
            onBack = {},
            onSelectTheme = {},
            onSelectLanguage = {},
            onClearCache = {},
            onClearOldLogs = {},
            onToggleDeveloperOptions = {},
            onRunWineProbe = {}
        )
    }
}
