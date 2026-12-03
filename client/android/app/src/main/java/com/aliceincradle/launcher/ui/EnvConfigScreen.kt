package com.aliceincradle.launcher.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.data.AppSettingsSnapshot
import com.aliceincradle.launcher.data.EnvVarEntry
import com.aliceincradle.launcher.data.EnvVarValidationResult
import com.aliceincradle.launcher.data.RuntimeBackendPreference
import com.aliceincradle.launcher.data.SettingsManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnvConfigScreen(
    settings: AppSettingsSnapshot,
    onBack: () -> Unit,
    onPutEnvVar: (String, String) -> EnvVarValidationResult,
    onRemoveEnvVar: (String) -> EnvVarValidationResult,
    onRestoreDefaults: () -> Unit,
    onToggleDxvkHud: (Boolean) -> Unit,
    onToggleAudioDriver: (Boolean) -> Unit,
    @Suppress("UNUSED_PARAMETER")
    onToggleNoExecHack: (Boolean) -> Unit = {},
    onSelectRuntimeBackend: (RuntimeBackendPreference) -> Unit = {},
    onRebuildWinePrefix: () -> Unit,
    onFullResetEnvironment: () -> Unit,
    modifier: Modifier = Modifier
) {
    var envExpanded by remember { mutableStateOf(true) }
    var togglesExpanded by remember { mutableStateOf(true) }
    var containerExpanded by remember { mutableStateOf(true) }
    var dangerExpanded by remember { mutableStateOf(true) }

    var editingEntry by remember { mutableStateOf<EnvVarEntry?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showRebuildConfirm by remember { mutableStateOf(false) }
    var showFullResetConfirm by remember { mutableStateOf(false) }

    val envEntries = remember(settings) { settings.toDisplayEnvEntries() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.env_config_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("env_config_back_btn")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                }
            )
        },
        modifier = modifier.testTag("env_config_screen")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Environment Variable Manager
            CollapsibleSectionCard(
                title = stringResource(R.string.env_section_vars),
                expanded = envExpanded,
                onToggle = { envExpanded = !envExpanded }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { showAddDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("env_add_var_btn")
                    ) {
                        Icon(imageVector = Icons.Filled.Add, contentDescription = null)
                        Text(text = stringResource(R.string.env_btn_add_var), maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = onRestoreDefaults,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("env_restore_defaults_btn")
                    ) {
                        Text(
                            text = stringResource(R.string.env_btn_restore_defaults),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                HorizontalDivider()

                envEntries.forEach { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = entry.key,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (entry.isProtected) {
                                    Text(
                                        text = stringResource(R.string.env_protected_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            Text(
                                text = "= ${entry.value}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!entry.isProtected) {
                            Row {
                                IconButton(
                                    onClick = { editingEntry = entry },
                                    modifier = Modifier.testTag("env_edit_${entry.key}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Edit,
                                        contentDescription = stringResource(R.string.action_edit)
                                    )
                                }
                                IconButton(
                                    onClick = { onRemoveEnvVar(entry.key) },
                                    modifier = Modifier.testTag("env_delete_${entry.key}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = stringResource(R.string.action_delete),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }

            // 2. Quick Toggles
            CollapsibleSectionCard(
                title = stringResource(R.string.env_section_toggles),
                expanded = togglesExpanded,
                onToggle = { togglesExpanded = !togglesExpanded }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.settings_runtime_backend),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.runtimeBackend == RuntimeBackendPreference.BIONIC_AICR,
                            onClick = { onSelectRuntimeBackend(RuntimeBackendPreference.BIONIC_AICR) },
                            label = { Text(text = stringResource(R.string.settings_runtime_backend_bionic)) },
                            modifier = Modifier.testTag("env_backend_bionic")
                        )
                        FilterChip(
                            selected = settings.runtimeBackend == RuntimeBackendPreference.PROOT_FEX,
                            onClick = { onSelectRuntimeBackend(RuntimeBackendPreference.PROOT_FEX) },
                            label = { Text(text = stringResource(R.string.settings_runtime_backend_proot)) },
                            modifier = Modifier.testTag("env_backend_proot")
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
                HorizontalDivider()
                ToggleRow(
                    title = stringResource(R.string.env_toggle_dxvk_hud),
                    description = stringResource(R.string.env_toggle_dxvk_hud_desc),
                    checked = settings.showDxvkHud,
                    onCheckedChange = onToggleDxvkHud,
                    tag = "env_toggle_dxvk_hud"
                )
                HorizontalDivider()
                ToggleRow(
                    title = stringResource(R.string.env_toggle_audio),
                    description = stringResource(R.string.env_toggle_audio_desc),
                    checked = settings.enableAudioDriver,
                    onCheckedChange = onToggleAudioDriver,
                    tag = "env_toggle_audio"
                )
            }

            // 3. Wine Container Operations
            CollapsibleSectionCard(
                title = stringResource(R.string.env_section_wine_container),
                expanded = containerExpanded,
                onToggle = { containerExpanded = !containerExpanded }
            ) {
                OutlinedButton(
                    onClick = { showRebuildConfirm = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("env_rebuild_prefix_btn")
                ) {
                    Text(text = stringResource(R.string.env_btn_rebuild_prefix))
                }
            }

            // 4. Danger Zone
            CollapsibleSectionCard(
                title = stringResource(R.string.env_section_danger),
                expanded = dangerExpanded,
                onToggle = { dangerExpanded = !dangerExpanded },
                isDanger = true
            ) {
                Button(
                    onClick = { showFullResetConfirm = true },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("env_reset_button")
                ) {
                    Text(text = stringResource(R.string.env_btn_full_reset))
                }
            }
        }
    }

    if (showAddDialog) {
        EnvVarEditorDialog(
            initialKey = "",
            initialValue = "",
            isKeyEditable = true,
            onConfirm = { k, v ->
                val res = onPutEnvVar(k, v)
                if (res is EnvVarValidationResult.Valid) {
                    showAddDialog = false
                }
                res
            },
            onDismiss = { showAddDialog = false }
        )
    }

    val currentEdit = editingEntry
    if (currentEdit != null) {
        EnvVarEditorDialog(
            initialKey = currentEdit.key,
            initialValue = currentEdit.value,
            isKeyEditable = false,
            onConfirm = { k, v ->
                val res = onPutEnvVar(k, v)
                if (res is EnvVarValidationResult.Valid) {
                    editingEntry = null
                }
                res
            },
            onDismiss = { editingEntry = null }
        )
    }

    if (showRebuildConfirm) {
        AlertDialog(
            onDismissRequest = { showRebuildConfirm = false },
            title = { Text(text = stringResource(R.string.env_dialog_rebuild_title)) },
            text = { Text(text = stringResource(R.string.env_dialog_rebuild_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showRebuildConfirm = false
                        onRebuildWinePrefix()
                    }
                ) {
                    Text(text = stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRebuildConfirm = false }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showFullResetConfirm) {
        AlertDialog(
            onDismissRequest = { showFullResetConfirm = false },
            title = { Text(text = stringResource(R.string.env_dialog_reset_title)) },
            text = { Text(text = stringResource(R.string.env_dialog_reset_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showFullResetConfirm = false
                        onFullResetEnvironment()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("env_reset_confirm_button")
                ) {
                    Text(text = stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showFullResetConfirm = false }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun CollapsibleSectionCard(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    isDanger: Boolean = false,
    content: @Composable () -> Unit
) {
    OutlinedCard(
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isDanger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}

@Composable
private fun EnvVarEditorDialog(
    initialKey: String,
    initialValue: String,
    isKeyEditable: Boolean,
    onConfirm: (String, String) -> EnvVarValidationResult,
    onDismiss: () -> Unit
) {
    var keyDraft by remember { mutableStateOf(initialKey) }
    var valueDraft by remember { mutableStateOf(initialValue) }
    var errorCode by remember { mutableStateOf<String?>(null) }

    val errorText = when (errorCode) {
        SettingsManager.ERR_EMPTY_KEY -> stringResource(R.string.env_err_empty_key)
        SettingsManager.ERR_WHITESPACE_KEY -> stringResource(R.string.env_err_whitespace_key)
        SettingsManager.ERR_INVALID_KEY_CHARS -> stringResource(R.string.env_err_invalid_chars)
        SettingsManager.ERR_PROTECTED_KEY -> stringResource(R.string.env_err_protected_key)
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (isKeyEditable) {
                    stringResource(R.string.env_dialog_add_title)
                } else {
                    stringResource(R.string.env_dialog_edit_title)
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = keyDraft,
                    onValueChange = {
                        keyDraft = it
                        errorCode = null
                    },
                    enabled = isKeyEditable,
                    singleLine = true,
                    label = { Text(text = stringResource(R.string.env_dialog_key_label)) },
                    isError = errorText != null,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = valueDraft,
                    onValueChange = { valueDraft = it },
                    singleLine = true,
                    label = { Text(text = stringResource(R.string.env_dialog_value_label)) },
                    modifier = Modifier.fillMaxWidth()
                )
                if (errorText != null) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val result = onConfirm(keyDraft, valueDraft)
                    if (result is EnvVarValidationResult.Invalid) {
                        errorCode = result.errorCode
                    }
                }
            ) {
                Text(text = stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.action_cancel))
            }
        }
    )
}

@Preview(showBackground = true)
@Composable
private fun EnvConfigScreenPreview() {
    MaterialTheme {
        EnvConfigScreen(
            settings = AppSettingsSnapshot(),
            onBack = {},
            onPutEnvVar = { _, _ -> EnvVarValidationResult.Valid },
            onRemoveEnvVar = { EnvVarValidationResult.Valid },
            onRestoreDefaults = {},
            onToggleDxvkHud = {},
            onToggleAudioDriver = {},
            onToggleNoExecHack = {},
            onRebuildWinePrefix = {},
            onFullResetEnvironment = {}
        )
    }
}
