package com.aliceincradle.launcher.ui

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
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.data.AboutPageState
import com.aliceincradle.launcher.data.UpdateCheckPhase

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    aboutState: AboutPageState,
    versionOverview: VersionOverviewState,
    onBack: () -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.about_title)) },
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
        modifier = modifier.testTag("about_screen_container")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Version Comparison Table
            OutlinedCard(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("about_version_table_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.about_version_table_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    VersionTableRow(
                        col1 = stringResource(R.string.about_col_component),
                        col2 = stringResource(R.string.about_col_local),
                        col3 = stringResource(R.string.about_col_cloud),
                        isHeader = true
                    )
                    HorizontalDivider()
                    VersionTableRow(
                        col1 = "AICP",
                        col2 = versionOverview.localAicpVersion,
                        col3 = versionOverview.cloudAicpVersion
                    )
                    VersionTableRow(
                        col1 = "Wine",
                        col2 = versionOverview.wineVersion,
                        col3 = versionOverview.wineVersion
                    )
                    VersionTableRow(
                        col1 = "DXVK",
                        col2 = versionOverview.dxvkVersion,
                        col3 = versionOverview.dxvkVersion
                    )

                    val updateNote = when (aboutState.updateState.phase) {
                        UpdateCheckPhase.CHECKING -> stringResource(R.string.about_update_checking)
                        UpdateCheckPhase.UP_TO_DATE -> stringResource(R.string.about_update_latest)
                        else -> aboutState.updateState.errorMessage ?: aboutState.updateState.summary
                    }
                    if (!updateNote.isNullOrBlank()) {
                        Text(
                            text = updateNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Button(
                        onClick = onCheckUpdate,
                        enabled = aboutState.updateState.phase != UpdateCheckPhase.CHECKING,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("about_check_update_btn")
                    ) {
                        Text(text = stringResource(R.string.action_check_update))
                    }
                }
            }

            // 2. Disclaimer
            OutlinedCard(
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.about_disclaimer_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.about_disclaimer_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 3. GitHub Open-Source Links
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
                    Text(
                        text = stringResource(R.string.about_github_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    val aiclUrl = aboutState.config.repository.repoUrl
                        .takeIf { it.isNotBlank() }
                        ?: "https://github.com/hazure/AICLauncher"
                    val aicpUrl = "https://github.com/hazure/AICP"

                    OutlinedButton(
                        onClick = { onOpenUrl(aiclUrl) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("about_github_aicl_btn")
                    ) {
                        Text(
                            text = stringResource(R.string.about_github_aicl),
                            modifier = Modifier.weight(1f)
                        )
                        Icon(imageVector = Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
                    }
                    OutlinedButton(
                        onClick = { onOpenUrl(aicpUrl) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("about_github_aicp_btn")
                    ) {
                        Text(
                            text = stringResource(R.string.about_github_aicp),
                            modifier = Modifier.weight(1f)
                        )
                        Icon(imageVector = Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionTableRow(
    col1: String,
    col2: String,
    col3: String,
    isHeader: Boolean = false
) {
    val weight = if (isHeader) FontWeight.SemiBold else FontWeight.Normal
    val style = if (isHeader) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = col1, style = style, fontWeight = weight, modifier = Modifier.weight(1f))
        Text(text = col2, style = style, fontWeight = weight, modifier = Modifier.weight(1f))
        Text(text = col3, style = style, fontWeight = weight, modifier = Modifier.weight(1f))
    }
}

@Preview(showBackground = true)
@Composable
private fun AboutScreenPreview() {
    MaterialTheme {
        AboutScreen(
            aboutState = AboutPageState(),
            versionOverview = VersionOverviewState(),
            onBack = {},
            onCheckUpdate = {},
            onOpenUrl = {}
        )
    }
}
