package com.aliceincradle.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aliceincradle.launcher.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class LogLevelFilter {
    ALL,
    INFO,
    DEBUG,
    WARN,
    ERROR
}

data class ParsedLogEntry(
    val raw: String,
    val level: LogLevelFilter,
    val isNormalExit: Boolean = false,
    val isCrashExit: Boolean = false
)

internal object LogLineParser {
    const val MAX_VISIBLE_LOG_LINES = 3000

    fun parseAndFilter(
        rawLines: List<String>,
        query: String,
        levelFilter: LogLevelFilter
    ): List<ParsedLogEntry> {
        val trimmed = if (rawLines.size > MAX_VISIBLE_LOG_LINES) {
            rawLines.subList(rawLines.size - MAX_VISIBLE_LOG_LINES, rawLines.size)
        } else {
            rawLines
        }
        val cleanQuery = query.trim()
        val result = ArrayList<ParsedLogEntry>(trimmed.size)
        for (line in trimmed) {
            if (cleanQuery.isNotEmpty() && !line.contains(cleanQuery, ignoreCase = true)) {
                continue
            }
            val parsed = parseLine(line)
            if (levelFilter != LogLevelFilter.ALL && parsed.level != levelFilter && !parsed.isNormalExit && !parsed.isCrashExit) {
                continue
            }
            result.add(parsed)
        }
        return result
    }

    fun parseLine(line: String): ParsedLogEntry {
        val isNormalExit = line.contains("exitCode=0", ignoreCase = true) ||
            line.contains("[Exit 0]", ignoreCase = true) ||
            line.contains("1---Exit---1", ignoreCase = true)
        val isCrashExit = (!isNormalExit && (
            line.contains("exitCode=", ignoreCase = true) ||
                line.contains("[ERR][CRASH]", ignoreCase = true) ||
                line.contains("1---CRASH---1", ignoreCase = true) ||
                line.contains("segfault", ignoreCase = true)
            ))
        val level = when {
            isCrashExit ||
                line.startsWith("[ERR", ignoreCase = true) ||
                line.startsWith("[ERROR", ignoreCase = true) ||
                line.contains(":err:", ignoreCase = true) -> LogLevelFilter.ERROR
            line.startsWith("[WARN", ignoreCase = true) ||
                line.contains(":warn:", ignoreCase = true) -> LogLevelFilter.WARN
            line.startsWith("[DEBUG", ignoreCase = true) ||
                line.startsWith("[ENV]", ignoreCase = true) ||
                line.startsWith("[LAUNCH]", ignoreCase = true) ||
                line.startsWith("[PROBE]", ignoreCase = true) -> LogLevelFilter.DEBUG
            else -> LogLevelFilter.INFO
        }
        return ParsedLogEntry(
            raw = line,
            level = level,
            isNormalExit = isNormalExit,
            isCrashExit = isCrashExit
        )
    }
}

