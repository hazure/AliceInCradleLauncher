package com.aliceincradle.launcher.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import com.aliceincradle.launcher.bridge.DownloadCoordinator
import com.aliceincradle.launcher.bridge.GameSourceResolver
import com.aliceincradle.launcher.bridge.ResolveOutcome
import com.aliceincradle.launcher.bridge.ShortCodeCacheStore
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.ComponentLayoutDescriptor
import com.aliceincradle.launcher.capability.ComponentRoom
import com.aliceincradle.launcher.capability.ComponentRoomManager
import com.aliceincradle.launcher.capability.RoomLoadOutcome
import com.aliceincradle.launcher.capability.RoomScanSummary
import com.aliceincradle.launcher.capability.StoragePathProvider as CapabilityStoragePathProvider
import com.aliceincradle.launcher.data.AboutConfig
import com.aliceincradle.launcher.data.AboutConfigRepository
import com.aliceincradle.launcher.data.AboutPageState
import com.aliceincradle.launcher.data.AiclSettingsManager
import com.aliceincradle.launcher.data.AiclSettingsSnapshot
import com.aliceincradle.launcher.data.AiclThemeMode
import com.aliceincradle.launcher.data.AppUpdateChecker
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogChannel
import com.aliceincradle.launcher.data.CatalogOriginType
import com.aliceincradle.launcher.data.CatalogSourceType
import com.aliceincradle.launcher.data.DownloadCatalogFilter
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.data.DownloadContentStatus
import com.aliceincradle.launcher.data.DownloadFilterState
import com.aliceincradle.launcher.data.DownloadPageState
import com.aliceincradle.launcher.data.DownloadProgressListener
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.DownloadRequest
import com.aliceincradle.launcher.data.DownloadSourceChannel
import com.aliceincradle.launcher.data.RemoteCatalogFetcher
import com.aliceincradle.launcher.data.SharedPrefsUpdateChannelStore
import com.aliceincradle.launcher.data.UninstallDialogState
import com.aliceincradle.launcher.data.UpdateChannelStore
import com.aliceincradle.launcher.data.UpdateCheckPhase
import com.aliceincradle.launcher.data.UpdateCheckState
import com.aliceincradle.launcher.data.formatFileSize
import com.aliceincradle.launcher.display.GameCrashLogStore
import com.aliceincradle.launcher.display.GameDisplayActivity
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.logging.LogExportHelper
import com.aliceincradle.launcher.logging.RotatingFileLogSink
import com.aliceincradle.launcher.runtime.Box64WineRuntimeBackend
import com.aliceincradle.launcher.runtime.CatalogInstallRouter
import com.aliceincradle.launcher.runtime.CatalogSourceRouter
import com.aliceincradle.launcher.runtime.DiscoveredGameCandidate
import com.aliceincradle.launcher.runtime.GameInstallScanner
import com.aliceincradle.launcher.runtime.GameRuntimeBackendRegistry
import com.aliceincradle.launcher.runtime.GameScanResult
import com.aliceincradle.launcher.runtime.InstalledGameInstance
import com.aliceincradle.launcher.runtime.LaunchTargetConfig
import com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor
import com.aliceincradle.launcher.runtime.RuntimeFilePermissions
import com.aliceincradle.launcher.runtime.RuntimeLaunchRequest
import com.aliceincradle.launcher.runtime.SafeUninstallManager
import com.aliceincradle.launcher.runtime.SafeUninstallResult
import com.aliceincradle.launcher.runtime.SourceDownloadStrategy
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

enum class MainTab(val label: String) {
    HOME("主页"),
    DOWNLOAD("下载"),
    MORE("更多")
}

enum class MoreDestination {
    MENU,
    SETTINGS,
    ABOUT
}

enum class SecondaryDestination {
    SETTINGS,
    ABOUT
}

enum class GameLaunchPhase {
    IDLE,
    LAUNCHING,
    RUNNING,
    STOPPING,
    FAILED
}

data class UiSnackbarEvent(
    val token: Long = 0L,
    val message: String = ""
)

data class UiPopupDialogState(
    val title: String,
    val message: String,
    val confirmLabel: String = "确定",
    val confirmActionId: String? = null,
    val dismissLabel: String? = null
)

data class GameRuntimeUiState(
    val phase: GameLaunchPhase = GameLaunchPhase.IDLE,
    val activeBackendId: String? = null,
    val display: RuntimeDisplayDescriptor? = null,
    val statusMessage: String? = null,
    val exitCode: Int? = null,
    val errorMessage: String? = null
) {
    val isDisplayActive: Boolean get() = display?.isActive == true
    val framebufferPath: String? get() = display?.framebufferFile?.absolutePath
}

data class MainUiState(
    val selectedTab: MainTab = MainTab.HOME,
    val secondaryBackStack: List<SecondaryDestination> = emptyList(),
    val moreDestination: MoreDestination = MoreDestination.MENU,
    val settings: AiclSettingsSnapshot = AiclSettingsSnapshot(),
    val homePage: HomeStatusUiState = HomeStatusUiState(),
    val downloadPage: DownloadPageState = DownloadPageState(),
    val aboutPage: AboutPageState = AboutPageState(),
    val gameRuntime: GameRuntimeUiState = GameRuntimeUiState(),
    val snackbar: UiSnackbarEvent = UiSnackbarEvent(),
    val popupDialog: UiPopupDialogState? = null,
    val pendingGameChoices: List<DiscoveredGameCandidate> = emptyList()
) {
    val activeSecondaryPage: SecondaryDestination?
        get() = secondaryBackStack.lastOrNull()
}

