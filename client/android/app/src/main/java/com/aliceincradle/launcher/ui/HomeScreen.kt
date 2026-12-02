package com.aliceincradle.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.runtime.OverallEnvironmentState

@Composable
fun HomeScreen(
    versionOverview: VersionOverviewState,
    envState: EnvironmentProvisionUiState,
    runtimeState: GameRuntimeUiState,
    onRefreshVersions: () -> Unit,
    onOpenEnvConfig: () -> Unit,
    onRetryEnvironment: () -> Unit,
    onOpenFileManager: () -> Unit,
    onLaunchGame: () -> Unit,
    onApplyUpdate: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showChangelogDialog by remember { mutableStateOf(false) }
    val isGameActive = runtimeState.phase == GameLaunchPhase.PREPARING ||
        runtimeState.phase == GameLaunchPhase.RUNNING
    val isBusy = envState.isProvisioning || envState.isResetting

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("home_screen_container")
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Version Card
            OutlinedCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_version_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.home_version_card_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        IconButton(
                            onClick = onRefreshVersions,
                            modifier = Modifier.testTag("home_version_refresh_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.action_refresh)
                            )
                        }
                    }
                    HorizontalDivider()
                    Text(
                        text = stringResource(R.string.home_ver_game, versionOverview.gameVersion),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.home_ver_wine, versionOverview.wineVersion),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.home_ver_dxvk, versionOverview.dxvkVersion),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.home_ver_fex, versionOverview.fexVersion),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.home_ver_mod, versionOverview.modFrameworkVersion),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            // 2. Environment Status Section
            ElevatedCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("env_readiness_panel")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val statusText = when {
                        envState.isProvisioning -> stringResource(R.string.home_env_initializing)
                        envState.overallState == OverallEnvironmentState.READY -> stringResource(R.string.home_env_ready)
                        envState.overallState == OverallEnvironmentState.FAILED -> stringResource(R.string.home_env_failed)
                        else -> stringResource(R.string.home_env_uninitialized)
                    }
                    val statusColor = when {
                        envState.overallState == OverallEnvironmentState.READY -> Color(0xFF2E7D32)
                        envState.overallState == OverallEnvironmentState.FAILED -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.tertiary
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("env_overall_status_text")
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = onOpenEnvConfig,
                                modifier = Modifier.testTag("home_env_status_config_btn")
                            ) {
                                Text(
                                    text = stringResource(R.string.home_btn_env_config),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            FilledTonalButton(
                                onClick = onRetryEnvironment,
                                enabled = !isBusy,
                                modifier = Modifier.testTag("env_init_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.action_retry),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    if (envState.overallState == OverallEnvironmentState.FAILED && !envState.errorMessage.isNullOrBlank()) {
                        Text(
                            text = envState.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            // 3. Check & Update Section
            OutlinedCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_update_section")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val progressPct = if (envState.isProvisioning) {
                        envState.progressPercent.coerceIn(0, 100)
                    } else {
                        versionOverview.checkProgressPercent.coerceIn(0, 100)
                    }
                    val stageText = when {
                        envState.isProvisioning && envState.currentStageLabel.isNotBlank() -> envState.currentStageLabel
                        versionOverview.isChecking -> stringResource(R.string.home_check_env_progress)
                        else -> stringResource(R.string.home_check_env_progress)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stageText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "$progressPct%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    LinearProgressIndicator(
                        progress = { progressPct / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_check_progress_bar")
                    )

                    Text(
                        text = stringResource(R.string.home_cloud_aicp_version, versionOverview.cloudAicpVersion),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (versionOverview.hasAicpUpdate) {
                        ElevatedCard(
                            colors = CardDefaults.elevatedCardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_update_prompt_card")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.home_update_available,
                                        versionOverview.localAicpVersion,
                                        versionOverview.cloudAicpVersion
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { showChangelogDialog = true },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("home_changelog_btn")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.home_btn_changelog),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Button(
                                        onClick = onApplyUpdate,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("home_apply_update_btn")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.home_btn_update_apply),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 4. Bottom Action Bar (3 Equal-Width Large Buttons)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("home_bottom_action_bar"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onOpenFileManager,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .testTag("home_btn_file_manager")
            ) {
                Text(
                    text = stringResource(R.string.home_btn_file_manager),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FilledTonalButton(
                onClick = onOpenEnvConfig,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .testTag("home_btn_env_config")
            ) {
                Text(
                    text = stringResource(R.string.home_btn_env_config),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = onLaunchGame,
                enabled = !isBusy,
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .testTag("runtime_launch_game_button")
            ) {
                Text(
                    text = if (isGameActive) {
                        stringResource(R.string.home_btn_running)
                    } else {
                        stringResource(R.string.home_btn_launch)
                    },
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    if (showChangelogDialog) {
        AlertDialog(
            onDismissRequest = { showChangelogDialog = false },
            title = { Text(text = stringResource(R.string.home_changelog_title)) },
            text = {
                Text(
                    text = versionOverview.aicpChangelog.ifBlank {
                        stringResource(R.string.home_changelog_default)
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { showChangelogDialog = false }) {
                    Text(text = stringResource(R.string.action_close))
                }
            }
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun HomeScreenPreview() {
    MaterialTheme {
        HomeScreen(
            versionOverview = VersionOverviewState(
                gameVersion = "0.26",
                hasAicpUpdate = true,
                localAicpVersion = "1.0.0a",
                cloudAicpVersion = "1.0.1a"
            ),
            envState = EnvironmentProvisionUiState(overallState = OverallEnvironmentState.READY),
            runtimeState = GameRuntimeUiState(),
            onRefreshVersions = {},
            onOpenEnvConfig = {},
            onRetryEnvironment = {},
            onOpenFileManager = {},
            onLaunchGame = {},
            onApplyUpdate = {}
        )
    }
}