@Composable
fun LogScreen(
    rawLogs: List<String>,
    autoScrollEnabled: Boolean,
    onToggleAutoScroll: (Boolean) -> Unit,
    onExportLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var moreMenuExpanded by remember { mutableStateOf(false) }
    var levelMenuExpanded by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedLevel by remember { mutableStateOf(LogLevelFilter.ALL) }

    // Guardrail #2: Heavy log parsing & filtering runs strictly on Dispatchers.Default off main thread.
    val parsedEntries by produceState<List<ParsedLogEntry>>(
        initialValue = emptyList(),
        key1 = rawLogs,
        key2 = searchQuery,
        key3 = selectedLevel
    ) {
        value = withContext(Dispatchers.Default) {
            LogLineParser.parseAndFilter(rawLogs, searchQuery, selectedLevel)
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(parsedEntries.size, autoScrollEnabled) {
        if (autoScrollEnabled && parsedEntries.isNotEmpty()) {
            listState.scrollToItem(parsedEntries.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("log_screen_container")
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 1. Top Toolbar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                OutlinedButton(
                    onClick = { moreMenuExpanded = true },
                    modifier = Modifier.testTag("log_more_menu_btn")
                ) {
                    Text(
                        text = stringResource(R.string.log_more_actions),
                        maxLines = 1,
                        softWrap = false
                    )
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null
                    )
                }
                DropdownMenu(
                    expanded = moreMenuExpanded,
                    onDismissRequest = { moreMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(text = stringResource(R.string.log_auto_scroll))
                                Switch(
                                    checked = autoScrollEnabled,
                                    onCheckedChange = { checked -> onToggleAutoScroll(checked) }
                                )
                            }
                        },
                        onClick = { onToggleAutoScroll(!autoScrollEnabled) }
                    )
                    DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.log_export)) },
                        onClick = {
                            moreMenuExpanded = false
                            onExportLogs()
                        }
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onClearLogs,
                    modifier = Modifier.testTag("log_clear_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.log_clear)
                    )
                }
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("log_settings_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = stringResource(R.string.action_settings)
                    )
                }
                IconButton(
                    onClick = { showSearchBar = !showSearchBar },
                    modifier = Modifier.testTag("log_search_toggle_btn")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = stringResource(R.string.action_search)
                    )
                }
            }
        }

        // 2. Filter Bar (Search + Level Dropdown)
        if (showSearchBar) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    placeholder = { Text(text = stringResource(R.string.log_search_hint)) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("log_search_input")
                )
                Box {
                    OutlinedButton(
                        onClick = { levelMenuExpanded = true },
                        modifier = Modifier.testTag("log_level_filter_btn")
                    ) {
                        Text(
                            text = levelFilterLabel(selectedLevel),
                            maxLines = 1,
                            softWrap = false
                        )
                        Icon(imageVector = Icons.Filled.ArrowDropDown, contentDescription = null)
                    }
                    DropdownMenu(
                        expanded = levelMenuExpanded,
                        onDismissRequest = { levelMenuExpanded = false }
                    ) {
                        LogLevelFilter.entries.forEach { lvl ->
                            DropdownMenuItem(
                                text = { Text(text = levelFilterLabel(lvl)) },
                                onClick = {
                                    selectedLevel = lvl
                                    levelMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        // 3. Monospace Highlighted Log Body (capped at 3000 lines)
        Surface(
            color = Color(0xFF121417),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("log_list_surface")
        ) {
            if (parsedEntries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.log_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF9AA0A6)
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(8.dp)
                        .testTag("log_lazy_column"),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    itemsIndexed(
                        items = parsedEntries,
                        key = { index, item -> "${index}_${item.raw.hashCode()}" }
                    ) { _, entry ->
                        LogEntryRow(entry = entry)
                    }
                }
            }
        }
    }
}

@Composable
private fun LogEntryRow(entry: ParsedLogEntry) {
    val bgColor = when {
        entry.isCrashExit -> Color(0xFF6B1111)
        else -> Color.Transparent
    }
    val textColor = when {
        entry.isNormalExit -> Color(0xFF69F0AE)
        entry.isCrashExit -> Color(0xFFFFCDD2)
        entry.level == LogLevelFilter.ERROR -> Color(0xFFFF6E6E)
        entry.level == LogLevelFilter.WARN -> Color(0xFFFFD54F)
        entry.level == LogLevelFilter.DEBUG -> Color(0xFF9AA0A6)
        else -> Color(0xFFECEFF1)
    }
    val displayText = when {
        entry.isNormalExit -> "${entry.raw}\n${stringResource(R.string.log_exit_normal)}"
        entry.isCrashExit -> "${entry.raw}\n${stringResource(R.string.log_exit_crash, 1)}"
        else -> entry.raw
    }
    Text(
        text = displayText,
        color = textColor,
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = if (entry.isNormalExit || entry.isCrashExit) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor, RoundedCornerShape(4.dp))
            .padding(horizontal = 4.dp, vertical = 2.dp)
    )
}

@Composable
private fun levelFilterLabel(filter: LogLevelFilter): String = when (filter) {
    LogLevelFilter.ALL -> stringResource(R.string.log_level_all)
    LogLevelFilter.INFO -> stringResource(R.string.log_level_info)
    LogLevelFilter.DEBUG -> stringResource(R.string.log_level_debug)
    LogLevelFilter.WARN -> stringResource(R.string.log_level_warn)
    LogLevelFilter.ERROR -> stringResource(R.string.log_level_error)
}

@Preview(showBackground = true)
@Composable
private fun LogScreenPreview() {
    MaterialTheme {
        LogScreen(
            rawLogs = listOf(
                "[INFO] Wine runtime ready",
                "[DEBUG] FEX_TSOENABLED=1",
                "[WARN] FEX_ROOTFS skipped",
                "[ERR] sample error line",
                "[EXIT] exitCode=0"
            ),
            autoScrollEnabled = true,
            onToggleAutoScroll = {},
            onExportLogs = {},
            onClearLogs = {},
            onOpenSettings = {}
        )
    }
}