class MainViewModel @JvmOverloads constructor(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val catalogFetcher: RemoteCatalogFetcher = RemoteCatalogFetcher(),
    downloadQueueManagerOverride: DownloadQueueManager? = null,
    private val autoFetchCatalog: Boolean = true,
    private val gameSourceResolverOverride: GameSourceResolver? = null,
    private val shortCodeStoreOverride: ShortCodeCacheStore? = null,
    private val downloadCoordinatorOverride: DownloadCoordinator? = null,
    @Suppress("unused")
    private val useWebViewPrimaryOverride: Boolean? = null,
    private val updateCheckerOverride: AppUpdateChecker? = null,
    private val updateChannelStoreOverride: UpdateChannelStore? = null,
    private val aboutConfigOverride: AboutConfig? = null,
    private val settingsManagerOverride: AiclSettingsManager? = null,
    private val launchStartupTimeoutMs: Long = DEFAULT_LAUNCH_STARTUP_TIMEOUT_MS,
    private val statusScanTimeoutMs: Long = DEFAULT_STATUS_SCAN_TIMEOUT_MS,
    private val stopTimeoutMs: Long = DEFAULT_STOP_TIMEOUT_MS
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        MainUiState(settings = settingsManagerOverride?.current ?: AiclSettingsSnapshot())
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    @Volatile
    private var appContext: Context? = null
    private var hasLoadedContext = false
    private val workerScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val extractMutex = Mutex()
    private var catalogFetchJob: Job? = null
    private var updateCheckJob: Job? = null
    private var gameLaunchJob: Job? = null
    private var launchWatchdogJob: Job? = null
    private var homeRefreshJob: Job? = null
    @Volatile
    private var stopGameReceiver: BroadcastReceiver? = null
    @Volatile
    private var cachedSettingsManager: AiclSettingsManager? = settingsManagerOverride
    @Volatile
    private var pendingGameLaunchEnvOverrides: Map<String, String> = emptyMap()

    private val appUpdateChecker: AppUpdateChecker = updateCheckerOverride
        ?: AppUpdateChecker(ioDispatcher = ioDispatcher)
    private var cachedChannelStore: UpdateChannelStore? = updateChannelStoreOverride

    private val downloadQueueManager: DownloadQueueManager = downloadQueueManagerOverride
        ?: DownloadQueueManager(scope = workerScope, ioDispatcher = ioDispatcher, workerCount = 2)

    init {
        downloadQueueManager.setListener(object : DownloadProgressListener {
            override fun onStarted(itemId: String) {
                updateCatalogItem(itemId) {
                    it.copy(status = DownloadContentStatus.DOWNLOADING, errorMessage = null)
                }
            }

            override fun onProgress(itemId: String, downloadedBytes: Long, totalBytes: Long, percent: Int) {
                updateCatalogItem(itemId) {
                    it.copy(
                        status = DownloadContentStatus.DOWNLOADING,
                        downloadedBytes = downloadedBytes,
                        sizeBytes = if (totalBytes > 0L) totalBytes else it.sizeBytes,
                        progressPercent = percent
                    )
                }
            }

            override fun onCompleted(itemId: String, file: File) {
                updateCatalogItem(itemId) {
                    it.copy(
                        status = DownloadContentStatus.DOWNLOADED,
                        progressPercent = 100,
                        downloadedBytes = file.length(),
                        sizeBytes = file.length(),
                        sizeLabel = formatFileSize(file.length()),
                        localFilePath = file.absolutePath,
                        errorMessage = null
                    )
                }
            }

            override fun onFailed(itemId: String, errorMessage: String) {
                updateCatalogItem(itemId) {
                    it.copy(
                        status = DownloadContentStatus.FAILED,
                        errorMessage = errorMessage
                    )
                }
            }

            override fun onCancelled(itemId: String) {
                updateCatalogItem(itemId) {
                    it.copy(
                        status = DownloadContentStatus.AVAILABLE,
                        progressPercent = 0,
                        downloadedBytes = 0L,
                        errorMessage = null
                    )
                }
            }
        })

        initializeAboutConfigAndChannel(context = null)

        if (autoFetchCatalog) {
            refreshDownloadCatalog()
        }
    }

    fun attachContext(appContext: Context) {
        val app = appContext.applicationContext
        this.appContext = app
        val settingsMgr = resolveSettingsManager(app)
        _uiState.update { it.copy(settings = settingsMgr.current) }
        val paths = CapabilityStoragePathProvider(app)
        AppLogger.registerSink(RotatingFileLogSink(paths.wineLogFile))
        val roomMgr = ComponentRoomManager(paths)
        // Always register Box64WineRuntimeBackend with live settingsProvider so declared toggles/choices take effect.
        GameRuntimeBackendRegistry.register(
            Box64WineRuntimeBackend(
                pathProvider = paths,
                roomManager = roomMgr,
                settingsProvider = { settingsMgr.current }
            )
        )
        registerStopGameReceiverIfNeeded(app)
        initializeAboutConfigAndChannel(context = app)
        refreshHomeStatus(notifyOnIssues = false)
        if (hasLoadedContext) return
        hasLoadedContext = true
        if (autoFetchCatalog) {
            refreshDownloadCatalog()
        }
    }

    private fun resolveSettingsManager(context: Context? = appContext): AiclSettingsManager {
        cachedSettingsManager?.let { return it }
        val created = if (context != null) AiclSettingsManager(context) else AiclSettingsManager()
        cachedSettingsManager = created
        return created
    }

    fun showSnackbar(message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        _uiState.update { state ->
            state.copy(snackbar = UiSnackbarEvent(token = state.snackbar.token + 1L, message = clean))
        }
    }

    fun showPopupDialog(
        title: String,
        message: String,
        confirmLabel: String = "确定",
        confirmActionId: String? = null,
        dismissLabel: String? = null
    ) {
        _uiState.update { state ->
            state.copy(
                popupDialog = UiPopupDialogState(
                    title = title,
                    message = message,
                    confirmLabel = confirmLabel,
                    confirmActionId = confirmActionId,
                    dismissLabel = dismissLabel
                )
            )
        }
    }

    fun dismissPopupDialog() {
        _uiState.update { it.copy(popupDialog = null) }
    }

    fun selectThemeMode(mode: AiclThemeMode) {
        val mgr = resolveSettingsManager()
        mgr.setThemeMode(mode)
        _uiState.update { it.copy(settings = mgr.current) }
        showSnackbar("主题已切换为：${mode.label}")
    }

    fun setSmoothAnimationsEnabled(enabled: Boolean) {
        val mgr = resolveSettingsManager()
        mgr.setSmoothAnimationsEnabled(enabled)
        _uiState.update { it.copy(settings = mgr.current) }
    }

    fun setPredictiveBackEnabled(enabled: Boolean) {
        val mgr = resolveSettingsManager()
        mgr.setPredictiveBackEnabled(enabled)
        _uiState.update { it.copy(settings = mgr.current) }
    }

    fun setVerifyHashesOnLaunch(enabled: Boolean) {
        val mgr = resolveSettingsManager()
        mgr.setVerifyHashesOnLaunch(enabled)
        _uiState.update { it.copy(settings = mgr.current) }
    }

    fun upsertCustomEnvVar(rawKey: String, rawValue: String): Result<Pair<String, String>> {
        val mgr = resolveSettingsManager()
        val res = mgr.upsertCustomEnvVar(rawKey, rawValue)
        res.onSuccess { (k, _) ->
            _uiState.update { it.copy(settings = mgr.current) }
            showSnackbar("已保存环境变量：$k")
        }.onFailure { err ->
            showSnackbar(err.message ?: "环境变量格式无效")
        }
        return res
    }

    fun removeCustomEnvVar(key: String) {
        val mgr = resolveSettingsManager()
        if (mgr.removeCustomEnvVar(key)) {
            _uiState.update { it.copy(settings = mgr.current) }
            showSnackbar("已移除环境变量：$key")
        }
    }

    fun listExportableLogFiles(): List<File> {
        val ctx = appContext ?: return emptyList()
        val paths = CapabilityStoragePathProvider(ctx)
        AppLogger.flush()
        return LogExportHelper.listExportableLogFiles(paths)
    }

    fun deleteLogFile(file: File): Result<Boolean> {
        val ctx = appContext ?: return Result.failure(IllegalStateException("应用上下文未就绪"))
        val paths = CapabilityStoragePathProvider(ctx)
        AppLogger.flush()
        val res = LogExportHelper.deleteLogFile(paths, file)
        res.onSuccess {
            showSnackbar("已删除日志：${file.name}")
        }.onFailure { err ->
            showSnackbar(err.message ?: "删除日志失败")
        }
        return res
    }

    fun setDeclaredSettingToggle(key: String, enabled: Boolean) {
        val mgr = resolveSettingsManager()
        mgr.setDeclaredToggle(key, enabled)
        _uiState.update { it.copy(settings = mgr.current) }
    }

    fun setDeclaredSettingValue(key: String, value: String) {
        val mgr = resolveSettingsManager()
        mgr.setDeclaredValue(key, value)
        _uiState.update { it.copy(settings = mgr.current) }
    }

    fun refreshHomeStatus(notifyOnIssues: Boolean = false) {
        val ctx = appContext
        homeRefreshJob?.cancel()
        _uiState.update { state ->
            state.copy(
                homePage = state.homePage.copy(
                    isRefreshing = true,
                    statusError = null
                )
            )
        }
        homeRefreshJob = workerScope.launch {
            try {
                val effectiveScan = withTimeout(statusScanTimeoutMs) {
                    extractMutex.withLock {
                        var emitNotice: String? = null
                        var diskReadiness: Map<String, Boolean> = emptyMap()
                        val scan = if (ctx != null) {
                            val paths = CapabilityStoragePathProvider(ctx)
                            CatalogInstallRouter.migrateLegacyWineFromModsIfNeeded(paths)
                            val roomMgr = ComponentRoomManager(paths)
                            roomMgr.pruneEmptySkeletonRooms()
                            emitNotice = syncNativeAicpRoomIfPresent(paths, roomMgr)
                            val scanned = roomMgr.scanAllRooms(verifyHashes = _uiState.value.settings.verifyHashesOnLaunch)
                            diskReadiness = scanned.primaryLayout?.let { roomMgr.evaluateComponentDiskReadiness(it) }
                                ?: roomMgr.evaluateFallbackRuntimeReadiness()
                            scanned
                        } else {
                            RoomScanSummary()
                        }
                        val combinedNotices = if (emitNotice != null) {
                            (scan.rejectedNotices + emitNotice).distinct()
                        } else {
                            scan.rejectedNotices
                        }
                        val resolvedScan = if (combinedNotices == scan.rejectedNotices) {
                            scan
                        } else {
                            scan.copy(rejectedNotices = combinedNotices)
                        }
                        val discoveredCandidates = ctx?.let { GameInstallScanner.discoverGameCandidates(it) }.orEmpty()
                        val instance = if (discoveredCandidates.size == 1 && ctx != null) {
                            val single = discoveredCandidates.first()
                            val existing = GameInstallScanner.loadActiveInstance(ctx)
                            val sameDir = existing != null && runCatching {
                                File(existing.installDirPath).canonicalPath == single.installDir.canonicalPath
                            }.getOrDefault(existing.installDirPath == single.installDir.absolutePath)
                            if (sameDir && existing != null && File(single.installDir, existing.executableRelativePath).isFile) {
                                existing
                            } else {
                                InstalledGameInstance(
                                    itemId = existing?.itemId?.takeIf { sameDir && it.isNotBlank() } ?: single.dirName,
                                    title = existing?.title?.takeIf { sameDir && it.isNotBlank() } ?: single.dirName,
                                    installDirPath = single.installDir.absolutePath,
                                    executableRelativePath = single.executableRelativePath,
                                    installedAtMs = existing?.installedAtMs?.takeIf { sameDir && it > 0L } ?: System.currentTimeMillis()
                                ).also { GameInstallScanner.saveActiveInstance(ctx, it) }
                            }
                        } else {
                            ctx?.let {
                                GameInstallScanner.loadActiveInstance(it) ?: GameInstallScanner.reconcileInstalledGame(it)
                            }
                        }
                        val fallbackExecFound = instance?.let { inst ->
                            val dir = File(inst.installDirPath)
                            File(dir, inst.executableRelativePath).isFile ||
                                GameInstallScanner.findPreferredExecutable(dir) is GameScanResult.Found
                        } ?: false
                        val hasPlayableGame = discoveredCandidates.isNotEmpty() || fallbackExecFound
                        val displayGameDir = when {
                            discoveredCandidates.size >= 2 -> "已发现 ${discoveredCandidates.size} 个游戏目录"
                            discoveredCandidates.size == 1 -> discoveredCandidates.first().dirName
                            hasPlayableGame -> instance?.installDirPath?.let { File(it).name }
                            else -> null
                        }

                        _uiState.update { state ->
                            state.copy(
                                homePage = HomeStatusUiState(
                                    roomScan = resolvedScan,
                                    componentDiskReadiness = diskReadiness,
                                    activeGameTitle = instance?.title ?: discoveredCandidates.firstOrNull()?.dirName,
                                    activeGameDirName = displayGameDir,
                                    hasPlayableGame = hasPlayableGame,
                                    discoveredGameCount = discoveredCandidates.size,
                                    isRefreshing = false,
                                    statusError = null
                                )
                            )
                        }
                        resolvedScan
                    }
                }
                if (notifyOnIssues && effectiveScan.rejectedNotices.isNotEmpty()) {
                    showPopupDialog(
                        title = "存在无法加载的组件",
                        message = effectiveScan.rejectedNotices.joinToString("\n\n"),
                        confirmLabel = "前往下载页",
                        confirmActionId = "navigate_download",
                        dismissLabel = "关闭"
                    )
                } else if (effectiveScan.rejectedNotices.isNotEmpty()) {
                    showSnackbar(effectiveScan.rejectedNotices.first())
                } else if (notifyOnIssues) {
                    showSnackbar("状态已刷新")
                }
            } catch (tce: TimeoutCancellationException) {
                AppLogger.w("AICL_VM", "Home status refresh timed out after ${statusScanTimeoutMs}ms", tce)
                _uiState.update { state ->
                    state.copy(
                        homePage = state.homePage.copy(
                            isRefreshing = false,
                            statusError = "环境检测超时，请重试或导出日志排查"
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                AppLogger.e("AICL_VM", "Home status refresh failed", t)
                _uiState.update { state ->
                    state.copy(
                        homePage = state.homePage.copy(
                            isRefreshing = false,
                            statusError = "环境状态检测失败，请重试或导出日志排查"
                        )
                    )
                }
            } finally {
                _uiState.update { state ->
                    if (state.homePage.isRefreshing) {
                        state.copy(homePage = state.homePage.copy(isRefreshing = false))
                    } else {
                        state
                    }
                }
            }
        }
    }

    internal fun applyRoomScanSummaryForTest(summary: RoomScanSummary) {
        _uiState.update { state ->
            state.copy(homePage = state.homePage.copy(roomScan = summary))
        }
    }

    internal fun applyHomeStateForTest(transform: (HomeStatusUiState) -> HomeStatusUiState) {
        _uiState.update { state ->
            state.copy(homePage = transform(state.homePage))
        }
    }

    internal fun applyGameRuntimeForTest(runtime: GameRuntimeUiState) {
        _uiState.update { state ->
            state.copy(gameRuntime = runtime)
        }
    }

    private fun syncNativeAicpRoomIfPresent(
        paths: CapabilityStoragePathProvider,
        roomMgr: ComponentRoomManager
    ): String? {
        val hasWine = File(paths.bionicWineDir, "bin/wine").isFile || File(paths.depsWineDir, "bin/wine").isFile
        val aicpRoomFile = File(File(paths.roomsRoot, "aicp"), CapabilityStoragePathProvider.ROOM_LAYOUT_FILE)
        val hasInstalledAicpDir = paths.installedDir("aicp").isDirectory ||
            File(File(paths.modsDir, "aicp"), "aicp").isDirectory ||
            (hasWine && (paths.box64Dir.isDirectory || paths.dxvkDir.isDirectory || paths.dacLayerDir.isDirectory))
        if (hasWine && hasInstalledAicpDir && !aicpRoomFile.isFile && paths.resolveAicrBinary() != null) {
            // Only native libaicr.so writes its self-describing layout when runtime+aicp dir are present
            val aicr = com.aliceincradle.launcher.runtime.AicrClient(paths)
            val outcome = roomMgr.materializeIntoRoom(
                componentId = "aicp",
                displayName = "AICP",
                generator = { room ->
                    kotlinx.coroutines.runBlocking {
                        val res = aicr.emitLayout(outFile = room.layoutFile)
                        if (res.exitCode != 0 || !room.layoutFile.isFile || room.layoutFile.length() == 0L) {
                            val detail = res.stderrLines.joinToString().ifBlank { "exit=${res.exitCode}" }
                            AppLogger.w("AICL_VM", "aicr layout emission failed: $detail")
                            Result.failure(IOException(detail))
                        } else {
                            runCatching { room.layoutFile.readText(Charsets.UTF_8) }
                        }
                    }
                },
                verifyHashes = false
            )
            return when (outcome) {
                is RoomLoadOutcome.Loaded -> null
                is RoomLoadOutcome.LoadedWithoutLayout -> null
                is RoomLoadOutcome.RejectedMissingLayout -> {
                    AppLogger.w("AICL_VM", "Optional layout.json emission skipped; falling back to core runtime check: ${outcome.message}")
                    null
                }
                is RoomLoadOutcome.RejectedInvalidLayout -> outcome.message
                is RoomLoadOutcome.RejectedHashMismatch -> outcome.message
            }
        }
        return null
    }

    fun verifyComponentsAndRooms(showSuccessSnackbar: Boolean = true) {
        val ctx = appContext
        if (ctx == null) {
            showSnackbar("应用上下文未就绪，无法执行校验")
            return
        }
        workerScope.launch {
            val paths = CapabilityStoragePathProvider(ctx)
            val roomMgr = ComponentRoomManager(paths)
            roomMgr.pruneEmptySkeletonRooms()
            val scan = roomMgr.scanAllRooms(verifyHashes = true)
            _uiState.update { it.copy(homePage = it.homePage.copy(roomScan = scan)) }
            if (scan.rejectedNotices.isNotEmpty()) {
                showPopupDialog(
                    title = "组件校验未通过",
                    message = scan.rejectedNotices.joinToString("\n\n"),
                    confirmLabel = "前往下载页",
                    confirmActionId = "navigate_download",
                    dismissLabel = "关闭"
                )
                return@launch
            }
            val aicpRoom = scan.allocatedRooms.firstOrNull { it.componentId == "aicp" }
            val hasWine = File(paths.bionicWineDir, "bin/wine").isFile || File(paths.depsWineDir, "bin/wine").isFile
            if (hasWine && paths.resolveAicrBinary() != null) {
                val wineDir = if (File(paths.bionicWineDir, "bin/wine").isFile) paths.bionicWineDir else paths.depsWineDir
                val res = com.aliceincradle.launcher.runtime.AicrClient(paths).verifyComponents(
                    runtimeDir = wineDir,
                    dxvkDir = paths.dxvkDir.takeIf { it.isDirectory },
                    box64Dir = paths.box64Dir.takeIf { it.isDirectory },
                    dacLayerDir = paths.dacLayerDir.takeIf { it.isDirectory },
                    manifestFile = aicpRoom?.hashesFile?.takeIf { it.isFile }
                )
                if (res.exitCode != 0) {
                    val msg = res.lastResultEvent?.errorMessage ?: "组件哈希校验不匹配，请在「下载」页卸载并重新安装"
                    showPopupDialog(
                        title = "组件哈希校验失败",
                        message = msg,
                        confirmLabel = "前往下载页",
                        confirmActionId = "navigate_download",
                        dismissLabel = "关闭"
                    )
                    return@launch
                }
            }
            if (showSuccessSnackbar) {
                val msg = if (scan.loadedLayouts.isEmpty()) {
                    "组件房间校验通过（当前未安装额外声明组件）"
                } else {
                    "已核验 ${scan.loadedLayouts.size} 个组件布局与哈希摘要"
                }
                showSnackbar(msg)
            }
        }
    }

    fun dispatchHomeAction(actionId: String) {
        when (actionId.trim()) {
            "launch_game" -> launchGameFromHome()
            "restart_game" -> restartGame()
            "stop_game" -> stopGame()
            "retry_home" -> retryHomeRecovery()
            "verify_components" -> verifyComponentsAndRooms(showSuccessSnackbar = true)
            "navigate_download" -> selectTab(MainTab.DOWNLOAD)
            "navigate_settings" -> openSecondaryPage(SecondaryDestination.SETTINGS)
            "refresh_status" -> refreshHomeStatus(notifyOnIssues = true)
            "reset_prefix" -> showPopupDialog(
                title = "重置微 Windows 前缀",
                message = "将清理 wineprefix_bionic 隔离前缀并于下次启动时重新初始化，不会删除游戏本体与存档。确认继续？",
                confirmLabel = "确认重置",
                confirmActionId = "confirm_reset_prefix",
                dismissLabel = "取消"
            )
            "confirm_reset_prefix" -> confirmResetPrefix()
        }
    }

    private fun retryHomeRecovery() {
        val state = _uiState.value
        if (state.gameRuntime.phase == GameLaunchPhase.FAILED) {
            _uiState.update {
                it.copy(
                    gameRuntime = GameRuntimeUiState(phase = GameLaunchPhase.IDLE)
                )
            }
            if (state.homePage.hasPlayableGame && state.homePage.isRuntimeReady) {
                launchGameFromHome()
            } else {
                refreshHomeStatus(notifyOnIssues = false)
            }
        } else {
            refreshHomeStatus(notifyOnIssues = false)
        }
    }

    fun restartGame() {
        val activeBackendId = _uiState.value.gameRuntime.activeBackendId
        launchWatchdogJob?.cancel()
        launchWatchdogJob = null
        _uiState.update { state ->
            state.copy(
                gameRuntime = state.gameRuntime.copy(
                    phase = GameLaunchPhase.STOPPING,
                    statusMessage = "正在重新启动游戏..."
                )
            )
        }
        workerScope.launch {
            try {
                val backend = activeBackendId
                    ?.let { id -> GameRuntimeBackendRegistry.listBackends().firstOrNull { it.backendId == id } }
                    ?: GameRuntimeBackendRegistry.resolveBestBackend()
                withTimeoutOrNull(stopTimeoutMs) {
                    runCatching { backend?.stop() }.onFailure { t ->
                        AppLogger.w("AICL_VM", "Failed stopping game backend before restart", t)
                    }
                }
                gameLaunchJob?.cancel()
                gameLaunchJob = null
            } finally {
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = GameRuntimeUiState(phase = GameLaunchPhase.IDLE)
                    )
                }
            }
            launchGameFromHome()
        }
    }

    private fun launchGameFromHome() {
        val ctx = appContext
        if (ctx != null) {
            val paths = CapabilityStoragePathProvider(ctx)
            val scan = ComponentRoomManager(paths).scanAllRooms(verifyHashes = _uiState.value.settings.verifyHashesOnLaunch)
            if (scan.hashMismatchNotices.isNotEmpty() || scan.rejectedNotices.isNotEmpty()) {
                val errMsg = scan.hashMismatchNotices.firstOrNull() ?: scan.rejectedNotices.first()
                showPopupDialog(
                    title = "组件校验异常",
                    message = errMsg,
                    confirmLabel = "前往下载页",
                    confirmActionId = "navigate_download",
                    dismissLabel = "取消"
                )
                return
            }
            val runtimeReady = scan.hasLoadedComponent || GameRuntimeBackendRegistry.resolveBestBackend() != null
            if (!runtimeReady) {
                showPopupDialog(
                    title = "未检测到运行组件",
                    message = "请先前往「下载」页安装运行组件后再启动。",
                    confirmLabel = "前往下载页",
                    confirmActionId = "navigate_download",
                    dismissLabel = "取消"
                )
                return
            }
        }
        launchGame()
    }

    private fun confirmResetPrefix() {
        val ctx = appContext ?: return
        workerScope.launch {
            val paths = CapabilityStoragePathProvider(ctx)
            val ok = runCatching {
                val prefixDir = paths.bionicWinePrefixDir
                if (prefixDir.exists()) {
                    prefixDir.deleteRecursively()
                }
                paths.bionicWinePrefixDir.isDirectory
            }.getOrDefault(false)
            showSnackbar(if (ok) "已重置微 Windows 前缀" else "前缀重置失败，请稍后重试")
        }
    }

    private fun registerStopGameReceiverIfNeeded(app: Context) {
        if (stopGameReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == GameDisplayActivity.ACTION_STOP_GAME) {
                    stopGame()
                }
            }
        }
        val filter = IntentFilter(GameDisplayActivity.ACTION_STOP_GAME)
        runCatching {
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            stopGameReceiver = receiver
        }.onFailure { t ->
            AppLogger.w("AICL_VM", "Failed registering :game stop broadcast receiver", t)
        }
    }

    private fun resolveUpdateChannelStore(context: Context?): UpdateChannelStore? {
        cachedChannelStore?.let { return it }
        val appCtx = context?.applicationContext ?: return null
        return SharedPrefsUpdateChannelStore(appCtx).also { cachedChannelStore = it }
    }

    private fun initializeAboutConfigAndChannel(context: Context?) {
        val config = aboutConfigOverride
            ?: context?.let { AboutConfigRepository.load(it) }
            ?: AboutConfigRepository.defaultConfig()
        val persistedId = resolveUpdateChannelStore(context)?.loadSelectedChannelId()
        val resolvedChannelId = config.resolveChannel(persistedId).id
        _uiState.update { state ->
            state.copy(
                aboutPage = state.aboutPage.copy(
                    config = config,
                    selectedChannelId = resolvedChannelId
                )
            )
        }
    }

    fun selectUpdateChannel(channelId: String) {
        val resolvedId = _uiState.value.aboutPage.config.resolveChannel(channelId).id
        resolveUpdateChannelStore(appContext)?.saveSelectedChannelId(resolvedId)
        updateCheckJob?.cancel()
        _uiState.update { state ->
            state.copy(
                aboutPage = state.aboutPage.copy(
                    selectedChannelId = resolvedId,
                    updateState = UpdateCheckState()
                )
            )
        }
    }

    fun checkForUpdates(
        currentVersionName: String? = null,
        currentVersionCode: Long? = null
    ) {
        val snapshot = _uiState.value.aboutPage
        val targetChannel = snapshot.activeChannel
        if (snapshot.updateState.phase == UpdateCheckPhase.CHECKING &&
            snapshot.updateState.checkedChannelId == targetChannel.id
        ) {
            return
        }
        val resolvedMeta = appContext?.let { resolveAppVersionMetadata(it) }
        val verName = currentVersionName?.trim()?.takeIf { it.isNotEmpty() }
            ?: resolvedMeta?.versionName
            ?: "--"
        val verCode = currentVersionCode?.takeIf { it > 0L }
            ?: resolvedMeta?.versionCode
            ?: 0L

        updateCheckJob?.cancel()
        _uiState.update { state ->
            state.copy(
                aboutPage = state.aboutPage.copy(
                    updateState = UpdateCheckState(
                        phase = UpdateCheckPhase.CHECKING,
                        checkedChannelId = targetChannel.id
                    )
                )
            )
        }
        updateCheckJob = workerScope.launch {
            val result = appUpdateChecker.checkUpdate(
                channel = targetChannel,
                currentVersionName = verName,
                currentVersionCode = verCode,
                repository = snapshot.config.repository
            )
            _uiState.update { state ->
                if (state.aboutPage.selectedChannelId != targetChannel.id) {
                    state
                } else {
                    state.copy(
                        aboutPage = state.aboutPage.copy(updateState = result)
                    )
                }
            }
        }
    }

    override fun onCleared() {
        val app = appContext
        val receiver = stopGameReceiver
        stopGameReceiver = null
        if (app != null && receiver != null) {
            runCatching { app.unregisterReceiver(receiver) }.onFailure { t ->
                AppLogger.w("AICL_VM", "Failed unregistering :game stop broadcast receiver", t)
            }
        }
        launchWatchdogJob?.cancel()
        homeRefreshJob?.cancel()
        gameLaunchJob?.cancel()
        downloadQueueManager.close()
        workerScope.cancel()
        super.onCleared()
    }

    fun openFullscreenGameDisplay(): Intent? {
        val ctx = appContext ?: return null
        val disp = _uiState.value.gameRuntime.display ?: return null
        if (!disp.isActive) return null
        return GameDisplayActivity.createIntent(
            context = ctx,
            displayKind = disp.kind,
            framebufferPath = disp.framebufferFile?.absolutePath,
            inputSocketPath = disp.inputSocketPath,
            sessionId = disp.sessionId,
            displaySocketPath = disp.displaySocketPath,
            transport = disp.transport
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun launchGame(
        gameDir: File? = null,
        executableFile: File? = null,
        envOverrides: Map<String, String> = emptyMap()
    ) {
        if (gameLaunchJob?.isActive == true) {
            openFullscreenGameDisplay()?.let { intent ->
                appContext?.let { ctx -> runCatching { ctx.startActivity(intent) } }
            } ?: showSnackbar("游戏正在运行中")
            return
        }
        var backend = GameRuntimeBackendRegistry.resolveBestBackend()
        if (backend == null && appContext != null) {
            val paths = CapabilityStoragePathProvider(appContext!!)
            if (CatalogInstallRouter.migrateLegacyWineFromModsIfNeeded(paths)) {
                backend = GameRuntimeBackendRegistry.resolveBestBackend()
                refreshHomeStatus(notifyOnIssues = false)
            }
        }
        if (backend == null) {
            val diagDetail = appContext?.let { ctx ->
                val paths = CapabilityStoragePathProvider(ctx)
                val hasAicr = paths.resolveAicrBinary() != null
                val hasWine = File(paths.bionicWineDir, "bin/wine").isFile ||
                    File(paths.depsWineDir, "bin/wine").isFile
                when {
                    !hasAicr && !hasWine -> "未检测到 Box64 + Wine 运行时及原生引擎（libaicr.so），请前往「下载」页安装具名版本的 AICP 组件包。"
                    !hasAicr -> "未检测到原生兼容引擎（libaicr.so），请重新安装启动器或前往「下载」页补全 AICP 组件包。"
                    !hasWine -> "未检测到可用的 Wine 运行时（deps/bionic_wine 或 deps/wine），请前往「下载」页安装 AICP 组件包。"
                    else -> "Box64 + Wine 运行时未就绪，请前往「下载」页检查并重新安装 AICP 组件包。"
                }
            } ?: "未检测到可用的 Box64 + Wine 运行时，请前往「下载」页安装具名版本的 AICP 组件包。"
            _uiState.update { state ->
                state.copy(
                    gameRuntime = state.gameRuntime.copy(
                        phase = GameLaunchPhase.FAILED,
                        errorMessage = diagDetail,
                        statusMessage = diagDetail
                    )
                )
            }
            showPopupDialog(
                title = "运行组件未就绪",
                message = diagDetail,
                confirmLabel = "前往下载页",
                confirmActionId = "navigate_download",
                dismissLabel = "关闭"
            )
            return
        }

        val ctx = appContext
        var resolvedGameDir = gameDir
        var resolvedExe = executableFile

        if (resolvedGameDir == null && resolvedExe == null && ctx != null) {
            val discoveredCandidates = GameInstallScanner.discoverGameCandidates(ctx)
            if (discoveredCandidates.size >= 2) {
                pendingGameLaunchEnvOverrides = envOverrides
                _uiState.update { state ->
                    state.copy(pendingGameChoices = discoveredCandidates)
                }
                return
            }
            if (discoveredCandidates.size == 1) {
                val single = discoveredCandidates.first()
                resolvedGameDir = single.installDir
                resolvedExe = single.executableFile
                GameInstallScanner.saveActiveInstance(
                    ctx,
                    InstalledGameInstance(
                        itemId = single.dirName,
                        title = single.dirName,
                        installDirPath = single.installDir.absolutePath,
                        executableRelativePath = single.executableRelativePath,
                        installedAtMs = System.currentTimeMillis()
                    )
                )
            } else {
                val activeInstance = GameInstallScanner.loadActiveInstance(ctx)
                    ?: GameInstallScanner.reconcileInstalledGame(ctx)
                resolvedGameDir = activeInstance?.installDirPath?.let(::File)
                resolvedExe = resolvedGameDir?.let { dir ->
                    val fromInstance = activeInstance?.executableRelativePath
                        ?.let { File(dir, it) }
                        ?.takeIf { it.isFile }
                    fromInstance ?: when (val found = GameInstallScanner.findPreferredExecutable(dir)) {
                        is GameScanResult.Found -> found.executableFile
                        is GameScanResult.NotFound -> null
                    }
                }
            }
        } else if (resolvedGameDir != null && resolvedExe == null) {
            resolvedExe = when (val found = GameInstallScanner.findPreferredExecutable(resolvedGameDir)) {
                is GameScanResult.Found -> found.executableFile
                is GameScanResult.NotFound -> null
            }
        }
        if (resolvedGameDir == null || resolvedExe == null || !resolvedExe.isFile) {
            val msg = "未在 Games 目录检测到名称包含 AliceInCradle / Alice 且含 AliceInCradle.exe 或 stub.exe 的游戏本体，请前往「下载」页安装游戏。"
            _uiState.update { state ->
                state.copy(
                    gameRuntime = state.gameRuntime.copy(
                        phase = GameLaunchPhase.FAILED,
                        errorMessage = msg,
                        statusMessage = msg
                    )
                )
            }
            showPopupDialog(
                title = "缺少游戏本体",
                message = msg,
                confirmLabel = "前往下载页",
                confirmActionId = "navigate_download",
                dismissLabel = "关闭"
            )
            return
        }

        _uiState.update { state ->
            state.copy(
                gameRuntime = GameRuntimeUiState(
                    phase = GameLaunchPhase.LAUNCHING,
                    activeBackendId = backend.backendId,
                    statusMessage = "正在启动游戏…"
                )
            )
        }
        showSnackbar("正在启动游戏...")

        var launchedFullscreenActivity = false
        launchWatchdogJob?.cancel()
        val watchdog = workerScope.launch {
            delay(launchStartupTimeoutMs)
            if (_uiState.value.gameRuntime.phase == GameLaunchPhase.LAUNCHING) {
                AppLogger.w("AICL_VM", "Game launch startup timed out after ${launchStartupTimeoutMs}ms")
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = state.gameRuntime.copy(
                            phase = GameLaunchPhase.FAILED,
                            display = state.gameRuntime.display?.copy(isActive = false),
                            statusMessage = "启动超时，请重试或导出日志排查",
                            errorMessage = "启动超时，请重试或导出日志排查"
                        )
                    )
                }
                withTimeoutOrNull(stopTimeoutMs) {
                    runCatching { backend.stop() }.onFailure { err ->
                        AppLogger.w("AICL_VM", "Failed stopping timed-out backend", err)
                    }
                }
                gameLaunchJob?.cancel()
            }
        }
        launchWatchdogJob = watchdog

        gameLaunchJob = workerScope.launch {
            try {
                val result = backend.launch(
                    RuntimeLaunchRequest(
                        gameRootDir = resolvedGameDir,
                        executableFile = resolvedExe,
                        envOverrides = envOverrides,
                        onLog = { line ->
                            AppLogger.i("AICL_RUNTIME_STREAM", line)
                        },
                        onDisplayStateChanged = { descriptor ->
                            if (descriptor.isActive) {
                                watchdog.cancel()
                            }
                            _uiState.update { state ->
                                state.copy(
                                    gameRuntime = state.gameRuntime.copy(
                                        phase = if (descriptor.isActive) GameLaunchPhase.RUNNING else state.gameRuntime.phase,
                                        statusMessage = if (descriptor.isActive) "游戏运行中" else state.gameRuntime.statusMessage,
                                        display = descriptor
                                    )
                                )
                            }
                            if (descriptor.isActive && !launchedFullscreenActivity) {
                                launchedFullscreenActivity = true
                                openFullscreenGameDisplay()?.let { intent ->
                                    appContext?.let { ctx ->
                                        runCatching { ctx.startActivity(intent) }.onFailure { err ->
                                            AppLogger.w("AICL_VM", "Failed launching GameDisplayActivity", err)
                                        }
                                    }
                                }
                            }
                        }
                    )
                )
                watchdog.cancel()
                val crashText = appContext?.let { ctx ->
                    GameCrashLogStore.consumeCrashLog(CapabilityStoragePathProvider(ctx).gameCrashLogFile)
                }
                if (!result.success && !crashText.isNullOrBlank()) {
                    AppLogger.w("AICL_VM", "Game crash tail captured:\n${crashText.lines().takeLast(6).joinToString("\n")}")
                }
                val plainFailureMessage = if (result.success) {
                    "游戏已退出"
                } else {
                    when (result.errorCode) {
                        "COMPONENT_HASH_MISMATCH", "COMPONENT_LAYOUT_OR_HASH_INVALID" ->
                            "组件校验未通过，请前往「下载」页重新安装组件"
                        else -> "启动未能完成，可重试或导出日志排查"
                    }
                }
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = state.gameRuntime.copy(
                            phase = if (result.success) GameLaunchPhase.IDLE else GameLaunchPhase.FAILED,
                            display = state.gameRuntime.display?.copy(isActive = false),
                            exitCode = result.exitCode,
                            statusMessage = plainFailureMessage,
                            errorMessage = if (result.success) null else plainFailureMessage
                        )
                    )
                }
                if (!result.success) {
                    val isHashMismatch = result.errorCode == "COMPONENT_HASH_MISMATCH" ||
                        result.errorCode == "COMPONENT_LAYOUT_OR_HASH_INVALID"
                    showPopupDialog(
                        title = if (isHashMismatch) "组件哈希校验未通过" else "游戏未能正常启动",
                        message = plainFailureMessage,
                        confirmLabel = if (isHashMismatch) "前往下载页" else "确定",
                        confirmActionId = if (isHashMismatch) "navigate_download" else null,
                        dismissLabel = if (isHashMismatch) "关闭" else null
                    )
                } else {
                    showSnackbar(result.message)
                }
            } catch (ce: CancellationException) {
                watchdog.cancel()
                _uiState.update { state ->
                    if (state.gameRuntime.phase == GameLaunchPhase.LAUNCHING ||
                        state.gameRuntime.phase == GameLaunchPhase.STOPPING
                    ) {
                        state.copy(
                            gameRuntime = state.gameRuntime.copy(
                                phase = GameLaunchPhase.IDLE,
                                display = state.gameRuntime.display?.copy(isActive = false),
                                statusMessage = "启动已取消"
                            )
                        )
                    } else {
                        state
                    }
                }
                throw ce
            } catch (t: Throwable) {
                watchdog.cancel()
                AppLogger.e("AICL_VM", "GAME_LAUNCH_FAILED", t)
                val msg = "启动未能完成，可重试或导出日志排查"
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = state.gameRuntime.copy(
                            phase = GameLaunchPhase.FAILED,
                            display = state.gameRuntime.display?.copy(isActive = false),
                            statusMessage = msg,
                            errorMessage = msg
                        )
                    )
                }
                showPopupDialog(title = "启动失败", message = msg)
            } finally {
                watchdog.cancel()
                if (launchWatchdogJob === watchdog) {
                    launchWatchdogJob = null
                }
                _uiState.update { state ->
                    if (state.gameRuntime.phase == GameLaunchPhase.LAUNCHING ||
                        state.gameRuntime.phase == GameLaunchPhase.STOPPING
                    ) {
                        state.copy(
                            gameRuntime = state.gameRuntime.copy(
                                phase = GameLaunchPhase.IDLE,
                                display = state.gameRuntime.display?.copy(isActive = false)
                            )
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun selectGameCandidateToLaunch(candidate: DiscoveredGameCandidate) {
        val env = pendingGameLaunchEnvOverrides
        pendingGameLaunchEnvOverrides = emptyMap()
        appContext?.let { ctx ->
            GameInstallScanner.saveActiveInstance(
                ctx,
                InstalledGameInstance(
                    itemId = candidate.dirName,
                    title = candidate.dirName,
                    installDirPath = candidate.installDir.absolutePath,
                    executableRelativePath = candidate.executableRelativePath,
                    installedAtMs = System.currentTimeMillis()
                )
            )
        }
        _uiState.update { state ->
            state.copy(
                pendingGameChoices = emptyList(),
                homePage = state.homePage.copy(
                    activeGameTitle = candidate.dirName,
                    activeGameDirName = candidate.dirName,
                    hasPlayableGame = true
                )
            )
        }
        launchGame(
            gameDir = candidate.installDir,
            executableFile = candidate.executableFile,
            envOverrides = env
        )
    }

    fun dismissGameLaunchChooser() {
        pendingGameLaunchEnvOverrides = emptyMap()
        _uiState.update { it.copy(pendingGameChoices = emptyList()) }
    }

    fun stopGame() {
        val activeBackendId = _uiState.value.gameRuntime.activeBackendId
        launchWatchdogJob?.cancel()
        launchWatchdogJob = null
        _uiState.update { state ->
            state.copy(
                gameRuntime = state.gameRuntime.copy(
                    phase = GameLaunchPhase.STOPPING,
                    statusMessage = "正在停止游戏…"
                )
            )
        }
        workerScope.launch {
            try {
                val backend = activeBackendId
                    ?.let { id -> GameRuntimeBackendRegistry.listBackends().firstOrNull { it.backendId == id } }
                    ?: GameRuntimeBackendRegistry.resolveBestBackend()
                withTimeoutOrNull(stopTimeoutMs) {
                    runCatching { backend?.stop() }.onFailure { t ->
                        AppLogger.w("AICL_VM", "Failed stopping game backend", t)
                    }
                }
                gameLaunchJob?.cancel()
                gameLaunchJob = null
            } finally {
                _uiState.update { state ->
                    state.copy(
                        gameRuntime = state.gameRuntime.copy(
                            phase = GameLaunchPhase.IDLE,
                            display = state.gameRuntime.display?.copy(isActive = false),
                            statusMessage = "游戏已停止"
                        )
                    )
                }
            }
        }
    }

    fun selectTab(tab: MainTab) {
        _uiState.update { state ->
            state.copy(
                selectedTab = tab,
                secondaryBackStack = emptyList(),
                moreDestination = MoreDestination.MENU
            )
        }
    }

    fun openSecondaryPage(destination: SecondaryDestination) {
        _uiState.update { state ->
            val nextStack = if (state.secondaryBackStack.lastOrNull() == destination) {
                state.secondaryBackStack
            } else {
                state.secondaryBackStack + destination
            }
            state.copy(
                secondaryBackStack = nextStack,
                moreDestination = destination.toMoreDestination()
            )
        }
    }

    fun popSecondaryPage(): Boolean {
        val current = _uiState.value.secondaryBackStack
        if (current.isEmpty()) return false
        val nextStack = current.dropLast(1)
        _uiState.update { state ->
            state.copy(
                secondaryBackStack = nextStack,
                moreDestination = nextStack.lastOrNull()?.toMoreDestination() ?: MoreDestination.MENU
            )
        }
        return true
    }

    fun openMoreDestination(destination: MoreDestination) {
        when (destination) {
            MoreDestination.MENU -> {
                _uiState.update { state ->
                    state.copy(
                        secondaryBackStack = emptyList(),
                        moreDestination = MoreDestination.MENU
                    )
                }
            }
            MoreDestination.SETTINGS -> openSecondaryPage(SecondaryDestination.SETTINGS)
            MoreDestination.ABOUT -> openSecondaryPage(SecondaryDestination.ABOUT)
        }
    }

    fun navigateBackInMore(): Boolean = popSecondaryPage()

    private fun SecondaryDestination.toMoreDestination(): MoreDestination = when (this) {
        SecondaryDestination.SETTINGS -> MoreDestination.SETTINGS
        SecondaryDestination.ABOUT -> MoreDestination.ABOUT
    }

    // ==================== Download Catalog & Queue ====================

    fun refreshDownloadCatalog() {
        val downloadDir = DownloadQueueManager.resolveDownloadDirectory(appContext)
        _uiState.update { state ->
            state.copy(
                downloadPage = state.downloadPage.copy(
                    isLoadingCatalog = true,
                    catalogError = null,
                    statsText = "正在拉取远端资源列表..."
                )
            )
        }
        catalogFetchJob?.cancel()
        catalogFetchJob = workerScope.launch {
            val startMs = System.currentTimeMillis()
            val result = catalogFetcher.fetchCatalog(downloadDir)
            val elapsedSec = (System.currentTimeMillis() - startMs).coerceAtLeast(1L) / 1000.0
            result.onSuccess { fetched ->
                extractMutex.withLock {
                    val storageProvider = appContext?.let { CapabilityStoragePathProvider(it) }
                    val mergedItems = if (appContext != null && fetched.none { it.categoryEnum == CatalogCategory.AICP }) {
                        val bundled = loadBundledAicpCatalogFallback(appContext!!, downloadDir)
                        val existingIds = fetched.mapTo(HashSet()) { it.id }
                        fetched + bundled.filter { it.id !in existingIds }
                    } else {
                        fetched
                    }
                    val reconciledItems = mergedItems.map { item ->
                        reconcileItemDiskState(item, downloadDir, storageProvider)
                    }
                    appContext?.let { ctx ->
                        val reconciledGame = GameInstallScanner.reconcileInstalledGame(ctx)
                        if (reconciledGame != null) {
                            val currentPhase = _acquisitionState.value.phase
                            if (currentPhase == AcquisitionPhase.IDLE || currentPhase == AcquisitionPhase.GAME_NOT_FOUND) {
                                _acquisitionState.value = _acquisitionState.value.copy(
                                    phase = AcquisitionPhase.READY,
                                    progressPercent = 100,
                                    statusMessage = "已从磁盘恢复游戏目录: ${File(reconciledGame.installDirPath).name}",
                                    resolvedGameDir = File(reconciledGame.installDirPath),
                                    showCompletionDialog = false
                                )
                            }
                        }
                    }
                    _uiState.update { state ->
                        val filtered = DownloadCatalogFilter.filterItems(reconciledItems, state.downloadPage.filter)
                        state.copy(
                            downloadPage = state.downloadPage.copy(
                                allItems = reconciledItems,
                                items = filtered,
                                isLoadingCatalog = false,
                                catalogError = null,
                                statsText = String.format(Locale.US, "共 %d 个内容，耗时 %.2fs", reconciledItems.size, elapsedSec)
                            )
                        )
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val msg = err.message ?: "索引获取失败，请检查网络或稍后重试"
                _uiState.update { state ->
                    state.copy(
                        downloadPage = state.downloadPage.copy(
                            allItems = emptyList(),
                            items = emptyList(),
                            isLoadingCatalog = false,
                            catalogError = msg,
                            statsText = msg
                        )
                    )
                }
            }
        }
    }

    private fun loadBundledAicpCatalogFallback(
        context: Context,
        downloadDir: File
    ): List<DownloadCatalogItem> {
        return runCatching {
            val raw = context.assets.open("components_manifest.json").use {
                it.readBytes().toString(Charsets.UTF_8)
            }
            RemoteCatalogFetcher().parseComponentsManifestAsCatalogItems(raw, downloadDir)
        }.onFailure { err ->
            AppLogger.w("AICL_CATALOG", "Failed loading bundled components_manifest.json", err)
        }.getOrDefault(emptyList())
    }

    private fun reconcileItemDiskState(
        item: DownloadCatalogItem,
        downloadDir: File,
        storageProvider: CapabilityStoragePathProvider?
    ): DownloadCatalogItem {
        val localFile = when {
            !item.localFilePath.isNullOrBlank() -> File(item.localFilePath).takeIf { it.isFile && it.length() > 0L }
            item.fileName.isNotBlank() -> {
                val exact = File(downloadDir, item.fileName).takeIf { it.isFile && it.length() > 0L }
                exact ?: if (item.fileName.endsWith(".7z", ignoreCase = true) || item.fileName.endsWith(".zip", ignoreCase = true)) {
                    GameInstallScanner.findFallbackArchive(appContext, downloadDir, item.fileName)
                } else {
                    null
                }
            }
            else -> null
        }
        val verifyHashes = _uiState.value.settings.verifyHashesOnLaunch
        if (storageProvider != null && item.categoryEnum == CatalogCategory.AICP) {
            val aicpProbe = probeAicpCatalogDiskState(item, storageProvider, verifyHashes)
            val preservedErr = item.errorMessage ?: aicpProbe.errorMessage
            return item.copy(
                status = if (localFile != null && item.status != DownloadContentStatus.DISABLED) {
                    DownloadContentStatus.DOWNLOADED
                } else {
                    item.status
                },
                progressPercent = if (localFile != null) 100 else item.progressPercent,
                localFilePath = localFile?.absolutePath ?: item.localFilePath,
                isInstalled = aicpProbe.installedDir != null,
                installedPath = aicpProbe.installedDir?.absolutePath,
                errorMessage = preservedErr
            )
        }
        val installedDir = storageProvider?.let { peekExistingInstallDir(item, it, localFile) }
        return item.copy(
            status = if (localFile != null && item.status != DownloadContentStatus.DISABLED) {
                DownloadContentStatus.DOWNLOADED
            } else {
                item.status
            },
            progressPercent = if (localFile != null) 100 else item.progressPercent,
            localFilePath = localFile?.absolutePath ?: item.localFilePath,
            isInstalled = installedDir != null,
            installedPath = installedDir?.absolutePath
        )
    }

    private data class AicpDiskProbeResult(
        val installedDir: File? = null,
        val errorMessage: String? = null
    )

    private fun probeAicpCatalogDiskState(
        item: DownloadCatalogItem,
        storageProvider: CapabilityStoragePathProvider,
        verifyHashes: Boolean
    ): AicpDiskProbeResult {
        val depDir = CatalogInstallRouter.resolveRuntimeDepTargetDir(item.id, storageProvider)
        val roomMgr = ComponentRoomManager(storageProvider)
        if (depDir != null) {
            val markerPresent = when (item.id.trim().lowercase(Locale.ROOT)) {
                "aicp-bionic-wine", "bionic_wine" ->
                    File(depDir, "bin/wine").isFile || File(storageProvider.depsWineDir, "bin/wine").isFile
                "aicp-box64", "box64" ->
                    File(depDir, "box64").isFile ||
                        File(depDir, "bin/box64").isFile ||
                        File(depDir, "wowbox64.dll").isFile
                "aicp-dxvk", "dxvk" -> File(depDir, "d3d11.dll").isFile
                "aicp-dac-layer", "dac_layer" -> File(depDir, "libaicl_dac.so").isFile
                else -> depDir.isDirectory && !depDir.listFiles().isNullOrEmpty()
            }
            if (!markerPresent) {
                return AicpDiskProbeResult()
            }
            if (verifyHashes && File(File(storageProvider.roomsRoot, "aicp"), CapabilityStoragePathProvider.ROOM_LAYOUT_FILE).isFile) {
                val roomOutcome = roomMgr.loadRoom("aicp", "aicp", verifyHashes = true)
                if (roomOutcome is RoomLoadOutcome.RejectedHashMismatch &&
                    item.id.contains(roomOutcome.componentId, ignoreCase = true)
                ) {
                    return AicpDiskProbeResult(installedDir = null, errorMessage = roomOutcome.message)
                }
            }
            return AicpDiskProbeResult(installedDir = depDir)
        }

        val sanitizedRoomId = CapabilityStoragePathProvider.sanitizePathSegment(item.id, "")
        val candidateRoomDir = if (sanitizedRoomId.isNotEmpty()) File(storageProvider.roomsRoot, sanitizedRoomId) else null
        val roomLayout = candidateRoomDir?.let { File(it, CapabilityStoragePathProvider.ROOM_LAYOUT_FILE) }
        if (candidateRoomDir != null && candidateRoomDir.isDirectory && roomLayout != null && (roomLayout.isFile || !candidateRoomDir.listFiles().isNullOrEmpty())) {
            return when (val outcome = roomMgr.loadRoom(item.id, item.title, verifyHashes = verifyHashes)) {
                is RoomLoadOutcome.Loaded -> AicpDiskProbeResult(installedDir = outcome.room.roomDir)
                is RoomLoadOutcome.LoadedWithoutLayout -> AicpDiskProbeResult(installedDir = outcome.targetDir)
                is RoomLoadOutcome.RejectedHashMismatch -> AicpDiskProbeResult(errorMessage = outcome.message)
                is RoomLoadOutcome.RejectedInvalidLayout -> AicpDiskProbeResult(errorMessage = outcome.message)
                is RoomLoadOutcome.RejectedMissingLayout -> AicpDiskProbeResult()
            }
        }

        val idSeg = CapabilityStoragePathProvider.sanitizePathSegment(item.id, "item")
        val modAicpDir = File(File(File(storageProvider.gameBaseDir, CapabilityStoragePathProvider.MODS_DIR), "aicp"), idSeg)
        if (modAicpDir.isDirectory && !modAicpDir.listFiles().isNullOrEmpty()) {
            return when (val outcome = roomMgr.provisionFromDirectory(item.id, item.title, modAicpDir, verifyHashes = verifyHashes)) {
                is RoomLoadOutcome.Loaded -> AicpDiskProbeResult(installedDir = modAicpDir)
                is RoomLoadOutcome.LoadedWithoutLayout -> AicpDiskProbeResult(installedDir = modAicpDir)
                is RoomLoadOutcome.RejectedHashMismatch -> AicpDiskProbeResult(errorMessage = outcome.message)
                is RoomLoadOutcome.RejectedInvalidLayout -> AicpDiskProbeResult(errorMessage = outcome.message)
                is RoomLoadOutcome.RejectedMissingLayout -> AicpDiskProbeResult()
            }
        }
        if (item.id.trim().equals("aicp", ignoreCase = true) && roomMgr.hasCoreRuntimeFilesOnDisk()) {
            val wineDir = if (File(storageProvider.bionicWineDir, "bin/wine").isFile) {
                storageProvider.bionicWineDir
            } else {
                storageProvider.depsWineDir
            }
            return AicpDiskProbeResult(installedDir = wineDir)
        }
        return AicpDiskProbeResult()
    }

    private fun peekExistingInstallDir(
        item: DownloadCatalogItem,
        storageProvider: CapabilityStoragePathProvider,
        payloadFile: File?
    ): File? {
        val candidate = when (item.categoryEnum) {
            CatalogCategory.VANILLA_GAME,
            CatalogCategory.MODPACK -> {
                val ver = CapabilityStoragePathProvider.resolveGameVersion(
                    itemVersion = item.version,
                    tags = item.tags,
                    fileName = payloadFile?.name ?: item.fileName,
                    title = item.title,
                    fallbackVersion = item.version.takeIf { it.isNotBlank() }
                        ?: CapabilityStoragePathProvider.DEFAULT_FALLBACK_VERSION
                )
                File(File(storageProvider.gameBaseDir, CapabilityStoragePathProvider.GAMES_DIR), "$ver-${CapabilityStoragePathProvider.DEFAULT_GAME_BASE_NAME}")
            }
            CatalogCategory.MOD,
            CatalogCategory.AICP -> {
                val sub = if (item.categoryEnum == CatalogCategory.AICP) "aicp" else "mod"
                val idSeg = CapabilityStoragePathProvider.sanitizePathSegment(item.id, "item")
                File(File(File(storageProvider.gameBaseDir, CapabilityStoragePathProvider.MODS_DIR), sub), idSeg)
            }
            CatalogCategory.PYTHON,
            CatalogCategory.DRIVER_PACK,
            CatalogCategory.UNKNOWN -> {
                val sub = when (item.categoryEnum) {
                    CatalogCategory.PYTHON -> "python"
                    CatalogCategory.DRIVER_PACK -> "driver_pack"
                    else -> "unknown"
                }
                val idSeg = CapabilityStoragePathProvider.sanitizePathSegment(item.id, "item")
                val verSeg = item.version.trim().takeIf { it.isNotEmpty() }
                    ?.let { CapabilityStoragePathProvider.sanitizePathSegment(it, "") }
                val folder = if (!verSeg.isNullOrEmpty()) "$idSeg-$verSeg" else idSeg
                File(File(storageProvider.componentsRoot, sub), folder)
            }
        }
        return candidate.takeIf { it.isDirectory && !it.listFiles().isNullOrEmpty() }
    }

    fun updateDownloadQuery(query: String) {
        updateDownloadFilter { it.copy(query = query) }
    }

    fun selectDownloadApp(app: String) {
        updateDownloadFilter { it.copy(selectedApp = app) }
    }

    fun selectDownloadVersion(version: String) {
        updateDownloadFilter { it.copy(selectedVersion = version, isVersionFilterApplied = true) }
    }

    fun selectDownloadCategory(category: String) {
        updateDownloadFilter { it.copy(selectedCategory = category, isCategoryFilterApplied = true) }
    }

    fun selectCategoryFilter(category: CatalogCategory?) {
        updateDownloadFilter {
            it.copy(
                selectedCategoryEnum = category,
                isCategoryFilterApplied = false
            )
        }
    }

    fun selectChannelFilter(channel: CatalogChannel?) {
        updateDownloadFilter {
            it.copy(
                selectedChannelEnum = channel,
                isVersionFilterApplied = false
            )
        }
    }

    fun selectSourceTypeFilter(sourceType: CatalogSourceType?) {
        updateDownloadFilter { it.copy(selectedSourceTypeEnum = sourceType) }
    }

    fun selectOriginTypeFilter(originType: CatalogOriginType?) {
        updateDownloadFilter { it.copy(selectedOriginTypeEnum = originType) }
    }

    fun toggleIncludeCompatibleMods(checked: Boolean) {
        updateDownloadFilter { it.copy(includeCompatibleMods = checked) }
    }

    fun toggleIncludeFeaturedMods(checked: Boolean) {
        updateDownloadFilter { it.copy(includeFeaturedMods = checked) }
    }

    fun triggerCatalogDownload(itemId: String) {
        val target = _uiState.value.downloadPage.allItems.find { it.id == itemId } ?: return
        if (target.status == DownloadContentStatus.DISABLED ||
            target.status == DownloadContentStatus.QUEUED ||
            target.status == DownloadContentStatus.DOWNLOADING ||
            target.isInstalling
        ) {
            return
        }

        val downloadDir = DownloadQueueManager.resolveDownloadDirectory(appContext)
        val route = CatalogSourceRouter.decide(target)
        when (route.strategy) {
            SourceDownloadStrategy.EXTERNAL_NETDISK_PAGE -> {
                val externalUrl = route.targetUrl
                if (externalUrl.isNullOrBlank()) {
                    updateCatalogItem(itemId) {
                        it.copy(
                            status = DownloadContentStatus.FAILED,
                            errorMessage = "缺少可用的网盘或来源页面链接"
                        )
                    }
                } else {
                    updateCatalogItem(itemId) {
                        it.copy(status = DownloadContentStatus.AVAILABLE, errorMessage = null)
                    }
                    _acquisitionState.update { state ->
                        state.copy(
                            statusMessage = route.reason,
                            pendingExternalUrl = externalUrl,
                            noticeToken = state.noticeToken + 1L
                        )
                    }
                }
                return
            }
            SourceDownloadStrategy.DIRECT_HTTP -> {
                val directUrl = route.targetUrl
                if (directUrl.isNullOrBlank()) {
                    updateCatalogItem(itemId) {
                        it.copy(
                            status = DownloadContentStatus.FAILED,
                            errorMessage = "直链 URL 缺失"
                        )
                    }
                    return
                }
                updateCatalogItem(itemId) {
                    it.copy(
                        status = DownloadContentStatus.QUEUED,
                        progressPercent = 0,
                        downloadedBytes = 0L,
                        errorMessage = null
                    )
                }
                val urlFileName = directUrl.substringBefore('?').substringBefore('#').substringAfterLast('/').trim()
                val fallbackExt = if (target.categoryEnum == CatalogCategory.VANILLA_GAME || target.categoryEnum == CatalogCategory.MODPACK) {
                    ".7z"
                } else {
                    ".bin"
                }
                val resolvedName = target.fileName.ifBlank { urlFileName.ifBlank { "${target.id}$fallbackExt" } }
                val requireMagic = target.categoryEnum == CatalogCategory.VANILLA_GAME ||
                    target.categoryEnum == CatalogCategory.MODPACK ||
                    resolvedName.endsWith(".7z", ignoreCase = true) ||
                    resolvedName.endsWith(".zip", ignoreCase = true)
                downloadQueueManager.enqueue(
                    DownloadRequest(
                        itemId = itemId,
                        url = directUrl,
                        destFile = File(downloadDir, resolvedName),
                        expectedBytes = target.sizeBytes,
                        expectedSha256 = target.sha256,
                        sourceChannel = DownloadSourceChannel.HTTP_FALLBACK,
                        requireArchiveMagic = requireMagic
                    )
                )
                return
            }
            SourceDownloadStrategy.IN_APP_CAPTURE -> Unit
        }

        updateCatalogItem(itemId) {
            it.copy(
                status = DownloadContentStatus.QUEUED,
                progressPercent = 0,
                downloadedBytes = 0L,
                errorMessage = null
            )
        }

        workerScope.launch {
            val coordinator = getDownloadCoordinator()
            when (val outcome = coordinator.start()) {
                is ResolveOutcome.NeedCapture -> {
                    updateCatalogItem(itemId) {
                        it.copy(status = DownloadContentStatus.AVAILABLE, errorMessage = null)
                    }
                    _uiState.update { state ->
                        state.copy(downloadPage = state.downloadPage.copy(pendingCaptureItemId = itemId))
                    }
                }
                is ResolveOutcome.Failed -> {
                    updateCatalogItem(itemId) {
                        it.copy(
                            status = DownloadContentStatus.FAILED,
                            errorMessage = outcome.message
                        )
                    }
                }
                is ResolveOutcome.Ready -> {
                    val fileName = outcome.source.fileName.ifBlank {
                        target.fileName.ifBlank { "${target.id}.7z" }
                    }
                    val destFile = File(downloadDir, fileName)
                    val requireMagic = target.categoryEnum == CatalogCategory.VANILLA_GAME ||
                        target.categoryEnum == CatalogCategory.MODPACK ||
                        fileName.endsWith(".7z", ignoreCase = true) ||
                        fileName.endsWith(".zip", ignoreCase = true)
                    downloadQueueManager.enqueue(
                        DownloadRequest(
                            itemId = itemId,
                            url = outcome.source.url,
                            destFile = destFile,
                            expectedBytes = outcome.source.sizeBytes ?: target.sizeBytes,
                            expectedSha256 = outcome.source.sha256?.takeIf { it.isNotBlank() } ?: target.sha256,
                            sourceChannel = DownloadSourceChannel.HTTP_FALLBACK,
                            reResolveUrl = {
                                (coordinator.start(oldFp = outcome.fp) as? ResolveOutcome.Ready)?.source?.url
                            },
                            requireArchiveMagic = requireMagic
                        )
                    )
                }
            }
        }
    }

    fun onShortCodeCaptured(shortCode: String, fileName: String) {
        val pendingItemId = _uiState.value.downloadPage.pendingCaptureItemId
        _uiState.update { state ->
            state.copy(downloadPage = state.downloadPage.copy(pendingCaptureItemId = null))
        }
        getDownloadCoordinator().saveShortCode(shortCode, fileName, version = null, isManual = false)
        if (!pendingItemId.isNullOrBlank()) {
            triggerCatalogDownload(pendingItemId)
        }
    }

    fun onDirectDownloadUrlCaptured(
        url: String,
        fileName: String,
        preOpenedStream: java.io.InputStream? = null,
        contentLength: Long = -1L
    ) {
        val pendingItemId = _uiState.value.downloadPage.pendingCaptureItemId
        _uiState.update { state ->
            state.copy(downloadPage = state.downloadPage.copy(pendingCaptureItemId = null))
        }
        if (pendingItemId.isNullOrBlank() || url.isBlank()) {
            runCatching { preOpenedStream?.close() }
            return
        }
        val target = _uiState.value.downloadPage.allItems.find { it.id == pendingItemId }
        val cleanName = fileName.ifBlank { target?.fileName?.ifBlank { "$pendingItemId.7z" } ?: "$pendingItemId.7z" }
        val downloadDir = DownloadQueueManager.resolveDownloadDirectory(appContext)
        val requireMagic = target == null ||
            target.categoryEnum == CatalogCategory.VANILLA_GAME ||
            target.categoryEnum == CatalogCategory.MODPACK ||
            cleanName.endsWith(".7z", ignoreCase = true) ||
            cleanName.endsWith(".zip", ignoreCase = true)
        downloadQueueManager.enqueue(
            DownloadRequest(
                itemId = pendingItemId,
                url = url,
                destFile = File(downloadDir, cleanName),
                expectedBytes = target?.sizeBytes ?: 0L,
                expectedSha256 = target?.sha256,
                sourceChannel = DownloadSourceChannel.HTTP_FALLBACK,
                preOpenedStream = preOpenedStream,
                preOpenedContentLength = contentLength,
                requireArchiveMagic = requireMagic
            )
        )
    }

    fun onShortCodeCaptureCancelled(openManualDialog: Boolean = false) {
        val pendingItemId = _uiState.value.downloadPage.pendingCaptureItemId
        _uiState.update { state ->
            state.copy(downloadPage = state.downloadPage.copy(pendingCaptureItemId = null))
        }
        if (!pendingItemId.isNullOrBlank()) {
            updateCatalogItem(pendingItemId) {
                it.copy(
                    status = DownloadContentStatus.FAILED,
                    errorMessage = "SHORTCODE_MISSING: 未捕获到短码"
                )
            }
        }
        if (openManualDialog) {
            openManualShortCodeDialog()
        }
    }

    fun cancelCatalogDownload(itemId: String) {
        downloadQueueManager.cancel(itemId)
        updateCatalogItem(itemId) {
            it.copy(
                status = DownloadContentStatus.AVAILABLE,
                progressPercent = 0,
                downloadedBytes = 0L,
                errorMessage = null
            )
        }
    }

    fun openCatalogItemDetail(item: DownloadCatalogItem) {
        _uiState.update { state ->
            state.copy(downloadPage = state.downloadPage.copy(selectedDetailItem = item))
        }
    }

    fun dismissCatalogItemDetail() {
        _uiState.update { state ->
            state.copy(downloadPage = state.downloadPage.copy(selectedDetailItem = null))
        }
    }

    private fun updateCatalogItem(
        itemId: String,
        transform: (DownloadCatalogItem) -> DownloadCatalogItem
    ) {
        _uiState.update { state ->
            var updatedSelected = state.downloadPage.selectedDetailItem
            val updatedAll = state.downloadPage.allItems.map { item ->
                if (item.id == itemId) {
                    val next = transform(item)
                    if (updatedSelected?.id == itemId) {
                        updatedSelected = next
                    }
                    next
                } else {
                    item
                }
            }
            state.copy(
                downloadPage = state.downloadPage.copy(
                    allItems = updatedAll,
                    items = DownloadCatalogFilter.filterItems(updatedAll, state.downloadPage.filter),
                    selectedDetailItem = updatedSelected
                )
            )
        }
    }

    private fun updateDownloadFilter(transform: (DownloadFilterState) -> DownloadFilterState) {
        _uiState.update { state ->
            val nextFilter = transform(state.downloadPage.filter)
            val filtered = DownloadCatalogFilter.filterItems(state.downloadPage.allItems, nextFilter)
            state.copy(
                downloadPage = state.downloadPage.copy(
                    filter = nextFilter,
                    items = filtered
                )
            )
        }
    }

    // ==================== Acquisition, Capture & Extraction ====================

    enum class AcquisitionPhase {
        IDLE,
        CAPTURING_SHORTCODE,
        RESOLVING_SOURCE,
        DOWNLOADING,
        VERIFYING_MAGIC,
        EXTRACTING,
        READY,
        SHORTCODE_MISSING,
        SOURCE_UNAVAILABLE,
        LINK_UNRESOLVABLE,
        LINK_EXPIRED,
        CF_CHALLENGE_HTML,
        NOT_ARCHIVE,
        DOWNLOAD_FAILED,
        CHECKSUM_MISMATCH,
        EXTRACT_FAILED,
        GAME_NOT_FOUND
    }

    data class AcquisitionUiState(
        val phase: AcquisitionPhase = AcquisitionPhase.IDLE,
        val progressPercent: Int = 0,
        val statusMessage: String? = null,
        val resolvedGameDir: File? = null,
        val showCompletionDialog: Boolean = false,
        val noticeToken: Long = 0L,
        val pendingExternalUrl: String? = null
    )

    private val _acquisitionState = MutableStateFlow(AcquisitionUiState())
    val acquisitionState: StateFlow<AcquisitionUiState> = _acquisitionState.asStateFlow()

    private val gameSourceResolver: GameSourceResolver = gameSourceResolverOverride ?: GameSourceResolver()

    private fun getShortCodeStore(): ShortCodeCacheStore {
        if (shortCodeStoreOverride != null) return shortCodeStoreOverride
        val baseDir = appContext?.filesDir ?: File("downloads")
        return ShortCodeCacheStore(File(baseDir, "aicl_shortlink_cache.properties"))
    }

    internal fun getDownloadCoordinator(): DownloadCoordinator {
        return downloadCoordinatorOverride ?: DownloadCoordinator(
            resolver = gameSourceResolver,
            shortCodeStore = getShortCodeStore()
        )
    }

    fun openManualShortCodeDialog() {
        val cached = getDownloadCoordinator().loadCachedShortCode()
        _uiState.update { state ->
            val cur = state.downloadPage.manualShortCode
            state.copy(
                downloadPage = state.downloadPage.copy(
                    manualShortCode = cur.copy(
                        isDialogOpen = true,
                        shortCodeDraft = cached?.shortCode ?: cur.shortCodeDraft,
                        fileNameDraft = cached?.fileName ?: cur.fileNameDraft,
                        versionDraft = cached?.version ?: cur.versionDraft,
                        error = null
                    )
                )
            )
        }
    }

    fun updateManualShortCodeDraft(shortCode: String) {
        _uiState.update { state ->
            state.copy(
                downloadPage = state.downloadPage.copy(
                    manualShortCode = state.downloadPage.manualShortCode.copy(
                        shortCodeDraft = shortCode,
                        error = null
                    )
                )
            )
        }
    }

    fun updateManualFileNameDraft(fileName: String) {
        _uiState.update { state ->
            state.copy(
                downloadPage = state.downloadPage.copy(
                    manualShortCode = state.downloadPage.manualShortCode.copy(
                        fileNameDraft = fileName,
                        error = null
                    )
                )
            )
        }
    }

    fun updateManualVersionDraft(version: String) {
        _uiState.update { state ->
            state.copy(
                downloadPage = state.downloadPage.copy(
                    manualShortCode = state.downloadPage.manualShortCode.copy(
                        versionDraft = version
                    )
                )
            )
        }
    }

    fun confirmManualShortCode() {
        val draft = _uiState.value.downloadPage.manualShortCode
        val code = draft.shortCodeDraft.trim()
        val name = draft.fileNameDraft.trim()
        if (code.isEmpty() || name.isEmpty()) {
            _uiState.update { state ->
                state.copy(
                    downloadPage = state.downloadPage.copy(
                        manualShortCode = draft.copy(error = "短码与文件名不能为空")
                    )
                )
            }
            return
        }
        saveManualShortCode(code, name, draft.versionDraft.trim().takeIf { it.isNotEmpty() })
        _uiState.update { state ->
            state.copy(
                downloadPage = state.downloadPage.copy(
                    manualShortCode = draft.copy(isDialogOpen = false, error = null)
                )
            )
        }
    }

    fun dismissManualShortCodeDialog() {
        _uiState.update { state ->
            state.copy(
                downloadPage = state.downloadPage.copy(
                    manualShortCode = state.downloadPage.manualShortCode.copy(
                        isDialogOpen = false,
                        error = null
                    )
                )
            )
        }
    }

    fun saveManualShortCode(shortCode: String, fileName: String, version: String? = null) {
        val code = shortCode.trim()
        val name = fileName.trim()
        if (code.isEmpty() || name.isEmpty()) return
        getDownloadCoordinator().saveShortCode(
            shortCode = code,
            fileName = name,
            version = version,
            isManual = true
        )
    }

    fun installOrRouteCatalogItem(itemId: String) {
        val target = _uiState.value.downloadPage.allItems.find { it.id == itemId } ?: return
        if (target.isInstalling) return
        val ctx = appContext
        if (ctx == null) {
            updateCatalogItem(itemId) {
                it.copy(errorMessage = "应用上下文未就绪，无法安装")
            }
            return
        }
        val storageProvider = CapabilityStoragePathProvider(ctx)
        workerScope.launch {
            installOrRouteItemWithStorage(target, storageProvider, ctx)
        }
    }

    internal suspend fun installOrRouteItemWithStorage(
        item: DownloadCatalogItem,
        storageProvider: CapabilityStoragePathProvider,
        context: Context? = appContext
    ): Result<File> {
        val outcome = extractMutex.withLock {
            val downloadDir = DownloadQueueManager.resolveDownloadDirectory(context)
            val configuredFile = item.localFilePath?.takeIf { it.isNotBlank() }?.let(::File)
                ?.takeIf { it.isFile && it.length() > 0L }
            val fallbackFile = configuredFile
                ?: item.fileName.takeIf { it.isNotBlank() }?.let { File(downloadDir, it) }
                    ?.takeIf { it.isFile && it.length() > 0L }
                ?: if (item.fileName.endsWith(".7z", ignoreCase = true) ||
                    item.fileName.endsWith(".zip", ignoreCase = true)
                ) {
                    GameInstallScanner.findFallbackArchive(
                        context,
                        downloadDir,
                        item.fileName.ifBlank { "${item.id}.7z" }
                    )
                } else {
                    null
                }

            if (fallbackFile == null) {
                val missingMsg = "未找到已下载的安装包，请先完成下载"
                updateCatalogItem(item.id) {
                    it.copy(isInstalling = false, installProgressPercent = 0, errorMessage = missingMsg)
                }
                _acquisitionState.update { state ->
                    state.copy(
                        phase = AcquisitionPhase.EXTRACT_FAILED,
                        progressPercent = 0,
                        statusMessage = missingMsg,
                        showCompletionDialog = false,
                        noticeToken = state.noticeToken + 1L
                    )
                }
                return@withLock Result.failure(IOException(missingMsg))
            }

            updateCatalogItem(item.id) {
                it.copy(isInstalling = true, installProgressPercent = 0, errorMessage = null)
            }
            _acquisitionState.update { state ->
                state.copy(
                    phase = AcquisitionPhase.EXTRACTING,
                    progressPercent = 0,
                    statusMessage = "正在安装 ${fallbackFile.name}...",
                    showCompletionDialog = false
                )
            }

            try {
                val engineLayoutGenerator: ((ComponentRoom) -> Result<String>)? =
                    if (CatalogInstallRouter.isSelfDescribingEnginePackage(item)) {
                        { room ->
                            val aicrBin = storageProvider.resolveAicrBinary()
                            if (aicrBin == null) {
                                Result.failure(IllegalStateException("缺少可执行原生布局生成器 (libaicr.so)"))
                            } else {
                                kotlinx.coroutines.runBlocking {
                                    val res = com.aliceincradle.launcher.runtime.AicrClient(storageProvider)
                                        .emitLayout(outFile = room.layoutFile)
                                    if (res.exitCode != 0 || !room.layoutFile.isFile || room.layoutFile.length() == 0L) {
                                        val err = res.stderrLines.joinToString().ifBlank { "exit=${res.exitCode}" }
                                        Result.failure(IOException("原生布局生成失败: $err"))
                                    } else {
                                        runCatching { room.layoutFile.readText(Charsets.UTF_8) }
                                    }
                                }
                            }
                        }
                    } else {
                        null
                    }
                val targetDir = withContext(ioDispatcher) {
                    CatalogInstallRouter.installItemPayload(
                        item = item,
                        payloadFile = fallbackFile,
                        storageProvider = storageProvider,
                        fallbackVersion = item.version.takeIf { it.isNotBlank() }
                            ?: CapabilityStoragePathProvider.DEFAULT_FALLBACK_VERSION,
                        onProgress = { progress ->
                            val pct = progress.percent
                            updateCatalogItem(item.id) { current ->
                                if (current.installProgressPercent == pct) current
                                else current.copy(installProgressPercent = pct)
                            }
                            _acquisitionState.update { state ->
                                state.copy(
                                    phase = AcquisitionPhase.EXTRACTING,
                                    progressPercent = pct,
                                    statusMessage = "正在安装 ${item.title}: $pct%"
                                )
                            }
                        },
                        engineLayoutGenerator = engineLayoutGenerator
                    )
                }

                val isGameInstall = item.categoryEnum == CatalogCategory.VANILLA_GAME ||
                    item.categoryEnum == CatalogCategory.MODPACK
                if (isGameInstall && context != null) {
                    val scanResult = GameInstallScanner.findPreferredExecutable(targetDir)
                    val execRel = when (scanResult) {
                        is GameScanResult.Found -> scanResult.relativePath
                        is GameScanResult.NotFound -> LaunchTargetConfig().defaultExecutableName
                    }
                    GameInstallScanner.saveActiveInstance(
                        context,
                        InstalledGameInstance(
                            itemId = item.id,
                            title = item.title,
                            installDirPath = targetDir.absolutePath,
                            executableRelativePath = execRel,
                            installedAtMs = System.currentTimeMillis()
                        )
                    )
                }
                val runtimeBackend = GameRuntimeBackendRegistry.resolveBestBackend()
                runCatching {
                    AppLogger.i(
                        "AICL_INSTALL",
                        "CATALOG_ITEM_INSTALLED",
                        "itemId" to item.id,
                        "category" to item.categoryEnum.name,
                        "targetDir" to targetDir.absolutePath,
                        "backend" to (runtimeBackend?.backendId ?: "none")
                    )
                }

                updateCatalogItem(item.id) { current ->
                    current.copy(
                        status = DownloadContentStatus.DOWNLOADED,
                        localFilePath = fallbackFile.absolutePath,
                        isInstalling = false,
                        installProgressPercent = 100,
                        isInstalled = true,
                        installedPath = targetDir.absolutePath,
                        errorMessage = null
                    )
                }
                if (item.categoryEnum == CatalogCategory.AICP) {
                    val updatedAll = _uiState.value.downloadPage.allItems.map { entry ->
                        reconcileItemDiskState(entry, downloadDir, storageProvider)
                    }
                    _uiState.update { st ->
                        st.copy(
                            downloadPage = st.downloadPage.copy(
                                allItems = updatedAll,
                                items = DownloadCatalogFilter.filterItems(updatedAll, st.downloadPage.filter)
                            )
                        )
                    }
                }
                val missingDeps = collectMissingAicpDependencies(item, storageProvider)
                val depHint = if (missingDeps.isNotEmpty()) {
                    "\n待补全运行依赖：${missingDeps.joinToString("、")}"
                } else {
                    ""
                }
                val successMsg = if (isGameInstall) {
                    "游戏解压校验通过，已落盘至：${targetDir.absolutePath}"
                } else {
                    "资源校验通过，已安装至：${targetDir.absolutePath}$depHint"
                }
                if (missingDeps.isNotEmpty()) {
                    showSnackbar("AICP 引擎已就绪，请继续安装依赖：${missingDeps.joinToString("、")}")
                }
                _acquisitionState.update { state ->
                    AcquisitionUiState(
                        phase = AcquisitionPhase.READY,
                        progressPercent = 100,
                        statusMessage = successMsg,
                        resolvedGameDir = targetDir,
                        showCompletionDialog = true,
                        noticeToken = state.noticeToken + 1L
                    )
                }
                Result.success(targetDir)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val errMsg = t.message ?: "安装或校验失败"
                runCatching {
                    AppLogger.e("AICL_INSTALL", "CATALOG_ITEM_INSTALL_FAILED", t, "itemId" to item.id)
                }
                updateCatalogItem(item.id) { current ->
                    current.copy(
                        isInstalling = false,
                        installProgressPercent = 0,
                        errorMessage = errMsg
                    )
                }
                _acquisitionState.update { state ->
                    state.copy(
                        phase = AcquisitionPhase.EXTRACT_FAILED,
                        progressPercent = 0,
                        statusMessage = errMsg,
                        showCompletionDialog = false,
                        noticeToken = state.noticeToken + 1L
                    )
                }
                showSnackbar(errMsg)
                Result.failure(t)
            }
        }
        if (outcome.isSuccess) {
            refreshHomeStatus(notifyOnIssues = false)
        }
        return outcome
    }

    private fun collectMissingAicpDependencies(
        item: DownloadCatalogItem,
        storageProvider: CapabilityStoragePathProvider
    ): List<String> {
        if (item.requiredDependencies.isEmpty()) return emptyList()
        return buildList {
            for (depSpec in item.requiredDependencies) {
                val depId = depSpec.substringBefore('@').trim()
                val installed = when (depId.lowercase(Locale.ROOT)) {
                    "aicp-bionic-wine", "bionic_wine" ->
                        File(storageProvider.bionicWineDir, "bin/wine").isFile ||
                            File(storageProvider.depsWineDir, "bin/wine").isFile
                    "aicp-box64", "box64" ->
                        File(storageProvider.box64Dir, "box64").isFile ||
                            File(storageProvider.box64Dir, "bin/box64").isFile ||
                            File(storageProvider.box64Dir, "wowbox64.dll").isFile
                    "aicp-dxvk", "dxvk" -> File(storageProvider.dxvkDir, "d3d11.dll").isFile
                    "aicp-dac-layer", "dac_layer" -> File(storageProvider.dacLayerDir, "libaicl_dac.so").isFile
                    else -> false
                }
                if (!installed) {
                    val label = when (depId.lowercase(Locale.ROOT)) {
                        "aicp-bionic-wine", "bionic_wine" -> "Wine 运行时"
                        "aicp-box64", "box64" -> "Box64 转译器"
                        "aicp-dxvk", "dxvk" -> "DXVK 图形库"
                        "aicp-dac-layer", "dac_layer" -> "Native DAC Layer"
                        else -> depId
                    }
                    add(label)
                }
            }
        }
    }

    fun dismissAcquisitionDialog() {
        _acquisitionState.update { state ->
            val nextPhase = if (state.phase == AcquisitionPhase.EXTRACT_FAILED) {
                AcquisitionPhase.IDLE
            } else {
                state.phase
            }
            state.copy(
                phase = nextPhase,
                showCompletionDialog = false
            )
        }
    }

    fun requestUninstall(item: DownloadCatalogItem) {
        if (!item.isInstalled || item.installedPath.isNullOrBlank() || item.isInstalling) return
        _uiState.update { state ->
            state.copy(
                downloadPage = state.downloadPage.copy(
                    uninstallDialog = UninstallDialogState(
                        targetItem = item,
                        deleteArchive = false,
                        isProcessing = false,
                        error = null
                    )
                )
            )
        }
    }

    fun updateUninstallDeleteArchive(deleteArchive: Boolean) {
        _uiState.update { state ->
            val current = state.downloadPage.uninstallDialog
            if (current.targetItem == null || current.isProcessing) return@update state
            state.copy(
                downloadPage = state.downloadPage.copy(
                    uninstallDialog = current.copy(deleteArchive = deleteArchive, error = null)
                )
            )
        }
    }

    fun dismissUninstallDialog() {
        _uiState.update { state ->
            if (state.downloadPage.uninstallDialog.isProcessing) return@update state
            state.copy(
                downloadPage = state.downloadPage.copy(uninstallDialog = UninstallDialogState())
            )
        }
    }

    fun confirmUninstall() {
        val dialogState = _uiState.value.downloadPage.uninstallDialog
        val item = dialogState.targetItem ?: return
        if (dialogState.isProcessing) return
        val ctx = appContext
        if (ctx == null) {
            _uiState.update { state ->
                state.copy(
                    downloadPage = state.downloadPage.copy(
                        uninstallDialog = state.downloadPage.uninstallDialog.copy(
                            error = "应用上下文未就绪，无法卸载"
                        )
                    )
                )
            }
            return
        }
        _uiState.update { state ->
            state.copy(
                downloadPage = state.downloadPage.copy(
                    uninstallDialog = state.downloadPage.uninstallDialog.copy(
                        isProcessing = true,
                        error = null
                    )
                )
            )
        }
        val storageProvider = CapabilityStoragePathProvider(ctx)
        val downloadDir = DownloadQueueManager.resolveDownloadDirectory(ctx)
        workerScope.launch {
            uninstallItemWithStorage(
                item = item,
                deleteArchive = dialogState.deleteArchive,
                storageProvider = storageProvider,
                context = ctx,
                downloadDir = downloadDir
            )
        }
    }

    internal suspend fun uninstallItemWithStorage(
        item: DownloadCatalogItem,
        deleteArchive: Boolean,
        storageProvider: CapabilityStoragePathProvider,
        context: Context? = appContext,
        downloadDir: File? = context?.let { DownloadQueueManager.resolveDownloadDirectory(it) }
    ): Result<SafeUninstallResult> {
        val outcome = extractMutex.withLock {
            val installPath = item.installedPath?.takeIf { it.isNotBlank() }
                ?: run {
                    _uiState.update { state ->
                        state.copy(
                            downloadPage = state.downloadPage.copy(
                                uninstallDialog = state.downloadPage.uninstallDialog.copy(
                                    isProcessing = false,
                                    error = "未找到已安装目录"
                                )
                            )
                        )
                    }
                    return@withLock Result.failure(IllegalStateException("未找到已安装目录"))
                }

            val installDir = File(installPath)
            val effectiveDownloadDir = downloadDir ?: File(storageProvider.filesRoot, "downloads")
            val archiveFile = item.localFilePath?.takeIf { it.isNotBlank() }?.let(::File)
                ?: item.fileName.takeIf { it.isNotBlank() }?.let { File(effectiveDownloadDir, it) }

            try {
                val result = SafeUninstallManager.uninstall(
                    context = context,
                    installDir = installDir,
                    archiveFile = archiveFile,
                    deleteArchive = deleteArchive,
                    storageProvider = storageProvider,
                    downloadDir = effectiveDownloadDir
                )
                val sandboxRoots = SafeUninstallManager.resolveSandboxRoots(context, storageProvider)
                val protectedRoots = SafeUninstallManager.resolveProtectedRoots(context, storageProvider, effectiveDownloadDir)

                if (deleteArchive) {
                    cleanupDuplicateArchivesInSandbox(
                        item = item,
                        primaryArchive = archiveFile,
                        effectiveDownloadDir = effectiveDownloadDir,
                        storageProvider = storageProvider,
                        context = context,
                        sandboxRoots = sandboxRoots,
                        protectedRoots = protectedRoots
                    )
                }

                if (item.categoryEnum == CatalogCategory.AICP) {
                    cleanupAicpUninstallArtifacts(
                        item = item,
                        storageProvider = storageProvider,
                        sandboxRoots = sandboxRoots,
                        protectedRoots = protectedRoots
                    )
                } else if (context != null) {
                    val active = GameInstallScanner.loadActiveInstance(context)
                    if (active != null && active.itemId == item.id && !File(active.installDirPath).exists()) {
                        GameInstallScanner.clearActiveInstance(context, active.installDirPath)
                    }
                }

                showSnackbar("已卸载 ${item.title}")
                val hasRetainedArchive = !deleteArchive &&
                    archiveFile != null &&
                    archiveFile.isFile &&
                    archiveFile.length() > 0L

                updateCatalogItem(item.id) { current ->
                    current.copy(
                        status = if (hasRetainedArchive) DownloadContentStatus.DOWNLOADED else DownloadContentStatus.AVAILABLE,
                        progressPercent = if (hasRetainedArchive) 100 else 0,
                        downloadedBytes = if (hasRetainedArchive) archiveFile!!.length() else 0L,
                        localFilePath = if (hasRetainedArchive) archiveFile!!.absolutePath else null,
                        isInstalling = false,
                        installProgressPercent = 0,
                        isInstalled = false,
                        installedPath = null,
                        errorMessage = null
                    )
                }
                if (item.categoryEnum == CatalogCategory.AICP) {
                    val updatedAll = _uiState.value.downloadPage.allItems.map { entry ->
                        reconcileItemDiskState(entry, effectiveDownloadDir, storageProvider)
                    }
                    _uiState.update { st ->
                        st.copy(
                            downloadPage = st.downloadPage.copy(
                                allItems = updatedAll,
                                items = DownloadCatalogFilter.filterItems(updatedAll, st.downloadPage.filter)
                            )
                        )
                    }
                }
                _uiState.update { state ->
                    state.copy(
                        downloadPage = state.downloadPage.copy(uninstallDialog = UninstallDialogState())
                    )
                }
                _acquisitionState.update { state ->
                    val resolvedCanonical = state.resolvedGameDir?.let {
                        runCatching { it.canonicalPath }.getOrNull()
                    }
                    if (resolvedCanonical == result.removedInstallDir.canonicalPath) {
                        AcquisitionUiState(
                            phase = AcquisitionPhase.IDLE,
                            statusMessage = "已卸载 ${item.title}",
                            resolvedGameDir = null,
                            showCompletionDialog = false,
                            noticeToken = state.noticeToken + 1L
                        )
                    } else {
                        state
                    }
                }
                Result.success(result)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                val errMsg = t.message ?: "卸载失败"
                runCatching {
                    AppLogger.e("AICL_UNINSTALL", "CATALOG_ITEM_UNINSTALL_FAILED", t, "itemId" to item.id)
                }
                updateCatalogItem(item.id) { current ->
                    current.copy(errorMessage = errMsg)
                }
                _uiState.update { state ->
                    state.copy(
                        downloadPage = state.downloadPage.copy(
                            uninstallDialog = state.downloadPage.uninstallDialog.copy(
                                isProcessing = false,
                                error = errMsg
                            )
                        )
                    )
                }
                Result.failure(t)
            }
        }
        if (outcome.isSuccess) {
            refreshHomeStatus(notifyOnIssues = false)
        }
        return outcome
    }

    private fun deleteSandboxDirOrThrow(
        dir: File,
        sandboxRoots: List<File>,
        protectedRoots: List<File>,
        label: String
    ) {
        if (!dir.exists()) return
        val safeDir = SafeUninstallManager.assertPathWithinSandbox(
            target = dir,
            sandboxRoots = sandboxRoots,
            protectedRoots = protectedRoots,
            label = label
        )
        if (safeDir.exists() && (!safeDir.deleteRecursively() || safeDir.exists())) {
            throw IOException("卸载失败：无法清理残留目录 ${safeDir.name}")
        }
    }

    private fun cleanupAicpUninstallArtifacts(
        item: DownloadCatalogItem,
        storageProvider: CapabilityStoragePathProvider,
        sandboxRoots: List<File>,
        protectedRoots: List<File>
    ) {
        val safeId = CapabilityStoragePathProvider.sanitizePathSegment(item.id, "")
        if (safeId.isNotEmpty()) {
            val companionDirs = listOf(
                "组件房间" to File(storageProvider.roomsRoot, safeId),
                "AICP组件目录" to File(File(storageProvider.modsDir, "aicp"), safeId),
                "内部AICP组件目录" to File(File(File(storageProvider.filesRoot, CapabilityStoragePathProvider.MODS_DIR), "aicp"), safeId),
                "已安装组件目录" to storageProvider.installedDir(safeId)
            ).distinctBy { runCatching { it.second.canonicalPath }.getOrDefault(it.second.absolutePath) }

            companionDirs.forEach { (label, dir) ->
                deleteSandboxDirOrThrow(dir, sandboxRoots, protectedRoots, label)
            }
        }

        val normalizedId = item.id.trim().lowercase(Locale.ROOT)
        if (normalizedId == "aicp") {
            listOf(
                storageProvider.bionicWineDir,
                storageProvider.depsWineDir,
                storageProvider.box64Dir,
                storageProvider.dxvkDir,
                storageProvider.dacLayerDir
            ).forEach { depDir ->
                deleteSandboxDirOrThrow(depDir, sandboxRoots, protectedRoots, "AICP运行时依赖")
            }
        } else {
            if (normalizedId == "aicp-bionic-wine" || normalizedId == "bionic_wine") {
                deleteSandboxDirOrThrow(storageProvider.depsWineDir, sandboxRoots, protectedRoots, "Wine备用目录")
                listOf(
                    File(File(storageProvider.modsDir, "aicp"), "aicp"),
                    File(File(File(storageProvider.filesRoot, CapabilityStoragePathProvider.MODS_DIR), "aicp"), "aicp")
                ).distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
                    .forEach { legacyDir ->
                        if (RuntimeFilePermissions.hasWineRuntimeTree(legacyDir)) {
                            deleteSandboxDirOrThrow(legacyDir, sandboxRoots, protectedRoots, "旧版Wine组件目录")
                        }
                    }
            }
            val wineGone = !File(storageProvider.bionicWineDir, "bin/wine").isFile &&
                !File(storageProvider.depsWineDir, "bin/wine").isFile
            if (CatalogInstallRouter.isKnownRuntimeDepId(item.id) && wineGone) {
                deleteSandboxDirOrThrow(File(storageProvider.roomsRoot, "aicp"), sandboxRoots, protectedRoots, "AICP房间")
            }
        }
    }

    private fun cleanupDuplicateArchivesInSandbox(
        item: DownloadCatalogItem,
        primaryArchive: File?,
        effectiveDownloadDir: File,
        storageProvider: CapabilityStoragePathProvider,
        context: Context?,
        sandboxRoots: List<File>,
        protectedRoots: List<File>
    ) {
        val candidates = buildList {
            if (primaryArchive != null) {
                primaryArchive.parentFile?.let { add(File(it, "${primaryArchive.name}.part")) }
            }
            val name = item.fileName.trim()
            if (name.isNotEmpty()) {
                add(File(effectiveDownloadDir, name))
                add(File(effectiveDownloadDir, "$name.part"))
                add(File(File(storageProvider.filesRoot, "downloads"), name))
                add(File(File(storageProvider.filesRoot, "downloads"), "$name.part"))
                if (name.endsWith(".7z", ignoreCase = true) || name.endsWith(".zip", ignoreCase = true)) {
                    add(File(storageProvider.filesRoot, name))
                    storageProvider.externalFilesRoot?.let { add(File(it, name)) }
                    context?.applicationContext?.let { appCtx ->
                        runCatching { appCtx.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) }
                            .getOrNull()
                            ?.let { extDl ->
                                add(File(extDl, name))
                                add(File(extDl, "$name.part"))
                            }
                    }
                }
            }
        }.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

        for (candidate in candidates) {
            if (!candidate.isFile) continue
            runCatching {
                val safeFile = SafeUninstallManager.assertPathWithinSandbox(
                    target = candidate,
                    sandboxRoots = sandboxRoots,
                    protectedRoots = protectedRoots,
                    label = "残留安装包"
                )
                if (safeFile.isFile && (!safeFile.delete() || safeFile.exists())) {
                    AppLogger.w("AICL_UNINSTALL", "Failed deleting duplicate archive ${safeFile.name}")
                }
            }.onFailure { err ->
                AppLogger.w("AICL_UNINSTALL", "Skipped cleaning candidate archive ${candidate.name}", err)
            }
        }
    }

    fun consumePendingExternalUrl() {
        _acquisitionState.update { state ->
            state.copy(pendingExternalUrl = null)
        }
    }

    companion object {
        private const val MAX_RUNTIME_LOG_LINES = 400
        internal const val DEFAULT_LAUNCH_STARTUP_TIMEOUT_MS = 45_000L
        internal const val DEFAULT_STATUS_SCAN_TIMEOUT_MS = 15_000L
        internal const val DEFAULT_STOP_TIMEOUT_MS = 8_000L
    }
}
